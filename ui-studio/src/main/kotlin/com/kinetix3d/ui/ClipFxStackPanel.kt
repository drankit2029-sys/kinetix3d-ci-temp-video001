/*
 * Kinetix3D Studio — :ui-studio
 * Unified non-destructive Clip FX Stack: Before/After A/B toggle, Add Effect /
 * Text / Copy FX / Paste FX actions, and expandable schema-driven inspector
 * cards. Every mutation commits lazily in exactly 1 Undo step through
 * TimelineEditCoordinator.updateClipNodeGraph.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kinetix3d.media.ScheduledClip
import com.kinetix3d.model.AudioClipPayload
import com.kinetix3d.model.BlendMode
import com.kinetix3d.model.Color4f
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeGraphTopologyHelper
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.StudioClipboardHelper
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.render.BlendModeMapper
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.StudioCollapsibleSection
import com.kinetix3d.ui.theme.StudioDensityTokens
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioSurfaceClickable
import com.kinetix3d.ui.theme.studioTouchTarget
import kotlinx.coroutines.delay

/**
 * TASK-025 §3.3: start padding aligning the "FX Stack (N)" header with InspectorFxRootPanel's
 * 6.dp header row. Kept as a constant so the unit test can assert the retained value.
 */
internal val ClipFxStackTitleStartPadding = 6.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun fxIconTarget(): Dp = studioTouchTarget(32.dp)

@Composable
private fun fxChipTarget(): Dp = studioTouchTarget(36.dp)

