/*
 * Kinetix3D Studio — :ui-studio
 * FX tab extras extracted from StudioSidePanelHost: action pills, AI cards,
 * audio-reactive card and the clip timing/transition card.
 */

package com.kinetix3d.ui.inspector

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.media.ScheduledClip
import com.kinetix3d.model.AudioClipPayload
import com.kinetix3d.model.BuiltInTransitions
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.TrackType
import com.kinetix3d.platform.api.PlatformApi
import com.kinetix3d.ui.StudioLayoutMode
import com.kinetix3d.ui.resolveFxTargetClipId
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioCard
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioSurfaceClickable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay

/** Pinned Inspector & FX action pill (>= 44.dp across all layout modes). */
@Composable
internal fun InspectorActionPill(
    label: String,
    icon: ImageVector,
    contentDescription: String,
    minHeight: Dp,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    val fontScale = LocalDensity.current.fontScale
    Row(
        modifier =
            modifier
                .sizeIn(minHeight = minHeight)
                .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                .background(colors.surfaceControl)
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { this.contentDescription = contentDescription }
                .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.accentPrimary,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = label,
            color = colors.inkPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = if (fontScale >= 1.5f) 2 else 1,
            softWrap = fontScale >= 1.5f,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Compact timing chip (>= 48.dp) with selected + state semantics. */
@Composable
internal fun TimingChip(
    label: String,
    active: Boolean,
    contentDescription: String,
    stateDescription: String,
    onClick: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    Box(
        modifier =
            Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                .background(
                    if (active) colors.accentPrimary else colors.surfaceElevated,
                    RoundedCornerShape(StudioShapeTokens.radiusSm),
                ).clickable(role = Role.Button, onClick = onClick)
                .semantics {
                    this.contentDescription = contentDescription
                    selected = active
                    this.stateDescription = stateDescription
                }.padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (active) {
                Icon(
                    imageVector = StudioIcons.Check,
                    contentDescription = null,
                    tint = colors.onAccent,
                    modifier = Modifier.size(12.dp),
                )
            }
            Text(
                text = label,
                color = if (active) colors.onAccent else colors.inkPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                softWrap = true,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** FX tab extras: action pills, AI cards, audio-reactive card and timing card. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FxTabExtras(
    holder: StudioStateHolder,
    effectiveNodeGraph: NodeGraph,
    activeClipProvider: () -> ScheduledClip?,
    layoutMode: StudioLayoutMode,
    minTouchTarget: Dp,
    beatDetectionScope: CoroutineScope? = null,
    platformApi: PlatformApi? = null,
    timingCardExpandedState: MutableState<Boolean>? = null,
) {
    val colors = LocalKinetixColors.current
    val fontScale = LocalDensity.current.fontScale
    val actionPillHeight = minTouchTarget.coerceAtLeast(44.dp)
    val fxClipId =
        resolveFxTargetClipId(
            holder.timeline.demoState,
            holder.selectedClipIdState.value,
            activeClipProvider(),
        )
    val trackpadPill: @Composable (Modifier) -> Unit = { pillModifier ->
        InspectorActionPill(
            label = "Trackpad",
            icon = StudioIcons.Sliders,
            contentDescription = "Open OmniTrackpad",
            minHeight = actionPillHeight,
            modifier = pillModifier,
            onClick = { holder.showTrackpadSheetState.value = true },
        )
    }
    val presetsPill: @Composable (Modifier) -> Unit = { pillModifier ->
        InspectorActionPill(
            label = "Presets",
            icon = StudioIcons.Layers,
            contentDescription = "Open Presets",
            minHeight = actionPillHeight,
            modifier = pillModifier,
            onClick = { holder.nodeGraph.showPresetManagerState.value = true },
        )
    }
    if (fontScale >= 1.5f) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            trackpadPill(Modifier.fillMaxWidth())
            presetsPill(Modifier.fillMaxWidth())
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            trackpadPill(Modifier.weight(1f))
            presetsPill(Modifier.weight(1f))
        }
    }
    AiTrackingCutoutCard(holder = holder, fxClipId = fxClipId, platformApi = platformApi)
    AudioReactiveCard(
        holder = holder,
        fxClipId = fxClipId,
        beatDetectionScope = beatDetectionScope,
        showDetectBeatsCta = true,
    )
    TimingCard(
        holder = holder,
        activeClipProvider = activeClipProvider,
        expandedState = timingCardExpandedState,
        colors = colors,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimingCard(
    holder: StudioStateHolder,
    activeClipProvider: () -> ScheduledClip?,
    expandedState: MutableState<Boolean>?,
    colors: com.kinetix3d.ui.theme.StudioThemePalette,
) {
    val expanded = expandedState ?: remember { mutableStateOf(false) }
    val comp = holder.timeline.demoState.activeComposition()
    val targetClipId =
        resolveFxTargetClipId(holder.timeline.demoState, holder.selectedClipIdState.value, activeClipProvider())
            ?: comp.clips.values
                .firstOrNull { it.payload !is AudioClipPayload }
                ?.clipId
    val targetClip = targetClipId?.let { comp.clips[it] }
    val isLocked = targetClipId?.let { holder.timeline.isClipOnLockedTrack(it) } == true
    val fontScale = LocalDensity.current.fontScale
    var timingFeedback by remember(targetClipId) { mutableStateOf<String?>(null) }
    var feedbackNonce by remember { mutableIntStateOf(0) }
    LaunchedEffect(timingFeedback, feedbackNonce) {
        if (timingFeedback != null) {
            delay(2_000L)
            timingFeedback = null
        }
    }
    DisposableEffect(Unit) {
        onDispose { timingFeedback = null }
    }
    val isFreeze = targetClip?.let { it.sourceOutUs <= it.sourceInUs } == true
    val adjacentPair =
        comp.tracks
            .firstOrNull { it.type == TrackType.VIDEO }
            ?.let { track ->
                comp.clips.values
                    .filter { it.trackId == track.trackId && it.payload !is AudioClipPayload }
                    .sortedBy { it.timelineInUs }
            }?.zipWithNext()
            ?.firstOrNull { kotlin.math.abs(it.second.timelineInUs - it.first.timelineOutUs) <= 50_000L }
    val transition =
        comp.transitions.firstOrNull { it.outgoingClipId == targetClipId || it.incomingClipId == targetClipId }
    val transitionName =
        transition?.let { tr -> BuiltInTransitions.all.firstOrNull { it.graph == tr.nodeGraph }?.name ?: "Transition" }
            ?: "None"
    val summary = "${if (targetClip?.reversed == true) "REV" else "Normal"} · $transitionName"
    StudioCard(modifier = Modifier.semantics { if (isLocked) stateDescription = "Locked" }) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .studioSurfaceClickable(
                        shape = RoundedCornerShape(StudioShapeTokens.radiusSm),
                        minTouchH = 48.dp,
                        role = Role.Button,
                    ) { expanded.value = !expanded.value }
                    .semantics {
                        contentDescription = "Clip timing and transition: $summary"
                        stateDescription = if (expanded.value) "Expanded" else "Collapsed"
                    },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Clip Timing & Transition: $summary",
                color = colors.inkPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = if (fontScale >= 1.5f) 3 else 2,
                softWrap = true,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .weight(1f)
                        .semantics { heading() },
            )
            Icon(
                imageVector = StudioIcons.ChevronDown,
                contentDescription = null,
                tint = colors.accentPrimary,
                modifier = Modifier.size(16.dp),
            )
        }
        if (expanded.value) {
            if (targetClipId == null) {
                Text(
                    text = "Import or select a video clip to configure timing & transitions",
                    color = colors.inkSecondary,
                    fontSize = 11.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TimingChip(
                    label = "Reverse",
                    active = targetClip?.reversed == true,
                    contentDescription = "Reverse clip playback",
                    stateDescription = if (targetClip?.reversed == true) "On" else "Off",
                    onClick = {
                        if (isLocked) {
                            holder.postStatusBanner("Unlock track to edit")
                            return@TimingChip
                        }
                        if (targetClipId == null) {
                            holder.postStatusBanner("Select a video clip first")
                        } else if (holder.timeline.toggleReverseClip(targetClipId)) {
                            timingFeedback = "Clip playback toggled"
                            feedbackNonce++
                        }
                    },
                )
                TimingChip(
                    label = "Freeze Frame",
                    active = isFreeze,
                    contentDescription = "Insert freeze frame",
                    stateDescription = if (isFreeze) "Active freeze frame" else "Ready",
                    onClick = {
                        if (isLocked) {
                            holder.postStatusBanner("Unlock track to edit")
                            return@TimingChip
                        }
                        if (targetClipId == null) {
                            holder.postStatusBanner("Select a video clip first")
                        } else if (holder.timeline.insertFreezeFrame(targetClipId, holder.playheadUsState.longValue) !=
                            null
                        ) {
                            timingFeedback = "Freeze frame inserted"
                            feedbackNonce++
                        }
                    },
                )
            }
            if (adjacentPair == null) {
                Text(
                    text = "Place two adjacent video clips to add a transition",
                    color = colors.inkSecondary,
                    fontSize = 11.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BuiltInTransitions.all.forEach { preset ->
                    val pairSel = adjacentPair
                    val isSelected =
                        pairSel != null &&
                            transition?.outgoingClipId == pairSel.first.clipId &&
                            transition?.incomingClipId == pairSel.second.clipId &&
                            transition?.nodeGraph == preset.graph
                    val transitionLocked =
                        pairSel?.let {
                            holder.timeline.isClipOnLockedTrack(it.first.clipId) ||
                                holder.timeline.isClipOnLockedTrack(it.second.clipId)
                        } == true
                    TimingChip(
                        label = preset.name,
                        active = isSelected,
                        contentDescription = "Transition: ${preset.name}",
                        stateDescription = if (isSelected) "Selected" else "Not selected",
                        onClick = {
                            if (transitionLocked) {
                                holder.postStatusBanner("Unlock track to edit")
                                return@TimingChip
                            }
                            if (pairSel == null) {
                                holder.postStatusBanner("Place two adjacent video clips to add a transition")
                            } else if (holder.timeline.applyCutTransition(
                                    pairSel.first.clipId,
                                    pairSel.second.clipId,
                                    preset,
                                ) !=
                                null
                            ) {
                                timingFeedback = "Transition: ${preset.name}"
                                feedbackNonce++
                            }
                        },
                    )
                }
            }
            timingFeedback?.let { msg ->
                Text(
                    text = msg,
                    color = colors.accentPrimary,
                    fontSize = 11.sp,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}
