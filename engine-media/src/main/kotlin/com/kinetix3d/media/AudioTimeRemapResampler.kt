/*
 * Kinetix3D Studio — engine-media
 * Pure-JVM audio time-remap evaluation plus the zero-allocation stereo
 * resampler ring for reversed chunks and speed ramps.
 */

package com.kinetix3d.media

import com.kinetix3d.evaluator.SpeedRampIntegrator
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.TimeRemapSpec
import kotlin.math.abs
import kotlin.math.ceil

/** Interpolation kernel used by [AudioTimeRemapResampler]. */
enum class ResampleQuality { LINEAR, CUBIC }

/**
 * Maps a timeline playhead inside a clip segment to its source timestamp,
 * honouring [TimeRemapSpec.ConstantRate] / [TimeRemapSpec.VelocityBezierCurve]
 * and reversed playback. 1:1 parity with engine-render's
 * `ClipTimeRemapEvaluator.evaluateSegmentSourcePtsUs`, without depending on
 * `:engine-render` (engine-media only links `:core-model` + `:core-evaluator`).
 */
object AudioTimeRemapEvaluator {
    const val MIN_RATE: Double = 0.05
    const val MAX_RATE: Double = 16.0

    private const val RATE_DELTA_US = 1_000L
    private const val IDENTITY_RATE_EPSILON = 1e-4f

    /**
     * Lock-free single-entry cache of the last (curve, integrator) pair so the
     * audio path does not rebuild a [SpeedRampIntegrator] per block.
     */
    @Volatile private var cachedRamp: Pair<KeyframeCurve<Float>, SpeedRampIntegrator>? = null

    /**
     * Maps [playheadUs] inside `[timelineInUs, timelineOutUs]` to the original
     * source timestamp for a segment with source range `[sourceInUs, sourceOutUs]`.
     * Freeze-frame fast path: a degenerate source range returns [sourceInUs].
     */
    fun evaluateSourcePtsUs(
        timelineInUs: Long,
        timelineOutUs: Long,
        sourceInUs: Long,
        sourceOutUs: Long,
        timeRemap: TimeRemapSpec,
        reversed: Boolean,
        playheadUs: Long,
    ): Long {
        if (sourceOutUs <= sourceInUs) return sourceInUs
        val durationUs = (timelineOutUs - timelineInUs).coerceAtLeast(1L)
        val progress =
            ((playheadUs - timelineInUs).toDouble() / durationUs.toDouble())
                .coerceIn(0.0, 1.0)
                .toFloat()
        val sourceSpanUs = (sourceOutUs - sourceInUs).coerceAtLeast(0L)
        val mappedOffsetUs =
            when (val remap = timeRemap) {
                is TimeRemapSpec.ConstantRate -> {
                    val safeRate = if (remap.rate.isFinite() && remap.rate > 0f) remap.rate.toDouble() else 1.0
                    ((playheadUs - timelineInUs).coerceAtLeast(0L) * safeRate).toLong().coerceIn(0L, sourceSpanUs)
                }

                is TimeRemapSpec.VelocityBezierCurve -> {
                    val curve = remap.curve
                    if (curve.keyframes.size < 2) {
                        (progress.toDouble() * sourceSpanUs.toDouble()).toLong().coerceIn(0L, sourceSpanUs)
                    } else {
                        val cached = cachedRamp
                        val integrator =
                            if (cached != null && cached.first == curve) {
                                cached.second
                            } else {
                                SpeedRampIntegrator.fromCurve(curve).also { cachedRamp = curve to it }
                            }
                        integrator.sourceTimeUs(progress, sourceSpanUs)
                    }
                }
            }
        return if (reversed) {
            (sourceOutUs - mappedOffsetUs).coerceIn(sourceInUs, sourceOutUs)
        } else {
            (sourceInUs + mappedOffsetUs).coerceIn(sourceInUs, sourceOutUs)
        }
    }

