package com.kinetix3d.media

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sqrt

private fun Float.finiteOr(fallback: Float): Float = if (isFinite()) this else fallback

/** Sidechain ducking role for a clip in a multi-track mix. */
enum class AudioDuckingRole {
    /** Standard clip: neither triggers nor receives ducking. */
    NONE,

    /** Priority track (e.g. dialogue / V1 voiceover) that triggers ducking on [DUCKED] tracks. */
    TRIGGER,

    /** Background track (e.g. A1 music bed) attenuated whenever [TRIGGER] energy exceeds threshold. */
    DUCKED,
}

/** Envelope shape for clip fade-in / fade-out ramps. */
enum class FadeCurveType {
    LINEAR,
    RAISED_COSINE,
}

/**
 * Pure-JVM clip fade gain evaluator + stateful sidechain ducking envelope follower.
 * Operates exclusively on primitive [FloatArray] stereo blocks with zero boxing.
 */
object AudioFadeMath {
    /**
     * Computes clip fade gain in `[0f, 1f]` at [offsetInClipUs] within a clip of [clipDurationUs].
     * When `fadeInUs + fadeOutUs > clipDurationUs`, both fades scale proportionally so there is no jump.
     */
    fun fadeGainAt(
        offsetInClipUs: Long,
        clipDurationUs: Long,
        fadeInUs: Long,
        fadeOutUs: Long,
        curve: FadeCurveType = FadeCurveType.RAISED_COSINE,
    ): Float {
        if (clipDurationUs <= 0L) return 1f
        val pos = offsetInClipUs.coerceIn(0L, clipDurationUs)
        var inUs = fadeInUs.coerceAtLeast(0L)
        var outUs = fadeOutUs.coerceAtLeast(0L)
        val sum = inUs + outUs
        if (sum > clipDurationUs && sum > 0L) {
            val scale = clipDurationUs.toDouble() / sum.toDouble()
            inUs = (inUs * scale).toLong()
            outUs = (outUs * scale).toLong()
        }
        var gain = 1f
        if (inUs > 0L && pos < inUs) {
            gain = minOf(gain, shape(pos.toFloat() / inUs.toFloat(), curve))
        }
        val remaining = clipDurationUs - pos
        if (outUs > 0L && remaining < outUs) {
            gain = minOf(gain, shape(remaining.toFloat() / outUs.toFloat(), curve))
        }
        return gain.finiteOr(1f).coerceIn(0f, 1f)
    }

    private fun shape(
        t: Float,
        curve: FadeCurveType,
    ): Float {
        val x = t.finiteOr(0f).coerceIn(0f, 1f)
        return when (curve) {
            FadeCurveType.LINEAR -> {
                x
            }

            FadeCurveType.RAISED_COSINE -> {
                (0.5f * (1f - cos(PI * x.toDouble()).toFloat())).finiteOr(0f).coerceIn(0f, 1f)
            }
        }
    }

    /** Converts decibels to linear gain (`0 dB -> 1.0f`, `-12 dB -> ~0.251f`). */
    fun dbToLinear(db: Float): Float = if (!db.isFinite()) 1f else 10.0.pow(db.coerceIn(-60f, 12f) / 20.0).toFloat()
}

/**
 * Stateful block-level sidechain ducking envelope follower.
 * Measures trigger-bus RMS per block, smoothly ramps attenuation toward [targetDuckLinear]
 * when trigger RMS >= [thresholdLinear], and releases smoothly back to `1.0f` when below.
 */
class AudioDuckingEnvelope(
    private val sampleRate: Int = OFFLINE_OUTPUT_SAMPLE_RATE,
    private val thresholdLinear: Float = 0.04f,
    private val duckGainDb: Float = -12f,
    private val attackSeconds: Float = 0.015f,
    private val releaseSeconds: Float = 0.250f,
) {
    private val safeSampleRate: Int = sampleRate.coerceAtLeast(1)
    private val safeThresholdLinear: Float = thresholdLinear.finiteOr(0.04f).coerceAtLeast(0f)
    private val safeAttackSeconds: Float = attackSeconds.finiteOr(0.015f).coerceAtLeast(0.001f)
    private val safeReleaseSeconds: Float = releaseSeconds.finiteOr(0.250f).coerceAtLeast(0.005f)
    private val targetDuckLinear: Float = AudioFadeMath.dbToLinear(duckGainDb.finiteOr(-12f).coerceIn(-36f, 0f))
    private var currentGain: Float = 1f

    fun currentGain(): Float = currentGain

    fun reset() {
        currentGain = 1f
    }

    /**
     * Computes the per-block ducking gain for [duckedBlock] given the concurrent [triggerBlock]
     * and scales [duckedBlock] in place with sample-accurate exponential smoothing.
     */
    fun applyInPlace(
        triggerBlock: FloatArray,
        duckedBlock: FloatArray,
        channels: Int = OFFLINE_OUTPUT_CHANNELS,
        frameLimit: Int = minOf(triggerBlock.size, duckedBlock.size) / channels.coerceAtLeast(1),
    ): Float {
        val ch = channels.coerceAtLeast(1)
        val frames = minOf(frameLimit, minOf(triggerBlock.size, duckedBlock.size) / ch)
        if (frames <= 0) return currentGain

        var sumSq = 0.0
        val triggerCount = frames * ch
        for (i in 0 until triggerCount) {
            val s = triggerBlock[i]
            if (s.isFinite()) sumSq += (s * s).toDouble()
        }
        val rms = sqrt(sumSq / triggerCount.coerceAtLeast(1)).toFloat()
        val target = if (rms >= safeThresholdLinear) targetDuckLinear else 1f
        val coeff =
            if (target < currentGain) {
                exp(-1.0 / (safeAttackSeconds * safeSampleRate)).toFloat()
            } else {
                exp(-1.0 / (safeReleaseSeconds * safeSampleRate)).toFloat()
            }

        var g = currentGain
        for (f in 0 until frames) {
            g = target + (g - target) * coeff
            val base = f * ch
            for (c in 0 until ch) {
                duckedBlock[base + c] *= g
            }
        }
        currentGain = g.finiteOr(1f).coerceIn(0f, 1f)
        return currentGain
    }
}
