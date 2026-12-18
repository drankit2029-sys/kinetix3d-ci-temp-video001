/*
 * Kinetix3D Studio — engine-render
 * Phase 2 DAG executor: walks the planner order, dispatches each pass through
 * [NodePassRegistry] to the ColorSuite/Blur/... kernels via the FBO pool, and
 * blits each tile to the window.
 */

package com.kinetix3d.render

import android.opengl.GLES20
import android.opengl.GLES30
import android.util.Log
import com.kinetix3d.evaluator.FollowPathEvaluator
import com.kinetix3d.evaluator.PolygonEvaluator
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.GpuCodecQuirks
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.PolygonShape
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.model.TransformEdgeMode
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.render.glsl.GlslError
import com.kinetix3d.render.glsl.LiveGlslSandboxKernel
import com.kinetix3d.render.kernels.BlurAndGlowKernels
import com.kinetix3d.render.kernels.ColorAndTimeKernels
import com.kinetix3d.render.kernels.DistortAndStyleKernels
import com.kinetix3d.render.kernels.Particles2DKernel
import com.kinetix3d.render.plan.RenderPlan
import com.kinetix3d.render.plan.TilePlan
import com.kinetix3d.render.sim.Particles3DConfig
import com.kinetix3d.render.sim.Particles3DKernel
import com.kinetix3d.render.sim.Particles3DSolver
import com.kinetix3d.render.stage3d.AlphaOverCompositePass
import com.kinetix3d.render.stage3d.Camera3DController
import com.kinetix3d.render.stage3d.CompositeQuad
import com.kinetix3d.render.stage3d.Stage3DEngine
import com.kinetix3d.render.stage3d.Stage3DTransparencyMode
import com.kinetix3d.render.stage3d.WboitPass
import com.kinetix3d.render.text.Text2DKernel
import kotlin.math.abs