    /**
     * Instantaneous playback rate (source seconds per timeline second) at
     * [playheadUs]. Constant rates clamp to [MIN_RATE]..[MAX_RATE]; bezier curves
     * use a central difference over [RATE_DELTA_US] clamped inside the segment.
     */
    fun instantaneousRateAt(
        timelineInUs: Long,
        timelineOutUs: Long,
        sourceInUs: Long,
        sourceOutUs: Long,
        timeRemap: TimeRemapSpec,
        playheadUs: Long,
    ): Double =
        when (timeRemap) {
            is TimeRemapSpec.ConstantRate -> {
                val safeRate = if (timeRemap.rate.isFinite() && timeRemap.rate > 0f) timeRemap.rate.toDouble() else 1.0
                safeRate.coerceIn(MIN_RATE, MAX_RATE)
            }

            is TimeRemapSpec.VelocityBezierCurve -> {
                val sourceSpanUs = (sourceOutUs - sourceInUs).coerceAtLeast(0L)
                if (sourceSpanUs == 0L) {
                    1.0
                } else {
                    val lowUs = minOf(timelineInUs, timelineOutUs)
                    val highUs = maxOf(timelineInUs, timelineOutUs)
                    val fromUs = (playheadUs - RATE_DELTA_US).coerceIn(lowUs, highUs)
                    val toUs = (playheadUs + RATE_DELTA_US).coerceIn(lowUs, highUs)
                    val spanUs = toUs - fromUs
                    if (spanUs <= 0L) {
                        1.0
                    } else {
                        val fromSourceUs =
                            evaluateSourcePtsUs(
                                timelineInUs = timelineInUs,
                                timelineOutUs = timelineOutUs,
                                sourceInUs = sourceInUs,
                                sourceOutUs = sourceOutUs,
                                timeRemap = timeRemap,
                                reversed = false,
                                playheadUs = fromUs,
                            )
                        val toSourceUs =
                            evaluateSourcePtsUs(
                                timelineInUs = timelineInUs,
                                timelineOutUs = timelineOutUs,
                                sourceInUs = sourceInUs,
                                sourceOutUs = sourceOutUs,
                                timeRemap = timeRemap,
                                reversed = false,
                                playheadUs = toUs,
                            )
                        (abs(toSourceUs - fromSourceUs).toDouble() / spanUs.toDouble())
                            .coerceIn(MIN_RATE, MAX_RATE)
                    }
                }
            }
        }

    /** True when [timeRemap] is a constant 1x rate (bit-exact passthrough eligible). */
    fun isIdentityRate(timeRemap: TimeRemapSpec): Boolean =
        timeRemap is TimeRemapSpec.ConstantRate && abs(timeRemap.rate - 1f) < IDENTITY_RATE_EPSILON
}

/**
 * Fixed-capacity interleaved-stereo ring with a fractional read cursor for
 * speed-ramped and reversed playback. Every buffer is allocated in the
 * constructor, so steady-state pushing and resampling never allocate.
 */
