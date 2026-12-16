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
import com.kinetix3d.model.KinetixPluginRegistry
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
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class DagRenderExecutor(
    private val pool: ReferenceCountedFboPool,
    private val source: SourceTexture,
    private val overlaySource: SourceTexture? = null,
    private val eglCore: EglCore? = null,
    private val profile: DeviceCapabilityProfile = DeviceCapabilityProfile.tier2Default(),
    private val quirks: GpuCodecQuirks = GpuCodecQuirks(),
    private val onGlslErrors: (List<GlslError>) -> Unit = {},
    private val injectedStage3dEngine: Stage3DEngine? = null,
    private val pluginRegistry: KinetixPluginRegistry = KinetixPluginRegistry.default,
    private val extraPassHandlers: Map<String, NodePassHandler> = emptyMap(),
) : AutoCloseable {
    private val passThrough = PassThroughKernel()
    private val externalPassThrough = ExternalPassThroughKernel()
    private val warp = WarpKernel()
    private val glitch = GlitchKernel()
    private val composite = CompositeKernel()
    private val polygonSdf = PolygonSdfKernel()
    private val curveDeform = CurveDeformKernel()
    private val clipTransformKernel = ClipTransformKernel()

    // ---- Phase 5B kernels ----
    private val blurAndGlow = BlurAndGlowKernels()
    private val distortAndStyle = DistortAndStyleKernels()
    private val colorAndTime = ColorAndTimeKernels()
    private val particles2D = Particles2DKernel(profile = profile)
    private val text2D = Text2DKernel(profile = profile)
    val onionSkinPass = OnionSkinPass()
    val loupeOverlayPass = LoupeOverlayPass()
    private val phase4Quad = FullscreenQuadEs3()

    // ---- Phase 6 integration: Filament 3D stage, 3D particles, live GLSL ----
    private val stage3dEngine: Stage3DEngine? =
        injectedStage3dEngine ?: eglCore?.let { Stage3DEngine(it, profile, quirks) }
    private val ownsStage3dEngine: Boolean = injectedStage3dEngine == null
    private val particles3D = Particles3DKernel()
    private val liveGlsl = LiveGlslSandboxKernel()
    private val wboitPass: WboitPass? = eglCore?.let { WboitPass(it, profile) }
    private val wboitQuad = CompositeQuad()

    private val kernelInit = OptionalKernelInitTracker()

    /** Set from any thread by [requestTrimCaches]; consumed on the GL thread by [drainPendingTrim]. */
    private val pendingTrim = AtomicBoolean(false)

    init {
        synchronized(trimTargetsLock) {
            trimTargets.removeAll { it.get() == null }
            trimTargets.add(WeakReference(this))
        }
    }

    /** Single reusable pass context: updated per tile/pass, never reallocated. */
    private val passContext =
        NodePassContext().apply {
            pluginRegistry = this@DagRenderExecutor.pluginRegistry
        }

    private val fxHandlers =
        DagFxPassHandlers(
            pool = pool,
            kernelInit = kernelInit,
            blurAndGlow = blurAndGlow,
            distortAndStyle = distortAndStyle,
            colorAndTime = colorAndTime,
            warp = warp,
            glitch = glitch,
            adoptOutput = { ctx, out -> adoptOutput(ctx, out) },
            skip = { ctx -> skip(ctx) },
            checkGl = { stage -> checkGl(stage) },
        )

    private val sceneHandlers =
        DagScenePassHandlers(
            pool = pool,
            kernelInit = kernelInit,
            polygonSdf = polygonSdf,
            curveDeform = curveDeform,
            clipTransformKernel = clipTransformKernel,
            passThrough = passThrough,
            stage3dEngine = stage3dEngine,
            particles2D = particles2D,
            text2D = text2D,
            particles3D = particles3D,
            liveGlsl = liveGlsl,
            wboitPass = wboitPass,
            wboitQuad = wboitQuad,
            profile = profile,
            quirks = quirks,
            onGlslErrors = onGlslErrors,
            adoptOutput = { ctx, out -> adoptOutput(ctx, out) },
            skip = { ctx -> skip(ctx) },
            checkGl = { stage -> checkGl(stage) },
        )

    /**
     * Immutable schema dispatch table built once. Every schema the planner can emit is
     * registered; unknown IDs are no-ops. [extraPassHandlers] is merged exactly once at
     * init so dispatch stays allocation-free per frame.
     */
    private val nodePassRegistry: NodePassRegistry =
        NodePassRegistry(
            mapOf(
                NodePassSchemaIds.GROUP_INPUT to NodePassHandler { ctx -> execGroupInput(ctx) },
                NodePassSchemaIds.GROUP_OUTPUT to NodePassHandler { ctx -> execGroupOutput(ctx) },
                NodePassSchemaIds.COLOR_SUITE to NodePassHandler { ctx -> fxHandlers.execColorSuite(ctx) },
                NodePassSchemaIds.TILES to NodePassHandler { ctx -> fxHandlers.execTiles(ctx) },
                NodePassSchemaIds.BLUR to NodePassHandler { ctx -> fxHandlers.execBlur(ctx) },
                NodePassSchemaIds.GLOW to NodePassHandler { ctx -> fxHandlers.execGlow(ctx) },
                NodePassSchemaIds.WARP to NodePassHandler { ctx -> fxHandlers.execWarp(ctx) },
                NodePassSchemaIds.GLITCH to NodePassHandler { ctx -> fxHandlers.execGlitch(ctx) },
                NodePassSchemaIds.VECTORIFY to NodePassHandler { ctx -> fxHandlers.execVectorify(ctx) },
                NodePassSchemaIds.KEYER to NodePassHandler { ctx -> fxHandlers.execKeyer(ctx) },
                NodePassSchemaIds.OSCILLATE to NodePassHandler { ctx -> fxHandlers.execOscillate(ctx) },
                NodePassSchemaIds.OPTICS to NodePassHandler { ctx -> fxHandlers.execOptics(ctx) },
                NodePassSchemaIds.LAYER_STYLE to NodePassHandler { ctx -> fxHandlers.execLayerStyle(ctx) },
                NodePassSchemaIds.CORNER_PIN to NodePassHandler { ctx -> fxHandlers.execCornerPin(ctx) },
                NodePassSchemaIds.COPY_BACKGROUND to NodePassHandler { ctx -> fxHandlers.execCopyBackground(ctx) },
                NodePassSchemaIds.TIME_FX to NodePassHandler { ctx -> fxHandlers.execTimeFx(ctx) },
                NodePassSchemaIds.PARTICLES2D to NodePassHandler { ctx -> sceneHandlers.execParticles2D(ctx) },
                NodePassSchemaIds.TEXT2D to NodePassHandler { ctx -> sceneHandlers.execText2D(ctx) },
                NodePassSchemaIds.STAGE3D to NodePassHandler { ctx -> sceneHandlers.execStage3D(ctx) },
                NodePassSchemaIds.PARTICLES3D to NodePassHandler { ctx -> sceneHandlers.execParticles3D(ctx) },
                NodePassSchemaIds.GLSL_SANDBOX to NodePassHandler { ctx -> sceneHandlers.execGlslSandbox(ctx) },
                NodePassSchemaIds.COMPOSITE to NodePassHandler { ctx -> execComposite(ctx) },
                NodePassSchemaIds.POLYGON to NodePassHandler { ctx -> sceneHandlers.execPolygon(ctx) },
                NodePassSchemaIds.FOLLOW_PATH to NodePassHandler { ctx -> sceneHandlers.execFollowPath(ctx) },
            ),
        ).withHandlers(extraPassHandlers)

    /** Every schema ID this executor can dispatch (built-ins plus plugin handlers). */
    internal fun registeredSchemaIds(): Set<String> = nodePassRegistry.schemaIds

    /**
     * Read-only snapshot of optional FX kernels whose shader/program init failed.
     * A failure here never aborts core initialization: [render] bypasses the
     * matching passes and keeps the required input/pass-through output intact.
     */
    val failedKernels: Set<String> get() = kernelInit.failedKernels

    /**
     * Runs one optional kernel initializer in isolation. Returns the kernel's
     * result (false when it throws) and records the name on failure.
     */
    internal fun initOptional(
        name: String,
        block: () -> Boolean,
    ): Boolean {
        val ok = kernelInit.initOptional(name, block)
        if (!ok) Log.e(TAG, "optional kernel init failed: $name")
        return ok
    }

    fun initialize(): Boolean {
        val required =
            source.initialize() &&
                (overlaySource?.initialize() ?: true) &&
                passThrough.initialize() &&
                externalPassThrough.initialize()
        if (!required) return false
        initOptional("warp") { warp.initialize() }
        initOptional("glitch") { glitch.initialize() }
        initOptional("composite") { composite.initialize() }
        // ---- Phase 5B ----
        initOptional("blurAndGlow") { blurAndGlow.initialize() }
        initOptional("distortAndStyle") { distortAndStyle.initialize() }
        initOptional("colorAndTime") { colorAndTime.initialize() }
        initOptional("particles2D") { particles2D.initialize() }
        initOptional("text2D") { text2D.initialize() }
        initOptional("particles3D") { particles3D.initialize() }
        initOptional("wboitQuad") { initWboitQuad() }
        initOptional("abQuad") { initAbQuad() }
        initOptional("clipTransform") { clipTransformKernel.initialize() }
        return true
    }

    fun render(
        plan: RenderPlan,
        graph: NodeGraph,
        windowWidth: Int,
        windowHeight: Int,
        ptsUs: Long,
        playing: Boolean = false,
        overlayPtsUs: Long = ptsUs,
        targetFboId: Int = 0,
        polygons: Map<String, PolygonShape> = emptyMap(),
        overrides: TransientOverrideMap = TransientOverrideMap.EMPTY,
        // ---- Phase 5B backward-compatible defaulted parameters ----
        underlyingCompositeTextureId: Int = 0,
        compareNodeId: String? = null,
        splitFraction: Float = 1f,
        profile: DeviceCapabilityProfile = DeviceCapabilityProfile.tier2Default(),
        export: Boolean = false,
        clipTransform: TransformBlock = TransformBlock(),
        activeClipId: String = "",
        clipLocalPtsUs: Long = ptsUs,
        overlayClipTransform: TransformBlock = TransformBlock(),
        overlayClipId: String = "",
        overlayClipLocalPtsUs: Long = overlayPtsUs,
        transparentBackground: Boolean = false,
        audioBass: Float = 0f,
        audioMid: Float = 0f,
        audioHigh: Float = 0f,
        audioRms: Float = 0f,
    ): Boolean {
        // GL-thread drain: trimCaches() releases GL/Filament resources and must never
        // run on the main thread that requests it via requestTrimCaches().
        drainPendingTrim()
        source.setPlaying(playing)
        source.update(ptsUs)
        overlaySource?.setPlaying(playing)
        overlaySource?.update(overlayPtsUs)
        val viewportWidth =
            plan.tiles
                .maxOf { it.output.right }
                .toInt()
                .coerceAtLeast(1)
        val viewportHeight =
            plan.tiles
                .maxOf { it.output.bottom }
                .toInt()
                .coerceAtLeast(1)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, targetFboId)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glViewport(0, 0, windowWidth, windowHeight)
        GLES20.glClearColor(0f, 0f, 0f, if (transparentBackground) 0f else 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        // A/B split capture target (never FBO 0)
        val abCompare = compareNodeId
        var compareKeep: ReferenceCountedFboPool.Handle? = null
        // Phase 5B hardening: compareKeep is ALWAYS released exactly once in finally,
        // even on early pool.acquire(...) == null / early-return paths (no leak, no double-release).
        try {
            val ctx = passContext
            var tileIndex = -1
            val completed =
                runTilesGuarded(
                    tiles = plan.tiles,
                    ctx = ctx,
                    releaseHandle = { pool.release(it) },
                ) { tile ->
                    tileIndex++
                    bindTile(
                        ctx = ctx,
                        plan = plan,
                        graph = graph,
                        tile = tile,
                        viewportWidth = viewportWidth,
                        viewportHeight = viewportHeight,
                        windowWidth = windowWidth,
                        windowHeight = windowHeight,
                        ptsUs = ptsUs,
                        overlayPtsUs = overlayPtsUs,
                        targetFboId = targetFboId,
                        underlyingCompositeTextureId = underlyingCompositeTextureId,
                        polygons = polygons,
                        overrides = overrides,
                        clipTransform = clipTransform,
                        activeClipId = activeClipId,
                        clipLocalPtsUs = clipLocalPtsUs,
                        overlayClipTransform = overlayClipTransform,
                        overlayClipId = overlayClipId,
                        overlayClipLocalPtsUs = overlayClipLocalPtsUs,
                        profile = profile,
                        export = export,
                        audioBass = audioBass,
                        audioMid = audioMid,
                        audioHigh = audioHigh,
                        audioRms = audioRms,
                    )
                    for (pass in plan.passes) {
                        ctx.pass = pass
                        ctx.skipped = false
                        if (!nodePassRegistry.execute(ctx)) return@runTilesGuarded false
                        // A/B split: capture compareNodeId output into a stable FBO (not released per-pass)
                        if (!ctx.skipped && !export && abCompare != null &&
                            pass.nodeId == abCompare && ctx.currentTexture != 0
                        ) {
                            val keep =
                                compareKeep
                                    ?: pool.acquire(viewportWidth, viewportHeight)?.also { acquired ->
                                        compareKeep = acquired
                                        // Clear once per acquisition: tiles then fill their own sub-rect.
                                        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, acquired.framebufferId)
                                        GLES20.glClearColor(0f, 0f, 0f, if (transparentBackground) 0f else 1f)
                                        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                                        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                                    }
                            keep?.let { captureAbTile(ctx, it, tileIndex) }
                        }
                    }
                    true
                }
            if (!completed) return false

            // ---- Phase 5B A/B split blit (scissor split into targetFboId; never FBO 0) ----
            if (!export && abCompare != null) {
                val keep = compareKeep
                if (keep != null) {
                    blitAbSplit(
                        targetFboId = targetFboId,
                        compareTextureId = keep.textureId,
                        viewportWidth = viewportWidth,
                        viewportHeight = viewportHeight,
                        windowWidth = windowWidth,
                        windowHeight = windowHeight,
                        splitFraction = splitFraction.coerceIn(0f, 1f),
                    )
                }
            }
            return true
        } finally {
            // single release point; removes duplicate manual pool.release(keep)
            compareKeep?.let { pool.release(it) }
            compareKeep = null
        }
    }

    /** Binds per-render + per-tile fields on the reusable context. */
    private fun bindTile(
        ctx: NodePassContext,
        plan: RenderPlan,
        graph: NodeGraph,
        tile: TilePlan,
        viewportWidth: Int,
        viewportHeight: Int,
        windowWidth: Int,
        windowHeight: Int,
        ptsUs: Long,
        overlayPtsUs: Long,
        targetFboId: Int,
        underlyingCompositeTextureId: Int,
        polygons: Map<String, PolygonShape>,
        overrides: TransientOverrideMap,
        clipTransform: TransformBlock,
        activeClipId: String,
        clipLocalPtsUs: Long = ptsUs,
        overlayClipTransform: TransformBlock = TransformBlock(),
        overlayClipId: String = "",
        overlayClipLocalPtsUs: Long = overlayPtsUs,
        profile: DeviceCapabilityProfile,
        export: Boolean,
        audioBass: Float = 0f,
        audioMid: Float = 0f,
        audioHigh: Float = 0f,
        audioRms: Float = 0f,
    ) {
        val roi = tile.requiredRoI
        val roiWidth = roi.width.toInt().coerceAtLeast(1)
        val roiHeight = roi.height.toInt().coerceAtLeast(1)
        ctx.plan = plan
        ctx.graph = graph
        ctx.tile = tile
        ctx.roiWidth = roiWidth
        ctx.roiHeight = roiHeight
        ctx.offsetX = roi.left / viewportWidth
        ctx.offsetY = roi.top / viewportHeight
        ctx.scaleX = roiWidth.toFloat() / viewportWidth
        ctx.scaleY = roiHeight.toFloat() / viewportHeight
        ctx.viewportWidth = viewportWidth
        ctx.viewportHeight = viewportHeight
        ctx.windowWidth = windowWidth
        ctx.windowHeight = windowHeight
        ctx.ptsUs = ptsUs
        ctx.overlayPtsUs = overlayPtsUs
        ctx.targetFboId = targetFboId
        ctx.underlyingCompositeTextureId = underlyingCompositeTextureId
        ctx.polygons = polygons
        ctx.overrides = overrides
        ctx.clipTransform = clipTransform
        ctx.activeClipId = activeClipId
        ctx.clipLocalPtsUs = clipLocalPtsUs
        ctx.overlayClipTransform = overlayClipTransform
        ctx.overlayClipId = overlayClipId
        ctx.overlayClipLocalPtsUs = overlayClipLocalPtsUs
        ctx.profile = profile
        ctx.export = export
        ctx.audioBass = audioBass
        ctx.audioMid = audioMid
        ctx.audioHigh = audioHigh
        ctx.audioRms = audioRms
        ctx.currentFramebuffer = 0
        ctx.currentTexture = source.textureId
        ctx.currentHandle = null
    }

    /** Releases a previous pass output (if any) and adopts [out]. */
    private fun adoptOutput(
        ctx: NodePassContext,
        out: ReferenceCountedFboPool.Handle,
    ) {
        ctx.currentHandle?.let { pool.release(it) }
        ctx.currentHandle = out
        ctx.currentFramebuffer = out.framebufferId
        ctx.currentTexture = out.textureId
    }

    /** Marks a pass skipped (failed optional kernel) while keeping the frame alive. */
    private fun skip(ctx: NodePassContext): Boolean {
        ctx.skipped = true
        return true
    }

    // ---- Handlers ---------------------------------------------------------

    private fun execGroupInput(ctx: NodePassContext): Boolean {
        if (ctx.pass.nodeId == OVERLAY_INPUT_ID) return true
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        val sourceReady = !source.isExternal || source.isFrameReady
        // TASK-008A §1: Fit/Contain scaling so a source whose aspect differs
        // from the composition viewport renders UNSTRETCHED (black
        // pillarbox/letterbox outside [0,1]^2). Multi-tile-safe: the source
        // is first sampled UNCROPPED into [out], then the fit UV matrix is
        // applied per tile (tile coords folded into buildUvMatrix), so a
        // tiled frame is never double-cropped. Unknown source dims (0)
        // yield (1f, 1f) and take the legacy single-pass path unchanged.
        val (fitScaleX, fitScaleY) =
            AspectFitMath.computeAspectFitScale(
                srcW = source.sourceWidth,
                srcH = source.sourceHeight,
                compW = ctx.viewportWidth,
                compH = ctx.viewportHeight,
            )
        val needsAspectFit =
            sourceReady &&
                (abs(fitScaleX - 1f) > 0.005f || abs(fitScaleY - 1f) > 0.005f) &&
                !kernelInit.isFailed("clipTransform")
        if (!sourceReady) {
            // never sample an unlatched OES texture: clear output FBO to opaque black
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, out.framebufferId)
            GLES20.glViewport(0, 0, ctx.roiWidth, ctx.roiHeight)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            adoptOutput(ctx, out)
            checkGl("group-input-not-ready")
            return true
        }
        if (needsAspectFit) {
            // 1) Sample the FULL uncropped source into `out`.
            if (source.isExternal) {
                externalPassThrough.render(
                    inputTexture = source.textureId,
                    outputFramebuffer = out.framebufferId,
                    width = ctx.roiWidth,
                    height = ctx.roiHeight,
                    tileOffsetX = 0f,
                    tileOffsetY = 0f,
                    tileScaleX = 1f,
                    tileScaleY = 1f,
                    textureMatrix = source.textureMatrix(),
                    hdrMode = source.hdrMode,
                )
            } else {
                passThrough.render(
                    inputTexture = source.textureId,
                    outputFramebuffer = out.framebufferId,
                    width = ctx.roiWidth,
                    height = ctx.roiHeight,
                    tileOffsetX = 0f,
                    tileOffsetY = 0f,
                    tileScaleX = 1f,
                    tileScaleY = 1f,
                )
            }
            // 2) Fit pass into a second FBO; on pool exhaustion drop `out`.
            val fitted =
                pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: run {
                    pool.release(out)
                    return false
                }
            // 3) Fit/Contain UV matrix with this tile's coordinates folded in.
            val uvMatrix =
                ClipTransformMath.buildUvMatrix(
                    ResolvedClipTransform(scaleX = fitScaleX, scaleY = fitScaleY),
                    aspectRatio =
                        ctx.viewportWidth.toFloat() / ctx.viewportHeight.toFloat().coerceAtLeast(1f),
                    tileOffsetX = ctx.offsetX,
                    tileOffsetY = ctx.offsetY,
                    tileScaleX = if (ctx.scaleX > 0f) ctx.scaleX else 1f,
                    tileScaleY = if (ctx.scaleY > 0f) ctx.scaleY else 1f,
                )
            clipTransformKernel.draw(
                sourceTexture = out.textureId,
                outputFramebuffer = fitted.framebufferId,
                width = ctx.roiWidth,
                height = ctx.roiHeight,
                uvMatrix = uvMatrix,
                opacity = 1f,
                edgeMode = TransformEdgeMode.TRANSPARENT.ordinal,
            )
            // 4) Release the uncropped intermediate and adopt the fitted frame.
            pool.release(out)
            adoptOutput(ctx, fitted)
            checkGl("group-input")
            return true
        }
        if (source.isExternal) {
            externalPassThrough.render(
                inputTexture = source.textureId,
                outputFramebuffer = out.framebufferId,
                width = ctx.roiWidth,
                height = ctx.roiHeight,
                tileOffsetX = ctx.offsetX,
                tileOffsetY = ctx.offsetY,
                tileScaleX = ctx.scaleX,
                tileScaleY = ctx.scaleY,
                textureMatrix = source.textureMatrix(),
                hdrMode = source.hdrMode,
            )
        } else {
            passThrough.render(
                inputTexture = source.textureId,
                outputFramebuffer = out.framebufferId,
                width = ctx.roiWidth,
                height = ctx.roiHeight,
                tileOffsetX = ctx.offsetX,
                tileOffsetY = ctx.offsetY,
                tileScaleX = ctx.scaleX,
                tileScaleY = ctx.scaleY,
            )
        }
        adoptOutput(ctx, out)
        checkGl("group-input")
        return true
    }

    private fun execGroupOutput(ctx: NodePassContext): Boolean {
        if (ctx.currentFramebuffer != 0) {
            val resolved =
                ClipTransformMath.resolveTransform(
                    ctx.clipTransform,
                    ctx.overrides,
                    ctx.activeClipId,
                    ctx.clipLocalPtsUs,
                )
            if (!ClipTransformMath.isIdentity(resolved) && !kernelInit.isFailed("clipTransform")) {
                val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
                clipTransformKernel.draw(
                    ctx.currentTexture,
                    out.framebufferId,
                    ctx.roiWidth,
                    ctx.roiHeight,
                    ClipTransformMath.buildUvMatrix(
                        resolved,
                        aspectRatio = ctx.viewportWidth.toFloat() / ctx.viewportHeight.toFloat().coerceAtLeast(1f),
                        tileOffsetX = ctx.offsetX,
                        tileOffsetY = ctx.offsetY,
                        tileScaleX = if (ctx.scaleX > 0f) ctx.scaleX else 1f,
                        tileScaleY = if (ctx.scaleY > 0f) ctx.scaleY else 1f,
                    ),
                    opacity = resolved.opacity,
                    edgeMode = resolved.edgeMode,
                )
                adoptOutput(ctx, out)
                checkGl("clip-transform")
            }
            blitToWindow(
                framebuffer = ctx.currentFramebuffer,
                tile = ctx.tile,
                viewportWidth = ctx.viewportWidth,
                viewportHeight = ctx.viewportHeight,
                windowWidth = ctx.windowWidth,
                windowHeight = ctx.windowHeight,
                targetFboId = ctx.targetFboId,
            )
            checkGl("group-output")
        }
        return true
    }

    private fun execComposite(ctx: NodePassContext): Boolean {
        if (kernelInit.isFailed("composite")) return skip(ctx)
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        // Never sample an unlatched external OES overlay: pass the base through.
        val overlay = overlaySource?.takeIf { !it.isExternal || it.isFrameReady }
        if (overlay == null) {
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
        } else {
            val resolvedOverlay =
                ClipTransformMath.resolveTransform(
                    ctx.overlayClipTransform,
                    ctx.overrides,
                    ctx.overlayClipId,
                    ctx.overlayClipLocalPtsUs,
                )
            val nodeOpacity = ctx.param(ctx.pass.nodeId, "opacity", 1f).coerceIn(0f, 1f)
            val blendMode = ctx.param(ctx.pass.nodeId, "blendMode", 0f).toInt()
            if (!ClipTransformMath.isIdentity(resolvedOverlay) && !kernelInit.isFailed("clipTransform")) {
                var rawOverlayFbo: ReferenceCountedFboPool.Handle? = null
                var transformedOverlayFbo: ReferenceCountedFboPool.Handle? = null
                try {
                    val overlay2dTex: Int
                    if (overlay.isExternal) {
                        rawOverlayFbo =
                            pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: run {
                                pool.release(out)
                                return false
                            }
                        externalPassThrough.render(
                            inputTexture = overlay.textureId,
                            outputFramebuffer = rawOverlayFbo!!.framebufferId,
                            width = ctx.roiWidth,
                            height = ctx.roiHeight,
                            tileOffsetX = 0f,
                            tileOffsetY = 0f,
                            tileScaleX = 1f,
                            tileScaleY = 1f,
                            textureMatrix = overlay.textureMatrix(),
                            hdrMode = overlay.hdrMode,
                        )
                        overlay2dTex = rawOverlayFbo!!.textureId
                    } else {
                        overlay2dTex = overlay.textureId
                    }
                    transformedOverlayFbo =
                        pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: run {
                            pool.release(out)
                            return false
                        }
                    clipTransformKernel.draw(
                        sourceTexture = overlay2dTex,
                        outputFramebuffer = transformedOverlayFbo!!.framebufferId,
                        width = ctx.roiWidth,
                        height = ctx.roiHeight,
                        uvMatrix =
                            ClipTransformMath.buildUvMatrix(
                                resolvedOverlay,
                                aspectRatio =
                                    ctx.viewportWidth.toFloat() / ctx.viewportHeight.toFloat().coerceAtLeast(1f),
                                tileOffsetX = ctx.offsetX,
                                tileOffsetY = ctx.offsetY,
                                tileScaleX = if (ctx.scaleX > 0f) ctx.scaleX else 1f,
                                tileScaleY = if (ctx.scaleY > 0f) ctx.scaleY else 1f,
                                sourceIsFullFrame = true,
                            ),
                        opacity = resolvedOverlay.opacity,
                        edgeMode = resolvedOverlay.edgeMode,
                    )
                    rawOverlayFbo?.let(pool::release)
                    rawOverlayFbo = null
                    composite.render(
                        baseTexture = ctx.currentTexture,
                        overlayTexture = transformedOverlayFbo!!.textureId,
                        outputFramebuffer = out.framebufferId,
                        width = ctx.roiWidth,
                        height = ctx.roiHeight,
                        opacity = nodeOpacity,
                        overlayExternal = false,
                        overlayMatrix = null,
                        blendMode = blendMode,
                        overlayPremultiplied = true,
                    )
                } finally {
                    rawOverlayFbo?.let(pool::release)
                    transformedOverlayFbo?.let(pool::release)
                }
            } else {
                composite.render(
                    baseTexture = ctx.currentTexture,
                    overlayTexture = overlay.textureId,
                    outputFramebuffer = out.framebufferId,
                    width = ctx.roiWidth,
                    height = ctx.roiHeight,
                    opacity = nodeOpacity,
                    overlayExternal = overlay.isExternal,
                    overlayMatrix = overlay.textureMatrix(),
                    blendMode = blendMode,
                    overlayPremultiplied = false,
                    overlayHdrMode = overlay.hdrMode,
                )
            }
        }
        adoptOutput(ctx, out)
        checkGl("composite")
        return true
    }

    /**
     * Captures one tile's compare output into the stable [keep] FBO. The pass
     * output lives in a RoI-sized FBO, so only the tile's sub-rect is blitted at
     * its viewport position; multi-tile plans therefore compose instead of
     * overwriting the whole keep buffer with the last tile.
     */
    private fun captureAbTile(
        ctx: NodePassContext,
        keep: ReferenceCountedFboPool.Handle,
        tileIndex: Int,
    ) {
        val tile = ctx.tile
        if (ctx.currentFramebuffer != 0) {
            val roi = tile.requiredRoI
            val sourceX0 = (tile.output.left - roi.left).toInt().coerceAtLeast(0)
            val sourceY0 = (tile.output.top - roi.top).toInt().coerceAtLeast(0)
            val sourceX1 = (sourceX0 + tile.output.width.toInt()).coerceAtMost(roi.width.toInt())
            val sourceY1 = (sourceY0 + tile.output.height.toInt()).coerceAtMost(roi.height.toInt())
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, ctx.currentFramebuffer)
            GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, keep.framebufferId)
            GLES30.glBlitFramebuffer(
                sourceX0,
                sourceY0,
                sourceX1,
                sourceY1,
                tile.output.left.toInt(),
                tile.output.top.toInt(),
                tile.output.right.toInt(),
                tile.output.bottom.toInt(),
                GLES20.GL_COLOR_BUFFER_BIT,
                GLES20.GL_LINEAR,
            )
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, 0)
            GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, 0)
        } else if (tileIndex == 0) {
            // No adopted FBO (e.g. overlay input): currentTexture is already full-frame,
            // so draw it once with the quad directly - passThrough would clobber glViewport.
            val quad = abQuad ?: return
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, keep.framebufferId)
            GLES20.glViewport(0, 0, keep.width, keep.height)
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ctx.currentTexture)
            GLES20.glUseProgram(quad.programId)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(quad.programId, "uTexture"), 0)
            quad.draw()
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        }
    }

    /**
     * A/B split blit: left [splitFraction] keeps main output in [targetFboId];
     * right side scissor-blits compare output strictly inside the same
     * letterbox/pillarbox rect the main output uses. Never hardcodes FBO 0.
     */
    private fun blitAbSplit(
        targetFboId: Int,
        compareTextureId: Int,
        viewportWidth: Int,
        viewportHeight: Int,
        windowWidth: Int,
        windowHeight: Int,
        splitFraction: Float,
    ) {
        if (compareTextureId == 0 || windowWidth <= 0 || windowHeight <= 0) return
        val rect =
            computeAbSplitRect(viewportWidth, viewportHeight, windowWidth, windowHeight, splitFraction)
                ?: return
        val quad = abQuad ?: return
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, targetFboId)
        GLES20.glViewport(rect.viewportX, rect.viewportY, rect.viewportW, rect.viewportH)
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
        GLES20.glScissor(rect.scissorX, rect.scissorY, rect.scissorW, rect.scissorH)
        val p = quad.programId
        GLES20.glUseProgram(p)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, compareTextureId)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uTexture"), 0)
        quad.draw()
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    private var abQuad: FullscreenQuadEs3? = null

    private fun initAbQuad(): Boolean {
        val q = FullscreenQuadEs3()
        val ok = q.create(AB_FRAG)
        abQuad = q
        return ok
    }

    private fun initWboitQuad(): Boolean = wboitPass == null || wboitQuad.create()

    /** Destroy the Filament stage (callable before `eglCore.destroy()`; idempotent). */
    fun destroyStage3D() {
        stage3dEngine?.destroy()
    }

    private fun checkGl(stage: String) {
        val error = GLES20.glGetError()
        if (error != GLES20.GL_NO_ERROR) {
            Log.w(TAG, "$stage GL error 0x${Integer.toHexString(error)}")
        }
    }

    private fun blitToWindow(
        framebuffer: Int,
        tile: TilePlan,
        viewportWidth: Int,
        viewportHeight: Int,
        windowWidth: Int,
        windowHeight: Int,
        targetFboId: Int = 0,
    ) {
        // uniform aspect-preserving fit; letterbox/pillarbox centered with opaque black bars
        val fitRect = computeLetterboxViewport(viewportWidth, viewportHeight, windowWidth, windowHeight)
        val scale = fitRect.fit
        val padX = fitRect.padX
        val padY = fitRect.padY
        val dstX0 = (tile.output.left * scale + padX).toInt()
        val dstY0 = (tile.output.top * scale + padY).toInt()
        val dstX1 = (tile.output.right * scale + padX).toInt()
        val dstY1 = (tile.output.bottom * scale + padY).toInt()
        val roi = tile.requiredRoI
        val sourceX0 = (tile.output.left - roi.left).toInt().coerceAtLeast(0)
        val sourceY0 = (tile.output.top - roi.top).toInt().coerceAtLeast(0)
        val sourceX1 = (sourceX0 + tile.output.width.toInt()).coerceAtMost(roi.width.toInt())
        val sourceY1 = (sourceY0 + tile.output.height.toInt()).coerceAtMost(roi.height.toInt())
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glViewport(0, 0, windowWidth, windowHeight)
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, framebuffer)
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, targetFboId)
        // Per-tile clear removed: render() already cleared targetFboId once before the tile loop;
        // clearing here would wipe previously-blitted tiles on multi-tile 4K/Tier-3 plans while
        // the initial single clear keeps black letterbox/pillarbox bars intact.
        GLES30.glBlitFramebuffer(
            sourceX0,
            sourceY0,
            sourceX1,
            sourceY1,
            dstX0,
            dstY0,
            dstX1,
            dstY1,
            GLES20.GL_COLOR_BUFFER_BIT,
            GLES20.GL_LINEAR,
        )
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, 0)
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, 0)
    }

    override fun close() {
        // Unregister before releasing kernels: a partially failed close must never
        // leave a dangling trim target or a queued trim for a dead executor.
        unregisterTrimTarget()
        passThrough.release()
        externalPassThrough.release()
        warp.release()
        glitch.release()
        composite.release()
        polygonSdf.release()
        curveDeform.release()
        clipTransformKernel.release()
        onionSkinPass.release()
        loupeOverlayPass.release()
        phase4Quad.release()
        // ---- Phase 5B release EVERY new kernel ----
        blurAndGlow.release()
        distortAndStyle.release()
        colorAndTime.release()
        particles2D.release()
        text2D.release()
        // ---- Phase 6: 3D stage (Filament + GL), particles, live GLSL, WBOIT ----
        sceneHandlers.close()
        if (ownsStage3dEngine) stage3dEngine?.destroy()
        particles3D.release()
        liveGlsl.release()
        wboitQuad.release()
        abQuad?.release()
        abQuad = null
        overlaySource?.release()
        source.release()
    }

    /** Flush transient Phase 5B caches (TimeFX ring + datamosh + glyph atlas) and Phase 6 3D caches. */
    fun trimCaches() {
        colorAndTime.trimCaches()
        text2D.trimCaches()
        particles3D.trimCaches()
        sceneHandlers.trimCaches()
        stage3dEngine?.trimCaches()
    }

    /** Thread-safe trim request (main thread); GL work is deferred to the GL thread. */
    fun requestTrimCaches() {
        pendingTrim.set(true)
    }

    /** Runs a queued trim on the GL thread; returns true when a trim was pending. */
    internal fun drainPendingTrim(): Boolean {
        if (!pendingTrim.compareAndSet(true, false)) return false
        trimCaches()
        return true
    }

    private fun unregisterTrimTarget() {
        pendingTrim.set(false)
        synchronized(trimTargetsLock) {
            trimTargets.removeAll { it.get() == null || it.get() === this }
        }
    }

    companion object {
        private const val TAG = "KinetixDagExecutor"
        private const val AB_FRAG = """#version 300 es
precision mediump float;
in vec2 vUv;
out vec4 fragColor;
uniform sampler2D uTexture;
void main(){ fragColor = texture(uTexture, vUv); }
"""
        private const val OVERLAY_INPUT_ID = "overlay-input"

        private val trimTargetsLock = Any()
        private val trimTargets = ArrayList<WeakReference<DagRenderExecutor>>()

        /** Requests a GL-thread trim on every live executor; safe from the main thread. */
        fun requestTrimAll() {
            val live =
                synchronized(trimTargetsLock) {
                    trimTargets.removeAll { it.get() == null }
                    trimTargets.mapNotNull { it.get() }
                }
            live.forEach { it.requestTrimCaches() }
        }

        /** Live registered executors; prunes cleared weak references (unit tests). */
        internal fun registeredTrimTargetCount(): Int =
            synchronized(trimTargetsLock) {
                trimTargets.removeAll { it.get() == null }
                trimTargets.size
            }
    }
}

