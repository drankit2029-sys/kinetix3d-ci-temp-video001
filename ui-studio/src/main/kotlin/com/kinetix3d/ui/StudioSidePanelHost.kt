/*
 * Kinetix3D Studio — :ui-studio
 * Extracted Obsidian sheets/panels/dialogs from KinetixStudioApp.kt: side panel,
 * portrait bottom sheet, timeline deck, compact bottom dock, media-pool column,
 * and every modal dialog (shortcuts, markers, media, tags, projects, EQ, settings).
 */

package com.kinetix3d.ui

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.kinetix3d.ai.AiBackendBridge
import com.kinetix3d.ai.CornerPinCurves
import com.kinetix3d.ai.KmatMatteCodec
import com.kinetix3d.ai.LumaFrameBuffer
import com.kinetix3d.ai.PlanarHomographyTracker
import com.kinetix3d.ai.PlanarQuad
import com.kinetix3d.ai.PlanarTrackSample
import com.kinetix3d.ai.PyramidalLkOpticalFlowTracker
import com.kinetix3d.ai.TrackPoint
import com.kinetix3d.ai.VideoFrameSampler
import com.kinetix3d.evaluator.KeyframeEvaluator
import com.kinetix3d.media.AudioTrackExtractor
import com.kinetix3d.media.ExtractAudioResult
import com.kinetix3d.media.ProxyDecisionPolicy
import com.kinetix3d.media.ScheduledClip
import com.kinetix3d.model.AudioBusSpec
import com.kinetix3d.model.AudioClipPayload
import com.kinetix3d.model.BuiltInTransitions
import com.kinetix3d.model.ClipAudioSpec
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CurveClipboardKind
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.DirtyRenderLock
import com.kinetix3d.model.ExtractedAudioProjectHelper
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.HardwareTier
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeGraphTopologyHelper
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.ProjectEditor
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.StudioClipboardHelper
import com.kinetix3d.model.TextClipPayload
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.model.VideoClipPayload
import com.kinetix3d.model.displayName
import com.kinetix3d.platform.api.PlatformApi
import com.kinetix3d.platform.project.ProjectSummary
import com.kinetix3d.render.KinetixRenderView
import com.kinetix3d.render.LoupeSpec
import com.kinetix3d.render.RenderStats
import com.kinetix3d.render.demoClipGraph
import com.kinetix3d.render.demoCompositeGraph
import com.kinetix3d.render.demoEffectsGraph
import com.kinetix3d.render.demoKernelGraph
import com.kinetix3d.render.glsl.BuiltinGlslRecipes
import com.kinetix3d.render.glsl.GlslSandboxValidator
import com.kinetix3d.render.glsl.GlslValidationResult
import com.kinetix3d.ui.inspector.AudioTabContent
import com.kinetix3d.ui.inspector.DeviceTabContent
import com.kinetix3d.ui.inspector.ExportTabContent
import com.kinetix3d.ui.inspector.FxTabExtras
import com.kinetix3d.ui.inspector.InspectorFxRootPanel
import com.kinetix3d.ui.inspector.MediaTabContent
import com.kinetix3d.ui.inspector.Stage3dParticlesGlslSection
import com.kinetix3d.ui.inspector.launchAutoCutoutJob
import com.kinetix3d.ui.inspector.launchMotionTrackingJob
import com.kinetix3d.ui.state.NodeGraphCoordinator
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.LocalLargeTouchTargets
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioCapsuleSlider
import com.kinetix3d.ui.theme.StudioCard
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.StudioSliderTouchBox
import com.kinetix3d.ui.theme.studioSurfaceClickable
import com.kinetix3d.ui.workspace.WorkspacePaneType
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.roundToInt

internal fun probeRustAbi(): String =
    try {
        "abi v${com.kinetix3d.media.KinetixAudioNative.abiVersion()}"
    } catch (t: Throwable) {
        "unavailable (${t.javaClass.simpleName})"
    }

