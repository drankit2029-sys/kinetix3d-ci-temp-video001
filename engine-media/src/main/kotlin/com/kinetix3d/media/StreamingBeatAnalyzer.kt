package com.kinetix3d.media

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import kotlinx.coroutines.CancellationException
import java.io.FileDescriptor
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Per-band normalized RMS envelopes on a shared hop grid. */
data class ThreeBandEnvelope(
    val bass: AudioEnvelope,
    val mid: AudioEnvelope,
    val high: AudioEnvelope,
)

/** Result of streaming beat analysis. [hasAudioTrack] is false only when no audio track was found. */
data class StreamingBeatResult(
    val beatPtsUs: List<Long>,
    val bpm: Float,
    val envelope: AudioEnvelope,
    val threeBandEnvelope: ThreeBandEnvelope,
    val hasAudioTrack: Boolean = true,
) {
    /** Alias for [threeBandEnvelope]. */
    val threeBand: ThreeBandEnvelope get() = threeBandEnvelope
}

/** RBJ biquad (direct-form-I). Pure JVM; coefficients are pre-normalized by a0. */
internal class BiquadFilter(
    private val b0: Float,
    private val b1: Float,
    private val b2: Float,
    private val a1: Float,
    private val a2: Float,
) {
    private var x1 = 0f
    private var x2 = 0f
    private var y1 = 0f
    private var y2 = 0f

    fun process(input: Float): Float {
        val safeInput = if (input.isFinite()) input else 0f
        val output = b0 * safeInput + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1
        x1 = safeInput
        y2 = y1
        y1 = output
        return output
    }

    companion object {
        private const val DEFAULT_Q = 0.7071f

        private fun safeCutoff(
            sampleRate: Int,
            cutoffHz: Float,
            fallbackHz: Float,
        ): Float {
            val sr = sampleRate.coerceAtLeast(8_000)
            val finite = if (cutoffHz.isFinite()) cutoffHz else fallbackHz
            return finite.coerceIn(20f, sr * 0.45f)
        }

        private fun safeQ(q: Float): Float =
            if (q.isFinite() && q > 0f) q.coerceIn(0.1f, 20f) else DEFAULT_Q

        fun lowPass(
            sampleRate: Int,
            cutoffHz: Float = 250f,
            q: Float = DEFAULT_Q,
        ): BiquadFilter {
            val sr = sampleRate.coerceAtLeast(8_000)
            val fc = safeCutoff(sr, cutoffHz, 250f)
            val w0 = (2.0 * PI * fc / sr).toFloat()
            val cosW = cos(w0)
            val safeQVal = safeQ(q)
            val alpha = (sin(w0) / (2.0 * safeQVal)).toFloat()
            val a0 = 1f + alpha
            return BiquadFilter(
                b0 = ((1f - cosW) / 2f) / a0,
                b1 = (1f - cosW) / a0,
                b2 = ((1f - cosW) / 2f) / a0,
                a1 = (-2f * cosW) / a0,
                a2 = (1f - alpha) / a0,
            )
        }

        fun bandPass(
            sampleRate: Int,
            cutoffHz: Float = 1_000f,
            q: Float = DEFAULT_Q,
        ): BiquadFilter {
            val sr = sampleRate.coerceAtLeast(8_000)
            val fc = safeCutoff(sr, cutoffHz, 1_000f)
            val w0 = (2.0 * PI * fc / sr).toFloat()
            val cosW = cos(w0)
            val safeQVal = safeQ(q)
            val alpha = (sin(w0) / (2.0 * safeQVal)).toFloat()
            val a0 = 1f + alpha
            return BiquadFilter(
                b0 = alpha / a0,
                b1 = 0f,
                b2 = -alpha / a0,
                a1 = (-2f * cosW) / a0,
                a2 = (1f - alpha) / a0,
            )
        }

        fun highPass(
            sampleRate: Int,
            cutoffHz: Float = 4_000f,
            q: Float = DEFAULT_Q,
        ): BiquadFilter {
            val sr = sampleRate.coerceAtLeast(8_000)
            val fc = safeCutoff(sr, cutoffHz, 4_000f)
            val w0 = (2.0 * PI * fc / sr).toFloat()
            val cosW = cos(w0)
            val safeQVal = safeQ(q)
            val alpha = (sin(w0) / (2.0 * safeQVal)).toFloat()
            val a0 = 1f + alpha
            return BiquadFilter(
                b0 = ((1f + cosW) / 2f) / a0,
                b1 = -(1f + cosW) / a0,
                b2 = ((1f + cosW) / 2f) / a0,
                a1 = (-2f * cosW) / a0,
                a2 = (1f - alpha) / a0,
            )
        }
    }
}

