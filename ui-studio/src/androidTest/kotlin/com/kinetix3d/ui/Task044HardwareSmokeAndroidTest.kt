package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.media.AudioFormatDecodeHelper
import com.kinetix3d.media.AudioTimeRemapResampler
import com.kinetix3d.media.CfrResampler
import com.kinetix3d.media.StreamingBeatAccumulator
import com.kinetix3d.render.RenderViewInputSanitizer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.round
import kotlin.math.sin

/**
 * TASK-044 consolidated hardware smoke (SM-M366B SDK 37 and AVD): the 5
 * cross-module public-API checks from §4.1 (render-view sanitizer, streaming
 * beat NaN sensitivity, decode bounds, resampler overflow, CFR monotonicity).
 * No Compose or UI-test framework is used here; the failure-aware TestWatcher
 * writes files/wave_044_out/wave_metrics.json.
 */
@RunWith(AndroidJUnit4::class)
class Task044HardwareSmokeAndroidTest {
    @get:Rule
    val testWatcher: TestWatcher =
        object : TestWatcher() {
            override fun failed(
                e: Throwable,
                description: Description,
            ) {
                hasFailure = true
            }

            override fun finished(description: Description) {
                val pssKb = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
                peakPssKb = maxOf(peakPssKb, pssKb).coerceAtLeast(1)
                if (pssKb !in 1 until PSS_LIMIT_KB) hasFailure = true
                val outDir = File(context.filesDir, OUT_DIR_NAME).apply { mkdirs() }
                val pass = !hasFailure && verifiedChecks.size >= EXPECTED_CHECKS && peakPssKb in 1 until PSS_LIMIT_KB
                val json =
                    JSONObject()
                        .put("status", if (pass) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "wave_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun renderViewSanitizerNanSafe() {
        assertEquals(0.25f, RenderViewInputSanitizer.sanitizePreviewScale(Float.NaN), 0f)
        assertEquals(1f, RenderViewInputSanitizer.sanitizeViewerSplitFraction(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0.5f, RenderViewInputSanitizer.sanitizePreviewScale(0.5f), 0f)
        assertEquals(0.25f, RenderViewInputSanitizer.sanitizeViewerSplitFraction(0.25f), 0f)
        verifiedChecks += "render_view_sanitizer_nan_safe"
    }

    @Test
    fun streamingBeatAccumulatorNanSensitivitySafe() {
        val acc = StreamingBeatAccumulator(sampleRate = 48_000, hopSize = 512)
        val scratch = FloatArray(2)
        for (p in 0 until 8) {
            for (i in 0 until 2_000) {
                val v = (sin(2.0 * Math.PI * 60.0 * (i / 48_000.0)).toFloat() * 0.9f)
                scratch[0] = v
                scratch[1] = v
                acc.feedInterleavedPcmFloat(scratch, 2)
            }
            acc.feedInterleavedPcmFloat(FloatArray(12_000 * 2), 12_000 * 2)
        }
        val result = acc.finish(sensitivity = Float.NaN, minSpacingMs = 150)
        assertTrue(result.beatPtsUs.isNotEmpty())
        assertTrue(result.bpm.isFinite())
        verifiedChecks += "streaming_beat_accumulator_nan_sensitivity_safe"
    }

    @Test
    fun audioFormatDecodeHelperBoundsSafe() {
        val buf = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
        buf
            .asShortBuffer()
            .put(1000)
            .put(-1000)
            .put(500)
            .put(-500)
        val out = AudioFormatDecodeHelper.decodePcmBytesToFloats(buf, offset = 4, size = Int.MAX_VALUE, pcmEncoding = 2)
        assertEquals(2, out.size)
        assertEquals(0, AudioFormatDecodeHelper.decodePcmBytesToFloats(buf, -1, 4, 2).size)
        verifiedChecks += "audio_format_decode_helper_bounds_safe"
    }

    @Test
    fun audioTimeRemapResamplerOverflowSafe() {
        val remap = AudioTimeRemapResampler()
        assertEquals(Int.MAX_VALUE, remap.sourceFramesNeeded(Int.MAX_VALUE, 16.0))
        val huge = AudioTimeRemapResampler(capacityFrames = Int.MAX_VALUE)
        assertEquals(AudioTimeRemapResampler.MAX_CAPACITY_FRAMES, huge.freeInputFrames())
        verifiedChecks += "audio_time_remap_resampler_overflow_safe"
    }

    @Test
    fun cfrResamplerLargePtsMonotonic() {
        val r = CfrResampler()
        val first = r.evaluate(0L, 30) as CfrResampler.Decision.Emit
        val huge = r.evaluate(100_000_000_000_000L, 30) as CfrResampler.Decision.Emit
        val next = r.evaluate(100_000_000_033_333L, 30) as CfrResampler.Decision.Emit
        val all = first.ptsUsList + huge.ptsUsList + next.ptsUsList
        assertTrue(all.zipWithNext().all { (a, b) -> b > a })
        assertTrue(all.all { it >= 0L })
        verifiedChecks += "cfr_resampler_large_pts_monotonic"
    }

    private companion object {
        private const val OUT_DIR_NAME = "wave_044_out"
        private const val PSS_LIMIT_KB = 389120
        private const val EXPECTED_CHECKS = 5
        private var peakPssKb = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
