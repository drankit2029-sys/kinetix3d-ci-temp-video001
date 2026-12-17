package com.kinetix3d.ui

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.platform.api.AndroidHapticsAndInputApiManager
import com.kinetix3d.platform.api.normalizeVernierDetentIntensity
import com.kinetix3d.render.text.GlyphAtlasCache
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.round

/**
 * TASK-038 hardware smoke (SM-M366B SDK 37 and AVD): NaN/+-Infinity vernier detent
 * intensities never crash the haptics path, and a headless EGL14 pbuffer context
 * created with EGL_CONTEXT_CLIENT_VERSION = 3 (OpenGL ES 3.0) can obtain and
 * release a GL_R8 glyph atlas page. No Compose/UI-test framework is used here.
 */
@RunWith(AndroidJUnit4::class)
class Task038HardwareSmokeAndroidTest {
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
                val outDir = File(context.filesDir, "task038_out").apply { mkdirs() }
                val pass = !hasFailure && verifiedChecks.size >= EXPECTED_CHECKS && peakPssKb in 1 until PSS_LIMIT_KB
                val json =
                    JSONObject()
                        .put("status", if (pass) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task038_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun drainGlErrors() {
        for (i in 0 until 16) {
            if (GLES20.glGetError() == GLES20.GL_NO_ERROR) break
        }
    }

    @Test
    fun hapticsNormalizationNeverThrowsForNonFiniteIntensity() {
        val manager = AndroidHapticsAndInputApiManager(context)
        listOf(
            Float.NaN to 0f,
            Float.NEGATIVE_INFINITY to 0f,
            Float.POSITIVE_INFINITY to 1f,
        ).forEach { (raw, expected) ->
            val actual = normalizeVernierDetentIntensity(raw)
            assertEquals("normalize($raw)", expected, actual, 1e-6f)
            assertTrue("normalize($raw) must stay finite in [0, 1]", actual.isFinite() && actual in 0f..1f)
            // Pre-fix this reached VibrationEffect.Composition.addPrimitive(NaN) and threw on API 30+.
            manager.tickVernierDetent(raw)
        }
        verifiedChecks += "haptics_non_finite_normalized"
    }

    @Test
    fun headlessEglEs3ContextObtainsAndReleasesGlyphAtlasPage() {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        assertTrue("EGL display unavailable", display != EGL14.EGL_NO_DISPLAY)
        val version = IntArray(2)
        var initialized = false
        var eglSurface: EGLSurface? = null
        var eglContext: EGLContext? = null
        try {
            assertTrue("eglInitialize failed", EGL14.eglInitialize(display, version, 0, version, 1))
            initialized = true
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            val configAttribs =
                intArrayOf(
                    EGL14.EGL_RENDERABLE_TYPE,
                    EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                    EGL14.EGL_SURFACE_TYPE,
                    EGL14.EGL_PBUFFER_BIT,
                    EGL14.EGL_RED_SIZE,
                    8,
                    EGL14.EGL_GREEN_SIZE,
                    8,
                    EGL14.EGL_BLUE_SIZE,
                    8,
                    EGL14.EGL_NONE,
                )
            assertTrue(
                "eglChooseConfig failed",
                EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, configs.size, numConfigs, 0),
            )
            assertTrue("no ES3 pbuffer EGL config", numConfigs[0] > 0)
            val config = requireNotNull(configs[0]) { "EGL config was null" }
            val contextAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
            val context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
            assertTrue("eglCreateContext(ES3) failed", context != EGL14.EGL_NO_CONTEXT)
            eglContext = context
            val surfaceAttribs =
                intArrayOf(
                    EGL14.EGL_WIDTH,
                    64,
                    EGL14.EGL_HEIGHT,
                    64,
                    EGL14.EGL_NONE,
                )
            val surface = EGL14.eglCreatePbufferSurface(display, config, surfaceAttribs, 0)
            assertTrue("eglCreatePbufferSurface failed", surface != EGL14.EGL_NO_SURFACE)
            eglSurface = surface
            assertTrue("eglMakeCurrent failed", EGL14.eglMakeCurrent(display, surface, surface, context))
            val glVersion = GLES20.glGetString(GLES20.GL_VERSION).orEmpty()
            assertTrue("expected an OpenGL ES 3.x context, got '$glVersion'", glVersion.startsWith("OpenGL ES 3"))
            drainGlErrors()
            val cache = GlyphAtlasCache()
            val pixels = ByteArray(GLYPH_SIZE * GLYPH_SIZE) { (it % 251).toByte() }
            val glyph = cache.obtain(GLYPH_KEY, GLYPH_SIZE, GLYPH_SIZE, pixels)
            assertNotNull("GL_R8 glyph obtain failed", glyph)
            assertEquals(1, cache.pageCount)
            assertTrue(cache.contains(GLYPH_KEY))
            assertEquals(glyph, cache.obtain(GLYPH_KEY, GLYPH_SIZE, GLYPH_SIZE, pixels))
            assertEquals("GL_R8 upload raised a GL error", GLES20.GL_NO_ERROR, GLES20.glGetError())
            cache.release()
            assertEquals(0, cache.pageCount)
            verifiedChecks += "egl14_pbuffer_es3_glyph_atlas"
        } finally {
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(
                    display,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT,
                )
                eglSurface?.let { EGL14.eglDestroySurface(display, it) }
                eglContext?.let { EGL14.eglDestroyContext(display, it) }
                if (initialized) EGL14.eglTerminate(display)
            }
            EGL14.eglReleaseThread()
        }
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120 // 380 MB
        const val EXPECTED_CHECKS = 2
        const val GLYPH_KEY = "task038:glyph"
        const val GLYPH_SIZE = 8
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
