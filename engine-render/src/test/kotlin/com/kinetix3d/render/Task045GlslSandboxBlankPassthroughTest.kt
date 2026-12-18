package com.kinetix3d.render

import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.GpuCodecQuirks
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.TilingCapability
import com.kinetix3d.render.glsl.GlslError
import com.kinetix3d.render.glsl.LiveGlslSandboxKernel
import com.kinetix3d.render.kernels.Particles2DKernel
import com.kinetix3d.render.plan.DoDRect
import com.kinetix3d.render.plan.RenderPassPlan
import com.kinetix3d.render.plan.TilePlan
import com.kinetix3d.render.sim.Particles3DKernel
import com.kinetix3d.render.stage3d.CompositeQuad
import com.kinetix3d.render.text.Text2DKernel
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** TASK-045 WS-1: blank glslSource passes the input texture through and releases owned kernels. */
class Task045GlslSandboxBlankPassthroughTest {
    private val profile = DeviceCapabilityProfile.tier2Default()
    private val quirks = GpuCodecQuirks()

    private class FakeFboOps : ReferenceCountedFboPool.FboGlOps {
        override fun createColor(
            width: Int,
            height: Int,
            bytes: Long,
        ): ReferenceCountedFboPool.Handle =
            ReferenceCountedFboPool.Handle(
                framebufferId = 7,
                textureId = 8,
                width = width,
                height = height,
                bytes = bytes,
            )

        override fun createDepth(
            width: Int,
            height: Int,
            bytes: Long,
        ): ReferenceCountedFboPool.DepthFboHandle? = null

        override fun createWboit(
            width: Int,
            height: Int,
            bytes: Long,
        ): ReferenceCountedFboPool.WboitMrtHandle? = null

        override fun deleteResources(
            fb: Int,
            vararg textures: Int,
        ) {}
    }

    private class Harness {
        val passThroughCalls = mutableListOf<List<Int>>()
        val releasedKernels = mutableListOf<LiveGlslSandboxKernel>()
        val errors = mutableListOf<List<GlslError>>()
        val adopted = mutableListOf<Int>()
        val handlers =
            DagScenePassHandlers(
                pool = ReferenceCountedFboPool(1_000_000L, FakeFboOps()),
                kernelInit = OptionalKernelInitTracker(),
                polygonSdf = PolygonSdfKernel(),
                curveDeform = CurveDeformKernel(),
                clipTransformKernel = ClipTransformKernel(),
                passThrough = PassThroughKernel(),
                stage3dEngine = null,
                particles2D = Particles2DKernel(DeviceCapabilityProfile.tier2Default()),
                text2D = Text2DKernel(DeviceCapabilityProfile.tier2Default()),
                particles3D = Particles3DKernel(),
                liveGlsl = LiveGlslSandboxKernel(),
                wboitPass = null,
                wboitQuad = CompositeQuad(),
                profile = DeviceCapabilityProfile.tier2Default(),
                quirks = GpuCodecQuirks(),
                onGlslErrors = { errors += it },
                adoptOutput = { _, _ -> adopted += 1 },
                skip = { false },
                checkGl = {},
                passThroughRender = { tex, fb, w, h -> passThroughCalls += listOf(tex, fb, w, h) },
                releaseGlslKernel = { releasedKernels += it },
            )

        fun context(
            nodeId: String,
            source: String?,
        ): NodePassContext {
            val inputs =
                if (source == null) {
                    persistentMapOf()
                } else {
                    persistentMapOf<String, NodeInput>(
                        Stage3DAndSimSchemas.GLSL_SOURCE_INPUT to NodeInput.Literal(source),
                    )
                }
            val graph =
                NodeGraph(
                    nodes =
                        persistentMapOf(
                            nodeId to GraphNode(nodeId = nodeId, schemaId = "core.glslSandbox", inputs = inputs),
                        ),
                )
            return NodePassContext().apply {
                this.graph = graph
                this.pass =
                    RenderPassPlan(
                        nodeId = nodeId,
                        schemaId = "core.glslSandbox",
                        modeId = null,
                        tiling = TilingCapability.PointExact,
                        outputDoD = DoDRect(0f, 0f, 16f, 16f),
                        requiredRoI = DoDRect(0f, 0f, 16f, 16f),
                        isBarrier = false,
                        usesUnderlyingComposite = false,
                    )
                this.tile =
                    TilePlan(output = DoDRect(0f, 0f, 16f, 16f), requiredRoI = DoDRect(0f, 0f, 16f, 16f), apronPx = 0)
                this.roiWidth = 16
                this.roiHeight = 16
                this.currentTexture = 42
            }
        }
    }

    @Test
    fun emptySourcePassesThroughAndEmitsEmptyErrors() {
        val h = Harness()
        assertTrue(h.handlers.execGlslSandbox(h.context("n1", "")))
        assertEquals(listOf(listOf(42, 7, 16, 16)), h.passThroughCalls)
        assertEquals(listOf(emptyList<GlslError>()), h.errors)
        assertEquals(1, h.adopted.size)
    }

    @Test
    fun whitespaceSourcePassesThrough() {
        val h = Harness()
        assertTrue(h.handlers.execGlslSandbox(h.context("n1", "   \n\t ")))
        assertEquals(1, h.passThroughCalls.size)
        assertEquals(emptyList<GlslError>(), h.errors.single())
    }

    @Test
    fun missingSourcePassesThrough() {
        val h = Harness()
        assertTrue(h.handlers.execGlslSandbox(h.context("n1", null)))
        assertEquals(1, h.passThroughCalls.size)
    }

    @Test
    fun transitionFromNonBlankToBlankReleasesOwnedKernelAndClearsCaches() {
        val h = Harness()
        h.handlers.glslStateFor("seed")
        val entry = h.handlers.glslStateFor("n2")
        assertTrue(entry.ownsKernel)
        entry.lastSource = "void main() {}"
        entry.paramScratch["gain"] = floatArrayOf(1f)
        h.handlers.glslAxisKeyCache["gain"] = "gain.z" to "gain.w"
        assertTrue(h.handlers.execGlslSandbox(h.context("n2", "")))
        assertEquals(listOf(entry.kernel), h.releasedKernels)
        assertTrue(entry.paramScratch.isEmpty())
        assertTrue(h.handlers.glslAxisKeyCache.isEmpty())
        assertEquals(1, h.passThroughCalls.size)
        assertEquals(emptyList<GlslError>(), h.errors.single())
    }

    @Test
    fun repeatedBlankFramesDoNotReEmitErrorsOrReRelease() {
        val h = Harness()
        h.handlers.glslStateFor("seed")
        val entry = h.handlers.glslStateFor("n2")
        entry.lastSource = "void main() {}"
        assertTrue(h.handlers.execGlslSandbox(h.context("n2", "")))
        assertTrue(h.handlers.execGlslSandbox(h.context("n2", "")))
        assertEquals(1, h.releasedKernels.size)
        assertEquals(1, h.errors.size)
        assertEquals(2, h.passThroughCalls.size)
    }

    @Test
    fun nullPoolHandleReturnsFalseWithoutPassThroughOrAdopt() {
        val h = Harness()
        val ctx = h.context("n1", "")
        ctx.roiWidth = 0
        assertFalse(h.handlers.execGlslSandbox(ctx))
        assertTrue(h.passThroughCalls.isEmpty())
        assertTrue(h.adopted.isEmpty())
    }
}
