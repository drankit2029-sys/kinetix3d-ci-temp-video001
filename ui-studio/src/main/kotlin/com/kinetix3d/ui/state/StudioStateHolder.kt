/*
 * Kinetix3D Studio — :ui-studio
 * @Stable UI/shell state holder. Owns the non-delegated hot state (playhead,
 * viewer split) plus every modal/focus flag, and wires the five coordinators.
 *
 * KinetixRecomp == 0 invariant: playheadUsState is a non-delegated
 * MutableLongState and must only be read from leaf draw/layout/effect scopes,
 * never from KinetixStudioApp's root composition body.
 */

package com.kinetix3d.ui.state

import android.content.Context
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.IntRect
import com.kinetix3d.media.StreamingBeatAnalyzer
import com.kinetix3d.media.StreamingBeatResult
import com.kinetix3d.model.AudioClipPayload
import com.kinetix3d.model.CopiedCurve
import com.kinetix3d.model.CopiedFxStack
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.render.KinetixRenderView
import com.kinetix3d.render.RenderStats
import com.kinetix3d.ui.AxisLock
import com.kinetix3d.ui.CurveParamTarget
import com.kinetix3d.ui.GraphEditorMode
import com.kinetix3d.ui.SafeZonePreset
import com.kinetix3d.ui.StudioFocusMode
import com.kinetix3d.ui.StudioWorkspaceMode
import com.kinetix3d.ui.ViewportOverlayMode
import com.kinetix3d.ui.emptyProjectState
import com.kinetix3d.ui.workspace.WorkspaceBspController
import com.kinetix3d.ui.workspace.WorkspaceFormFactor
import com.kinetix3d.ui.workspace.WorkspacePaneType
import com.kinetix3d.ui.workspace.allLeaves
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** TASK-009A §2.2: strictly monotonic transient banner event (repeats always re-trigger). */
data class StatusBannerEvent(
    val seq: Long,
    val message: String,
)

/**
 * TASK-012A: audio-reactive envelopes captured by beat detection — the
 * three-band (bass/mid/high) envelopes plus the broadband RMS envelope,
 * sampled live by the zero-recomposition audio-band feed.
 */
data class AudioReactiveEnvelopes(
    val bands: com.kinetix3d.media.ThreeBandEnvelope,
    val rms: com.kinetix3d.media.AudioEnvelope,
)

