/*
 * Kinetix3D Studio — composition root.
 *
 * The god-file is decomposed into:
 *   - state/StudioStateHolder + 5 coordinators (playback, timeline edit, media
 *     import, node graph, export) owning all UI state and non-composable logic
 *   - StudioDialogs.kt (Obsidian sheets/panels/dialogs)
 *   - StudioViewportContainer.kt (Layer-1 preview + Layer-2 fullscreen exit)
 *
 * KinetixRecomp == 0 invariant: playheadUsState is non-delegated and is never
 * read in this file's root composition body; leaf scopes read it through
 * provider lambdas only.
 */

package com.kinetix3d.ui

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.media.AllIntraProxyWorker
import com.kinetix3d.media.ClipAudioDuckingStore
import com.kinetix3d.media.DecoderPoolManager
import com.kinetix3d.media.MasterDspConfig
import com.kinetix3d.media.MediaSourcePathValidator
import com.kinetix3d.media.MediaSourceValidation
import com.kinetix3d.media.ScheduledClip
import com.kinetix3d.media.ThermalThrottlePolicy
import com.kinetix3d.media.TimelineAudioMixPlan
import com.kinetix3d.model.AudioClipPayload
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.DirtyRenderLock
import com.kinetix3d.model.GpuCodecQuirks
import com.kinetix3d.model.HardwareTier
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.PresetShareCardCodec
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.StudioClipboardHelper
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.model.VideoClipPayload
import com.kinetix3d.model.VideoMime
import com.kinetix3d.model.displayName
import com.kinetix3d.platform.api.PlatformApi
import com.kinetix3d.platform.api.ThermalStatus
import com.kinetix3d.platform.project.ImportArchiveResult
import com.kinetix3d.platform.project.LoadResult
import com.kinetix3d.platform.project.ProjectStore
import com.kinetix3d.platform.project.ProjectSummary
import com.kinetix3d.render.BlendModeMapper
import com.kinetix3d.render.KinetixRenderView
import com.kinetix3d.render.LoupeSpec
import com.kinetix3d.render.OnionSkinConfig
import com.kinetix3d.render.demoClipGraph
import com.kinetix3d.ui.state.StatusBannerEvent
import com.kinetix3d.ui.state.StudioPreferencesStore
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioBottomSheet
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.StudioThemeId
import com.kinetix3d.ui.workspace.WorkspaceBspRenderer
import com.kinetix3d.ui.workspace.WorkspacePaneType
import com.kinetix3d.ui.workspace.allLeaves
import com.kinetix3d.ui.workspace.classifyWorkspaceFormFactor
import com.kinetix3d.ui.workspace.findViewportPaneIds
import com.kinetix3d.ui.workspace.readCustomPresets
import com.kinetix3d.ui.workspace.readOrDefault
import com.kinetix3d.ui.workspace.writeAtomic
import com.kinetix3d.ui.workspace.writeCustomPresetsAtomic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

private const val EXPORT_DEMO_US = 3_000_000L

/** Shared idle flow for previews / callers that do not export. */
private val IdleExportStateFlow: StateFlow<ExportState> = MutableStateFlow(ExportState.Idle)

private val EmptyDeepLinkFlow: StateFlow<String?> = MutableStateFlow(null)

data class DebugAutomationConfig(
    val importPath: String? = null,
    val autoPlay: Boolean = false,
    val fullscreen: Boolean = false,
    val exportInUs: Long = -1L,
    val exportOutUs: Long = -1L,
    val cancelAfterMs: Long = -1L,
    val openTrackpad: Boolean = false,
    val openGraphEditor: Boolean = false,
    val enableOnionSkin: Boolean = false,
    val enablePolygonPen: Boolean = false,
    // Phase 5D (3 unique = false defaults, zero collision with existing keys)
    val openNodeStudio: Boolean = false,
    val openOperatorSearch: Boolean = false,
    val enableViewerSplit: Boolean = false,
    // Phase 6D (4 unique FLAG_DEBUGGABLE-gated snake-case extras)
    val openExportSheet: Boolean = false,
    val openStage3D: Boolean = false,
    val openGlslEditor: Boolean = false,
    val exportFormat: String? = null,
    // TASK-006F deterministic paused-frame extras (Gate B)
    val debugFx: String? = null,
    val seekUs: Long = -1L,
    // TASK-008E P0-1/P0-4: real SAF content:// import path for Gate 2 (debuggable only).
    val importUri: String? = null,
    // TASK-009A §3.4: "append" appends a new V1 clip instead of rebinding V1.
    val importMode: String? = null,
    val openProjects: Boolean = false,
    val openSettings: Boolean = false,
    val detectBeats: Boolean = false,
    val simulateThermalLevel: String? = null,
    val sidePanelTab: Int? = null,
    // TASK-012A automation extras (FLAG_DEBUGGABLE-gated, parsed in :app).
    val importGlbPath: String? = null,
    val applyAudioReactivePreset: String? = null,
    val runMotionTrack: String? = null,
    val runSubjectMatte: Boolean = false,
    val openFxSheet: Boolean = false,
    // TASK-012B automation extras (FLAG_DEBUGGABLE-gated, parsed in :app).
    val applyBlendMode: String? = null,
    val applyTransition: String? = null,
    val toggleReverse: Boolean = false,
    val insertFreeze: Boolean = false,
    val expandTimingCard: Boolean = false,
    val nonce: Long = System.nanoTime(),
)

/** FX-sheet selection policy: picking an FX always exits the Node Studio override. */
internal data class FxSheetSelection(
    val nodeStudioGraph: NodeGraph?,
    val selectedEffects: List<String>,
)

internal fun applyFxSheetSelection(
    nodeStudioGraph: NodeGraph?,
    effects: List<String>,
): FxSheetSelection = FxSheetSelection(nodeStudioGraph = null, selectedEffects = effects)

/** Node Studio graph wins only while it is non-null; the FX sheet clears it. */
internal fun resolveEffectiveNodeGraph(
    nodeStudioGraph: NodeGraph?,
    demoGraph: NodeGraph,
): NodeGraph = nodeStudioGraph ?: demoGraph

/** Demo media lookup exposed to :app without leaking the engine-render dependency. */
fun demoMediaPath(context: Context): String? =
    if (KinetixRenderView.allowTestFixtureAutoload) KinetixRenderView.findTestMedia(context) else null

/**
 * TASK-008E P0-1: lets :app (which does not depend on :engine-render) opt the
 * preview into leftover test-fixture autoload strictly for debuggable runs.
 */
fun setTestFixtureAutoloadAllowed(allowed: Boolean) {
    KinetixRenderView.allowTestFixtureAutoload = allowed
}