@Composable
fun ClipFxStackPanel(
    holder: StudioStateHolder,
    effectiveNodeGraph: NodeGraph,
    activeClipProvider: () -> ScheduledClip?,
    modifier: Modifier = Modifier,
    textInspectorMounted: Boolean = false,
    onAddEffectClick: () -> Unit = { holder.showOperatorSearchState.value = true },
) {
    val colors = LocalKinetixColors.current
    val fontScale = LocalDensity.current.fontScale
    val registry = holder.nodeGraph.pluginRegistry
    val chain = remember(effectiveNodeGraph) { NodeGraphTopologyHelper.orderedEffectChain(effectiveNodeGraph) }
    val selectedClipId = holder.selectedClipIdState.value
    var pickerInitial by remember(selectedClipId) { mutableStateOf<Color4f?>(null) }
    var pickerPreview by remember(selectedClipId) { mutableStateOf<((Color4f) -> Unit)?>(null) }
    var pickerCommit by remember(selectedClipId) { mutableStateOf<((Color4f) -> Unit)?>(null) }
    var moreMenuNodeId by remember(selectedClipId) { mutableStateOf<String?>(null) }

    fun targetClipId(): String? =
        resolveFxTargetClipId(
            holder.timeline.demoState,
            holder.selectedClipIdState.value,
            activeClipProvider(),
        )

    val isLocked = targetClipId()?.let { holder.timeline.isClipOnLockedTrack(it) } == true
    var fxActionFeedback by remember(selectedClipId) { mutableStateOf<String?>(null) }
    var feedbackNonce by remember { mutableIntStateOf(0) }
    LaunchedEffect(fxActionFeedback, feedbackNonce) {
        if (fxActionFeedback != null) {
            delay(2_000L)
            fxActionFeedback = null
        }
    }
    DisposableEffect(Unit) {
        onDispose { fxActionFeedback = null }
    }

    fun guardedMutation(block: () -> Unit) {
        if (isLocked) {
            holder.postStatusBanner("Unlock track to edit")
        } else {
            block()
        }
    }

    fun persistUpdatedGraph(status: String = "FX updated") {
        val updated = holder.nodeGraph.nodeStudioGraphState.value ?: effectiveNodeGraph
        targetClipId()?.let { clipId ->
            holder.timeline.updateClipNodeGraph(clipId, updated, status)
        }
    }

    fun clearTransient() {
        holder.nodeGraph.transientMutationManager.clearAll()
        holder.renderViewState.value?.setTransientOverrides(TransientOverrideMap.EMPTY)
    }

    fun copyFx() {
        val sourceId = targetClipId()
        if (sourceId != null) {
            val copied = StudioClipboardHelper.copyFxFromClip(holder.timeline.demoState, sourceId)
            holder.copiedFxStackState.value = copied
            if (copied != null) {
                holder.postStatusBanner("Copied ${copied.summary}")
                fxActionFeedback = "Copied ${copied.summary}"
                feedbackNonce++
            }
        }
    }

    fun pasteFx() {
        if (isLocked) {
            holder.postStatusBanner("Unlock track to edit")
            return
        }
        val targetId = targetClipId()
        val copied = holder.copiedFxStackState.value
        if (copied == null) {
            holder.postStatusBanner("Nothing to paste")
            return
        }
        if (targetId == null) {
            holder.postStatusBanner("Select a clip first")
            return
        }
        if (targetId != null && copied != null) {
            if (holder.timeline.pasteFxToClip(targetId, copied)) {
                val clip =
                    holder.timeline.demoState
                        .activeComposition()
                        .clips[targetId]
                if (clip != null) {
                    syncNodeGraphFromClip(holder.nodeGraph, clip.nodeGraph)
                }
                holder.postStatusBanner("Pasted FX")
                fxActionFeedback = "Pasted FX"
                feedbackNonce++
            }
        }
    }

    val splitEnabled = holder.viewportOverlayModeState.value == ViewportOverlayMode.VIEWER_SPLIT
    val selectedNodeId = holder.nodeGraph.selectedNodeStudioIdState.value

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .semantics { if (isLocked) stateDescription = "Locked" },
        verticalArrangement = Arrangement.spacedBy(StudioDensityTokens.sectionGap),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "FX Stack (${chain.size})",
                color = colors.inkPrimary,
                style = MaterialTheme.typography.titleSmall,
                maxLines = if (fontScale >= 1.5f) 2 else 1,
                softWrap = fontScale >= 1.5f,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(start = ClipFxStackTitleStartPadding)
                        .semantics { heading() },
            )
            ObsidianIconButton(
                icon = StudioIcons.SplitCompare,
                contentDescription = if (splitEnabled) "Before" else "After",
                onClick = {
                    holder.viewportOverlayModeState.value =
                        if (splitEnabled) ViewportOverlayMode.NONE else ViewportOverlayMode.VIEWER_SPLIT
                },
                minTouchTarget = fxIconTarget(),
                tint = if (splitEnabled) colors.accentPrimary else colors.inkSecondary,
            )
        }
        // TASK-012D §3.2: single compact FX toolbar row (was two stacked 44.dp rows).
        // TASK-052 §4.1: the row only becomes a wrapping FlowRow at >= 1.5x font scale.
        val addEffectButton: @Composable (Modifier) -> Unit = { buttonModifier ->
            Box(
                modifier =
                    buttonModifier
                        .heightIn(min = fxChipTarget())
                        .studioSurfaceClickable(
                            shape = RoundedCornerShape(StudioShapeTokens.radiusSm),
                            containerColor = colors.accentPrimary,
                            minTouchH = fxChipTarget(),
                            role = Role.Button,
                            innerH = 10.dp,
                        ) {
                            if (isLocked) holder.postStatusBanner("Unlock track to edit") else onAddEffectClick()
                        }.alpha(if (isLocked) 0.38f else 1f)
                        .semantics { contentDescription = "+ Add Effect" },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "+ Add Effect",
                    color = colors.onAccent,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = if (fontScale >= 1.5f) 2 else 1,
                    softWrap = fontScale >= 1.5f,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val trailingActions: @Composable () -> Unit = {
            FxTextAction(
                label = "+ Text",
                onClick = {
                    TextClipFactory.appendTextClip(holder, holder.playheadUsState.longValue)
                },
            )
            ObsidianIconButton(
                icon = StudioIcons.Copy,
                contentDescription = "Copy FX",
                onClick = { copyFx() },
                minTouchTarget = fxIconTarget(),
            )
            ObsidianIconButton(
                icon = StudioIcons.Paste,
                contentDescription = "Paste FX",
                onClick = { pasteFx() },
                minTouchTarget = fxIconTarget(),
            )
        }
        if (fontScale >= 1.5f) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                addEffectButton(Modifier.fillMaxWidth())
                trailingActions()
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                addEffectButton(Modifier.weight(1f))
                trailingActions()
            }
        }
        fxActionFeedback?.let { msg ->
            Text(
                text = msg,
                color = colors.accentPrimary,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }

        if (chain.isEmpty()) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = StudioIcons.Sliders,
                    contentDescription = null,
                    tint = colors.inkMuted,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "No effects yet. Add an effect or text to this clip.",
                    color = colors.inkSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    textAlign = TextAlign.Center,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        for (node in chain) {
            val defaultExpanded =
                if (node.schemaId == "kinetix.text2d" && textInspectorMounted) {
                    false
                } else {
                    node.nodeId == selectedNodeId
                }
            val schemaDisplayName =
                registry.byId(node.schemaId)?.displayName ?: node.schemaId
            StudioCollapsibleSection(
                title = schemaDisplayName,
                modifier = Modifier.testTag("fx_stack_card_${node.nodeId}"),
                initiallyExpanded = defaultExpanded,
                statusText = if (!node.enabled) "BYPASSED" else null,
                active = node.nodeId == selectedNodeId,
                trailingActions = {
                    ObsidianIconButton(
                        icon = if (node.enabled) StudioIcons.EyeOpen else StudioIcons.EyeClosed,
                        contentDescription =
                            if (node.enabled) {
                                "Bypass $schemaDisplayName"
                            } else {
                                "Enable $schemaDisplayName"
                            },
                        onClick = {
                            guardedMutation {
                                val before = holder.nodeGraph.nodeStudioGraphState.value
                                holder.nodeGraph.toggleBypass(effectiveNodeGraph, node.nodeId)
                                val after = holder.nodeGraph.nodeStudioGraphState.value
                                if (after !== before && after != before) persistUpdatedGraph("FX updated")
                            }
                        },
                        minTouchTarget = fxIconTarget(),
                        tint = if (node.enabled) colors.accentPrimary else colors.inkSecondary,
                    )
                    Box {
                        ObsidianIconButton(
                            icon = StudioIcons.MoreVert,
                            contentDescription = "More actions",
                            onClick = { moreMenuNodeId = node.nodeId },
                            minTouchTarget = fxIconTarget(),
                        )
                        DropdownMenu(
                            expanded = moreMenuNodeId == node.nodeId,
                            onDismissRequest = { moreMenuNodeId = null },
                            modifier = Modifier.semantics { testTagsAsResourceId = true },
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "Move Up",
                                        maxLines = 2,
                                        softWrap = true,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                onClick = {
                                    moreMenuNodeId = null
                                    guardedMutation {
                                        holder.nodeGraph.reorderEffect(effectiveNodeGraph, node.nodeId, -1)
                                        persistUpdatedGraph("FX reordered")
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "Move Down",
                                        maxLines = 2,
                                        softWrap = true,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                onClick = {
                                    moreMenuNodeId = null
                                    guardedMutation {
                                        holder.nodeGraph.reorderEffect(effectiveNodeGraph, node.nodeId, 1)
                                        persistUpdatedGraph("FX reordered")
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "Copy FX",
                                        maxLines = 2,
                                        softWrap = true,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                onClick = {
                                    moreMenuNodeId = null
                                    copyFx()
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "Reset Defaults",
                                        maxLines = 2,
                                        softWrap = true,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                onClick = {
                                    moreMenuNodeId = null
                                    guardedMutation {
                                        holder.nodeGraph.resetNodeParams(effectiveNodeGraph, node.nodeId)
                                        clearTransient()
                                        persistUpdatedGraph("FX reset")
                                    }
                                },
                            )
                            if (node.schemaId == Stage3DAndSimSchemas.GLSL_SANDBOX_ID) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            "GLSL Code",
                                            maxLines = 2,
                                            softWrap = true,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    onClick = {
                                        moreMenuNodeId = null
                                        holder.nodeGraph.showGlslEditorState.value = true
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "Delete",
                                        color = colors.semanticDanger,
                                        maxLines = 2,
                                        softWrap = true,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                onClick = {
                                    moreMenuNodeId = null
                                    guardedMutation {
                                        holder.nodeGraph.deleteNodeRewiring(effectiveNodeGraph, node.nodeId)
                                        holder.resyncSelectionAndTransientState(
                                            holder.nodeGraph.nodeStudioGraphState.value,
                                        )
                                        persistUpdatedGraph("FX deleted")
                                    }
                                },
                            )
                        }
                    }
                },
            ) {
                OperatorInspectorPanel(
                    node = node,
                    playheadUsProvider = { clipLocalTimeUsFor(holder, targetClipId().orEmpty()) },
                    pluginRegistry = holder.nodeGraph.pluginRegistry,
                    onCancelPreviewOverrides = { clearTransient() },
                    onSelectNode = { holder.nodeGraph.selectedNodeStudioIdState.value = it },
                    onToggleBypass = { id ->
                        guardedMutation {
                            val before = holder.nodeGraph.nodeStudioGraphState.value
                            holder.nodeGraph.toggleBypass(effectiveNodeGraph, id)
                            val after = holder.nodeGraph.nodeStudioGraphState.value
                            if (after !== before && after != before) persistUpdatedGraph("FX updated")
                        }
                    },
                    onDeleteNode = { id ->
                        guardedMutation {
                            holder.nodeGraph.deleteNodeRewiring(effectiveNodeGraph, id)
                            holder.resyncSelectionAndTransientState(holder.nodeGraph.nodeStudioGraphState.value)
                            persistUpdatedGraph("FX deleted")
                        }
                    },
                    onMoveNode = { id, delta ->
                        guardedMutation {
                            holder.nodeGraph.reorderEffect(effectiveNodeGraph, id, delta)
                            persistUpdatedGraph("FX reordered")
                        }
                    },
                    onCopyFx = { copyFx() },
                    onResetParams = { id ->
                        guardedMutation {
                            holder.nodeGraph.resetNodeParams(effectiveNodeGraph, id)
                            clearTransient()
                            persistUpdatedGraph("FX reset")
                        }
                    },
                    onModeChanged = { id, modeId ->
                        guardedMutation {
                            holder.nodeGraph.updateNodeMode(effectiveNodeGraph, id, modeId)
                            persistUpdatedGraph("FX updated")
                        }
                    },
                    onOpenGlslEditor = {
                        holder.nodeGraph.showGlslEditorState.value = true
                    },
                    onSplineAction = {
                        holder.viewportOverlayModeState.value = ViewportOverlayMode.POLYGON_PEN
                    },
                    onPreviewOverrides = { overrides ->
                        holder.nodeGraph.transientMutationManager.setBatch(overrides)
                        holder.renderViewState.value?.setTransientOverrides(
                            holder.nodeGraph.transientMutationManager.snapshot(),
                        )
                    },
                    onCommitChannels = { nodeId, channels: Map<String, ParamChannel> ->
                        guardedMutation {
                            holder.nodeGraph.updateNodeParamsPreservingAutomation(
                                effectiveNodeGraph,
                                nodeId,
                                channels,
                                playheadUs = clipLocalTimeUsFor(holder, targetClipId().orEmpty()),
                            )
                            persistUpdatedGraph("FX updated")
                            clearTransient()
                        }
                    },
                    onToggleKeyframe = { nodeId, key, value ->
                        guardedMutation {
                            holder.nodeGraph.toggleKeyframe(
                                effectiveNodeGraph,
                                nodeId,
                                key,
                                clipLocalTimeUsFor(holder, targetClipId().orEmpty()),
                                value,
                            )
                            persistUpdatedGraph("Keyframe updated")
                        }
                    },
                    onColorPickRequest = { initial, onPreview, onCommit ->
                        pickerInitial = initial
                        pickerPreview = onPreview
                        pickerCommit = onCommit
                    },
                    onTextInputOrModalActiveChange = {
                        holder.precisionPillActiveState.value = it
                    },
                    showHeader = false,
                )
            }
        }
        val compNow = holder.timeline.demoState.activeComposition()
        val blendClipId =
            targetClipId()
                ?: compNow.clips.values
                    .firstOrNull { it.payload !is AudioClipPayload }
                    ?.clipId
        val blendClip = blendClipId?.let { compNow.clips[it] }
        val activeBlend = blendClip?.blendMode ?: BlendMode.NORMAL
        val blendLocked = blendClipId?.let { holder.timeline.isClipOnLockedTrack(it) } == true
        StudioCollapsibleSection(
            title = "Blend Mode",
            initiallyExpanded = false,
            statusText = BlendModeMapper.displayLabel(activeBlend),
            active = blendClipId != null,
        ) {
            if (blendClipId == null) {
                Text(
                    text = "Select a clip to change blend mode",
                    color = colors.inkSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BlendModeMapper.supportedModes.forEach { mode ->
                    val isSelected = activeBlend.canonical() == mode.canonical()
                    BlendModeChip(
                        label = BlendModeMapper.displayLabel(mode),
                        selected = isSelected,
                        onClick = {
                            if (blendLocked) {
                                holder.postStatusBanner("Unlock track to edit")
                                return@BlendModeChip
                            }
                            val clipId = blendClipId
                            if (clipId == null) {
                                holder.postStatusBanner("Select a video clip first")
                            } else if (holder.timeline.setClipBlendMode(clipId, mode)) {
                                holder.timeline.demoState.activeComposition().clips[clipId]?.let { updatedClip ->
                                    syncNodeGraphFromClip(holder.nodeGraph, updatedClip.nodeGraph)
                                }
                                holder.nodeGraph.compositeBlendModeState.intValue =
                                    BlendModeMapper.toShaderMode(mode)
                                holder.postStatusBanner("Blend: ${BlendModeMapper.displayLabel(mode)}")
                                fxActionFeedback = "Blend: ${BlendModeMapper.displayLabel(mode)}"
                                feedbackNonce++
                            }
                        },
                    )
                }
            }
        }
    }

    val commitCb = pickerCommit
    if (commitCb != null) {
        ObsidianColorPickerSheet(
            visible = true,
            initialColor = pickerInitial ?: Color4f.WHITE,
            onDismiss = {
                pickerCommit = null
                pickerPreview = null
                clearTransient()
            },
            onApply = { picked -> commitCb(picked) },
            onPreview = { picked -> pickerPreview?.invoke(picked) },
            onTextInputOrModalActiveChange = { holder.textInputFocusedRawState.value = it },
        )
    }
}

@Composable
private fun BlendModeChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    val shape = RoundedCornerShape(StudioShapeTokens.radiusSm)
    Box(
        modifier =
            Modifier
                .studioSurfaceClickable(
                    shape = shape,
                    containerColor = if (selected) colors.accentPrimary else colors.surfaceControl,
                    minTouchW = fxChipTarget(),
                    minTouchH = fxChipTarget(),
                    role = Role.Button,
                    innerH = 10.dp,
                    innerV = 8.dp,
                    onClick = onClick,
                ).semantics {
                    contentDescription = "Blend mode: $label"
                    this.selected = selected
                    stateDescription = if (selected) "Selected" else "Not selected"
                },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (selected) {
                Icon(
                    imageVector = StudioIcons.Check,
                    contentDescription = null,
                    tint = colors.onAccent,
                    modifier = Modifier.size(12.dp),
                )
            }
            Text(
                text = label,
                color = if (selected) colors.onAccent else colors.inkPrimary,
                style = MaterialTheme.typography.labelSmall,
                textAlign = TextAlign.Center,
                maxLines = 2,
                softWrap = true,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun FxTextAction(
    label: String,
    onClick: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    val fontScale = LocalDensity.current.fontScale
    Box(
        modifier =
            Modifier
                .defaultMinSize(minHeight = fxChipTarget())
                .studioSurfaceClickable(
                    shape = RoundedCornerShape(StudioShapeTokens.radiusSm),
                    containerColor = colors.surfaceControl,
                    minTouchH = fxChipTarget(),
                    role = Role.Button,
                    innerH = 10.dp,
                    onClick = onClick,
                ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = colors.accentPrimary,
            style = MaterialTheme.typography.labelMedium,
            maxLines = if (fontScale >= 1.5f) 2 else 1,
            softWrap = fontScale >= 1.5f,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
