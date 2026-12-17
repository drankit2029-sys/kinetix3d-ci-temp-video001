package com.kinetix3d.media

import kotlin.math.sqrt

/** Clamps [value] to the normalized 0..1 range, substituting [fallback] when it is not finite. */
private fun sanitizeUnit(
    value: Float,
    fallback: Float = 0f,
): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else fallback

/**
 * Normalized RMS energy envelope sampled on a fixed hop grid. Values are in
 * `0f..1f`; [sampleAt] linearly interpolates between adjacent hops.
 */
data class AudioEnvelope(
    val hopUs: Long,
    val values: FloatArray,
) {
    /** Linearly interpolated normalized RMS envelope in 0f..1f at [ptsUs]. */
    fun sampleAt(ptsUs: Long): Float {
        if (values.isEmpty() || hopUs <= 0L) return 0f
        if (values.size == 1 || ptsUs <= 0L) return sanitizeUnit(values[0])
        val lastIndex = values.size - 1
        val lastPtsUs = lastIndex.toLong() * hopUs
        if (ptsUs >= lastPtsUs) return sanitizeUnit(values.last())
        val baseIndex = (ptsUs / hopUs).toInt()
        val fraction = (ptsUs % hopUs).toFloat() / hopUs.toFloat()
        val a = sanitizeUnit(values[baseIndex])
        val b = sanitizeUnit(values[baseIndex + 1])
        return sanitizeUnit(a + (b - a) * fraction)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioEnvelope) return false
        return hopUs == other.hopUs && values.contentEquals(other.values)
    }

    override fun hashCode(): Int = 31 * hopUs.hashCode() + values.contentHashCode()
}

/** Result of [BeatDetector.analyzePcm16]. */
data class BeatAnalysisResult(
    val beatPtsUs: List<Long>,
    val bpm: Float,
    val envelope: AudioEnvelope,
)

/**
 * Pure-JVM onset / beat detector: per-frame RMS + positive flux, adaptive
 * local-mean thresholding, and median inter-onset BPM estimation.
 * Zero android.* imports; no I/O.
 */
object BeatDetector {
    const val DEFAULT_FRAME_SIZE: Int = 1024
    const val DEFAULT_HOP_SIZE: Int = 512

    private const val LOCAL_WINDOW_HOPS: Int = 8
    private const val NOISE_FLOOR: Float = 1e-4f
    private const val MAX_RMS_EPSILON: Float = 1e-4f

    private val EMPTY_RESULT =
        BeatAnalysisResult(
            beatPtsUs = emptyList(),
            bpm = 0f,
            envelope = AudioEnvelope(1L, FloatArray(0)),
        )