/** Minimal primitive-backed growable list: zero boxing for per-hop RMS values. */
private class PrimitiveFloatList(
    initialCapacity: Int = 256,
) {
    private var values = FloatArray(initialCapacity.coerceAtLeast(1))
    var size: Int = 0
        private set

    fun add(value: Float) {
        if (size == values.size) values = values.copyOf(values.size * 2)
        values[size++] = value
    }

    operator fun get(index: Int): Float = values[index]

    fun maxOrZero(): Float {
        var max = 0f
        for (i in 0 until size) if (values[i] > max) max = values[i]
        return max
    }
}

/**
 * Pure-JVM streaming core: consumes interleaved PCM in arbitrary chunks, keeps only a fixed
 * [FRAME_SIZE] ring per stream, and emits one hop of full/bass/mid/high RMS every [HOP_SIZE] mono
 * samples. [finish] is a non-destructive snapshot and may be called repeatedly.
 */
class StreamingBeatAccumulator(
    sampleRate: Int,
    channelCount: Int = 1,
) {
    val safeSampleRate: Int = sampleRate.coerceAtLeast(MIN_SAMPLE_RATE)
    val safeChannelCount: Int = channelCount.coerceAtLeast(1)

    val hopUs: Long = (HOP_SIZE.toLong() * 1_000_000L / safeSampleRate).coerceAtLeast(1L)

    var totalMonoSamples: Long = 0L
        private set

    private val bassFilter = BiquadFilter.lowPass(safeSampleRate, cutoffHz = 250f, q = 0.7071f)
    private val midFilter = BiquadFilter.bandPass(safeSampleRate, cutoffHz = 1_000f, q = 0.7071f)
    private val highFilter = BiquadFilter.highPass(safeSampleRate, cutoffHz = 4_000f, q = 0.7071f)

    // Fixed circular rings: the only per-sample storage (4 * FRAME_SIZE floats).
    private val fullRing = FloatArray(FRAME_SIZE)
    private val bassRing = FloatArray(FRAME_SIZE)
    private val midRing = FloatArray(FRAME_SIZE)
    private val highRing = FloatArray(FRAME_SIZE)
    private val fullRmsHops = PrimitiveFloatList()
    private val bassRmsHops = PrimitiveFloatList()
    private val midRmsHops = PrimitiveFloatList()
    private val highRmsHops = PrimitiveFloatList()

    private var pendingFrameSum = 0f
    private var pendingFrameChannels = 0

    private fun feedInterleavedSample(sample: Float) {
        pendingFrameSum += sample
        pendingFrameChannels++
        if (pendingFrameChannels >= safeChannelCount) {
            val mono = pendingFrameSum / safeChannelCount
            pendingFrameSum = 0f
            pendingFrameChannels = 0
            processMonoSample(mono)
        }
    }

    /** Feeds [sampleCount] valid interleaved shorts from [pcm] (frames may split across chunks). */
    fun feedInterleavedPcm16(
        pcm: ShortArray,
        sampleCount: Int,
    ) {
        for (i in 0 until sampleCount.coerceIn(0, pcm.size)) feedInterleavedSample(pcm[i] / 32768f)
    }

    /** Convenience overload feeding all of [pcm]. */
    fun feedInterleavedPcm16(pcm: ShortArray) = feedInterleavedPcm16(pcm, pcm.size)

    /** Feeds unsigned 8-bit PCM: 0x80 -> 0, 0xFF -> +127/128, 0x00 -> -1. */
    fun feedInterleavedPcm8(
        pcm: ByteArray,
        byteCount: Int,
    ) {
        val limit = byteCount.coerceIn(0, pcm.size)
        for (i in 0 until limit) feedInterleavedSample(((pcm[i].toInt() and 0xFF) - 128) / 128f)
    }

    /** Feeds little-endian signed 24-bit packed PCM (3 bytes per sample). */
    fun feedInterleavedPcm24Packed(
        pcm: ByteArray,
        byteCount: Int,
    ) {
        val limit = (byteCount.coerceIn(0, pcm.size) / 3) * 3
        var i = 0
        while (i < limit) {
            var value =
                (pcm[i].toInt() and 0xFF) or
                    ((pcm[i + 1].toInt() and 0xFF) shl 8) or
                    ((pcm[i + 2].toInt() and 0xFF) shl 16)
            if (value and 0x800000 != 0) value -= 0x1000000
            feedInterleavedSample(value / 8_388_608f)
            i += 3
        }
    }

    /** Feeds signed 32-bit PCM. */
    fun feedInterleavedPcm32(
        pcm: IntArray,
        sampleCount: Int,
    ) {
        for (i in 0 until sampleCount.coerceIn(0, pcm.size)) feedInterleavedSample(pcm[i] / 2_147_483_648f)
    }

    /** Feeds float PCM in -1..1, sanitizing non-finite values to silence. */
    fun feedInterleavedPcmFloat(
        pcm: FloatArray,
        sampleCount: Int,
    ) {
        val limit = sampleCount.coerceIn(0, pcm.size)
        for (i in 0 until limit) {
            val value = pcm[i]
            feedInterleavedSample(if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f)
        }
    }

    private fun processMonoSample(mono: Float) {
        val bass = bassFilter.process(mono)
        val mid = midFilter.process(mono)
        val high = highFilter.process(mono)
        val pos = (totalMonoSamples % FRAME_SIZE).toInt()
        fullRing[pos] = mono
        bassRing[pos] = bass
        midRing[pos] = mid
        highRing[pos] = high
        totalMonoSamples++
        if (totalMonoSamples >= FRAME_SIZE &&
            (totalMonoSamples - FRAME_SIZE) % HOP_SIZE.toLong() == 0L
        ) {
            emitHop()
        }
    }

    private fun emitHop() {
        fullRmsHops.add(ringRms(fullRing))
        bassRmsHops.add(ringRms(bassRing))
        midRmsHops.add(ringRms(midRing))
        highRmsHops.add(ringRms(highRing))
    }

    private fun ringRms(ring: FloatArray): Float {
        var sumSquares = 0.0
        for (value in ring) sumSquares += (value * value).toDouble()
        return sqrt(sumSquares / FRAME_SIZE).toFloat()
    }

    fun finish(
        sensitivity: Float = 0.5f,
        minSpacingMs: Int = 250,
    ): StreamingBeatResult {
        val hopCount = fullRmsHops.size
        val emptyBand =
            ThreeBandEnvelope(
                bass = AudioEnvelope(hopUs, FloatArray(0)),
                mid = AudioEnvelope(hopUs, FloatArray(0)),
                high = AudioEnvelope(hopUs, FloatArray(0)),
            )
        if (hopCount == 0) {
            return StreamingBeatResult(
                beatPtsUs = emptyList(),
                bpm = 0f,
                envelope = AudioEnvelope(hopUs, FloatArray(0)),
                threeBandEnvelope = emptyBand,
                hasAudioTrack = totalMonoSamples > 0L,
            )
        }

        val maxFullRms = fullRmsHops.maxOrZero()
        val silent = maxFullRms < MAX_RMS_EPSILON

        fun normalized(source: PrimitiveFloatList): FloatArray {
            if (silent) return FloatArray(hopCount)
            return FloatArray(hopCount) { i -> (source[i] / maxFullRms).coerceIn(0f, 1f) }
        }

        val envelope = AudioEnvelope(hopUs, normalized(fullRmsHops))
        val threeBand =
            ThreeBandEnvelope(
                bass = AudioEnvelope(hopUs, normalized(bassRmsHops)),
                mid = AudioEnvelope(hopUs, normalized(midRmsHops)),
                high = AudioEnvelope(hopUs, normalized(highRmsHops)),
            )
        if (silent) {
            return StreamingBeatResult(emptyList(), 0f, envelope, threeBand, hasAudioTrack = true)
        }

        // Weighted positive energy flux: 0.55*bass + 0.30*full + 0.15*high.
        val flux = FloatArray(hopCount)
        flux[0] = 0.55f * bassRmsHops[0] + 0.30f * fullRmsHops[0] + 0.15f * highRmsHops[0]
        for (i in 1 until hopCount) {
            flux[i] =
                0.55f * maxOf(0f, bassRmsHops[i] - bassRmsHops[i - 1]) +
                0.30f * maxOf(0f, fullRmsHops[i] - fullRmsHops[i - 1]) +
                0.15f * maxOf(0f, highRmsHops[i] - highRmsHops[i - 1])
        }

        val safeSensitivity = if (sensitivity.isFinite()) sensitivity.coerceIn(0f, 1f) else 0.5f
        val multiplier = 2.4f - safeSensitivity * 1.4f
        val minSpacingUs = minSpacingMs.coerceAtLeast(50).toLong() * 1_000L
        val beatPtsUs = mutableListOf<Long>()
        var lastBeatPtsUs = Long.MIN_VALUE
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
            if (flux[i] > threshold && flux[i] > 0f && isLocalPeak) {
                val ptsUs = i.toLong() * hopUs
                if (beatPtsUs.isEmpty() || ptsUs - lastBeatPtsUs >= minSpacingUs) {
                    beatPtsUs.add(ptsUs)
                    lastBeatPtsUs = ptsUs
                }
            }
        }

        return StreamingBeatResult(
            beatPtsUs = beatPtsUs,
            bpm = estimateBpm(beatPtsUs),
            envelope = envelope,
            threeBandEnvelope = threeBand,
            hasAudioTrack = true,
        )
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
                intervals[mid - 1] + (intervals[mid] - intervals[mid - 1]) / 2L
            }
        if (medianIoiUs <= 0L) return 0f
        return 60_000_000f / medianIoiUs
    }

    companion object {
        const val FRAME_SIZE: Int = 1024
        const val HOP_SIZE: Int = 512
        const val MIN_SAMPLE_RATE: Int = 8_000
        private const val LOCAL_WINDOW_HOPS: Int = 8
        private const val NOISE_FLOOR: Float = 1e-4f
        private const val MAX_RMS_EPSILON: Float = 1e-4f
    }
}

