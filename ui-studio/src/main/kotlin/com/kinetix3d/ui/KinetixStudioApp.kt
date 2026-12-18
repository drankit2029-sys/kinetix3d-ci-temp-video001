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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.platform.LocalWindowInfo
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
import com.kinetix3d.render.demoCompositeGraph
import com.kinetix3d.ui.inspector.InspectorBspHeaderActions
import com.kinetix3d.ui.inspector.InspectorFxRootPanel
import com.kinetix3d.ui.inspector.InspectorHalfSheetHost
import com.kinetix3d.ui.inspector.InspectorHalfSheetMount
import com.kinetix3d.ui.inspector.InspectorPillStrip
import com.kinetix3d.ui.inspector.InspectorPinToggle
import com.kinetix3d.ui.inspector.NodeInspectorPanelFor
import com.kinetix3d.ui.inspector.StudioMediaPoolSlot
import com.kinetix3d.ui.inspector.ViewportPaneSwitcherSlot
import com.kinetix3d.ui.state.StudioPreferencesStore
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.state.resolvePlaybackStartUs
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioBottomSheet
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioThemeId
import com.kinetix3d.ui.theme.studioTouchTarget
import com.kinetix3d.ui.workspace.WorkspaceBspRenderer
import com.kinetix3d.ui.workspace.WorkspacePaneType
import com.kinetix3d.ui.workspace.allLeaves
import com.kinetix3d.ui.workspace.classifyWorkspaceFormFactor
import com.kinetix3d.ui.workspace.findViewportPaneIds
import com.kinetix3d.ui.workspace.isPaneAtBottomEdge
import com.kinetix3d.ui.workspace.readCustomPresets
import com.kinetix3d.ui.workspace.readOrDefault
import com.kinetix3d.ui.workspace.resolveNodeStudioRailWidthDp
import com.kinetix3d.ui.workspace.writeAtomic
import com.kinetix3d.ui.workspace.writeCustomPresetsAtomic
import kotlinx.coroutines.CancellationException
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
    // TASK-046 E2E & Fuzz automation extras (FLAG_DEBUGGABLE-gated, parsed in :app).
    val addText2d: String? = null,
    val splitAtPlayhead: Boolean = false,
    val trimEndUs: Long? = null,
    val importArchivePath: String? = null,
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

/**
 * TASK-040 WS-2: IO for the kpreset launchers that keeps structured
 * cancellation and fatal JVM errors intact: [CancellationException] is
 * rethrown (never swallowed) and [Error] propagates, while ordinary IO
 * failures return null (matching the previous runCatching().getOrNull()).
 */
