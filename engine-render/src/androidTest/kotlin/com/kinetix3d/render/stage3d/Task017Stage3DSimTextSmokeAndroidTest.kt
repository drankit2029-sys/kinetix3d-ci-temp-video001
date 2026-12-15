package com.kinetix3d.render.stage3d

import android.opengl.GLES20
import android.opengl.GLES30
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.Color4f
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.TextClipHelper
import com.kinetix3d.model.TextSource
import com.kinetix3d.model.Vec2
import com.kinetix3d.render.EglCore
import com.kinetix3d.render.kernels.Particles2DKernel
import com.kinetix3d.render.sim.Particles3DKernel
import com.kinetix3d.render.text.Text2DKernel
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentMap
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/**
 * TASK-017 on-device GLES 3.0 smoke on a real offscreen EGL pbuffer: WBOIT MRT + 30 overlapping
 * 3D particles, Particles2D floor bounce, Text2D glyph atlas + pill + emoji/Latin shaping, and
 * Stage3D resize + GLB validation + cubemap R/B order; metrics land in `task017_metrics.json`. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class Task017Stage3DSimTextSmokeAndroidTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var eglCore: EglCore
    private val profile = DeviceCapabilityProfile.tier2Default()
    private val wboitProfile = profile.copy(glesMajor = 3, glesMinor = 2, supportsRgba16f = true)

    @Before
    fun setUpGl() {
        eglCore = EglCore()
        assertTrue("EGL initialize failed", eglCore.initialize())
        assertTrue("pbuffer create failed", eglCore.createPbufferSurface(1280, 720))
        assertTrue("makeCurrent failed", eglCore.makeCurrent())
        eglCore.refreshGlVersion()
        drainGlErrors()
    }

    @After
    fun tearDownGl() = eglCore.destroy()

    @Test
    fun s1_wboit_particles3d_30_overlapping() {
        val wboit = WboitPass(eglCore, wboitProfile)
        val separatei = wboit.canUseSeparatei()
        wboitUsedSeparatei = separatei
        val size = 256
        val extensions = GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()
        val floatSupported = extensions.contains("EXT_color_buffer_float") || eglCore.isEs32
        val accumFormat = if (floatSupported) GLES30.GL_RGBA16F else GLES30.GL_RGBA8
        val accumType = if (floatSupported) GLES30.GL_HALF_FLOAT else GLES20.GL_UNSIGNED_BYTE
        val accum = texture2d(accumFormat, GLES20.GL_RGBA, accumType, size, size)
        val reveal = texture2d(GLES30.GL_R8, GLES30.GL_RED, GLES20.GL_UNSIGNED_BYTE, size, size)
        val d = texture2d(GLES20.GL_DEPTH_COMPONENT16, GLES20.GL_DEPTH_COMPONENT, GLES20.GL_UNSIGNED_SHORT, size, size)
        val fbo = IntArray(1)
        GLES30.glGenFramebuffers(1, fbo, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[0])
        attachColor(GLES20.GL_COLOR_ATTACHMENT0, accum)
        attachColor(GLES30.GL_COLOR_ATTACHMENT1, reveal)
        attachColor(GLES20.GL_DEPTH_ATTACHMENT, d)
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        wboitFboComplete = status == GLES20.GL_FRAMEBUFFER_COMPLETE
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        assertTrue("WBOIT MRT incomplete: 0x${Integer.toHexString(status)}", wboitFboComplete)
        val particles = Particles3DKernel()
        val quad = CompositeQuad()
        try {
            assertTrue("Particles3D initialize failed", particles.initialize())
            assertTrue("CompositeQuad create failed", quad.create())
            val instances = FloatArray(30 * Particles3DKernel.INSTANCE_FLOATS)
            for (i in 0 until 30) {
                val o = i * Particles3DKernel.INSTANCE_FLOATS
                instances[o + 3] = 2f
                instances[o + 4] = 0.5f
                instances[o + 5] = 0.3f
                instances[o + 6] = 0.8f
                instances[o + 7] = 0.5f
            }
            wboit.clear(fbo[0], size, size)
            wboit.begin()
            // Mirrors DagScenePassHandlers: WBOIT accumulation only with indexed blending.
            particles.render(fbo[0], size, size, instances, 30, identity(), identity(), 1f, separatei)
            wboit.end()
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            wboit.composite(accum, reveal, 0, size, size, quad)
            val pixels = readPixels(0, size, size)
            wboitNonzeroPixels = countPixels(pixels) { r, g, b -> r != 0 || g != 0 || b != 0 }
            val matching = countPixels(pixels) { r, g, b -> r in 123..132 && g in 72..81 && b in 200..208 }
            wboitGlErrors = drainGlErrors()
            assertEquals("WBOIT GL errors", 0, wboitGlErrors)
            assertTrue("WBOIT produced zero pixels", wboitNonzeroPixels > 0)
            assertTrue("WBOIT color drift: $matching/${size * size}", matching > size * size / 2)
        } finally {
            quad.release()
            particles.release()
            GLES20.glDeleteTextures(3, intArrayOf(accum, reveal, d), 0)
            GLES30.glDeleteFramebuffers(1, fbo, 0)
        }
        samplePss()
        writeMetrics()
    }

    @Test
    fun s2_particles2d_floor_bounce() {
        val size = 256
        val particles = Particles2DKernel(profile)
        val target = createColorTarget(size, size)
        val white = whiteTexture()
        try {
            assertTrue("Particles2D initialize failed", particles.initialize())
            particles.render(white, target.fbo, size, size, 200, 1.5f, 7, 120f, 2f, 9.8f, 0.1f, 0.5f, 0.75f, 0.7f)
            val pixels = readPixels(target.fbo, size, size)
            particles2dNonzeroPixels = countPixels(pixels) { r, g, b -> r != 0 || g != 0 || b != 0 }
            // GL rows >= 64 map to screen y < floorY (0.75) in Y-down space.
            val upper = pixels.copyOfRange(size / 4 * size * 4, pixels.size)
            val aboveFloor = countPixels(upper) { r, g, b -> r != 0 || g != 0 || b != 0 }
            assertEquals("Particles2D GL errors", 0, drainGlErrors())
            assertTrue("Particles2D produced zero pixels", particles2dNonzeroPixels > 0)
            assertTrue("Particles2D produced zero pixels above floorY", aboveFloor > 0)
        } finally {
            particles.release()
            releaseTarget(target)
            GLES20.glDeleteTextures(1, intArrayOf(white), 0)
        }
        samplePss()
        writeMetrics()
    }

    @Test
    fun s3_text2d_glyph_atlas_pill_emoji() {
        val width = 1280
        val height = 720
        val target = createColorTarget(width, height)
        val text = Text2DKernel(profile)
        try {
            assertTrue("Text2D initialize failed", text.initialize())
            val source =
                TextSource(
                    text = "Kinetix \uD83D\uDE80 3D",
                    fontSizeSp = 96f,
                    strokeColor = Color4f(0.05f, 0.05f, 0.1f, 1f),
                    strokeWidthPx = 4f,
                    shadowColor = Color4f(0f, 0f, 0f, 0.7f),
                    shadowOffset = Vec2(3f, 6f),
                    shadowBlurPx = 4f,
                    backgroundColor = Color4f(0.08f, 0.18f, 0.35f, 0.85f),
                    backgroundPaddingPx = 18f,
                    backgroundCornerRadiusPx = 14f,
                )
            val nodeId = "text2d_0"
            val graph =
                NodeGraph(
                    nodes =
                        persistentMapOf(
                            nodeId to
                                GraphNode(
                                    nodeId = nodeId,
                                    schemaId = TextClipHelper.TEXT2D_SCHEMA_ID,
                                    inputs = TextClipHelper.encodeTextSourceToInputs(source).toPersistentMap(),
                                ),
                        ),
                )
            // TXT-05: winding must survive a caller that left culling enabled.
            GLES20.glEnable(GLES20.GL_CULL_FACE)
            text.render(graph, nodeId, target.fbo, width, height, ptsUs = 0L)
            GLES20.glDisable(GLES20.GL_CULL_FACE)
            val pixels = readPixels(target.fbo, width, height)
            text2dNonzeroPixels = countPixels(pixels) { r, g, b -> r != 0 || g != 0 || b != 0 }
            assertEquals("Text2D GL errors", 0, drainGlErrors())
            assertTrue("Text2D produced zero text/pill pixels", text2dNonzeroPixels > 0)
        } finally {
            text.release()
            releaseTarget(target)
        }
        samplePss()
        writeMetrics()
    }

    @Test
    fun s4_stage3d_resize_glb_cubemap_rb() {
        val engine = Stage3DEngine(eglCore, profile)
        try {
            assertTrue("Stage3D ensureCreated(480x270) failed", engine.ensureCreated(480, 270))
            stage3dInitialWidth = engine.allocatedWidth
            stage3dInitialHeight = engine.allocatedHeight
            val filamentEngine = engine.engine
            assertTrue("Stage3D ensureCreated(960x540) failed", engine.ensureCreated(960, 540))
            assertSame("Stage3D recreated Filament Engine on resize", filamentEngine, engine.engine)
            stage3dResizedWidth = engine.allocatedWidth
            stage3dResizedHeight = engine.allocatedHeight
            val grew = stage3dResizedWidth > stage3dInitialWidth && stage3dResizedHeight > stage3dInitialHeight
            assertTrue("Stage3D target did not grow: ${stage3dInitialWidth}x$stage3dInitialHeight", grew)
        } finally {
            engine.destroy()
        }
        val validation = GlbValidator.validate(pngGlb(64, 32))
        assertTrue("GLB with embedded data: PNG rejected: ${validation.errors}", validation.ok)
        assertEquals("embedded PNG width", 64, validation.maxTextureDimension)
        val face = PbrLightRig.studioFaceRgbaBytes(2, 8)
        val red = face[0].toInt() and 0xFF
        val blue = face[2].toInt() and 0xFF
        cubemapRbOk = red > blue
        assertEquals("cubemap alpha", 0xFF, face[3].toInt() and 0xFF)
        assertTrue("cubemap face 2 has R/B swapped: r=$red b=$blue", cubemapRbOk)
        assertEquals("Stage3D GL errors", 0, drainGlErrors())
        samplePss()
        writeMetrics()
    }

    private data class ColorTarget(
        val fbo: Int,
        val texture: Int,
    )

    private fun attachColor(
        attachment: Int,
        texture: Int,
    ) {
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, attachment, GLES20.GL_TEXTURE_2D, texture, 0)
    }

    private fun createColorTarget(
        width: Int,
        height: Int,
    ): ColorTarget {
        val texture = texture2d(GLES30.GL_RGBA8, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, width, height)
        val fbo = IntArray(1)
        GLES30.glGenFramebuffers(1, fbo, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[0])
        attachColor(GLES20.GL_COLOR_ATTACHMENT0, texture)
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        assertEquals("color target incomplete", GLES20.GL_FRAMEBUFFER_COMPLETE, status)
        return ColorTarget(fbo[0], texture)
    }

    private fun releaseTarget(target: ColorTarget) {
        GLES30.glDeleteFramebuffers(1, intArrayOf(target.fbo), 0)
        GLES20.glDeleteTextures(1, intArrayOf(target.texture), 0)
    }

    private fun texture2d(
        internalFormat: Int,
        format: Int,
        type: Int,
        width: Int,
        height: Int,
    ): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, internalFormat, width, height, 0, format, type, null)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        return ids[0]
    }

    private fun whiteTexture(): Int {
        val id = texture2d(GLES30.GL_RGBA8, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, 1, 1)
        val pixel = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
        pixel.put(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())).position(0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
        GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, 1, 1, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixel)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        return id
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

    private fun countPixels(
        pixels: ByteArray,
        keep: (Int, Int, Int) -> Boolean,
    ): Int {
        var count = 0
        var i = 0
        while (i + 3 < pixels.size) {
            val r = pixels[i].toInt() and 0xFF
            val g = pixels[i + 1].toInt() and 0xFF
            val b = pixels[i + 2].toInt() and 0xFF
            if (keep(r, g, b)) count++
            i += 4
        }
        return count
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

    private fun identity(): FloatArray = FloatArray(16).also { m -> for (i in 0 until 4) m[i * 5] = 1f }

    /** Minimal GLB carrying one `data:image/png;base64` IHDR image. */
    private fun pngGlb(
        width: Int,
        height: Int,
    ): ByteArray {
        val pngBuf = ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN)
        pngBuf.put(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()))
        pngBuf.put(byteArrayOf(0x0D, 0x0A, 0x1A, 0x0A))
        pngBuf.putInt(13)
        pngBuf.put(byteArrayOf('I'.code.toByte(), 'H'.code.toByte(), 'D'.code.toByte(), 'R'.code.toByte()))
        pngBuf.putInt(width)
        pngBuf.putInt(height)
        val uri = "data:image/png;base64," + Base64.getEncoder().encodeToString(pngBuf.array())
        val jsonBytes = """{"asset":{"version":"2.0"},"images":[{"uri":"$uri"}]}""".toByteArray(Charsets.UTF_8)
        val padded = ByteArray(((jsonBytes.size + 3) / 4) * 4) { 0x20 }
        jsonBytes.copyInto(padded)
        val total = 12 + 8 + padded.size
        val glb = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        glb.putInt(GlbValidator.GLB_MAGIC)
        glb.putInt(GlbValidator.REQUIRED_VERSION)
        glb.putInt(total)
        glb.putInt(padded.size)
        glb.putInt(GlbValidator.CHUNK_JSON)
        glb.put(padded)
        return glb.array()
    }

    private fun samplePss() {
        peakPssKb = maxOf(peakPssKb, Debug.getPss().toLong())
    }

    private fun writeMetrics() {
        val outDir = File(context.filesDir, "task017_out").apply { mkdirs() }
        val fields =
            listOf(
                "wboit_fbo_complete" to wboitFboComplete,
                "wboit_used_separatei" to wboitUsedSeparatei,
                "wboit_nonzero_pixels" to wboitNonzeroPixels,
                "wboit_gl_errors" to wboitGlErrors,
                "particles2d_nonzero_pixels" to particles2dNonzeroPixels,
                "text2d_nonzero_pixels" to text2dNonzeroPixels,
                "stage3d_initial_width" to stage3dInitialWidth,
                "stage3d_initial_height" to stage3dInitialHeight,
                "stage3d_resized_width" to stage3dResizedWidth,
                "stage3d_resized_height" to stage3dResizedHeight,
                "cubemap_rb_ok" to cubemapRbOk,
                "peak_pss_kb" to peakPssKb,
            )
        val json = fields.joinToString(",\n", prefix = "{\n", postfix = "\n}") { "  \"${it.first}\": ${it.second}" }
        File(outDir, "task017_metrics.json").writeText(json + "\n")
    }

    private companion object {
        private var wboitFboComplete = false
        private var wboitUsedSeparatei = false
        private var wboitNonzeroPixels = 0
        private var wboitGlErrors = 0
        private var particles2dNonzeroPixels = 0
        private var text2dNonzeroPixels = 0
        private var stage3dInitialWidth = 0
        private var stage3dInitialHeight = 0
        private var stage3dResizedWidth = 0
        private var stage3dResizedHeight = 0
        private var cubemapRbOk = false
        private var peakPssKb = 0L
    }
}
