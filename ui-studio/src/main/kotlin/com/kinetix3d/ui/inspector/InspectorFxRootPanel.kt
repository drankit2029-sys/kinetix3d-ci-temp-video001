/*
 * Kinetix3D Studio — :ui-studio
 * Unified Inspector & FX root panel: compact 4-pill switcher
 * (FX Stack | Transform | Color / Mask | 3D / GLSL), single-owner header
 * contract (showHeader), locked-track banner and the Node Studio inspector rail
 * with its track-lock guards and real color-picker trigger.
 */

package com.kinetix3d.ui.inspector

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.media.ScheduledClip
import com.kinetix3d.model.Color4f
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeGraphTopologyHelper
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.StudioClipboardHelper
import com.kinetix3d.model.TextClipPayload
import com.kinetix3d.platform.api.PlatformApi
import com.kinetix3d.ui.ClipFxStackPanel
import com.kinetix3d.ui.ColorLookRow
import com.kinetix3d.ui.ObsidianColorPickerSheet
import com.kinetix3d.ui.OmniTrackpadDeckHost
import com.kinetix3d.ui.OperatorInspectorPanel
import com.kinetix3d.ui.StudioLayoutMode
import com.kinetix3d.ui.TextInspectorPanel
import com.kinetix3d.ui.applyColorLook
import com.kinetix3d.ui.clipLocalTimeUsFor
import com.kinetix3d.ui.detectActiveColorLookPreset
import com.kinetix3d.ui.resolveFxTargetClipId
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioShapeTokens
import kotlinx.coroutines.CoroutineScope

/** Unique content testTags for the 4 inspector pills, in switcher order. */
internal val InspectorPillContentTags =
    listOf(
        "inspector_pill_fx_stack_content",
        "inspector_pill_transform_content",
        "inspector_pill_color_mask_content",
        "inspector_pill_3d_glsl_content",
    )

/**
 * Unified Inspector & FX root panel.
 *
 * [showHeader] must be `true` only for standalone previews/tests where no
 * BspPaneHeader exists; docked panes and the Portrait half-sheet own the single
 * header row and pass `false` (zero stacked/duplicate header semantics).
 */