@Stable
class StudioStateHolder(
    initialProject: ProjectState = emptyProjectState(),
    initialMediaPath: String? = null,
    initialFormFactor: WorkspaceFormFactor = WorkspaceFormFactor.STANDARD_PORTRAIT,
) {
    // ---- Non-delegated hot state (NEVER read in the root composition body) ----
    val playheadUsState: MutableLongState = mutableLongStateOf(0L)
    val splitFractionState: MutableFloatState = mutableFloatStateOf(0.5f)

    // ---- TASK-012D BSP workspace controller (single SurfaceView arbiter) ----
    val bspController = WorkspaceBspController(initialFormFactor)
    val showSaveWorkspacePresetDialogState = mutableStateOf(false)

    // ---- Coordinators ----
    val playback = PlaybackCoordinator(playheadUsState)
    val timeline = TimelineEditCoordinator(initialProject)
    val mediaImport = MediaImportCoordinator(initialMediaPath)
    val nodeGraph = NodeGraphCoordinator()
    val export = ExportCoordinator()

    /** Shared clip selection (owned by the timeline coordinator). */
    val selectedClipIdState: MutableState<String?> get() = timeline.selectedClipIdState

    // ---- Workspace / shell ----
    val workspaceModeState = mutableStateOf(StudioWorkspaceMode.TIMELINE)
    val previewVisibleState = mutableStateOf(true)
    val viewportOverlayModeState = mutableStateOf(ViewportOverlayMode.NONE)
    val focusModeState = mutableStateOf(StudioFocusMode.BALANCED)
    val sidePanelTabState = mutableIntStateOf(0)
    val lowerDeckTabState = mutableIntStateOf(0)
    val previewFullscreenState = mutableStateOf(false)
    val compareNodeIdState = mutableStateOf<String?>(null)
    val showPortraitSheetState = mutableStateOf(false)
    val showTrackpadSheetState = mutableStateOf(false)
    val graphEditorModeState = mutableStateOf(GraphEditorMode.VALUE)
    val selectedCurveParamState = mutableStateOf<CurveParamTarget?>(null)

    /** Portrait inspector sheet target node (owned here so clip switches can prune it). */
    val portraitInspectorNodeIdState = mutableStateOf<String?>(null)

    // ---- Modals / focus flags ----
    val showSettingsState = mutableStateOf(false)
    val showProjectsState = mutableStateOf(false)
    val showMediaState = mutableStateOf(false)
    val showMarkersState = mutableStateOf(false)
    val showShortcutsState = mutableStateOf(false)
    val showEqState = mutableStateOf(false)
    val showOperatorSearchState = mutableStateOf(false)
    val operatorSearchActiveState = mutableStateOf(false)
    val tagAssetIdState = mutableStateOf<String?>(null)
    val tagTextState = mutableStateOf("")
    val precisionPillActiveState = mutableStateOf(false)
    val textInputFocusedRawState = mutableStateOf(false)
    val showPresetShareSheetState = mutableStateOf(false)
    val showPrivacySheetState = mutableStateOf(false)
    val showStarterTemplatesState = mutableStateOf(false)
    val showPermissionsHubState = mutableStateOf(false)
    val showOssLicensesState = mutableStateOf(false)

    // ---- TASK-013D inspector half-sheet / Add FX / pin ----

    /** Non-modal Portrait inspector sheet visibility (zero scrim). */
    val showInspectorHalfSheetState = mutableStateOf(false)

    /** Active half-sheet pill: 0 = FX, 1 = Transform, 2 = Color / Mask, 3 = 3D / GLSL. */
    val inspectorHalfSheetTabState = mutableIntStateOf(0)

    /** + Add FX browser sheet visibility. */
    val showAddFxSheetState = mutableStateOf(false)

    /** True while the inspector is docked in the BSP instead of floating. */
    val isInspectorPinnedState = mutableStateOf(false)

    // ---- Timeline range ----
    val inPointUsState = mutableLongStateOf(0L)
    val outPointUsState = mutableLongStateOf(0L)
    val beatMarkersUsState = mutableStateOf<List<Long>>(emptyList())
    val beatSnapEnabledState = mutableStateOf(true)
    val beatSensitivityState = mutableFloatStateOf(0.5f)
    val isDetectingBeatsState = mutableStateOf(false)
    val detectedBpmState = mutableStateOf(0f)
    val showBeatMarkersState = mutableStateOf(true)
    val beatDetectStatusMessageState = mutableStateOf("")
    val thermalOverrideForDebugState = mutableStateOf<String?>(null)
    var beatDetectJob: Job? = null

    /**
     * TASK-026 §3.3: analyzer seam (production = [StreamingBeatAnalyzer.analyze]) so JVM tests can
     * exercise decode-failure preservation without a MediaCodec.
     */
    var beatAnalyzer: (String, Context, Float, () -> Boolean) -> StreamingBeatResult =
        { path, ctx, sensitivity, isCancelled ->
            StreamingBeatAnalyzer.analyze(
                path = path,
                context = ctx,
                sensitivity = sensitivity,
                isCancelled = isCancelled,
            )
        }

    // ---- TASK-012A: audio-reactive + AI tracking/cutout state ----
    val audioBandsState = mutableStateOf<AudioReactiveEnvelopes?>(null)
    val isTrackingMotionState = mutableStateOf(false)
    val trackingProgressState = mutableFloatStateOf(0f)
    val trackingStatusMessageState = mutableStateOf<String?>(null)
    val isGeneratingMatteState = mutableStateOf(false)
    val matteStatusMessageState = mutableStateOf<String?>(null)
    val activeMattePathState = mutableStateOf<String?>(null)
    var motionTrackJob: Job? = null
    var matteGenJob: Job? = null
    val rippleModeState = mutableStateOf(false)
    val syncLockState = mutableStateOf(false)

    // ---- Persistence status ----
    val persistenceStatusState = mutableStateOf("in-memory demo")

    // ---- TASK-009A §2.2: transient user-action status banner (decoupled from
    // background persistenceStatusState) ----
    private var statusBannerSeq: Long = 0L
    val statusBannerEventState = mutableStateOf<StatusBannerEvent?>(null)

    fun postStatusBanner(message: String) {
        if (message.isBlank()) return
        statusBannerSeq += 1L
        statusBannerEventState.value = StatusBannerEvent(seq = statusBannerSeq, message = message)
        // Safe in non-Android-mocked :ui-studio JVM unit tests (no unitTests.isReturnDefaultValues).
        runCatching {
            android.util.Log.i(
                "KinetixWorkflow",
                "event=status_banner seq=$statusBannerSeq message=$message",
            )
        }
    }

    // ---- TASK-009A §2.2: creator clipboard & extraction guard ----
    val isExtractingAudioState = mutableStateOf(false)
    val copiedFxStackState = mutableStateOf<CopiedFxStack?>(null)
    val copiedCurveState = mutableStateOf<CopiedCurve?>(null)

    // ---- Viewport / preview ----
    val renderViewState = mutableStateOf<KinetixRenderView?>(null)
    val renderStatsState = mutableStateOf(RenderStats())
    val previewBoundsState = mutableStateOf(IntRect.Zero)
    val rootCoordsHolder: Array<LayoutCoordinates?> = arrayOfNulls(1)
    val onionSkinEnabledState = mutableStateOf(false)
    val loupeActiveState = mutableStateOf(false)
    val loupeAnchorPxState = mutableStateOf(Offset.Zero)
    val loupeContainerSizeState = mutableStateOf(Size.Zero)
    val previewAxisLockState = mutableStateOf(AxisLock.NONE)
    val safeZonePresetState = mutableStateOf(SafeZonePreset.OFF)
    val selectedPenVertexIndexState = mutableStateOf<Int?>(null)
    val uniformScaleLockState = mutableStateOf(true)
    val activeTrackpadModeState = mutableStateOf(com.kinetix3d.ui.OmniTrackpadMode.MOVE)
    val showLandscapeFxDrawerState = mutableStateOf(false)

    // ---- Audio EQ ----
    val eqLowDbState = mutableStateOf(0f)
    val eqMidDbState = mutableStateOf(0f)
    val eqHighDbState = mutableStateOf(0f)

    // ---- Convenience derived flags ----
    val viewerSplitEnabled: Boolean get() = viewportOverlayModeState.value == ViewportOverlayMode.VIEWER_SPLIT
    val polygonPenEnabled: Boolean get() = viewportOverlayModeState.value == ViewportOverlayMode.POLYGON_PEN
    val stage3DCameraMode: Boolean get() = viewportOverlayModeState.value == ViewportOverlayMode.STAGE_3D_CAMERA

    init {
        // TASK-012D: BSP -> legacy workspace state bridges. Preview visibility parks
        // the permanently mounted SurfaceView at 0x0 (surfaceDestroyed == 0) when the
        // active tree has no VIEWPORT leaf; workspace mode stays Node Studio aware.
        bspController.onPreviewVisibilityChanged = { visible ->
            previewVisibleState.value = visible
        }
        bspController.onWorkspaceModeSync = {
            val nodeStudioActive =
                bspController.rootState.value
                    .allLeaves()
                    .any { it.type == WorkspacePaneType.NODE_STUDIO }
            workspaceModeState.value =
                if (nodeStudioActive) StudioWorkspaceMode.NODE_STUDIO else StudioWorkspaceMode.TIMELINE
        }
    }

    fun cancelBeatDetection() {
        beatDetectJob?.cancel()
        beatDetectJob = null
        isDetectingBeatsState.value = false
    }

    /** TASK-012A: cancels in-flight motion-tracking / matte jobs (root dispose). */
    fun cancelAiJobs() {
        motionTrackJob?.cancel()
        motionTrackJob = null
        matteGenJob?.cancel()
        matteGenJob = null
        isTrackingMotionState.value = false
        trackingProgressState.floatValue = 0f
        trackingStatusMessageState.value = null
        isGeneratingMatteState.value = false
        matteStatusMessageState.value = null
    }

    /**
     * TASK-012A: single atomic multi-mutator commit. When [clipId] is non-null
     * but no longer present in the active composition (deleted while an AI job
     * ran), returns [baseGraph] immediately without mutating the studio graph
     * or the timeline. A locked track rejects the commit with "Unlock track to
     * edit" feedback and zero graph/Undo mutation. Otherwise computes the
     * transform, always syncs the Node Studio graph via [nodeGraph.mutateGraph],
     * and — for a real clip — records exactly one timeline undo/persist entry.
     * A null [clipId] (empty project) mutates only the active graph.
     */
    fun commitClipNodeGraph(
        clipId: String?,
        baseGraph: NodeGraph,
        label: String,
        transform: (NodeGraph) -> NodeGraph,
    ): NodeGraph {
        val clips = timeline.demoState.activeComposition().clips
        if (clipId != null && clipId !in clips) return baseGraph
        if (clipId != null && timeline.isClipOnLockedTrack(clipId)) {
            postStatusBanner("Unlock track to edit")
            return baseGraph
        }
        val updated = transform(baseGraph)
        nodeGraph.mutateGraph(baseGraph) { updated }
        if (clipId != null) {
            timeline.updateClipNodeGraph(clipId, updated, label)
        }
        return updated
    }

    /**
     * Clears transient drag overrides and prunes dangling node/compare/curve/pen/
     * portrait-inspector selections whenever the active clip changes, is deselected, or
     * is restored by Undo/Redo.
     */
    fun resyncSelectionAndTransientState(
        activeGraph: NodeGraph?,
        clearAllSelections: Boolean = false,
    ) {
        nodeGraph.transientMutationManager.clearAll()
        renderViewState.value?.setTransientOverrides(TransientOverrideMap.EMPTY)
        nodeGraph.glslCompileErrorState.value = null
        val validNodeIds = if (clearAllSelections) emptySet() else activeGraph?.nodes?.keys.orEmpty()
        if (clearAllSelections || nodeGraph.selectedNodeStudioIdState.value !in validNodeIds) {
            nodeGraph.selectedNodeStudioIdState.value = null
        }
        if (clearAllSelections || compareNodeIdState.value !in validNodeIds) {
            compareNodeIdState.value = null
        }
        if (clearAllSelections || selectedCurveParamState.value?.nodeId !in validNodeIds) {
            selectedCurveParamState.value = null
        }
        if (clearAllSelections || portraitInspectorNodeIdState.value !in validNodeIds) {
            portraitInspectorNodeIdState.value = null
        }
        selectedPenVertexIndexState.value = null
    }

    fun launchBeatDetection(
        scope: CoroutineScope,
        context: Context,
    ) {
        if (isDetectingBeatsState.value) return
        val comp = timeline.demoState.activeComposition()
        val selectedUri =
            selectedClipIdState.value?.let { comp.clips[it]?.assetId }?.let { timeline.demoState.mediaPool[it]?.uri }
        val firstAudioUri =
            comp.clips.values
                .firstOrNull { it.payload is AudioClipPayload }
                ?.assetId
                ?.let { timeline.demoState.mediaPool[it]?.uri }
        val sourcePath = selectedUri ?: firstAudioUri ?: mediaImport.activeMediaPathState.value
        if (sourcePath.isNullOrBlank()) {
            beatDetectStatusMessageState.value = "Import a video or audio clip first"
            return
        }
        // Close the double-launch race and the cancelled-scope stuck spinner: the
        // flag is set synchronously before the lazy job starts.
        if (isDetectingBeatsState.value || !scope.isActive) return
        isDetectingBeatsState.value = true
        beatDetectStatusMessageState.value = "Detecting beats\u2026"
        lateinit var currentJob: Job
        currentJob =
            scope.launch(start = CoroutineStart.LAZY, context = Dispatchers.Main) {
                val launchContext = currentCoroutineContext()
                try {
                    val sensitivity = beatSensitivityState.floatValue
                    val result =
                        withContext(Dispatchers.IO) {
                            beatAnalyzer(sourcePath, context.applicationContext, sensitivity) {
                                !launchContext.isActive
                            }
                        }
                    // TASK-026 §3.3: never mutate markers/bands after the launch scope died.
                    if (!launchContext.isActive) throw CancellationException("Beat detection cancelled")
                    runCatching {
                        android.util.Log.i(
                            "KinetixWorkflow",
                            "event=beat_detect count=${result.beatPtsUs.size} bpm=${result.bpm}",
                        )
                    }
                    audioBandsState.value =
                        if (result.hasAudioTrack) {
                            AudioReactiveEnvelopes(result.threeBandEnvelope, result.envelope)
                        } else {
                            null
                        }
                    if (!result.hasAudioTrack) {
                        beatDetectStatusMessageState.value = "No audio track found"
                    } else {
                        beatMarkersUsState.value = result.beatPtsUs
                        detectedBpmState.value = result.bpm
                        beatDetectStatusMessageState.value =
                            if (result.beatPtsUs.isEmpty()) {
                                "No beats detected"
                            } else {
                                "Detected ${result.bpm.toInt()} BPM \u00b7 ${result.beatPtsUs.size} beats"
                            }
                    }
                } catch (ce: CancellationException) {
                    beatDetectStatusMessageState.value = "Beat detection cancelled"
                    throw ce
                } catch (t: Throwable) {
                    runCatching { android.util.Log.w("KinetixWorkflow", "event=beat_detect_error", t) }
                    beatDetectStatusMessageState.value =
                        "Beat detection failed: ${t.message ?: t::class.simpleName}"
                } finally {
                    if (beatDetectJob === currentJob) {
                        isDetectingBeatsState.value = false
                        beatDetectJob = null
                    }
                }
            }
        beatDetectJob = currentJob
        if (!currentJob.start() && beatDetectJob === currentJob) {
            isDetectingBeatsState.value = false
            beatDetectJob = null
        }
    }

    // ---- Composition-injected shell callbacks ----
    var canExport4k: Boolean = true
    var onOpenProject: (String) -> Unit = {}
    var onNewProject: () -> Unit = {}
}
