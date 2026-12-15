/*
 * Kinetix3D Studio — :engine-media native bridge (Rust).
 *
 * Guarded load (TASK-P0D §1.2): host JVM unit tests run without the native
 * library; `processMasterBlockSafe` falls back to the pure-Kotlin
 * [MasterAudioDspFallback] with identical math.
 */

package com.kinetix3d.media

import android.util.Log

object KinetixAudioNative {
    private const val TAG = "KinetixAudioNative"

    val isNativeLoaded: Boolean =
        try {
            System.loadLibrary("kinetix_audio")
            Log.i(TAG, "libkinetix_audio loaded, abi=${abiVersion()}")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: ExceptionInInitializerError) {
            false
        }

    /** ABI version of the native Rust core (4). */
    external fun abiVersion(): Int

    external fun applyGainAndLimit(
        samples: FloatArray,
        gain: Float,
        limit: Float,
    )

    external fun applyCompressor(
        samples: FloatArray,
        threshold: Float,
        ratio: Float,
        attackSeconds: Float,
        releaseSeconds: Float,
        sampleRate: Float,
        state: FloatArray,
    )

    external fun applyEq(
        samples: FloatArray,
        lowDb: Float,
        midDb: Float,
        highDb: Float,
        sampleRate: Float,
        channels: Int,
        state: FloatArray,
    )

    /** Fused master bus: HPF + EQ + compressor + gain + tanh limiter. */
    @Suppress("LongParameterList")
    external fun processMasterBlock(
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
    )

    /** Native when loaded, pure-Kotlin fallback otherwise (never throws linkage errors). */
    @Suppress("LongParameterList")
    fun processMasterBlockSafe(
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
        // NEW-04: the frozen Rust core does not guard NaN in its biquads or
        // compressor, so sanitize every scalar before either DSP path.
        val safeRate = if (sampleRate.isFinite() && sampleRate > 0f) sampleRate else 48_000f
        val safeGain = if (masterGain.isFinite()) masterGain else 1f
        val safeLow = if (lowDb.isFinite()) lowDb else 0f
        val safeMid = if (midDb.isFinite()) midDb else 0f
        val safeHigh = if (highDb.isFinite()) highDb else 0f
        val safeThreshold = if (compThresholdDb.isFinite()) compThresholdDb else 0f
        val safeRatio = if (compRatio.isFinite()) compRatio else 1f
        val safeAttack = if (compAttackMs.isFinite()) compAttackMs else 10f
        val safeRelease = if (compReleaseMs.isFinite()) compReleaseMs else 120f
        val safeMakeup = if (compMakeupDb.isFinite()) compMakeupDb else 0f
        val safeCeiling = if (limiterCeiling.isFinite()) limiterCeiling else 0.98f
        if (isNativeLoaded) {
            runCatching {
                processMasterBlock(
                    samples,
                    frameCount,
                    safeRate,
                    safeGain,
                    safeLow,
                    safeMid,
                    safeHigh,
                    highPassEnabled,
                    safeThreshold,
                    safeRatio,
                    safeAttack,
                    safeRelease,
                    safeMakeup,
                    safeCeiling,
                    eqState,
                    compState,
                )
                return
            }
        }
        MasterAudioDspFallback.processMasterBlock(
            samples,
            frameCount,
            safeRate,
            safeGain,
            safeLow,
            safeMid,
            safeHigh,
            highPassEnabled,
            safeThreshold,
            safeRatio,
            safeAttack,
            safeRelease,
            safeMakeup,
            safeCeiling,
            eqState,
            compState,
        )
    }

    /**
     * NaN/Inf-safe 3-band bus EQ: native when loaded, zero-alloc Kotlin
     * fallback otherwise. Non-finite samples and parameters are sanitized.
     */
    @Suppress("LongParameterList")
    fun applyEqSafe(
        samples: FloatArray,
        frameCount: Int,
        lowDb: Float,
        midDb: Float,
        highDb: Float,
        sampleRate: Float,
        channels: Int,
        state: FloatArray,
    ) {
        val ch = channels.coerceIn(1, 2)
        val frames = minOf(frameCount.coerceAtLeast(0), samples.size / ch)
        val sampleCount = frames * ch
        if (sampleCount == 0 || state.size < ch * 6) return
        val safeLow = if (lowDb.isFinite()) lowDb else 0f
        val safeMid = if (midDb.isFinite()) midDb else 0f
        val safeHigh = if (highDb.isFinite()) highDb else 0f
        val safeRate = if (sampleRate.isFinite() && sampleRate > 0f) sampleRate else 48_000f
        if (isNativeLoaded && sampleCount == samples.size && state.size >= 12) {
            for (i in 0 until sampleCount) {
                if (!samples[i].isFinite()) samples[i] = 0f
            }
            runCatching {
                applyEq(samples, safeLow, safeMid, safeHigh, safeRate, ch, state)
                return
            }
        }
        MasterAudioDspFallback.applyEq(
            samples = samples,
            frameCount = frames,
            lowDb = safeLow,
            midDb = safeMid,
            highDb = safeHigh,
            sampleRate = safeRate,
            channels = ch,
            state = state,
        )
    }
}