internal val studioModules =
    listOf(
        StudioModule(com.kinetix3d.platform.ModuleInfo.NAME, "Version-adaptive OS APIs · first-boot profiler"),
        StudioModule(com.kinetix3d.model.ModuleInfo.NAME, "ProjectState · NodeGraph · SQLite WAL"),
        StudioModule(com.kinetix3d.evaluator.ModuleInfo.NAME, "Bezier/spring solvers · ArcLengthLUT · expressions"),
        StudioModule(
            com.kinetix3d.media.ModuleInfo.NAME,
            "Decoder pool · All-I proxy worker · Rust audio (cpal/AAudio)",
        ),
        StudioModule(com.kinetix3d.render.ModuleInfo.NAME, "GLES 3.2 DAG · DoD FBO pool · tile-bucket render"),
        StudioModule(com.kinetix3d.ai.ModuleInfo.NAME, "Offline NPU AI: SAM 2 · DepthAnything · Whisper"),
        StudioModule(ModuleInfo.NAME, "Adaptive studio UI · timeline · OmniTrackpad"),
    )

// ---------------------------------------------------------------------------
// Small shared UI atoms
// ---------------------------------------------------------------------------

internal data class StudioModule(
    val name: String,
    val description: String,
)

internal fun HardwareTier.displayName(): String =
    when (this) {
        HardwareTier.TIER_1 -> "TIER 1 · flagship"
        HardwareTier.TIER_2 -> "TIER 2 · mainstream"
        HardwareTier.TIER_3 -> "TIER 3 · low-RAM"
    }

internal fun DeviceCapabilityProfile.capabilityLine(): String =
    buildString {
        append(maxHwDecoders)
        append(" hw decoders · ")
        append(if (supportsRgba16f) "RGBA16F" else "RGBA8 only")
        append(if (supportsAhbZeroCopy) " · AHB zero-copy" else " · FBO-copy fallback")
        append(" · max ")
        append(maxTextureSize)
        append("px")
    }

@Composable
private fun accessibilityTouchTarget(minTouchTarget: Dp): Dp =
    if (LocalLargeTouchTargets.current) minTouchTarget.coerceAtLeast(48.dp) else minTouchTarget

@Composable
internal fun ModuleRow(module: StudioModule) {
    val colors = LocalKinetixColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(colors.accentPrimary),
        )
        Column {
            Text(
                text = module.name,
                color = colors.inkPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = module.description,
                color = colors.inkSecondary,
                fontSize = 11.sp,
                lineHeight = 14.sp,
            )
        }
    }
}

@Composable
internal fun ProfileSummary(profile: DeviceCapabilityProfile?) {
    val colors = LocalKinetixColors.current
    if (profile == null) {
        StatusLine("probing hardware…", colors.inkSecondary)
        return
    }
    StatusLine(
        "${profile.tier.displayName()} · ${profile.safeVramBudgetMb} MB VRAM",
        colors.accentPrimary,
    )
    StatusLine(profile.capabilityLine(), colors.inkPrimary)
    profile.glRenderer?.let { renderer -> StatusLine("GL: $renderer", colors.inkSecondary) }
    if (profile.approximate) {
        StatusLine("conservative estimate — first-boot probe not finalized", colors.semanticWarn)
    }
}

@Composable
internal fun RecoverySummary(inspection: DirtyRenderLock.Inspection?) {
    val colors = LocalKinetixColors.current
    if (inspection == null) {
        StatusLine("checking render guard…", colors.inkSecondary)
        return
    }
    when (inspection.state) {
        DirtyRenderLock.State.MISSING -> {
            StatusLine("render guard pristine (no frame written yet)", colors.inkSecondary)
        }

        DirtyRenderLock.State.CLEAN -> {
            StatusLine("render guard clean · last swap completed", colors.accentPrimary)
        }

        DirtyRenderLock.State.CORRUPT -> {
            StatusLine("torn guard record ignored · normal boot", colors.inkSecondary)
        }

        DirtyRenderLock.State.ACTIVE_RECORD -> {
            StatusLine(
                "SAFE RECOVERY ARMED · interrupted frame ${inspection.generation} " +
                    "(node ${inspection.nodeIdHash.toString(16)})",
                colors.semanticWarn,
            )
        }
    }
}

/**
 * Phase 6D export action leaf: collects [exportStateFlow] here so progress ticks
 * never recompose the studio root.
 */