class AudioTimeRemapResampler(
    capacityFrames: Int = DEFAULT_CAPACITY_FRAMES,
    private val quality: ResampleQuality = ResampleQuality.CUBIC,
) {
    companion object {
        /** 49,152 frames = 1,024 ms @ 48 kHz (384 KB interleaved stereo). */
        const val DEFAULT_CAPACITY_FRAMES: Int = 49_152
        const val MAX_CAPACITY_FRAMES: Int = 1_048_576
        const val MIN_RATE: Double = 0.05
        const val MAX_RATE: Double = 16.0
        private const val CHANNELS = 2
        private const val RATE_EVAL_FRAMES = 64
    }

    private val capacity: Int = capacityFrames.coerceIn(4, MAX_CAPACITY_FRAMES)
    private val buf = FloatArray(capacity * CHANNELS)
    private var headFrame = 0
    private var bufferedFrames = 0
    private var fracPos = 0.0
    private var prevL = 0f
    private var prevR = 0f

    /** Frames currently buffered for resampling. */
    val availableInputFrames: Int get() = bufferedFrames

    /** Frames that can still be pushed before the ring is full. */
    fun freeInputFrames(): Int = capacity - bufferedFrames

    /** Heap footprint of the ring in bytes (49,152 frames -> 393,216 bytes). */
    fun estimatedBytes(): Long = buf.size.toLong() * 4L

    /** Clears the ring and the fractional cursor; used on seek. */
    fun reset() {
        headFrame = 0
        bufferedFrames = 0
        fracPos = 0.0
        prevL = 0f
        prevR = 0f
    }

    /**
     * Appends [frameCount] interleaved stereo frames from [src], clamping
     * non-finite samples to 0f and copying only what fits. Returns frames pushed.
     */
    fun pushStereoFrames(
        src: FloatArray,
        srcOffsetFloats: Int = 0,
        frameCount: Int,
    ): Int {
        val offset = srcOffsetFloats.coerceIn(0, src.size)
        val frames = minOf(frameCount.coerceAtLeast(0), freeInputFrames(), (src.size - offset) / CHANNELS)
        var write = (headFrame + bufferedFrames) % capacity
        var read = offset
        repeat(frames) {
            buf[write * CHANNELS] = sanitize(src[read])
            buf[write * CHANNELS + 1] = sanitize(src[read + 1])
            read += CHANNELS
            write++
            if (write == capacity) write = 0
        }
        bufferedFrames += frames
        return frames
    }

    /**
     * Reverses stereo frame pairs (L,R) in place inside [src] - never swapping
     * L with R - then pushes them into the ring.
     */
    fun pushReversedChunk(
        src: FloatArray,
        frameCount: Int,
    ): Int {
        val frames = frameCount.coerceAtLeast(0).coerceAtMost(src.size / CHANNELS)
        var low = 0
        var high = frames - 1
        while (low < high) {
            val lowL = src[low * CHANNELS]
            val lowR = src[low * CHANNELS + 1]
            src[low * CHANNELS] = src[high * CHANNELS]
            src[low * CHANNELS + 1] = src[high * CHANNELS + 1]
            src[high * CHANNELS] = lowL
            src[high * CHANNELS + 1] = lowR
            low++
            high--
        }
        return pushStereoFrames(src, 0, frames)
    }

    /** Upper bound of input frames needed to produce [outFrames] at [maxRate]. */
    fun sourceFramesNeeded(
        outFrames: Int,
        maxRate: Double,
    ): Int {
        val safeRate = sanitizeRate(maxRate)
        val lookahead = if (quality == ResampleQuality.CUBIC) 3 else 2
        val needed = ceil(outFrames.coerceAtLeast(0).toDouble() * safeRate) + lookahead.toDouble()
        return if (needed >= Int.MAX_VALUE.toDouble()) Int.MAX_VALUE else needed.toInt()
    }

    /**
     * Pulls up to [maxOutFrames] stereo frames at [rate] source frames per output
     * frame; [endOfStream] drains the tail by clamping the interpolation indices.
     */
    fun resampleOut(
        dst: FloatArray,
        dstOffsetFloats: Int = 0,
        maxOutFrames: Int,
        rate: Double,
        endOfStream: Boolean = false,
    ): Int {
        val safeRate = sanitizeRate(rate)
        val offset = dstOffsetFloats.coerceIn(0, dst.size)
        val maxFrames = minOf(maxOutFrames.coerceAtLeast(0), (dst.size - offset) / CHANNELS)
        val lookahead = if (quality == ResampleQuality.CUBIC) 2 else 1
        var written = 0
        while (written < maxFrames) {
            while (fracPos >= 1.0 && bufferedFrames > 0) {
                fracPos -= 1.0
                consumeHead()
            }
            if (bufferedFrames == 0) break
            if (!endOfStream && bufferedFrames - 1 < lookahead) break
            val i1 = headFrame
            val i2 = if (bufferedFrames > 1) nextIndex(i1) else i1
            val i3 = if (bufferedFrames > 2) nextIndex(i2) else i2
            val l1 = buf[i1 * CHANNELS]
            val r1 = buf[i1 * CHANNELS + 1]
            val l2 = buf[i2 * CHANNELS]
            val r2 = buf[i2 * CHANNELS + 1]
            if (quality == ResampleQuality.CUBIC) {
                val l3 = buf[i3 * CHANNELS]
                val r3 = buf[i3 * CHANNELS + 1]
                val t = fracPos
                val t2 = t * t
                val t3 = t2 * t
                val w0 = 0.5 * (-t + 2.0 * t2 - t3)
                val w1 = 0.5 * (2.0 - 5.0 * t2 + 3.0 * t3)
                val w2 = 0.5 * (t + 4.0 * t2 - 3.0 * t3)
                val w3 = 0.5 * (-t2 + t3)
                dst[offset + written * CHANNELS] = (w0 * prevL + w1 * l1 + w2 * l2 + w3 * l3).toFloat()
                dst[offset + written * CHANNELS + 1] = (w0 * prevR + w1 * r1 + w2 * r2 + w3 * r3).toFloat()
            } else {
                val t = fracPos.toFloat()
                dst[offset + written * CHANNELS] = l1 + (l2 - l1) * t
                dst[offset + written * CHANNELS + 1] = r1 + (r2 - r1) * t
            }
            written++
            fracPos += safeRate
            while (fracPos >= 1.0 && bufferedFrames > 0) {
                fracPos -= 1.0
                consumeHead()
            }
        }
        return written
    }

    /**
     * Ramped playback: re-evaluates the instantaneous rate every 64 output
     * frames and linearly interpolates it across each sub-block.
     */
    @Suppress("LongParameterList")
    fun resampleOutRamped(
        dst: FloatArray,
        dstOffsetFloats: Int = 0,
        maxOutFrames: Int,
        timelineStartUs: Long,
        timelineInUs: Long,
        timelineOutUs: Long,
        sourceInUs: Long,
        sourceOutUs: Long,
        timeRemap: TimeRemapSpec,
        sampleRateHz: Int = StreamingMultiTrackMixer.SAMPLE_RATE_HZ,
        endOfStream: Boolean = false,
    ): Int {
        val rateHz = if (sampleRateHz > 0) sampleRateHz else StreamingMultiTrackMixer.SAMPLE_RATE_HZ
        var written = 0
        val maxFrames = maxOutFrames.coerceAtLeast(0)
        while (written < maxFrames) {
            val blockFrames = minOf(RATE_EVAL_FRAMES, maxFrames - written)
            val blockStartUs = timelineStartUs + written * 1_000_000L / rateHz
            val blockEndUs = blockStartUs + blockFrames * 1_000_000L / rateHz
            val rateStart =
                AudioTimeRemapEvaluator.instantaneousRateAt(
                    timelineInUs = timelineInUs,
                    timelineOutUs = timelineOutUs,
                    sourceInUs = sourceInUs,
                    sourceOutUs = sourceOutUs,
                    timeRemap = timeRemap,
                    playheadUs = blockStartUs,
                )
            val rateEnd =
                AudioTimeRemapEvaluator.instantaneousRateAt(
                    timelineInUs = timelineInUs,
                    timelineOutUs = timelineOutUs,
                    sourceInUs = sourceInUs,
                    sourceOutUs = sourceOutUs,
                    timeRemap = timeRemap,
                    playheadUs = blockEndUs,
                )
            for (index in 0 until blockFrames) {
                val fraction = if (blockFrames <= 1) 0.0 else index.toDouble() / blockFrames.toDouble()
                val rate = rateStart + (rateEnd - rateStart) * fraction
                val produced = resampleOut(dst, dstOffsetFloats + written * CHANNELS, 1, rate, endOfStream)
                if (produced == 0) return written
                written++
            }
        }
        return written
    }

    private fun consumeHead() {
        prevL = buf[headFrame * CHANNELS]
        prevR = buf[headFrame * CHANNELS + 1]
        headFrame++
        if (headFrame == capacity) headFrame = 0
        bufferedFrames--
    }

    private fun nextIndex(index: Int): Int = if (index + 1 == capacity) 0 else index + 1

    private fun sanitizeRate(rate: Double): Double =
        if (!rate.isFinite() || rate <= 0.0) 1.0 else rate.coerceIn(MIN_RATE, MAX_RATE)

    private fun sanitize(value: Float): Float = if (value.isFinite()) value else 0f
}