internal class DagScenePassHandlers(
    private val pool: ReferenceCountedFboPool,
    private val kernelInit: OptionalKernelInitTracker,
    private val polygonSdf: PolygonSdfKernel,
    private val curveDeform: CurveDeformKernel,
    private val clipTransformKernel: ClipTransformKernel,
    private val passThrough: PassThroughKernel,
    private val stage3dEngine: Stage3DEngine?,
    private val particles2D: Particles2DKernel,
    private val text2D: Text2DKernel,
    private val particles3D: Particles3DKernel,
    private val liveGlsl: LiveGlslSandboxKernel,
    private val wboitPass: WboitPass?,
    private val wboitQuad: CompositeQuad,
    private val profile: DeviceCapabilityProfile,
    private val quirks: GpuCodecQuirks,
    private val onGlslErrors: (List<GlslError>) -> Unit,
    private val adoptOutput: (NodePassContext, ReferenceCountedFboPool.Handle) -> Unit,
    private val skip: (NodePassContext) -> Boolean,
    private val checkGl: (String) -> Unit,
    private val passThroughRender: (Int, Int, Int, Int) -> Unit = { tex, fb, w, h ->
        passThrough.render(
            inputTexture = tex,
            outputFramebuffer = fb,
            width = w,
            height = h,
            tileOffsetX = 0f,
            tileOffsetY = 0f,
            tileScaleX = 1f,
            tileScaleY = 1f,
        )
    },
    private val releaseGlslKernel: (LiveGlslSandboxKernel) -> Unit = { it.release() },
) {
    private var alphaOverPassInstance: AlphaOverCompositePass? = null
    private var stage3dFrameCounter: Int = 0
    internal val particles3DEntries = mutableMapOf<String, Particles3DEntry>()
    private val fallbackCamera = Camera3DController()
    private var particlePositionsScratch = FloatArray(0)
    private var particleInstanceScratch = FloatArray(0)
    internal val glslAxisKeyCache = HashMap<String, Pair<String, String>>()

    /** Legacy scratch slots kept for the internal acquireGlslParamSlot(name, arity) seam. */
    private val glslParamScratch = HashMap<String, FloatArray>()

    /** Bounded per-node GLSL sandbox states: one compiled program per node, LRU-evicted. */
    internal val glslNodeCache =
        object : LinkedHashMap<String, GlslNodeState>(MAX_GLSL_NODE_CACHE, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, GlslNodeState>): Boolean {
                if (size <= MAX_GLSL_NODE_CACHE) return false
                if (eldest.value.ownsKernel) eldest.value.kernel.release()
                return true
            }
        }

    internal class GlslNodeState(
        val kernel: LiveGlslSandboxKernel,
        val ownsKernel: Boolean,
        var lastSource: String?,
        val paramScratch: LinkedHashMap<String, FloatArray>,
    )

    internal class Particles3DEntry(
        var config: Particles3DConfig,
        var solver: Particles3DSolver,
        var lastTimeSeconds: Float,
        val export: Boolean,
    )

    internal fun execParticles2D(ctx: NodePassContext): Boolean {
        if (kernelInit.isFailed("particles2D")) return skip(ctx)
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        // Preserve the video/effect background first, then draw particles over it.
        passThrough.render(
            inputTexture = ctx.currentTexture,
            outputFramebuffer = out.framebufferId,
            width = ctx.roiWidth,
            height = ctx.roiHeight,
            tileOffsetX = 0f,
            tileOffsetY = 0f,
            tileScaleX = 1f,
            tileScaleY = 1f,
        )
        particles2D.render(
            inputTexture = ctx.currentTexture,
            outputFramebuffer = out.framebufferId,
            width = ctx.roiWidth,
            height = ctx.roiHeight,
            count = ctx.param(ctx.pass.nodeId, "count", 2000f).toInt().coerceAtLeast(0),
            timeSeconds = ctx.ptsUs / 1_000_000f,
            seed = ctx.param(ctx.pass.nodeId, "seed", 0f).toInt(),
            birthRate = ctx.param(ctx.pass.nodeId, "birthRate", 100f),
            lifetime = ctx.param(ctx.pass.nodeId, "lifetime", 2f),
            gravity = ctx.param(ctx.pass.nodeId, "gravity", 9.8f),
            drag = ctx.param(ctx.pass.nodeId, "drag", 0.1f),
            turbulence = ctx.param(ctx.pass.nodeId, "turbulence", 0f),
            floorY = ctx.param(ctx.pass.nodeId, "floorY", 0.85f),
            restitution = ctx.param(ctx.pass.nodeId, "restitution", 0.5f),
            export = ctx.export,
            tier = ctx.profile.tier,
        )
        adoptOutput(ctx, out)
        checkGl("particles2d")
        return true
    }

    internal fun execText2D(ctx: NodePassContext): Boolean {
        if (kernelInit.isFailed("text2D")) return skip(ctx)
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        text2D.render(
            graph = ctx.graph,
            nodeId = ctx.pass.nodeId,
            outputFramebuffer = out.framebufferId,
            width = ctx.roiWidth,
            height = ctx.roiHeight,
            ptsUs = ctx.ptsUs,
            overrides = ctx.overrides,
            timeSeconds = ctx.ptsUs / 1_000_000f,
            nodeInputs =
                ctx.graph.nodes[ctx.pass.nodeId]
                    ?.inputs
                    .orEmpty(),
            inputTexture = ctx.currentTexture,
        )
        adoptOutput(ctx, out)
        checkGl("text2d")
        return true
    }

    internal fun execStage3D(ctx: NodePassContext): Boolean {
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        if (quirks.disableFilament3d) {
            // Kill switch: pass the input through without touching Filament.
            passThrough.render(
                inputTexture = ctx.currentTexture,
                outputFramebuffer = out.framebufferId,
                width = ctx.roiWidth,
                height = ctx.roiHeight,
                tileOffsetX = 0f,
                tileOffsetY = 0f,
                tileScaleX = 1f,
                tileScaleY = 1f,
            )
            adoptOutput(ctx, out)
            checkGl("stage3d-disabled")
            return true
        }
        val stage = stage3dEngine
        val nodeId = ctx.pass.nodeId
        val transparency =
            Stage3DTransparencyMode.fromSchemaInt(
                ctx.param(nodeId, "transparencyMode", 0f).toInt(),
            )
        val modelUri =
            (
                ctx.graph.nodes[nodeId]
                    ?.inputs
                    ?.get("modelUri") as? NodeInput.Literal
            )?.value
        val produced =
            if (stage != null && stage.ensureCreated(ctx.roiWidth, ctx.roiHeight, transparency)) {
                applyStage3DCameraParams(
                    camera = stage.cameraController,
                    fov = ctx.param(nodeId, "fov", 60f),
                    yaw = ctx.param(nodeId, "orbitYaw", 0f),
                    pitch = ctx.param(nodeId, "orbitPitch", 0f),
                    dolly = ctx.param(nodeId, "dolly", 0f),
                    // Evaluated after model-load framing so unset overrides keep frameBounds defaults.
                    resolveClipPlanes = { defaultNear, defaultFar ->
                        ctx.param(nodeId, "nearPlane", defaultNear) to
                            ctx.param(nodeId, "farPlane", defaultFar)
                    },
                    onEnsureModelLoaded = { stage.ensureModelLoaded(modelUri) },
                )
                val ibl = ctx.param(nodeId, "iblIntensity", 1f)
                val autoIbl = ctx.param(nodeId, "autoIbl", 0f) != 0f
                stage.lightRig?.let { rig ->
                    rig.updateLighting(
                        keyLight = ctx.param(nodeId, "keyLight", 1f),
                        fillLight = ctx.param(nodeId, "fillLight", 0.45f),
                        rimLight = ctx.param(nodeId, "rimLight", 0.7f),
                        iblMultiplier = ibl,
                    )
                    if (autoIbl) {
                        stage3dFrameCounter++
                        if (stage3dFrameCounter % 8 == 0) {
                            sampleBackgroundForAutoIbl(ctx, rig)
                        }
                    }
                }
                stage.renderStandaloneView(transparency)
            } else {
                0
            }
        if (produced != 0) {
            // Alpha-over the Filament render directly onto the target: the
            // previous passThrough draw was fully overwritten by the composite.
            val pass =
                alphaOverPassInstance ?: AlphaOverCompositePass().also {
                    it.initialize()
                    alphaOverPassInstance = it
                }
            pass.render(
                bgTexture = ctx.currentTexture,
                fgTexture = produced,
                targetFbo = out.framebufferId,
                width = ctx.roiWidth,
                height = ctx.roiHeight,
            )
        } else {
            passThrough.render(
                inputTexture = ctx.currentTexture,
                outputFramebuffer = out.framebufferId,
                width = ctx.roiWidth,
                height = ctx.roiHeight,
                tileOffsetX = 0f,
                tileOffsetY = 0f,
                tileScaleX = 1f,
                tileScaleY = 1f,
            )
        }
        adoptOutput(ctx, out)
        checkGl("stage3d")
        return true
    }

    /** Throttled (every 8th frame) downsampled background probe for AutoIblProbe. */
    internal fun sampleBackgroundForAutoIbl(
        ctx: NodePassContext,
        rig: com.kinetix3d.render.stage3d.PbrLightRig,
    ) {
        val probe = pool.acquire(8, 8) ?: return
        try {
            passThrough.render(
                inputTexture = ctx.currentTexture,
                outputFramebuffer = probe.framebufferId,
                width = 8,
                height = 8,
                tileOffsetX = 0f,
                tileOffsetY = 0f,
                tileScaleX = 1f,
                tileScaleY = 1f,
            )
            val pixels = ByteArray(8 * 8 * 4)
            val buffer = java.nio.ByteBuffer.wrap(pixels)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, probe.framebufferId)
            GLES20.glReadPixels(0, 0, 8, 8, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buffer)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            val samples = FloatArray(8 * 8 * 3)
            for (i in 0 until 64) {
                samples[i * 3] = (pixels[i * 4].toInt() and 0xFF) / 255f
                samples[i * 3 + 1] = (pixels[i * 4 + 1].toInt() and 0xFF) / 255f
                samples[i * 3 + 2] = (pixels[i * 4 + 2].toInt() and 0xFF) / 255f
            }
            rig.applyAutoIbl(samples)
        } finally {
            pool.release(probe)
        }
    }

    internal fun execParticles3D(ctx: NodePassContext): Boolean {
        if (kernelInit.isFailed("particles3D")) return skip(ctx)
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        // FIX-005: preview renders use the preview-capped "count"; exports read
        // the separately persisted "exportCount" (falls back to "count").
        val previewCount = ctx.param(ctx.pass.nodeId, "count", 1_000f)
        val particleCount =
            if (ctx.export) {
                ctx.param(ctx.pass.nodeId, "exportCount", previewCount).toInt()
            } else {
                previewCount.toInt()
            }
        val config =
            Particles3DConfig(
                count = particleCount,
                gravityY = -ctx.param(ctx.pass.nodeId, "gravity", 9.8f),
                turbulence = ctx.param(ctx.pass.nodeId, "turbulence", 0f),
                restitution = ctx.param(ctx.pass.nodeId, "restitution", 0.5f),
                floorY = (0.5f - ctx.param(ctx.pass.nodeId, "floorY", 0.85f)) * 4f,
                seed = ctx.param(ctx.pass.nodeId, "seed", 0f).toInt(),
                initialRadius = 1f,
            )
        val timeSeconds = ctx.ptsUs / 1_000_000f
        val solver = particles3DSolverFor(ctx.pass.nodeId, config, timeSeconds, ctx.export)
        val positions = acquireParticlePositionsScratch(solver.count)
        solver.copyPositionsInto(positions)
        val instanceData = acquireParticleInstanceScratch(solver.count)
        for (i in 0 until solver.count) {
            val base = i * Particles3DKernel.INSTANCE_FLOATS
            instanceData[base] = positions[i * 3]
            instanceData[base + 1] = positions[i * 3 + 1]
            instanceData[base + 2] = positions[i * 3 + 2]
            instanceData[base + 3] = PARTICLE_POINT_SIZE
            val hue = (i * 0.6180339f) % 1f
            instanceData[base + 4] = 0.5f + 0.5f * kotlin.math.cos(hue * 6.2831855f)
            instanceData[base + 5] = 0.5f + 0.5f * kotlin.math.cos(hue * 6.2831855f + 2.0943952f)
            instanceData[base + 6] = 0.5f + 0.5f * kotlin.math.cos(hue * 6.2831855f + 4.1887903f)
            instanceData[base + 7] = 0.85f
        }
        // Blit the current video/effect background first (never transparent-black).
        passThrough.render(
            inputTexture = ctx.currentTexture,
            outputFramebuffer = out.framebufferId,
            width = ctx.roiWidth,
            height = ctx.roiHeight,
            tileOffsetX = 0f,
            tileOffsetY = 0f,
            tileScaleX = 1f,
            tileScaleY = 1f,
        )
        val camera = stage3dEngine?.cameraController ?: fallbackCamera
        val viewMatrix = camera.viewMatrix()
        val projectionMatrix =
            camera.projectionMatrix(ctx.roiWidth.toFloat() / ctx.roiHeight.coerceAtLeast(1))
        val wboitEnabled =
            ctx.param(ctx.pass.nodeId, "wboitEnabled", 0f) != 0f ||
                ctx.param(ctx.pass.nodeId, "transparencyMode", 0f).toInt() == 2
        var wboitRendered = false
        if (wboitEnabled && wboitPass != null && wboitPass.canUseSeparatei()) {
            val mrt = pool.acquireWboitMrt(ctx.roiWidth, ctx.roiHeight)
            if (mrt != null) {
                try {
                    wboitPass.clear(mrt.framebufferId, ctx.roiWidth, ctx.roiHeight)
                    wboitPass.begin()
                    particles3D.render(
                        outputFramebuffer = mrt.framebufferId,
                        width = ctx.roiWidth,
                        height = ctx.roiHeight,
                        instanceData = instanceData,
                        count = solver.count,
                        viewMatrix = viewMatrix,
                        projectionMatrix = projectionMatrix,
                        wboitMode = true,
                    )
                    wboitPass.end()
                    wboitPass.composite(
                        mrt.accumTextureId,
                        mrt.revealageTextureId,
                        out.framebufferId,
                        ctx.roiWidth,
                        ctx.roiHeight,
                        wboitQuad,
                    )
                    wboitRendered = true
                } finally {
                    pool.release(mrt)
                }
            }
        }
        if (!wboitRendered) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, out.framebufferId)
            GLES20.glViewport(0, 0, ctx.roiWidth, ctx.roiHeight)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            particles3D.render(
                outputFramebuffer = out.framebufferId,
                width = ctx.roiWidth,
                height = ctx.roiHeight,
                instanceData = instanceData,
                count = solver.count,
                viewMatrix = viewMatrix,
                projectionMatrix = projectionMatrix,
                wboitMode = false,
            )
        }
        GLES20.glDisable(GLES20.GL_BLEND)
        adoptOutput(ctx, out)
        checkGl("particles3d")
        return true
    }

    internal fun execGlslSandbox(ctx: NodePassContext): Boolean {
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        if (quirks.disableGlslSandbox) {
            // Kill switch: never compile user GLSL; pass the input through.
            passThroughRender(ctx.currentTexture, out.framebufferId, ctx.roiWidth, ctx.roiHeight)
            adoptOutput(ctx, out)
            checkGl("glsl-sandbox-disabled")
            return true
        }
        val nodeId = ctx.pass.nodeId
        val entry = glslStateFor(nodeId)
        val node = ctx.graph.nodes[nodeId]
        val glslSource =
            (node?.inputs?.get(Stage3DAndSimSchemas.GLSL_SOURCE_INPUT) as? NodeInput.Literal)
                ?.value
                .orEmpty()
        if (glslSource != entry.lastSource) {
            entry.lastSource = glslSource
            entry.paramScratch.clear()
            glslAxisKeyCache.clear()
            if (glslSource.isBlank()) {
                if (entry.ownsKernel) releaseGlslKernel(entry.kernel)
                onGlslErrors(emptyList())
            } else {
                val compiled = entry.kernel.compile(glslSource)
                onGlslErrors(if (compiled) emptyList() else entry.kernel.lastErrors)
            }
        }
        if (glslSource.isBlank()) {
            passThroughRender(ctx.currentTexture, out.framebufferId, ctx.roiWidth, ctx.roiHeight)
            adoptOutput(ctx, out)
            checkGl("glsl-sandbox-blank")
            return true
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, out.framebufferId)
        GLES20.glViewport(0, 0, ctx.roiWidth, ctx.roiHeight)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ctx.currentTexture)
        val paramValues = entry.paramScratch
        for (p in entry.kernel.compiledParams) {
            val d = p.defaultValue

            fun dv(i: Int): Float = d.getOrElse(i) { 0f }
            val arity =
                when (p.glslType) {
                    "vec2" -> 2
                    "vec3" -> 3
                    "vec4" -> 4
                    else -> 1
                }
            val slot = acquireGlslParamSlot(entry, p.name, arity)
            slot[0] = ctx.param(ctx.pass.nodeId, p.name, dv(0))
            if (arity >= 2) slot[1] = ctx.paramY(ctx.pass.nodeId, p.name, dv(1))
            if (arity >= 3) slot[2] = ctx.param(ctx.pass.nodeId, glslAxisKeys(p.name).first, dv(2))
            if (arity >= 4) slot[3] = ctx.param(ctx.pass.nodeId, glslAxisKeys(p.name).second, dv(3))
        }
        entry.kernel.draw(
            timeSec = ctx.ptsUs / 1_000_000f,
            width = ctx.roiWidth,
            height = ctx.roiHeight,
            paramValues = paramValues,
            audioBass = ctx.audioBass,
            audioMid = ctx.audioMid,
            audioHigh = ctx.audioHigh,
            audioRms = ctx.audioRms,
        )
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        adoptOutput(ctx, out)
        checkGl("glsl-sandbox")
        return true
    }

    internal fun execPolygon(ctx: NodePassContext): Boolean {
        val node = ctx.graph.nodes[ctx.pass.nodeId]
        val target = DagParamResolver.resolveTargetPolygon(node, ctx.polygons)
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        // clear output then draw SDF
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, out.framebufferId)
        GLES20.glViewport(0, 0, ctx.roiWidth, ctx.roiHeight)
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val drewMask =
            if (target != null && ctx.currentTexture != 0) {
                val secondId = (node?.inputs?.get("booleanOtherPolygonId") as? NodeInput.Literal)?.value
                val second = secondId?.let { ctx.polygons[it] }
                val mode =
                    when (node?.modeId) {
                        "mask" -> 1
                        "stroke" -> 2
                        else -> 0
                    }
                val invert = ctx.param(ctx.pass.nodeId, "invert", 0f) >= 0.5f
                val feather = ctx.param(ctx.pass.nodeId, "feather", target.feather)
                val strokeWidth = ctx.param(ctx.pass.nodeId, "strokeWidth", 0.01f)
                polygonSdf.draw(
                    shape = target,
                    second = second,
                    width = ctx.roiWidth,
                    height = ctx.roiHeight,
                    outputFramebuffer = out.framebufferId,
                    sourceTexture = ctx.currentTexture,
                    mode = mode,
                    invert = invert,
                    featherOverride = feather,
                    strokeWidth = strokeWidth,
                    tileOffsetX = ctx.offsetX,
                    tileOffsetY = ctx.offsetY,
                    tileScaleX = if (ctx.scaleX > 0f) ctx.scaleX else 1f,
                    tileScaleY = if (ctx.scaleY > 0f) ctx.scaleY else 1f,
                )
            } else {
                false
            }
        if (!drewMask) {
            // Fail-open: never adopt a cleared (black) buffer when the SDF kernel or
            // the source texture is unavailable - pass the input through unchanged.
            passThrough.render(
                inputTexture = ctx.currentTexture,
                outputFramebuffer = out.framebufferId,
                width = ctx.roiWidth,
                height = ctx.roiHeight,
                tileOffsetX = 0f,
                tileOffsetY = 0f,
                tileScaleX = 1f,
                tileScaleY = 1f,
            )
        }
        adoptOutput(ctx, out)
        checkGl("polygon")
        return true
    }

    internal fun execFollowPath(ctx: NodePassContext): Boolean {
        val node = ctx.graph.nodes[ctx.pass.nodeId]
        val target = DagParamResolver.resolveTargetPolygon(node, ctx.polygons)
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        val mode = node?.modeId ?: "transform"
        if (target != null && mode == "curve_deform") {
            val points = PolygonEvaluator.flatten(target)
            val table = PolygonEvaluator.toArcLengthTable(points)
            val strength = ctx.param(ctx.pass.nodeId, "deformStrength", 1f)
            val version = CurveDeformKernel.computePolygonVersion(target)
            curveDeform.render(
                table = table,
                polygonVersion = version,
                deformStrength = strength,
                width = ctx.roiWidth,
                height = ctx.roiHeight,
                sourceTextureId = ctx.currentTexture,
                outputFramebuffer = out.framebufferId,
                tileOffsetX = ctx.offsetX,
                tileOffsetY = ctx.offsetY,
                tileScaleX = if (ctx.scaleX > 0f) ctx.scaleX else 1f,
                tileScaleY = if (ctx.scaleY > 0f) ctx.scaleY else 1f,
            )
        } else if (target != null) {
            // Transform mode: evaluate FollowPathEvaluator (per spec) then pass through.
            val points = PolygonEvaluator.flatten(target)
            val table = PolygonEvaluator.toArcLengthTable(points)
            val progress = ctx.param(ctx.pass.nodeId, "progress", 0f)
            val orient = ctx.param(ctx.pass.nodeId, "orientToPath", 0f) >= 0.5f
            val rotOffset = ctx.param(ctx.pass.nodeId, "rotationOffset", 0f)
            val loopMode = ctx.param(ctx.pass.nodeId, "loopMode", 0f).toInt()
            val fp =
                FollowPathEvaluator.evaluate(
                    table = table,
                    progress = progress,
                    orientToPath = orient,
                    rotationOffsetDegrees = rotOffset,
                    loopMode = loopMode,
                )
            if (!kernelInit.isFailed("clipTransform")) {
                val pathTransform =
                    ResolvedClipTransform(
                        posX = fp.x - 0.5f,
                        posY = 0.5f - fp.y,
                        rotationZDeg = fp.rotationDegrees,
                    )
                clipTransformKernel.draw(
                    sourceTexture = ctx.currentTexture,
                    outputFramebuffer = out.framebufferId,
                    width = ctx.roiWidth,
                    height = ctx.roiHeight,
                    uvMatrix =
                        ClipTransformMath.buildUvMatrix(
                            pathTransform,
                            aspectRatio = ctx.viewportWidth.toFloat() / ctx.viewportHeight.toFloat().coerceAtLeast(1f),
                            tileOffsetX = ctx.offsetX,
                            tileOffsetY = ctx.offsetY,
                            tileScaleX = if (ctx.scaleX > 0f) ctx.scaleX else 1f,
                            tileScaleY = if (ctx.scaleY > 0f) ctx.scaleY else 1f,
                        ),
                    opacity = 1f,
                    edgeMode = TransformEdgeMode.TRANSPARENT.ordinal,
                )
            } else {
                passThrough.render(
                    inputTexture = ctx.currentTexture,
                    outputFramebuffer = out.framebufferId,
                    width = ctx.roiWidth,
                    height = ctx.roiHeight,
                    tileOffsetX = 0f,
                    tileOffsetY = 0f,
                    tileScaleX = 1f,
                    tileScaleY = 1f,
                )
            }
        } else {
            passThrough.render(
                inputTexture = ctx.currentTexture,
                outputFramebuffer = out.framebufferId,
                width = ctx.roiWidth,
                height = ctx.roiHeight,
                tileOffsetX = 0f,
                tileOffsetY = 0f,
                tileScaleX = 1f,
                tileScaleY = 1f,
            )
        }
        adoptOutput(ctx, out)
        checkGl("follow-path")
        return true
    }

    /**
     * Deterministic per-node particle solver: rebuilt on config/export-toggle change,
     * then always advanced through the canonical fixed-step [Particles3DSolver.seekTo].
     */
    internal fun particles3DSolverFor(
        nodeId: String,
        config: Particles3DConfig,
        timeSeconds: Float,
        export: Boolean,
    ): Particles3DSolver {
        val existing = particles3DEntries[nodeId]
        if (existing == null || existing.config != config || existing.export != export) {
            val solver = Particles3DSolver(config, profile.tier, export)
            if (timeSeconds > 0f) {
                solver.seekTo(timeSeconds, Particles3DSolver.MAX_SEEK_SUBSTEPS)
            }
            particles3DEntries[nodeId] = Particles3DEntry(config, solver, solver.timeSeconds, export)
            return solver
        }
        existing.solver.seekTo(timeSeconds, Particles3DSolver.MAX_SEEK_SUBSTEPS)
        existing.lastTimeSeconds = existing.solver.timeSeconds
        return existing.solver
    }

    internal fun acquireParticlePositionsScratch(particleCount: Int): FloatArray {
        val needed = particleCount.coerceAtLeast(0) * 3
        if (particlePositionsScratch.size < needed) {
            particlePositionsScratch = FloatArray(needed)
        }
        return particlePositionsScratch
    }

    internal fun acquireParticleInstanceScratch(particleCount: Int): FloatArray {
        val needed = particleCount.coerceAtLeast(0) * Particles3DKernel.INSTANCE_FLOATS
        if (particleInstanceScratch.size < needed) {
            particleInstanceScratch = FloatArray(needed)
        }
        return particleInstanceScratch
    }

    internal fun acquireGlslParamSlot(
        name: String,
        arity: Int,
    ): FloatArray {
        val existing = glslParamScratch[name]
        if (existing != null && existing.size == arity) return existing
        val created = FloatArray(arity)
        glslParamScratch[name] = created
        return created
    }

    private fun acquireGlslParamSlot(
        entry: GlslNodeState,
        name: String,
        arity: Int,
    ): FloatArray {
        val existing = entry.paramScratch[name]
        if (existing != null && existing.size == arity) return existing
        val created = FloatArray(arity)
        entry.paramScratch[name] = created
        return created
    }

    /**
     * Per-node GLSL state: the first live node reuses the injected kernel, every
     * additional distinct node owns its own program so 2+ sandbox nodes never
     * recompile each other's shader every frame.
     */
    internal fun glslStateFor(nodeId: String): GlslNodeState {
        glslNodeCache[nodeId]?.let { return it }
        val reuseInjected = glslNodeCache.isEmpty()
        val state =
            GlslNodeState(
                kernel = if (reuseInjected) liveGlsl else LiveGlslSandboxKernel(),
                ownsKernel = !reuseInjected,
                lastSource = null,
                paramScratch = LinkedHashMap(),
            )
        glslNodeCache[nodeId] = state
        return state
    }

    internal fun glslAxisKeys(name: String): Pair<String, String> =
        glslAxisKeyCache.getOrPut(name) { Pair("$name.z", "$name.w") }

    internal fun close() {
        alphaOverPassInstance?.release()
        alphaOverPassInstance = null
        releaseGlslNodeCache()
        releaseScratchCaches()
    }

    internal fun trimCaches() {
        releaseGlslNodeCache()
        releaseScratchCaches()
    }

    private fun releaseGlslNodeCache() {
        glslNodeCache.values.forEach { entry ->
            if (entry.ownsKernel) entry.kernel.release()
        }
        glslNodeCache.clear()
    }

    private fun releaseScratchCaches() {
        particlePositionsScratch = FloatArray(0)
        particleInstanceScratch = FloatArray(0)
        glslParamScratch.clear()
        glslAxisKeyCache.clear()
        particles3DEntries.clear()
    }

    companion object {
        internal const val PARTICLE_POINT_SIZE = 0.02f
        internal const val MAX_GLSL_NODE_CACHE = 8
    }
}

/**
 * Applies one Stage3D pass's camera state in dependency order: orbit/FOV, then
 * model-load framing (frameBounds resets dolly to 0f), then the user dolly
 * offset, then clip planes. Pure-JVM so the ordering contract is unit-testable
 * without a GL context.
 */
internal fun applyStage3DCameraParams(
    camera: Camera3DController,
    fov: Float,
    yaw: Float,
    pitch: Float,
    dolly: Float,
    resolveClipPlanes: (defaultNear: Float, defaultFar: Float) -> Pair<Float, Float>,
    onEnsureModelLoaded: () -> Unit,
) {
    camera.setFov(fov).setOrbit(yaw, pitch)
    onEnsureModelLoaded()
    camera.dollyTo(dolly)
    val (nearPlane, farPlane) = resolveClipPlanes(camera.state.near, camera.state.far)
    if (nearPlane.isFinite() && farPlane.isFinite() && nearPlane > 0f && farPlane > nearPlane) {
        camera.setClipPlanes(nearPlane, farPlane)
    }
}
