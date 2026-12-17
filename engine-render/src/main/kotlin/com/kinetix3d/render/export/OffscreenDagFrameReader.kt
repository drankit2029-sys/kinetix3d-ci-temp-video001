/*
 * Kinetix3D Studio — engine-render
 * Offscreen EGL readback for GIF / image-sequence export (TASK-P0D §3.4):
 * runs the exact multi-clip ProjectState + DagRenderExecutor(export=true)
 * pipeline on a pbuffer context and returns pixels via glReadPixels with
 * vertical flip into a single reused Bitmap.
 */

package com.kinetix3d.render.export

import android.graphics.Bitmap
import android.opengl.GLES20
import android.util.Log
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.GpuCodecQuirks
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.render.BlendModeMapper
import com.kinetix3d.render.CompositeKernel
import com.kinetix3d.render.DagRenderExecutor
import com.kinetix3d.render.EglCore
import com.kinetix3d.render.ReferenceCountedFboPool
import com.kinetix3d.render.plan.DagRenderPlanner
import com.kinetix3d.render.plan.FboBudget
import com.kinetix3d.render.stage3d.Stage3DEngine
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * TASK-036 §2.4: fail-fast allocation bounds so invalid or overflowing
 * dimensions are rejected before any EGL/GL resources exist. Pure JVM.
 */
object OffscreenFrameAllocationPolicy {
    /** RGBA8888 byte count for [width] × [height], rejecting non-positive or overflowing sizes. */
    fun validateByteCount(
        width: Int,
        height: Int,
    ): Int {
        require(width > 0 && height > 0) { "Invalid frame dimensions: ${width}x$height" }
        val bytes = width.toLong() * height.toLong() * 4L
        require(bytes <= Int.MAX_VALUE) { "Frame buffer exceeds Int.MAX_VALUE bytes: $bytes" }
        return bytes.toInt()
    }

    /** Pixel count for [width] × [height] after the same bounds validation. */
    fun validatePixelCount(
        width: Int,
        height: Int,
    ): Int {
        validateByteCount(width, height)
        return width * height
    }
}

