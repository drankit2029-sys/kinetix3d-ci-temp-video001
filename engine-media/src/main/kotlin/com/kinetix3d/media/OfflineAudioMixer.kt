/*
 * Kinetix3D Studio — :engine-media
 *
 * Offline audio mixing for export/stem rendering. Pure-JVM testable helpers
 * (linear PCM resampling to 48 kHz stereo, 5 ms raised-cosine cut crossfades,
 * multi-clip scheduling against original sources) plus an Android
 * MediaExtractor / MediaCodec streaming mixer that processes bounded
 * 2048-frame stereo float blocks and runs the existing Rust DSP chain
 * (KinetixAudioNative.applyEq / applyCompressor / applyGainAndLimit,
 * KINETIX_AUDIO_ABI_VERSION = 4).
 */

package com.kinetix3d.media

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tanh

/** 48 kHz stereo target. */
const val OFFLINE_OUTPUT_SAMPLE_RATE: Int = 48_000

/** Stereo output. */
const val OFFLINE_OUTPUT_CHANNELS: Int = 2

/** Bounded streaming block size in stereo frames (safe on 2 GB Tier-3 & 8 GB phones). */
const val OFFLINE_BLOCK_FRAMES: Int = 2_048

private const val AUDIO_DIAG_TAG = "KinetixAudioDiag"

/** Sign-aware saturating add: never wraps past Long.MAX_VALUE / Long.MIN_VALUE. */
private fun saturatingAdd(
    a: Long,
    b: Long,
): Long =
    try {
        Math.addExact(a, b)
    } catch (_: ArithmeticException) {
        if (b >= 0L) Long.MAX_VALUE else Long.MIN_VALUE
    }

/** Sign-aware saturating subtract: never wraps past Long.MAX_VALUE / Long.MIN_VALUE. */
private fun saturatingSub(
    a: Long,
    b: Long,
): Long =
    try {
        Math.subtractExact(a, b)
    } catch (_: ArithmeticException) {
        if (b < 0L) Long.MAX_VALUE else Long.MIN_VALUE
    }

/** TASK-036 §2.1: input-buffer decision for the offline MediaCodec decode loop. */
enum class OfflineMixerInputAction { RETRY_EMPTY_BUFFER, END_OF_STREAM, QUEUE_SAMPLE, QUEUE_EOS_ABORT }

/** Bounded null-input-buffer guard: a transient null buffer must never be treated as EOF. */
object OfflineMixerInputPolicy {
    /** Consecutive null input-buffer rounds before EOS is queued anyway (64 × 10 ms). */
    const val MAX_NULL_INPUT_BUFFERS: Int = 64

    fun decideInputBufferAction(
        hasBuffer: Boolean,
        sampleSize: Int,
        consecutiveNullBuffers: Int = 0,
    ): OfflineMixerInputAction =
        when {
            !hasBuffer && consecutiveNullBuffers < MAX_NULL_INPUT_BUFFERS -> OfflineMixerInputAction.RETRY_EMPTY_BUFFER
            !hasBuffer -> OfflineMixerInputAction.QUEUE_EOS_ABORT
            sampleSize < 0 -> OfflineMixerInputAction.END_OF_STREAM
            else -> OfflineMixerInputAction.QUEUE_SAMPLE
        }
}

/**
 * Linear PCM resampler from an arbitrary source sample rate and channel count
 * to 48_000 Hz stereo. Mono is upmixed to stereo; >2-channel sources are
 * downmixed to stereo. Pure JVM, no Android.
 */
object OfflineAudioResampler {
    const val OUTPUT_SAMPLE_RATE: Int = OFFLINE_OUTPUT_SAMPLE_RATE
    const val OUTPUT_CHANNELS: Int = OFFLINE_OUTPUT_CHANNELS

    /**
     * Resamples interleaved [input] (length = frames * [sourceChannels]) from
     * [sourceSampleRate] to [outputSampleRate] stereo. Linear interpolation
     * between adjacent source frames; end-of-signal holds the last frame.
     */
    fun resample(
        input: FloatArray,
        sourceSampleRate: Int,
        sourceChannels: Int,
        outputSampleRate: Int = OUTPUT_SAMPLE_RATE,
    ): FloatArray {
        require(sourceChannels > 0) { "sourceChannels must be > 0, got $sourceChannels" }
        require(sourceSampleRate > 0) { "sourceSampleRate must be > 0, got $sourceSampleRate" }
        require(outputSampleRate > 0) { "outputSampleRate must be > 0, got $outputSampleRate" }
        val channels = sourceChannels.coerceAtLeast(1)
        val srcRate = sourceSampleRate.coerceAtLeast(1)
        val dstRate = outputSampleRate.coerceAtLeast(1)
        if (input.isEmpty()) return FloatArray(0)

        val srcFrames = input.size / channels
        if (srcFrames <= 0) return FloatArray(0)

        val outFramesLong =
            if (srcRate == dstRate) {
                srcFrames.toLong()
            } else {
                max(1L, (srcFrames.toLong() * dstRate.toLong()) / srcRate.toLong())
            }
        require(outFramesLong <= Int.MAX_VALUE / OUTPUT_CHANNELS) {
            "Resampled frame count $outFramesLong exceeds Int.MAX_VALUE / $OUTPUT_CHANNELS"
        }
        val outFrames = outFramesLong.toInt()

        // Channel conversion is independent of rate.
        val stereo = toStereo(input, channels, srcFrames)
        val out = FloatArray(outFrames * OUTPUT_CHANNELS)

        val rateRatio = srcRate.toDouble() / dstRate.toDouble()
        for (frame in 0 until outFrames) {
            val srcPos = frame.toDouble() * rateRatio
            val srcFloor = floor(srcPos).toInt().coerceIn(0, srcFrames - 1)
            val srcCeil = min(srcFloor + 1, srcFrames - 1)
            val frac = (srcPos - srcFloor).toFloat()
            val base0 = srcFloor * OUTPUT_CHANNELS
            val base1 = srcCeil * OUTPUT_CHANNELS
            val l0 = stereo[base0]
            val r0 = stereo[base0 + 1]
            val l1 = stereo[base1]
            val r1 = stereo[base1 + 1]
            val outBase = frame * OUTPUT_CHANNELS
            out[outBase] = l0 + (l1 - l0) * frac
            out[outBase + 1] = r0 + (r1 - r0) * frac
        }
        return out
    }

    /** Convenience: resample arbitrary PCM to 48_000 Hz stereo. */
    fun toStereo48k(
        input: FloatArray,
        sourceSampleRate: Int,
        sourceChannels: Int,
    ): FloatArray = resample(input, sourceSampleRate, sourceChannels, OUTPUT_SAMPLE_RATE)

    /** Converts an interleaved multi-channel buffer to interleaved stereo. */
    fun toStereo(
        input: FloatArray,
        channels: Int,
        frames: Int,
    ): FloatArray {
        require(channels > 0) { "channels must be > 0, got $channels" }
        val ch = channels.coerceAtLeast(1)
        val frameCount = min(frames.coerceAtLeast(0), input.size / ch)
        require(frameCount <= Int.MAX_VALUE / OUTPUT_CHANNELS) {
            "Stereo frame count $frameCount exceeds Int.MAX_VALUE / $OUTPUT_CHANNELS"
        }
        val out = FloatArray(frameCount * OUTPUT_CHANNELS)
        for (frame in 0 until frameCount) {
            val base = frame * ch
            val stereo = downmixFrame(input, base, ch)
            out[frame * OUTPUT_CHANNELS] = stereo.first
            out[frame * OUTPUT_CHANNELS + 1] = stereo.second
        }
        return out
    }