@Composable
internal fun ExportActionLeaf(
    exportStateFlow: StateFlow<ExportState>,
    minTouchTarget: Dp,
    exportLabel: String,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onCancelExport: () -> Unit,
    onOpenExport: (String) -> Unit,
) {
    val state by exportStateFlow.collectAsState()
    val running = state is ExportState.Running
    val colors = LocalKinetixColors.current
    // TASK-032: this leaf has zero Roborazzi callers, so the 48.dp a11y floor is enforced here.
    val touchTarget = accessibilityTouchTarget(minTouchTarget)
    val progress =
        when (state) {
            is ExportState.Running -> (state as ExportState.Running).progress
            is ExportState.Success -> 1f
            else -> 0f
        }
    val status =
        when (state) {
            ExportState.Idle -> null
            is ExportState.Running -> "exporting…"
            is ExportState.Success -> "exported ${(state as ExportState.Success).frames} frames"
            is ExportState.Failure -> "export failed: ${(state as ExportState.Failure).message}"
            ExportState.Cancelled -> "export cancelled"
        }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onExport,
                enabled = !running,
                modifier = Modifier.heightIn(min = touchTarget),
            ) {
                Text(if (running) "Exporting…" else exportLabel)
            }
            TextButton(
                onClick = onImport,
                modifier = Modifier.heightIn(min = touchTarget),
            ) { Text("Import") }
            val successUri = (state as? ExportState.Success)?.uri
            if (successUri != null) {
                TextButton(
                    onClick = { onOpenExport(successUri) },
                    modifier = Modifier.heightIn(min = touchTarget),
                ) { Text("Open") }
            }
            if (running) {
                TextButton(
                    onClick = onCancelExport,
                    modifier = Modifier.heightIn(min = touchTarget),
                ) { Text("Cancel") }
            }
        }
        if (status != null) {
            Text(status, color = colors.inkSecondary, fontSize = 11.sp)
        }
        if (running) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
internal fun StudioBottomSheetHost(
    holder: StudioStateHolder,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    PortraitBottomSheetHost(
        show = holder.showPortraitSheetState.value,
        onDismiss = { holder.showPortraitSheetState.value = false },
        title = "Inspector / FX / Media / Export / Device / Audio",
        content = content,
    )
}

internal fun clipLocalTimeUsFor(
    holder: StudioStateHolder,
    clipId: String,
): Long {
    val clip =
        holder.timeline.demoState
            .activeComposition()
            .clips[clipId] ?: return 0L
    return (holder.playheadUsState.longValue - clip.timelineInUs).coerceIn(0L, clip.durationUs)
}

/** Seeds [demoClipGraph] only for empty / output-less clip graphs. */
internal fun seededClipGraph(graph: NodeGraph): NodeGraph =
    if (graph.nodes.isEmpty() || !graph.nodes.containsKey(graph.outputNodeId)) {
        demoClipGraph()
    } else {
        graph
    }

/** Resolves the AI target clip (selected video clip, else first video clip). */
internal fun resolveAiTargetClipId(holder: StudioStateHolder): String? {
    val clips =
        holder.timeline.demoState
            .activeComposition()
            .clips
    val selected = holder.selectedClipIdState.value?.let { clips[it] }
    if (selected != null && selected.payload !is AudioClipPayload) return selected.clipId
    return clips.values.firstOrNull { it.payload !is AudioClipPayload }?.clipId
}

internal fun launchMotionTracking(
    holder: StudioStateHolder,
    context: Context,
    targetClipId: String,
    mode: String,
) = launchMotionTrackingJob(holder, context, targetClipId, mode)

internal fun launchAutoCutout(
    holder: StudioStateHolder,
    context: Context,
    targetClipId: String,
    platformApi: PlatformApi?,
) = launchAutoCutoutJob(holder, context, targetClipId, platformApi)