class OffscreenDagFrameReader(
    private val state: ProjectState,
    private val profile: DeviceCapabilityProfile,
    private val width: Int,
    private val height: Int,
    private val decoderPool: com.kinetix3d.media.DecoderPool? = null,
    private val quirks: GpuCodecQuirks = GpuCodecQuirks(),
) : AutoCloseable {
    private var egl: EglCore? = null
    private var pool: ReferenceCountedFboPool? = null
    private var handoff: SequentialClipHandoff? = null
    private var executor: DagRenderExecutor? = null
    private var transitionCompositor: TransitionCompositor? = null
    private var compositeKernel: CompositeKernel? = null
    private var exportStage3d: Stage3DEngine? = null
    private var readbackBytes: ByteBuffer? = null
    private var cachedPlanGraph: com.kinetix3d.model.NodeGraph? = null
    private var cachedRenderPlan: com.kinetix3d.render.plan.RenderPlan? = null
    private var pixelScratch: IntArray? = null
    private var initialized = false

    /** Planned once per reader (EXP-07), never per frame. */
    private val cachedExportPlan: MultiClipExportPlan by lazy {
        MultiClipExportTimeline.fromProjectState(
            state = state,
            startUs = 0L,
            rangeUs = ExportRangePolicy.effectiveRangeUs(state.activeComposition().durationUs()),
        )
    }

    private fun ensureInitialized(): Boolean {
        if (initialized) return true
        val ok =
            try {
                initializeOnce()
            } catch (_: Throwable) {
                false
            }
        // EXP-07: never leak EGL/FBO/Stage3D on a partial init failure.
        if (!ok) close()
        return ok
    }

    private fun initializeOnce(): Boolean {
        val byteCount = OffscreenFrameAllocationPolicy.validateByteCount(width, height)
        val pixelCount = OffscreenFrameAllocationPolicy.validatePixelCount(width, height)
        val core = EglCore()
        if (!core.initialize()) return false
        egl = core
        if (!core.createPbufferSurface(width, height)) return false
        if (!core.makeCurrent()) return false
        core.refreshGlVersion()
        // Bounded pool for readback: full export budget (up to 128MB+) inflates
        // Graphics PSS during GIF/image-sequence export (TASK-P0D PSS gate).
        // 64MB covers the peak concurrent FBOs of a full overlay graph at 1080p
        // and is allocated once during warm-up, reused by the reader cache.
        val baseBudget = FboBudget.forProfile(profile)
        val readbackBudget =
            baseBudget.copy(
                previewBudgetBytes = minOf(baseBudget.previewBudgetBytes, 64L * 1024 * 1024),
                exportBudgetBytes = 64L * 1024 * 1024,
            )
        val fboPool = ReferenceCountedFboPool(readbackBudget.exportBudgetBytes)
        pool = fboPool
        val seq = SequentialClipHandoff(decoderPool, quirks)
        seq.setMaxForTier(profile.tier, transition = true)
        handoff = seq
        val comp = state.activeComposition()
        val needsStage3d =
            comp.clips.values.any { clip ->
                clip.nodeGraph.nodes.values
                    .any { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID }
            }
        exportStage3d =
            if (needsStage3d && !quirks.disableFilament3d) {
                Stage3DEngine(core, profile, quirks).also { it.ensureCreated(width, height) }
            } else {
                null
            }
        val dag =
            DagRenderExecutor(
                pool = fboPool,
                source = seq.slot(0),
                overlaySource = seq.slot(1),
                eglCore = core,
                profile = profile,
                quirks = quirks,
                injectedStage3dEngine = exportStage3d,
            )
        executor = dag
        if (!dag.initialize()) return false
        val kernel = CompositeKernel()
        compositeKernel = kernel
        val compositor = TransitionCompositor(kernel)
        transitionCompositor = compositor
        if (!compositor.initialize()) return false
        readbackBytes = ByteBuffer.allocateDirect(byteCount).order(ByteOrder.nativeOrder())
        pixelScratch = IntArray(pixelCount)
        initialized = true
        return true
    }

    /**
     * Render the frame at absolute timeline [ptsUs] and copy it into [recycle]
     * (or a new Bitmap). Returns null when no clip is active at [ptsUs].
     * Note: DagRenderExecutor clears to opaque black; frames with an opaque
     * bottom video layer are exact, graphic-only frames keep alpha = 1.
     */
    fun readFrame(
        ptsUs: Long,
        recycle: Bitmap? = null,
        alphaFormat: OffscreenAlphaFormat = OffscreenAlphaFormat.NONE,
    ): Bitmap? {
        if (!ensureInitialized()) return null
        val core = egl ?: return null
        val fboPool = pool ?: return null
        val seq = handoff ?: return null
        if (executor == null) return null
        val bytes = readbackBytes ?: return null
        val pixels = pixelScratch ?: return null
        val active = MultiClipExportTimeline.activeSegmentsAt(cachedExportPlan, ptsUs)
        if (active.isEmpty()) return null
        val ordered =
            active.sortedWith(compareBy({ it.trackOrder }, { it.timelineStartUs }, { it.clipId }))
        val activeTransition =
            cachedExportPlan.transitions.firstOrNull { ptsUs in it.outputStartUs until it.outputEndUs }
        val transitionPair =
            activeTransition?.let { cut ->
                val outgoing = cachedExportPlan.videoSegments.firstOrNull { it.clipId == cut.outgoingClipId }
                val incoming = cachedExportPlan.videoSegments.firstOrNull { it.clipId == cut.incomingClipId }
                if (outgoing != null && incoming != null) outgoing to incoming else null
            }
        val base =
            transitionPair?.first
                ?: active.firstOrNull { it.trackId.equals("V1", ignoreCase = true) }
                ?: ordered[0]
        val overlay = transitionPair?.second ?: active.firstOrNull { it.clipId != base.clipId }
        val target = fboPool.acquire(width, height) ?: return null
        var outgoingHandle: ReferenceCountedFboPool.Handle? = null
        var incomingHandle: ReferenceCountedFboPool.Handle? = null
        try {
            val needsAuxiliaryFbos =
                transitionPair != null ||
                    (overlay != null && seq.maxActiveDecoders <= 1 && alphaFormat == OffscreenAlphaFormat.NONE)
            if (needsAuxiliaryFbos) {
                outgoingHandle = fboPool.acquire(width, height)
                incomingHandle = fboPool.acquire(width, height)
            }
            when (
                planOffscreenReadPath(
                    hasTransitionPair = transitionPair != null,
                    hasOverlay = overlay != null,
                    maxActiveDecoders = seq.maxActiveDecoders,
                    hasAuxiliaryFbos = outgoingHandle != null && incomingHandle != null,
                    isOpaqueExport = alphaFormat == OffscreenAlphaFormat.NONE,
                )
            ) {
                OffscreenReadPath.FBO_EXHAUSTED_FAIL -> {
                    return null
                }

                OffscreenReadPath.TIER3_ALPHA_OVERLAY_UNSUPPORTED -> {
                    Log.w(
                        "OffscreenDagFrameReader",
                        "Tier-3 alpha overlay readback unsupported: CompositeKernel writes opaque alpha",
                    )
                    return null
                }

                OffscreenReadPath.TIER3_TRANSITION_SEQUENTIAL,
                OffscreenReadPath.DUAL_SLOT_TRANSITION,
                -> {
                    val outgoing = outgoingHandle ?: return null
                    val incoming = incomingHandle ?: return null
                    val transition = checkNotNull(activeTransition)
                    val overlaySegment = checkNotNull(overlay)
                    // Sequential slot(0) handoff (mirrors HardwareExportSession Tier-3):
                    // outgoing is rendered once, released, then incoming is opened.
                    if (!seq.request(0, base.sourcePath)) return null
                    if (!renderSegment(base, null, outgoing.framebufferId, ptsUs, alphaFormat)) return null
                    seq.request(0, null)
                    if (!seq.request(0, overlaySegment.sourcePath)) return null
                    if (!renderSegment(overlaySegment, null, incoming.framebufferId, ptsUs, alphaFormat)) return null
                    transitionCompositor?.composite(
                        params = TransitionPlanEvaluator.evaluate(transition, ptsUs),
                        outgoingTextureId = outgoing.textureId,
                        incomingTextureId = incoming.textureId,
                        targetFramebuffer = target.framebufferId,
                        width = width,
                        height = height,
                    )
                }

                OffscreenReadPath.TIER3_OVERLAY_SEQUENTIAL -> {
                    val outgoing = outgoingHandle ?: return null
                    val incoming = incomingHandle ?: return null
                    val kernel = compositeKernel ?: return null
                    val overlaySegment = checkNotNull(overlay)
                    if (!seq.request(0, base.sourcePath)) return null
                    if (!renderSegment(base, null, outgoing.framebufferId, ptsUs, alphaFormat)) return null
                    seq.request(0, null)
                    if (!seq.request(0, overlaySegment.sourcePath)) return null
                    val overlayRendered =
                        renderSegment(
                            overlaySegment,
                            null,
                            incoming.framebufferId,
                            ptsUs,
                            alphaFormat,
                            forceTransparentBackground = true,
                        )
                    if (!overlayRendered) return null
                    kernel.render(
                        baseTexture = outgoing.textureId,
                        overlayTexture = incoming.textureId,
                        outputFramebuffer = target.framebufferId,
                        width = width,
                        height = height,
                        opacity = 1f,
                        overlayExternal = false,
                        overlayMatrix = null,
                        blendMode = BlendModeMapper.toShaderMode(overlaySegment.blendMode),
                        overlayPremultiplied = false,
                    )
                }

                OffscreenReadPath.DUAL_SLOT_OVERLAY,
                OffscreenReadPath.SINGLE_PASS,
                -> {
                    if (!seq.request(0, base.sourcePath)) return null
                    if (overlay != null) {
                        seq.request(1, overlay.sourcePath)
                    } else {
                        seq.request(1, null)
                    }
                    if (!renderSegment(base, overlay, target.framebufferId, ptsUs, alphaFormat)) return null
                }
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, target.framebufferId)
            bytes.position(0)
            GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, bytes)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            bytes.position(0)
            // Flip vertically (GL bottom-up -> Bitmap top-down), RGBA -> ARGB.
            for (y in 0 until height) {
                val srcRow = height - 1 - y
                for (x in 0 until width) {
                    val i = (srcRow * width + x) * 4
                    val r = bytes.get(i).toInt() and 0xFF
                    val g = bytes.get(i + 1).toInt() and 0xFF
                    val b = bytes.get(i + 2).toInt() and 0xFF
                    val a = bytes.get(i + 3).toInt() and 0xFF
                    pixels[y * width + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            val bitmap =
                if (recycle != null && recycle.width == width && recycle.height == height) {
                    recycle
                } else {
                    Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                }
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
            return bitmap
        } finally {
            outgoingHandle?.let(fboPool::release)
            incomingHandle?.let(fboPool::release)
            fboPool.release(target)
            core.makeCurrent()
        }
    }

    /** Renders [segment] (plus optional overlay) into [targetFboId]. */
    private fun renderSegment(
        segment: VideoSegment,
        overlay: VideoSegment?,
        targetFboId: Int,
        ptsUs: Long,
        alphaFormat: OffscreenAlphaFormat,
        forceTransparentBackground: Boolean = false,
    ): Boolean {
        val dag = executor ?: return false
        val comp = state.activeComposition()
        // C3/A5: absolute timeline position (plan starts at 0 here) drives the
        // pure-JVM render params and the transparent-background clear policy.
        val renderParams =
            resolveExportRenderParams(
                composition = comp,
                primaryClip = comp.clips[segment.clipId],
                timelineUs = ptsUs,
                overlayFallbackPtsUs =
                    overlay?.let { MultiClipExportTimeline.sourcePtsUsAt(it, ptsUs) }
                        ?: MultiClipExportTimeline.sourcePtsUsAt(segment, ptsUs),
                fallbackGraph = com.kinetix3d.render.demoClipGraph(),
            )
        val graph =
            renderParams.frameGraph.takeIf { it.nodes.containsKey(it.outputNodeId) }
                ?: com.kinetix3d.render.demoClipGraph()
        val renderPlan =
            cachedRenderPlan?.takeIf { cachedPlanGraph == graph } ?: DagRenderPlanner()
                .plan(
                    graph = graph,
                    comp = comp.settings.copy(width = width, height = height),
                    previewScale = 1f,
                    profile = profile,
                    export = true,
                ).also {
                    cachedPlanGraph = graph
                    cachedRenderPlan = it
                }
        val transparentBackground = forceTransparentBackground || resolveTransparentBackground(alphaFormat, comp, ptsUs)
        return dag.render(
            plan = renderPlan,
            graph = graph,
            windowWidth = width,
            windowHeight = height,
            ptsUs = MultiClipExportTimeline.sourcePtsUsAt(segment, ptsUs),
            playing = false,
            overlayPtsUs =
                overlay?.let { MultiClipExportTimeline.sourcePtsUsAt(it, ptsUs) }
                    ?: MultiClipExportTimeline.sourcePtsUsAt(segment, ptsUs),
            targetFboId = targetFboId,
            polygons = renderParams.polygons,
            export = true,
            clipTransform = renderParams.clipTransform,
            activeClipId = renderParams.activeClipId,
            clipLocalPtsUs = renderParams.clipLocalPtsUs,
            overlayClipTransform = renderParams.overlayClipTransform,
            overlayClipId = renderParams.overlayClipId,
            overlayClipLocalPtsUs = renderParams.overlayClipLocalPtsUs,
            transparentBackground = transparentBackground,
        )
    }

    override fun close() {
        runCatching { executor?.close() }
        executor = null
        // EXP-07: release the compositor while EGL is still alive.
        runCatching { transitionCompositor?.release() }
        transitionCompositor = null
        compositeKernel = null
        runCatching { handoff?.close() }
        handoff = null
        runCatching { pool?.close() }
        pool = null
        runCatching { exportStage3d?.release() }
        exportStage3d = null
        runCatching { egl?.destroy() }
        egl = null
        initialized = false
    }
}