internal suspend inline fun <T> runCancellableIo(crossinline block: suspend () -> T): T? =
    try {
        block()
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        null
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
    // TASK-020 §3.4: classify from the real (pre-inset) window box, not the
    // configuration snapshot, so desktop/freeform and split-screen windows land
    // in the same bucket as the BSP tree. Configuration is only a cold-start fallback.
    val windowContainerSize = LocalWindowInfo.current.containerSize
    val hasWindowSize = windowContainerSize.width > 0 && windowContainerSize.height > 0
    val densityScale = density.density
    val windowWidthDp =
        if (hasWindowSize) {
            (windowContainerSize.width / densityScale).toInt()
        } else {
            configuration.screenWidthDp
        }
    val windowHeightDp =
        if (hasWindowSize) {
            (windowContainerSize.height / densityScale).toInt()
        } else {
            configuration.screenHeightDp
        }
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
        // TASK-026 §3.4: never latch the flush guard while a run is already active (or it would
        // deadlock at true forever); the finally below always releases it.
        if (exportStateFlow.value !is ExportState.Running && isFlushingExport.compareAndSet(false, true)) {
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
    var largeTouchTargets by remember { mutableStateOf(false) }
    var largeTouchTargetsExplicitlySet by remember { mutableStateOf(false) }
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
        val loadedLargeTouchTargets = store.loadLargeTouchTargets()
        if (!themeExplicitlySet) themeId = loadedTheme
        if (!reduceMotionExplicitlySet) reduceMotionOverride = loadedReduceMotion
        if (!largeTouchTargetsExplicitlySet) largeTouchTargets = loadedLargeTouchTargets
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
        classifyStudioLayout(windowWidthDp, windowHeightDp) in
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
        playback.timelineAudioState.value
            ?.takeIf { it.isActive() }
            ?.positionUsOrNull()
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
        KinetixTheme(
            themeId = themeId,
            reduceMotionOverride = reduceMotionOverride,
            largeTouchTargets = largeTouchTargets,
        ) {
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
                        runCancellableIo {
                            withContext(Dispatchers.IO) {
                                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            }
                        }
                    if (bytes != null) pendingKpresetImportBytes = bytes
                }
            }
        }
    val kpresetExportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            if (uri != null) {
                val bytes = kpresetExportBytes
                scope.launch {
                    runCancellableIo {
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
            holder.resyncSelectionAndTransientState(nodeGraph.nodeStudioGraphState.value)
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
        if (maxOf(exportWidth, export.exportHeightState.intValue) >= 3840 &&
            !profile.supportsEncode(VideoMime.H264, 3840, 2160)
        ) {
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
                    val activeComp = state.activeComposition()
                    val baseDsp = MasterDspConfig.fromBus(activeComp.masterAudio)
                    timelineAudio.updateMasterDsp(
                        baseDsp.copy(
                            masterGain = if (muted) 0f else baseDsp.masterGain,
                            lowDb = eqLowDb,
                            midDb = eqMidDb,
                            highDb = eqHighDb,
                        ),
                    )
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
    LaunchedEffect(eqLowDb, eqMidDb, eqHighDb, muted, playback.timelineAudioState.value) {
        playback.timelineAudioState.value?.let { timelineAudio ->
            val masterComp = holder.timeline.demoState.activeComposition()
            val baseDsp = MasterDspConfig.fromBus(masterComp.masterAudio)
            timelineAudio.updateMasterDsp(
                baseDsp.copy(
                    masterGain = if (muted) 0f else baseDsp.masterGain,
                    lowDb = eqLowDb,
                    midDb = eqMidDb,
                    highDb = eqHighDb,
                ),
            )
        }
    }
    LaunchedEffect(isPlaying) {
        if (isPlaying) {
            val timelineAudio =
                playback.timelineAudioState.value
                    ?: playback.openTimelineAudio(
                        holder.timeline.demoState,
                        context.applicationContext,
                        holder.timeline.clipDuckingByClipIdState.value,
                    )
            timelineAudio.start(resolvePlaybackStartUs(playheadUsState.longValue, playback.clock.durationUs))
        } else {
            playback.timelineAudioState.value?.pause()
        }
    }
    LaunchedEffect(muted, playback.timelineAudioState.value) {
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
            syncNodeGraphFromClip(nodeGraph, null)
            holder.resyncSelectionAndTransientState(null, clearAllSelections = true)
            resyncGlbAndAiState(null, clearStatusMessages = true)
            return@LaunchedEffect
        }
        val selectedClip = timeline.demoState.activeComposition().clips[selectedId]
        if (selectedClip == null) {
            syncNodeGraphFromClip(nodeGraph, null)
            holder.resyncSelectionAndTransientState(null, clearAllSelections = true)
            resyncGlbAndAiState(null, clearStatusMessages = true)
            return@LaunchedEffect
        }
        resyncGlbAndAiState(selectedClip.nodeGraph, clearStatusMessages = true)
        if (selectedClip.payload is AudioClipPayload) {
            syncNodeGraphFromClip(nodeGraph, null)
            holder.resyncSelectionAndTransientState(null, clearAllSelections = true)
            return@LaunchedEffect
        }
        syncNodeGraphFromClip(nodeGraph, selectedClip.nodeGraph)
        holder.resyncSelectionAndTransientState(nodeGraph.nodeStudioGraphState.value, clearAllSelections = true)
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

    fun guardNodeStudioMutation(block: () -> Unit) {
        val targetId =
            resolveFxTargetClipId(timeline.demoState, holder.selectedClipIdState.value, activeClipProvider())
        if (targetId != null && timeline.isClipOnLockedTrack(targetId)) {
            holder.postStatusBanner("Unlock track to edit")
        } else {
            block()
        }
    }
    var portraitInspectorNodeId by holder.portraitInspectorNodeIdState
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
                if (targetId != null && holder.timeline.isClipOnLockedTrack(targetId)) {
                    holder.postStatusBanner("Unlock track to edit")
                } else {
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
        val uri = Uri.parse(importUri)
        if (!shouldAdoptImportedAspect(cfg.importMode)) {
            // P0-B: V2 overlay PiP composite - never replaces V1 or mutates canvas aspect ratio.
            media.importUriAssetOnly(uri)?.let { asset ->
                val priorEffects = nodeGraph.selectedEffectsState.value
                val timelineComp = timeline.demoState.activeComposition()
                val beforeIds = timelineComp.clips.keys
                timeline.addOverlay(
                    playheadUs = holder.playheadUsState.longValue,
                    activeMediaPath = asset.uri,
                )
                val afterComp = timeline.demoState.activeComposition()
                val newV2Id =
                    (afterComp.clips.keys - beforeIds).firstOrNull()
                        ?: afterComp.clips.values
                            .lastOrNull {
                                it.trackId != "V1" && (it.payload is VideoClipPayload || it.assetId != null)
                            }?.clipId
                if (newV2Id != null) {
                    val compositeGraph = demoCompositeGraph(nodeGraph.compositeBlendModeState.intValue.toFloat())
                    timeline.updateClipNodeGraph(newV2Id, compositeGraph, status = "V2 overlay composite attached")
                    syncNodeGraphFromClip(nodeGraph, compositeGraph)
                    nodeGraph.selectedEffectsState.value = resolveOverlayDebugEffects(priorEffects)
                    timeline.selectedClipIdState.value = newV2Id
                }
            }
        } else {
            media
                .handleImportUri(
                    uri,
                    appendToV1 = cfg.importMode != "replace",
                    persistToPrefs = false,
                    persistToStore = false,
                ).join()
            if (cfg.importMode == "replace") {
                // P0-D: adopt the imported asset's canvas aspect + 1080p export dimensions.
                val pool = media.projectStateProvider().mediaPool
                val importedActive =
                    pool.values.lastOrNull {
                        it.uri == media.activeMediaPathState.value
                    }
                if (importedActive != null) {
                    val adoptedPreset =
                        if (importedActive.height > importedActive.width && importedActive.width > 0) {
                            CanvasAspectPreset.RATIO_9_16
                        } else if (importedActive.width > 0 && importedActive.width == importedActive.height) {
                            CanvasAspectPreset.RATIO_1_1
                        } else {
                            CanvasAspectPreset.RATIO_16_9
                        }
                    val presets = exportResolutionPresetsFor(adoptedPreset)
                    val default1080p = presets.getOrNull(1) ?: presets.first()
                    export.exportWidthState.intValue = default1080p.width
                    export.exportHeightState.intValue = default1080p.height
                }
            }
        }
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

    KinetixTheme(
        themeId = themeId,
        reduceMotionOverride = reduceMotionOverride,
        largeTouchTargets = largeTouchTargets,
    ) {
        Scaffold(
            modifier =
                Modifier
                    .fillMaxSize()
                    .semantics { testTagsAsResourceId = true },
            containerColor = LocalKinetixColors.current.canvas,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
        ) { innerPadding ->
            // studioFormFactorState is updated by SideEffect next to studioLayoutModeState.
            val studioFormFactorState =
                remember {
                    mutableStateOf(
                        classifyStudioFormFactor(windowWidthDp, windowHeightDp),
                    )
                }
            BoxWithConstraints(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(LocalKinetixColors.current.canvas)
                        .onGloballyPositioned { rootCoordsHolder[0] = it }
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
                // Un-padded edge-to-edge root size, same coordinate space as rootCoordsHolder[0].
                val preInsetWidthDp = maxWidth.value.toInt().coerceAtLeast(1)
                val preInsetHeightDp = maxHeight.value.toInt().coerceAtLeast(1)
                val rootMaxHeightDp = maxHeight
                val studioLayoutModeState =
                    remember {
                        mutableStateOf(
                            classifyStudioLayout(windowWidthDp, windowHeightDp),
                        )
                    }
                BoxWithConstraints(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .consumeWindowInsets(innerPadding)
                            .padding(
                                WindowInsets.safeDrawing
                                    .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                                    .asPaddingValues(),
                            ),
                ) {
                    // Post-inset content box: only the safe height downgrades a
                    // portrait window; width/height classification stays pre-inset.
                    val safeHeightDp = maxHeight.value.toInt().coerceAtLeast(1)
                    val studioFormFactor =
                        classifyStudioFormFactor(
                            preInsetWidthDp,
                            preInsetHeightDp,
                            safeHeightDp = safeHeightDp,
                        )
                    val studioLayoutMode = studioFormFactor.toLegacyLayoutMode()
                    SideEffect { studioLayoutModeState.value = studioLayoutMode }
                    SideEffect { studioFormFactorState.value = studioFormFactor }
                    SideEffect {
                        holder.bspController.onFormFactorChanged(
                            classifyWorkspaceFormFactor(preInsetWidthDp, preInsetHeightDp),
                        )
                    }
                    LaunchedEffect(studioFormFactor, preInsetWidthDp > preInsetHeightDp) {
                        Log.i(
                            "KinetixWorkflow",
                            "studio_form_factor=${studioFormFactor.name} is_landscape=${preInsetWidthDp > preInsetHeightDp}",
                        )
                    }
                    val studioMetrics = studioLayoutMetrics(studioLayoutMode, safeHeightDp)
                    val compactChrome = studioMetrics.compactChrome
                    val minTouchTarget = studioTouchTarget(36.dp)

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
                            )
                        },
                        bspContentSlot = { mod ->
                            WorkspaceBspRenderer(
                                controller = holder.bspController,
                                modifier = mod,
                                hoistViewportSwitcher = true,
                                headerActions = { leaf -> InspectorBspHeaderActions(holder, leaf) },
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
                                        // Reserve the nav-bar inset only when this pane really
                                        // touches the bottom edge (or is maximized).
                                        val inspectorAtBottomEdge =
                                            holder.bspController.maximizedPaneIdState.value != null ||
                                                holder.bspController.rootState.value
                                                    .isPaneAtBottomEdge(WorkspacePaneType.INSPECTOR_FX)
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
                                            onGraphChanged = { persistNodeStudioGraph() },
                                            reserveBottomNavInset = inspectorAtBottomEdge,
                                        )
                                    },
                                    mediaPoolSlot = { mod -> StudioMediaPoolSlot(mod, holder, minTouchTarget) },
                                    nodeStudioSlot = { mod ->
                                        Box(modifier = mod.fillMaxSize()) {
                                            @Composable
                                            fun NodeStudioRailFor(
                                                railNode: com.kinetix3d.model.GraphNode,
                                                railWidthDp: Float,
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxSize(),
                                                    horizontalArrangement = Arrangement.End,
                                                ) {
                                                    Column(
                                                        modifier =
                                                            Modifier
                                                                .width(railWidthDp.dp)
                                                                .fillMaxHeight()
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
                                                                minTouchTarget = studioTouchTarget(32.dp),
                                                            )
                                                        }
                                                        Column(
                                                            modifier =
                                                                Modifier
                                                                    .weight(1f)
                                                                    .verticalScroll(rememberScrollState()),
                                                        ) {
                                                            NodeInspectorPanelFor(
                                                                inspectedNode = railNode,
                                                                holder = holder,
                                                                effectiveNodeGraph = effectiveNodeGraph,
                                                                activeClipProvider = activeClipProvider,
                                                                onGraphChanged = { persistNodeStudioGraph() },
                                                                onTextInputOrModalActiveChange = {
                                                                    holder.precisionPillActiveState.value =
                                                                        it
                                                                },
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                            NodeStudioCanvas(
                                                graph = effectiveNodeGraph,
                                                modifier = Modifier.fillMaxSize(),
                                                selectedNodeId = selectedNodeStudioId,
                                                layoutMode = studioLayoutMode,
                                                pipPreview = null,
                                                pluginRegistry = nodeGraph.pluginRegistry,
                                                clipId = holder.selectedClipIdState.value,
                                                onRequestAddNode = { _worldPos ->
                                                    holder.showOperatorSearchState.value = true
                                                },
                                                hasSelectedClip = holder.selectedClipIdState.value != null,
                                                onOpenAddFx = { holder.showAddFxSheetState.value = true },
                                                onSelectNode = { id -> selectedNodeStudioId = id },
                                                onConnectNodes = { from, fromSock, to, toSock ->
                                                    guardNodeStudioMutation {
                                                        if (nodeGraph.connect(
                                                                effectiveNodeGraph,
                                                                from,
                                                                fromSock,
                                                                to,
                                                                toSock,
                                                            )
                                                        ) {
                                                            persistNodeStudioGraph()
                                                        }
                                                    }
                                                },
                                                onDisconnectEdge = { to, toSock ->
                                                    guardNodeStudioMutation {
                                                        nodeGraph.disconnect(effectiveNodeGraph, to, toSock)
                                                        persistNodeStudioGraph()
                                                    }
                                                },
                                                onSpliceNode = { wire, nodeId ->
                                                    guardNodeStudioMutation {
                                                        nodeGraph.spliceNode(
                                                            effectiveNodeGraph,
                                                            wire.toNodeId,
                                                            wire.toSocket,
                                                            nodeId,
                                                        )
                                                        persistNodeStudioGraph()
                                                    }
                                                },
                                                onToggleBypass = { id ->
                                                    guardNodeStudioMutation {
                                                        val before = nodeGraph.nodeStudioGraphState.value
                                                        nodeGraph.toggleBypass(effectiveNodeGraph, id)
                                                        val after = nodeGraph.nodeStudioGraphState.value
                                                        if (after !== before && after != before) {
                                                            persistNodeStudioGraph()
                                                        }
                                                    }
                                                },
                                                onDeleteNode = { id ->
                                                    guardNodeStudioMutation {
                                                        nodeGraph.deleteNodeRewiring(effectiveNodeGraph, id)
                                                        holder.resyncSelectionAndTransientState(
                                                            nodeGraph.nodeStudioGraphState.value,
                                                        )
                                                        if (portraitInspectorNodeId == id) {
                                                            portraitInspectorNodeId = null
                                                        }
                                                        persistNodeStudioGraph()
                                                    }
                                                },
                                                onNodeMoved = { id, pos ->
                                                    guardNodeStudioMutation {
                                                        nodeGraph.moveNode(effectiveNodeGraph, id, pos)
                                                        persistNodeStudioGraph()
                                                    }
                                                },
                                                onSpliceAndMoveNode = { nodeId, wire, pos ->
                                                    guardNodeStudioMutation {
                                                        nodeGraph.spliceNodeAtPosition(
                                                            effectiveNodeGraph,
                                                            wire.toNodeId,
                                                            wire.toSocket,
                                                            nodeId,
                                                            pos,
                                                        )
                                                        val updated = nodeGraph.nodeStudioGraphState.value
                                                        if (updated != null && updated != effectiveNodeGraph) {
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
                                                                guardNodeStudioMutation {
                                                                    nodeGraph.applyGlslSource(
                                                                        effectiveNodeGraph,
                                                                        nodeGraph.glslDraftState.value,
                                                                    )
                                                                    persistNodeStudioGraph()
                                                                }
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
                                                            NodeInspectorPanelFor(
                                                                inspectedNode = inspectNode,
                                                                holder = holder,
                                                                effectiveNodeGraph = effectiveNodeGraph,
                                                                activeClipProvider = activeClipProvider,
                                                                onGraphChanged = { persistNodeStudioGraph() },
                                                                onTextInputOrModalActiveChange = {
                                                                    holder.precisionPillActiveState.value =
                                                                        it
                                                                },
                                                            )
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
                                                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                                                        val railWidthDp = resolveNodeStudioRailWidthDp(maxWidth.value)
                                                        if (railWidthDp != null) {
                                                            NodeStudioRailFor(railNode, railWidthDp)
                                                        } else {
                                                            StudioBottomSheet(
                                                                show = true,
                                                                onDismiss = { selectedNodeStudioId = null },
                                                                title = "Node Inspector",
                                                                sheetGesturesEnabled = false,
                                                                maxHeightFraction = 0.55f,
                                                            ) {
                                                                Column(
                                                                    modifier =
                                                                        Modifier
                                                                            .fillMaxWidth()
                                                                            .verticalScroll(rememberScrollState()),
                                                                ) {
                                                                    NodeInspectorPanelFor(
                                                                        inspectedNode = railNode,
                                                                        holder = holder,
                                                                        effectiveNodeGraph = effectiveNodeGraph,
                                                                        activeClipProvider = activeClipProvider,
                                                                        onGraphChanged = { persistNodeStudioGraph() },
                                                                        onTextInputOrModalActiveChange = {
                                                                            holder.precisionPillActiveState.value =
                                                                                it
                                                                        },
                                                                    )
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    },
                                    curveEditorSlot = { m ->
                                        val curveAtBottomEdge =
                                            holder.bspController.maximizedPaneIdState.value != null ||
                                                holder.bspController.rootState.value
                                                    .isPaneAtBottomEdge(WorkspacePaneType.CURVE_EDITOR)
                                        StudioCurveEditorHost(
                                            modifier = m,
                                            holder = holder,
                                            effectiveNodeGraph = effectiveNodeGraph,
                                            activeClipProvider = activeClipProvider,
                                            reserveBottomNavInset = curveAtBottomEdge,
                                        )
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
                                            AudioEqStrip(holder)
                                        }
                                    },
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
                                    onGraphChanged = { persistNodeStudioGraph() },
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
                    viewportPaneSwitcherSlot = { ViewportPaneSwitcherSlot(holder) },
                )

                InspectorHalfSheetMount(
                    holder = holder,
                    effectiveNodeGraph = effectiveNodeGraph,
                    activeClipProvider = activeClipProvider,
                    layoutMode = studioLayoutModeState.value,
                    minTouchTarget = studioTouchTarget(36.dp),
                    isTier3 = deviceProfile?.tier == HardwareTier.TIER_3,
                    beatDetectionScope = scope,
                    platformApi = platformApi,
                    rootMaxHeightDp = rootMaxHeightDp,
                    onGraphChanged = { persistNodeStudioGraph() },
                    showHeader = false,
                )

                StudioDialogHost(
                    holder = holder,
                    projects = projects,
                    exportStateFlow = exportStateFlow,
                    layoutMode = studioLayoutModeState.value,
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
                    largeTouchTargets = largeTouchTargets,
                    onSetLargeTouchTargets = { enabled ->
                        largeTouchTargetsExplicitlySet = true
                        largeTouchTargets = enabled
                        scope.launch(Dispatchers.IO) { prefsStore?.setLargeTouchTargets(enabled) }
                    },
                )

                // TASK-007I-E §1: zero-recomposition leaf starter sheet.
                // visibleState is passed by reference (State<Boolean>,
                // NEVER .value), so toggling showStarterTemplatesState
                // never recomposes StudioDialogHost or this root scope.
                StarterTemplateGallerySheet(
                    visibleState = holder.showStarterTemplatesState,
                    onSelectTemplate = { template ->
                        val targetClipId =
                            resolveFxTargetClipId(
                                timeline.demoState,
                                holder.selectedClipIdState.value,
                                activeClipProvider(),
                            )
                        if (targetClipId != null && timeline.isClipOnLockedTrack(targetClipId)) {
                            holder.postStatusBanner("Unlock track to edit")
                        } else {
                            val templateGraph = template.buildGraph()
                            nodeGraph.applyPreset(templateGraph)
                            targetClipId?.let { clipId ->
                                timeline.updateClipNodeGraph(clipId, templateGraph, "Preset applied")
                            }
                            resyncGlbAndAiState(templateGraph, clearStatusMessages = true)
                            holder.showStarterTemplatesState.value = false
                        }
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
                val statusBannerNavBottom = WindowInsets.navigationBars.getBottom(LocalDensity.current)
                StudioStatusBanner(
                    bannerEventState = holder.statusBannerEventState,
                    modifier =
                        Modifier
                            .align(Alignment.BottomCenter)
                            .padding(innerPadding)
                            .padding(horizontal = 16.dp)
                            .padding(
                                bottom =
                                    12.dp +
                                        if (statusBannerNavBottom > 0) {
                                            with(LocalDensity.current) { statusBannerNavBottom.toDp() }
                                        } else {
                                            0.dp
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