@Composable
internal fun StudioSidePanel(
    modifier: Modifier,
    showDeckTabs: Boolean,
    compactFxTabs: Boolean = false,
    holder: StudioStateHolder,
    layoutMode: StudioLayoutMode,
    deviceProfile: DeviceCapabilityProfile?,
    renderGuard: DirtyRenderLock.Inspection?,
    exportStateFlow: StateFlow<ExportState>,
    minTouchTarget: Dp,
    activeClipProvider: () -> ScheduledClip?,
    rangeStartUs: Long,
    rangeEndUs: Long,
    rangeDurationUs: Long,
    originalSourcePathProvider: () -> String?,
    activeSourcePathProvider: () -> String?,
    overlaySourcePathProvider: () -> String?,
    overlayClipProvider: () -> TimelineClipUi?,
    effectiveNodeGraph: NodeGraph = holder.nodeGraph.nodeStudioGraphState.value ?: demoClipGraph(),
    // TASK-008C §4.1: defaulted permission plumbing (100% source-compatible).
    permissionGuideState: State<PermissionGuideState>? = null,
    permissionSnapshotState: State<PermissionSnapshot>? = null,
    onAllowPermission: (PermissionKind) -> Unit = {},
    onOpenAppSettings: () -> Unit = {},
    onDismissPermissionGuide: (PermissionKind, Boolean) -> Unit = { _, _ -> },
    onRequestPermission: (PermissionKind) -> Unit = {},
    beatDetectionScope: CoroutineScope? = null,
    platformApi: PlatformApi? = null,
    onExportWithFlush: ((ExportRequest) -> Unit)? = null,
    timingCardExpandedState: MutableState<Boolean>? = null,
    onGraphChanged: () -> Unit = {},
    reserveBottomNavInset: Boolean = true,
) {
    val timeline = holder.timeline
    val export = holder.export
    val isTier3 = deviceProfile?.tier == HardwareTier.TIER_3
    // Bidirectional tabIds mapping: MASK_TAB=6 and AUDIO_TAB=7 never alias TRACKPAD_TAB=4.
    val tabSpec = resolveSidePanelTabs(showDeckTabs)
    val (selectedTabIndex, effectiveTab) =
        resolveEffectiveSidePanelTabWithStage3d(
            requestedTabId = holder.sidePanelTabState.intValue,
            showDeckTabs = showDeckTabs,
            allowCompactDeckTabs = compactFxTabs || layoutMode == StudioLayoutMode.COMPACT_LANDSCAPE,
        )
    // Snapshot providers for export dispatch (installed here, flushed in ExportCoordinator).
    val snapshotContext = LocalContext.current
    SideEffect {
        export.snapshotContextProvider = { snapshotContext }
        export.snapshotProjectProvider = { holder.timeline.demoState }
    }
    // TASK-025 §3.3: single bottom-nav inset owner for the outer side-panel scroll viewport
    // (windowInsetsPadding auto-consumes navigationBars inside an ancestor StudioBottomSheet).
    val bottomNavInsetModifier =
        if (reserveBottomNavInset && WindowInsets.navigationBars.getBottom(LocalDensity.current) > 0) {
            Modifier.windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
        } else {
            Modifier
        }
    // TASK-032: unpinned side-panel surfaces keep a 48.dp touch floor.
    val touch48 = accessibilityTouchTarget(minTouchTarget)
    val compactTouch = compactFxTabs || layoutMode == StudioLayoutMode.COMPACT_LANDSCAPE
    Column(
        modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (layoutMode == StudioLayoutMode.COMPACT_LANDSCAPE) {
            // PHONE_LANDSCAPE: single intrinsic-width row of FX | 3D/GLSL | Mask.
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val compactStageLabel =
                    if (LocalDensity.current.fontScale >= 1.3f || maxWidth < 210.dp) "3D" else "3D/GLSL"
                val subsetTabIds = listOf(0, STAGE_3D_GLSL_TAB, MASK_TAB)
                val subsetTitles = listOf("FX", compactStageLabel, "Mask")
                val currentTab = holder.sidePanelTabState.intValue
                if (currentTab !in subsetTabIds && currentTab != CURVE_TAB) {
                    SideEffect { holder.sidePanelTabState.intValue = 0 }
                }
                ObsidianSegmentedBar(
                    items = subsetTitles,
                    selectedIndex = subsetTabIds.indexOf(currentTab),
                    onSelect = { idx -> holder.sidePanelTabState.intValue = subsetTabIds[idx] },
                    minTouchTarget = accessibilityTouchTarget(minTouchTarget),
                    modifier = Modifier.fillMaxWidth(),
                    equalWeight = false,
                    itemContentDescriptions = listOf(null, "3D / GLSL", null),
                )
            }
        } else if (compactFxTabs) {
            // INSPECTOR_FX BSP pane: one compact 3-tab bar (FX & Color | 3D / GLSL | Mask).
            val compactSpec = resolveCompactFxSidePanelTabs()
            val currentTab = holder.sidePanelTabState.intValue
            if (currentTab !in compactSpec.tabIds && currentTab != CURVE_TAB) {
                SideEffect { holder.sidePanelTabState.intValue = 0 }
            }
            ObsidianSegmentedBar(
                items = compactSpec.tabTitles,
                selectedIndex = compactSpec.tabIds.indexOf(if (currentTab in compactSpec.tabIds) currentTab else 0),
                onSelect = { idx -> holder.sidePanelTabState.intValue = compactSpec.tabIds[idx] },
                minTouchTarget = accessibilityTouchTarget(minTouchTarget),
                modifier = Modifier.fillMaxWidth(),
                equalWeight = true,
                itemContentDescriptions = listOf("FX & Color", "3D / GLSL", "Mask"),
            )
        } else {
            // TASK-032: equal-weight tab rows keep every deck tab label visible; at narrow
            // side-panel widths > 4 tabs are chunked to 4 so no tab compresses below 48.dp.
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val chunkThreshold = if (maxWidth < 264.dp) 4 else 5
                val titles = tabSpec.tabTitles
                val tabRows = if (titles.size > chunkThreshold) titles.chunked(4) else listOf(titles)
                tabRows.forEachIndexed { rowIndex, rowTitles ->
                    val rowStart = rowIndex * 4
                    ObsidianSegmentedBar(
                        items = rowTitles,
                        selectedIndex =
                            if (selectedTabIndex in rowStart until rowStart + rowTitles.size) {
                                selectedTabIndex - rowStart
                            } else {
                                -1
                            },
                        onSelect = { idx -> holder.sidePanelTabState.intValue = tabSpec.tabIds[rowStart + idx] },
                        minTouchTarget = accessibilityTouchTarget(minTouchTarget),
                        modifier = Modifier.fillMaxWidth(),
                        equalWeight = true,
                    )
                }
            }
        }
        if (usesOuterSidePanelScroll(effectiveTab)) {
            Column(
                Modifier.weight(1f).then(bottomNavInsetModifier).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (effectiveTab) {
                    0 -> {
                        InspectorFxRootPanel(
                            holder = holder,
                            effectiveNodeGraph = effectiveNodeGraph,
                            activeClipProvider = activeClipProvider,
                            layoutMode = layoutMode,
                            minTouchTarget = minTouchTarget,
                            showHeader = false,
                            selectedTab = holder.inspectorHalfSheetTabState.intValue,
                            onTabSelected = { holder.inspectorHalfSheetTabState.intValue = it },
                            isPinned = holder.isInspectorPinnedState.value,
                            onPinToggle = {
                                if (holder.isInspectorPinnedState.value) {
                                    holder.isInspectorPinnedState.value = false
                                    holder.bspController.focusOrSwapWorkspacePane(WorkspacePaneType.TIMELINE)
                                    holder.showInspectorHalfSheetState.value = true
                                } else {
                                    holder.isInspectorPinnedState.value = true
                                    holder.showInspectorHalfSheetState.value = false
                                    holder.bspController.focusOrSwapWorkspacePane(WorkspacePaneType.INSPECTOR_FX)
                                }
                            },
                            isTier3 = isTier3,
                            beatDetectionScope = beatDetectionScope,
                            platformApi = platformApi,
                            onAddEffectClick = { holder.showAddFxSheetState.value = true },
                            onGraphChanged = onGraphChanged,
                            // Outer scroll owns both scrolling and the single bottom-nav inset.
                            enableScroll = false,
                            reserveBottomNavInset = false,
                        )
                        ColorLookRow(
                            activeLook = detectActiveColorLookPreset(effectiveNodeGraph),
                            onSelect = { spec ->
                                val clipId =
                                    resolveFxTargetClipId(
                                        holder.timeline.demoState,
                                        holder.selectedClipIdState.value,
                                        activeClipProvider(),
                                    )
                                holder.commitClipNodeGraph(
                                    clipId = clipId,
                                    baseGraph = effectiveNodeGraph,
                                    label = "color look: ${spec.label}",
                                ) { base -> applyColorLook(base, spec) }
                            },
                            onUndo = { holder.timeline.undo() },
                            minTouchTarget = if (compactTouch) minTouchTarget else touch48,
                        )
                        FxTabExtras(
                            holder = holder,
                            effectiveNodeGraph = effectiveNodeGraph,
                            activeClipProvider = activeClipProvider,
                            layoutMode = layoutMode,
                            minTouchTarget = minTouchTarget,
                            beatDetectionScope = beatDetectionScope,
                            platformApi = platformApi,
                            timingCardExpandedState = timingCardExpandedState,
                        )
                    }

                    AUDIO_TAB -> {
                        AudioTabContent(
                            holder = holder,
                            minTouchTarget = minTouchTarget,
                            activeClipProvider = activeClipProvider,
                            beatDetectionScope = beatDetectionScope,
                        )
                    }

                    1 -> {
                        MediaTabContent(
                            holder = holder,
                            activeClipProvider = activeClipProvider,
                            beatDetectionScope = beatDetectionScope,
                        )
                    }

                    2 -> {
                        ExportTabContent(
                            holder = holder,
                            minTouchTarget = if (compactFxTabs) minTouchTarget else touch48,
                            exportStateFlow = exportStateFlow,
                            rangeStartUs = rangeStartUs,
                            rangeEndUs = rangeEndUs,
                            rangeDurationUs = rangeDurationUs,
                            originalSourcePathProvider = originalSourcePathProvider,
                            activeSourcePathProvider = activeSourcePathProvider,
                            overlaySourcePathProvider = overlaySourcePathProvider,
                            overlayClipProvider = overlayClipProvider,
                            onExportWithFlush = onExportWithFlush,
                        )
                    }

                    3 -> {
                        DeviceTabContent(
                            holder = holder,
                            deviceProfile = deviceProfile,
                            renderGuard = renderGuard,
                            permissionSnapshotState = permissionSnapshotState,
                        )
                    }
                }
            }
        } else {
            // 3D / GLSL, Curve, Mask: non-scrollable, weight(1f); never inside a modal bottom sheet.
            when (effectiveTab) {
                STAGE_3D_GLSL_TAB -> {
                    Stage3dParticlesGlslSection(
                        holder = holder,
                        effectiveNodeGraph = effectiveNodeGraph,
                        layoutMode = layoutMode,
                        isTier3 = isTier3,
                        activeClipProvider = activeClipProvider,
                        modifier = Modifier.weight(1f),
                    )
                }

                CURVE_TAB -> {
                    StudioCurveEditorHost(
                        modifier = Modifier.weight(1f),
                        holder = holder,
                        effectiveNodeGraph = effectiveNodeGraph,
                        activeClipProvider = activeClipProvider,
                        reserveBottomNavInset = reserveBottomNavInset,
                    )
                }

                MASK_TAB -> {
                    MaskInspectorHost(
                        modifier = Modifier.weight(1f),
                        holder = holder,
                        effectiveNodeGraph = effectiveNodeGraph,
                        activeClipProvider = activeClipProvider,
                        layoutMode = layoutMode,
                    )
                }

                else -> {}
            }
        }
    }
}

