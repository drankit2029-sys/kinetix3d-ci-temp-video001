/*
 * Kinetix3D Studio — engine-render
 * Hardware export: render the DAG into a MediaCodec input surface, drain the
 * encoder into a MediaMuxer, and hand the temp file to the caller. Runs on a
 * dedicated thread with its own EGL context (multi-clip handoff, interleaved
 * video/audio muxer barrier, AAC priming and clean cancel teardown).
 */

package com.kinetix3d.render.export

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.view.Surface
import com.kinetix3d.media.AudioClipSource
import com.kinetix3d.media.DecoderPool
import com.kinetix3d.media.OfflineAudioMixer
import com.kinetix3d.media.PtsIndexRepository
import com.kinetix3d.media.TimelineAudioMixPlan
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.GpuCodecQuirks
import com.kinetix3d.model.HardwareTier
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.render.BlendModeMapper
import com.kinetix3d.render.CompositeKernel
import com.kinetix3d.render.DagRenderExecutor
import com.kinetix3d.render.EglCore
import com.kinetix3d.render.ReferenceCountedFboPool
import com.kinetix3d.render.SynchronousVideoSource
import com.kinetix3d.render.plan.DagRenderPlanner
import com.kinetix3d.render.plan.FboBudget
import com.kinetix3d.render.plan.RenderPlan
import com.kinetix3d.render.stage3d.Stage3DEngine
import java.io.File
import java.util.concurrent.CancellationException
import kotlin.math.roundToInt

internal fun RateControlMode.toBitrateMode(): Int = androidBitrateMode

data class ExportResult(
    val file: File,
    val frames: Int,
    val durationUs: Long,
    val mimeType: String,
    /** Encoded audio frames muxed (0 when audio is disabled). */
    val audioFrames: Int = 0,
)

/** Second compositing layer: transition incoming, else the next ordered overlay (EXP-06). */
internal fun resolveOverlaySegment(
    transitionPair: Pair<VideoSegment, VideoSegment>?,
    ordered: List<VideoSegment>,
): VideoSegment? = transitionPair?.second ?: ordered.getOrNull(1)

/**
 * True when any render graph in play (session graph, active composition clips,
 * or multi-clip segments) contains a Stage3D node, so the export thread must
 * create a Stage3D engine. Pure JVM: no android.* / GL calls.
 */
fun needsStage3d(
    graph: NodeGraph,
    projectState: ProjectState?,
    multiClipPlan: MultiClipExportPlan?,
): Boolean =
    graph.nodes.values.any { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID } ||
        projectState?.activeComposition()?.clips?.values?.any { clip ->
            clip.nodeGraph.nodes.values
                .any { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID }
        } == true ||
        multiClipPlan?.videoSegments?.any { segment ->
            segment.nodeGraph.nodes.values
                .any { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID }
        } == true