/** SAF-safe streaming wrapper: chunked [MediaExtractor]/[MediaCodec] decode into a [StreamingBeatAccumulator]. */
object StreamingBeatAnalyzer {
    fun analyze(
        path: String,
        context: Context? = null,
        sensitivity: Float = 0.5f,
        minSpacingMs: Int = 250,
        isCancelled: () -> Boolean = { false },
    ): StreamingBeatResult =
        analyzeInternal(
            configure = { extractor -> WaveformGenerator.configureExtractorSource(extractor, path, context) },
            sensitivity = sensitivity,
            minSpacingMs = minSpacingMs,
            isCancelled = isCancelled,
            label = path,
        )

    fun analyze(
        fileDescriptor: FileDescriptor,
        offset: Long = 0L,
        length: Long = Long.MAX_VALUE,
        sensitivity: Float = 0.5f,
        minSpacingMs: Int = 250,
        isCancelled: () -> Boolean = { false },
    ): StreamingBeatResult =
        analyzeInternal(
            configure = { extractor ->
                if (offset == 0L && length == Long.MAX_VALUE) {
                    extractor.setDataSource(fileDescriptor)
                } else {
                    extractor.setDataSource(fileDescriptor, offset, length)
                }
            },
            sensitivity = sensitivity,
            minSpacingMs = minSpacingMs,
            isCancelled = isCancelled,
            label = "fd:$fileDescriptor",
        )