/** Applies an audio preset and logs only after a clip graph commit succeeds. */
internal fun applyAudioPreset(
    holder: StudioStateHolder,
    fxClipId: String?,
    presetId: String,
) {
    val targetId = fxClipId ?: return
    val liveClip =
        holder.timeline.demoState
            .activeComposition()
            .clips[targetId] ?: return
    val freshBase = seededClipGraph(liveClip.nodeGraph)
    holder.commitClipNodeGraph(
        clipId = targetId,
        baseGraph = freshBase,
        label = "audio preset $presetId",
    ) { base ->
        AudioReactivePresets.applyPreset(base, presetId)
    }
    if (holder.timeline.demoState
            .activeComposition()
            .clips
            .containsKey(targetId)
    ) {
        runCatching {
            Log.i("KinetixWorkflow", "event=audio_preset name=$presetId")
        }
    }
}

/** TASK-012C Color Look presets (bound to verified kinetix.color-suite / kinetix.glow schemas). */
internal data class ColorLookSpec(
    val label: String,
    val exposure: Float,
    val contrast: Float,
    val saturation: Float,
    val temperature: Float,
    val tint: Float,
    val halation: Boolean = false,
)

private val COLOR_LOOK_SPECS =
    listOf(
        ColorLookSpec("Cine Dusk", -0.15f, 1.18f, 0.92f, -0.22f, 0.08f),
        ColorLookSpec("Halation", 0.05f, 1.12f, 1.06f, 0.24f, 0.04f, halation = true),
        ColorLookSpec("Arctic", 0.12f, 1.15f, 0.82f, -0.45f, -0.06f),
        ColorLookSpec("Noir 35", -0.10f, 1.45f, 0f, 0f, 0f),
    )

