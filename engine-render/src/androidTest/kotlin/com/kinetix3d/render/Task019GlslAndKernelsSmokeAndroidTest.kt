package com.kinetix3d.render

import android.opengl.GLES20
import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.render.glsl.BuiltinGlslRecipes
import com.kinetix3d.render.glsl.LiveGlslSandboxKernel
import com.kinetix3d.render.kernels.BlurAndGlowKernels
import com.kinetix3d.render.kernels.ColorAndTimeKernels
import com.kinetix3d.render.kernels.ColorCurvesLutBuilder
import com.kinetix3d.render.kernels.DistortAndStyleKernels
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * TASK-019 on-device GLES 3.0 smoke on a real offscreen EGL pbuffer: the GLSL sandbox
 * `@param int` uniform path plus all 10 [BuiltinGlslRecipes], blur/glow modes, datamosh
 * ping-pong, FREEZE/STROBE/ECHO time-fx, CURVES single application, layer-style SHADOW,
 * CHROMATIC_ABERRATION, HALFTONE and edge-dimension UV clamping. Ordered s1..s5 methods
 * share state through the private companion object; s5 writes a single-line
 * `TASK019_ANDROID_METRICS` JSON to `files/task019_out/task019_metrics.json`.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class Task019GlslAndKernelsSmokeAndroidTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var eglCore: EglCore
    private val profile = DeviceCapabilityProfile.tier2Default()

    @Before
    fun setUpGl() {
        eglCore = EglCore()
        assertTrue("EGL initialize failed", eglCore.initialize())
        assertTrue("pbuffer create failed", eglCore.createPbufferSurface(256, 256))
        assertTrue("makeCurrent failed", eglCore.makeCurrent())
        eglCore.refreshGlVersion()
        assertTrue("GLES 3.x context required", eglCore.isEs3)
        drainGlErrors()
    }

    @After
    fun tearDownGl() {
        eglCore.destroy()
    }

    @Test
    fun s1_glslSandboxIntParamAndBuiltinRecipes() {
        val target = createTarget(64, 64)
        val source = patternTexture(64, 64)
        val kernel = LiveGlslSandboxKernel()
        try {
            val intParamShader =
                """
                uniform sampler2D uSource;
                uniform int uSteps;
                // @param int uSteps 4 1 16

                void main() {
                    vec2 uv = clamp(vUv, 0.0, 1.0);
                    vec3 src = texture(uSource, uv).rgb;
                    float n = float(uSteps);
                    float band = step(0.5, fract(uv.x * n + uv.y * 0.25));
                    fragColor = vec4(src * (0.35 + 0.65 * band), 1.0);
                }
                """.trimIndent()
            assertTrue("int-param shader failed to compile: ${kernel.lastErrors}", kernel.compile(intParamShader))
            assertTrue(
                "uSteps int param not parsed: ${kernel.compiledParams}",
                kernel.compiledParams.any { it.name == "uSteps" && it.glslType == "int" },
            )
            val at4 = renderSandbox(kernel, target, source, 0.5f, mapOf("uSteps" to floatArrayOf(4f)))
            val at16 = renderSandbox(kernel, target, source, 0.5f, mapOf("uSteps" to floatArrayOf(16f)))
            assertNoGlError("sandbox int param")
            assertTrue("int param render produced zero pixels", countNonZero(at4) > 0 && countNonZero(at16) > 0)
            assertFalse("uSteps uniform had no effect on the output", at4.contentEquals(at16))

            var ok = 0
            BuiltinGlslRecipes.ALL.forEachIndexed { index, recipe ->
                assertTrue("recipe ${recipe.id} failed to compile: ${kernel.lastErrors}", kernel.compile(recipe.source))
                val pixels = renderSandbox(kernel, target, source, index * 0.25f)
                assertNoGlError("recipe ${recipe.id}")
                assertTrue("recipe ${recipe.id} produced zero pixels", countNonZero(pixels) > 0)
                ok++
            }
            recipesOk = ok
            assertEquals("expected 10 builtin recipes", 10, recipesOk)
        } finally {
            kernel.release()
            releaseTarget(target)
            GLES20.glDeleteTextures(1, intArrayOf(source), 0)
        }
        samplePss()
    }

    @Test
    fun s2_blurAndGlowModes() {
        val size = 128
        val source = checkerTexture(size, size)
        val target = createTarget(size, size)
        val sourcePixels = readTexture(source, size, size)
        val kernels = BlurAndGlowKernels()
        val pool = ReferenceCountedFboPool(64L * 1024 * 1024)
        try {
            assertTrue("BlurAndGlow initialize failed", kernels.initialize())

            kernels.renderSurface(source, target.fbo, size, size, radiusPx = 8f, edgeThreshold = 0.1f, quality = 2)
            assertNoGlError("renderSurface")
            val surfacePixels = readPixels(target.fbo, size, size)
            assertFalse("SURFACE equals the passthrough input", surfacePixels.contentEquals(sourcePixels))
            assertTrue("SURFACE produced zero pixels", countNonZero(surfacePixels) > 0)

            kernels.renderDirectional(
                source,
                target.fbo,
                size,
                size,
                radiusPx = 8f,
                angleDegrees = 0f,
                mode = BlurAndGlowKernels.BlurMode.BOX,
                quality = 2,
            )
            assertNoGlError("renderDirectional BOX")
            assertTrue("BOX produced zero pixels", countNonZero(readPixels(target.fbo, size, size)) > 0)

            assertTrue(
                "renderKawase failed",
                kernels.renderKawase(source, target.fbo, pool, size, size, radiusPx = 4f, mipLevels = 3),
            )
            assertNoGlError("renderKawase")
            assertTrue("KAWASE produced zero pixels", countNonZero(readPixels(target.fbo, size, size)) > 0)

            assertTrue(
                "renderGlow OPTICAL_MIP failed",
                kernels.renderGlow(
                    source,
                    target.fbo,
                    pool,
                    size,
                    size,
                    threshold = 0.3f,
                    intensity = 1f,
                    radiusPx = 4f,
                    mipLevels = 3,
                    tintR = 1f,
                    tintG = 1f,
                    tintB = 1f,
                    tintA = 1f,
                    mode = BlurAndGlowKernels.GlowMode.OPTICAL_MIP,
                ),
            )
            assertNoGlError("renderGlow OPTICAL_MIP")
        } finally {
            kernels.release()
            pool.close()
            releaseTarget(target)
            GLES20.glDeleteTextures(1, intArrayOf(source), 0)
        }
        samplePss()
    }

    @Test
    fun s3_colorAndTimeFx() {
        val size = 64
        val target = createTarget(size, size)
        val red = solidTexture(size, size, 255, 0, 0, 255)
        val green = solidTexture(size, size, 0, 255, 0, 255)
        val blue = solidTexture(size, size, 0, 0, 255, 255)
        val gray = solidTexture(size, size, 96, 96, 96, 255)
        val kernels = ColorAndTimeKernels(profile)
        try {
            assertTrue("ColorAndTime initialize failed", kernels.initialize())

            listOf(red, green, blue).forEachIndexed { index, tex ->
                kernels.renderDatamosh(tex, target.fbo, size, size, intensity = 0.8f, seed = index.toFloat())
            }
            assertNoGlError("renderDatamosh ping-pong")

            kernels.renderTimeFx(
                red,
                target.fbo,
                size,
                size,
                ColorAndTimeKernels.TimeFxMode.FREEZE,
                shutterAngle = 180f,
                stepSeconds = 0.1f,
                echoCount = 4,
                timeSeconds = 0f,
            )
            val frozen1 = readPixels(target.fbo, size, size)
            kernels.renderTimeFx(
                green,
                target.fbo,
                size,
                size,
                ColorAndTimeKernels.TimeFxMode.FREEZE,
                shutterAngle = 180f,
                stepSeconds = 0.1f,
                echoCount = 4,
                timeSeconds = 0.1f,
            )
            val frozen2 = readPixels(target.fbo, size, size)
            assertNoGlError("renderTimeFx FREEZE")
            assertTrue("FREEZE produced zero pixels", countNonZero(frozen1) > 0)
            assertTrue(
                "FREEZE frame 2 drifted from frame 1: ${maxChannelDelta(frozen1, frozen2)}",
                maxChannelDelta(frozen1, frozen2) <= 1,
            )

            kernels.renderTimeFx(
                red,
                target.fbo,
                size,
                size,
                ColorAndTimeKernels.TimeFxMode.STROBE,
                shutterAngle = 180f,
                stepSeconds = 0.1f,
                echoCount = 4,
                timeSeconds = 0.15f,
            )
            assertNoGlError("renderTimeFx STROBE")
            val strobeOff = readPixels(target.fbo, size, size)
            assertEquals("STROBE off frame must be black", 0, countNonZero(strobeOff))

            kernels.renderTimeFx(
                green,
                target.fbo,
                size,
                size,
                ColorAndTimeKernels.TimeFxMode.ECHO,
                shutterAngle = 180f,
                stepSeconds = 0.1f,
                echoCount = 4,
                timeSeconds = 0.2f,
            )
            assertNoGlError("renderTimeFx ECHO")
            assertTrue("ECHO produced zero pixels", countNonZero(readPixels(target.fbo, size, size)) > 0)

            kernels.renderColorSuite(
                gray,
                target.fbo,
                size,
                size,
                contrast = 1f,
                saturation = 1f,
                temperature = 0f,
                exposure = 0f,
                mode = ColorAndTimeKernels.ColorSuiteMode.CURVES,
                curveShadows = 0.1f,
                curveMidtones = 0.5f,
                curveHighlights = 0.9f,
            )
            assertNoGlError("renderColorSuite CURVES")
            val expected = ColorCurvesLutBuilder.buildRgba8Lut256(0.1f, 0.5f, 0.9f)[96 * 4].toInt() and 0xFF
            val actual = channelAt(readPixels(target.fbo, size, size), size, size / 2, size / 2, 0)
            assertTrue("CURVES midtone blown out: $actual", actual in 1..254)
            assertTrue(
                "CURVES not applied exactly once: actual=$actual expected=$expected",
                abs(actual - expected) <= 3,
            )
        } finally {
            kernels.release()
            releaseTarget(target)
            GLES20.glDeleteTextures(4, intArrayOf(red, green, blue, gray), 0)
        }
        samplePss()
    }

    @Test
    fun s4_distortAndStyleFx() {
        val size = 64
        val target = createTarget(size, size)
        val masked = maskedTexture(size, size)
        val pattern = checkerTexture(size, size)
        val kernels = DistortAndStyleKernels()
        var edgeCasesOk = 0
        try {
            assertTrue("DistortAndStyle initialize failed", kernels.initialize())

            kernels.renderLayerStyle(
                masked,
                target.fbo,
                size,
                size,
                widthPx = 8f,
                softness = 4f,
                colorR = 1f,
                colorG = 1f,
                colorB = 1f,
                colorA = 1f,
                dashOffset = 0f,
                angleDegrees = 0f,
                mode = DistortAndStyleKernels.LayerStyleMode.SHADOW,
            )
            assertNoGlError("renderLayerStyle SHADOW")
            val shadowPixels = readPixels(target.fbo, size, size)
            val alphaOutside = channelAt(shadowPixels, size, size * 5 / 8, size / 2, 3)
            assertTrue("SHADOW invisible outside the a == 0 source region: $alphaOutside", alphaOutside > 0)

            kernels.renderOptics(
                pattern,
                target.fbo,
                size,
                size,
                strength = 1f,
                length = 0.1f,
                threshold = 0f,
                tintR = 1f,
                tintG = 1f,
                tintB = 1f,
                lightOriginX = 0.5f,
                lightOriginY = 0.5f,
                mode = DistortAndStyleKernels.OpticsMode.CHROMATIC_ABERRATION,
            )
            assertNoGlError("renderOptics CHROMATIC_ABERRATION")
            assertTrue(
                "CHROMATIC_ABERRATION produced zero pixels",
                countNonZero(readPixels(target.fbo, size, size)) > 0,
            )

            kernels.renderVectorify(
                pattern,
                target.fbo,
                size,
                size,
                levels = 8,
                mode = DistortAndStyleKernels.VectorifyMode.HALFTONE,
                edgeThreshold = 0.2f,
                dotScale = 0.02f,
            )
            assertNoGlError("renderVectorify HALFTONE")
            assertTrue("HALFTONE produced zero pixels", countNonZero(readPixels(target.fbo, size, size)) > 0)

            for ((w, h) in listOf(1 to 1, 127 to 73, 108 to 192, 192 to 108)) {
                val edgeTarget = createTarget(w, h)
                try {
                    kernels.renderVectorify(
                        pattern,
                        edgeTarget.fbo,
                        w,
                        h,
                        levels = 8,
                        mode = DistortAndStyleKernels.VectorifyMode.HALFTONE,
                    )
                    kernels.renderOptics(
                        pattern,
                        edgeTarget.fbo,
                        w,
                        h,
                        strength = 1f,
                        length = 0.1f,
                        threshold = 0f,
                        tintR = 1f,
                        tintG = 1f,
                        tintB = 1f,
                        lightOriginX = 0.5f,
                        lightOriginY = 0.5f,
                        mode = DistortAndStyleKernels.OpticsMode.CHROMATIC_ABERRATION,
                    )
                    assertNoGlError("edge orientation ${w}x$h")
                    edgeCasesOk++
                } finally {
                    releaseTarget(edgeTarget)
                }
            }

            val one = createTarget(1, 1)
            try {
                kernels.renderVectorify(
                    pattern,
                    one.fbo,
                    0,
                    0,
                    levels = 8,
                    mode = DistortAndStyleKernels.VectorifyMode.HALFTONE,
                )
                kernels.renderOptics(
                    pattern,
                    one.fbo,
                    0,
                    0,
                    strength = 1f,
                    length = 0.1f,
                    threshold = 0f,
                    tintR = 1f,
                    tintG = 1f,
                    tintB = 1f,
                    lightOriginX = 0.5f,
                    lightOriginY = 0.5f,
                    mode = DistortAndStyleKernels.OpticsMode.CHROMATIC_ABERRATION,
                )
                kernels.renderLayerStyle(
                    masked,
                    one.fbo,
                    0,
                    0,
                    widthPx = 8f,
                    softness = 4f,
                    colorR = 1f,
                    colorG = 1f,
                    colorB = 1f,
                    colorA = 1f,
                    dashOffset = 0f,
                    angleDegrees = 0f,
                    mode = DistortAndStyleKernels.LayerStyleMode.SHADOW,
                )
                assertNoGlError("0x0 coerceAtLeast(1)")
                edgeCasesOk++
            } finally {
                releaseTarget(one)
            }
            assertEquals("edge dimension/orientation cases", 5, edgeCasesOk)
        } finally {
            kernels.release()
            releaseTarget(target)
            GLES20.glDeleteTextures(2, intArrayOf(masked, pattern), 0)
        }
        samplePss()
    }

    @Test
    fun s5_metrics() {
        samplePss()
        assertEquals("builtin recipes rendered", 10, recipesOk)
        assertEquals("GL errors", 0, glErrors)
        val outDir = File(context.filesDir, "task019_out").apply { mkdirs() }
        val json = """{"peak_pss_kb":$peakPssKb,"recipes_ok":$recipesOk,"gl_errors":$glErrors}"""
        val line = "TASK019_ANDROID_METRICS $json"
        File(outDir, "task019_metrics.json").writeText(line + "\n")
        Log.i("TASK019_SMOKE", line)
        assertTrue("peak PSS $peakPssKb KB outside the 380 MB budget", peakPssKb in 1 until 389120L)
    }

    // ---- GL helpers -----------------------------------------------------

    private data class ColorTarget(
        val fbo: Int,
        val texture: Int,
        val width: Int,
        val height: Int,
    )

    private fun createTarget(
        width: Int,
        height: Int,
    ): ColorTarget {
        val texture = texture2d(width, height, null)
        val fbo = IntArray(1)
        GLES20.glGenFramebuffers(1, fbo, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[0])
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER,
            GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D,
            texture,
            0,
        )
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        assertEquals("color target ${width}x$height incomplete", GLES20.GL_FRAMEBUFFER_COMPLETE, status)
        return ColorTarget(fbo[0], texture, width, height)
    }

    private fun releaseTarget(target: ColorTarget) {
        GLES20.glDeleteFramebuffers(1, intArrayOf(target.fbo), 0)
        GLES20.glDeleteTextures(1, intArrayOf(target.texture), 0)
    }

    private fun texture2d(
        width: Int,
        height: Int,
        pixels: ByteBuffer?,
    ): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            GLES20.GL_RGBA,
            width,
            height,
            0,
            GLES20.GL_RGBA,
            GLES20.GL_UNSIGNED_BYTE,
            pixels,
        )
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        return ids[0]
    }

    private fun uploadTexture(
        width: Int,
        height: Int,
        pixels: ByteBuffer,
    ): Int = texture2d(width, height, pixels.apply { position(0) })

    private fun solidTexture(
        width: Int,
        height: Int,
        r: Int,
        g: Int,
        b: Int,
        a: Int,
    ): Int {
        val buffer = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        repeat(width * height) {
            buffer
                .put(r.toByte())
                .put(g.toByte())
                .put(b.toByte())
                .put(a.toByte())
        }
        return uploadTexture(width, height, buffer)
    }

    private fun checkerTexture(
        width: Int,
        height: Int,
    ): Int {
        val buffer = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        for (y in 0 until height) {
            for (x in 0 until width) {
                val on = ((x / 8) + (y / 8)) % 2 == 0
                val v = if (on) 240 else 16
                buffer
                    .put(v.toByte())
                    .put((v / 2).toByte())
                    .put((255 - v).toByte())
                    .put(255.toByte())
            }
        }
        return uploadTexture(width, height, buffer)
    }

    private fun patternTexture(
        width: Int,
        height: Int,
    ): Int {
        val buffer = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        for (y in 0 until height) {
            for (x in 0 until width) {
                buffer
                    .put((x * 255 / (width - 1)).toByte())
                    .put((y * 255 / (height - 1)).toByte())
                    .put(128.toByte())
                    .put(255.toByte())
            }
        }
        return uploadTexture(width, height, buffer)
    }

    /** Opaque left half, fully transparent right half (ARGB8888 quad mask). */
    private fun maskedTexture(
        width: Int,
        height: Int,
    ): Int {
        val buffer = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (x < width / 2) {
                    buffer
                        .put(255.toByte())
                        .put(0.toByte())
                        .put(0.toByte())
                        .put(255.toByte())
                } else {
                    buffer
                        .put(0.toByte())
                        .put(0.toByte())
                        .put(0.toByte())
                        .put(0.toByte())
                }
            }
        }
        return uploadTexture(width, height, buffer)
    }

    private fun renderSandbox(
        kernel: LiveGlslSandboxKernel,
        target: ColorTarget,
        sourceTexture: Int,
        timeSec: Float,
        paramValues: Map<String, FloatArray> = emptyMap(),
    ): ByteArray {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, target.fbo)
        GLES20.glViewport(0, 0, target.width, target.height)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sourceTexture)
        kernel.draw(timeSec = timeSec, width = target.width, height = target.height, paramValues = paramValues)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        return readPixels(target.fbo, target.width, target.height)
    }

    private fun readPixels(
        fbo: Int,
        width: Int,
        height: Int,
    ): ByteArray {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        val out = ByteArray(width * height * 4)
        val buffer = ByteBuffer.allocateDirect(out.size).order(ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buffer)
        buffer.position(0)
        buffer.get(out)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        return out
    }

    private fun readTexture(
        texture: Int,
        width: Int,
        height: Int,
    ): ByteArray {
        val fbo = IntArray(1)
        GLES20.glGenFramebuffers(1, fbo, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[0])
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER,
            GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D,
            texture,
            0,
        )
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        assertEquals("readback FBO incomplete", GLES20.GL_FRAMEBUFFER_COMPLETE, status)
        try {
            return readPixels(fbo[0], width, height)
        } finally {
            GLES20.glDeleteFramebuffers(1, fbo, 0)
        }
    }

    private fun countNonZero(pixels: ByteArray): Int {
        var count = 0
        var i = 0
        while (i + 3 < pixels.size) {
            if ((pixels[i].toInt() and 0xFF) != 0 ||
                (pixels[i + 1].toInt() and 0xFF) != 0 ||
                (pixels[i + 2].toInt() and 0xFF) != 0
            ) {
                count++
            }
            i += 4
        }
        return count
    }

    private fun channelAt(
        pixels: ByteArray,
        width: Int,
        x: Int,
        y: Int,
        channel: Int,
    ): Int = pixels[(y * width + x) * 4 + channel].toInt() and 0xFF

    private fun maxChannelDelta(
        a: ByteArray,
        b: ByteArray,
    ): Int {
        if (a.size != b.size) return 255
        var maxDelta = 0
        for (i in a.indices) {
            val delta = abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF))
            if (delta > maxDelta) maxDelta = delta
        }
        return maxDelta
    }

    private fun drainGlErrors(): Int {
        var count = 0
        var error = GLES20.glGetError()
        while (error != GLES20.GL_NO_ERROR) {
            count++
            error = GLES20.glGetError()
        }
        return count
    }

    private fun assertNoGlError(label: String) {
        val errors = drainGlErrors()
        glErrors += errors
        assertEquals("GL errors after $label", 0, errors)
    }

    private fun samplePss() {
        peakPssKb = maxOf(peakPssKb, Debug.getPss().toLong())
    }

    private companion object {
        private var recipesOk = 0
        private var glErrors = 0
        private var peakPssKb = 0L
    }
}