    /**
     * Maps one frame's [channels] samples to stereo. mono→stereo upmix;
     * stereo→stereo passthrough; >2-channel downmix folds extra channels
     * equally into both L/R and renormalizes.
     */
    fun downmixFrame(
        input: FloatArray,
        offset: Int,
        channels: Int,
    ): Pair<Float, Float> {
        val ch = channels.coerceAtLeast(1)
        if (offset < 0 || offset + ch > input.size) return 0f to 0f
        return when (ch) {
            1 -> {
                val s = input[offset]
                s to s
            }

            2 -> {
                input[offset] to input[offset + 1]
            }

            else -> {
                val left = input[offset]
                val right = input[offset + 1]
                var extraSum = 0f
                for (i in 2 until ch) extraSum += input[offset + i]
                val extra = extraSum / (ch - 2).toFloat()
                // Preserve L/R base, fold extras into both, renormalize.
                ((left + extra) * 0.5f) to ((right + extra) * 0.5f)
            }
        }
    }
}

/**
 * 5 ms (240-sample at 48 kHz) raised-cosine cut-boundary micro-crossfade.
 * Pure JVM.
 */
object AudioCrossfade {
    const val FADE_MILLIS: Int = 5
    const val FADE_SAMPLES_48K: Int = 240

    /** Samples of crossfade at [outputSampleRate]; 240 at 48 kHz. */
    fun fadeSamples(outputSampleRate: Int = OFFLINE_OUTPUT_SAMPLE_RATE): Int =
        (FADE_MILLIS.toLong() * outputSampleRate.coerceAtLeast(1) / 1_000L).toInt().coerceAtLeast(1)

    /** Raised-cosine weight: 0→1 smoothly, `0.5` at the midpoint. [progress] in 0..1. */
    fun raisedCosine(progress: Float): Float {
        val t = progress.coerceIn(0f, 1f)
        return 0.5f - 0.5f * cos(PI.toFloat() * t)
    }

    /** Weight `w` applied to the incoming segment at [sampleIndex] of [totalSamples]. */
    fun raisedCosineWeight(
        sampleIndex: Int,
        totalSamples: Int,
    ): Float {
        if (totalSamples <= 1) return 1f
        return raisedCosine(sampleIndex.toFloat() / (totalSamples - 1).toFloat())
    }

    /**
     * Overlap-crossfades [first] (end of segment A) against [second] (start of
     * segment B). Both hold [fadeSamples] frames * [channels]; output is the
     * same length, `first * (1 - w) + second * w` with raised-cosine `w`.
     */
    fun crossfade(
        first: FloatArray,
        second: FloatArray,
        fadeSamples: Int = FADE_SAMPLES_48K,
        channels: Int = OFFLINE_OUTPUT_CHANNELS,
    ): FloatArray {
        val ch = channels.coerceAtLeast(1)
        val frames = fadeSamples.coerceAtLeast(1)
        val total = frames * ch
        val out = FloatArray(total)
        val a = if (first.size >= total) first else first.copyOf(total)
        val b = if (second.size >= total) second else second.copyOf(total)
        for (frame in 0 until frames) {
            val w = raisedCosineWeight(frame, frames)
            val inv = 1f - w
            for (c in 0 until ch) {
                val i = frame * ch + c
                out[i] = a[i] * inv + b[i] * w
            }
        }
        return out
    }

    /**
     * Returns a copy of [buffer] with a [fadeSamples]-frame raised-cosine
     * crossfade applied across a cut boundary at [cutIndex] (interleaved
     * [channels]). Blends `fadeSamples` frames before the cut with
     * `fadeSamples` frames after; padding clamps at buffer edges.
     */
    fun applyCutCrossfade(
        buffer: FloatArray,
        cutIndex: Int,
        fadeSamples: Int = FADE_SAMPLES_48K,
        channels: Int = OFFLINE_OUTPUT_CHANNELS,
    ): FloatArray {
        val ch = channels.coerceAtLeast(1)
        val frames = fadeSamples.coerceAtLeast(1)
        val need = frames * ch
        val cut = cutIndex.coerceIn(0, buffer.size)
        val tailStart = max(0, cut - need)
        val tailRaw = buffer.copyOfRange(tailStart, cut)
        val headRaw = buffer.copyOfRange(cut, min(buffer.size, cut + need))

        val tail = FloatArray(need)
        val head = FloatArray(need)
        // Right-align tail before cut; pad left with first available sample.
        if (tailRaw.isNotEmpty()) {
            System.arraycopy(tailRaw, 0, tail, need - tailRaw.size, tailRaw.size)
            val fill = tailRaw[0]
            for (i in 0 until need - tailRaw.size) tail[i] = fill
        }
        // Left-align head after cut; pad right with last available sample.
        if (headRaw.isNotEmpty()) {
            System.arraycopy(headRaw, 0, head, 0, headRaw.size)
            val fill = headRaw[headRaw.size - 1]
            for (i in headRaw.size until need) head[i] = fill
        }

        val blended = crossfade(tail, head, frames, ch)
        val out = buffer.copyOf()
        val outStart = max(0, cut - need)
        val region = min(need, out.size - outStart)
        System.arraycopy(blended, 0, out, outStart, region)
        return out
    }
}

/**
 * Trims decoder lead-in frames that precede the requested seek point
 * (SEEK_TO_PREVIOUS_SYNC starts decoding at the prior keyframe). Pure JVM.
 */
object SeekLeadInTrimmer {
    fun framesToSkip(
        bufferPtsUs: Long,
        seekToUs: Long,
        srcSampleRate: Int,
        decodedFrames: Int,
    ): Int {
        if (decodedFrames <= 0 || srcSampleRate <= 0 || bufferPtsUs >= seekToUs) return 0
        val deltaUs = seekToUs - bufferPtsUs
        val skip = (deltaUs * srcSampleRate.toLong() + 500_000L) / 1_000_000L
        return skip.coerceIn(0L, decodedFrames.toLong()).toInt()
    }
}

/** Integer microsecond ↔ sample-frame mapping shared by the timeline paths. Pure JVM. */
object TimelineFrameClock {
    fun usToFrame(
        us: Long,
        sampleRate: Int,
    ): Long {
        if (us <= 0L || sampleRate <= 0) return 0L
        return (us * sampleRate.toLong() + 500_000L) / 1_000_000L
    }

    fun segmentFrameCount(
        outputStartUs: Long,
        outputEndUs: Long,
        sampleRate: Int,
    ): Long = (usToFrame(outputEndUs, sampleRate) - usToFrame(outputStartUs, sampleRate)).coerceAtLeast(0L)

    /** Exact frame count of `[startUs, endUs)` at [sampleRate] (0 when empty/reversed). */
    fun rangeFrameCount(
        startUs: Long,
        endUs: Long,
        sampleRate: Int,
    ): Long = segmentFrameCount(startUs, endUs, sampleRate)

    /** Inverse of [usToFrame] without per-block accumulation: µs offset of frame [frames]. */
    fun framesToUs(
        frames: Long,
        sampleRate: Int,
    ): Long {
        if (frames <= 0L || sampleRate <= 0) return 0L
        return frames * 1_000_000L / sampleRate.toLong()
    }

