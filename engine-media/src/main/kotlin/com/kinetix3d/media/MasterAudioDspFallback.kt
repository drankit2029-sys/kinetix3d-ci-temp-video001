/*
 * Kinetix3D Studio — :engine-media
 * Pure-Kotlin mirror of the Rust fused master-bus DSP (TASK-P0D §1.2).
 * Math must match engine-media/rust `process_master_block` within 1e-5:
 * 80 Hz Butterworth HPF + 3-band EQ (200 Hz shelf / 1 kHz peak Q0.7 /
 * 4 kHz shelf) -> stereo-linked soft-knee compressor (6 dB knee) ->
 * master*makeup gain -> continuous tanh-knee soft limiter.
 *
 * TASK-015: the low-shelf a2 sign now matches the RBJ cookbook and the Rust
 * core, every DSP scalar is guarded with isFinite(), and the per-block /
 * per-frame heap allocations (Biquad objects, floatArrayOf, FloatArray(2))
 * are gone: coefficients live in scalar locals and state is stepped in place.
 */

package com.kinetix3d.media

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

object MasterAudioDspFallback {
    private const val FLAT_EPS = 0.001f

    /** DF-II transposed biquad step writing directly into [state] at [off]. */
    private inline fun biquadStep(
        x: Float,
        b0: Float,
        b1: Float,
        b2: Float,
        a1: Float,
        a2: Float,
        state: FloatArray,
        off: Int,
    ): Float {
        val y = b0 * x + state[off]
        state[off] = b1 * x - a1 * y + state[off + 1]
        state[off + 1] = b2 * x - a2 * y
        return y
    }