@Composable
internal fun InspectorFxRootPanel(
    holder: StudioStateHolder,
    effectiveNodeGraph: NodeGraph,
    activeClipProvider: () -> ScheduledClip?,
    layoutMode: StudioLayoutMode,
    minTouchTarget: Dp,
    modifier: Modifier = Modifier,
    showHeader: Boolean = true,
    selectedTab: Int = 0,
    onTabSelected: (Int) -> Unit = {},
    isPinned: Boolean = false,
    onPinToggle: () -> Unit = {},
    isTier3: Boolean = false,
    beatDetectionScope: CoroutineScope? = null,
    platformApi: PlatformApi? = null,
    onAddEffectClick: () -> Unit = { holder.showOperatorSearchState.value = true },
    onGraphChanged: () -> Unit = {},
    onTextInputOrModalActiveChange: (Boolean) -> Unit = {},
    reserveBottomNavInset: Boolean = true,
    enableScroll: Boolean = true,
) {
    // TASK-025 §3.3: when the outer StudioSidePanelHost scrolls, only non-scrolling tabs survive
    // (0 = FX stack, 2 = color/mask already hosts MaskInspectorHost with enableScroll = false).
    val safeTab =
        selectedTab.coerceIn(0, InspectorPillContentTags.lastIndex).let {
            if (!enableScroll && it !in setOf(0, 2)) 0 else it
        }
    val targetClipId =
        resolveFxTargetClipId(holder.timeline.demoState, holder.selectedClipIdState.value, activeClipProvider())
    val isLocked = targetClipId?.let { holder.timeline.isClipOnLockedTrack(it) } == true
    val density = LocalDensity.current
    val bottomInset =
        if (enableScroll && reserveBottomNavInset && WindowInsets.navigationBars.getBottom(density) > 0) {
            Modifier.windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
        } else {
            Modifier
        }
    Column(modifier = if (enableScroll) modifier.fillMaxSize() else modifier) {
        if (showHeader) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                InspectorPillStrip(
                    selectedTab = safeTab,
                    onTabSelected = onTabSelected,
                    modifier = Modifier.weight(1f),
                )
                InspectorPinToggle(isPinned = isPinned, onPinToggle = onPinToggle)
            }
        }
        if (isLocked) {
            InspectorLockedTrackBanner(modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
        }
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .then(if (enableScroll) Modifier.weight(1f) else Modifier)
                    .testTag(InspectorPillContentTags[safeTab])
                    .padding(bottom = 16.dp)
                    .then(bottomInset),
        ) {
            when (safeTab) {
                0 -> {
                    FxStackPillContent(
                        holder,
                        effectiveNodeGraph,
                        activeClipProvider,
                        onAddEffectClick,
                        onGraphChanged,
                        onTextInputOrModalActiveChange,
                        enableScroll = enableScroll,
                    )
                }

                1 -> {
                    OmniTrackpadDeckHost(
                        if (enableScroll) Modifier.fillMaxSize() else Modifier.fillMaxWidth(),
                        holder,
                        effectiveNodeGraph,
                        activeClipProvider,
                        layoutMode,
                    )
                }

                2 -> {
                    ColorMaskPillContent(
                        holder,
                        effectiveNodeGraph,
                        activeClipProvider,
                        layoutMode,
                        enableScroll = enableScroll,
                    )
                }

                else -> {
                    Stage3dParticlesGlslSection(
                        holder = holder,
                        effectiveNodeGraph = effectiveNodeGraph,
                        layoutMode = layoutMode,
                        isTier3 = isTier3,
                        activeClipProvider = activeClipProvider,
                        modifier = if (enableScroll) Modifier.fillMaxSize() else Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/** Compact inline 4-pill switcher: 28–32.dp chips inside >= 44.dp targets. */
@Composable
internal fun InspectorPillStrip(
    selectedTab: Int,
    onTabSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()).testTag("inspector_pill_strip"),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        InspectorPillLabels.forEachIndexed { index, label ->
            val selected = index == selectedTab
            Box(
                modifier =
                    Modifier
                        .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                        .clickable(role = Role.Tab) { onTabSelected(index) }
                        .semantics { contentDescription = label }
                        .testTag("inspector_pill_tab_$index"),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier =
                        Modifier
                            .heightIn(min = 28.dp)
                            .clip(RoundedCornerShape(StudioShapeTokens.radiusPill))
                            .background(if (selected) colors.accentSoft else colors.surfaceControl)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        color = if (selected) colors.accentPrimary else colors.inkSecondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** >= 44.dp pin/unpin toggle pinned at the trailing end outside the pill strip. */
@Composable
internal fun InspectorPinToggle(
    isPinned: Boolean,
    onPinToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    Box(
        modifier =
            modifier
                .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                .clickable(role = Role.Button, onClick = onPinToggle)
                .semantics {
                    contentDescription = if (isPinned) "Unpin Inspector" else "Pin Inspector"
                    selected = isPinned
                }.testTag("inspector_pin_button"),
        contentAlignment = Alignment.Center,
    ) {
        val tint = if (isPinned) colors.accentPrimary else colors.inkSecondary
        Canvas(Modifier.size(18.dp)) {
            val w = size.width
            val h = size.height
            drawCircle(color = tint, radius = w * 0.22f, center = Offset(w / 2f, h * 0.3f))
            drawLine(tint, Offset(w / 2f, h * 0.45f), Offset(w / 2f, h * 0.92f), strokeWidth = w * 0.12f)
        }
    }
}

@Composable
private fun FxStackPillContent(
    holder: StudioStateHolder,
    effectiveNodeGraph: NodeGraph,
    activeClipProvider: () -> ScheduledClip?,
    onAddEffectClick: () -> Unit,
    onGraphChanged: () -> Unit,
    onTextInputOrModalActiveChange: (Boolean) -> Unit,
    enableScroll: Boolean = true,
) {
    val targetClipId =
        resolveFxTargetClipId(holder.timeline.demoState, holder.selectedClipIdState.value, activeClipProvider())
    val textSource =
        targetClipId
            ?.let {
                holder.timeline.demoState
                    .activeComposition()
                    .clips[it]
            }?.let { (it.payload as? TextClipPayload)?.textSource }
    Column(
        modifier =
            if (enableScroll) {
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            } else {
                Modifier.fillMaxWidth()
            },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ClipFxStackPanel(
            holder = holder,
            effectiveNodeGraph = effectiveNodeGraph,
            activeClipProvider = activeClipProvider,
            textInspectorMounted = textSource != null,
            onAddEffectClick = onAddEffectClick,
        )
        if (textSource != null && targetClipId != null) {
            TextInspectorPanel(holder, targetClipId, textSource)
        }
        val inspectedNodeId = holder.nodeGraph.selectedNodeStudioIdState.value
        val inspectedNode = inspectedNodeId?.let { effectiveNodeGraph.nodes[it] }
        if (inspectedNode != null) {
            NodeInspectorPanelFor(
                inspectedNode = inspectedNode,
                holder = holder,
                effectiveNodeGraph = effectiveNodeGraph,
                activeClipProvider = activeClipProvider,
                onGraphChanged = onGraphChanged,
                onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
            )
        }
    }
}

@Composable
private fun ColorMaskPillContent(
    holder: StudioStateHolder,
    effectiveNodeGraph: NodeGraph,
    activeClipProvider: () -> ScheduledClip?,
    layoutMode: StudioLayoutMode,
    enableScroll: Boolean = true,
) {
    val targetClipId =
        resolveFxTargetClipId(holder.timeline.demoState, holder.selectedClipIdState.value, activeClipProvider())
    val isLocked = targetClipId?.let { holder.timeline.isClipOnLockedTrack(it) } == true
    val lockedAttempt: () -> Unit = { holder.postStatusBanner("Unlock track to edit") }
    val suiteNode = effectiveNodeGraph.nodes.values.firstOrNull { it.schemaId == "kinetix.color-suite" }

    fun readChannel(key: String): Float? = suiteNode?.params?.get(key)?.value
    val wheels =
        listOf(ColorWheelDefaults.lift, ColorWheelDefaults.gamma, ColorWheelDefaults.gain).map { base ->
            base.copy(
                value =
                    ColorWheelRgb(
                        r = readChannel(base.key) ?: base.default.r,
                        g = readChannel("${base.key}.y") ?: base.default.g,
                        b = readChannel("${base.key}.z") ?: base.default.b,
                    ),
            )
        }
    Column(
        modifier =
            if (enableScroll) {
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            } else {
                Modifier.fillMaxWidth()
            },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ColorLookRow(
            activeLook = detectActiveColorLookPreset(effectiveNodeGraph),
            onSelect = { spec ->
                if (isLocked) {
                    lockedAttempt()
                } else {
                    holder.commitClipNodeGraph(targetClipId, effectiveNodeGraph, "color look: ${spec.label}") { base ->
                        applyColorLook(base, spec)
                    }
                }
            },
            onUndo = { holder.timeline.undo() },
        )
        ColorWheelsSection(
            nodeId = suiteNode?.nodeId ?: "color-suite-pill2",
            wheels = wheels,
            isLocked = isLocked,
            onCancel = {
                holder.nodeGraph.transientMutationManager.clearTarget(suiteNode?.nodeId ?: "color-suite-pill2")
                holder.renderViewState.value?.setTransientOverrides(
                    holder.nodeGraph.transientMutationManager.snapshot(),
                )
            },
            onCommit = { wheelKey, value ->
                holder.commitClipNodeGraph(targetClipId, effectiveNodeGraph, "color wheel $wheelKey") { base ->
                    upsertColorWheel(base, wheelKey, value, registry = holder.nodeGraph.pluginRegistry)
                }
            },
            onLockedAttempt = lockedAttempt,
        )
        MaskInspectorDeckHostContent(holder, effectiveNodeGraph, activeClipProvider, layoutMode)
    }
}

@Composable
private fun MaskInspectorDeckHostContent(
    holder: StudioStateHolder,
    effectiveNodeGraph: NodeGraph,
    activeClipProvider: () -> ScheduledClip?,
    layoutMode: StudioLayoutMode,
) {
    com.kinetix3d.ui.MaskInspectorHost(
        modifier = Modifier.fillMaxWidth(),
        holder = holder,
        effectiveNodeGraph = effectiveNodeGraph,
        activeClipProvider = activeClipProvider,
        layoutMode = layoutMode,
        enableScroll = false,
    )
}

/**
 * Node Studio inspector rail. Every mutator is track-lock guarded (zero
 * transient graph mutation on a locked clip) and keyframes use clip-local time.
 */
@Composable
internal fun NodeInspectorPanelFor(
    inspectedNode: GraphNode,
    holder: StudioStateHolder,
    effectiveNodeGraph: NodeGraph,
    activeClipProvider: () -> ScheduledClip?,
    onGraphChanged: () -> Unit,
    onTextInputOrModalActiveChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val targetClipId =
        resolveFxTargetClipId(holder.timeline.demoState, holder.selectedClipIdState.value, activeClipProvider())
    val isLocked = targetClipId?.let { holder.timeline.isClipOnLockedTrack(it) } == true
    var pickerInitial by remember(targetClipId, inspectedNode.nodeId) { mutableStateOf<Color4f?>(null) }
    var pickerPreview by remember(targetClipId, inspectedNode.nodeId) { mutableStateOf<((Color4f) -> Unit)?>(null) }
    var pickerCommit by remember(targetClipId, inspectedNode.nodeId) { mutableStateOf<((Color4f) -> Unit)?>(null) }
    val guarded: (() -> Unit) -> Unit = { block ->
        if (isLocked) {
            holder.postStatusBanner("Unlock track to edit")
        } else {
            block()
            onGraphChanged()
        }
    }
    Box(modifier = modifier.fillMaxWidth()) {
        OperatorInspectorPanel(
            node = inspectedNode,
            playheadUsProvider = { clipLocalTimeUsFor(holder, targetClipId.orEmpty()) },
            pluginRegistry = holder.nodeGraph.pluginRegistry,
            onCancelPreviewOverrides = {
                holder.nodeGraph.transientMutationManager.clearTarget(inspectedNode.nodeId)
                holder.renderViewState.value?.setTransientOverrides(
                    holder.nodeGraph.transientMutationManager.snapshot(),
                )
            },
            onSelectNode = { holder.nodeGraph.selectedNodeStudioIdState.value = it },
            onToggleBypass = { id ->
                if (isLocked) {
                    holder.postStatusBanner("Unlock track to edit")
                } else {
                    val before = holder.nodeGraph.nodeStudioGraphState.value
                    holder.nodeGraph.toggleBypass(effectiveNodeGraph, id)
                    val after = holder.nodeGraph.nodeStudioGraphState.value
                    if (after !== before && after != before) onGraphChanged()
                }
            },
            onDeleteNode = { id ->
                guarded {
                    holder.nodeGraph.deleteNodeRewiring(effectiveNodeGraph, id)
                    holder.resyncSelectionAndTransientState(holder.nodeGraph.nodeStudioGraphState.value)
                }
            },
            onMoveNode = { id, delta -> guarded { holder.nodeGraph.reorderEffect(effectiveNodeGraph, id, delta) } },
            onCopyFx = {
                val sourceId =
                    resolveFxTargetClipId(
                        holder.timeline.demoState,
                        holder.selectedClipIdState.value,
                        activeClipProvider(),
                    )
                if (sourceId != null) {
                    StudioClipboardHelper.copyFxFromClip(holder.timeline.demoState, sourceId)?.let { copied ->
                        holder.copiedFxStackState.value = copied
                        holder.postStatusBanner("Copied ${copied.summary}")
                    }
                }
            },
            onResetParams = { id ->
                guarded {
                    holder.nodeGraph.resetNodeParams(effectiveNodeGraph, id)
                    holder.renderViewState.value?.setTransientOverrides(
                        holder.nodeGraph.transientMutationManager.snapshot(),
                    )
                }
            },
            onModeChanged = {
                id,
                modeId,
                ->
                guarded { holder.nodeGraph.updateNodeMode(effectiveNodeGraph, id, modeId) }
            },
            onOpenGlslEditor = { holder.nodeGraph.showGlslEditorState.value = true },
            onSplineAction = {
                holder.viewportOverlayModeState.value = com.kinetix3d.ui.ViewportOverlayMode.POLYGON_PEN
            },
            onPreviewOverrides = { overrides ->
                holder.nodeGraph.transientMutationManager.setBatch(overrides)
                holder.renderViewState.value?.setTransientOverrides(
                    holder.nodeGraph.transientMutationManager.snapshot(),
                )
            },
            onCommitChannels = { nodeId, channels ->
                guarded {
                    holder.nodeGraph.updateNodeParamsPreservingAutomation(
                        effectiveNodeGraph,
                        nodeId,
                        channels,
                        playheadUs = clipLocalTimeUsFor(holder, targetClipId.orEmpty()),
                    )
                }
                holder.nodeGraph.transientMutationManager.clearAll()
                holder.renderViewState.value?.setTransientOverrides(com.kinetix3d.model.TransientOverrideMap.EMPTY)
            },
            onToggleKeyframe = { nodeId, key, value ->
                guarded {
                    holder.nodeGraph.toggleKeyframe(
                        effectiveNodeGraph,
                        nodeId,
                        key,
                        clipLocalTimeUsFor(holder, targetClipId.orEmpty()),
                        value,
                    )
                }
            },
            onColorPickRequest = { initial, onPreview, onCommit ->
                if (isLocked) {
                    holder.postStatusBanner("Unlock track to edit")
                } else {
                    pickerInitial = initial
                    pickerPreview = onPreview
                    pickerCommit = onCommit
                }
            },
            onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
        )
        val initial = pickerInitial
        if (initial != null) {
            ObsidianColorPickerSheet(
                visible = true,
                initialColor = initial,
                onDismiss = {
                    pickerInitial = null
                    pickerPreview = null
                    pickerCommit = null
                    holder.nodeGraph.transientMutationManager.clearTarget(inspectedNode.nodeId)
                    holder.renderViewState.value?.setTransientOverrides(
                        holder.nodeGraph.transientMutationManager.snapshot(),
                    )
                },
                onApply = { color ->
                    pickerCommit?.invoke(color)
                    pickerInitial = null
                    pickerPreview = null
                    pickerCommit = null
                },
                onPreview = { color -> pickerPreview?.invoke(color) },
                onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
            )
        }
    }
}