    /**
     * Lazy exact block sizes covering [totalFrames]: full [blockFrames] blocks
     * plus a final partial block of `totalFrames % blockFrames` (never another
     * full block). Summing the sequence always yields exactly [totalFrames].
     */
    fun blockFrameCounts(
        totalFrames: Long,
        blockFrames: Int,
    ): Sequence<Int> =
        sequence {
            var remaining = totalFrames.coerceAtLeast(0L)
            val block = blockFrames.coerceAtLeast(1).toLong()
            while (remaining > 0L) {
                val take = minOf(remaining, block)
                yield(take.toInt())
                remaining -= take
            }
        }
}

/** One original-source audio clip for offline scheduling. */
data class AudioClipSource(
    val clipId: String,
    val sourcePath: String,
    val timelineInUs: Long,
    val timelineOutUs: Long,
    val sourceInUs: Long = 0L,
    /** Source end µs; <= sourceInUs means unspecified (don't clamp). */
    val sourceOutUs: Long = 0L,
    val gain: Float = 1.0f,
    val reversed: Boolean = false,
)

/** One resolved active audio segment inside a render window. */
data class AudioSegment(
    val clipId: String,
    val sourcePath: String,
    /** Absolute timeline start (µs), clipped to the window. */
    val timelineStartUs: Long,
    /** Absolute timeline end (µs), clipped to the window. */
    val timelineEndUs: Long,
    /** Segment start relative to the render window start (µs). */
    val outputStartUs: Long,
    /** Segment end relative to the render window start (µs). */
    val outputEndUs: Long,
    /** Source position (µs) of [timelineStartUs]. */
    val sourceStartUs: Long,
    /** Source position (µs) of [timelineEndUs]. */
    val sourceEndUs: Long,
    val gain: Float,
)

/**
 * Resolves active audio segments inside `[startUs, startUs + rangeUs]`,
 * enforcing original-source resolution (never a proxy) per segment via
 * [ProxyDecisionPolicy.assertNotProxyPath]. Pure JVM.
 */
object MultiClipAudioPlan {
    fun resolve(
        clips: List<AudioClipSource>,
        startUs: Long,
        rangeUs: Long,
    ): List<AudioSegment> {
        val windowStart = startUs
        val windowEnd = saturatingAdd(startUs, rangeUs.coerceAtLeast(0L))
        if (windowEnd <= windowStart) return emptyList()

        val segments = ArrayList<AudioSegment>()
        for (clip in clips) {
            if (clip.timelineOutUs <= windowStart) continue
            if (clip.timelineInUs >= windowEnd) continue

            // Original-source resolution: reject proxy paths for audio.
            ProxyDecisionPolicy.assertNotProxyPath(clip.sourcePath, "audio")

            val clipLenUs = saturatingSub(clip.timelineOutUs, clip.timelineInUs)
            if (clipLenUs <= 0L) continue

            val overlapStart = max(clip.timelineInUs, windowStart)
            val overlapEnd = min(clip.timelineOutUs, windowEnd)
            if (overlapStart >= overlapEnd) continue

            val effectiveSourceOut =
                if (clip.sourceOutUs > clip.sourceInUs) {
                    clip.sourceOutUs
                } else {
                    saturatingAdd(clip.sourceInUs, clipLenUs)
                }

            val offsetIn = saturatingSub(overlapStart, clip.timelineInUs)
            val offsetOut = saturatingSub(overlapEnd, clip.timelineInUs)
            val sourceStart: Long
            val sourceEnd: Long
            if (clip.reversed) {
                sourceStart = saturatingSub(effectiveSourceOut, offsetOut).coerceAtLeast(clip.sourceInUs)
                sourceEnd = saturatingSub(effectiveSourceOut, offsetIn).coerceAtMost(effectiveSourceOut)
            } else {
                sourceStart = saturatingAdd(clip.sourceInUs, offsetIn).coerceAtMost(effectiveSourceOut)
                sourceEnd = saturatingAdd(clip.sourceInUs, offsetOut).coerceAtMost(effectiveSourceOut)
            }

            segments.add(
                AudioSegment(
                    clipId = clip.clipId,
                    sourcePath = clip.sourcePath,
                    timelineStartUs = overlapStart,
                    timelineEndUs = overlapEnd,
                    outputStartUs = saturatingSub(overlapStart, windowStart),
                    outputEndUs = saturatingSub(overlapEnd, windowStart),
                    sourceStartUs = sourceStart,
                    sourceEndUs = sourceEnd,
                    gain = clip.gain,
                ),
            )
        }
        segments.sortBy { it.timelineStartUs }
        return segments
    }
}

/**
 * Android streaming offline mixer. Decodes original-source audio with
 * MediaExtractor / MediaCodec, emits bounded [OFFLINE_BLOCK_FRAMES]-frame
 * stereo float blocks at 48 kHz, applies per-clip gain + 5 ms raised-cosine
 * cut crossfades, and runs KinetixAudioNative.applyEq / applyCompressor /
 * applyGainAndLimit (KINETIX_AUDIO_ABI_VERSION = 4 preserved).
 */