/** Centered letterbox/pillarbox destination rect with uniform aspect-preserving fit. */
data class LetterboxViewport(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val padX: Int,
    val padY: Int,
    val fit: Float,
)

/**
 * Compute a uniform aspect-preserving fit scale
 * `fit = minOf(windowWidth / viewportWidth, windowHeight / viewportHeight)`
 * with centered [LetterboxViewport.padX]/[LetterboxViewport.padY]; bars are opaque black.
 * Pure helper (no GL calls).
 */
fun computeLetterboxViewport(
    viewportWidth: Int,
    viewportHeight: Int,
    windowWidth: Int,
    windowHeight: Int,
): LetterboxViewport {
    val vw = viewportWidth.coerceAtLeast(1)
    val vh = viewportHeight.coerceAtLeast(1)
    val ww = windowWidth.coerceAtLeast(0)
    val wh = windowHeight.coerceAtLeast(0)
    val fit = minOf(ww.toFloat() / vw, wh.toFloat() / vh).coerceAtLeast(0f)
    val drawnWidth = (vw * fit).toInt()
    val drawnHeight = (vh * fit).toInt()
    val padX = ((ww - drawnWidth) / 2).coerceAtLeast(0)
    val padY = ((wh - drawnHeight) / 2).coerceAtLeast(0)
    return LetterboxViewport(
        x = padX,
        y = padY,
        width = drawnWidth,
        height = drawnHeight,
        padX = padX,
        padY = padY,
        fit = fit,
    )
}

