/*
 * Kinetix3D Studio — engine-ai
 * Phase 7 offline AI runner contracts with deterministic CPU fallbacks.
 */

package com.kinetix3d.ai

import com.kinetix3d.model.SubtitleCue
import com.kinetix3d.model.SubtitleFormat
import com.kinetix3d.model.SubtitleTrack
import com.kinetix3d.platform.api.NpuAiInferenceApiManager
import com.kinetix3d.platform.api.PreferredNpuBackend
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.Objects
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** One normalized SAM2 prompt point (0..1 on both axes). */
data class Sam2PromptPoint(
    val xNorm: Float,
    val yNorm: Float,
    val isForeground: Boolean,
) {
    init {
        require(xNorm.isFinite() && xNorm in 0f..1f) { "xNorm out of range: $xNorm" }
        require(yNorm.isFinite() && yNorm in 0f..1f) { "yNorm out of range: $yNorm" }
    }
}

/** Reflection-free SAM2 segmentation delegate (native/NPU implementations plug in here). */
interface Sam2Delegate {
    suspend fun segment(
        frame: RgbFrameBuffer,
        prompts: List<Sam2PromptPoint>,
        backend: PreferredNpuBackend,
    ): SubjectMatteResult?
}

/** SAM2 matte plus the backend actually used and why a fallback happened (null on success). */
data class Sam2SegmentationResult(
    val matte: SubjectMatteResult,
    val usedBackend: PreferredNpuBackend,
    val fallbackReason: String?,
)

