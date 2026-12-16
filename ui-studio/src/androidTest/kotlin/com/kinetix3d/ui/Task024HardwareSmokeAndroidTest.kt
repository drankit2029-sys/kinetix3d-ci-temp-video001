package com.kinetix3d.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.Debug
import android.os.Handler
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.evaluator.FollowPathEvaluator
import com.kinetix3d.evaluator.PolygonEvaluator
import com.kinetix3d.evaluator.PolygonPoint
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.ParametricPolygons
import com.kinetix3d.render.KinetixRenderView
import com.kinetix3d.ui.state.FilmstripLruCache
import com.kinetix3d.ui.state.MediaImportCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.round

/**
 * TASK-024 Tier-2/Tier-3 hardware-safe smoke: no Compose test rule, no UI-test
 * framework, so it runs on the AVD (API <= 36) and the SM-M366B (SDK 37). Exercises
 * the filmstrip cache, follow-path evaluator, import coordinator helpers and the
 * public KinetixRenderView host, then writes task024_metrics.json with the
 * in-process PSS bound (< 380 MB).
 */
@RunWith(AndroidJUnit4::class)
class Task024HardwareSmokeAndroidTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val main = Handler(Looper.getMainLooper())
    private val verified = mutableListOf<String>()
    private val pssLimitKb = 389120 // 380 MB

    @Test
    fun hardwareSafeSubsystemsStayWithinMemoryBound() {
        val cache = FilmstripLruCache()
        val source = "/tmp/task024-hardware.mp4"
        val tile =
            Bitmap
                .createBitmap(FilmstripLruCache.TILE_WIDTH_PX, FilmstripLruCache.TILE_HEIGHT_PX, Bitmap.Config.RGB_565)
                .apply { eraseColor(android.graphics.Color.RED) }
        repeat(6) { cache.putBitmap(source, it, tile) }
        assertEquals(6, cache.entryCount())
        assertTrue(MediaImportCoordinator.hasAllFilmstripBuckets(cache, source))
        cache.onTrimMemory(80)
        assertFalse(MediaImportCoordinator.hasAllFilmstripBuckets(cache, source))
        verified += "filmstrip_cache_trim"

        val table = PolygonEvaluator.toArcLengthTable(listOf(PolygonPoint(0f, 0f), PolygonPoint(100f, 0f)))
        val mid = FollowPathEvaluator.evaluate(table, 0.5f, orientToPath = true)
        assertEquals(50f, mid.x, 1f)
        assertEquals(0f, mid.y, 1f)
        assertEquals(0f, mid.rotationDegrees, 1f)
        assertEquals(100f, FollowPathEvaluator.evaluate(table, 2f, orientToPath = false).x, 1f)
        assertEquals(50f, FollowPathEvaluator.evaluate(table, 1.5f, orientToPath = false, loopMode = 1).x, 1f)
        verified += "follow_path_arc_length"

        assertEquals("video/webm", MediaImportCoordinator.mimeForFile(File("hw.webm")))
        assertEquals("image/heic", MediaImportCoordinator.mimeForFile(File("hw.heic")))
        assertEquals("image/gif", MediaImportCoordinator.mimeForFile(File("hw.gif")))
        verified += "mime_for_file"

        val prefs = context.getSharedPreferences("task024_hw_prefs", Context.MODE_PRIVATE)
        prefs.edit().putString("source_path", "/broken/source.mp4").commit()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val coordinator = MediaImportCoordinator("/broken/source.mp4")
        coordinator.context = context
        coordinator.prefs = prefs
        coordinator.scope = scope
        coordinator.proxyBySourceState.value =
            mapOf("/broken/source.mp4" to "/proxy/broken.mp4", "/ok/source.mp4" to "/proxy/ok.mp4")
        coordinator.verifiedProxyBySourceState.value = mapOf("/broken/source.mp4" to "/proxy/broken.mp4")
        coordinator.clearBrokenSource()
        assertEquals(mapOf("/ok/source.mp4" to "/proxy/ok.mp4"), coordinator.proxyBySourceState.value)
        assertTrue(coordinator.verifiedProxyBySourceState.value.isEmpty())
        assertNull(coordinator.activeMediaPathState.value)
        assertNull(prefs.getString("source_path", null))
        coordinator.proxyBySourceState.value = mapOf("/x" to "/px")
        coordinator.clearBrokenSource(null)
        assertTrue(coordinator.proxyBySourceState.value.isEmpty())
        scope.cancel()
        verified += "clear_broken_source"

        var released = false
        onMain {
            val view = KinetixRenderView(context)
            view.setProjectState(demoProjectState(), NodeGraph.passthrough())
            view.setPolygons(mapOf("mask-hw" to ParametricPolygons.ellipse("mask-hw")))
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
        val outDir = File(context.filesDir, "task024_out").apply { mkdirs() }
        val metrics =
            JSONObject()
                .put("status", "PASS")
                .put("pss_mb", round(pssKb / 1024.0 * 10.0) / 10.0)
                .put("verified_checks", JSONArray(verified))
        File(outDir, "task024_metrics.json").writeText(metrics.toString())
    }
}