class HardwareExportSession(
    private val sourcePath: String,
    private val graph: NodeGraph,
    private val comp: CompSettings,
    private val profile: DeviceCapabilityProfile,
    private val outputFile: File,
    private val durationUs: Long,
    private val startUs: Long = 0L,
    private val overlayPath: String? = null,
    private val overlayPtsOffsetUs: Long = 0L,
    private val mimeType: String = MediaFormat.MIMETYPE_VIDEO_AVC,
    private val bitRate: Int = DEFAULT_BIT_RATE,
    private val decoderPool: DecoderPool? = null,
    // ---- Phase 6B additions: every one has a default (backward compatible) ----
    private val multiClipPlan: MultiClipExportPlan? = null,
    private val audioClips: List<AudioClipSource> = emptyList(),
    private val audioMixer: OfflineAudioMixer? = null,
    private val audioMimeType: String = MediaFormat.MIMETYPE_AUDIO_AAC,
    private val audioBitRate: Int = DEFAULT_AUDIO_BIT_RATE,
    private val audioSampleRate: Int = 48_000,
    private val audioChannels: Int = 2,
    private val rateControl: RateControlMode = RateControlMode.VBR,
    private val projectState: ProjectState? = null,
    private val mixPlan: TimelineAudioMixPlan? = null,
    private val quirks: GpuCodecQuirks = GpuCodecQuirks(),
    private val ptsIndexRepository: PtsIndexRepository? = null,
) {
    /** Exports into a `.tmp` file, atomically renames it to [outputFile], deletes partials on failure. */
    fun export(
        onProgress: (Float) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): ExportResult {
        ExportSourceGuard.validate(sourcePath, overlayPath)
        val partial = File(outputFile.parentFile, outputFile.name + ".tmp")
        try {
            val result =
                when {
                    multiClipPlan != null -> exportMultiClip(partial, onProgress, isCancelled)
                    projectState != null -> exportMultiClip(partial, onProgress, isCancelled)
                    else -> exportSingleClip(partial, onProgress, isCancelled)
                }
            ExportFilePublisher.publishAtomic(partial, outputFile)
            return result.copy(file = outputFile)
        } finally {
            // Clean cancel teardown: delete partial .tmp files (0 leftovers).
            if (partial.exists()) partial.delete()
        }
    }

    private fun exportSingleClip(
        target: File,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
    ): ExportResult {
        val width = comp.width
        val height = comp.height
        val fps = comp.fps
        val rangeUs = ExportRangePolicy.effectiveRangeUs(durationUs)
        val frameCount = ExportRangePolicy.frameCount(rangeUs, fps)
        val encoder = MediaCodec.createEncoderByType(mimeType)
        var inputSurface: Surface? = null
        var muxer: MediaMuxer? = null
        var core: EglCore? = null
        var pool: ReferenceCountedFboPool? = null
        var source: SynchronousVideoSource? = null
        var overlaySource: SynchronousVideoSource? = null
        var executor: DagRenderExecutor? = null
        var audioEncoder: HardwareAudioEncoder? = null
        try {
            configureVideoEncoder(encoder, width, height, fps)
            inputSurface = encoder.createInputSurface()
            encoder.start()
            target.parentFile?.mkdirs()
            val mediaMuxer = MediaMuxer(target.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mediaMuxer
            val hasAudio = audioClips.isNotEmpty() && audioMixer != null
            val controller =
                ExportMuxerController(
                    muxer = mediaMuxer,
                    expectVideo = true,
                    expectAudio = hasAudio,
                    audioSampleRate = audioSampleRate,
                )
            if (hasAudio) {
                audioEncoder = startAudioEncoder(controller, rangeUs, isCancelled)
            }
            val egl = EglCore()
            check(egl.initialize()) { "EGL initialize failed" }
            core = egl
            check(egl.createWindowSurface(inputSurface)) { "EGL encoder surface failed" }
            check(egl.makeCurrent()) { "EGL makeCurrent failed" }
            egl.refreshGlVersion()
            val fboPool = ReferenceCountedFboPool(FboBudget.forProfile(profile).exportBudgetBytes)
            pool = fboPool
            val videoSource = SynchronousVideoSource(sourcePath, decoderPool, quirks, ptsIndexRepository)
            source = videoSource
            val overlay = overlayPath?.let { SynchronousVideoSource(it, decoderPool, quirks, ptsIndexRepository) }
            overlaySource = overlay
            val dag =
                DagRenderExecutor(
                    pool = fboPool,
                    source = videoSource,
                    overlaySource = overlay,
                    eglCore = egl,
                    profile = profile,
                    quirks = quirks,
                )
            executor = dag
            check(dag.initialize()) { "DAG executor initialization failed" }
            val plan =
                DagRenderPlanner().plan(
                    graph = graph,
                    comp = comp,
                    previewScale = 1f,
                    profile = profile,
                    export = true,
                )
            val info = MediaCodec.BufferInfo()
            for (frameIndex in 0 until frameCount) {
                if (isCancelled()) throw CancellationException("Export cancelled")
                audioEncoder?.throwIfFailed()
                val relativePtsUs = ExportRangePolicy.relativePtsUs(frameIndex, fps)
                val sourcePtsUs = startUs.coerceAtLeast(0L) + relativePtsUs
                videoSource.update(sourcePtsUs)
                val composition = projectState?.activeComposition()
                val timelineUs = startUs.coerceAtLeast(0L) + relativePtsUs
                val primaryClipNode =
                    composition?.clips?.values?.firstOrNull { clip ->
                        clip.trackId == "V1" &&
                            timelineUs in
                            clip.timelineInUs until (clip.timelineInUs + clip.durationUs.coerceAtLeast(0L))
                    } ?: composition?.clips?.values?.firstOrNull { it.trackId == "V1" }
                val renderParams =
                    composition?.let {
                        resolveExportRenderParams(
                            composition = it,
                            primaryClip = primaryClipNode,
                            timelineUs = timelineUs,
                            overlayFallbackPtsUs = sourcePtsUs + overlayPtsOffsetUs,
                        )
                    }
                check(
                    dag.render(
                        plan = plan,
                        graph = graph,
                        windowWidth = width,
                        windowHeight = height,
                        ptsUs = sourcePtsUs,
                        playing = false,
                        overlayPtsUs = sourcePtsUs + overlayPtsOffsetUs,
                        polygons = renderParams?.polygons ?: emptyMap(),
                        export = true,
                        clipTransform = renderParams?.clipTransform ?: TransformBlock(),
                        activeClipId = renderParams?.activeClipId ?: "",
                        clipLocalPtsUs = renderParams?.clipLocalPtsUs ?: sourcePtsUs,
                        overlayClipTransform = renderParams?.overlayClipTransform ?: TransformBlock(),
                        overlayClipId = renderParams?.overlayClipId ?: "",
                        overlayClipLocalPtsUs =
                            renderParams?.overlayClipLocalPtsUs ?: (sourcePtsUs + overlayPtsOffsetUs),
                    ),
                ) {
                    "DAG render failed at frame $frameIndex"
                }
                egl.setPresentationTime(relativePtsUs * 1_000L)
                check(egl.swapBuffers()) { "eglSwapBuffers failed at frame $frameIndex" }
                controller.drainEncoder(
                    encoder,
                    info,
                    MuxTrackKind.VIDEO,
                    endOfStream = false,
                    isCancelled = isCancelled,
                ) { audioEncoder?.throwIfFailed() }
                onProgress((frameIndex + 1).toFloat() / frameCount)
            }
            encoder.signalEndOfInputStream()
            controller.drainEncoder(
                encoder,
                info,
                MuxTrackKind.VIDEO,
                endOfStream = true,
                isCancelled = isCancelled,
            ) { audioEncoder?.throwIfFailed() }
            val audioFrames = audioEncoder?.await() ?: 0
            return ExportResult(target, frameCount, rangeUs, mimeType, audioFrames)
        } finally {
            runCatching { audioEncoder?.cancel() }
            runCatching { executor?.close() }
            runCatching { overlaySource?.release() }
            runCatching { source?.release() }
            runCatching { pool?.close() }
            runCatching { core?.destroy() }
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            runCatching { inputSurface?.release() }
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }

    internal fun exportMultiClip(
        target: File,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
    ): ExportResult {
        val plan =
            multiClipPlan ?: projectState?.let { buildPlanFromProject(it) }
                ?: throw IllegalStateException("exportMultiClip requires multiClipPlan or projectState")
        val width = comp.width
        val height = comp.height
        val fps = comp.fps
        val rangeUs = plan.rangeUs
        if (rangeUs <= 0L) throw IllegalArgumentException("multi-clip export range must be positive")
        if (plan.videoSegments.isEmpty()) {
            throw IllegalArgumentException("multi-clip plan has no video segments in range")
        }
        val frameCount = ExportRangePolicy.frameCount(rangeUs, fps)
        val encoder = MediaCodec.createEncoderByType(mimeType)
        var inputSurface: Surface? = null
        var muxer: MediaMuxer? = null
        var core: EglCore? = null
        var pool: ReferenceCountedFboPool? = null
        var handoff: SequentialClipHandoff? = null
        var executor: DagRenderExecutor? = null
        var secondaryExecutor: DagRenderExecutor? = null
        var transitionCompositor: TransitionCompositor? = null
        var audioEncoder: HardwareAudioEncoder? = null
        var exportStage3dRef: Stage3DEngine? = null
        try {
            configureVideoEncoder(encoder, width, height, fps)
            inputSurface = encoder.createInputSurface()
            encoder.start()
            target.parentFile?.mkdirs()
            val mediaMuxer = MediaMuxer(target.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mediaMuxer
            val hasAudio =
                (mixPlan?.tracks?.any { it.clips.isNotEmpty() } == true || audioClips.isNotEmpty()) &&
                    audioMixer != null
            val controller =
                ExportMuxerController(
                    muxer = mediaMuxer,
                    expectVideo = true,
                    expectAudio = hasAudio,
                    audioSampleRate = audioSampleRate,
                )
            if (hasAudio) {
                audioEncoder = startAudioEncoder(controller, rangeUs, isCancelled)
            }
            val egl = EglCore()
            check(egl.initialize()) { "EGL initialize failed" }
            core = egl
            check(egl.createWindowSurface(inputSurface)) { "EGL encoder surface failed" }
            check(egl.makeCurrent()) { "EGL makeCurrent failed" }
            egl.refreshGlVersion()
            val fboPool = ReferenceCountedFboPool(FboBudget.forProfile(profile).exportBudgetBytes)
            pool = fboPool
            val sequential = SequentialClipHandoff(decoderPool, quirks, ptsIndexRepository)
            handoff = sequential
            // Two texture slots: primary + transition overlay.
            val primarySlot = sequential.slot(0)
            val secondarySlot = sequential.slot(1)
            sequential.setMaxForTier(profile.tier, transition = true)
            // Lazy export-thread Stage3D when any clip graph uses kinetix.stage3d.
            val requiresStage3d = needsStage3d(graph, projectState, multiClipPlan)
            val exportStage3d =
                if (requiresStage3d && !quirks.disableFilament3d) {
                    Stage3DEngine(egl, profile, quirks).also { it.ensureCreated(width, height) }
                } else {
                    null
                }
            exportStage3dRef = exportStage3d
            val dag =
                DagRenderExecutor(
                    pool = fboPool,
                    source = primarySlot,
                    overlaySource = secondarySlot,
                    eglCore = egl,
                    profile = profile,
                    quirks = quirks,
                    injectedStage3dEngine = exportStage3d,
                )
            executor = dag
            check(dag.initialize()) { "DAG executor initialization failed" }
            val isTier3 = profile.tier == HardwareTier.TIER_3
            // Dual-slot executor for Tier-1/2 compositing (secondarySlot as its
            // only source). The injected Stage3D engine is shared, so
            // ownsStage3dEngine == false and close() never destroys it.
            val secondaryExecutorLocal =
                if (!isTier3) {
                    DagRenderExecutor(
                        pool = fboPool,
                        source = secondarySlot,
                        overlaySource = null,
                        eglCore = egl,
                        profile = profile,
                        quirks = quirks,
                        injectedStage3dEngine = exportStage3d,
                    )
                } else {
                    null
                }
            secondaryExecutor = secondaryExecutorLocal
            if (secondaryExecutorLocal != null) {
                check(secondaryExecutorLocal.initialize()) { "Secondary DAG executor initialization failed" }
            }
            val compositeKernelLocal = CompositeKernel()
            val transitionCompositorLocal = TransitionCompositor(compositeKernelLocal)
            transitionCompositor = transitionCompositorLocal
            check(transitionCompositorLocal.initialize()) { "Transition compositor initialization failed" }

            // Per-clip RenderPlan cache: a segment never re-plans per frame. The
            // effective graph is the segment's own graph when present, falling
            // back to the resolved frame graph / session graph (A4).
            val renderPlanCache = HashMap<String, Pair<NodeGraph, RenderPlan>>()

            fun renderPlanFor(
                segment: VideoSegment,
                frameGraph: NodeGraph,
            ): RenderPlan {
                renderPlanCache[segment.clipId]?.takeIf { it.first === frameGraph }?.let { return it.second }
                return DagRenderPlanner()
                    .plan(
                        graph = frameGraph,
                        comp = comp,
                        previewScale = 1f,
                        profile = profile,
                        export = true,
                    ).also {
                        renderPlanCache[segment.clipId] = frameGraph to it
                    }
            }

            fun renderSegment(
                segment: VideoSegment,
                targetFboId: Int,
                renderExecutor: DagRenderExecutor,
                frameIndex: Int,
                outputUs: Long,
            ) {
                val composition = projectState?.activeComposition()
                val clipNode = composition?.clips?.get(segment.clipId)
                val timelineUs = plan.startUs + outputUs
                val sourcePtsUs = MultiClipExportTimeline.sourcePtsUsAt(segment, outputUs)
                val renderParams =
                    composition?.let {
                        resolveExportRenderParams(
                            composition = it,
                            primaryClip = clipNode,
                            timelineUs = timelineUs,
                            overlayFallbackPtsUs = sourcePtsUs,
                            fallbackGraph = graph,
                        )
                    }
                val effectiveGraph =
                    segment.nodeGraph.takeIf { it.nodes.isNotEmpty() }
                        ?: renderParams?.frameGraph?.takeIf { it.nodes.containsKey(it.outputNodeId) }
                        ?: graph
                check(
                    renderExecutor.render(
                        plan = renderPlanFor(segment, effectiveGraph),
                        graph = effectiveGraph,
                        windowWidth = width,
                        windowHeight = height,
                        ptsUs = sourcePtsUs,
                        playing = false,
                        overlayPtsUs = sourcePtsUs,
                        targetFboId = targetFboId,
                        polygons = renderParams?.polygons ?: emptyMap(),
                        export = true,
                        clipTransform = renderParams?.clipTransform ?: TransformBlock(),
                        activeClipId = renderParams?.activeClipId ?: segment.clipId,
                        clipLocalPtsUs = renderParams?.clipLocalPtsUs ?: sourcePtsUs,
                        overlayClipTransform = renderParams?.overlayClipTransform ?: TransformBlock(),
                        overlayClipId = renderParams?.overlayClipId ?: "",
                        overlayClipLocalPtsUs = renderParams?.overlayClipLocalPtsUs ?: sourcePtsUs,
                    ),
                ) {
                    "DAG render failed at frame $frameIndex"
                }
            }
            val info = MediaCodec.BufferInfo()
            for (frameIndex in 0 until frameCount) {
                if (isCancelled()) throw CancellationException("Export cancelled")
                audioEncoder?.throwIfFailed()
                val outputUs = ExportRangePolicy.relativePtsUs(frameIndex, fps)
                val active = MultiClipExportTimeline.activeSegmentsAt(plan, outputUs)
                if (active.isEmpty()) {
                    // Gap in the timeline: cleared frame (never a frozen stale frame).
                    android.opengl.GLES20.glClearColor(0f, 0f, 0f, 1f)
                    android.opengl.GLES20.glClear(android.opengl.GLES20.GL_COLOR_BUFFER_BIT)
                    egl.setPresentationTime(outputUs * 1_000L)
                    check(egl.swapBuffers()) { "eglSwapBuffers failed at frame $frameIndex" }
                    controller.drainEncoder(
                        encoder,
                        info,
                        MuxTrackKind.VIDEO,
                        endOfStream = false,
                        isCancelled = isCancelled,
                    ) { audioEncoder?.throwIfFailed() }
                    onProgress((frameIndex + 1).toFloat() / frameCount)
                    continue
                }
                // Deterministic bottom-to-top Z-order: V1 base precedes V2 overlay.
                val ordered =
                    active.sortedWith(compareBy({ it.trackOrder }, { it.timelineStartUs }, { it.clipId }))
                val activeTransition =
                    plan.transitions.firstOrNull {
                        outputUs in it.outputStartUs until it.outputEndUs
                    }
                val transitionPair =
                    activeTransition?.let { cut ->
                        val outgoing = plan.videoSegments.firstOrNull { it.clipId == cut.outgoingClipId }
                        val incoming = plan.videoSegments.firstOrNull { it.clipId == cut.incomingClipId }
                        if (outgoing != null && incoming != null) outgoing to incoming else null
                    }
                val baseSegment = transitionPair?.first ?: ordered[0]
                val overlaySegment = resolveOverlaySegment(transitionPair, ordered)
                val needsSecondLayer = overlaySegment != null
                sequential.setMaxForTier(profile.tier, transition = needsSecondLayer)

                var outgoingHandle: ReferenceCountedFboPool.Handle? = null
                var incomingHandle: ReferenceCountedFboPool.Handle? = null
                try {
                    if (needsSecondLayer) {
                        outgoingHandle = fboPool.acquire(width, height)
                        incomingHandle = fboPool.acquire(width, height)
                    }
                    val dualPass = needsSecondLayer && outgoingHandle != null && incomingHandle != null
                    if (dualPass) {
                        val outgoing = outgoingHandle!!
                        val incoming = incomingHandle!!
                        val overlay = overlaySegment!!
                        if (isTier3) {
                            // Tier-3: never lease slot(1) while slot(0) is held.
                            // Sequential slot(0) release -> re-lease compositing.
                            check(sequential.request(0, baseSegment.sourcePath)) {
                                "Failed to open primary export decoder for ${baseSegment.clipId}"
                            }
                            renderSegment(baseSegment, outgoing.framebufferId, dag, frameIndex, outputUs)
                            sequential.request(0, null)
                            check(sequential.request(0, overlay.sourcePath)) {
                                "Failed to open secondary export decoder for ${overlay.clipId}"
                            }
                            renderSegment(overlay, incoming.framebufferId, dag, frameIndex, outputUs)
                        } else {
                            check(sequential.request(0, baseSegment.sourcePath)) {
                                "Failed to open primary export decoder for ${baseSegment.clipId}"
                            }
                            check(sequential.request(1, overlay.sourcePath)) {
                                "Failed to open secondary export decoder for ${overlay.clipId}"
                            }
                            renderSegment(baseSegment, outgoing.framebufferId, dag, frameIndex, outputUs)
                            renderSegment(
                                overlay,
                                incoming.framebufferId,
                                checkNotNull(secondaryExecutorLocal) {
                                    "Secondary DAG executor missing on Tier-1/2"
                                },
                                frameIndex,
                                outputUs,
                            )
                        }
                        if (activeTransition != null && transitionPair != null) {
                            transitionCompositorLocal.composite(
                                params = TransitionPlanEvaluator.evaluate(activeTransition, outputUs),
                                outgoingTextureId = outgoing.textureId,
                                incomingTextureId = incoming.textureId,
                                targetFramebuffer = 0,
                                width = width,
                                height = height,
                            )
                        } else {
                            compositeKernelLocal.render(
                                baseTexture = outgoing.textureId,
                                overlayTexture = incoming.textureId,
                                outputFramebuffer = 0,
                                width = width,
                                height = height,
                                opacity = 1f,
                                overlayExternal = false,
                                overlayMatrix = null,
                                blendMode = BlendModeMapper.toShaderMode(overlay.blendMode),
                                overlayPremultiplied = false,
                            )
                        }
                    } else {
                        // Legacy single-pass path (one active layer).
                        val primary = ordered[0]
                        val composition = projectState?.activeComposition()
                        val primaryClipNode = composition?.clips?.get(primary.clipId)
                        val timelineUs = plan.startUs + outputUs
                        val primarySourcePtsUs = MultiClipExportTimeline.sourcePtsUsAt(primary, outputUs)
                        val prelimParams =
                            composition?.let {
                                resolveExportRenderParams(
                                    composition = it,
                                    primaryClip = primaryClipNode,
                                    timelineUs = timelineUs,
                                    overlayFallbackPtsUs = primarySourcePtsUs,
                                    fallbackGraph = graph,
                                )
                            }
                        val secondary: VideoSegment? =
                            prelimParams
                                ?.overlayClipId
                                ?.takeIf { it.isNotEmpty() }
                                ?.let { ovId ->
                                    active.firstOrNull { it.clipId == ovId && it.clipId != primary.clipId }
                                }
                        val activeSecondary = if (!isTier3) secondary else null

                        // Sequential handoff: outgoing decoders released before opening.
                        check(sequential.request(0, primary.sourcePath)) {
                            "Failed to open primary export decoder for ${primary.clipId}"
                        }
                        if (!isTier3) {
                            if (activeSecondary != null) {
                                check(sequential.request(1, activeSecondary.sourcePath)) {
                                    "Failed to open secondary export decoder for ${activeSecondary.clipId}"
                                }
                            } else {
                                sequential.request(1, null)
                            }
                        }

                        val secondarySourcePtsUs =
                            activeSecondary?.let { MultiClipExportTimeline.sourcePtsUsAt(it, outputUs) }
                        val renderParams =
                            composition?.let {
                                resolveExportRenderParams(
                                    composition = it,
                                    primaryClip = primaryClipNode,
                                    timelineUs = timelineUs,
                                    overlayFallbackPtsUs = secondarySourcePtsUs ?: primarySourcePtsUs,
                                    fallbackGraph = graph,
                                )
                            }
                        val frameGraph =
                            renderParams?.frameGraph?.takeIf { it.nodes.containsKey(it.outputNodeId) } ?: graph
                        check(
                            dag.render(
                                plan = renderPlanFor(primary, frameGraph),
                                graph = frameGraph,
                                windowWidth = width,
                                windowHeight = height,
                                ptsUs = primarySourcePtsUs,
                                playing = false,
                                overlayPtsUs = secondarySourcePtsUs ?: primarySourcePtsUs,
                                polygons = renderParams?.polygons ?: emptyMap(),
                                export = true,
                                clipTransform = renderParams?.clipTransform ?: TransformBlock(),
                                activeClipId = renderParams?.activeClipId ?: primary.clipId,
                                clipLocalPtsUs = renderParams?.clipLocalPtsUs ?: primarySourcePtsUs,
                                overlayClipTransform = renderParams?.overlayClipTransform ?: TransformBlock(),
                                overlayClipId = renderParams?.overlayClipId ?: "",
                                overlayClipLocalPtsUs =
                                    renderParams?.overlayClipLocalPtsUs
                                        ?: (secondarySourcePtsUs ?: primarySourcePtsUs),
                            ),
                        ) {
                            "DAG render failed at frame $frameIndex"
                        }
                    }
                } finally {
                    outgoingHandle?.let(fboPool::release)
                    incomingHandle?.let(fboPool::release)
                }
                egl.setPresentationTime(outputUs * 1_000L)
                check(egl.swapBuffers()) { "eglSwapBuffers failed at frame $frameIndex" }
                controller.drainEncoder(
                    encoder,
                    info,
                    MuxTrackKind.VIDEO,
                    endOfStream = false,
                    isCancelled = isCancelled,
                ) { audioEncoder?.throwIfFailed() }
                onProgress((frameIndex + 1).toFloat() / frameCount)
            }
            encoder.signalEndOfInputStream()
            controller.drainEncoder(
                encoder,
                info,
                MuxTrackKind.VIDEO,
                endOfStream = true,
                isCancelled = isCancelled,
            ) { audioEncoder?.throwIfFailed() }
            val audioFrames = audioEncoder?.await() ?: 0
            return ExportResult(target, frameCount, rangeUs, mimeType, audioFrames)
        } finally {
            runCatching { audioEncoder?.cancel() }
            runCatching { executor?.close() }
            runCatching { secondaryExecutor?.close() }
            runCatching { handoff?.close() }
            runCatching { transitionCompositor?.release() }
            runCatching { pool?.close() }
            runCatching { exportStage3dRef?.release() }
            runCatching { core?.destroy() }
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            runCatching { inputSurface?.release() }
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }

    /** Feeds the 6A mixer into the AAC encoder backed by [controller]'s muxer. */
    private fun startAudioEncoder(
        controller: ExportMuxerController,
        rangeUs: Long,
        isCancelled: () -> Boolean,
    ): HardwareAudioEncoder =
        HardwareAudioEncoder(
            audioMixer = requireNotNull(audioMixer),
            mixPlan = mixPlan,
            audioClips = audioClips,
            startUs = startUs,
            rangeUs = rangeUs,
            audioMimeType = audioMimeType,
            audioBitRate = audioBitRate,
            audioSampleRate = audioSampleRate,
            audioChannels = audioChannels,
            muxController = controller,
            isCancelled = isCancelled,
        ).start()

    /** Configures [encoder] from its own capabilities: CQ quality, no B-frames, VBR retry. */
    private fun configureVideoEncoder(
        encoder: MediaCodec,
        width: Int,
        height: Int,
        fps: Double,
    ) {
        val capabilities =
            runCatching {
                encoder.codecInfo.getCapabilitiesForType(mimeType).encoderCapabilities
            }.getOrNull()
        val (format, applied) = videoFormat(width, height, fps, capabilities)
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (throwable: Throwable) {
            if (applied == RateControlMode.BITRATE_MODE_VBR) throw unsupportedEncoder(throwable)
            runCatching { encoder.reset() }
            val (vbrFormat, _) =
                videoFormat(width, height, fps, capabilities, RateControlMode.BITRATE_MODE_VBR)
            try {
                encoder.configure(vbrFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (retry: Throwable) {
                throw unsupportedEncoder(retry)
            }
        }
    }

    private fun unsupportedEncoder(cause: Throwable): IllegalStateException =
        IllegalStateException(
            "Encoder does not support ${comp.width}×${comp.height}; choose a lower export resolution",
            cause,
        )

    private fun videoFormat(
        width: Int,
        height: Int,
        fps: Double,
        encoderCapabilities: MediaCodecInfo.EncoderCapabilities?,
        requestedMode: Int = rateControl.toBitrateMode(),
    ): Pair<MediaFormat, Int> {
        val format = MediaFormat.createVideoFormat(mimeType, width, height)
        format.setInteger(
            MediaFormat.KEY_COLOR_FORMAT,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
        )
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps.toInt().coerceAtLeast(1))
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        // Explicit BT.709 limited-range metadata (TASK-P0D histogram audit):
        // matches the decoder-side assumption for HD sources so saturated
        // primaries round-trip without green-channel matrix compression.
        runCatching {
            format.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
            format.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            // SDR video transfer (BT.709 OETF); literal 1 is COLOR_TRANSFER_LINEAR,
            // which made ffprobe report color_transfer=linear on the exported MP4.
            format.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        // Real KEY_BITRATE_MODE (TASK-P0D §3.2): VBR/CBR/CRF->CQ gated by the
        // created encoder's own capabilities. KEY_QUALITY/qualityRange are
        // API 28, so CQ falls back to VBR below P.
        var wanted = requestedMode
        if (wanted == RateControlMode.BITRATE_MODE_CQ && Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            wanted = RateControlMode.BITRATE_MODE_VBR
        }
        val applied =
            when {
                encoderCapabilities?.isBitrateModeSupported(wanted) == true -> {
                    wanted
                }

                encoderCapabilities?.isBitrateModeSupported(RateControlMode.BITRATE_MODE_VBR) == true -> {
                    RateControlMode.BITRATE_MODE_VBR
                }

                else -> {
                    wanted
                }
            }
        runCatching { format.setInteger(MediaFormat.KEY_BITRATE_MODE, applied) }
        if (applied == RateControlMode.BITRATE_MODE_CQ && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val range = encoderCapabilities?.qualityRange
            val quality =
                if (range != null && range.upper > range.lower) {
                    range.lower + ((range.upper - range.lower) * 0.80f).roundToInt()
                } else {
                    80
                }
            runCatching { format.setInteger(MediaFormat.KEY_QUALITY, quality) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { format.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0) }
        }
        return format to applied
    }

    /** Build a multi-clip plan from the authoritative [ProjectState] snapshot. */
    private fun buildPlanFromProject(state: ProjectState): MultiClipExportPlan =
        MultiClipExportTimeline.fromProjectState(
            state = state,
            startUs = startUs,
            rangeUs = ExportRangePolicy.effectiveRangeUs(durationUs),
        )

    companion object {
        private const val DEFAULT_BIT_RATE = 12_000_000
        private const val DEFAULT_AUDIO_BIT_RATE = 192_000
    }
}
