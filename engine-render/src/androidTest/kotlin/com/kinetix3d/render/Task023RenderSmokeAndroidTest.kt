package com.kinetix3d.render

import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TransientOverrideMap
import kotlinx.collections.immutable.persistentMapOf
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * TASK-023 WS-1 on-device smoke: RenderThread surface recreation around a real
 * ImageReader window surface, MediaCodecSource fail-fast init, and bounded close.
 * Espresso-free so it runs on both the AVD (API 36) and the SM-M366B (SDK 37).
 */
@RunWith(AndroidJUnit4::class)
class Task023RenderSmokeAndroidTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun surfaceRecreationWithTicketThenCloseIsBounded() {
        // A real window surface: no Surface(SurfaceTexture(0)) without an OES binding.
        val reader = ImageReader.newInstance(256, 256, PixelFormat.RGBA_8888, 2)
        // Keep the BufferQueue drained so a producer swap never stalls the render thread.
        val drainThread = HandlerThread("task023-image-drain").apply { start() }
        reader.setOnImageAvailableListener(
            { r -> runCatching { r.acquireLatestImage()?.close() } },
            Handler(drainThread.looper),
        )
        val filesDir = File(context.cacheDir, "task023_render_smoke").apply { mkdirs() }
        val renderThread = RenderThread(filesDir)
        try {
            renderThread.onSurfaceCreated(reader.surface)
            renderThread.onSurfaceDestroyed()
            renderThread.onSurfaceCreated(reader.surface)
            renderThread.setTicket(demoTicket())
            renderThread.requestRender()
            val start = System.nanoTime()
            renderThread.close()
            val closeMs = (System.nanoTime() - start) / 1_000_000L
            assertTrue("RenderThread.close took ${closeMs}ms", closeMs < 5_000L)
        } finally {
            drainThread.quitSafely()
            reader.close()
        }
    }

    @Test
    fun mediaCodecSourceInvalidPathFailsFastAndReleases() {
        val source = MediaCodecSource(path = File(context.cacheDir, "task023-missing.mp4").absolutePath)
        val start = System.nanoTime()
        assertFalse(source.initialize())
        source.release()
        val elapsedMs = (System.nanoTime() - start) / 1_000_000L
        assertTrue("MediaCodecSource init/release took ${elapsedMs}ms", elapsedMs < 2_000L)
    }

    private fun demoTicket(): RenderTicket {
        val settings = CompSettings(width = 640, height = 360, fps = 30.0)
        val state =
            ProjectState(
                projectId = "task023-smoke",
                settings = settings,
                compositions = persistentMapOf("main" to CompositionGraph("main", "Main", settings)),
                activeCompId = "main",
            )
        return RenderTicket(
            state = state,
            overrides = TransientOverrideMap.EMPTY,
            ptsUs = 0L,
            previewScale = 0.25f,
            generation = 1L,
        )
    }
}
