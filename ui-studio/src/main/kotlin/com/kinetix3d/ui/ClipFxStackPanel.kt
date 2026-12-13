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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.media.ScheduledClip
import com.kinetix3d.model.AudioClipPayload
import com.kinetix3d.model.BlendMode
import com.kinetix3d.model.Color4f
import com.kinetix3d.model.KinetixOperatorCatalog
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeGraphTopologyHelper
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.StudioClipboardHelper
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.render.BlendModeMapper
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.StudioCard
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioSurfaceClickable

@OptIn(ExperimentalLayoutApi::class)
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
    val chain = remember(effectiveNodeGraph) { NodeGraphTopologyHelper.orderedEffectChain(effectiveNodeGraph) }
    var pickerInitial by remember { mutableStateOf<Color4f?>(null) }
    var pickerPreview by remember { mutableStateOf<((Color4f) -> Unit)?>(null) }
    var pickerCommit by remember { mutableStateOf<((Color4f) -> Unit)?>(null) }
    var expansionOverrides by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var blendExpanded by remember { mutableStateOf(false) }

    fun targetClipId(): String? =
        resolveFxTargetClipId(
            holder.timeline.demoState,
            holder.selectedClipIdState.value,
            activeClipProvider(),
        )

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

    val splitEnabled = holder.viewportOverlayModeState.value == ViewportOverlayMode.VIEWER_SPLIT
    val selectedNodeId = holder.nodeGraph.selectedNodeStudioIdState.value

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "FX Stack (${chain.size})",
                color = colors.inkPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.weight(1f),
            )
            ObsidianIconButton(
                icon = StudioIcons.SplitCompare,
                contentDescription = if (splitEnabled) "Before" else "After",
                onClick = {
                    holder.viewportOverlayModeState.value =
                        if (splitEnabled) ViewportOverlayMode.NONE else ViewportOverlayMode.VIEWER_SPLIT
                },
                minTouchTarget = 44.dp,
                tint = if (splitEnabled) colors.accentPrimary else colors.inkSecondary,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FxActionButton(
                label = "+ Add Effect",
                modifier = Modifier.weight(1f),
                onClick = onAddEffectClick,
            )
            FxActionButton(
                label = "+ Text",
                modifier = Modifier.weight(1f),
                onClick = {
                    TextClipFactory.appendTextClip(holder, holder.playheadUsState.longValue)
                },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FxActionButton(
                label = "Copy FX",
                modifier = Modifier.weight(1f),
                onClick = {
                    val sourceId = targetClipId()
                    if (sourceId != null) {
                        val copied = StudioClipboardHelper.copyFxFromClip(holder.timeline.demoState, sourceId)
                        holder.copiedFxStackState.value = copied
                        if (copied != null) {
                            holder.postStatusBanner("Copied ${copied.summary}")
                        }
                    }
                },
            )
            FxActionButton(
                label = "Paste FX",
                modifier = Modifier.weight(1f),
                onClick = {
                    val targetId = targetClipId()
                    val copied = holder.copiedFxStackState.value
                    if (targetId != null && copied != null) {
                        if (holder.timeline.pasteFxToClip(targetId, copied)) {
                            val clip =
                                holder.timeline.demoState
                                    .activeComposition()
                                    .clips[targetId]
                            if (clip != null) {
                                syncNodeGraphFromClip(holder.nodeGraph, clip.nodeGraph)
                            }
                        }
                    }
                },
            )
        }

        if (chain.isEmpty()) {
            Text(
                text = "No effects yet. Add an effect or text to this clip.",
                color = colors.inkSecondary,
                fontSize = 12.sp,
                maxLines = 2,
            )
        }
        for (node in chain) {
            val defaultExpanded =
                if (node.schemaId == "kinetix.text2d" && textInspectorMounted) {
                    false
                } else {
                    node.nodeId == selectedNodeId
                }
            val expanded = expansionOverrides[node.nodeId] ?: defaultExpanded
            StudioCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .studioSurfaceClickable(
                                shape = RoundedCornerShape(StudioShapeTokens.radiusSm),
                                minTouchH = 44.dp,
                                role = Role.Button,
                            ) {
                                expansionOverrides =
                                    expansionOverrides + (node.nodeId to !expanded)
                                holder.nodeGraph.selectedNodeStudioIdState.value = node.nodeId
                            },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = if (expanded) StudioIcons.ArrowUp else StudioIcons.ArrowDown,
                        contentDescription = if (expanded) "Collapse" else "Expand",
                        tint = colors.inkSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = KinetixOperatorCatalog.byId(node.schemaId)?.displayName ?: node.schemaId,
                        color = if (node.enabled) colors.inkPrimary else colors.inkSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (!node.enabled) {
                        ObsidianPillBadge(text = "BYPASSED")
                    }
                }
                if (expanded) {
                    OperatorInspectorPanel(
                        node = node,
                        playheadUsProvider = { holder.playheadUsState.longValue },
                        onSelectNode = { holder.nodeGraph.selectedNodeStudioIdState.value = it },
                        onToggleBypass = { id ->
                            holder.nodeGraph.toggleBypass(effectiveNodeGraph, id)
                            persistUpdatedGraph("FX updated")
                        },
                        onDeleteNode = { id ->
                            holder.nodeGraph.deleteNodeRewiring(effectiveNodeGraph, id)
                            persistUpdatedGraph("FX deleted")
                        },
                        onMoveNode = { id, delta ->
                            holder.nodeGraph.reorderEffect(effectiveNodeGraph, id, delta)
                            persistUpdatedGraph("FX reordered")
                        },
                        onCopyFx = {
                            val sourceId = targetClipId()
                            if (sourceId != null) {
                                val copied =
                                    StudioClipboardHelper.copyFxFromClip(
                                        holder.timeline.demoState,
                                        sourceId,
                                    )
                                holder.copiedFxStackState.value = copied
                                if (copied != null) {
                                    holder.postStatusBanner("Copied ${copied.summary}")
                                }
                            }
                        },
                        onResetParams = { id ->
                            holder.nodeGraph.resetNodeParams(effectiveNodeGraph, id)
                            persistUpdatedGraph("FX reset")
                        },
                        onModeChanged = { id, modeId ->
                            holder.nodeGraph.updateNodeMode(effectiveNodeGraph, id, modeId)
                            persistUpdatedGraph("FX updated")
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
                            holder.nodeGraph.updateNodeParams(effectiveNodeGraph, nodeId, channels)
                            persistUpdatedGraph("FX updated")
                            clearTransient()
                        },
                        onToggleKeyframe = { nodeId, key, value ->
                            holder.nodeGraph.toggleKeyframe(
                                effectiveNodeGraph,
                                nodeId,
                                key,
                                holder.playheadUsState.longValue,
                                value,
                            )
                            persistUpdatedGraph("Keyframe updated")
                        },
                        onColorPickRequest = { initial, onPreview, onCommit ->
                            pickerInitial = initial
                            pickerPreview = onPreview
                            pickerCommit = onCommit
                        },
                        onTextInputOrModalActiveChange = {
                            holder.precisionPillActiveState.value = it
                        },
                    )
                }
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
        StudioCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .studioSurfaceClickable(
                            shape = RoundedCornerShape(StudioShapeTokens.radiusSm),
                            minTouchH = 48.dp,
                            role = Role.Button,
                        ) { blendExpanded = !blendExpanded }
                        .semantics {
                            contentDescription = "Blend mode: ${BlendModeMapper.displayLabel(activeBlend)}"
                            stateDescription = if (blendExpanded) "Expanded" else "Collapsed"
                        },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Blend Mode: ${BlendModeMapper.displayLabel(activeBlend)}",
                    color = colors.inkPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = StudioIcons.ChevronDown,
                    contentDescription = null,
                    tint = colors.accentPrimary,
                    modifier = Modifier.size(16.dp),
                )
            }
            if (blendExpanded) {
                if (blendClipId == null) {
                    Text(
                        text = "Select a clip to change blend mode",
                        color = colors.inkSecondary,
                        fontSize = 11.sp,
                        maxLines = 2,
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
                                }
                            },
                        )
                    }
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
            onApply = { picked ->
                commitCb(picked)
                pickerCommit = null
                pickerPreview = null
            },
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
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier =
            Modifier
                .studioSurfaceClickable(
                    shape = shape,
                    containerColor = if (selected) colors.accentPrimary else colors.surfaceControl,
                    borderWidth = if (selected) 2.dp else 1.dp,
                    borderColor = if (selected) colors.accentPrimary else colors.dividerHairline,
                    minTouchW = 48.dp,
                    minTouchH = 48.dp,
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
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                softWrap = true,
            )
        }
    }
}

@Composable
private fun FxActionButton(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    Box(
        modifier =
            modifier
                .studioSurfaceClickable(
                    shape = RoundedCornerShape(8.dp),
                    containerColor = colors.surfaceControl,
                    borderWidth = 1.dp,
                    borderColor = colors.dividerHairline,
                    minTouchH = 44.dp,
                    role = Role.Button,
                    innerH = 10.dp,
                    innerV = 8.dp,
                    onClick = onClick,
                ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = colors.accentPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