internal fun applyColorLook(
    base: NodeGraph,
    spec: ColorLookSpec,
): NodeGraph {
    var graph =
        AudioReactivePresets.upsertOperator(
            graph = base,
            schemaId = "kinetix.color-suite",
            modeId = "cdl",
            nodeId = "color_look_suite",
            params =
                mapOf(
                    "exposure" to ParamChannel.constant(spec.exposure),
                    "contrast" to ParamChannel.constant(spec.contrast),
                    "saturation" to ParamChannel.constant(spec.saturation),
                    "temperature" to ParamChannel.constant(spec.temperature),
                    "tint" to ParamChannel.constant(spec.tint),
                ),
        )
    if (spec.halation) {
        graph =
            AudioReactivePresets.upsertOperator(
                graph = graph,
                schemaId = "kinetix.glow",
                modeId = "film_halation",
                nodeId = "color_look_halation",
                params =
                    mapOf(
                        "threshold" to ParamChannel.constant(0.72f),
                        "intensity" to ParamChannel.constant(1.35f),
                        "radius" to ParamChannel.constant(0.06f),
                    ),
            )
    }
    return graph
}

/**
 * Matches the existing color-suite node parameters (and film-halation glow) within
 * 0.02f epsilon so the Color Look ring and the Viewport HUD badge agree.
 */