    private fun analyzeInternal(
        configure: (MediaExtractor) -> Unit,
        sensitivity: Float,
        minSpacingMs: Int,
        isCancelled: () -> Boolean,
        label: String,
    ): StreamingBeatResult {
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        var hasAudioTrack = false
        if (isCancelled()) throw CancellationException("Beat analysis cancelled")
        try {
            val mediaExtractor = MediaExtractor()
            extractor = mediaExtractor
            configure(mediaExtractor)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (index in 0 until mediaExtractor.trackCount) {
                val candidate = mediaExtractor.getTrackFormat(index)
                if (candidate.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                    trackIndex = index
                    format = candidate
                    break
                }
            }
            if (trackIndex < 0 || format == null) return emptyResult(hasAudioTrack = false)
            hasAudioTrack = true
            mediaExtractor.selectTrack(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return emptyResult(hasAudioTrack = true)
            val sampleRate = format.intOrNull(MediaFormat.KEY_SAMPLE_RATE) ?: 0
            val channels = format.intOrNull(MediaFormat.KEY_CHANNEL_COUNT) ?: 1
            var pcmEncoding = resolvePcmEncoding(format.intOrNull(MediaFormat.KEY_PCM_ENCODING))
            var acc = StreamingBeatAccumulator(sampleRate, channels)
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var idleOutputCycles = 0
            var consecutiveNullInputBuffers = 0
            var inputAborted = false
            val scratch = PcmScratch()
            while (!Thread.currentThread().isInterrupted) {
                if (isCancelled()) break
                if (!inputDone) {
                    val inputIndex = decoder.dequeueInputBuffer(DEQUEUE_TIMEOUT_US)
                    if (inputIndex >= 0) {
                        val buffer = decoder.getInputBuffer(inputIndex)
                        val size = if (buffer != null) mediaExtractor.readSampleData(buffer, 0) else 0
                        if (buffer == null) consecutiveNullInputBuffers++ else consecutiveNullInputBuffers = 0
                        val action =
                            TranscoderInputSlotPolicy.decideSlotAction(
                                hasBuffer = buffer != null,
                                sampleSize = size,
                                consecutiveNullBuffers = consecutiveNullInputBuffers,
                            )
                        when (action) {
                            TranscoderInputSlotPolicy.SlotAction.RECLAIM_EMPTY -> {
                                // No buffer for the dequeued slot: return it empty instead
                                // of faking EOS, which would truncate the remaining audio.
                                decoder.queueInputBuffer(inputIndex, 0, 0, 0L, 0)
                            }

                            TranscoderInputSlotPolicy.SlotAction.QUEUE_EOS -> {
                                decoder.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            }

                            TranscoderInputSlotPolicy.SlotAction.QUEUE_EOS_ABORT -> {
                                // Null-buffer cap hit: stop feeding and drain what is queued.
                                inputAborted = true
                                runCatching {
                                    decoder.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                }
                                inputDone = true
                            }

                            TranscoderInputSlotPolicy.SlotAction.QUEUE_SAMPLE -> {
                                val queued =
                                    runCatching {
                                        decoder.queueInputBuffer(
                                            inputIndex,
                                            0,
                                            size,
                                            TranscoderInputSlotPolicy.sanitizePtsUs(mediaExtractor.sampleTime),
                                            0,
                                        )
                                    }
                                if (queued.isSuccess) mediaExtractor.advance() else inputAborted = true
                            }
                        }
                    }
                }
                if (isCancelled()) break
                val outputIndex = decoder.dequeueOutputBuffer(info, DEQUEUE_TIMEOUT_US)
                if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    idleOutputCycles = 0
                    // Re-anchor to the real rate/channels before feeding (HE-AAC/SBR skews BPM 2x).
                    val outputFormat = runCatching { decoder.outputFormat }.getOrNull()
                    if (outputFormat != null) {
                        val newEncoding = outputFormat.intOrNull(MediaFormat.KEY_PCM_ENCODING)
                        if (newEncoding != null) pcmEncoding = resolvePcmEncoding(newEncoding)
                        if (acc.totalMonoSamples == 0L) {
                            val newRate = outputFormat.intOrNull(MediaFormat.KEY_SAMPLE_RATE) ?: acc.safeSampleRate
                            val newChannels =
                                outputFormat.intOrNull(MediaFormat.KEY_CHANNEL_COUNT) ?: acc.safeChannelCount
                            if (newRate.coerceAtLeast(StreamingBeatAccumulator.MIN_SAMPLE_RATE) != acc.safeSampleRate ||
                                newChannels.coerceAtLeast(1) != acc.safeChannelCount
                            ) {
                                acc = StreamingBeatAccumulator(newRate, newChannels)
                            }
                        }
                    }
                } else if (outputIndex >= 0) {
                    idleOutputCycles = 0
                    val buffer = decoder.getOutputBuffer(outputIndex)
                    if (buffer != null && info.size > 0) feedOutputBuffer(buffer, info, pcmEncoding, acc, scratch)
                    decoder.releaseOutputBuffer(outputIndex, false)
                    if (isCancelled()) break
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else if (inputDone && outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    idleOutputCycles++
                    if (BeatDrainLoopPolicy.shouldBreakStalledDrain(inputDone, idleOutputCycles)) {
                        Log.w(TAG, "stalled drain after EOS ($idleOutputCycles idle cycles) for $label")
                        break
                    }
                }
            }
            if (isCancelled() || Thread.currentThread().isInterrupted) {
                throw CancellationException("Beat analysis cancelled")
            }
            if (inputAborted) throw IllegalStateException("Beat analysis input aborted before output EOS")
            return acc.finish(sensitivity = sensitivity, minSpacingMs = minSpacingMs)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor?.release() }
        }
    }