/** SAM2 interactive segmentation with a deterministic prompt-guided CPU fallback. */
class Sam2SegmentationRunner(
    private val npuManager: NpuAiInferenceApiManager? = null,
    private val delegate: Sam2Delegate? = null,
    private val baseMatteEngine: AiMatteEngine = OfflineSubjectMatteEngine(),
) {
    suspend fun segment(
        frame: RgbFrameBuffer,
        prompts: List<Sam2PromptPoint>,
    ): Sam2SegmentationResult {
        require(prompts.size <= MAX_SAM2_PROMPTS) { "prompts.size ${prompts.size} > $MAX_SAM2_PROMPTS" }
        currentCoroutineContext().ensureActive()
        val resolved = resolveBackend(npuManager)
        var fallbackReason: String? = null
        val activeDelegate = delegate
        if (delegate == null) {
            fallbackReason = "delegate_unavailable"
        } else {
            val delegated =
                try {
                    activeDelegate.segment(frame, prompts, resolved)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (error: Exception) {
                    fallbackReason = delegateErrorReason(error)
                    null
                }
            if (delegated != null) {
                val valid =
                    delegated.width == frame.width && delegated.height == frame.height &&
                        delegated.foregroundCoverage.isFinite() && delegated.foregroundCoverage in 0f..1f
                if (valid) return Sam2SegmentationResult(delegated, resolved, null)
                fallbackReason = "delegate_invalid_output"
            } else if (fallbackReason == null) {
                fallbackReason = "delegate_returned_null"
            }
        }
        val matte = promptGuidedMatte(frame, prompts)
        return Sam2SegmentationResult(matte, PreferredNpuBackend.XNNPACK_CPU, fallbackReason)
    }

    private suspend fun promptGuidedMatte(
        frame: RgbFrameBuffer,
        prompts: List<Sam2PromptPoint>,
    ): SubjectMatteResult {
        val base = baseMatteEngine.estimateMatte(frame, PreferredNpuBackend.XNNPACK_CPU)
        if (prompts.isEmpty()) return base
        val w = frame.width
        val h = frame.height
        val out = ByteArray(w * h)
        var coverageSum = 0.0
        for (y in 0 until h) {
            currentCoroutineContext().ensureActive()
            val ny = if (h > 1) y.toFloat() / (h - 1) else 0.5f
            for (x in 0 until w) {
                val nx = if (w > 1) x.toFloat() / (w - 1) else 0.5f
                val offset = (y * w + x) * 3
                val r = (frame.rgbBytes[offset].toInt() and 0xFF).toFloat()
                val g = (frame.rgbBytes[offset + 1].toInt() and 0xFF).toFloat()
                val b = (frame.rgbBytes[offset + 2].toInt() and 0xFF).toFloat()
                var weighted = 0f
                var weightSum = 0f
                for (prompt in prompts) {
                    val dx = nx - prompt.xNorm
                    val dy = ny - prompt.yNorm
                    val sigma2 = 2f * PROMPT_SIGMA * PROMPT_SIGMA
                    val weight = exp(-((dx * dx + dy * dy) / sigma2))
                    val px = (prompt.xNorm * (w - 1)).roundToInt().coerceIn(0, w - 1)
                    val py = (prompt.yNorm * (h - 1)).roundToInt().coerceIn(0, h - 1)
                    val promptOffset = (py * w + px) * 3
                    val pr = (frame.rgbBytes[promptOffset].toInt() and 0xFF).toFloat()
                    val pg = (frame.rgbBytes[promptOffset + 1].toInt() and 0xFF).toFloat()
                    val pb = (frame.rgbBytes[promptOffset + 2].toInt() and 0xFF).toFloat()
                    val colorDistance = ((abs(r - pr) + abs(g - pg) + abs(b - pb)) / (3f * 255f))
                    val affinity = 1f - colorDistance.coerceIn(0f, 1f)
                    weighted += if (prompt.isForeground) weight * affinity else -weight * affinity
                    weightSum += weight
                }
                val combined = if (weightSum > 0f) ((weighted / weightSum + 1f) / 2f).coerceIn(0f, 1f) else 0.5f
                val base01 = (base.alphaBytes[y * w + x].toInt() and 0xFF) / 255f
                val refined = ((base01 * 0.4f) + (combined * 0.6f)).coerceIn(0f, 1f)
                val alpha = (refined * 255f).roundToInt().coerceIn(0, 255)
                out[y * w + x] = alpha.toByte()
                coverageSum += alpha / 255.0
            }
        }
        val coverage = (coverageSum / (w * h)).toFloat().takeIf(Float::isFinite) ?: 0f
        return SubjectMatteResult(w, h, out, PreferredNpuBackend.XNNPACK_CPU, coverage.coerceIn(0f, 1f))
    }

    companion object {
        const val MAX_SAM2_PROMPTS: Int = 32
        const val PROMPT_SIGMA: Float = 0.25f
    }
}

/** Dense monocular depth map in [0, 1] plus backend provenance. */
data class DepthMapResult(
    val width: Int,
    val height: Int,
    val depth01: FloatArray,
    val usedBackend: PreferredNpuBackend,
    val fallbackReason: String?,
) {
    init {
        require(width in 1..256 && height in 1..144) { "Invalid depth size: ${width}x$height" }
        require(depth01.size == width * height) { "depth01 size ${depth01.size} != ${width * height}" }
        require(depth01.all { it.isFinite() && it in 0f..1f }) { "depth01 must be finite within 0..1" }
    }

    override fun equals(other: Any?): Boolean =
        this === other || (
            other is DepthMapResult &&
                width == other.width &&
                height == other.height &&
                usedBackend == other.usedBackend &&
                fallbackReason == other.fallbackReason &&
                depth01.contentEquals(other.depth01)
        )

    override fun hashCode(): Int = Objects.hash(width, height, depth01.contentHashCode(), usedBackend, fallbackReason)
}

/** Reflection-free monocular depth delegate. */
interface DepthDelegate {
    suspend fun estimateDepth(
        frame: RgbFrameBuffer,
        backend: PreferredNpuBackend,
    ): DepthMapResult?
}

/** DepthAnythingV2 monocular depth with a deterministic Sobel/prior CPU fallback. */
class DepthAnythingV2Runner(
    private val npuManager: NpuAiInferenceApiManager? = null,
    private val delegate: DepthDelegate? = null,
) {
    suspend fun estimateDepth(frame: RgbFrameBuffer): DepthMapResult {
        currentCoroutineContext().ensureActive()
        val resolved = resolveBackend(npuManager)
        var fallbackReason: String? = null
        val activeDelegate = delegate
        if (delegate == null) {
            fallbackReason = "delegate_unavailable"
        } else {
            val delegated =
                try {
                    activeDelegate.estimateDepth(frame, resolved)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (error: Exception) {
                    fallbackReason = delegateErrorReason(error)
                    null
                }
            if (delegated != null) {
                if (delegated.width == frame.width && delegated.height == frame.height) return delegated
                fallbackReason = "delegate_invalid_output"
            } else if (fallbackReason == null) {
                fallbackReason = "delegate_returned_null"
            }
        }
        return cpuDepthMap(frame, fallbackReason)
    }

    private suspend fun cpuDepthMap(
        frame: RgbFrameBuffer,
        fallbackReason: String?,
    ): DepthMapResult {
        val w = frame.width
        val h = frame.height
        val luma = FloatArray(w * h)
        for (i in luma.indices) {
            val offset = i * 3
            val r = (frame.rgbBytes[offset].toInt() and 0xFF) / 255f
            val g = (frame.rgbBytes[offset + 1].toInt() and 0xFF) / 255f
            val b = (frame.rgbBytes[offset + 2].toInt() and 0xFF) / 255f
            luma[i] = (0.299f * r + 0.587f * g + 0.114f * b).coerceIn(0f, 1f)
        }
        val depth = FloatArray(w * h)
        for (y in 0 until h) {
            currentCoroutineContext().ensureActive()
            val prior = if (h > 1) y.toFloat() / (h - 1) else 0f
            for (x in 0 until w) {
                val edge = sobelMagnitude(luma, w, h, x, y) / SOBEL_MAX_MAGNITUDE
                val blended = 0.5f * prior + 0.25f * luma[y * w + x] + 0.25f * edge
                depth[y * w + x] = if (blended.isFinite()) blended.coerceIn(0f, 1f) else 0f
            }
        }
        return DepthMapResult(w, h, depth, PreferredNpuBackend.XNNPACK_CPU, fallbackReason)
    }

    private fun sobelMagnitude(
        luma: FloatArray,
        w: Int,
        h: Int,
        x: Int,
        y: Int,
    ): Float {
        val x0 = (x - 1).coerceIn(0, w - 1)
        val x2 = (x + 1).coerceIn(0, w - 1)
        val y0 = (y - 1).coerceIn(0, h - 1)
        val y2 = (y + 1).coerceIn(0, h - 1)
        val tl = luma[y0 * w + x0]
        val tc = luma[y0 * w + x]
        val tr = luma[y0 * w + x2]
        val ml = luma[y * w + x0]
        val mr = luma[y * w + x2]
        val bl = luma[y2 * w + x0]
        val bc = luma[y2 * w + x]
        val br = luma[y2 * w + x2]
        val gx = -tl + tr - 2f * ml + 2f * mr - bl + br
        val gy = -tl - 2f * tc - tr + bl + 2f * bc + br
        return sqrt(gx * gx + gy * gy)
    }

    companion object {
        const val SOBEL_MAX_MAGNITUDE: Float = 4f * 1.4142135f
    }
}

/** Mono PCM audio for offline captioning; [samples] is retained without copying and must stay read-only. */
class MonoPcmBuffer(
    val sampleRateHz: Int,
    val samples: FloatArray,
) {
    init {
        require(sampleRateHz in MIN_SAMPLE_RATE_HZ..MAX_SAMPLE_RATE_HZ) { "sampleRateHz out of range: $sampleRateHz" }
        require(samples.size <= MAX_WHISPER_SAMPLES) { "samples.size ${samples.size} > $MAX_WHISPER_SAMPLES" }
    }

    companion object {
        const val MIN_SAMPLE_RATE_HZ: Int = 8_000
        const val MAX_SAMPLE_RATE_HZ: Int = 48_000
        const val MAX_WHISPER_SAMPLES: Int = 48_000 * 60
    }
}

/** One timed caption segment emitted by Whisper; maps 1:1 onto a [SubtitleCue]. */
data class WhisperCaptionSegment(
    val startUs: Long,
    val endUs: Long,
    val text: String,
    val confidence: Float,
) {
    init {
        require(startUs >= 0L && startUs < endUs) { "Invalid segment interval: $startUs..$endUs" }
        require(text.isNotBlank()) { "Segment text must not be blank" }
        require(confidence.isFinite() && confidence in 0f..1f) { "confidence out of range: $confidence" }
    }

    fun toSubtitleCue(index: Int): SubtitleCue =
        SubtitleCue(index = index, startUs = startUs, endUs = endUs, text = text)
}

/** Whisper output plus backend provenance; converts losslessly to a WebVTT [SubtitleTrack]. */
data class WhisperCaptionResult(
    val segments: List<WhisperCaptionSegment>,
    val usedBackend: PreferredNpuBackend,
    val fallbackReason: String?,
) {
    fun toSubtitleTrack(): SubtitleTrack =
        SubtitleTrack(SubtitleFormat.WEBVTT, segments.mapIndexed { i, s -> s.toSubtitleCue(i + 1) })
}

/** Reflection-free Whisper transcription delegate. */
interface WhisperDelegate {
    suspend fun transcribe(
        audio: MonoPcmBuffer,
        backend: PreferredNpuBackend,
    ): WhisperCaptionResult?
}

/** Whisper offline captions with a deterministic 20 ms RMS VAD CPU fallback. */
class WhisperCaptionRunner(
    private val npuManager: NpuAiInferenceApiManager? = null,
    private val delegate: WhisperDelegate? = null,
) {
    suspend fun transcribe(audio: MonoPcmBuffer): WhisperCaptionResult {
        currentCoroutineContext().ensureActive()
        val resolved = resolveBackend(npuManager)
        var fallbackReason: String? = null
        val activeDelegate = delegate
        if (delegate == null) {
            fallbackReason = "delegate_unavailable"
        } else {
            val delegated =
                try {
                    activeDelegate.transcribe(audio, resolved)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (error: Exception) {
                    fallbackReason = delegateErrorReason(error)
                    null
                }
            if (delegated != null) {
                if (hasOrderedSegments(delegated.segments)) return delegated
                fallbackReason = "delegate_invalid_output"
            } else if (fallbackReason == null) {
                fallbackReason = "delegate_returned_null"
            }
        }
        return vadCaptions(audio, fallbackReason)
    }

    private fun hasOrderedSegments(segments: List<WhisperCaptionSegment>): Boolean {
        var previousEndUs = Long.MIN_VALUE
        for (segment in segments) {
            val ordered = segment.startUs >= previousEndUs && segment.endUs > segment.startUs
            if (!ordered || segment.text.isBlank() || segment.confidence !in 0f..1f) return false
            previousEndUs = segment.endUs
        }
        return true
    }

    private suspend fun vadCaptions(
        audio: MonoPcmBuffer,
        fallbackReason: String?,
    ): WhisperCaptionResult {
        val windowSamples = (audio.sampleRateHz / 50).coerceAtLeast(1)
        val segments = mutableListOf<WhisperCaptionSegment>()
        var windowStart = 0
        var speechStart = -1
        var speechEnergy = 0.0
        var speechWindows = 0
        while (windowStart < audio.samples.size) {
            currentCoroutineContext().ensureActive()
            val windowEnd = minOf(windowStart + windowSamples, audio.samples.size)
            var sumSquares = 0.0
            for (i in windowStart until windowEnd) {
                val sample = audio.samples[i].takeIf(Float::isFinite) ?: 0f
                sumSquares += sample.toDouble() * sample
            }
            val span = (windowEnd - windowStart).coerceAtLeast(1)
            val rms = sqrt(sumSquares / span).toFloat()
            if (rms >= VAD_RMS_THRESHOLD) {
                if (speechStart < 0) {
                    speechStart = windowStart
                    speechEnergy = 0.0
                    speechWindows = 0
                }
                speechEnergy += rms
                speechWindows++
            } else if (speechStart >= 0) {
                segments += captionSegment(audio, speechStart, windowStart, speechEnergy, speechWindows, segments.size)
                speechStart = -1
            }
            windowStart = windowEnd
        }
        if (speechStart >= 0) {
            segments +=
                captionSegment(audio, speechStart, audio.samples.size, speechEnergy, speechWindows, segments.size)
        }
        return WhisperCaptionResult(segments, PreferredNpuBackend.XNNPACK_CPU, fallbackReason)
    }

    private fun captionSegment(
        audio: MonoPcmBuffer,
        startSample: Int,
        endSample: Int,
        energySum: Double,
        windows: Int,
        index: Int,
    ): WhisperCaptionSegment {
        val startUs = startSample.toLong() * 1_000_000L / audio.sampleRateHz
        val rawEndUs = endSample.toLong() * 1_000_000L / audio.sampleRateHz
        val endUs = rawEndUs.coerceAtLeast(startUs + 1L)
        val meanRms = (energySum / windows.coerceAtLeast(1)).toFloat()
        val confidence = (meanRms / CONFIDENCE_FULL_SCALE_RMS).coerceIn(0f, 1f)
        return WhisperCaptionSegment(startUs, endUs, "Speech segment ${index + 1}", confidence)
    }

    companion object {
        const val VAD_RMS_THRESHOLD: Float = 0.02f
        const val CONFIDENCE_FULL_SCALE_RMS: Float = 0.5f
    }
}

/** Interpolated frame at fraction [t] between two endpoint frames. */
data class RifeInterpolationResult(
    val frame: RgbFrameBuffer,
    val t: Float,
    val usedBackend: PreferredNpuBackend,
    val fallbackReason: String?,
)

/** Reflection-free RIFE frame interpolation delegate. */
interface RifeDelegate {
    suspend fun interpolate(
        frameA: RgbFrameBuffer,
        frameB: RgbFrameBuffer,
        t: Float,
        backend: PreferredNpuBackend,
    ): RgbFrameBuffer?
}

/** RIFE slow-motion interpolation with a deterministic linear-blend CPU fallback. */
class RifeSlowMoRunner(
    private val npuManager: NpuAiInferenceApiManager? = null,
    private val delegate: RifeDelegate? = null,
) {
    suspend fun interpolate(
        frameA: RgbFrameBuffer,
        frameB: RgbFrameBuffer,
        t: Float,
    ): RifeInterpolationResult {
        require(frameA.width == frameB.width && frameA.height == frameB.height) {
            "Frame dimensions differ: ${frameA.width}x${frameA.height} vs ${frameB.width}x${frameB.height}"
        }
        require(t.isFinite() && t in 0f..1f) { "t out of range: $t" }
        currentCoroutineContext().ensureActive()
        val resolved = resolveBackend(npuManager)
        var fallbackReason: String? = null
        val activeDelegate = delegate
        if (delegate == null) {
            fallbackReason = "delegate_unavailable"
        } else {
            val delegated =
                try {
                    activeDelegate.interpolate(frameA, frameB, t, resolved)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (error: Exception) {
                    fallbackReason = delegateErrorReason(error)
                    null
                }
            if (delegated != null) {
                if (delegated.width == frameA.width && delegated.height == frameA.height) {
                    return RifeInterpolationResult(delegated, t, resolved, null)
                }
                fallbackReason = "delegate_invalid_output"
            } else if (fallbackReason == null) {
                fallbackReason = "delegate_returned_null"
            }
        }
        return RifeInterpolationResult(blend(frameA, frameB, t), t, PreferredNpuBackend.XNNPACK_CPU, fallbackReason)
    }

    private suspend fun blend(
        frameA: RgbFrameBuffer,
        frameB: RgbFrameBuffer,
        t: Float,
    ): RgbFrameBuffer {
        if (t == 0f) return RgbFrameBuffer(frameA.width, frameA.height, frameA.rgbBytes.copyOf())
        if (t == 1f) return RgbFrameBuffer(frameB.width, frameB.height, frameB.rgbBytes.copyOf())
        val count = frameA.width * frameA.height * 3
        val out = ByteArray(count)
        for (i in 0 until count) {
            if (i % 1024 == 0) currentCoroutineContext().ensureActive()
            val a = frameA.rgbBytes[i].toInt() and 0xFF
            val b = frameB.rgbBytes[i].toInt() and 0xFF
            out[i] = ((1f - t) * a + t * b).roundToInt().coerceIn(0, 255).toByte()
        }
        return RgbFrameBuffer(frameA.width, frameA.height, out)
    }
}

private suspend fun resolveBackend(npuManager: NpuAiInferenceApiManager?): PreferredNpuBackend =
    try {
        npuManager?.selectPreferredBackend() ?: PreferredNpuBackend.XNNPACK_CPU
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        PreferredNpuBackend.XNNPACK_CPU
    }

private fun delegateErrorReason(error: Exception): String = "delegate_error: ${error::class.simpleName ?: "Exception"}"
