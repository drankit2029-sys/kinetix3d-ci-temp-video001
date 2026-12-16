package com.kinetix3d.ui

import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Debug
import android.os.Handler
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.render.AutoloadPlaybackPolicy
import com.kinetix3d.render.KinetixRenderView
import com.kinetix3d.render.LatchWatchdogPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.round

/**
 * TASK-025 Tier-2/Tier-3 hardware-safe smoke: no Compose test rule and no UI-test framework,
 * so it runs on the AVD (API <= 36) and the SM-M366B (SDK 37). Exercises the public
 * LatchWatchdogPolicy / AutoloadPlaybackPolicy, an ImageReader surface, and the public
 * KinetixRenderView host (SurfaceView created on the main thread), then writes
 * task025_metrics.json with the in-process PSS bound (< 380 MB).
 */
@RunWith(AndroidJUnit4::class)
class Task025HardwareSmokeAndroidTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val main = Handler(Looper.getMainLooper())
    private val verified = mutableListOf<String>()
    private val pssLimitKb = 389120 // 380 MB

    @Test
    fun hardwareSafeSubsystemsStayWithinMemoryBound() {
        assertEquals(6, LatchWatchdogPolicy.DEFAULT_MAX_RETRIES)
        val first =
            LatchWatchdogPolicy.nextRetryDecision(
                0,
                watchdogAlreadyScheduled = false,
                hasEgl = true,
                pausedForExport = false,
            )
        assertEquals(1, first.nextRetries)
        assertTrue(first.scheduleWatchdog)
        assertFalse(first.clearPendingTicket)
        assertFalse(first.cancelWatchdog)
        val singleFlight =
            LatchWatchdogPolicy.nextRetryDecision(
                2,
                watchdogAlreadyScheduled = true,
                hasEgl = true,
                pausedForExport = false,
            )
        assertFalse(singleFlight.scheduleWatchdog)
        val noEgl =
            LatchWatchdogPolicy.nextRetryDecision(
                1,
                watchdogAlreadyScheduled = false,
                hasEgl = false,
                pausedForExport = false,
            )
        assertFalse(noEgl.scheduleWatchdog)
        val pausedForExport =
            LatchWatchdogPolicy.nextRetryDecision(
                1,
                watchdogAlreadyScheduled = false,
                hasEgl = true,
                pausedForExport = true,
            )
        assertFalse(pausedForExport.scheduleWatchdog)
        val exhausted =
            LatchWatchdogPolicy.nextRetryDecision(
                5,
                watchdogAlreadyScheduled = true,
                hasEgl = true,
                pausedForExport = false,
            )
        assertEquals(6, exhausted.nextRetries)
        assertTrue(exhausted.clearPendingTicket)
        assertTrue(exhausted.cancelWatchdog)
        assertFalse(exhausted.scheduleWatchdog)
        verified += "latch_watchdog_policy"

        assertTrue(
            AutoloadPlaybackPolicy.shouldPostPlaybackTicket(
                isColdStart = true,
                playheadUs = 0L,
                lastPostedPlayheadUs = -1L,
                overlayPtsUs = 0L,
                lastPostedOverlayPtsUs = -1L,
                playing = false,
                currentPlaying = false,
            ),
        )
        assertFalse(
            AutoloadPlaybackPolicy.shouldPostPlaybackTicket(
                isColdStart = false,
                playheadUs = 0L,
                lastPostedPlayheadUs = 0L,
                overlayPtsUs = 0L,
                lastPostedOverlayPtsUs = 0L,
                playing = false,
                currentPlaying = false,
            ),
        )
        assertTrue(
            AutoloadPlaybackPolicy.shouldPostPlaybackTicket(
                isColdStart = false,
                playheadUs = 1_000_000L,
                lastPostedPlayheadUs = 1_000_000L,
                overlayPtsUs = 0L,
                lastPostedOverlayPtsUs = 0L,
                playing = true,
                currentPlaying = false,
            ),
        )
        verified += "autoload_playback_policy"

        var readerReady = false
        onMain {
            val reader = ImageReader.newInstance(64, 64, PixelFormat.RGBA_8888, 2)
            readerReady = reader.surface != null && reader.width == 64 && reader.height == 64
            reader.close()
        }
        assertTrue("ImageReader was not created and closed on the main thread", readerReady)
        verified += "image_reader"

        var released = false
        onMain {
            val view = KinetixRenderView(context)
            view.setProjectState(demoProjectState(), NodeGraph.passthrough())
            view.setPlayheadUs(1_000_000L)
            view.setPreviewScale(0.25f)
            view.trimMemory()
            view.release()
            released = true
        }
        assertTrue("KinetixRenderView was not released on the main thread", released)
        verified += "kinetix_render_view"

        val memoryInfo = Debug.MemoryInfo()
        Debug.getMemoryInfo(memoryInfo)
        val pssKb = memoryInfo.totalPss
        assertTrue("in-process PSS ${pssKb}KB >= ${pssLimitKb}KB (380 MB)", pssKb in 1 until pssLimitKb)
        verified += "pss_under_380_mb"
        writeMetrics(pssKb)
    }

    private fun onMain(block: () -> Unit) {
        val latch = CountDownLatch(1)
        var failure: Throwable? = null
        main.post {
            try {
                block()
            } catch (t: Throwable) {
                failure = t
            } finally {
                latch.countDown()
            }
        }
        assertTrue("main-thread block timed out", latch.await(20, TimeUnit.SECONDS))
        failure?.let { throw AssertionError("main-thread block failed", it) }
    }

    private fun writeMetrics(pssKb: Int) {
        val outDir = File(context.filesDir, "task025_out").apply { mkdirs() }
        val metrics =
            JSONObject()
                .put("status", "PASS")
                .put("pss_mb", round(pssKb / 1024.0 * 10.0) / 10.0)
                .put("verified_checks", JSONArray(verified))
        File(outDir, "task025_metrics.json").writeText(metrics.toString())
    }
}