    /**
     * Analyzes interleaved 16-bit PCM. [channels] >= 1; [sampleRate] > 0.
     * Returns an empty result for empty/too-short buffers. [sensitivity] is
     * coerced to `0f..1f`; [minSpacingMs] is coerced to at least 50 ms.
     */
    fun analyzePcm16(
        pcm: ShortArray,
        sampleRate: Int,
        channels: Int = 1,
        sensitivity: Float = 0.5f,
        minSpacingMs: Int = 250,
    ): BeatAnalysisResult {
        require(sampleRate > 0) { "sampleRate must be > 0" }
        require(channels >= 1) { "channels must be >= 1" }
        if (pcm.isEmpty()) return EMPTY_RESULT

        val frameSize = DEFAULT_FRAME_SIZE
        val hopSize = DEFAULT_HOP_SIZE
        val hopUs = (hopSize.toLong() * 1_000_000L) / sampleRate
        if (hopUs <= 0L) return EMPTY_RESULT

        val mono = downmixToMono(pcm, channels)
        if (mono.size < frameSize) return EMPTY_RESULT

        val frameCount = 1 + (mono.size - frameSize) / hopSize
        if (frameCount <= 0) return EMPTY_RESULT

        val rms = FloatArray(frameCount)
        for (i in 0 until frameCount) {
            val frameStart = i * hopSize
            var sumSquares = 0.0
            for (j in 0 until frameSize) {
                val s = mono[frameStart + j]
                sumSquares += (s * s).toDouble()
            }
            rms[i] = sqrt(sumSquares / frameSize).toFloat()
        }

        val flux = FloatArray(frameCount)
        flux[0] = maxOf(0f, rms[0])
        for (i in 1 until frameCount) {
            flux[i] = maxOf(0f, rms[i] - rms[i - 1])
        }

        val maxRms = rms.maxOrNull() ?: 0f
        val normalizedRms =
            if (maxRms < MAX_RMS_EPSILON) {
                FloatArray(frameCount)
            } else {
                FloatArray(frameCount) { i -> (rms[i] / maxRms).coerceIn(0f, 1f) }
            }
        val envelope = AudioEnvelope(hopUs = hopUs, values = normalizedRms)

        val sensitivityClamped = sanitizeUnit(sensitivity, fallback = 0.5f)
        val multiplier = 2.4f - sensitivityClamped * 1.4f
        val minSpacingUs = minSpacingMs.coerceAtLeast(50).toLong() * 1_000L

        val candidates = mutableListOf<Int>()
        for (i in flux.indices) {
            val windowStart = maxOf(0, i - LOCAL_WINDOW_HOPS)
            val windowEnd = minOf(flux.size - 1, i + LOCAL_WINDOW_HOPS)
            var localSum = 0f
            for (j in windowStart..windowEnd) localSum += flux[j]
            val localMean = localSum / (windowEnd - windowStart + 1)
            val threshold = localMean * multiplier + NOISE_FLOOR
            val left = if (i > 0) flux[i - 1] else 0f
            val right = if (i < flux.size - 1) flux[i + 1] else 0f
            val isLocalPeak = flux[i] >= left && flux[i] > right
            if (flux[i] > threshold && flux[i] > 0f && isLocalPeak) candidates.add(i)
        }

        val beatPtsUs = mutableListOf<Long>()
        var lastBeatPtsUs = Long.MIN_VALUE
        for (i in candidates) {
            val ptsUs = i.toLong() * hopUs
            if (beatPtsUs.isEmpty() || ptsUs - lastBeatPtsUs >= minSpacingUs) {
                beatPtsUs.add(ptsUs)
                lastBeatPtsUs = ptsUs
            }
        }

        val bpm = estimateBpm(beatPtsUs)
        return BeatAnalysisResult(beatPtsUs = beatPtsUs, bpm = bpm, envelope = envelope)
    }

    private fun downmixToMono(
        pcm: ShortArray,
        channels: Int,
    ): FloatArray {
        val sampleCount = pcm.size / channels
        if (sampleCount <= 0) return FloatArray(0)
        val mono = FloatArray(sampleCount)
        for (i in 0 until sampleCount) {
            var acc = 0f
            val base = i * channels
            for (c in 0 until channels) acc += pcm[base + c] / 32768f
            mono[i] = acc / channels
        }
        return mono
    }

    private fun estimateBpm(beatPtsUs: List<Long>): Float {
        if (beatPtsUs.size < 2) return 0f
        val intervals = mutableListOf<Long>()
        for (i in 1 until beatPtsUs.size) {
            val ioiUs = beatPtsUs[i] - beatPtsUs[i - 1]
            if (ioiUs > 0L) intervals.add(ioiUs)
        }
        if (intervals.isEmpty()) return 0f
        intervals.sort()
        val mid = intervals.size / 2
        val medianIoiUs =
            if (intervals.size % 2 == 1) {
                intervals[mid]
            } else {
                val lo = intervals[mid - 1]
                val hi = intervals[mid]
                lo + (hi - lo) / 2L
            }
        if (medianIoiUs <= 0L) return 0f
        return 60_000_000f / medianIoiUs
    }
}