/** A/B split rectangles in window pixels: viewport = letterboxed rect, scissor = its right part. */
internal data class AbSplitRect(
    val viewportX: Int,
    val viewportY: Int,
    val viewportW: Int,
    val viewportH: Int,
    val scissorX: Int,
    val scissorY: Int,
    val scissorW: Int,
    val scissorH: Int,
)

/**
 * Split the letterboxed composition rect at [splitFraction] so the compare half
 * is drawn exactly over the main output instead of across the black bars.
 * Pure helper (no GL calls); null when nothing remains on the right side.
 */
internal fun computeAbSplitRect(
    viewportWidth: Int,
    viewportHeight: Int,
    windowWidth: Int,
    windowHeight: Int,
    splitFraction: Float,
): AbSplitRect? {
    val fit = computeLetterboxViewport(viewportWidth, viewportHeight, windowWidth, windowHeight)
    if (fit.width <= 0 || fit.height <= 0) return null
    val splitPx = (fit.width * splitFraction.coerceIn(0f, 1f)).toInt().coerceIn(0, fit.width)
    if (splitPx >= fit.width) return null
    return AbSplitRect(
        viewportX = fit.x,
        viewportY = fit.y,
        viewportW = fit.width,
        viewportH = fit.height,
        scissorX = fit.x + splitPx,
        scissorY = fit.y,
        scissorW = fit.width - splitPx,
        scissorH = fit.height,
    )
}

/**
 * Pure-Kotlin tracker for optional kernel initialization (JVM-unit-testable).
 * A failed or throwing initializer is recorded by name and never aborts core
 * initialization; required kernels stay outside this tracker on purpose.
 */
class OptionalKernelInitTracker {
    private val failed = linkedSetOf<String>()

    /** Read-only snapshot: later failures never mutate an already-returned set. */
    val failedKernels: Set<String> get() = failed.toSet()

    fun isFailed(name: String): Boolean = name in failed

    fun initOptional(
        name: String,
        block: () -> Boolean,
    ): Boolean {
        val ok = runCatching(block).getOrDefault(false)
        if (!ok) failed += name
        return ok
    }
}