    private fun feedOutputBuffer(
        buffer: java.nio.ByteBuffer,
        info: MediaCodec.BufferInfo,
        pcmEncoding: Int,
        acc: StreamingBeatAccumulator,
        scratch: PcmScratch,
    ) {
        val cap = buffer.capacity()
        if (info.offset < 0 || info.size <= 0 || info.offset >= cap) return
        val safeSize = minOf(info.size.toLong(), cap.toLong() - info.offset.toLong()).toInt()
        val slice = buffer.duplicate()
        slice.clear()
        slice.limit(info.offset + safeSize)
        slice.position(info.offset)
        slice.order(java.nio.ByteOrder.nativeOrder())
        when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_8BIT -> {
                var offset = 0
                while (offset < safeSize) {
                    val chunk = minOf(safeSize - offset, scratch.bytes.size)
                    slice.get(scratch.bytes, 0, chunk)
                    acc.feedInterleavedPcm8(scratch.bytes, chunk)
                    offset += chunk
                }
            }

            AudioFormat.ENCODING_PCM_FLOAT -> {
                val floats = slice.asFloatBuffer()
                while (floats.hasRemaining()) {
                    val chunk = minOf(floats.remaining(), scratch.floats.size)
                    floats.get(scratch.floats, 0, chunk)
                    acc.feedInterleavedPcmFloat(scratch.floats, chunk)
                }
            }

            PCM_32BIT -> {
                val ints = slice.asIntBuffer()
                while (ints.hasRemaining()) {
                    val chunk = minOf(ints.remaining(), scratch.ints.size)
                    ints.get(scratch.ints, 0, chunk)
                    acc.feedInterleavedPcm32(scratch.ints, chunk)
                }
            }

            PCM_24BIT_PACKED -> {
                val usable = (info.size / 3) * 3
                var offset = 0
                while (offset < usable) {
                    val chunk = (minOf(usable - offset, scratch.bytes.size) / 3) * 3
                    if (chunk <= 0) break
                    slice.get(scratch.bytes, 0, chunk)
                    acc.feedInterleavedPcm24Packed(scratch.bytes, chunk)
                    offset += chunk
                }
            }

            else -> {
                val shorts = slice.asShortBuffer()
                while (shorts.hasRemaining()) {
                    val chunk = minOf(shorts.remaining(), scratch.shorts.size)
                    shorts.get(scratch.shorts, 0, chunk)
                    acc.feedInterleavedPcm16(scratch.shorts, chunk)
                }
            }
        }
    }

    /** Reusable decode-side scratch buffers. */
    private class PcmScratch {
        val shorts = ShortArray(4096)
        val bytes = ByteArray(4095)
        val ints = IntArray(2048)
        val floats = FloatArray(2048)
    }

    private fun MediaFormat.intOrNull(key: String): Int? = if (containsKey(key)) getInteger(key) else null

    private fun emptyResult(hasAudioTrack: Boolean): StreamingBeatResult {
        val empty = AudioEnvelope(1L, FloatArray(0))
        return StreamingBeatResult(
            beatPtsUs = emptyList(),
            bpm = 0f,
            envelope = empty,
            threeBandEnvelope = ThreeBandEnvelope(bass = empty, mid = empty, high = empty),
            hasAudioTrack = hasAudioTrack,
        )
    }

    private const val TAG = "KinetixBeatStream"
    private const val DEQUEUE_TIMEOUT_US = 10_000L
}

/** Bounded drain policy for a decoder that never emits output EOS after input EOS. */
object BeatDrainLoopPolicy {
    const val MAX_IDLE_OUTPUT_CYCLES_AFTER_EOS = 250

    fun shouldBreakStalledDrain(
        inputDone: Boolean,
        idleOutputCycles: Int,
        maxIdleCycles: Int = MAX_IDLE_OUTPUT_CYCLES_AFTER_EOS,
    ): Boolean = inputDone && idleOutputCycles >= maxIdleCycles
}

/** Maps a KEY_PCM_ENCODING value (or its absence) to a supported decoding encoding. */
internal fun resolvePcmEncoding(formatEncoding: Int?): Int {
    if (formatEncoding == null) return AudioFormat.ENCODING_PCM_16BIT
    return when (formatEncoding) {
        AudioFormat.ENCODING_PCM_8BIT, AudioFormat.ENCODING_PCM_16BIT, AudioFormat.ENCODING_PCM_FLOAT,
        PCM_24BIT_PACKED, PCM_32BIT,
        -> formatEncoding

        else -> AudioFormat.ENCODING_PCM_16BIT
    }
}

private const val PCM_24BIT_PACKED = 21
private const val PCM_32BIT = 22
