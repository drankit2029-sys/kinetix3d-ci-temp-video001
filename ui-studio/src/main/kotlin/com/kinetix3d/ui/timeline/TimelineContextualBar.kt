// Kinetix3D Studio - ui-studio: bottom-aligned scrollable contextual clip bar with right-pinned dismiss.

package com.kinetix3d.ui.timeline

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.model.MIN_CLIP_DURATION_US
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioIcons

private const val TRIM_STEP_US = 500_000L

/**
 * Bottom-pinned contextual clip bar. [playheadUsProvider] is only evaluated
 * inside [derivedStateOf], so the caller never reads the playhead during
 * composition and the bar recomposes only on the rare split-boundary flip.
 */
@Composable
internal fun TimelineContextualBar(
    clipStartUs: Long,
    clipEndUs: Long,
    playheadUsProvider: () -> Long,
    clipId: String = "",
    isSelectedTrackLocked: Boolean = false,
    muted: Boolean = false,
    speedLabel: String = "Speed",
    isVideoClip: Boolean = true,
    minClipDurationUs: Long = MIN_CLIP_DURATION_US,
    onSplit: () -> Unit = {},
    onOpenFx: () -> Unit = {},
    onOpenCurve: () -> Unit = {},
    onToggleMute: () -> Unit = {},
    onCycleClipSpeed: () -> Unit = {},
    onDelete: () -> Unit = {},
    onClose: () -> Unit = {},
    onOpenTransform: (() -> Unit)? = null,
    onOpenMask: (() -> Unit)? = null,
    onOpenColor: (() -> Unit)? = null,
    onOpenNodeStudio: (() -> Unit)? = null,
    onExtractAudio: (() -> Unit)? = null,
    onDetachAudio: (() -> Unit)? = null,
    isExtractingAudio: Boolean = false,
    canExtractAudio: Boolean = true,
    hasExtractedAudioForSelection: Boolean = false,
    onCopyFx: (() -> Unit)? = null,
    onPasteFx: (() -> Unit)? = null,
    canCopyFx: Boolean = true,
    copiedFxSummary: String? = null,
    onTrimCommit: ((clipId: String, newInUs: Long, newOutUs: Long) -> Unit)? = null,
    onRippleTrimClip: (() -> Unit)? = null,
    onSlipClip: ((Long) -> Unit)? = null,
    onSlideClip: ((Long) -> Unit)? = null,
    speedIcon: ImageVector = StudioIcons.SkipNext,
    splitIcon: ImageVector = StudioIcons.Scissors,
    fxIcon: ImageVector = StudioIcons.Sliders,
    curveIcon: ImageVector = StudioIcons.Layers,
    closeIcon: ImageVector = StudioIcons.Close,
    moreIcon: ImageVector = StudioIcons.MoreVert,
    minTouchTarget: Dp = 48.dp,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    val targetHeight = minTouchTarget.coerceAtLeast(44.dp)
    val currentPlayheadProvider by rememberUpdatedState(playheadUsProvider)
    val canSplitAtPlayhead by remember(clipStartUs, clipEndUs, minClipDurationUs) {
        derivedStateOf {
            val ph = currentPlayheadProvider()
            ph > clipStartUs + minClipDurationUs && ph < clipEndUs - minClipDurationUs
        }
    }
    var moreExpanded by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val navBarBottom = WindowInsets.navigationBars.getBottom(density)
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = targetHeight)
                .background(colors.surfaceChrome)
                .then(
                    if (navBarBottom > 0) {
                        Modifier.windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
                    } else {
                        Modifier
                    },
                ).semantics { contentDescription = "Contextual Clip Bar" }
                .testTag("contextual_clip_bar"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val splitEnabled = canSplitAtPlayhead && !isSelectedTrackLocked
            ContextChip("Split", splitIcon, onSplit, targetHeight, enabled = splitEnabled)
            ContextChip("FX", fxIcon, onOpenFx, targetHeight)
            ContextChip("Curve", curveIcon, onOpenCurve, targetHeight)
            ContextChip(
                if (muted) "Unmute" else "Mute",
                if (muted) StudioIcons.VolumeOff else StudioIcons.VolumeUp,
                onToggleMute,
                targetHeight,
                enabled = !isSelectedTrackLocked,
                active = muted,
            )
            ContextChip(speedLabel, speedIcon, onCycleClipSpeed, targetHeight, enabled = !isSelectedTrackLocked)
            ContextChip(
                "Delete",
                StudioIcons.Delete,
                onDelete,
                targetHeight,
                enabled = !isSelectedTrackLocked,
                tint = colors.semanticDanger,
            )
            Box {
                ContextChip("More", moreIcon, { moreExpanded = true }, targetHeight, description = "More clip actions")
                ContextMoreMenu(
                    expanded = moreExpanded,
                    onDismiss = { moreExpanded = false },
                    clipId = clipId,
                    clipStartUs = clipStartUs,
                    clipEndUs = clipEndUs,
                    minClipDurationUs = minClipDurationUs,
                    isSelectedTrackLocked = isSelectedTrackLocked,
                    isVideoClip = isVideoClip,
                    onOpenTransform = onOpenTransform,
                    onOpenMask = onOpenMask,
                    onOpenColor = onOpenColor,
                    onOpenNodeStudio = onOpenNodeStudio,
                    onExtractAudio = onExtractAudio,
                    onDetachAudio = onDetachAudio,
                    isExtractingAudio = isExtractingAudio,
                    canExtractAudio = canExtractAudio,
                    hasExtractedAudioForSelection = hasExtractedAudioForSelection,
                    onCopyFx = onCopyFx,
                    onPasteFx = onPasteFx,
                    canCopyFx = canCopyFx,
                    copiedFxSummary = copiedFxSummary,
                    onTrimCommit = onTrimCommit,
                    onRippleTrimClip = onRippleTrimClip,
                    onSlipClip = onSlipClip,
                    onSlideClip = onSlideClip,
                )
            }
        }
        Box(modifier = Modifier.width(1.dp).height(28.dp).background(colors.surfaceControl))
        Box(
            modifier =
                Modifier
                    .defaultMinSize(targetHeight, targetHeight)
                    .semantics { contentDescription = "Dismiss selection" }
                    .clickable(role = Role.Button) { onClose() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(closeIcon, contentDescription = null, tint = colors.inkSecondary, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun ContextChip(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    minTouchTarget: Dp = 48.dp,
    enabled: Boolean = true,
    active: Boolean = false,
    tint: Color? = null,
    description: String? = null,
) {
    val colors = LocalKinetixColors.current
    val contentColor = tint ?: if (active) colors.accentPrimary else colors.inkSecondary
    Column(
        modifier =
            Modifier
                .defaultMinSize(52.dp, minTouchTarget)
                .alpha(if (enabled) 1f else 0.38f)
                .clip(RoundedCornerShape(8.dp))
                .background(if (active) colors.accentSoft else Color.Transparent)
                .then(description?.let { desc -> Modifier.semantics { contentDescription = desc } } ?: Modifier)
                .clickable(enabled = enabled, role = Role.Button) { onClick() }
                .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(16.dp))
        Text(
            label,
            color = contentColor,
            fontSize = 11.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ContextMoreMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    clipId: String,
    clipStartUs: Long,
    clipEndUs: Long,
    minClipDurationUs: Long,
    isSelectedTrackLocked: Boolean,
    isVideoClip: Boolean,
    onOpenTransform: (() -> Unit)?,
    onOpenMask: (() -> Unit)?,
    onOpenColor: (() -> Unit)?,
    onOpenNodeStudio: (() -> Unit)?,
    onExtractAudio: (() -> Unit)?,
    onDetachAudio: (() -> Unit)?,
    isExtractingAudio: Boolean,
    canExtractAudio: Boolean,
    hasExtractedAudioForSelection: Boolean,
    onCopyFx: (() -> Unit)?,
    onPasteFx: (() -> Unit)?,
    canCopyFx: Boolean,
    copiedFxSummary: String?,
    onTrimCommit: ((clipId: String, newInUs: Long, newOutUs: Long) -> Unit)?,
    onRippleTrimClip: (() -> Unit)?,
    onSlipClip: ((Long) -> Unit)?,
    onSlideClip: ((Long) -> Unit)?,
) {
    val commit: (() -> Unit) -> Unit = { action ->
        onDismiss()
        action()
    }
    val locked = isSelectedTrackLocked
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = Modifier.semantics { testTagsAsResourceId = true },
    ) {
        onOpenTransform?.let { open -> ContextMenuRow("Transform", StudioIcons.TextTitle) { commit(open) } }
        if (isVideoClip) onOpenMask?.let { open -> ContextMenuRow("Mask", StudioIcons.Fullscreen) { commit(open) } }
        onOpenColor?.let { open -> ContextMenuRow("Color", StudioIcons.Sliders) { commit(open) } }
        onOpenNodeStudio?.let { open ->
            ContextMenuRow("Open in Node Comp", StudioIcons.Layers, testTag = "clip_open_node_comp") {
                commit(open)
            }
        }
        (onExtractAudio ?: onDetachAudio)?.let { extract ->
            val label =
                when {
                    hasExtractedAudioForSelection -> "Extracted Audio"
                    isExtractingAudio -> "Extracting Audio"
                    else -> "Extract Audio"
                }
            val enabled = !locked && canExtractAudio && !isExtractingAudio
            ContextMenuRow(label, StudioIcons.DetachAudio, enabled = enabled) { commit(extract) }
        }
        onCopyFx?.let { copy -> ContextMenuRow("Copy FX", StudioIcons.Copy, enabled = canCopyFx) { commit(copy) } }
        onPasteFx?.let { paste ->
            val pasteLabel = copiedFxSummary?.let { "Paste FX ($it)" } ?: "Paste FX"
            ContextMenuRow(pasteLabel, StudioIcons.Paste, enabled = !locked) { commit(paste) }
        }
        onTrimCommit?.let { trim ->
            if (clipId.isNotEmpty()) {
                val maxInUs = clipEndUs - minClipDurationUs
                val minOutUs = clipStartUs + minClipDurationUs
                ContextMenuRow("Trim In", StudioIcons.TrimIn, enabled = !locked) {
                    commit { trim(clipId, (clipStartUs + TRIM_STEP_US).coerceAtMost(maxInUs), clipEndUs) }
                }
                ContextMenuRow("Trim Out", StudioIcons.TrimOut, enabled = !locked) {
                    commit { trim(clipId, clipStartUs, (clipEndUs - TRIM_STEP_US).coerceAtLeast(minOutUs)) }
                }
            }
        }
        onRippleTrimClip?.let { ripple ->
            ContextMenuRow("Ripple Trim", StudioIcons.TrimOut, enabled = !locked) { commit(ripple) }
        }
        onSlipClip?.let { slip ->
            ContextMenuRow("Slip -", StudioIcons.SkipPrevious, enabled = !locked) { commit { slip(-TRIM_STEP_US) } }
            ContextMenuRow("Slip +", StudioIcons.SkipNext, enabled = !locked) { commit { slip(TRIM_STEP_US) } }
        }
        onSlideClip?.let { slide ->
            ContextMenuRow("Slide -", StudioIcons.Undo, enabled = !locked) { commit { slide(-TRIM_STEP_US) } }
            ContextMenuRow("Slide +", StudioIcons.Redo, enabled = !locked) { commit { slide(TRIM_STEP_US) } }
        }
    }
}

@Composable
private fun ContextMenuRow(
    label: String,
    icon: ImageVector,
    enabled: Boolean = true,
    testTag: String? = null,
    onClick: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    DropdownMenuItem(
        text = {
            Text(label, color = colors.inkPrimary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        leadingIcon = {
            Icon(icon, contentDescription = null, tint = colors.inkSecondary, modifier = Modifier.size(18.dp))
        },
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 44.dp).then(testTag?.let { Modifier.testTag(it) } ?: Modifier),
    )
}
