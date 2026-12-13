/*
 * Kinetix3D Studio — engine-render
 * Hardware export: render the DAG into a MediaCodec input surface, drain the
 * encoder into a MediaMuxer, and hand the temp file to the caller for atomic
 * MediaStore publication. Runs on a dedicated thread with its own EGL context.
 *
 * Phase 6B adds (all backward-compatible defaulted parameters):
 *  - multi-clip sequential decoder handoff ([SequentialClipHandoff])
 *  - 6A OfflineAudioMixer integration with t = 0 AAC priming and an
 *    interleaved video/audio MediaMuxer.start() barrier ([ExportMuxerGate])
 *  - clean cancel teardown deleting partial `.tmp` files (0 leftovers)
 */

package com.kinetix3d.render.export

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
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
import com.kinetix3d.model.TrackType
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.model.VideoClipPayload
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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal fun RateControlMode.toBitrateMode(): Int = androidBitrateMode

data class ExportResult(
    val file: File,
    val frames: Int,
    val durationUs: Long,
    val mimeType: String,
    /** Encoded audio frames muxed (0 when audio is disabled). */
    val audioFrames: Int = 0,
)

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
    /** Single reused direct PCM buffer for AAC feeding (TASK-P0D §3.2). */
    private val audioPcmBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(2_048 * 2 * 2).order(ByteOrder.nativeOrder())

    private val audioPcmLock = Any()

    /**
     * Runs the export into a partial `.tmp` file, then atomically renames it to
     * [outputFile]. On cancel/failure the partial file is deleted in `finally`
     * (0 leftovers).
     */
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
            if (outputFile.exists()) outputFile.delete()
            check(partial.renameTo(outputFile)) { "Failed to publish export to $outputFile" }
            return result.copy(file = outputFile)
        } finally {
            // Clean cancel teardown: delete partial .tmp files (0 leftovers).
            if (partial.exists()) partial.delete()
        }
    }

    // ------------------------------------------------------------------
    // Single-clip export (pre-6B behavior, preserved)
    // ------------------------------------------------------------------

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
        val format = videoFormat(width, height, fps)
        val encoder = MediaCodec.createEncoderByType(mimeType)
        var inputSurface: Surface? = null
        var muxer: MediaMuxer? = null
        var core: EglCore? = null
        var pool: ReferenceCountedFboPool? = null
        var source: SynchronousVideoSource? = null
        var overlaySource: SynchronousVideoSource? = null
        var executor: DagRenderExecutor? = null
        var audioTask: AudioEncodeTask? = null
        try {
            try {
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (throwable: Throwable) {
                val w = format.getInteger(MediaFormat.KEY_WIDTH)
                val h = format.getInteger(MediaFormat.KEY_HEIGHT)
                throw IllegalStateException(
                    "Encoder does not support $w×$h; choose a lower export resolution",
                    throwable,
                )
            }
            inputSurface = encoder.createInputSurface()
            encoder.start()
            target.parentFile?.mkdirs()
            val mediaMuxer = MediaMuxer(target.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mediaMuxer
            val hasAudio = audioClips.isNotEmpty() && audioMixer != null
            val muxState = MuxState(mediaMuxer, expectVideo = true, expectAudio = hasAudio)
            if (hasAudio) {
                audioTask = startAudioEncoder(mediaMuxer, muxState, rangeUs, isCancelled)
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
                audioTask?.throwIfFailed()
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
                drainEncoder(
                    encoder,
                    info,
                    muxState,
                    MuxTrackKind.VIDEO,
                    endOfStream = false,
                    isCancelled = isCancelled,
                )
                onProgress((frameIndex + 1).toFloat() / frameCount)
            }
            encoder.signalEndOfInputStream()
            drainEncoder(encoder, info, muxState, MuxTrackKind.VIDEO, endOfStream = true, isCancelled = isCancelled)
            val audioFrames = audioTask?.await() ?: 0
            return ExportResult(target, frameCount, rangeUs, mimeType, audioFrames)
        } finally {
            runCatching { audioTask?.cancel() }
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

    // ------------------------------------------------------------------
    // Multi-clip export (Phase 6B)
    // ------------------------------------------------------------------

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
            throw IllegalArgumentException(
                "multi-clip plan has no video segments in range",
            )
        }
        val frameCount = ExportRangePolicy.frameCount(rangeUs, fps)
        val format = videoFormat(width, height, fps)
        val encoder = MediaCodec.createEncoderByType(mimeType)
        var inputSurface: Surface? = null
        var muxer: MediaMuxer? = null
        var core: EglCore? = null
        var pool: ReferenceCountedFboPool? = null
        var handoff: SequentialClipHandoff? = null
        var executor: DagRenderExecutor? = null
        var secondaryExecutor: DagRenderExecutor? = null
        var transitionCompositor: TransitionCompositor? = null
        var audioTask: AudioEncodeTask? = null
        var exportStage3dRef: Stage3DEngine? = null
        try {
            try {
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (throwable: Throwable) {
                throw IllegalStateException(
                    "Encoder does not support ${comp.width}×${comp.height}; choose a lower export resolution",
                    throwable,
                )
            }
            inputSurface = encoder.createInputSurface()
            encoder.start()
            target.parentFile?.mkdirs()
            val mediaMuxer = MediaMuxer(target.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mediaMuxer
            val hasAudio =
                (mixPlan?.tracks?.any { it.clips.isNotEmpty() } == true || audioClips.isNotEmpty()) &&
                    audioMixer != null
            val muxState = MuxState(mediaMuxer, expectVideo = true, expectAudio = hasAudio)
            if (hasAudio) {
                audioTask = startAudioEncoder(mediaMuxer, muxState, rangeUs, isCancelled)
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
            val needsStage3d =
                graph.nodes.values.any { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID } ||
                    projectState?.activeComposition()?.clips?.values?.any { clip ->
                        clip.nodeGraph.nodes.values
                            .any { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID }
                    } == true
            val exportStage3d =
                if (needsStage3d && !quirks.disableFilament3d) {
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
                audioTask?.throwIfFailed()
                val outputUs = ExportRangePolicy.relativePtsUs(frameIndex, fps)
                val active = MultiClipExportTimeline.activeSegmentsAt(plan, outputUs)
                if (active.isEmpty()) {
                    // Gap in the timeline: cleared frame (never a frozen stale frame).
                    android.opengl.GLES20.glClearColor(0f, 0f, 0f, 1f)
                    android.opengl.GLES20.glClear(android.opengl.GLES20.GL_COLOR_BUFFER_BIT)
                    egl.setPresentationTime(outputUs * 1_000L)
                    check(egl.swapBuffers()) { "eglSwapBuffers failed at frame $frameIndex" }
                    drainEncoder(
                        encoder,
                        info,
                        muxState,
                        MuxTrackKind.VIDEO,
                        endOfStream = false,
                        isCancelled = isCancelled,
                    )
                    onProgress((frameIndex + 1).toFloat() / frameCount)
                    continue
                }
                // Deterministic bottom-to-top Z-order: V1 base precedes V2 overlay.
                val ordered =
                    active.sortedWith(compareBy({ it.trackOrder }, { it.timelineStartUs }, { it.clipId }))
                val activeTransition =
                    plan.transitions.firstOrNull { outputUs in it.outputStartUs until it.outputEndUs }
                val transitionPair =
                    activeTransition?.let { cut ->
                        val outgoing = plan.videoSegments.firstOrNull { it.clipId == cut.outgoingClipId }
                        val incoming = plan.videoSegments.firstOrNull { it.clipId == cut.incomingClipId }
                        if (outgoing != null && incoming != null) outgoing to incoming else null
                    }
                val baseSegment = transitionPair?.first ?: ordered[0]
                val overlaySegment =
                    transitionPair?.second ?: if (activeTransition == null) ordered.getOrNull(1) else null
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
                        if (activeTransition != null) {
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
                drainEncoder(
                    encoder,
                    info,
                    muxState,
                    MuxTrackKind.VIDEO,
                    endOfStream = false,
                    isCancelled = isCancelled,
                )
                onProgress((frameIndex + 1).toFloat() / frameCount)
            }
            encoder.signalEndOfInputStream()
            drainEncoder(encoder, info, muxState, MuxTrackKind.VIDEO, endOfStream = true, isCancelled = isCancelled)
            val audioFrames = audioTask?.await() ?: 0
            return ExportResult(target, frameCount, rangeUs, mimeType, audioFrames)
        } finally {
            runCatching { audioTask?.cancel() }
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

    private fun videoFormat(
        width: Int,
        height: Int,
        fps: Double,
    ): MediaFormat =
        MediaFormat.createVideoFormat(mimeType, width, height).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
            )
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps.toInt().coerceAtLeast(1))
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            // Explicit BT.709 limited-range metadata (TASK-P0D histogram audit):
            // matches the decoder-side assumption for HD sources so saturated
            // primaries round-trip without green-channel matrix compression.
            runCatching {
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                // SDR video transfer (BT.709 OETF); literal 1 is COLOR_TRANSFER_LINEAR,
                // which made ffprobe report color_transfer=linear on the exported MP4.
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            }
            // Real KEY_BITRATE_MODE (TASK-P0D §3.2): VBR/CBR/CRF->CQ gated by capability.
            val wanted = rateControl.toBitrateMode()
            val supported = isBitrateModeSupported(mimeType, wanted)
            val applied =
                when {
                    supported -> {
                        wanted
                    }

                    isBitrateModeSupported(mimeType, RateControlMode.BITRATE_MODE_VBR) -> {
                        RateControlMode.BITRATE_MODE_VBR
                    }

                    else -> {
                        wanted
                    }
                }
            runCatching { setInteger(MediaFormat.KEY_BITRATE_MODE, applied) }
        }

    private fun isBitrateModeSupported(
        mime: String,
        mode: Int,
    ): Boolean {
        return runCatching {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            for (info in list.codecInfos) {
                if (!info.isEncoder) continue
                if (!info.supportedTypes.any { it.equals(mime, ignoreCase = true) }) continue
                val caps = info.getCapabilitiesForType(mime)
                if (caps.encoderCapabilities?.isBitrateModeSupported(mode) == true) return true
            }
            false
        }.getOrDefault(false)
    }

    /** Build a multi-clip plan from the authoritative [ProjectState] snapshot. */
    private fun buildPlanFromProject(state: ProjectState): MultiClipExportPlan {
        val comp = state.activeComposition()
        val videoTracks = comp.tracks.filter { it.type == TrackType.VIDEO }
        val clips =
            comp.clips.values
                .sortedBy { it.timelineInUs }
                .mapNotNull { clip ->
                    val track = comp.trackById(clip.trackId) ?: return@mapNotNull null
                    if (track.type != TrackType.VIDEO) return@mapNotNull null
                    val asset = clip.assetId?.let { state.mediaPool[it] } ?: return@mapNotNull null
                    val trackIndex = videoTracks.indexOfFirst { it.trackId == clip.trackId }
                    ExportClipSource(
                        clipId = clip.clipId,
                        sourcePath = asset.uri,
                        timelineInUs = clip.timelineInUs,
                        timelineOutUs = clip.timelineOutUs,
                        sourceInUs = clip.sourceInUs,
                        sourceOutUs = clip.sourceOutUs,
                        trackId = clip.trackId,
                        reversed = clip.reversed,
                        hasAudio = asset.kind == com.kinetix3d.model.AssetKind.VIDEO,
                        sourceWidth = asset.width,
                        sourceHeight = asset.height,
                        originalSourcePath = asset.uri,
                        trackOrder = if (trackIndex >= 0) trackIndex + 1 else 0,
                        timeRemap = clip.timeRemap,
                        nodeGraph = clip.nodeGraph,
                        blendMode = clip.blendMode,
                        isFreezeFrame = clip.sourceOutUs == clip.sourceInUs,
                    )
                }
        return MultiClipExportTimeline.plan(
            clips = clips,
            transitions = comp.transitions.toList(),
            startUs = startUs,
            rangeUs = ExportRangePolicy.effectiveRangeUs(durationUs),
        )
    }

    // ------------------------------------------------------------------
    // Shared muxer barrier + encoder drain
    // ------------------------------------------------------------------

    /** Shared video/audio muxer state guarded by [lock]. */
    private class MuxState(
        val muxer: MediaMuxer,
        expectVideo: Boolean,
        expectAudio: Boolean,
    ) {
        val lock = ReentrantLock()
        val condition = lock.newCondition()
        val gate = ExportMuxerGate().apply { expect(expectVideo, expectAudio) }
        var videoLastPtsUs: Long = Long.MIN_VALUE
        var audioLastPtsUs: Long = Long.MIN_VALUE
        var videoSamples: Int = 0
        var audioSamples: Int = 0

        /** Encoder audio packets seen (including dropped priming packets). */
        var audioEncoderPacketsSeen: Int = 0
    }

    /**
     * Drain one encoder into [state]'s muxer, participating in the interleaved
     * start barrier: the muxer starts only once every expected track has been
     * added.
     */
    private fun drainEncoder(
        encoder: MediaCodec,
        info: MediaCodec.BufferInfo,
        state: MuxState,
        kind: MuxTrackKind,
        endOfStream: Boolean,
        isCancelled: () -> Boolean,
    ) {
        val timeoutUs = if (endOfStream) EOS_TIMEOUT_US else 0L
        val deadline = if (endOfStream) System.nanoTime() + EOS_DRAIN_TIMEOUT_MS * 1_000_000L else Long.MAX_VALUE
        while (true) {
            if (isCancelled()) throw CancellationException("Export cancelled")
            if (endOfStream && System.nanoTime() > deadline) {
                throw IllegalStateException("Export encoder EOS drain timed out")
            }
            val outputIndex = encoder.dequeueOutputBuffer(info, timeoutUs)
            when {
                outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) return
                }

                outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    state.lock.withLock {
                        if (!state.gate.hasTrack(kind)) {
                            val track = state.muxer.addTrack(encoder.outputFormat)
                            val decision = state.gate.onTrackAdded(kind, track)
                            if (decision == MuxerStartDecision.START) {
                                state.muxer.start()
                                state.gate.markStarted()
                            }
                            state.condition.signalAll()
                        }
                    }
                }

                outputIndex >= 0 -> {
                    val buffer = encoder.getOutputBuffer(outputIndex)
                    if (buffer != null) {
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                            info.size = 0
                        }
                        if (info.size > 0) {
                            writeMuxedSample(state, kind, buffer, info)
                        }
                    }
                    encoder.releaseOutputBuffer(outputIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    /** Write one encoded sample once its track is started; bounded wait on the barrier. */
    private fun writeMuxedSample(
        state: MuxState,
        kind: MuxTrackKind,
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
    ) {
        state.lock.withLock {
            if (kind == MuxTrackKind.AUDIO) {
                // Drop priming-only encoder packets (see AacPriming): shifting
                // their PTS instead clamped two packets onto PTS 0 and kept a
                // trailing priming packet, inflating the container duration
                // by one AAC frame beyond the exact fed PCM duration.
                val packetIndex = state.audioEncoderPacketsSeen++
                if (AacPriming.shouldDropPrimingPacket(packetIndex, audioSampleRate)) return
            }
            val waitDeadline = System.nanoTime() + MUXER_START_WAIT_MS * 1_000_000L
            while (!state.gate.canWrite(kind) && System.nanoTime() < waitDeadline) {
                // If the other expected track never arrives, start with what we have.
                if (!state.gate.isStarted() && state.gate.hasTrack(kind) &&
                    state.gate.trackIndex(otherKind(kind)) < 0
                ) {
                    // Allow a start once the wait expires (handled below).
                }
                state.condition.await(20L, TimeUnit.MILLISECONDS)
            }
            if (!state.gate.canWrite(kind)) {
                if (!state.gate.isStarted() && state.gate.hasTrack(kind)) {
                    // Fallback: start with the present tracks to avoid deadlock.
                    state.muxer.start()
                    state.gate.markStarted()
                    state.condition.signalAll()
                }
            }
            if (!state.gate.canWrite(kind)) return
            buffer.position(info.offset)
            buffer.limit(info.offset + info.size)
            val lastPts = if (kind == MuxTrackKind.VIDEO) state.videoLastPtsUs else state.audioLastPtsUs
            val candidate =
                if (kind == MuxTrackKind.AUDIO) {
                    AacPriming.adjustedOutputPtsUs(info.presentationTimeUs, audioSampleRate, lastPts)
                } else {
                    if (lastPts ==
                        Long.MIN_VALUE
                    ) {
                        info.presentationTimeUs.coerceAtLeast(0L)
                    } else {
                        maxOf(
                            info.presentationTimeUs,
                            lastPts + 1L,
                        )
                    }
                }
            info.presentationTimeUs = candidate
            if (kind == MuxTrackKind.VIDEO) {
                state.videoLastPtsUs = candidate
                state.videoSamples++
            } else {
                state.audioLastPtsUs = candidate
                state.audioSamples++
            }
            state.muxer.writeSampleData(state.gate.trackIndex(kind), buffer, info)
        }
    }

    private fun otherKind(kind: MuxTrackKind): MuxTrackKind =
        if (kind == MuxTrackKind.VIDEO) MuxTrackKind.AUDIO else MuxTrackKind.VIDEO

    // ------------------------------------------------------------------
    // Audio encoding (6A OfflineAudioMixer -> AAC, t = 0 priming)
    // ------------------------------------------------------------------

    /** Background AAC encoder fed by [OfflineAudioMixer.mix]. */
    private inner class AudioEncodeTask(
        private val encoder: MediaCodec,
    ) {
        var thread: Thread? = null

        var drainThread: Thread? = null

        @Volatile private var failure: Throwable? = null

        @Volatile private var framesEncoded: Int = 0

        @Volatile private var cancelled = false

        fun setFailure(t: Throwable) {
            failure = t
        }

        fun addFrames(n: Int) {
            framesEncoded += n
        }

        fun isCancelled(): Boolean = cancelled

        fun throwIfFailed() {
            failure?.let { throw IllegalStateException("Audio export failed", it) }
        }

        fun await(): Int {
            thread?.join(AUDIO_ENCODE_JOIN_TIMEOUT_MS)
            drainThread?.join(AUDIO_ENCODE_JOIN_TIMEOUT_MS)
            throwIfFailed()
            // Never silently degrade to a video-only mux: a live thread here means
            // the encoder deadlocked or timed out mid-stream.
            check(thread?.isAlive != true && drainThread?.isAlive != true) { "Audio encode timed out" }
            return framesEncoded
        }

        fun cancel() {
            cancelled = true
            thread?.interrupt()
            drainThread?.interrupt()
            runCatching { thread?.join(1_000L) }
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
        }
    }

    private fun startAudioEncoder(
        muxer: MediaMuxer,
        state: MuxState,
        rangeUs: Long,
        isCancelled: () -> Boolean,
    ): AudioEncodeTask {
        val mixer = requireNotNull(audioMixer)
        // Audio decoders are deliberately NOT gated by this session's video
        // DecoderPool (DECISION-P0INT-CLOSURE Q2): the software AAC decoder
        // must not consume a hardware video slot (Tier-2 pool=2, Tier-3=1).
        // The pool above gates video sources only.
        Log.d(
            TAG,
            "audio encode start clips=${audioClips.size} hasMixPlan=${mixPlan != null}",
        )
        Log.d(
            "KinetixAudioDiag",
            "audioEncode start hasMixPlan=${mixPlan != null} " +
                "planTracks=${mixPlan?.tracks?.size ?: 0} " +
                "planClips=${mixPlan?.tracks?.sumOf { it.clips.size } ?: 0} " +
                "planPaths=${mixPlan?.tracks?.flatMap { t -> t.clips.map { it.sourcePath } }.orEmpty()} " +
                "legacyClips=${audioClips.map { it.sourcePath }}",
        )
        val format =
            MediaFormat.createAudioFormat(audioMimeType, audioSampleRate, audioChannels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, audioBitRate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, AUDIO_MAX_INPUT_SIZE)
            }
        val encoder = MediaCodec.createEncoderByType(audioMimeType)
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()
        val task = AudioEncodeTask(encoder)
        // Dedicated drain thread: MediaCodec encoders need concurrent output draining
        // while PCM is fed, otherwise the output queue fills, input buffers never free
        // up, and feeding deadlocks (previously surfacing as a silent video-only mux
        // after the 60 s join timeout).
        val drainThread =
            Thread({
                val info = MediaCodec.BufferInfo()
                try {
                    while (!task.isCancelled()) {
                        val index = encoder.dequeueOutputBuffer(info, EOS_TIMEOUT_US)
                        when {
                            index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                state.lock.withLock {
                                    if (!state.gate.hasTrack(MuxTrackKind.AUDIO) && !state.gate.isStarted()) {
                                        val track = state.muxer.addTrack(encoder.outputFormat)
                                        val decision = state.gate.onTrackAdded(MuxTrackKind.AUDIO, track)
                                        if (decision == MuxerStartDecision.START) {
                                            state.muxer.start()
                                            state.gate.markStarted()
                                        }
                                        state.condition.signalAll()
                                    }
                                }
                            }

                            index >= 0 -> {
                                val buffer = encoder.getOutputBuffer(index)
                                if (buffer != null) {
                                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                                    if (info.size > 0) writeMuxedSample(state, MuxTrackKind.AUDIO, buffer, info)
                                }
                                encoder.releaseOutputBuffer(index, false)
                                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return@Thread
                            }
                        }
                    }
                } catch (throwable: Throwable) {
                    if (!task.isCancelled()) task.setFailure(throwable)
                }
            }, "kinetix-audio-drain")
        task.drainThread = drainThread
        drainThread.start()
        val thread =
            Thread({
                try {
                    var fedFrames = 0L
                    val plan = mixPlan
                    if (plan != null) {
                        // Shared StreamingMultiTrackMixer (preview-identical math, TASK-P0D §3.2).
                        mixer.mixToPcmConsumer(
                            plan = plan,
                            startUs = startUs.coerceAtLeast(0L),
                            endUs = startUs.coerceAtLeast(0L) + rangeUs,
                            onBlockPcm16 = { bytes, offset, length ->
                                if (task.isCancelled() || isCancelled()) {
                                    throw CancellationException("Export cancelled")
                                }
                                fedFrames += feedPcmBytes(encoder, bytes, offset, length, fedFrames, task)
                            },
                            isCancelled = { task.isCancelled() || isCancelled() },
                        )
                    } else {
                        mixer.mix(audioClips, startUs.coerceAtLeast(0L), rangeUs) { block ->
                            if (task.isCancelled() || isCancelled()) throw CancellationException("Export cancelled")
                            fedFrames += feedAudioBlock(encoder, block, fedFrames, task)
                        }
                    }
                    Log.d(
                        "KinetixAudioDiag",
                        "audio fedFrames=$fedFrames rangeUs=$rangeUs hasMixPlan=${plan != null}",
                    )
                    queueAudioEos(encoder)
                } catch (throwable: Throwable) {
                    if (!task.isCancelled()) task.setFailure(throwable)
                }
            }, "kinetix-audio-export")
        task.thread = thread
        thread.start()
        return task
    }

    /**
     * Queue [pcm] into [encoder] in whole-frame chunks with one monotonic PTS
     * per chunk. Shared by both audio feed paths, so 32-bit frame overflow,
     * duplicate per-chunk PTS, unaligned PCM splits and input slot leaks are
     * impossible. Returns the number of frames queued.
     */
    private fun queuePcmBuffer(
        encoder: MediaCodec,
        pcm: ByteBuffer,
        channels: Int,
        fedFrames: Long,
        task: AudioEncodeTask,
    ): Long {
        val bytesPerFrame = channels * 2
        var queued = 0
        while (queued < pcm.limit()) {
            if (task.isCancelled()) throw CancellationException("Export cancelled")
            val index = encoder.dequeueInputBuffer(INPUT_TIMEOUT_US)
            if (index >= 0) {
                val input = encoder.getInputBuffer(index) ?: continue
                input.clear()
                val chunkFramesOffset = (queued / bytesPerFrame).toLong()
                val chunkPtsUs = AacPriming.inputPtsUs(fedFrames + chunkFramesOffset, audioSampleRate)
                val chunk = (minOf(input.remaining(), pcm.limit() - queued) / bytesPerFrame) * bytesPerFrame
                if (chunk <= 0) {
                    encoder.queueInputBuffer(index, 0, 0, chunkPtsUs, 0)
                    break
                }
                val slice =
                    pcm.duplicate().apply {
                        position(queued)
                        limit(queued + chunk)
                    }
                input.put(slice)
                encoder.queueInputBuffer(index, 0, chunk, chunkPtsUs, 0)
                queued += chunk
            }
        }
        val writtenFrames = queued / bytesPerFrame
        task.addFrames(writtenFrames)
        return writtenFrames.toLong()
    }

    /** Feed one interleaved stereo float block; returns frames consumed. */
    private fun feedAudioBlock(
        encoder: MediaCodec,
        block: FloatArray,
        fedFrames: Long,
        task: AudioEncodeTask,
    ): Long {
        val channels = audioChannels.coerceAtLeast(1)
        val frames = block.size / channels
        if (frames == 0) return 0L
        val pcm =
            synchronized(audioPcmLock) {
                val needed = frames * channels * 2
                val buf =
                    if (audioPcmBuffer.capacity() >= needed) {
                        audioPcmBuffer
                    } else {
                        ByteBuffer.allocateDirect(needed).order(ByteOrder.nativeOrder())
                    }
                buf.clear()
                for (sample in block) {
                    val clamped = sample.coerceIn(-1f, 1f)
                    buf.putShort((clamped * 32767f).toInt().toShort())
                }
                buf.flip()
                buf
            }
        return queuePcmBuffer(encoder, pcm, channels, fedFrames, task)
    }

    /** Feed pre-packed PCM16 LE bytes (from StreamingMultiTrackMixer) to the AAC encoder. */
    private fun feedPcmBytes(
        encoder: MediaCodec,
        bytes: ByteArray,
        offset: Int,
        length: Int,
        fedFrames: Long,
        task: AudioEncodeTask,
    ): Long {
        val channels = audioChannels.coerceAtLeast(1)
        val frames = length / (channels * 2)
        if (frames == 0) return 0L
        val pcm =
            synchronized(audioPcmLock) {
                val needed = length
                val buf =
                    if (audioPcmBuffer.capacity() >= needed) {
                        audioPcmBuffer
                    } else {
                        ByteBuffer.allocateDirect(needed).order(ByteOrder.nativeOrder())
                    }
                buf.clear()
                buf.put(bytes, offset, length)
                buf.flip()
                buf
            }
        return queuePcmBuffer(encoder, pcm, channels, fedFrames, task)
    }

    private fun queueAudioEos(encoder: MediaCodec) {
        val deadline = System.nanoTime() + EOS_DRAIN_TIMEOUT_MS * 1_000_000L
        while (System.nanoTime() < deadline) {
            val index = encoder.dequeueInputBuffer(INPUT_TIMEOUT_US)
            if (index >= 0) {
                encoder.queueInputBuffer(index, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                return
            }
        }
        throw IllegalStateException("Audio encoder EOS queue timed out")
    }

    companion object {
        private const val TAG = "KinetixExport"
        private const val DEFAULT_BIT_RATE = 12_000_000
        private const val DEFAULT_AUDIO_BIT_RATE = 192_000
        private const val EOS_TIMEOUT_US = 10_000L
        private const val INPUT_TIMEOUT_US = 10_000L
        private const val EOS_DRAIN_TIMEOUT_MS = 10_000L
        private const val AUDIO_ENCODE_JOIN_TIMEOUT_MS = 60_000L
        private const val AUDIO_MAX_INPUT_SIZE = 16_384
        private const val MUXER_START_WAIT_MS = 2_000L
    }
}
