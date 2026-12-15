package com.kinetix3d.render

import android.opengl.GLES20
import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.render.plan.DagRenderPlanner
import com.kinetix3d.render.plan.DoDRect
import com.kinetix3d.render.plan.RenderPlan
import com.kinetix3d.render.plan.TilePlan
import kotlinx.collections.immutable.persistentMapOf
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * TASK-021 WS-B GLES 3.0 smoke on a real offscreen EGL pbuffer: DagRenderExecutor
 * init with zero failed kernels, multi-tile A/B split composing into a stable keep
 * FBO inside the letterbox rect, 2-pass gaussian + bilateral custom edgeThreshold,
 * per-node GLSL sandbox cache reuse across frames, and depth/WBOIT MRT pool FBO
 * completeness with CLAMP_TO_EDGE wrap. s5 writes `TASK021_RENDER_METRICS` JSON to
 * `files/task021_out/task021_render_metrics.json`.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class Task021RenderSmokeAndroidTest {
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

    // ---- s1: executor init + multi-tile A/B split -------------------------

    @Test
    fun s1_executorInitAndMultiTileAbSplit() {
        val pool = ReferenceCountedFboPool(64L * 1024 * 1024)
        val sourceTex = halfRedHalfGreenTexture(64, 32)
        val target = createTarget(128, 32)
        val executor =
            DagRenderExecutor(
                pool = pool,
                source = TextureSource(sourceTex, 64, 32),
                eglCore = null,
                profile = profile,
            )
        try {
            assertTrue("DagRenderExecutor initialize failed", executor.initialize())
            assertTrue("failedKernels=${executor.failedKernels}", executor.failedKernels.isEmpty())

            val graph =
                chainGraph(
                    listOf(
                        GraphNode(
                            nodeId = "fx1",
                            schemaId = "kinetix.color-suite",
                            params = persistentMapOf("saturation" to ParamChannel.constant(0f)),
                        ),
                    ),
                )
            val plan = abSplitPlan(graph, width = 64, height = 32)
            assertTrue(
                "multi-tile A/B render failed",
                executor.render(
                    plan = plan,
                    graph = graph,
                    windowWidth = 128,
                    windowHeight = 32,
                    ptsUs = 0L,
                    targetFboId = target.fbo,
                    compareNodeId = NodeSchemaIds.GROUP_INPUT,
                    splitFraction = 0.5f,
                ),
            )
            assertNoGlError("multi-tile A/B split")
            val pixels = readPixels(target.fbo, 128, 32)
            // Outside the letterboxed 64x32 rect (padX = 32): opaque black bars.
            assertEquals("left bar must stay black", 0, channelAt(pixels, 128, 16, 16, 0))
            assertEquals("right bar must stay black", 0, channelAt(pixels, 128, 112, 16, 0))
            // Left half = main output (saturation 0 => gray).
            val lr = channelAt(pixels, 128, 40, 16, 0)
            val lg = channelAt(pixels, 128, 40, 16, 1)
            val lb = channelAt(pixels, 128, 40, 16, 2)
            assertTrue("left half must be gray: ($lr,$lg,$lb)", maxOf(lr, lg, lb) - minOf(lr, lg, lb) <= 6)
            assertTrue("left half must not be black: $lr", lr > 10)
            // Right half = raw compare (green half of the source at this u).
            val rr = channelAt(pixels, 128, 70, 16, 0)
            val rg = channelAt(pixels, 128, 70, 16, 1)
            assertTrue("right half must sample the raw compare: r=$rr g=$rg", rg > 200 && rr < 40)
            abMultiTileOk = true
        } finally {
            executor.close()
            releaseTarget(target)
            GLES20.glDeleteTextures(1, intArrayOf(sourceTex), 0)
            pool.close()
        }
        samplePss()
    }

    // ---- s2: blur modes ---------------------------------------------------

    @Test
    fun s2_gaussianTwoPassAndBilateralEdgeThreshold() {
        val pool = ReferenceCountedFboPool(64L * 1024 * 1024)
        val sourceTex = checkerTexture(64, 32)
        val target = createTarget(64, 32)
        val executor =
            DagRenderExecutor(
                pool = pool,
                source = TextureSource(sourceTex, 64, 32),
                eglCore = null,
                profile = profile,
            )
        try {
            assertTrue("DagRenderExecutor initialize failed", executor.initialize())
            assertTrue("failedKernels=${executor.failedKernels}", executor.failedKernels.isEmpty())
            val graph =
                chainGraph(
                    listOf(
                        GraphNode(
                            nodeId = "blurGaussian",
                            schemaId = "kinetix.blur",
                            modeId = "gaussian",
                        ),
                        GraphNode(
                            nodeId = "blurBilateral",
                            schemaId = "kinetix.blur",
                            modeId = "surface_bilateral",
                            params = persistentMapOf("edgeThreshold" to ParamChannel.constant(0.35f)),
                        ),
                    ),
                )
            val plan = DagRenderPlanner().plan(graph, CompSettings(64, 32, 60.0), 1f, profile)
            assertTrue(
                "blur render failed",
                executor.render(
                    plan = plan,
                    graph = graph,
                    windowWidth = 64,
                    windowHeight = 32,
                    ptsUs = 0L,
                    targetFboId = target.fbo,
                ),
            )
            assertNoGlError("gaussian + surface_bilateral")
            assertTrue("blur output is all black", countNonZero(readPixels(target.fbo, 64, 32)) > 0)
            blurModesOk = true
        } finally {
            executor.close()
            releaseTarget(target)
            GLES20.glDeleteTextures(1, intArrayOf(sourceTex), 0)
            pool.close()
        }
        samplePss()
    }

    // ---- s3: per-node GLSL sandbox cache ----------------------------------

    @Test
    fun s3_twoGlslNodesCompileOnceAcrossThreeFrames() {
        val pool = ReferenceCountedFboPool(64L * 1024 * 1024)
        val sourceTex = checkerTexture(64, 32)
        val target = createTarget(64, 32)
        var compileCallbacks = 0
        val executor =
            DagRenderExecutor(
                pool = pool,
                source = TextureSource(sourceTex, 64, 32),
                eglCore = null,
                profile = profile,
                onGlslErrors = { compileCallbacks++ },
            )
        try {
            assertTrue("DagRenderExecutor initialize failed", executor.initialize())
            val graph =
                chainGraph(
                    listOf(
                        glslNode(
                            "glslA",
                            """
                            uniform sampler2D uSource;
                            void main() {
                                vec2 uv = clamp(vUv, 0.0, 1.0);
                                fragColor = vec4(texture(uSource, uv).rgb, 1.0);
                            }
                            """.trimIndent(),
                        ),
                        glslNode(
                            "glslB",
                            """
                            uniform sampler2D uSource;
                            void main() {
                                vec2 uv = clamp(vUv, 0.0, 1.0);
                                fragColor = vec4(1.0 - texture(uSource, uv).rgb, 1.0);
                            }
                            """.trimIndent(),
                        ),
                    ),
                )
            val plan = DagRenderPlanner().plan(graph, CompSettings(64, 32, 60.0), 1f, profile)
            val counts = mutableListOf<Int>()
            repeat(3) { frame ->
                assertTrue(
                    "glsl frame $frame failed",
                    executor.render(
                        plan = plan,
                        graph = graph,
                        windowWidth = 64,
                        windowHeight = 32,
                        ptsUs = frame * 33_333L,
                        targetFboId = target.fbo,
                    ),
                )
                counts += compileCallbacks
            }
            assertNoGlError("glsl node cache")
            // Two distinct nodes compile once on frame 1 and never again.
            assertEquals(listOf(2, 2, 2), counts)
            glslReuseOk = true
        } finally {
            executor.close()
            releaseTarget(target)
            GLES20.glDeleteTextures(1, intArrayOf(sourceTex), 0)
            pool.close()
        }
        samplePss()
    }

    // ---- s4: depth + WBOIT MRT pool handles -------------------------------

    @Test
    fun s4_depthAndWboitFboCompletenessAndWrap() {
        val pool = ReferenceCountedFboPool(64L * 1024 * 1024)
        try {
            val depth = requireNotNull(pool.acquireDepth(37, 23)) { "depth FBO acquire failed" }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, depth.framebufferId)
            assertEquals(
                "depth FBO incomplete",
                GLES20.GL_FRAMEBUFFER_COMPLETE,
                GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER),
            )
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            assertEquals(GLES20.GL_CLAMP_TO_EDGE, textureWrap(depth.depthTextureId, GLES20.GL_TEXTURE_WRAP_S))
            assertEquals(GLES20.GL_CLAMP_TO_EDGE, textureWrap(depth.depthTextureId, GLES20.GL_TEXTURE_WRAP_T))

            val wboit = requireNotNull(pool.acquireWboitMrt(37, 23)) { "WBOIT MRT acquire failed" }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, wboit.framebufferId)
            assertEquals(
                "WBOIT MRT FBO incomplete",
                GLES20.GL_FRAMEBUFFER_COMPLETE,
                GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER),
            )
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            assertEquals(GLES20.GL_CLAMP_TO_EDGE, textureWrap(wboit.depthTextureId, GLES20.GL_TEXTURE_WRAP_S))
            assertEquals(GLES20.GL_CLAMP_TO_EDGE, textureWrap(wboit.depthTextureId, GLES20.GL_TEXTURE_WRAP_T))
            assertNoGlError("depth + WBOIT pool handles")
            pool.release(depth)
            pool.release(wboit)
            fboCompletenessOk = true
        } finally {
            pool.close()
        }
        samplePss()
    }

    // ---- s5: metrics ------------------------------------------------------

    @Test
    fun s5_metrics() {
        samplePss()
        assertEquals("A/B multi-tile", true, abMultiTileOk)
        assertEquals("blur modes", true, blurModesOk)
        assertEquals("GLSL per-node reuse", true, glslReuseOk)
        assertEquals("depth/WBOIT FBOs", true, fboCompletenessOk)
        assertEquals("GL errors", 0, glErrors)
        assertTrue("peak PSS $peakPssKb KB outside the 380 MB budget", peakPssKb in 1 until 389120L)
        val outDir = File(context.filesDir, "task021_out").apply { mkdirs() }
        val json =
            JSONObject()
                .put("peak_pss_kb", peakPssKb)
                .put("gl_errors", glErrors)
                .put("ab_multi_tile_ok", abMultiTileOk)
                .put("blur_modes_ok", blurModesOk)
                .put("glsl_reuse_ok", glslReuseOk)
                .put("fbo_completeness_ok", fboCompletenessOk)
                .toString()
        File(outDir, "task021_render_metrics.json").writeText(json + "\n")
        Log.i("TASK021_SMOKE", "TASK021_RENDER_METRICS $json")
    }

    // ---- graph / plan helpers --------------------------------------------

    private fun chainGraph(nodes: List<GraphNode>): NodeGraph {
        var graph = NodeGraph.passthrough()
        var previous = NodeSchemaIds.GROUP_INPUT
        for (node in nodes) {
            val wired = node.copy(inputs = node.inputs.putting("clipSource", NodeInput.FromNode(previous)))
            graph = graph.copy(nodes = graph.nodes.putting(node.nodeId, wired))
            previous = node.nodeId
        }
        val output = graph.nodes.getValue(NodeSchemaIds.GROUP_OUTPUT)
        return graph.copy(
            nodes =
                graph.nodes.putting(
                    output.nodeId,
                    output.copy(inputs = persistentMapOf("clipSource" to NodeInput.FromNode(previous))),
                ),
        )
    }

    private fun glslNode(
        id: String,
        source: String,
    ): GraphNode =
        GraphNode(
            nodeId = id,
            schemaId = Stage3DAndSimSchemas.GLSL_SANDBOX_ID,
            inputs = persistentMapOf(Stage3DAndSimSchemas.GLSL_SOURCE_INPUT to NodeInput.Literal(source)),
        )

    /** Full-frame plan re-tiled into two horizontal halves to exercise multi-tile capture. */
    private fun abSplitPlan(
        graph: NodeGraph,
        width: Int,
        height: Int,
    ): RenderPlan {
        val base =
            DagRenderPlanner().plan(
                graph,
                CompSettings(width, height, 60.0),
                previewScale = 1f,
                profile = profile,
            )
        val half = width / 2
        val fullHeight = height.toFloat()
        return base.copy(
            tiles =
                listOf(
                    TilePlan(
                        output = DoDRect(0f, 0f, half.toFloat(), fullHeight),
                        requiredRoI = DoDRect(0f, 0f, half.toFloat(), fullHeight),
                        apronPx = 0,
                    ),
                    TilePlan(
                        output = DoDRect(half.toFloat(), 0f, width.toFloat(), fullHeight),
                        requiredRoI = DoDRect(half.toFloat(), 0f, width.toFloat(), fullHeight),
                        apronPx = 0,
                    ),
                ),
        )
    }

    private class TextureSource(
        private val tex: Int,
        private val w: Int,
        private val h: Int,
    ) : SourceTexture {
        override val textureId: Int get() = tex
        override val sourceWidth: Int get() = w
        override val sourceHeight: Int get() = h

        override fun initialize(): Boolean = true

        override fun release() = Unit
    }

    // ---- GL helpers ------------------------------------------------------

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

    private fun textureWrap(
        texture: Int,
        pname: Int,
    ): Int {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        val params = IntArray(1)
        GLES20.glGetTexParameteriv(GLES20.GL_TEXTURE_2D, pname, params, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        return params[0]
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

    private fun halfRedHalfGreenTexture(
        width: Int,
        height: Int,
    ): Int {
        val buffer = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (x < width / 2) {
                    buffer.put(255.toByte()).put(0.toByte()).put(0.toByte())
                } else {
                    buffer.put(0.toByte()).put(255.toByte()).put(0.toByte())
                }
                buffer.put(255.toByte())
            }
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

    private fun channelAt(
        pixels: ByteArray,
        width: Int,
        x: Int,
        y: Int,
        channel: Int,
    ): Int = pixels[(y * width + x) * 4 + channel].toInt() and 0xFF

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
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        peakPssKb = maxOf(peakPssKb, info.totalPss.toLong())
    }

    private companion object {
        private var glErrors = 0
        private var peakPssKb = 0L
        private var abMultiTileOk = false
        private var blurModesOk = false
        private var glslReuseOk = false
        private var fboCompletenessOk = false
    }
}