internal fun detectActiveColorLookPreset(graph: NodeGraph?): String? {
    if (graph == null) return null
    val nodes = graph.nodes.values
    val suite = nodes.firstOrNull { it.schemaId == "kinetix.color-suite" } ?: return null

    fun param(key: String): Float? = suite.params[key]?.value
    val exposure = param("exposure") ?: return null
    val contrast = param("contrast") ?: return null
    val saturation = param("saturation") ?: return null
    val temperature = param("temperature") ?: return null
    val tint = param("tint") ?: return null
    val halation = nodes.any { it.schemaId == "kinetix.glow" && it.modeId == "film_halation" }
    val eps = 0.02f
    return COLOR_LOOK_SPECS
        .firstOrNull { spec ->
            spec.halation == halation &&
                kotlin.math.abs(exposure - spec.exposure) <= eps &&
                kotlin.math.abs(contrast - spec.contrast) <= eps &&
                kotlin.math.abs(saturation - spec.saturation) <= eps &&
                kotlin.math.abs(temperature - spec.temperature) <= eps &&
                kotlin.math.abs(tint - spec.tint) <= eps
        }?.label
}

@Composable
internal fun ColorLookRow(
    activeLook: String?,
    onSelect: (ColorLookSpec) -> Unit,
    onUndo: () -> Unit,
    minTouchTarget: Dp = 0.dp,
) {
    val colors = LocalKinetixColors.current
    val cardShape = RoundedCornerShape(StudioShapeTokens.radiusSm)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "Color Look",
            color = colors.inkSecondary,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
        )
        val rowHeight =
            if (LocalLargeTouchTargets.current) {
                minTouchTarget.coerceAtLeast(48.dp)
            } else {
                minTouchTarget.coerceAtLeast(32.dp)
            }
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(COLOR_LOOK_SPECS, key = { it.label }) { spec ->
                val selected = spec.label == activeLook
                Box(
                    modifier =
                        Modifier
                            .widthIn(min = 64.dp)
                            .let { if (rowHeight > 0.dp) it.defaultMinSize(minHeight = rowHeight) else it }
                            .clip(cardShape)
                            .background(if (selected) colors.accentSoft else colors.surfaceControl)
                            .semantics {
                                contentDescription = "Color look: ${spec.label}"
                                this.selected = selected
                                stateDescription = if (selected) "Selected" else "Not selected"
                            }.clickable(role = Role.Button) { onSelect(spec) }
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = spec.label,
                        color = if (selected) colors.accentPrimary else colors.inkPrimary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                    )
                }
            }
            item {
                Box(
                    modifier =
                        Modifier
                            .widthIn(min = 64.dp)
                            .let { if (rowHeight > 0.dp) it.defaultMinSize(minHeight = rowHeight) else it }
                            .clip(cardShape)
                            .background(colors.surfaceControl)
                            .clickable(role = Role.Button) { onUndo() }
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Undo",
                        color = colors.inkSecondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