class OfflineAudioMixer(
    private val outputSampleRate: Int = OFFLINE_OUTPUT_SAMPLE_RATE,
    private val eqLowDb: Float = 0f,
    private val eqMidDb: Float = 0f,
    private val eqHighDb: Float = 0f,
    private val compressorThreshold: Float = 0.7f,
    private val compressorRatio: Float = 4f,
    private val compressorAttackSeconds: Float = 0.01f,
    private val compressorReleaseSeconds: Float = 0.1f,
    private val outputLimit: Float = 0.98f,
    private val blockFrames: Int = OFFLINE_BLOCK_FRAMES,
    /** Android context for SAF `content://` sources (null in pure-JVM tests). */
    private val context: android.content.Context? = null,
) {
    // Deliberately decoupled from the hardware video DecoderPool
    // (DECISION-P0INT-CLOSURE Q2): the software AAC decoders created here
    // (renderStereo48k and the MediaClipBlockReaders behind
    // mixToPcmConsumer) must not consume hardware video decoder slots
    // (Tier-2 pool=2, Tier-3=1; 2 video + 1 audio deterministically breaks
    // transitions/overlays).

    /** Per-clip native DSP state (EQ 12 floats + compressor 1 float). */
    class NativeDspState {
        val eqState = FloatArray(12)
        val compressorState = FloatArray(1)
    }

    /**
     * Streams one original-source clip segment as 48 kHz stereo blocks.
     * [sink] receives bounded [blockFrames]-frame stereo float blocks
     * (final block may be short). Never assumes 48 kHz stereo input — reads
     * actual KEY_SAMPLE_RATE / KEY_CHANNEL_COUNT from MediaCodec outputFormat
     * on INFO_OUTPUT_FORMAT_CHANGED. Applies clip [gain] + Rust DSP chain.
     */
    fun mixClip(
        sourcePath: String,
        rangeUs: Long,
        gain: Float,
        sourceInUs: Long = 0L,
        exactOutputFrames: Long? = null,
        sink: (FloatArray) -> Unit,
    ) {
        // Original-source resolution: audio must not use a proxy.
        ProxyDecisionPolicy.assertNotProxyPath(sourcePath, "audio")
        val dsp = NativeDspState()
        val blockSamples = blockFrames * OFFLINE_OUTPUT_CHANNELS
        // Primitive ring buffer (TASK-P0D §1.1): no ArrayList<Float>, no O(N^2) removeAt(0).
        val pending = FloatRingBuffer(blockSamples * 8)
        renderStereo48k(
            sourcePath = sourcePath,
            seekToUs = sourceInUs,
            durationUs = rangeUs,
            gain = gain,
            outputSampleRate = outputSampleRate,
            blockFrames = blockFrames,
            exactOutputFrames = exactOutputFrames,
        ) { raw ->
            drainRingLossless(pending, raw, blockSamples) { drained -> sink(applyNative(drained, dsp)) }
        }
        // Final short block.
        if (pending.sizeFloats > 0) {
            val tail = FloatArray(pending.sizeFloats)
            val read = pending.read(tail, 0, tail.size)
            if (read > 0) sink(applyNative(tail.copyOf(read), dsp))
        }
    }

    /** Full multi-clip mix over a window; crossfades at clip cuts; bounded blocks. */
    fun mix(
        clips: List<AudioClipSource>,
        startUs: Long,
        rangeUs: Long,
        sink: (FloatArray) -> Unit,
    ) {
        val plan = MultiClipAudioPlan.resolve(clips, startUs, rangeUs)
        runCatching {
            Log.d(
                AUDIO_DIAG_TAG,
                "mix start clips=${clips.map { it.sourcePath }} segments=${plan.size} " +
                    "startUs=$startUs rangeUs=$rangeUs",
            )
        }
        // Bounded streaming assembler: no full-timeline ArrayList<Float>.
        val assembler = StreamingTimelineAssembler(outputSampleRate, blockFrames, sink)
        for (segment in plan) {
            val segStartFrame = TimelineFrameClock.usToFrame(segment.outputStartUs, outputSampleRate)
            val segEndFrame = TimelineFrameClock.usToFrame(segment.outputEndUs, outputSampleRate)
            val segFrames = (segEndFrame - segStartFrame).coerceAtLeast(0L)
            assembler.beginSegment(segStartFrame, segFrames)
            mixClip(
                sourcePath = segment.sourcePath,
                rangeUs = segment.outputEndUs - segment.outputStartUs,
                gain = segment.gain,
                sourceInUs = segment.sourceStartUs,
                exactOutputFrames = segFrames,
            ) { block -> assembler.acceptSegmentBlock(block) }
            assembler.endSegment()
        }
        assembler.finish(TimelineFrameClock.usToFrame(rangeUs, outputSampleRate))
        runCatching {
            Log.d(
                AUDIO_DIAG_TAG,
                "mix end emittedFrames=${assembler.emittedTimelineFrames} segments=${plan.size} " +
                    "bufferedBytes=${assembler.peakHeapBytes}",
            )
        }
    }

    /** Applies finite guard + the Rust DSP chain (Kotlin fallback when unavailable). */
    fun applyNative(
        block: FloatArray,
        dsp: NativeDspState?,
    ): FloatArray {
        val samples = block
        for (i in samples.indices) {
            if (!samples[i].isFinite()) samples[i] = 0f
        }
        val eqState = dsp?.eqState ?: FloatArray(12)
        val compState = dsp?.compressorState ?: FloatArray(1)
        // applyEqSafe dispatches to native applyEq when loaded and to
        // MasterAudioDspFallback.applyEq otherwise: never a silent no-op.
        KinetixAudioNative.applyEqSafe(
            samples = samples,
            frameCount = samples.size / OFFLINE_OUTPUT_CHANNELS,
            lowDb = eqLowDb,
            midDb = eqMidDb,
            highDb = eqHighDb,
            sampleRate = outputSampleRate.toFloat(),
            channels = OFFLINE_OUTPUT_CHANNELS,
            state = eqState,
        )
        if (KinetixAudioNative.isNativeLoaded) {
            val compressed =
                runCatching {
                    KinetixAudioNative.applyCompressor(
                        samples = samples,
                        threshold = compressorThreshold,
                        ratio = compressorRatio,
                        attackSeconds = compressorAttackSeconds,
                        releaseSeconds = compressorReleaseSeconds,
                        sampleRate = outputSampleRate.toFloat(),
                        state = compState,
                    )
                }.isSuccess
            if (!compressed) applyKotlinCompressor(samples, compState)
            val limited = runCatching { KinetixAudioNative.applyGainAndLimit(samples, 1f, outputLimit) }.isSuccess
            if (!limited) applyKotlinGainAndLimit(samples)
        } else {
            applyKotlinCompressor(samples, compState)
            applyKotlinGainAndLimit(samples)
        }
        return samples
    }

    /**
     * Pure-Kotlin mirror of the frozen Rust `compress`: one-pole stereo-linked
     * peak envelope in [state] (1 float), hard-knee ratio above the linear
     * threshold.
     */
    private fun applyKotlinCompressor(
        samples: FloatArray,
        state: FloatArray,
    ) {
        if (state.isEmpty()) return
        val ratio = compressorRatio.coerceAtLeast(1f)
        val threshold = compressorThreshold.coerceAtLeast(1e-6f)
        val rate = outputSampleRate.toFloat().coerceAtLeast(1f)
        val attack = exp(-1f / (compressorAttackSeconds.coerceAtLeast(0.0001f) * rate))
        val release = exp(-1f / (compressorReleaseSeconds.coerceAtLeast(0.0001f) * rate))
        var envelope = if (state[0].isFinite()) state[0] else 0f
        for (i in samples.indices) {
            val sample = samples[i]
            if (!sample.isFinite()) {
                samples[i] = 0f
                continue
            }
            val level = abs(sample)
            val coeff = if (level > envelope) attack else release
            envelope = coeff * envelope + (1f - coeff) * level
            val gain =
                if (envelope > threshold) {
                    (threshold + (envelope - threshold) / ratio) / envelope
                } else {
                    1f
                }
            samples[i] = sample * gain
        }
        state[0] = envelope
    }

    /** Pure-Kotlin gain + tanh-knee soft limiter guaranteeing |sample| <= [outputLimit]. */
    private fun applyKotlinGainAndLimit(samples: FloatArray) {
        val ceiling = if (outputLimit.isFinite()) outputLimit.coerceIn(0.1f, 1f) else 0.98f
        val linearCeiling = 0.85f * ceiling
        val span = (ceiling - linearCeiling).coerceAtLeast(1e-6f)
        for (i in samples.indices) {
            val y = samples[i]
            if (!y.isFinite()) {
                samples[i] = 0f
                continue
            }
            val absY = abs(y)
            val limited =
                if (absY <= linearCeiling) {
                    y
                } else {
                    (linearCeiling + span * tanh((absY - linearCeiling) / span)) * if (y >= 0f) 1f else -1f
                }
            samples[i] = if (limited.isFinite()) limited.coerceIn(-ceiling, ceiling) else 0f
        }
    }

    /**
     * Core Android MediaExtractor / MediaCodec decode. Emits bounded stereo
     * 48 kHz raw float blocks. Reads actual source KEY_SAMPLE_RATE &
     * KEY_CHANNEL_COUNT; slices every decoded ByteBuffer as
     * `buffer.duplicate().apply { position(info.offset); limit(info.offset + (info.size / 2) * 2) }.slice().order(ByteOrder.nativeOrder())`.
     */
    private fun renderStereo48k(
        sourcePath: String,
        seekToUs: Long,
        durationUs: Long,
        gain: Float,
        outputSampleRate: Int,
        blockFrames: Int,
        exactOutputFrames: Long? = null,
        sink: (FloatArray) -> Unit,
    ) {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var afd: android.content.res.AssetFileDescriptor? = null
        var diagNoTrack = false
        var diagNoMime = false
        var diagEmittedFrames = 0L
        var diagPeak = 0f
        var diagFailure: Throwable? = null
        try {
            afd = setExtractorDataSourceSaf(extractor, sourcePath, context)
            val track =
                (0 until extractor.trackCount).firstOrNull { i ->
                    extractor
                        .getTrackFormat(i)
                        .getString(MediaFormat.KEY_MIME)
                        .orEmpty()
                        .startsWith("audio/")
                }
            if (track == null) {
                diagNoTrack = true
                return
            }
            extractor.selectTrack(track)
            val inputFormat = extractor.getTrackFormat(track)
            val mime =
                inputFormat.getString(MediaFormat.KEY_MIME)
                    ?: run {
                        diagNoMime = true
                        return
                    }

            var srcSampleRate =
                AudioFormatDecodeHelper
                    .intOrDefault(inputFormat, MediaFormat.KEY_SAMPLE_RATE, outputSampleRate)
                    .coerceAtLeast(1)
            var srcChannels =
                AudioFormatDecodeHelper
                    .intOrDefault(inputFormat, MediaFormat.KEY_CHANNEL_COUNT, OFFLINE_OUTPUT_CHANNELS)
                    .coerceAtLeast(1)
            var pcmEncoding = AudioFormatDecodeHelper.resolvePcmEncoding(inputFormat)

            // No DecoderPool lease: software AAC must not consume a hardware
            // video slot (see class doc).
            val codec = MediaCodec.createDecoderByType(mime)
            decoder = codec
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            extractor.seekTo(seekToUs.coerceAtLeast(0L), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val info = MediaCodec.BufferInfo()
            val resampler = StreamingLinearResampler(srcSampleRate, outputSampleRate, srcChannels)
            val blockSamples = blockFrames * OFFLINE_OUTPUT_CHANNELS
            val pending = FloatRingBuffer(blockSamples * 8)

            // Cap emitted frames to the requested range (durationUs > 0); decoding
            // previously ran seek->EOF regardless of the requested window. An exact
            // frame count (timeline-aligned segment) wins over the µs estimate.
            var emittedFrames = 0L
            val maxOutputFrames =
                exactOutputFrames
                    ?: if (durationUs > 0L) {
                        TimelineFrameClock.usToFrame(durationUs, outputSampleRate)
                    } else {
                        Long.MAX_VALUE
                    }
            val endUs = seekToUs.coerceAtLeast(0L) + durationUs

            fun emit(block: FloatArray) {
                if (emittedFrames >= maxOutputFrames) return
                val frames = block.size / OFFLINE_OUTPUT_CHANNELS
                // Long arithmetic before toInt(): Long.MAX_VALUE.toInt() == -1.
                val take = minOf(frames.toLong(), maxOutputFrames - emittedFrames).toInt()
                if (take <= 0) return
                for (i in 0 until take * OFFLINE_OUTPUT_CHANNELS) {
                    val a = abs(block[i])
                    if (a > diagPeak) diagPeak = a
                }
                sink(if (take == frames) block else block.copyOf(take * OFFLINE_OUTPUT_CHANNELS))
                emittedFrames += take
                diagEmittedFrames = emittedFrames
            }

            var inputDone = false
            var outputDone = false
            var consecutiveTryAgainAfterEos = 0
            var consecutiveNullInputBuffers = 0
            val timeoutUs = 10_000L

            while (!outputDone && emittedFrames < maxOutputFrames) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(timeoutUs)
                    if (inIndex >= 0) {
                        val buf = codec.getInputBuffer(inIndex)
                        if (buf == null) {
                            consecutiveNullInputBuffers++
                            val action =
                                OfflineMixerInputPolicy.decideInputBufferAction(
                                    hasBuffer = false,
                                    sampleSize = -1,
                                    consecutiveNullBuffers = consecutiveNullInputBuffers,
                                )
                            if (action == OfflineMixerInputAction.QUEUE_EOS_ABORT) {
                                runCatching { Log.w(AUDIO_DIAG_TAG, "renderStereo48k null input buffer cap") }
                                codec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                // Transient null buffer: recycle the slot without EOS or advance().
                                codec.queueInputBuffer(inIndex, 0, 0, 0L, 0)
                            }
                        } else {
                            consecutiveNullInputBuffers = 0
                            val size = extractor.readSampleData(buf, 0)
                            val action =
                                OfflineMixerInputPolicy.decideInputBufferAction(
                                    hasBuffer = true,
                                    sampleSize = size,
                                )
                            if (action == OfflineMixerInputAction.END_OF_STREAM) {
                                codec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val pts = extractor.sampleTime
                                if (durationUs > 0 && pts >= endUs) {
                                    codec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                } else {
                                    codec.queueInputBuffer(inIndex, 0, size, pts, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }
                }

                val outIndex = codec.dequeueOutputBuffer(info, timeoutUs)
                if (outIndex >= 0 || outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    consecutiveTryAgainAfterEos = 0
                }
                if (outIndex >= 0) {
                    val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    val buffer = codec.getOutputBuffer(outIndex)
                    if (buffer != null && info.size > 0) {
                        val pcmFloats =
                            AudioFormatDecodeHelper.decodePcmBytesToFloats(
                                buffer,
                                info.offset,
                                info.size,
                                pcmEncoding,
                            )
                        val ch = srcChannels.coerceAtLeast(1)
                        val frames = pcmFloats.size / ch
                        if (frames > 0) {
                            val stereoSource = OfflineAudioResampler.toStereo(pcmFloats, ch, frames)
                            // SEEK_TO_PREVIOUS_SYNC decodes from the prior keyframe: drop
                            // lead-in frames that precede the requested seek point.
                            val skipFrames =
                                SeekLeadInTrimmer.framesToSkip(
                                    bufferPtsUs = info.presentationTimeUs,
                                    seekToUs = seekToUs.coerceAtLeast(0L),
                                    srcSampleRate = srcSampleRate,
                                    decodedFrames = frames,
                                )
                            if (skipFrames < frames) {
                                val from = skipFrames * OFFLINE_OUTPUT_CHANNELS
                                val kept =
                                    if (from > 0) stereoSource.copyOfRange(from, stereoSource.size) else stereoSource
                                for (i in kept.indices) kept[i] *= gain
                                resampler.acceptStereo(kept)
                            }
                        }
                        // Drain bounded output blocks.
                        var block = resampler.drain(blockFrames)
                        while (block.isNotEmpty()) {
                            drainRingLossless(pending, block, blockSamples) { emit(it) }
                            block = resampler.drain(blockFrames)
                        }
                    }
                    codec.releaseOutputBuffer(outIndex, false)
                    if (end) outputDone = true
                } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    // Read ACTUAL sample rate & channel count; never assume 48 kHz stereo.
                    val outFmt = codec.outputFormat
                    val newRate =
                        AudioFormatDecodeHelper.intOrDefault(outFmt, MediaFormat.KEY_SAMPLE_RATE, srcSampleRate)
                    val newChannels =
                        AudioFormatDecodeHelper.intOrDefault(outFmt, MediaFormat.KEY_CHANNEL_COUNT, srcChannels)
                    pcmEncoding = AudioFormatDecodeHelper.resolvePcmEncoding(outFmt)
                    if (newRate > 0 && newRate != srcSampleRate) {
                        srcSampleRate = newRate
                        resampler.setSourceSampleRate(srcSampleRate)
                    }
                    if (newChannels > 0) srcChannels = newChannels
                } else if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER && inputDone) {
                    // Bounded EOS drain: some decoders stop emitting output after
                    // EOS is queued; never hang the export forever.
                    consecutiveTryAgainAfterEos++
                    if (consecutiveTryAgainAfterEos >= MAX_EOS_TRY_AGAIN) {
                        runCatching {
                            Log.w(
                                AUDIO_DIAG_TAG,
                                "renderStereo48k EOS drain timed out path=$sourcePath " +
                                    "emittedFrames=$emittedFrames tryAgain=$consecutiveTryAgainAfterEos",
                            )
                        }
                        outputDone = true
                    }
                }
            }
            // Flush remaining.
            resampler.finish()
            var tail = resampler.drain(blockFrames)
            while (tail.isNotEmpty()) {
                drainRingLossless(pending, tail, blockSamples) { emit(it) }
                tail = resampler.drain(blockFrames)
            }
            val rem = resampler.drainAll()
            if (rem.isNotEmpty()) drainRingLossless(pending, rem, blockSamples) { emit(it) }
            if (pending.sizeFloats > 0) {
                val last = FloatArray(pending.sizeFloats)
                pending.read(last, 0, last.size)
                emit(last)
            }
        } catch (throwable: Throwable) {
            diagFailure = throwable
            throw throwable
        } finally {
            runCatching {
                Log.d(
                    AUDIO_DIAG_TAG,
                    "renderStereo48k end path=$sourcePath noTrack=$diagNoTrack noMime=$diagNoMime " +
                        "emittedFrames=$diagEmittedFrames peak=$diagPeak gain=$gain failure=$diagFailure",
                )
            }
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
            runCatching { afd?.close() }
        }
    }

    /**
     * Streaming multi-track mix (TASK-P0D §1.4): renders [plan] through the
     * shared [StreamingMultiTrackMixer] in 2048-frame blocks and delivers each
     * block as little-endian PCM16 bytes (reused buffer owned by the mixer;
     * [onBlockPcm16] must consume synchronously). Identical math to preview.
     */
    fun mixToPcmConsumer(
        plan: TimelineAudioMixPlan,
        startUs: Long,
        endUs: Long,
        onBlockPcm16: (bytes: ByteArray, offset: Int, length: Int) -> Unit,
        isCancelled: () -> Boolean = { false },
    ): Long {
        // Offline/export path: readers are software-decoder readers
        // deliberately decoupled from the video DecoderPool (see class doc)
        // + fail loud on decoder-open failure (preview constructs its mixer
        // with the default false).
        // Readers also get the bounded first-frame wait: export has no
        // realtime deadline, and a cold-start codec under burst contention
        // must not be misread as starved within the normal 16-round budget.
        val mixer =
            StreamingMultiTrackMixer(
                plan,
                readerFactory = { entry ->
                    MediaClipBlockReader(entry, boundedFirstFrameWait = true, context = context)
                },
                failOnDecoderOpenFailure = true,
            )
        var framesWritten = 0L
        var blocksWritten = 0L
        var peak = 0f
        var failure: Throwable? = null
        val planClips = plan.tracks.flatMap { it.clips }
        runCatching {
            Log.d(
                AUDIO_DIAG_TAG,
                "mixToPcmConsumer start tracks=${plan.tracks.size} clips=${planClips.size} " +
                    "paths=${planClips.map { it.sourcePath }} masterGain=${plan.master.masterGain} " +
                    "startUs=$startUs endUs=$endUs",
            )
        }
        try {
            val startCoercedUs = startUs.coerceAtLeast(0L)
            // Exact output frame budget for [startUs, endUs): renderBlock always
            // returns a full block, so looping on truncated per-block µs (the
            // previous `frames * 1_000_000 / 48_000` advance) fed one whole
            // extra 2048-frame block past a 3 s range (145_408 frames instead
            // of 144_000). Cap the final block instead.
            val totalFrames =
                TimelineFrameClock.rangeFrameCount(
                    startCoercedUs,
                    endUs,
                    OFFLINE_OUTPUT_SAMPLE_RATE,
                )
            val blockScratch = FloatArray(mixer.blockFrames * 2)
            for (
            wantFrames in
            TimelineFrameClock.blockFrameCounts(totalFrames, mixer.blockFrames)
            ) {
                if (isCancelled()) break
                val blockStartUs =
                    startCoercedUs +
                        TimelineFrameClock.framesToUs(
                            framesWritten,
                            OFFLINE_OUTPUT_SAMPLE_RATE,
                        )
                val frames = mixer.renderBlock(blockStartUs, blockScratch, maxFrames = wantFrames)
                if (frames <= 0) break
                // Float -> PCM16 LE into the mixer's reusable scratch.
                for (i in 0 until frames * 2) {
                    val v = blockScratch[i].let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
                    val a = abs(v)
                    if (a > peak) peak = a
                    mixer.pcm16Scratch[i] = (v * 32767f).toInt().toShort()
                }
                val bytes = frames * 2 * 2
                for (i in 0 until frames * 2) {
                    val s = mixer.pcm16Scratch[i].toInt()
                    mixer.pcmBytesScratch[i * 2] = (s and 0xFF).toByte()
                    mixer.pcmBytesScratch[i * 2 + 1] = ((s ushr 8) and 0xFF).toByte()
                }
                onBlockPcm16(mixer.pcmBytesScratch, 0, bytes)
                framesWritten += frames
                blocksWritten++
            }
        } catch (throwable: Throwable) {
            failure = throwable
            throw throwable
        } finally {
            runCatching {
                Log.d(
                    AUDIO_DIAG_TAG,
                    "mixToPcmConsumer end tracks=${plan.tracks.size} clips=${planClips.size} " +
                        "framesWritten=$framesWritten blocks=$blocksWritten peak=$peak failure=$failure",
                )
            }
            mixer.close()
        }
        return framesWritten
    }

    companion object {
        const val BLOCK_FRAMES: Int = OFFLINE_BLOCK_FRAMES

        /** Consecutive post-EOS INFO_TRY_AGAIN_LATER rounds before the drain is abandoned (200 × 10 ms). */
        private const val MAX_EOS_TRY_AGAIN = 200
    }
}

/**
 * Writes [block] into [pending] without silently dropping samples: an
 * oversized block is written in ring-capacity increments while every full
 * [blockSamples] block is drained to [emit]. Requires
 * `pending` capacity >= [blockSamples] (true for every mixer call site), so a
 * full ring can always be drained before the next write.
 */
internal fun drainRingLossless(
    pending: FloatRingBuffer,
    block: FloatArray,
    blockSamples: Int,
    emit: (FloatArray) -> Unit,
) {
    val chunkSamples = blockSamples.coerceAtLeast(2)
    var off = 0
    while (off < block.size) {
        val wrote = pending.write(block, off, block.size - off)
        off += wrote
        while (pending.sizeFloats >= chunkSamples) {
            val outBlock = FloatArray(chunkSamples)
            val read = pending.read(outBlock, 0, chunkSamples)
            if (read <= 0) break
            emit(if (read == chunkSamples) outBlock else outBlock.copyOf(read))
        }
        if (wrote == 0) break
    }
}

/**
 * Bounded primitive ring buffer for interleaved stereo source frames with
 * O(1) append, random access and drop (zero shifting, zero boxing). Named
 * [ResamplerRingBuffer] because StreamingMultiTrackMixer.kt already declares
 * a top-level [FloatRingBuffer] in this package.
 */
internal class ResamplerRingBuffer(
    initialCapacitySamples: Int = 8192,
) {
    private var buf = FloatArray(nextPowerOfTwo(initialCapacitySamples.coerceAtLeast(4)))
    private var head = 0
    private var size = 0
    private var peakCapacity = buf.size

    val sizeSamples: Int get() = size

    val sizeFrames: Int get() = size / OFFLINE_OUTPUT_CHANNELS

    /** Peak backing-array bytes ever allocated (bounded-heap proofs). */
    val peakCapacityBytes: Int get() = peakCapacity * 4

    /** Appends [length] samples from [src] starting at [offset]. */
    fun append(
        src: FloatArray,
        offset: Int = 0,
        length: Int = src.size - offset,
    ) {
        val n = length.coerceIn(0, src.size - offset)
        if (n <= 0) return
        ensureCapacity(size + n)
        val mask = buf.size - 1
        val tail = (head + size) and mask
        val first = minOf(n, buf.size - tail)
        System.arraycopy(src, offset, buf, tail, first)
        if (n > first) System.arraycopy(src, offset + first, buf, 0, n - first)
        size += n
    }

    /** O(1) random access into the logical window; [index] must be in `0 until sizeSamples`. */
    operator fun get(index: Int): Float = buf[(head + index) and (buf.size - 1)]

    /** Drops [count] samples from the head without shifting. */
    fun drop(count: Int) {
        val n = count.coerceIn(0, size)
        if (n <= 0) return
        head = (head + n) and (buf.size - 1)
        size -= n
    }

    fun clear() {
        head = 0
        size = 0
    }

    private fun ensureCapacity(required: Int) {
        if (required <= buf.size) return
        var capacity = buf.size
        while (capacity < required) capacity = capacity shl 1
        val grown = FloatArray(capacity)
        val first = minOf(size, buf.size - head)
        System.arraycopy(buf, head, grown, 0, first)
        if (size > first) System.arraycopy(buf, 0, grown, first, size - first)
        buf = grown
        head = 0
        peakCapacity = maxOf(peakCapacity, capacity)
    }

    private fun nextPowerOfTwo(value: Int): Int {
        var capacity = 4
        while (capacity < value) capacity = capacity shl 1
        return capacity
    }
}

/**
 * Stateful bounded streaming linear resampler: accepts stereo source-rate
 * frames, emits stereo [outputSampleRate] frames in bounded blocks. Uses an
 * exact integer rational phase accumulator (no cumulative floating-point
 * drift) and an O(1) [ResamplerRingBuffer] trim (no O(N²) removeAt(0)).
 */
class StreamingLinearResampler(
    sourceSampleRate: Int,
    outputSampleRate: Int,
    @Suppress("UNUSED_PARAMETER") sourceChannels: Int = OFFLINE_OUTPUT_CHANNELS,
) {
    private var srcRate = sourceSampleRate.coerceAtLeast(1).toLong()
    private val dstRate = outputSampleRate.coerceAtLeast(1).toLong()
    private val ring = ResamplerRingBuffer(initialCapacitySamples = 8192)
    private var ringBaseFrame = 0L
    private var srcFrameWhole = 0L
    private var srcFrameNum = 0L // exact numerator in [0, dstRate)
    private var finished = false

    fun setSourceSampleRate(rate: Int) {
        // Zero phase jump: srcFrameWhole/srcFrameNum are preserved.
        srcRate = rate.coerceAtLeast(1).toLong()
    }

    /** Append interleaved stereo source-rate frames. */
    fun acceptStereo(stereo: FloatArray) {
        ring.append(stereo, 0, (stereo.size / OFFLINE_OUTPUT_CHANNELS) * OFFLINE_OUTPUT_CHANNELS)
    }

    /** Emit up to [maxFrames] stereo output frames; empty when no more ready. */
    fun drain(maxFrames: Int): FloatArray {
        // Loop bound is independent of the bounded initial preallocation:
        // drain(48_000) must return all 48_000 frames, not stop at 4096.
        val limitFrames = maxFrames.coerceIn(0, Int.MAX_VALUE / 4)
        if (limitFrames == 0) return FloatArray(0)
        var out = FloatArray(minOf(limitFrames, MAX_DRAIN_FRAMES) * OFFLINE_OUTPUT_CHANNELS)
        var outSamples = 0
        var produced = 0
        while (produced < limitFrames) {
            val availableFrames = ring.sizeFrames
            val localFloorLong = srcFrameWhole - ringBaseFrame
            val localFloor =
                if (localFloorLong > Int.MAX_VALUE.toLong()) Int.MAX_VALUE else localFloorLong.toInt()
            val localCeil = localFloor + 1
            val haveFloor = localFloor in 0 until availableFrames
            val haveCeil = localCeil in 0 until availableFrames
            if (!haveFloor) break
            if (!haveCeil && !finished) break

            val frac = srcFrameNum.toFloat() / dstRate.toFloat()
            val floorIdx = localFloor
            val ceilIdx = if (haveCeil) localCeil else floorIdx
            val l0 = ring[floorIdx * OFFLINE_OUTPUT_CHANNELS]
            val r0 = ring[floorIdx * OFFLINE_OUTPUT_CHANNELS + 1]
            val l1 = ring[ceilIdx * OFFLINE_OUTPUT_CHANNELS]
            val r1 = ring[ceilIdx * OFFLINE_OUTPUT_CHANNELS + 1]
            if (outSamples + OFFLINE_OUTPUT_CHANNELS > out.size) {
                val needed = outSamples + OFFLINE_OUTPUT_CHANNELS
                val doubled = if (out.size > Int.MAX_VALUE / 2) Int.MAX_VALUE else out.size * 2
                out = out.copyOf(maxOf(doubled, needed))
            }
            out[outSamples++] = l0 + (l1 - l0) * frac
            out[outSamples++] = r0 + (r1 - r0) * frac
            produced++

            // Exact rational advance: next = k * srcRate / dstRate without error.
            val nextNum = srcFrameNum + srcRate
            srcFrameWhole += nextNum / dstRate
            srcFrameNum = nextNum % dstRate

            // O(1) trim of consumed source frames (the ring is sample-indexed).
            val dropFrames = (srcFrameWhole - ringBaseFrame).coerceIn(0L, availableFrames.toLong()).toInt()
            if (dropFrames > 0) {
                ring.drop(dropFrames * OFFLINE_OUTPUT_CHANNELS)
                ringBaseFrame += dropFrames
            }
        }
        return if (outSamples == out.size) out else out.copyOf(outSamples)
    }

    fun finish() {
        finished = true
    }

    fun drainAll(): FloatArray {
        var out = FloatArray(0)
        var outSamples = 0
        var chunk = drain(MAX_DRAIN_FRAMES)
        while (chunk.isNotEmpty()) {
            if (outSamples + chunk.size > out.size) {
                out = out.copyOf(maxOf(out.size * 2, outSamples + chunk.size))
            }
            System.arraycopy(chunk, 0, out, outSamples, chunk.size)
            outSamples += chunk.size
            chunk = drain(MAX_DRAIN_FRAMES)
        }
        return if (outSamples == out.size) out else out.copyOf(outSamples)
    }

    /** Peak source-ring bytes (bounded-heap proofs). */
    fun peakBufferBytes(): Int = ring.peakCapacityBytes

    private companion object {
        const val MAX_DRAIN_FRAMES = 4096
    }
}

/**
 * Bounded-memory streaming timeline assembler for [OfflineAudioMixer.mix]:
 * holds back only a half-crossfade tail, applies non-shortening symmetric
 * raised-cosine micro-fades at adjacent cuts, fills gaps and trailing range
 * with silence, and never buffers the full timeline. Pure JVM.
 */
class StreamingTimelineAssembler(
    private val outputSampleRate: Int,
    blockFrames: Int,
    private val sink: (FloatArray) -> Unit,
) {
    private val blockFrames = blockFrames.coerceAtLeast(1)
    private val halfFadeFrames = (AudioCrossfade.fadeSamples(outputSampleRate) / 2).coerceAtLeast(1)
    private val tailBuffer = FloatArray(halfFadeFrames * OFFLINE_OUTPUT_CHANNELS)
    private val block = FloatArray(this.blockFrames * OFFLINE_OUTPUT_CHANNELS)
    private var blockFillFrames = 0
    private var tailHead = 0
    private var tailValidFrames = 0
    private var prevSegFrames = 0L
    private var fadeInCount = 0
    private var segmentFrameIndex = 0L
    private var incomingSkipFrames = 0L
    private var sawSegment = false

    var emittedTimelineFrames: Long = 0L
        private set

    /** Bytes retained by the fixed streaming buffers (bounded-heap proof). */
    val peakHeapBytes: Int get() = tailBuffer.size * 4 + block.size * 4

    /** Starts a segment at [segStartFrame], handling the previous tail first. */
    fun beginSegment(
        segStartFrame: Long,
        segFrames: Long,
    ) {
        sawSegment = true
        val effectiveTailEnd = emittedTimelineFrames + tailValidFrames
        if (segStartFrame > effectiveTailEnd) {
            // Gap: flush the held tail unattenuated, then silence up to the cut.
            flushTail()
            emitSilence(segStartFrame - emittedTimelineFrames)
            incomingSkipFrames = 0L
        } else if (segStartFrame + segFrames <= emittedTimelineFrames) {
            // Segment lies completely behind already-emitted frames: keep the
            // queued tail intact and skip the incoming segment entirely.
            incomingSkipFrames = segFrames
        } else if (segStartFrame + segFrames <= effectiveTailEnd) {
            // Segment is engulfed by the queued tail: keep the tail intact and
            // skip the duplicate incoming frames.
            incomingSkipFrames = segFrames
        } else {
            // Partial overlap: keep the non-overlapping head of the tail, fade
            // its end out, and skip the incoming frames already queued.
            val overlapInTail =
                (effectiveTailEnd - segStartFrame).coerceIn(0L, tailValidFrames.toLong()).toInt()
            val keptTailFrames = tailValidFrames - overlapInTail
            val fadeOutCount =
                minOf(keptTailFrames.toLong(), halfFadeFrames.toLong(), prevSegFrames / 2L).toInt()
            if (fadeOutCount > 0) {
                val fadeStart = keptTailFrames - fadeOutCount
                for (i in 0 until fadeOutCount) {
                    val weight = 0.5f * (1f + cos((PI * i / fadeOutCount).toFloat()))
                    val index = frameIndex(fadeStart + i)
                    tailBuffer[index] *= weight
                    tailBuffer[index + 1] *= weight
                }
            }
            flushTail(keptTailFrames)
            incomingSkipFrames = (emittedTimelineFrames - segStartFrame).coerceAtLeast(0L)
        }
        fadeInCount = minOf(halfFadeFrames.toLong(), segFrames / 2L).toInt()
        segmentFrameIndex = 0L
    }

    /** Feeds one decoded segment block through the fade-in and tail holdback. */
    fun acceptSegmentBlock(block: FloatArray) {
        val frames = block.size / OFFLINE_OUTPUT_CHANNELS
        for (frame in 0 until frames) {
            if (incomingSkipFrames > 0L) {
                incomingSkipFrames--
                continue
            }
            val base = frame * OFFLINE_OUTPUT_CHANNELS
            var left = block[base]
            var right = block[base + 1]
            if (segmentFrameIndex < fadeInCount) {
                val weight = 0.5f * (1f - cos((PI * segmentFrameIndex / fadeInCount).toFloat()))
                left *= weight
                right *= weight
            }
            segmentFrameIndex++
            if (tailValidFrames == halfFadeFrames) {
                emitFrame(
                    tailBuffer[tailHead * OFFLINE_OUTPUT_CHANNELS],
                    tailBuffer[tailHead * OFFLINE_OUTPUT_CHANNELS + 1],
                )
                tailHead = (tailHead + 1) % halfFadeFrames
                tailValidFrames--
            }
            val write = (tailHead + tailValidFrames) % halfFadeFrames
            tailBuffer[write * OFFLINE_OUTPUT_CHANNELS] = left
            tailBuffer[write * OFFLINE_OUTPUT_CHANNELS + 1] = right
            tailValidFrames++
        }
    }

    fun endSegment() {
        incomingSkipFrames = 0L
        if (segmentFrameIndex > 0L) prevSegFrames = segmentFrameIndex
    }

    fun finish(rangeFrames: Long) {
        if (!sawSegment) return
        flushTail()
        emitSilence(rangeFrames - emittedTimelineFrames)
        flushBlock()
    }

    private fun emitFrame(
        left: Float,
        right: Float,
    ) {
        block[blockFillFrames * OFFLINE_OUTPUT_CHANNELS] = left
        block[blockFillFrames * OFFLINE_OUTPUT_CHANNELS + 1] = right
        blockFillFrames++
        // Count frames as they enter the block (not when it flushes): timeline
        // math must see the true stream end even with a partial block pending.
        emittedTimelineFrames++
        if (blockFillFrames == blockFrames) flushBlock()
    }

    private fun flushBlock() {
        if (blockFillFrames <= 0) return
        val frames = blockFillFrames
        val out = if (frames == blockFrames) block.copyOf() else block.copyOf(frames * OFFLINE_OUTPUT_CHANNELS)
        blockFillFrames = 0
        sink(out)
    }

    private fun flushTail(frames: Int = tailValidFrames) {
        var frame = 0
        while (frame < frames) {
            val index = frameIndex(frame)
            emitFrame(tailBuffer[index], tailBuffer[index + 1])
            frame++
        }
        tailHead = 0
        tailValidFrames = 0
    }

    private fun emitSilence(frames: Long) {
        var remaining = frames
        while (remaining > 0) {
            if (blockFillFrames == 0 && remaining >= blockFrames) {
                // Whole silent block without touching the scratch buffer.
                block.fill(0f)
                emittedTimelineFrames += blockFrames
                remaining -= blockFrames
                sink(block.copyOf())
            } else {
                emitFrame(0f, 0f)
                remaining--
            }
        }
    }

    private fun frameIndex(frame: Int): Int = ((tailHead + frame) % halfFadeFrames) * OFFLINE_OUTPUT_CHANNELS
}
