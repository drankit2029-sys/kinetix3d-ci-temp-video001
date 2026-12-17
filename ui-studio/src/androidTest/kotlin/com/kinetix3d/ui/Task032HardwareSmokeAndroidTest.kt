package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import android.os.StrictMode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.render.KinetixRenderView
import com.kinetix3d.render.SynchronousVideoFramePolicy
import com.kinetix3d.render.export.GifExporter
import com.kinetix3d.render.text.Text2DKernel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.round

/**
 * TASK-032 hardware smoke: no Compose test rule and no UI-test framework (AVD API <= 36,
 * SM-M366B SDK 37). Exercises the public :engine-render boundary APIs - sync-frame policy,
 * Text2D sanitizers, GIF buffer guards and StrictMode-safe render-view construction - while
 * a failure-aware TestWatcher writes task032_metrics.json.
 */
@RunWith(AndroidJUnit4::class)
class Task032HardwareSmokeAndroidTest {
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
                val outDir = File(context.filesDir, "task032_out").apply { mkdirs() }
                val json =
                    JSONObject()
                        .put("status", if (!hasFailure && verifiedChecks.size >= 3) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task032_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun syncFramePolicyGatesGopTargetEosAndInputDone() {
        assertFalse(SynchronousVideoFramePolicy.shouldRenderDecodedOutputFrame(true, 5_000L, 10_000L, false))
        assertTrue(SynchronousVideoFramePolicy.shouldRenderDecodedOutputFrame(true, 10_000L, 10_000L, false))
        assertTrue(SynchronousVideoFramePolicy.shouldRenderDecodedOutputFrame(true, 5_000L, 10_000L, true))
        assertTrue(SynchronousVideoFramePolicy.shouldRenderDecodedOutputFrame(true, 5_000L, 10_000L, false, true))
        assertFalse(SynchronousVideoFramePolicy.shouldRenderDecodedOutputFrame(false, 10_000L, 10_000L, true, true))
        verifiedChecks += "sync_frame_policy"
    }

    @Test
    fun text2dSanitizersBoundHostileValues() {
        assertEquals(48f, Text2DKernel.sanitizeFontSizePx(Float.NaN), 1e-3f)
        assertEquals(1f, Text2DKernel.sanitizeFontSizePx(-3f), 1e-3f)
        assertEquals(512f, Text2DKernel.sanitizeFontSizePx(1e9f), 1e-3f)
        assertEquals(0f, Text2DKernel.sanitizeStrokeWidthPx(Float.POSITIVE_INFINITY), 1e-3f)
        assertEquals(128f, Text2DKernel.sanitizeStrokeWidthPx(500f), 1e-3f)
        assertEquals(0f, Text2DKernel.sanitizeShadowBlurPx(-1f), 1e-3f)
        assertEquals(64f, Text2DKernel.sanitizeShadowBlurPx(999f), 1e-3f)
        verifiedChecks += "text2d_sanitizers"
    }

    @Test
    fun gifStreamingRejectsUndersizedFramesAndEncodesExactOnes() {
        val exporter = GifExporter()
        val thrown =
            runCatching {
                exporter.encodeStreaming(4, 4, 2, 10, ByteArrayOutputStream(), frameProvider = { IntArray(3) })
            }.exceptionOrNull()
        assertTrue("expected IllegalArgumentException, got $thrown", thrown is IllegalArgumentException)
        val frames = exporter.encodeStreaming(4, 4, 2, 10, ByteArrayOutputStream(), frameProvider = { IntArray(16) })
        assertTrue("encoded frames: $frames", frames >= 1)
        verifiedChecks += "gif_buffer_guards"
    }

    @Test
    fun renderViewConstructsUnderDeathDiskReadPolicy() {
        val previous = StrictMode.getThreadPolicy()
        try {
            KinetixRenderView.allowTestFixtureAutoload = true
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy
                    .Builder()
                    .detectDiskReads()
                    .penaltyDeath()
                    .build(),
            )
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                KinetixRenderView(context).release()
            }
        } finally {
            StrictMode.setThreadPolicy(previous)
            KinetixRenderView.allowTestFixtureAutoload = false
        }
        verifiedChecks += "render_view_strictmode"
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