@Composable
fun KinetixStudioApp(
    deviceProfile: DeviceCapabilityProfile? = null,
    renderGuard: DirtyRenderLock.Inspection? = null,
    projectStore: ProjectStore? = null,
    platformApi: PlatformApi? = null,
    mediaPath: String? = null,
    exportStateFlow: StateFlow<ExportState> = IdleExportStateFlow,
    onExport: (ExportRequest) -> Unit = {},
    onCancelExport: () -> Unit = {},
    onOpenExport: (String) -> Unit = {},
    onShareExport: (String) -> Unit = {},
    projects: List<ProjectSummary> = emptyList(),
    onOpenProject: (String) -> Unit = {},
    onNewProject: () -> Unit = {},
    decoderPool: com.kinetix3d.media.DecoderPool? = null,
    onRegisterRenderView: (KinetixRenderView) -> Unit = {},
    onUnregisterRenderView: (KinetixRenderView) -> Unit = {},
    onRegisterProxyWorker: (AllIntraProxyWorker) -> Unit = {},
    onUnregisterProxyWorker: (AllIntraProxyWorker) -> Unit = {},
    canStartProxy: () -> Boolean = { true },
    debugAutomation: DebugAutomationConfig? = null,
    quirks: GpuCodecQuirks = GpuCodecQuirks(),
    onShareDiagnostics: () -> Unit = {},
    // TASK-008C §4.1: defaulted permission plumbing (100% source-compatible).
    // Both states are passed BY REFERENCE; this root body never reads .value.
    permissionGuideState: State<PermissionGuideState>? = null,
    permissionSnapshotState: State<PermissionSnapshot>? = null,
    onAllowPermission: (PermissionKind) -> Unit = {},
    onOpenAppSettings: () -> Unit = {},
    onDismissPermissionGuide: (PermissionKind, Boolean) -> Unit = { _, _ -> },
    onRequestPermission: (PermissionKind) -> Unit = {},
    pendingDeepLinkUri: StateFlow<String?> = EmptyDeepLinkFlow,
    onConsumePendingDeepLink: () -> Unit = {},
    archiveTransferStatusState: State<String?>? = null,
    archiveErrorMessageState: State<String?>? = null,
    missingArchiveMediaIdsState: State<List<String>>? = null,
    onCancelArchiveTransfer: () -> Unit = {},
    onDismissArchiveError: () -> Unit = {},
    onDismissMissingArchiveMedia: () -> Unit = {},
    onOpenMediaPoolForRelink: () -> Unit = {},
    onExportProjectArchive: () -> Unit = {},
    onImportProjectArchive: () -> Unit = {},
    onRegisterArchiveStateProvider: ((() -> ProjectState)?) -> Unit = {},
    onRegisterImportedArchiveHandler: (((ImportArchiveResult) -> Unit)?) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val thermalStatusFlow =
        remember(platformApi) {
            platformApi?.thermalAndMemory?.thermalStatus ?: MutableStateFlow(ThermalStatus.NONE)
        }
    var debugImportCompletedNonce by remember { mutableLongStateOf(0L) }
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val holder =
        remember {
            StudioStateHolder(
                initialMediaPath = null,
            )
        }
    val playback = holder.playback
    val timeline = holder.timeline
    val media = holder.mediaImport
    val nodeGraph = holder.nodeGraph
    val export = holder.export
    val playheadUsState = holder.playheadUsState
    // TASK-008C §4.1: resolved by-reference permission states (never read here).
    val permissionGuide = permissionGuideState ?: remember { mutableStateOf(PermissionGuideState.Hidden) }
    val permissionSnapshot = permissionSnapshotState ?: remember { mutableStateOf(PermissionSnapshot.allGranted()) }

    // ---- State aliases (the state itself lives in the holder/coordinators) ----
    var demoState by timeline.demoStateState
    val selectedEffectsState = nodeGraph.selectedEffectsState
    val compositeBlendModeState = nodeGraph.compositeBlendModeState
    var previewFullscreen by holder.previewFullscreenState
    var focusMode by holder.focusModeState
    var glslEditorActive by nodeGraph.glslEditorActiveState
    var lowRamDirectExportActive by export.lowRamDirectExportActiveState
    val rootCoordsHolder = holder.rootCoordsHolder
    var proxyBySource by media.proxyBySourceState
    var proxyWorker by media.proxyWorkerState
    var isPlaying by playback.isPlayingState
    var persistenceStatus by holder.persistenceStatusState
    var waveformsByPath by media.waveformsByPathState
    // TASK-012C: forward system memory-pressure callbacks straight to the filmstrip LRU cache
    // (level >= TRIM_MEMORY_RUNNING_LOW is enforced inside FilmstripByteLruStore.onTrimMemory).
    DisposableEffect(context) {
        val appContext = context.applicationContext
        val callbacks =
            object : ComponentCallbacks2 {
                override fun onTrimMemory(level: Int) {
                    media.onTrimMemory(level)
                }

                override fun onConfigurationChanged(newConfig: Configuration) {}

                override fun onLowMemory() {}
            }
        appContext.registerComponentCallbacks(callbacks)
        onDispose { appContext.unregisterComponentCallbacks(callbacks) }
    }
    var mediaError by media.mediaErrorState
    var inPointUs by holder.inPointUsState
    var outPointUs by holder.outPointUsState
    var precisionPillActive by holder.precisionPillActiveState
    var textInputFocusedRaw by holder.textInputFocusedRawState
    val workspaceModeState = holder.workspaceModeState
    var compareNodeId by holder.compareNodeIdState
    var showOperatorSearch by holder.showOperatorSearchState
    var operatorSearchActive by holder.operatorSearchActiveState
    var pendingKpresetImportBytes by nodeGraph.pendingKpresetImportBytesState
    var kpresetExportBytes by nodeGraph.kpresetExportBytesState
    var selectedNodeStudioId by nodeGraph.selectedNodeStudioIdState
    var exportWidth by export.exportWidthState
    var muted by playback.mutedState
    var eqLowDb by holder.eqLowDbState
    var eqMidDb by holder.eqMidDbState
    var eqHighDb by holder.eqHighDbState
    var renderView by holder.renderViewState
    var activeMediaPath by media.activeMediaPathState

    // TASK-012B: StrictMode-safe projects dir (pure path math, zero main-thread syscall).
    val projectsDir = remember(context) { File(File(context.applicationInfo.dataDir, "files"), "projects") }

    // TASK-012D: BSP layout + custom workspace presets persist on a single-lane IO
    // dispatcher so atomic reads/writes never interleave. Disk reload is skipped
    // whenever the controller is already hydrated for the active form factor.
    val bspLayoutsDir = remember(context) { File(File(context.applicationInfo.dataDir, "files"), "layouts") }
    val bspIoDispatcher = remember { Dispatchers.IO.limitedParallelism(1) }
    LaunchedEffect(holder) {
        snapshotFlow { holder.bspController.formFactorState.value }
            .distinctUntilChanged()
            .collect { formFactor ->
                if (!holder.bspController.isLayoutHydrated(formFactor)) {
                    val capturedEpoch = holder.bspController.currentLayoutLoadEpoch(formFactor)
                    val tree = withContext(bspIoDispatcher) { readOrDefault(bspLayoutsDir, formFactor) }
                    holder.bspController.applyLoadedTree(formFactor, capturedEpoch, tree)
                }
                if (!holder.bspController.isPresetsHydrated(formFactor)) {
                    val capturedEpoch = holder.bspController.currentPresetLoadEpoch(formFactor)
                    val presets = withContext(bspIoDispatcher) { readCustomPresets(bspLayoutsDir, formFactor) }
                    holder.bspController.applyLoadedCustomPresets(formFactor, capturedEpoch, presets)
                }
            }
    }
    DisposableEffect(holder, bspLayoutsDir) {
        holder.bspController.onPersist = { formFactor, root ->
            scope.launch(bspIoDispatcher) {
                runCatching { writeAtomic(bspLayoutsDir, formFactor, root) }
            }
        }
        holder.bspController.onPersistCustomPresets = { formFactor, presets ->
            scope.launch(bspIoDispatcher) {
                runCatching { writeCustomPresetsAtomic(bspLayoutsDir, formFactor, presets) }
            }
        }
        onDispose {
            holder.bspController.onPersist = null
            holder.bspController.onPersistCustomPresets = null
        }
    }
    val exportFlushMutex = remember { Mutex() }
    val isFlushingExport =
        remember {
            java.util.concurrent.atomic
                .AtomicBoolean(false)
        }
    val onFlushBeforeExport: suspend () -> Unit = {
        exportFlushMutex.withLock {
            val stateSnapshot = timeline.demoState
            val duckingSnapshot = timeline.clipDuckingByClipIdState.value
            withContext(Dispatchers.IO) {
                runCatching { projectStore?.recordSnapshot(stateSnapshot) }
                runCatching { ClipAudioDuckingStore.save(projectsDir, stateSnapshot.projectId, duckingSnapshot) }
            }
        }
    }
    val onExportWithFlush: (ExportRequest) -> Unit = { request ->
        if (isFlushingExport.compareAndSet(false, true)) {
            scope.launch {
                try {
                    onFlushBeforeExport()
                    export.dispatchExport(request)
                } finally {
                    isFlushingExport.set(false)
                }
            }
        }
    }
    val timingCardExpandedState = remember { mutableStateOf(false) }

    // TASK-012C: theme + Reduce Motion state hoisted above the Low-RAM early return so both
    // surfaces honor all 3 themes. Cold-start race guards: an explicit user selection (or
    // --es kinetix_debug_theme launch intent) is never overwritten by a slower IO load.
    var themeId by remember { mutableStateOf(StudioThemeId.OBSIDIAN_PRO) }
    var themeExplicitlySet by remember { mutableStateOf(false) }
    var reduceMotionOverride by remember { mutableStateOf<Boolean?>(null) }
    var reduceMotionExplicitlySet by remember { mutableStateOf(false) }
    var prefsStore by remember { mutableStateOf<StudioPreferencesStore?>(null) }
    LaunchedEffect(context) {
        val store =
            withContext(Dispatchers.IO) {
                StudioPreferencesStore.create(
                    context.applicationContext.getSharedPreferences("kinetix", Context.MODE_PRIVATE),
                )
            }
        prefsStore = store
        val loadedTheme = store.loadThemeId()
        val loadedReduceMotion = store.loadReduceMotionOverride()
        if (!themeExplicitlySet) themeId = loadedTheme
        if (!reduceMotionExplicitlySet) reduceMotionOverride = loadedReduceMotion
    }

    /**
     * TASK-012A: centralized .glb / AI state resync. Always mirrors the clip
     * graph's modelUri + keyer mattePath into holder state and clears a stale
     * .glb error when a valid model is present; status messages are cleared
     * only on explicit context switches ([clearStatusMessages] = true).
     */
    fun resyncGlbAndAiState(
        clipGraph: NodeGraph?,
        clearStatusMessages: Boolean = false,
    ) {
        val modelUri = clipGraph?.let(Stage3DAndParticlesGraphBinding::readStage3DModelUri)
        media.importedGlbUriState.value = modelUri
        holder.activeMattePathState.value =
            (
                clipGraph
                    ?.nodes
                    ?.values
                    ?.firstOrNull { it.schemaId == "kinetix.keyer" }
                    ?.inputs
                    ?.get("mattePath") as? NodeInput.Literal
            )?.value
        if (modelUri != null) {
            media.glbErrorState.value = null
        }
        if (clearStatusMessages) {
            holder.trackingStatusMessageState.value = null
            holder.matteStatusMessageState.value = null
        }
    }

    // Ordered BackHandler stack (UX-BLUEPRINT-LOCKED.md §4.3): composed FIRST = dispatched LAST.
    BackHandler(
        enabled = !previewFullscreen && holder.viewportOverlayModeState.value != ViewportOverlayMode.NONE,
    ) {
        holder.viewportOverlayModeState.value = ViewportOverlayMode.NONE
    }
    BackHandler(enabled = previewFullscreen) { previewFullscreen = false }

    // TASK-012D: isolated BSP back stack (maximize -> Portrait bottom pane -> Timeline ->
    // clear selection) composed before every modal host so dialogs keep LIFO precedence.
    BspBackHandlerLeaf(holder = holder)

    val isPhoneFormFactor =
        classifyStudioLayout(configuration.screenWidthDp, configuration.screenHeightDp) in
            setOf(StudioLayoutMode.COMPACT_PORTRAIT, StudioLayoutMode.COMPACT_LANDSCAPE)
    val imeVisible = isPhoneFormFactor && WindowInsets.ime.getBottom(density) > 0

    val isTextInputFocused by remember {
        derivedStateOf {
            textInputFocusedRaw ||
                precisionPillActive ||
                operatorSearchActive ||
                showOperatorSearch ||
                glslEditorActive
        }
    }

    // ---- Derived timeline/preview values ----
    val demoGraph =
        remember(selectedEffectsState.value, compositeBlendModeState.intValue) {
            buildFxRackGraph(selectedEffectsState.value, compositeBlendModeState.intValue)
        }
    val mediaNames =
        remember(demoState.mediaPool) {
            demoState.mediaPool.values.associate { it.assetId to it.displayName() }
        }
    val assetPaths =
        remember(demoState.mediaPool) {
            demoState.mediaPool.values.associate { it.assetId to it.uri }
        }
    val timelineProject =
        remember(demoState, mediaNames) {
            demoState.activeComposition().toTimelineProjectUi(mediaNames)
        }
    val hasRange = outPointUs > inPointUs
    val rangeStartUs = if (hasRange) inPointUs else 0L
    val rangeEndUs =
        if (hasRange) {
            outPointUs
        } else {
            minOf(demoState.activeComposition().durationUs(), EXPORT_DEMO_US)
        }
    val rangeDurationUs = (rangeEndUs - rangeStartUs).coerceAtLeast(1L)
    val settings = demoState.settings
    val previewScale = if (settings.height >= 2160) 0.25f else 0.5f
    val scheduledClips =
        remember(timelineProject, activeMediaPath, assetPaths) {
            timelineProject.tracks
                .mapIndexedNotNull { index, track ->
                    if (track.type != "VIDEO") {
                        null
                    } else {
                        // TASK-007I-C §1.1: only base VideoClipPayload clips
                        // (isVideo) are scheduled; V2 text/overlay clips such
                        // as "Title" must never flip the active decoder clip.
                        track.clips.filter { it.isVideo }.map { clip ->
                            com.kinetix3d.media.ScheduledClip(
                                clipId = clip.id,
                                trackId = track.name,
                                startUs = clip.startUs,
                                endUs = clip.startUs + clip.durationUs,
                                sourcePath =
                                    clip.assetId?.let { assetPaths[it] }
                                        ?: activeMediaPath.orEmpty(),
                                priority = timelineProject.tracks.size - index,
                            )
                        }
                    }
                }.flatten()
        }
    val playheadUsProvider: () -> Long = { playheadUsState.longValue }
    val audioPositionUsProvider: () -> Long? = {
        playback.timelineAudioState.value?.positionUsOrNull()
    }
    val currentPlayheadUsProvider by rememberUpdatedState(playheadUsProvider)
    val currentAudioPositionUsProvider by rememberUpdatedState(audioPositionUsProvider)
    val decoderPoolManager = remember { DecoderPoolManager(maxDecoders = 4) }
    // TASK-007I-C §1.2: playhead-derived values stay behind State objects and
    // are NEVER read (no `by` delegation, no `.value`) in this root body, so a
    // V2 overlay boundary crossing cannot recompose KinetixStudioApp
    // (recomp_KinetixStudioApp_count == 0). Leaf consumers read them through
    // the provider lambdas below or StudioRenderViewEffects snapshotFlows.
    val activeClipState =
        remember(scheduledClips) {
            derivedStateOf {
                decoderPoolManager.activeClip(playheadUsState.longValue, scheduledClips)
            }
        }
    val originalSourcePathState =
        remember(activeClipState) {
            derivedStateOf {
                activeClipState.value?.sourcePath?.takeIf { it.isNotBlank() }
                    ?: media.activeMediaPathState.value
            }
        }
    // Each clip resolves its own proxy; a proxy for one asset must never be
    // applied to a different clip on the timeline.
    val activeSourcePathState =
        remember(originalSourcePathState) {
            derivedStateOf {
                val originalPath = originalSourcePathState.value
                originalPath?.let { media.verifiedProxyBySourceState.value[it] } ?: originalPath
            }
        }
    val overlayClipState =
        remember(timelineProject) {
            derivedStateOf {
                val playheadUs = playheadUsState.longValue
                val overlayClips =
                    timelineProject.tracks
                        .filter { it.type == "VIDEO" && it.name != "V1" }
                        .flatMap { it.clips }
                val covering =
                    overlayClips.filter {
                        playheadUs >= it.startUs && playheadUs < it.startUs + it.durationUs
                    }
                covering.lastOrNull { !it.assetId.isNullOrBlank() }
                    ?: covering.lastOrNull()
                    ?: holder.selectedClipIdState.value?.let { selectedId ->
                        overlayClips.firstOrNull { it.id == selectedId }
                    }
            }
        }
    val overlaySourcePathState =
        remember(overlayClipState, assetPaths) {
            derivedStateOf {
                overlayClipState.value?.assetId?.let { assetPaths[it] }
                    ?: media.activeMediaPathState.value
            }
        }
    val activeClipProvider: () -> ScheduledClip? = { activeClipState.value }
    val originalSourcePathProvider: () -> String? = { originalSourcePathState.value }
    val activeSourcePathProvider: () -> String? = { activeSourcePathState.value }
    val overlayClipProvider: () -> TimelineClipUi? = { overlayClipState.value }
    val overlaySourcePathProvider: () -> String? = { overlaySourcePathState.value }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(exportStateFlow) {
        exportStateFlow.collect { state ->
            // Retention (TASK-P0D §3.5): Success/Failure stay until Done;
            // auto-dismiss only on Cancelled/Idle.
            if (lowRamDirectExportActive && (state is ExportState.Cancelled || state is ExportState.Idle)) {
                lowRamDirectExportActive = false
            }
        }
    }
    LaunchedEffect(lowRamDirectExportActive) {
        // TASK-012C: filmstrip tiles are the first memory to go before a Low-RAM direct export.
        if (lowRamDirectExportActive) media.evictFilmstripForLowRamExport()
    }
    if (lowRamDirectExportActive) {
        KinetixTheme(themeId = themeId, reduceMotionOverride = reduceMotionOverride) {
            LowRamExportProgressScreen(
                exportStateFlow = exportStateFlow,
                onCancel = {
                    onCancelExport()
                    lowRamDirectExportActive = false
                },
                onDone = { lowRamDirectExportActive = false },
                onOpen = { uri -> export.onOpenExport(uri) },
                onShare = { uri -> export.onShareExport(uri) },
                onRetry = { lowRamDirectExportActive = false },
                projectLabel = "Low-RAM direct export",
                thermalStatusFlow = thermalStatusFlow,
                thermalOverrideForDebug = holder.thermalOverrideForDebugState.value,
            )
        }
        return
    }

    // ---- Launchers ----
    val kpresetImportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                scope.launch {
                    val bytes =
                        runCatching {
                            withContext(Dispatchers.IO) {
                                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            }
                        }.getOrNull()
                    if (bytes != null) pendingKpresetImportBytes = bytes
                }
            }
        }
    val kpresetExportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            if (uri != null) {
                val bytes = kpresetExportBytes
                scope.launch {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                        }
                    }
                }
            }
        }
    val glbImportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                // TASK-012A: hardened import lives in MediaImportCoordinator
                // (bounded IO read + atomic persist + single-Undo commit).
                media.handleGlbImportUri(uri)
            }
        }
    val importLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) media.handleImportUris(uris, appendToTimeline = true)
        }

    // ---- Coordinator wiring (idempotent; refreshes captured composition values) ----
    SideEffect {
        media.context = context
        media.scope = scope
        media.decoderPool = decoderPool
        media.canStartProxy = canStartProxy
        media.onRegisterProxyWorker = onRegisterProxyWorker
        media.onUnregisterProxyWorker = onUnregisterProxyWorker
        media.deviceProfileProvider = { deviceProfile }
        media.projectStoreProvider = { projectStore }
        media.projectStateProvider = { timeline.demoState }
        media.playheadUsProvider = { playheadUsState.longValue }
        media.applyEdit = timeline::applyEdit
        media.onPlayheadChange = playback::onPlayheadChange
        media.saveSourcePath = { path ->
            scope.launch(Dispatchers.IO) {
                context.applicationContext
                    .getSharedPreferences("kinetix", Context.MODE_PRIVATE)
                    .edit()
                    .putString("source_path", path)
                    .apply()
            }
        }
        media.persistSnapshot = { state, message ->
            projectStore?.let { store ->
                scope.launch {
                    runCatching { store.recordSnapshot(state) }
                        .onSuccess { persistenceStatus = message }
                        .onFailure { persistenceStatus = "save failed" }
                }
            }
        }
        media.latestStateSetter = { timeline.demoState = it }
        media.launchImport = { importLauncher.launch(arrayOf("video/*", "image/*", "audio/*")) }
        media.launchGlbImport = { glbImportLauncher.launch(arrayOf("*/*")) }
        media.launchKpresetImport = { kpresetImportLauncher.launch(arrayOf("*/*")) }
        media.launchKpresetExport = { name -> kpresetExportLauncher.launch(name) }
        // TASK-012A: .glb failures surface as a banner only (never mediaErrorState).
        media.onGlbStatusBanner = holder::postStatusBanner
        media.onCommitGlbImport = { asset, modelPath, isTier3 ->
            val targetClipId =
                resolveFxTargetClipId(
                    timeline.demoState,
                    holder.selectedClipIdState.value,
                    activeClipProvider(),
                )
            val currentState = timeline.demoState
            val composition = currentState.activeComposition()
            if (targetClipId != null && composition.clips.containsKey(targetClipId)) {
                val baseGraph = composition.clips.getValue(targetClipId).nodeGraph
                val updatedGraph =
                    Stage3DAndParticlesGraphBinding.setStage3DModelUri(baseGraph, modelPath, isTier3)
                val updatedState =
                    currentState.copy(
                        mediaPool = currentState.mediaPool.putting(asset.assetId, asset),
                        compositions =
                            currentState.compositions.putting(
                                composition.compositionId,
                                composition.copy(
                                    clips =
                                        composition.clips.putting(
                                            targetClipId,
                                            composition.clips
                                                .getValue(targetClipId)
                                                .copy(nodeGraph = updatedGraph),
                                        ),
                                ),
                            ),
                    )
                timeline.applyEdit(updatedState)
                timeline.onPersist(updatedState, "glb model imported")
                syncNodeGraphFromClip(nodeGraph, updatedGraph)
            } else {
                val updatedGraph =
                    Stage3DAndParticlesGraphBinding.setStage3DModelUri(
                        nodeGraph.nodeStudioGraphState.value ?: demoClipGraph(),
                        modelPath,
                        isTier3,
                    )
                val updatedState =
                    currentState.copy(
                        mediaPool = currentState.mediaPool.putting(asset.assetId, asset),
                    )
                timeline.applyEdit(updatedState)
                timeline.onPersist(updatedState, "glb model imported")
                syncNodeGraphFromClip(nodeGraph, updatedGraph)
            }
        }

        timeline.onPersist = { state, message ->
            val duckingSnapshot = timeline.clipDuckingByClipIdState.value
            projectStore?.let { store ->
                scope.launch {
                    runCatching { store.recordSnapshot(state) }
                        .onSuccess { persistenceStatus = message }
                        .onFailure { persistenceStatus = "save failed" }
                    exportFlushMutex.withLock {
                        withContext(Dispatchers.IO) {
                            runCatching { ClipAudioDuckingStore.save(projectsDir, state.projectId, duckingSnapshot) }
                        }
                    }
                }
            }
        }
        timeline.onPersistQuiet = { state ->
            projectStore?.let { store ->
                scope.launch {
                    runCatching { store.recordSnapshot(state) }
                        .onFailure { persistenceStatus = "save failed" }
                }
            }
        }
        // FIX-004 + TASK-009A §2.2: undo/redo (any surface) re-syncs the Node
        // Studio graph; assigning null for an empty restored graph cleanly
        // removes nodes that were upserted by a since-undone inspector commit.
        // lastUndoRedoSelectedClipId survives an immediate Undo -> Redo so an
        // extracted A1 selection never resolves to A1's empty NodeGraph.
        timeline.onUndoRedo = { restored ->
            val comp = restored.activeComposition()
            val restoredClipId =
                resolveFxTargetClipId(
                    restored,
                    timeline.lastUndoRedoSelectedClipId ?: holder.selectedClipIdState.value,
                    activeClipProvider(),
                )
            val restoredClip =
                restoredClipId?.let { comp.clips[it] }
                    ?: comp.clips.values.firstOrNull { comp.trackById(it.trackId)?.type == TrackType.VIDEO }
            syncNodeGraphFromClip(nodeGraph, restoredClip?.nodeGraph)
            nodeGraph.compositeBlendModeState.intValue =
                restoredClip?.blendMode?.let(BlendModeMapper::toShaderMode) ?: BlendModeMapper.MODE_NORMAL
            resyncGlbAndAiState(restoredClip?.nodeGraph, clearStatusMessages = true)
            val restoredFxCount = restoredClip?.nodeGraph?.let(StudioClipboardHelper::countEffects) ?: 0
            runCatching {
                Log.i(
                    "KinetixWorkflow",
                    "event=undo clipId=${restoredClip?.clipId ?: "none"} restoredFxCount=$restoredFxCount",
                )
            }
        }
        timeline.onClipSplit = { state, left, right ->
            projectStore?.let { store ->
                scope.launch {
                    runCatching { store.recordClipSplit(state, left, right) }
                        .onSuccess { persistenceStatus = "saved" }
                        .onFailure { persistenceStatus = "save failed" }
                }
            }
        }
        timeline.onClipDelete = { state, id ->
            projectStore?.let { store ->
                scope.launch {
                    runCatching { store.recordClipDelete(state, id) }
                        .onSuccess { persistenceStatus = "saved" }
                        .onFailure { persistenceStatus = "save failed" }
                }
            }
        }

        export.onExport = onExport
        export.onCancelExport = onCancelExport
        export.onOpenExport = onOpenExport
        export.onShareExport = onShareExport

        holder.canExport4k = deviceProfile?.supportsEncode(VideoMime.H264, 3840, 2160) ?: true
        holder.onOpenProject = onOpenProject
        holder.onNewProject = onNewProject
        onRegisterArchiveStateProvider { holder.timeline.demoState }
        onRegisterImportedArchiveHandler { result ->
            holder.timeline.applyEdit(result.projectState)
            holder.timeline.clipDuckingByClipIdState.value = emptyMap()
            scope.launch {
                val loaded =
                    withContext(Dispatchers.IO) {
                        ClipAudioDuckingStore.load(projectsDir, result.projectState.projectId)
                    }
                if (holder.timeline.demoState.projectId == result.projectState.projectId &&
                    holder.timeline.clipDuckingByClipIdState.value
                        .isEmpty()
                ) {
                    holder.timeline.clipDuckingByClipIdState.value = loaded
                }
                media.verifyProxies()
            }
        }
    }

    // ---- Effects ----
    // TASK-FIX-001: never blindly hand an unvalidated persisted source_path to the
    // renderer on cold launch; validate on IO and fall back to a clean canvas.
    LaunchedEffect(Unit) {
        val appPrefs =
            withContext(Dispatchers.IO) {
                val prefs =
                    context.applicationContext.getSharedPreferences("kinetix", Context.MODE_PRIVATE)
                val saved = prefs.getString("source_path", null)
                if (saved != null) {
                    when (val validation = MediaSourcePathValidator.validateLocalPath(saved)) {
                        is MediaSourceValidation.Valid -> {
                            media.activeMediaPathState.value = validation.path
                        }

                        else -> {
                            Log.w("KinetixMedia", "Clearing stale/non-local source_path=$saved ($validation)")
                            prefs.edit().remove("source_path").apply()
                            media.mediaErrorState.value = null
                            val fallback =
                                mediaPath?.let { MediaSourcePathValidator.validateLocalPath(it) }
                            media.activeMediaPathState.value =
                                (fallback as? MediaSourceValidation.Valid)?.path
                        }
                    }
                } else if (mediaPath != null) {
                    val validation = MediaSourcePathValidator.validateLocalPath(mediaPath)
                    if (validation is MediaSourceValidation.Valid) {
                        media.activeMediaPathState.value = validation.path
                    }
                }
                prefs
            }
        media.prefs = appPrefs
    }
    LaunchedEffect(deviceProfile) {
        val profile = deviceProfile ?: return@LaunchedEffect
        if (exportWidth >= 3840 && !profile.supportsEncode(VideoMime.H264, 3840, 2160)) {
            export.clampTo1080p()
        }
    }
    LaunchedEffect(timelineProject.durationUs, timelineProject.fps) {
        playback.updateTimeline(timelineProject.durationUs, timelineProject.fps)
    }
    LaunchedEffect(isPlaying) {
        playback.runPlaybackTickLoop(
            isPlaying = { isPlaying },
            stop = { isPlaying = false },
            playheadUs = { currentPlayheadUsProvider() },
            audioPositionUs = { currentAudioPositionUsProvider() },
        )
    }
    LaunchedEffect(Unit) {
        repeat(3) {
            runCatching { focusRequester.requestFocus() }
            withFrameNanos { }
        }
    }
    // TASK-007I-C §1.2: the setSourcePath push lives in StudioRenderViewEffects'
    // snapshotFlow collector; the duplicate root effect was removed.
    // Live quirk/kill-switch updates propagate down to the GL render thread.
    LaunchedEffect(renderView, quirks) {
        renderView?.setQuirks(quirks)
    }
    DisposableEffect(Unit) {
        onDispose { holder.cancelAiJobs() }
    }
    DisposableEffect(Unit) {
        onDispose {
            holder.cancelBeatDetection()
            renderView?.let { view ->
                onUnregisterRenderView(view)
                view.release()
            }
            renderView = null
        }
    }
    DisposableEffect(proxyWorker) {
        val worker = proxyWorker
        if (worker != null) onRegisterProxyWorker(worker)
        onDispose {
            if (worker != null) onUnregisterProxyWorker(worker)
        }
    }
    // Live multi-track preview audio (TASK-010 A3): TimelineAudioPlayback mirrors the
    // export mixer 1:1 (gain/pan/mute/solo/EQ/master DSP). The legacy 1-clip
    // AudioPlayback path is retired here.
    // TASK-007I-C §1.2: snapshotFlow collector (zero root-body state reads).
    LaunchedEffect(Unit) {
        var lastAppliedPlan: TimelineAudioMixPlan? = null
        try {
            snapshotFlow { demoState to timeline.clipDuckingByClipIdState.value }
                .distinctUntilChanged()
                .collect { (state, ducking) ->
                    val timelineAudio =
                        playback.timelineAudioState.value
                            ?: playback.openTimelineAudio(state, context.applicationContext, ducking)
                    val newPlan = TimelineAudioMixPlan.fromProjectState(state, ducking)
                    // Node-graph-only commits (e.g. audio presets) recompute an
                    // equal plan; pushing it would churn mixer readers/codecs.
                    // TimelineAudioMixPlan is a data class with deep equals, so
                    // only apply when the audio plan actually changed.
                    if (newPlan != lastAppliedPlan) {
                        timelineAudio.updateMixPlan(newPlan)
                        lastAppliedPlan = newPlan
                    }
                    timelineAudio.updateMasterDsp(MasterDspConfig.fromBus(state.activeComposition().masterAudio))
                }
        } finally {
            playback.closeTimelineAudio()
        }
    }
    // Proxy workers outlive source swaps; only cancel on teardown or explicit replacement.
    DisposableEffect(Unit) {
        onDispose {
            proxyWorker?.cancel()
            proxyWorker = null
        }
    }
    LaunchedEffect(eqLowDb, eqMidDb, eqHighDb, muted) {
        playback.timelineAudioState.value?.let { timelineAudio ->
            val master =
                holder.timeline.demoState
                    .activeComposition()
                    .masterAudio
            timelineAudio.updateMasterDsp(
                MasterDspConfig
                    .fromBus(master)
                    .copy(
                        masterGain = if (muted) 0f else MasterDspConfig.fromBus(master).masterGain,
                        lowDb = eqLowDb,
                        midDb = eqMidDb,
                        highDb = eqHighDb,
                    ),
            )
        }
    }
    LaunchedEffect(isPlaying) {
        val timelineAudio = playback.timelineAudioState.value ?: return@LaunchedEffect
        if (isPlaying) timelineAudio.start(playheadUsState.longValue) else timelineAudio.pause()
    }
    LaunchedEffect(muted) {
        playback.timelineAudioState.value?.setGlobalMuted(muted)
    }
    // Scrubbing while paused re-seeks the preview mixer (never during playback:
    // the audio thread owns the clock then).
    LaunchedEffect(Unit) {
        snapshotFlow { playheadUsState.longValue to isPlaying }.collect { (pts, playing) ->
            if (!playing) playback.timelineAudioState.value?.seekToUs(pts)
        }
    }
    LaunchedEffect(proxyBySource) {
        media.verifyProxies()
    }
    val distinctAssets =
        remember(demoState.mediaPool, activeMediaPath) {
            val fromPool =
                demoState.mediaPool.values.map { asset ->
                    Triple(asset.assetId, asset.uri, asset.fastFingerprint)
                }
            val active = activeMediaPath
            val extras =
                if (active != null && fromPool.none { it.second == active }) {
                    listOf(Triple("active:$active", active, null as String?))
                } else {
                    emptyList()
                }
            (fromPool + extras).distinctBy { it.second }
        }
    LaunchedEffect(distinctAssets) {
        val cacheDir = withContext(Dispatchers.IO) { context.cacheDir }
        media.generateThumbnailsAndWaveforms(distinctAssets, cacheDir)
    }
    val clipSourcePaths =
        remember(timelineProject, assetPaths, activeMediaPath) {
            timelineProject.tracks
                .flatMap { it.clips }
                .mapNotNull { clip ->
                    val path = clip.assetId?.let { assetPaths[it] } ?: activeMediaPath ?: return@mapNotNull null
                    clip.id to path
                }.toMap()
        }
    val waveforms =
        remember(timelineProject, waveformsByPath, assetPaths, activeMediaPath) {
            timelineProject.tracks
                .flatMap { it.clips }
                .filter { !it.isVideo }
                .mapNotNull { clip ->
                    val path = clip.assetId?.let { assetPaths[it] } ?: activeMediaPath ?: return@mapNotNull null
                    waveformsByPath[path]?.let { clip.id to it }
                }.toMap()
        }
    LaunchedEffect(projectStore) {
        holder.cancelBeatDetection()
        holder.cancelAiJobs()
        holder.audioBandsState.value = null
        resyncGlbAndAiState(null, clearStatusMessages = true)
        timeline.clipDuckingByClipIdState.value = emptyMap()
        val store = projectStore ?: return@LaunchedEffect
        persistenceStatus = export.restoreProject(store, timeline, media)
        val targetProjectId = timeline.demoState.projectId
        val loadedDucking =
            withContext(Dispatchers.IO) {
                ClipAudioDuckingStore.load(projectsDir, targetProjectId)
            }
        if (timeline.demoState.projectId == targetProjectId &&
            timeline.clipDuckingByClipIdState.value.isEmpty()
        ) {
            timeline.clipDuckingByClipIdState.value = loadedDucking
        }
        val restoredClipId = holder.selectedClipIdState.value
        val restoredGraph =
            restoredClipId?.let {
                timeline.demoState
                    .activeComposition()
                    .clips[it]
                    ?.nodeGraph
            }
        resyncGlbAndAiState(restoredGraph, clearStatusMessages = true)
    }

    val recompCount = remember { intArrayOf(0) }
    SideEffect {
        recompCount[0]++
        Log.d("KinetixRecomp", "scope=KinetixStudioApp count=${recompCount[0]}")
    }

    // Phase 5D: Node Studio edits flow into the same render graph; workspace swaps never reset it.
    // TASK-009A §2.2: clip-scoped effective graph derived WITHOUT reading the
    // playhead-driven activeClipState in the root composition body, so
    // KinetixRecomp == 0 is strictly preserved.
    val selectedClipGraph =
        holder.selectedClipIdState.value
            ?.let { demoState.activeComposition().clips[it]?.nodeGraph }
            ?.takeIf { StudioClipboardHelper.countEffects(it) > 0 }
    val effectiveNodeGraph = nodeGraph.resolveEffectiveGraph(selectedClipGraph ?: demoGraph)

    // TASK-012A: lightweight .glb/matte resync on every graph change without
    // erasing AI completion banners (clearStatusMessages = false).
    LaunchedEffect(effectiveNodeGraph) {
        resyncGlbAndAiState(effectiveNodeGraph, clearStatusMessages = false)
    }

    // Fires only on discrete clip-selection taps, NEVER on playhead ticks.
    LaunchedEffect(holder.selectedClipIdState.value) {
        val selectedId = holder.selectedClipIdState.value
        if (selectedId == null) {
            resyncGlbAndAiState(null, clearStatusMessages = true)
            return@LaunchedEffect
        }
        val selectedClip = timeline.demoState.activeComposition().clips[selectedId]
        if (selectedClip == null) {
            resyncGlbAndAiState(null, clearStatusMessages = true)
            return@LaunchedEffect
        }
        resyncGlbAndAiState(selectedClip.nodeGraph, clearStatusMessages = true)
        if (selectedClip.payload is AudioClipPayload) return@LaunchedEffect
        syncNodeGraphFromClip(nodeGraph, selectedClip.nodeGraph)
        nodeGraph.compositeBlendModeState.intValue = BlendModeMapper.toShaderMode(selectedClip.blendMode)
        runCatching {
            Log.i(
                "KinetixWorkflow",
                "event=clip_select clipId=$selectedId " +
                    "fxCount=${StudioClipboardHelper.countEffects(selectedClip.nodeGraph)}",
            )
        }
    }

    // Persists whatever the Node Studio surface just wrote into nodeStudioGraphState.
    fun persistNodeStudioGraph(status: String = "Node graph saved") {
        resolveFxTargetClipId(timeline.demoState, holder.selectedClipIdState.value, activeClipProvider())
            ?.let { id ->
                nodeGraph.nodeStudioGraphState.value?.let { g ->
                    timeline.updateClipNodeGraph(id, g, status)
                }
            }
    }
    var portraitInspectorNodeId by remember { mutableStateOf<String?>(null) }
    val previewRectHolder = remember { mutableStateOf<IntArray?>(null) }

    // P0-C deep-link preset import: warm onNewIntent emissions always collect
    // with fresh clip/graph state via rememberUpdatedState wrappers.
    val latestActiveClipProvider by rememberUpdatedState(activeClipProvider)
    val latestConsumeDeepLink by rememberUpdatedState(onConsumePendingDeepLink)
    val latestNodeGraph by rememberUpdatedState(nodeGraph)
    LaunchedEffect(pendingDeepLinkUri) {
        pendingDeepLinkUri.collect { rawUri ->
            if (rawUri == null) return@collect
            val uri = rawUri.trim()
            val validPrefix =
                uri.startsWith(PresetShareCardCodec.SCHEME_PREFIX) ||
                    uri.startsWith(PresetShareCardCodec.HTTPS_PREFIX)
            val payload =
                if (uri.length <= 8192 && validPrefix) {
                    PresetShareCardCodec.decode(uri).getOrNull()
                } else {
                    null
                }
            if (payload == null) {
                holder.postStatusBanner("Invalid or unsupported preset link")
            } else {
                val importedGraph = PresetShareCardUiHelper.toNodeGraph(payload)
                val undoBefore = holder.timeline.undoStack.size
                val targetId =
                    resolveFxTargetClipId(
                        holder.timeline.demoState,
                        holder.selectedClipIdState.value,
                        latestActiveClipProvider(),
                    )
                if (targetId != null) {
                    holder.timeline.updateClipNodeGraph(
                        targetId,
                        importedGraph,
                        "Imported preset: ${payload.title}",
                    )
                }
                latestNodeGraph.nodeStudioGraphState.value = importedGraph
                resyncGlbAndAiState(importedGraph, clearStatusMessages = true)
                holder.postStatusBanner("Imported preset: ${payload.title}")
                Log.i(
                    "KinetixWorkflow",
                    "deep_link_preset_imported title=${payload.title} nodes=${payload.nodes.size} " +
                        "undoBefore=$undoBefore undoDepth=${holder.timeline.undoStack.size}",
                )
            }
            latestConsumeDeepLink()
        }
    }
    // Phase 5D A/B viewer split: imperative forward, KinetixRecomp stays 0.
    val activeCompareNodeId =
        compareNodeId ?: effectiveNodeGraph.nodes.keys.firstOrNull { it != effectiveNodeGraph.outputNodeId }
    StudioRenderViewEffects(
        holder = holder,
        deviceProfile = deviceProfile,
        effectiveNodeGraph = effectiveNodeGraph,
        previewScale = previewScale,
        activeCompareNodeId = activeCompareNodeId,
        activeSourcePathProvider = activeSourcePathProvider,
        overlayClipProvider = overlayClipProvider,
        overlaySourcePathProvider = overlaySourcePathProvider,
    )

    // TASK-008E P0-1/P0-4: real SAF content:// import hook for Gate 2. Exercises the
    // exact contentResolver.openInputStream + OpenableColumns.DISPLAY_NAME + describeFile
    // + MediaCodecSource pipeline (never the synthetic kinetix_import_path bypass).
    LaunchedEffect(debugAutomation) {
        val cfg = debugAutomation ?: return@LaunchedEffect
        cfg.sidePanelTab?.let { holder.sidePanelTabState.intValue = it.coerceIn(0, AUDIO_TAB) }
        val importUri = cfg.importUri ?: return@LaunchedEffect
        media
            .handleImportUri(
                Uri.parse(importUri),
                appendToV1 = cfg.importMode != "replace",
            ).join()
        debugImportCompletedNonce = cfg.nonce
    }

    // Zero-recomposition thermal preview scale: pushes setPreviewScale from a
    // leaf effect without recomposing the studio root.
    LaunchedEffect(renderView, thermalStatusFlow, settings.height) {
        val baseScale = if (settings.height >= 2160) 0.25f else 0.5f
        combine(
            thermalStatusFlow,
            snapshotFlow { holder.thermalOverrideForDebugState.value }.distinctUntilChanged(),
        ) { status, override ->
            override?.let { ThermalThrottlePolicy.fromStatusName(it) }
                ?: ThermalThrottlePolicy.fromStatusName(status.name)
        }.collect { level ->
            val multiplier = ThermalThrottlePolicy.previewProfileFor(level).previewScaleMultiplier
            renderView?.setPreviewScale((baseScale * multiplier).coerceIn(0.05f, 1f))
        }
    }

    // TASK-012A zero-recomposition audio-band feed (KinetixRecomp == 0): leaf
    // snapshotFlow samples the reactive envelopes at the playhead and pushes
    // bands into the render view without recomposing the studio root.
    LaunchedEffect(renderView) {
        val view = renderView ?: return@LaunchedEffect
        snapshotFlow {
            Triple(
                holder.playheadUsState.longValue,
                holder.audioBandsState.value,
                holder.playback.isPlayingState.value,
            )
        }.collect { (playheadUs, envelopes, _) ->
            if (envelopes == null) {
                view.setAudioBands(0f, 0f, 0f, 0f)
            } else {
                view.setAudioBands(
                    envelopes.bands.bass.sampleAt(playheadUs),
                    envelopes.bands.mid.sampleAt(playheadUs),
                    envelopes.bands.high.sampleAt(playheadUs),
                    envelopes.rms.sampleAt(playheadUs),
                )
            }
        }
    }

    StudioDebugAutomationEffect(
        holder = holder,
        debugAutomation = debugAutomation,
        effectiveNodeGraph = effectiveNodeGraph,
        overlayClipProvider = overlayClipProvider,
        overlaySourcePathProvider = overlaySourcePathProvider,
        debugImportCompletedNonce = debugImportCompletedNonce,
        platformApi = platformApi,
        onFlushBeforeExport = onFlushBeforeExport,
        timingCardExpandedState = timingCardExpandedState,
        onDebugThemeSelect = { id ->
            themeExplicitlySet = true
            themeId = id
            scope.launch(Dispatchers.IO) { prefsStore?.setTheme(id) }
        },
    )

    KinetixTheme(themeId = themeId, reduceMotionOverride = reduceMotionOverride) {
        Scaffold(
            modifier =
                Modifier
                    .fillMaxSize()
                    .semantics { testTagsAsResourceId = true },
            containerColor = LocalKinetixColors.current.canvas,
            contentWindowInsets = WindowInsets.safeDrawing,
        ) { innerPadding ->
            // studioFormFactorState is updated by SideEffect next to studioLayoutModeState.
            val studioFormFactorState =
                remember {
                    mutableStateOf(
                        classifyStudioFormFactor(configuration.screenWidthDp, configuration.screenHeightDp),
                    )
                }
            val landscapeRightSegmentState = rememberSaveable { mutableStateOf(LandscapeRightSegment.TIMELINE) }
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(LocalKinetixColors.current.canvas)
                        .onGloballyPositioned { rootCoordsHolder[0] = it },
            ) {
                val studioLayoutModeState =
                    remember {
                        mutableStateOf(
                            classifyStudioLayout(configuration.screenWidthDp, configuration.screenHeightDp),
                        )
                    }
                BoxWithConstraints(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .consumeWindowInsets(innerPadding)
                            .focusRequester(focusRequester)
                            .focusable()
                            .studioKeyboardShortcuts(
                                holder,
                                isTextInputFocused,
                                { timelineProject.durationUs },
                                permissionGuideVisible = { permissionGuide.value.isVisible },
                                onExtractAudio = { clipId ->
                                    launchAudioExtraction(holder, context, scope, clipId)
                                },
                                archiveModalVisible = {
                                    !archiveTransferStatusState?.value.isNullOrBlank() ||
                                        !archiveErrorMessageState?.value.isNullOrBlank() ||
                                        !missingArchiveMediaIdsState?.value.isNullOrEmpty()
                                },
                            ),
                ) {
                    val studioFormFactor =
                        classifyStudioFormFactor(
                            configuration.screenWidthDp,
                            configuration.screenHeightDp,
                            safeHeightDp = maxHeight.value.toInt(),
                        )
                    val studioLayoutMode = studioFormFactor.toLegacyLayoutMode()
                    SideEffect { studioLayoutModeState.value = studioLayoutMode }
                    SideEffect { studioFormFactorState.value = studioFormFactor }
                    SideEffect {
                        holder.bspController.onFormFactorChanged(
                            classifyWorkspaceFormFactor(
                                configuration.screenWidthDp,
                                configuration.screenHeightDp,
                            ),
                        )
                    }
                    val studioMetrics = studioLayoutMetrics(studioLayoutMode, maxHeight.value.toInt())
                    val compactChrome = studioMetrics.compactChrome
                    val minTouchTarget = studioFormFactor.minTouchTargetDp

                    val onToggleFocusMode = {
                        focusMode =
                            when (focusMode) {
                                StudioFocusMode.BALANCED -> StudioFocusMode.FOCUS_TIMELINE
                                StudioFocusMode.FOCUS_TIMELINE -> StudioFocusMode.FOCUS_PREVIEW
                                StudioFocusMode.FOCUS_PREVIEW -> StudioFocusMode.FOCUS_DECK
                                StudioFocusMode.FOCUS_DECK -> StudioFocusMode.BALANCED
                            }
                    }
                    BspWorkspaceShell(
                        portrait = studioLayoutMode == StudioLayoutMode.COMPACT_PORTRAIT,
                        topBarSlot = { mod ->
                            StudioTopBar(
                                mod,
                                holder,
                                studioLayoutMode,
                                minTouchTarget,
                                thermalStatusFlow = thermalStatusFlow,
                                isLandscapeFxActive =
                                    landscapeRightSegmentState.value == LandscapeRightSegment.FX_COLOR,
                                onToggleLandscapeFx = {
                                    landscapeRightSegmentState.value =
                                        if (landscapeRightSegmentState.value == LandscapeRightSegment.FX_COLOR) {
                                            LandscapeRightSegment.TIMELINE
                                        } else {
                                            LandscapeRightSegment.FX_COLOR
                                        }
                                },
                                onSelectWorkspaceMode = { mode ->
                                    holder.workspaceModeState.value = mode
                                    if (studioFormFactor == StudioFormFactor.PHONE_LANDSCAPE) {
                                        landscapeRightSegmentState.value = LandscapeRightSegment.TIMELINE
                                    }
                                },
                            )
                        },
                        bspContentSlot = { mod ->
                            WorkspaceBspRenderer(
                                controller = holder.bspController,
                                modifier = mod,
                            ) { leaf, paneMod ->
                                WorkspacePaneContentHost(
                                    leaf = leaf,
                                    holder = holder,
                                    modifier = paneMod,
                                    portrait = studioLayoutMode == StudioLayoutMode.COMPACT_PORTRAIT,
                                    previewSlot = { mod ->
                                        StudioPreviewPane(
                                            mod.onGloballyPositioned { coords ->
                                                val b = coords.boundsInWindow()
                                                val rect =
                                                    intArrayOf(
                                                        b.left.roundToInt(),
                                                        b.top.roundToInt(),
                                                        b.width.roundToInt(),
                                                        b.height.roundToInt(),
                                                    )
                                                val previous = previewRectHolder.value
                                                if (previous == null || !previous.contentEquals(rect)) {
                                                    previewRectHolder.value = rect
                                                    Log.i(
                                                        "KinetixWorkflow",
                                                        "preview_viewport_rect x=${rect[0]} y=${rect[1]} w=${rect[2]} h=${rect[3]}",
                                                    )
                                                }
                                            },
                                            holder,
                                        )
                                    },
                                    timelinePortraitSlot = { mod ->
                                        if (studioLayoutMode == StudioLayoutMode.COMPACT_PORTRAIT) {
                                            StudioTimelineDeck(
                                                mod,
                                                holder,
                                                minTouchTarget,
                                                activeClipProvider,
                                                effectiveNodeGraph = effectiveNodeGraph,
                                            ) { panelMod ->
                                                StudioTimelinePanel(
                                                    modifier = panelMod,
                                                    holder = holder,
                                                    project = timelineProject,
                                                    waveforms = waveforms,
                                                    compactChrome = compactChrome,
                                                    minTouchTarget = minTouchTarget,
                                                    focusMode = focusMode,
                                                    onToggleFocusMode = onToggleFocusMode,
                                                    playheadUsProvider = playheadUsProvider,
                                                    audioPositionUsProvider = audioPositionUsProvider,
                                                    layoutMode = studioLayoutMode,
                                                    formFactor = studioFormFactor,
                                                    filmstripCache = media.filmstripCache,
                                                    filmstripRevisionProvider = {
                                                        media.filmstripRevisionState.intValue
                                                    },
                                                    clipSourcePaths = clipSourcePaths,
                                                )
                                            }
                                        } else {
                                            StudioTimelinePanel(
                                                modifier = mod,
                                                holder = holder,
                                                project = timelineProject,
                                                waveforms = waveforms,
                                                compactChrome = compactChrome,
                                                minTouchTarget = minTouchTarget,
                                                focusMode = focusMode,
                                                onToggleFocusMode = onToggleFocusMode,
                                                playheadUsProvider = playheadUsProvider,
                                                audioPositionUsProvider = audioPositionUsProvider,
                                                layoutMode = studioLayoutMode,
                                                formFactor = studioFormFactor,
                                                filmstripCache = media.filmstripCache,
                                                filmstripRevisionProvider = { media.filmstripRevisionState.intValue },
                                                clipSourcePaths = clipSourcePaths,
                                            )
                                        }
                                    },
                                    timelineWideSlot = { mod ->
                                        if (studioLayoutMode == StudioLayoutMode.COMPACT_PORTRAIT) {
                                            StudioTimelineDeck(
                                                mod,
                                                holder,
                                                minTouchTarget,
                                                activeClipProvider,
                                                effectiveNodeGraph = effectiveNodeGraph,
                                            ) { panelMod ->
                                                StudioTimelinePanel(
                                                    modifier = panelMod,
                                                    holder = holder,
                                                    project = timelineProject,
                                                    waveforms = waveforms,
                                                    compactChrome = compactChrome,
                                                    minTouchTarget = minTouchTarget,
                                                    focusMode = focusMode,
                                                    onToggleFocusMode = onToggleFocusMode,
                                                    playheadUsProvider = playheadUsProvider,
                                                    audioPositionUsProvider = audioPositionUsProvider,
                                                    layoutMode = studioLayoutMode,
                                                    formFactor = studioFormFactor,
                                                    filmstripCache = media.filmstripCache,
                                                    filmstripRevisionProvider = {
                                                        media.filmstripRevisionState.intValue
                                                    },
                                                    clipSourcePaths = clipSourcePaths,
                                                )
                                            }
                                        } else {
                                            StudioTimelinePanel(
                                                modifier = mod,
                                                holder = holder,
                                                project = timelineProject,
                                                waveforms = waveforms,
                                                compactChrome = compactChrome,
                                                minTouchTarget = minTouchTarget,
                                                focusMode = focusMode,
                                                onToggleFocusMode = onToggleFocusMode,
                                                playheadUsProvider = playheadUsProvider,
                                                audioPositionUsProvider = audioPositionUsProvider,
                                                layoutMode = studioLayoutMode,
                                                formFactor = studioFormFactor,
                                                filmstripCache = media.filmstripCache,
                                                filmstripRevisionProvider = { media.filmstripRevisionState.intValue },
                                                clipSourcePaths = clipSourcePaths,
                                            )
                                        }
                                    },
                                    inspectorFxSlot = { mod ->
                                        StudioSidePanel(
                                            modifier = mod,
                                            showDeckTabs = false,
                                            compactFxTabs = true,
                                            holder = holder,
                                            layoutMode = studioLayoutMode,
                                            deviceProfile = deviceProfile,
                                            renderGuard = renderGuard,
                                            exportStateFlow = exportStateFlow,
                                            minTouchTarget = minTouchTarget,
                                            activeClipProvider = activeClipProvider,
                                            rangeStartUs = rangeStartUs,
                                            rangeEndUs = rangeEndUs,
                                            rangeDurationUs = rangeDurationUs,
                                            originalSourcePathProvider = originalSourcePathProvider,
                                            activeSourcePathProvider = activeSourcePathProvider,
                                            overlaySourcePathProvider = overlaySourcePathProvider,
                                            overlayClipProvider = overlayClipProvider,
                                            effectiveNodeGraph = effectiveNodeGraph,
                                            permissionGuideState = permissionGuide,
                                            permissionSnapshotState = permissionSnapshot,
                                            onAllowPermission = onAllowPermission,
                                            onOpenAppSettings = onOpenAppSettings,
                                            onDismissPermissionGuide = onDismissPermissionGuide,
                                            onRequestPermission = onRequestPermission,
                                            beatDetectionScope = scope,
                                            platformApi = platformApi,
                                            onExportWithFlush = onExportWithFlush,
                                            timingCardExpandedState = timingCardExpandedState,
                                        )
                                    },
                                    mediaPoolSlot = { mod -> StudioMediaPoolSlot(mod, holder, minTouchTarget) },
                                    nodeStudioSlot = { mod ->
                                        Box(modifier = mod.fillMaxSize()) {
                                            @Composable
                                            fun NodeInspectorPanelFor(inspectedNode: com.kinetix3d.model.GraphNode) {
                                                OperatorInspectorPanel(
                                                    node = inspectedNode,
                                                    playheadUsProvider = { holder.playheadUsState.longValue },
                                                    onSelectNode = { selectedNodeStudioId = it },
                                                    onToggleBypass = { id ->
                                                        nodeGraph.toggleBypass(effectiveNodeGraph, id)
                                                        persistNodeStudioGraph()
                                                    },
                                                    onDeleteNode = { id ->
                                                        nodeGraph.deleteNodeRewiring(effectiveNodeGraph, id)
                                                        if (portraitInspectorNodeId == id) {
                                                            portraitInspectorNodeId = null
                                                        }
                                                        persistNodeStudioGraph()
                                                    },
                                                    onMoveNode = { id, delta ->
                                                        nodeGraph.reorderEffect(effectiveNodeGraph, id, delta)
                                                        persistNodeStudioGraph()
                                                    },
                                                    onCopyFx = {
                                                        val sourceId =
                                                            resolveFxTargetClipId(
                                                                timeline.demoState,
                                                                holder.selectedClipIdState.value,
                                                                activeClipProvider(),
                                                            )
                                                        if (sourceId != null) {
                                                            com.kinetix3d.model.StudioClipboardHelper
                                                                .copyFxFromClip(timeline.demoState, sourceId)
                                                                ?.let { copied ->
                                                                    holder.copiedFxStackState.value = copied
                                                                    holder.postStatusBanner("Copied ${copied.summary}")
                                                                }
                                                        }
                                                    },
                                                    onResetParams = { id ->
                                                        nodeGraph.resetNodeParams(effectiveNodeGraph, id)
                                                        persistNodeStudioGraph()
                                                    },
                                                    onModeChanged = { id, modeId ->
                                                        nodeGraph.updateNodeMode(effectiveNodeGraph, id, modeId)
                                                        persistNodeStudioGraph()
                                                    },
                                                    onOpenGlslEditor = {
                                                        holder.nodeGraph.showGlslEditorState.value = true
                                                    },
                                                    onSplineAction = {
                                                        holder.viewportOverlayModeState.value =
                                                            ViewportOverlayMode.POLYGON_PEN
                                                    },
                                                    onPreviewOverrides = { overrides ->
                                                        nodeGraph.transientMutationManager.setBatch(overrides)
                                                        holder.renderViewState.value?.setTransientOverrides(
                                                            nodeGraph.transientMutationManager.snapshot(),
                                                        )
                                                    },
                                                    onCommitChannels = { nodeId, channels ->
                                                        nodeGraph.updateNodeParams(
                                                            effectiveNodeGraph,
                                                            nodeId,
                                                            channels,
                                                        )
                                                        persistNodeStudioGraph()
                                                        nodeGraph.transientMutationManager.clearAll()
                                                        holder.renderViewState.value
                                                            ?.setTransientOverrides(
                                                                com.kinetix3d.model.TransientOverrideMap.EMPTY,
                                                            )
                                                    },
                                                    onToggleKeyframe = { nodeId, key, value ->
                                                        nodeGraph.toggleKeyframe(
                                                            effectiveNodeGraph,
                                                            nodeId,
                                                            key,
                                                            holder.playheadUsState.longValue,
                                                            value,
                                                        )
                                                        persistNodeStudioGraph()
                                                    },
                                                    onColorPickRequest = { initial, onPreview, onCommit ->
                                                        // Sheet hosted by ClipFxStackPanel flows; node-studio
                                                        // rail reuses the same transient preview contract by
                                                        // applying through commit on Apply only.
                                                        onCommit(initial)
                                                    },
                                                    onTextInputOrModalActiveChange = {
                                                        holder.precisionPillActiveState.value = it
                                                    },
                                                )
                                            }
                                            NodeStudioCanvas(
                                                graph = effectiveNodeGraph,
                                                modifier = Modifier.fillMaxSize(),
                                                selectedNodeId = selectedNodeStudioId,
                                                layoutMode = studioLayoutMode,
                                                pipPreview = null,
                                                onRequestAddNode = { _worldPos ->
                                                    holder.showOperatorSearchState.value = true
                                                },
                                                onSelectNode = { id -> selectedNodeStudioId = id },
                                                onConnectNodes = { from, fromSock, to, toSock ->
                                                    if (
                                                        nodeGraph.connect(
                                                            effectiveNodeGraph,
                                                            from,
                                                            fromSock,
                                                            to,
                                                            toSock,
                                                        )
                                                    ) {
                                                        persistNodeStudioGraph()
                                                    }
                                                },
                                                onDisconnectEdge = { to, toSock ->
                                                    nodeGraph.disconnect(effectiveNodeGraph, to, toSock)
                                                    persistNodeStudioGraph()
                                                },
                                                onSpliceNode = { wire, nodeId ->
                                                    nodeGraph.spliceNode(
                                                        effectiveNodeGraph,
                                                        wire.toNodeId,
                                                        wire.toSocket,
                                                        nodeId,
                                                    )
                                                    persistNodeStudioGraph()
                                                },
                                                onToggleBypass = { id ->
                                                    nodeGraph.toggleBypass(effectiveNodeGraph, id)
                                                    persistNodeStudioGraph()
                                                },
                                                onDeleteNode = { id ->
                                                    nodeGraph.deleteNodeRewiring(effectiveNodeGraph, id)
                                                    if (portraitInspectorNodeId == id) {
                                                        portraitInspectorNodeId = null
                                                    }
                                                    persistNodeStudioGraph()
                                                },
                                                onNodeMoved = { id, pos ->
                                                    nodeGraph.moveNode(effectiveNodeGraph, id, pos)
                                                    persistNodeStudioGraph()
                                                },
                                                onSpliceAndMoveNode = { nodeId, wire, pos ->
                                                    nodeGraph.spliceNodeAtPosition(
                                                        effectiveNodeGraph,
                                                        wire.toNodeId,
                                                        wire.toSocket,
                                                        nodeId,
                                                        pos,
                                                    )
                                                    val updated = nodeGraph.nodeStudioGraphState.value
                                                    if (updated != null) {
                                                        resolveFxTargetClipId(
                                                            timeline.demoState,
                                                            holder.selectedClipIdState.value,
                                                            activeClipProvider(),
                                                        )?.let { clipId ->
                                                            timeline.updateClipNodeGraph(
                                                                clipId,
                                                                updated,
                                                                "Node spliced",
                                                            )
                                                        }
                                                    }
                                                },
                                                onInspectNode = { id -> portraitInspectorNodeId = id },
                                                onOpenLiveGlsl = {
                                                    val existing =
                                                        effectiveNodeGraph.nodes.values.firstOrNull {
                                                            it.schemaId ==
                                                                Stage3DAndSimSchemas.GLSL_SANDBOX_ID
                                                        }
                                                    val glslNodeId =
                                                        existing?.nodeId
                                                            ?: run {
                                                                nodeGraph.applyGlslSource(
                                                                    effectiveNodeGraph,
                                                                    nodeGraph.glslDraftState.value,
                                                                )
                                                                persistNodeStudioGraph()
                                                                nodeGraph.nodeStudioGraphState.value
                                                                    ?.nodes
                                                                    ?.values
                                                                    ?.firstOrNull {
                                                                        it.schemaId ==
                                                                            Stage3DAndSimSchemas.GLSL_SANDBOX_ID
                                                                    }?.nodeId
                                                            }
                                                    if (glslNodeId != null) {
                                                        selectedNodeStudioId = glslNodeId
                                                    }
                                                    holder.nodeGraph.showGlslEditorState.value = true
                                                },
                                            )
                                            if (studioLayoutMode == StudioLayoutMode.COMPACT_PORTRAIT) {
                                                val inspectNode =
                                                    portraitInspectorNodeId?.let {
                                                        effectiveNodeGraph.nodes[it]
                                                    }
                                                if (inspectNode != null) {
                                                    StudioBottomSheet(
                                                        show = true,
                                                        onDismiss = { portraitInspectorNodeId = null },
                                                        title = "Inspector",
                                                        sheetGesturesEnabled = false,
                                                        maxHeightFraction = 0.52f,
                                                    ) {
                                                        Column(
                                                            modifier =
                                                                Modifier
                                                                    .fillMaxWidth()
                                                                    .heightIn(min = 220.dp)
                                                                    .verticalScroll(rememberScrollState()),
                                                        ) {
                                                            NodeInspectorPanelFor(inspectNode)
                                                        }
                                                    }
                                                }
                                            } else {
                                                val railNode =
                                                    selectedNodeStudioId
                                                        ?.let { effectiveNodeGraph.nodes[it] }
                                                        ?.takeIf {
                                                            it.schemaId !=
                                                                com.kinetix3d.model.NodeSchemaIds.GROUP_INPUT &&
                                                                it.schemaId !=
                                                                com.kinetix3d.model.NodeSchemaIds.GROUP_OUTPUT
                                                        }
                                                if (railNode != null) {
                                                    Row(
                                                        modifier = Modifier.fillMaxSize(),
                                                        horizontalArrangement = Arrangement.End,
                                                    ) {
                                                        Column(
                                                            modifier =
                                                                Modifier
                                                                    .width(
                                                                        if (
                                                                            studioLayoutMode ==
                                                                            StudioLayoutMode.MEDIUM_FOLDABLE
                                                                        ) {
                                                                            248.dp
                                                                        } else {
                                                                            300.dp
                                                                        },
                                                                    ).fillMaxHeight()
                                                                    .background(
                                                                        LocalKinetixColors.current.surfaceChrome,
                                                                    ).padding(8.dp),
                                                        ) {
                                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                                Text(
                                                                    text = "Inspector",
                                                                    color = LocalKinetixColors.current.inkPrimary,
                                                                    fontSize = 13.sp,
                                                                    fontWeight = FontWeight.SemiBold,
                                                                    maxLines = 1,
                                                                    modifier = Modifier.weight(1f),
                                                                )
                                                                com.kinetix3d.ui.theme.ObsidianIconButton(
                                                                    icon = com.kinetix3d.ui.theme.StudioIcons.Close,
                                                                    contentDescription = "Close inspector",
                                                                    onClick = { selectedNodeStudioId = null },
                                                                    minTouchTarget = 44.dp,
                                                                )
                                                            }
                                                            Column(
                                                                modifier =
                                                                    Modifier
                                                                        .weight(1f)
                                                                        .verticalScroll(rememberScrollState()),
                                                            ) {
                                                                NodeInspectorPanelFor(railNode)
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    },
                                    curveEditorSlot = { m ->
                                        StudioCurveEditorHost(m, holder, effectiveNodeGraph, activeClipProvider)
                                    },
                                    audioMixerSlot = { mod ->
                                        Column(
                                            modifier = mod.verticalScroll(rememberScrollState()).padding(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            val compNow = holder.timeline.demoState.activeComposition()
                                            AudioMixerDeck(
                                                tracks = compNow.tracks.toList(),
                                                masterAudio = compNow.masterAudio,
                                                selectedClip =
                                                    holder.selectedClipIdState.value?.let { compNow.clips[it] }
                                                        ?: activeClipProvider()?.let { compNow.clips[it.clipId] }
                                                        ?: compNow.clips.values.firstOrNull {
                                                            it.sourceOutUs >
                                                                it.sourceInUs
                                                        }
                                                        ?: compNow.clips.values.firstOrNull(),
                                                onTrackMutedChange = { trackId, muted ->
                                                    holder.timeline.applyEdit(
                                                        audioMixerUpdateTrack(
                                                            holder.timeline.demoState,
                                                            trackId,
                                                        ) { it.copy(isMuted = muted) },
                                                    )
                                                },
                                                onTrackSoloChange = { trackId, solo ->
                                                    holder.timeline.applyEdit(
                                                        audioMixerUpdateTrack(
                                                            holder.timeline.demoState,
                                                            trackId,
                                                        ) { it.copy(isSolo = solo) },
                                                    )
                                                },
                                                onTrackBusChange = { trackId, bus ->
                                                    holder.timeline.applyEdit(
                                                        audioMixerUpdateTrack(
                                                            holder.timeline.demoState,
                                                            trackId,
                                                        ) { it.copy(audioBus = bus) },
                                                    )
                                                },
                                                onClipAudioChange = { clipId, spec ->
                                                    holder.timeline.applyEdit(
                                                        audioMixerUpdateClipAudio(
                                                            holder.timeline.demoState,
                                                            clipId,
                                                            spec,
                                                        ),
                                                    )
                                                },
                                                onMasterChange = { bus ->
                                                    holder.timeline.applyEdit(
                                                        audioMixerUpdateMaster(holder.timeline.demoState, bus),
                                                    )
                                                    holder.eqLowDbState.value = bus.eqLowDb
                                                    holder.eqMidDbState.value = bus.eqMidDb
                                                    holder.eqHighDbState.value = bus.eqHighDb
                                                },
                                                vuSnapshot =
                                                    holder.playback.timelineAudioState.value
                                                        ?.vuSnapshot,
                                                minTouchTarget = minTouchTarget,
                                                clipDuckingByClipId = holder.timeline.clipDuckingByClipIdState.value,
                                                onClipDuckingChange = { id, cfg ->
                                                    holder.timeline.setClipAudioDucking(
                                                        id,
                                                        cfg.fadeCurve,
                                                        cfg.duckingRole,
                                                        cfg.duckGainDb,
                                                    )
                                                },
                                            )
                                        }
                                    },
                                    stage3dGlslSlot = { m ->
                                        Stage3dGlslWorkspacePane(
                                            modifier = m,
                                            holder = holder,
                                            effectiveNodeGraph = effectiveNodeGraph,
                                            onGraphChanged = { persistNodeStudioGraph() },
                                        )
                                    },
                                )
                            }
                        },
                        contextualClipBarSlot =
                            if (studioLayoutMode == StudioLayoutMode.COMPACT_PORTRAIT) {
                                { m -> StudioContextualClipBar(m, holder, minTouchTarget) }
                            } else {
                                null
                            },
                        bottomDockSlot =
                            if (studioFormFactor == StudioFormFactor.COMPACT_PORTRAIT &&
                                maxHeight < 390.dp
                            ) {
                                // UX-BLUEPRINT-LOCKED.md §5.2 rule #6: omit the 1.dp divider + dock row.
                                null
                            } else {
                                { mod ->
                                    StudioBottomDock(
                                        mod,
                                        holder,
                                        activeClipProvider,
                                        minTouchTarget = studioFormFactor.minTouchTargetDp,
                                    )
                                }
                            },
                        bottomSheetSlot = {
                            StudioBottomSheetHost(holder) {
                                StudioSidePanel(
                                    modifier = Modifier.fillMaxWidth(),
                                    showDeckTabs = false,
                                    holder = holder,
                                    layoutMode = studioLayoutMode,
                                    deviceProfile = deviceProfile,
                                    renderGuard = renderGuard,
                                    exportStateFlow = exportStateFlow,
                                    minTouchTarget = minTouchTarget,
                                    activeClipProvider = activeClipProvider,
                                    rangeStartUs = rangeStartUs,
                                    rangeEndUs = rangeEndUs,
                                    rangeDurationUs = rangeDurationUs,
                                    originalSourcePathProvider = originalSourcePathProvider,
                                    activeSourcePathProvider = activeSourcePathProvider,
                                    overlaySourcePathProvider = overlaySourcePathProvider,
                                    overlayClipProvider = overlayClipProvider,
                                    effectiveNodeGraph = effectiveNodeGraph,
                                    permissionGuideState = permissionGuide,
                                    permissionSnapshotState = permissionSnapshot,
                                    onAllowPermission = onAllowPermission,
                                    onOpenAppSettings = onOpenAppSettings,
                                    onDismissPermissionGuide = onDismissPermissionGuide,
                                    onRequestPermission = onRequestPermission,
                                    platformApi = platformApi,
                                    onExportWithFlush = onExportWithFlush,
                                    timingCardExpandedState = timingCardExpandedState,
                                )
                            }
                        },
                    )
                }

                StudioViewportContainer(
                    holder = holder,
                    decoderPool = decoderPool,
                    activeSourcePathProvider = activeSourcePathProvider,
                    originalSourcePathProvider = originalSourcePathProvider,
                    activeCompareNodeId = activeCompareNodeId,
                    effectiveNodeGraph = effectiveNodeGraph,
                    mediaError = mediaError,
                    imeVisible = imeVisible,
                    onRegisterRenderView = onRegisterRenderView,
                    onRelinkMedia = { media.launchImport() },
                    onClearBrokenSource = {
                        media.clearBrokenSource(activeSourcePathState.value)
                        renderView?.setSourcePath(null)
                    },
                    activeClipIdProvider = { activeClipProvider()?.clipId },
                    layoutMode = studioLayoutModeState.value,
                )

                StudioDialogHost(
                    holder = holder,
                    projects = projects,
                    exportStateFlow = exportStateFlow,
                    layoutMode = classifyStudioLayout(configuration.screenWidthDp, configuration.screenHeightDp),
                    activeSourcePathProvider = activeSourcePathProvider,
                    rangeDurationUs = rangeDurationUs,
                    effectiveNodeGraph = effectiveNodeGraph,
                    deviceProfile = deviceProfile,
                    activeClipProvider = activeClipProvider,
                    onShareDiagnostics = onShareDiagnostics,
                    permissionGuideState = permissionGuide,
                    permissionSnapshotState = permissionSnapshot,
                    onAllowPermission = onAllowPermission,
                    onOpenAppSettings = onOpenAppSettings,
                    onDismissPermissionGuide = onDismissPermissionGuide,
                    onRequestPermission = onRequestPermission,
                    thermalStatusFlow = thermalStatusFlow,
                    archiveTransferStatusState = archiveTransferStatusState,
                    archiveErrorMessageState = archiveErrorMessageState,
                    missingArchiveMediaIdsState = missingArchiveMediaIdsState,
                    onCancelArchiveTransfer = onCancelArchiveTransfer,
                    onDismissArchiveError = onDismissArchiveError,
                    onDismissMissingArchiveMedia = onDismissMissingArchiveMedia,
                    onOpenMediaPoolForRelink = {
                        holder.showMediaState.value = true
                        onOpenMediaPoolForRelink()
                    },
                    onExportProjectArchive = onExportProjectArchive,
                    onImportProjectArchive = onImportProjectArchive,
                    onExportWithFlush = onExportWithFlush,
                    themeId = themeId,
                    onSelectTheme = { id ->
                        themeExplicitlySet = true
                        themeId = id
                        scope.launch(Dispatchers.IO) { prefsStore?.setTheme(id) }
                    },
                    reduceMotionOverride = reduceMotionOverride,
                    onSetReduceMotionOverride = { override ->
                        reduceMotionExplicitlySet = true
                        reduceMotionOverride = override
                        scope.launch(Dispatchers.IO) { prefsStore?.setReduceMotionOverride(override) }
                    },
                )

                // TASK-007I-E §1: zero-recomposition leaf starter sheet.
                // visibleState is passed by reference (State<Boolean>,
                // NEVER .value), so toggling showStarterTemplatesState
                // never recomposes StudioDialogHost or this root scope.
                StarterTemplateGallerySheet(
                    visibleState = holder.showStarterTemplatesState,
                    onSelectTemplate = { template ->
                        val templateGraph = template.buildGraph()
                        nodeGraph.applyPreset(templateGraph)
                        resolveFxTargetClipId(
                            timeline.demoState,
                            holder.selectedClipIdState.value,
                            activeClipProvider(),
                        )?.let { clipId ->
                            timeline.updateClipNodeGraph(clipId, templateGraph, "Preset applied")
                        }
                        resyncGlbAndAiState(templateGraph, clearStatusMessages = true)
                        holder.showStarterTemplatesState.value = false
                    },
                    onDismiss = { holder.showStarterTemplatesState.value = false },
                )

                // TASK-008C §2: zero-recomposition permission guide root leaf.
                // guideState is passed by reference (State<PermissionGuideState>,
                // NEVER .value), so showing/dismissing it never recomposes this root.
                PermissionGuideOverlay(
                    guideState = permissionGuide,
                    onAllowPermission = onAllowPermission,
                    onOpenAppSettings = onOpenAppSettings,
                    onDismiss = onDismissPermissionGuide,
                )

                // TASK-009A §3.1: zero-recomposition transient status banner leaf.
                // statusBannerEventState is passed by reference; this root body
                // never reads .value, so KinetixRecomp == 0 is strictly preserved.
                StudioStatusBanner(
                    bannerEventState = holder.statusBannerEventState,
                    modifier =
                        Modifier
                            .align(Alignment.BottomCenter)
                            .padding(innerPadding)
                            .padding(horizontal = 16.dp)
                            .padding(
                                bottom =
                                    if (classifyStudioLayout(
                                            configuration.screenWidthDp,
                                            configuration.screenHeightDp,
                                        ) == StudioLayoutMode.COMPACT_PORTRAIT
                                    ) {
                                        64.dp
                                    } else {
                                        12.dp
                                    },
                            ),
                )
            }
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF10141B)
@Composable
private fun KinetixStudioAppPreview() {
    KinetixStudioApp()
}

/**
 * TASK-009A §3.1: transient status-banner leaf. The event state is read ONLY
 * here (never in KinetixStudioApp's root body) so posting a banner can never
 * recompose the app root. [StatusBannerEvent.seq] is strictly monotonic, so
 * consecutive identical messages always re-trigger the 2.8 s auto-dismiss.
 */
@Composable
private fun StudioStatusBanner(
    bannerEventState: State<StatusBannerEvent?>,
    modifier: Modifier = Modifier,
) {
    val event = bannerEventState.value
    var visibleEvent by remember { mutableStateOf<StatusBannerEvent?>(null) }
    LaunchedEffect(event?.seq) {
        if (event != null) {
            visibleEvent = event
            delay(2_800L)
            visibleEvent = null
        }
    }
    val shown = visibleEvent ?: return
    Box(
        modifier =
            modifier
                .clip(RoundedCornerShape(999.dp))
                .background(LocalKinetixColors.current.surfaceElevated, RoundedCornerShape(999.dp))
                .border(1.dp, LocalKinetixColors.current.accentPrimary, RoundedCornerShape(999.dp))
                .clickable { visibleEvent = null }
                .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            text = shown.message,
            color = LocalKinetixColors.current.inkPrimary,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
    }
}

/**
 * TASK-012D: isolated BSP back stack. Composed before every modal host so
 * dialogs (registered later) always keep LIFO BackHandler precedence.
 * Dispatch order: maximize -> Portrait bottom pane -> Timeline -> clear clip.
 */
@Composable
private fun BspBackHandlerLeaf(holder: StudioStateHolder) {
    val controller = holder.bspController
    BackHandler(enabled = holder.selectedClipIdState.value != null) {
        holder.selectedClipIdState.value = null
    }
    BackHandler(
        enabled =
            controller.rootState.value
                .findViewportPaneIds()
                .isNotEmpty() ||
                controller.rootState.value
                    .allLeaves()
                    .size > 1,
    ) {
        val root = controller.rootState.value
        val lower =
            (root as? com.kinetix3d.ui.workspace.WorkspaceBspNode.Split)
                ?.second
                ?.allLeaves()
                ?.firstOrNull { it.type != WorkspacePaneType.VIEWPORT }
        if (lower != null && lower.type != WorkspacePaneType.TIMELINE) {
            controller.togglePortraitBottomPane(WorkspacePaneType.TIMELINE)
        }
    }
    BackHandler(enabled = controller.maximizedPaneIdState.value != null) {
        controller.maximizedPaneIdState.value = null
    }
}

/**
 * TASK-012D: 3D Stage & GLSL BSP pane. A compact 3-tab segmented bar hosts the
 * Stage 3D inspector, the particles/physics inspector and an inline GLSL recipe
 * selector that keeps the live GLSL editor one tap away.
 */
@Composable
private fun Stage3dGlslWorkspacePane(
    modifier: Modifier,
    holder: StudioStateHolder,
    effectiveNodeGraph: NodeGraph,
    onGraphChanged: () -> Unit,
) {
    val isTier3 = false
    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    val stage3dInitial =
        remember(effectiveNodeGraph) { Stage3DAndParticlesGraphBinding.readStage3DState(effectiveNodeGraph) }
    val particles3dInitial =
        remember(effectiveNodeGraph) { Stage3DAndParticlesGraphBinding.readParticles3DState(effectiveNodeGraph) }
    Column(
        modifier = modifier.fillMaxSize().padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ObsidianSegmentedBar(
            items = listOf("3D Stage", "Particles", "GLSL"),
            selectedIndex = clampStage3dGlslTab(tabIndex),
            onSelect = { tabIndex = clampStage3dGlslTab(it) },
            modifier = Modifier.fillMaxWidth(),
            minTouchTarget = 36.dp,
            equalWeight = true,
        )
        when (clampStage3dGlslTab(tabIndex)) {
            0 -> {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    Stage3DInspectorPanel(
                        initial = stage3dInitial,
                        isTier3 = isTier3,
                        onStateChange = { next ->
                            val upserted =
                                Stage3DAndParticlesGraphBinding.upsertStage3DNode(effectiveNodeGraph, next, isTier3)
                            holder.nodeGraph.mutateGraph(effectiveNodeGraph) { upserted }
                            val nodeId = Stage3DAndParticlesGraphBinding.findStage3DNodeId(upserted)
                            holder.nodeGraph.transientMutationManager.setBatch(
                                Stage3DAndParticlesGraphBinding.buildStage3DOverrides(nodeId, next, isTier3),
                            )
                            holder.renderViewState.value?.setTransientOverrides(
                                holder.nodeGraph.transientMutationManager.snapshot(),
                            )
                        },
                        onStateCommit = { next ->
                            val updated =
                                Stage3DAndParticlesGraphBinding.upsertStage3DNode(effectiveNodeGraph, next, isTier3)
                            holder.commitClipNodeGraph(
                                holder.selectedClipIdState.value,
                                effectiveNodeGraph,
                                "3D Stage updated",
                            ) { updated }
                            holder.nodeGraph.transientMutationManager.clearAll()
                            holder.renderViewState.value?.setTransientOverrides(
                                com.kinetix3d.model.TransientOverrideMap.EMPTY,
                            )
                            onGraphChanged()
                        },
                    )
                }
            }

            1 -> {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    Particles3DPhysicsPanel(
                        initial = particles3dInitial,
                        isTier3 = isTier3,
                        onStateChange = { next ->
                            val upserted =
                                Stage3DAndParticlesGraphBinding.upsertParticles3DNode(
                                    effectiveNodeGraph,
                                    next,
                                    isTier3,
                                )
                            holder.nodeGraph.mutateGraph(effectiveNodeGraph) { upserted }
                            val nodeId = Stage3DAndParticlesGraphBinding.findParticles3DNodeId(upserted)
                            holder.nodeGraph.transientMutationManager.setBatch(
                                Stage3DAndParticlesGraphBinding.buildParticles3DOverrides(nodeId, next, isTier3),
                            )
                            holder.renderViewState.value?.setTransientOverrides(
                                holder.nodeGraph.transientMutationManager.snapshot(),
                            )
                        },
                        onStateCommit = { next ->
                            val updated =
                                Stage3DAndParticlesGraphBinding.upsertParticles3DNode(
                                    effectiveNodeGraph,
                                    next,
                                    isTier3,
                                )
                            holder.commitClipNodeGraph(
                                holder.selectedClipIdState.value,
                                effectiveNodeGraph,
                                "Particles updated",
                            ) { updated }
                            holder.nodeGraph.transientMutationManager.clearAll()
                            holder.renderViewState.value?.setTransientOverrides(
                                com.kinetix3d.model.TransientOverrideMap.EMPTY,
                            )
                            onGraphChanged()
                        },
                    )
                }
            }

            else -> {
                GlslRecipePane(holder, effectiveNodeGraph, onGraphChanged)
            }
        }
    }
}

private data class GlslRecipe(
    val name: String,
    val source: String,
)

private val InlineGlslRecipes: List<GlslRecipe> =
    listOf(
        GlslRecipe("Passthrough", "vec4 kinetix(vec4 c) { return c; }"),
        GlslRecipe("Invert", "vec4 kinetix(vec4 c) { return vec4(1.0 - c.rgb, c.a); }"),
        GlslRecipe(
            "Vignette",
            "vec4 kinetix(vec4 c) { vec2 p = c.xy - 0.5; return c * smoothstep(0.75, 0.2, length(p)); }",
        ),
    )

@Composable
private fun GlslRecipePane(
    holder: StudioStateHolder,
    effectiveNodeGraph: NodeGraph,
    onGraphChanged: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "GLSL RECIPES",
            color = colors.inkSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
        InlineGlslRecipes.forEach { recipe ->
            val selected = holder.nodeGraph.glslDraftState.value == recipe.source
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .background(
                            if (selected) colors.surfaceControl else colors.surfaceChrome,
                            RoundedCornerShape(StudioShapeTokens.radiusSm),
                        ).clickable(role = Role.Button) {
                            holder.nodeGraph.glslDraftState.value = recipe.source
                        }.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = recipe.name,
                    color = if (selected) colors.accentPrimary else colors.inkPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.weight(1f))
                if (selected) {
                    Icon(
                        imageVector = StudioIcons.Check,
                        contentDescription = "Selected",
                        tint = colors.accentPrimary,
                        modifier = Modifier.width(16.dp).height(16.dp),
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Apply to Graph",
                color = colors.accentPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier =
                    Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .background(colors.surfaceControl, RoundedCornerShape(StudioShapeTokens.radiusSm))
                        .clickable(role = Role.Button) {
                            holder.nodeGraph.applyGlslSource(effectiveNodeGraph, holder.nodeGraph.glslDraftState.value)
                            onGraphChanged()
                        }.padding(horizontal = 12.dp, vertical = 10.dp),
            )
            Text(
                text = "Open Live GLSL Editor",
                color = colors.inkPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier =
                    Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .background(colors.surfaceControl, RoundedCornerShape(StudioShapeTokens.radiusSm))
                        .clickable(role = Role.Button) {
                            holder.nodeGraph.showGlslEditorState.value = true
                        }.padding(horizontal = 12.dp, vertical = 10.dp),
            )
        }
    }
}