    /** RBJ low/high shelf coefficients (S = 1); normalized scalars are passed to [apply]. */
    private inline fun shelfCoeffs(
        rate: Float,
        freq: Float,
        gainDb: Float,
        high: Boolean,
        apply: (b0: Float, b1: Float, b2: Float, a1: Float, a2: Float) -> Unit,
    ) {
        if (abs(gainDb) < FLAT_EPS) {
            apply(1f, 0f, 0f, 0f, 0f)
            return
        }
        val a = 10f.pow(gainDb / 40f)
        val w0 = 2f * PI.toFloat() * freq / rate
        val cosW = cos(w0)
        val alpha = sin(w0) / 2f * sqrt(2f)
        val twoSqrtAAlpha = 2f * sqrt(a) * alpha
        val b0: Float
        val b1: Float
        val b2: Float
        val a0: Float
        val a1: Float
        val a2: Float
        if (high) {
            b0 = a * ((a + 1f) + (a - 1f) * cosW + twoSqrtAAlpha)
            b1 = -2f * a * ((a - 1f) + (a + 1f) * cosW)
            b2 = a * ((a + 1f) + (a - 1f) * cosW - twoSqrtAAlpha)
            a0 = (a + 1f) - (a - 1f) * cosW + twoSqrtAAlpha
            a1 = 2f * ((a - 1f) - (a + 1f) * cosW)
            a2 = (a + 1f) - (a - 1f) * cosW - twoSqrtAAlpha
        } else {
            b0 = a * ((a + 1f) - (a - 1f) * cosW + twoSqrtAAlpha)
            b1 = 2f * a * ((a - 1f) - (a + 1f) * cosW)
            b2 = a * ((a + 1f) - (a - 1f) * cosW - twoSqrtAAlpha)
            a0 = (a + 1f) + (a - 1f) * cosW + twoSqrtAAlpha
            a1 = -2f * ((a - 1f) + (a + 1f) * cosW)
            a2 = (a + 1f) + (a - 1f) * cosW - twoSqrtAAlpha
        }
        apply(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
    }

    /** RBJ peaking EQ coefficients; normalized scalars are passed to [apply]. */
    private inline fun peakCoeffs(
        rate: Float,
        freq: Float,
        q: Float,
        gainDb: Float,
        apply: (b0: Float, b1: Float, b2: Float, a1: Float, a2: Float) -> Unit,
    ) {
        if (abs(gainDb) < FLAT_EPS) {
            apply(1f, 0f, 0f, 0f, 0f)
            return
        }
        val a = 10f.pow(gainDb / 40f)
        val w0 = 2f * PI.toFloat() * freq / rate
        val cosW = cos(w0)
        val alpha = sin(w0) / (2f * q.coerceAtLeast(0.01f))
        val a0 = 1f + alpha / a
        apply((1f + alpha * a) / a0, -2f * cosW / a0, (1f - alpha * a) / a0, -2f * cosW / a0, (1f - alpha / a) / a0)
    }

    /** 2nd-order Butterworth high-pass coefficients; normalized scalars are passed to [apply]. */
    private inline fun highPassCoeffs(
        rate: Float,
        freq: Float,
        apply: (b0: Float, b1: Float, b2: Float, a1: Float, a2: Float) -> Unit,
    ) {
        val w0 = 2f * PI.toFloat() * freq / rate
        val cosW = cos(w0)
        val alpha = sin(w0) / (2f * (1f / sqrt(2f)))
        val a0 = 1f + alpha
        apply((1f + cosW) / 2f / a0, -(1f + cosW) / a0, (1f + cosW) / 2f / a0, -2f * cosW / a0, (1f - alpha) / a0)
    }

    @Suppress("LongParameterList")
    fun processMasterBlock(
        samples: FloatArray,
        frameCount: Int,
        sampleRate: Float,
        masterGain: Float,
        lowDb: Float,
        midDb: Float,
        highDb: Float,
        highPassEnabled: Boolean,
        compThresholdDb: Float,
        compRatio: Float,
        compAttackMs: Float,
        compReleaseMs: Float,
        compMakeupDb: Float,
        limiterCeiling: Float,
        eqState: FloatArray,
        compState: FloatArray,
    ) {
        if (eqState.size < 16 || compState.size < 2) return
        val frames = minOf(frameCount.coerceAtLeast(0), samples.size / 2)
        if (frames == 0) return
        val rate = if (sampleRate.isFinite() && sampleRate > 0f) sampleRate else 48_000f
        val safeLow = if (lowDb.isFinite()) lowDb else 0f
        val safeMid = if (midDb.isFinite()) midDb else 0f
        val safeHigh = if (highDb.isFinite()) highDb else 0f
        val safeThreshold = if (compThresholdDb.isFinite()) compThresholdDb else 0f
        val safeRatio = if (compRatio.isFinite()) compRatio else 1f
        val safeAttackMs = if (compAttackMs.isFinite()) compAttackMs else 10f
        val safeReleaseMs = if (compReleaseMs.isFinite()) compReleaseMs else 120f

        var lowB0 = 1f
        var lowB1 = 0f
        var lowB2 = 0f
        var lowA1 = 0f
        var lowA2 = 0f
        shelfCoeffs(rate, 200f, safeLow, high = false) { b0, b1, b2, a1, a2 ->
            lowB0 = b0
            lowB1 = b1
            lowB2 = b2
            lowA1 = a1
            lowA2 = a2
        }
        var midB0 = 1f
        var midB1 = 0f
        var midB2 = 0f
        var midA1 = 0f
        var midA2 = 0f
        peakCoeffs(rate, 1_000f, 0.7f, safeMid) { b0, b1, b2, a1, a2 ->
            midB0 = b0
            midB1 = b1
            midB2 = b2
            midA1 = a1
            midA2 = a2
        }
        var highB0 = 1f
        var highB1 = 0f
        var highB2 = 0f
        var highA1 = 0f
        var highA2 = 0f
        shelfCoeffs(rate, 4_000f, safeHigh, high = true) { b0, b1, b2, a1, a2 ->
            highB0 = b0
            highB1 = b1
            highB2 = b2
            highA1 = a1
            highA2 = a2
        }
        var hpfB0 = 1f
        var hpfB1 = 0f
        var hpfB2 = 0f
        var hpfA1 = 0f
        var hpfA2 = 0f
        if (highPassEnabled) {
            highPassCoeffs(rate, 80f) { b0, b1, b2, a1, a2 ->
                hpfB0 = b0
                hpfB1 = b1
                hpfB2 = b2
                hpfA1 = a1
                hpfA2 = a2
            }
        }
        val compBypass = safeRatio <= 1.001f || safeThreshold >= 0f
        val attackCoeff = exp(-1f / ((safeAttackMs / 1000f).coerceAtLeast(0.0001f) * rate))
        val releaseCoeff = exp(-1f / ((safeReleaseMs / 1000f).coerceAtLeast(0.0001f) * rate))
        val kneeDb = 6f
        val makeup = if (compMakeupDb.isFinite()) 10f.pow(compMakeupDb.coerceIn(0f, 12f) / 20f) else 1f
        val ceiling = if (limiterCeiling.isFinite()) limiterCeiling.coerceIn(0.1f, 1f) else 0.98f
        val linearCeiling = 0.85f * ceiling
        val gain = if (masterGain.isFinite()) masterGain else 1f
        val totalGain = if (compBypass) gain else gain * makeup

        for (frame in 0 until frames) {
            var ch0 = 0f
            var ch1 = 0f
            for (ch in 0 until 2) {
                var x = samples[frame * 2 + ch]
                if (!x.isFinite()) x = 0f
                x = biquadStep(x, hpfB0, hpfB1, hpfB2, hpfA1, hpfA2, eqState, 12 + ch * 2)
                val base = ch * 6
                x = biquadStep(x, lowB0, lowB1, lowB2, lowA1, lowA2, eqState, base)
                x = biquadStep(x, midB0, midB1, midB2, midA1, midA2, eqState, base + 2)
                x = biquadStep(x, highB0, highB1, highB2, highA1, highA2, eqState, base + 4)
                if (ch == 0) ch0 = x else ch1 = x
            }
            var compGain = 1f
            if (compBypass) {
                compState[1] = 0f
            } else {
                val peak = maxOf(abs(ch0), abs(ch1))
                val coeff = if (peak > compState[0]) attackCoeff else releaseCoeff
                compState[0] = coeff * compState[0] + (1f - coeff) * peak
                val envDb = 20f * log10(compState[0].coerceAtLeast(1e-6f))
                val overDb = envDb - safeThreshold
                val grDb =
                    when {
                        overDb <= -kneeDb / 2f -> 0f
                        overDb < kneeDb / 2f -> {
                            val x = overDb + kneeDb / 2f
                            (1f / safeRatio.coerceAtLeast(1f) - 1f) * x * x / (2f * kneeDb)
                        }

                        else -> overDb / safeRatio.coerceAtLeast(1f) - overDb
                    }
                val target = grDb.coerceAtMost(0f)
                compState[1] = coeff * compState[1] + (1f - coeff) * target
                compGain = 10f.pow(compState[1].coerceAtMost(0f) / 20f)
            }
            for (ch in 0 until 2) {
                var y = (if (ch == 0) ch0 else ch1) * compGain * totalGain
                if (!y.isFinite()) y = 0f
                val absY = abs(y)
                val limited =
                    if (absY <= linearCeiling) {
                        y
                    } else {
                        val span = (ceiling - linearCeiling).coerceAtLeast(1e-6f)
                        val knee = tanh((absY - linearCeiling) / span)
                        (linearCeiling + span * knee) * if (y >= 0f) 1f else -1f
                    }
                samples[frame * 2 + ch] = if (limited.isFinite()) limited.coerceIn(-ceiling, ceiling) else 0f
            }
        }
    }

    /**
     * Zero-allocation 3-band EQ matching engine-media/rust `apply_eq`:
     * low shelf 200 Hz, peak 1 kHz Q 0.7, high shelf 4 kHz. [state] is
     * 6 floats per channel (z1/z2 per band), carried across blocks.
     */
    @Suppress("LongParameterList")
    fun applyEq(
        samples: FloatArray,
        frameCount: Int,
        lowDb: Float,
        midDb: Float,
        highDb: Float,
        sampleRate: Float,
        channels: Int,
        state: FloatArray,
    ) {
        val safeLow = if (lowDb.isFinite()) lowDb else 0f
        val safeMid = if (midDb.isFinite()) midDb else 0f
        val safeHigh = if (highDb.isFinite()) highDb else 0f
        if (abs(safeLow) < FLAT_EPS && abs(safeMid) < FLAT_EPS && abs(safeHigh) < FLAT_EPS) return
        val ch = channels.coerceIn(1, 2)
        if (state.size < ch * 6) return
        val rate = if (sampleRate.isFinite() && sampleRate > 0f) sampleRate else 48_000f
        val sampleCount = minOf(frameCount.coerceAtLeast(0) * ch, samples.size)
        var lowB0 = 1f
        var lowB1 = 0f
        var lowB2 = 0f
        var lowA1 = 0f
        var lowA2 = 0f
        shelfCoeffs(rate, 200f, safeLow, high = false) { b0, b1, b2, a1, a2 ->
            lowB0 = b0
            lowB1 = b1
            lowB2 = b2
            lowA1 = a1
            lowA2 = a2
        }
        var midB0 = 1f
        var midB1 = 0f
        var midB2 = 0f
        var midA1 = 0f
        var midA2 = 0f
        peakCoeffs(rate, 1_000f, 0.7f, safeMid) { b0, b1, b2, a1, a2 ->
            midB0 = b0
            midB1 = b1
            midB2 = b2
            midA1 = a1
            midA2 = a2
        }
        var highB0 = 1f
        var highB1 = 0f
        var highB2 = 0f
        var highA1 = 0f
        var highA2 = 0f
        shelfCoeffs(rate, 4_000f, safeHigh, high = true) { b0, b1, b2, a1, a2 ->
            highB0 = b0
            highB1 = b1
            highB2 = b2
            highA1 = a1
            highA2 = a2
        }
        for (i in 0 until sampleCount) {
            val base = (i % ch) * 6
            var value = samples[i]
            if (!value.isFinite()) value = 0f
            value = biquadStep(value, lowB0, lowB1, lowB2, lowA1, lowA2, state, base)
            value = biquadStep(value, midB0, midB1, midB2, midA1, midA2, state, base + 2)
            value = biquadStep(value, highB0, highB1, highB2, highA1, highA2, state, base + 4)
            samples[i] = value
        }
    }
}
