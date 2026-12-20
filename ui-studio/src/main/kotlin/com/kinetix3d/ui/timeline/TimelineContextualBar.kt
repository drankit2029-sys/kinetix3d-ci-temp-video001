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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.model.MIN_CLIP_DURATION_US
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.LocalLargeTouchTargets
import com.kinetix3d.ui.theme.StudioIcons
import java.math.BigInteger
private const val TRIM_STEP_US = 500_000L
/** Overflow-safe split predicate: exact across the whole Long range with zero allocations. */
internal fun canSplitClipAt(
    clipStartUs: Long,
    clipEndUs: Long,
    playheadUs: Long,
    minClipDurationUs: Long,
): Boolean {
    val minDur = minClipDurationUs.coerceAtLeast(0L)
    if (clipEndUs <= clipStartUs || playheadUs <= clipStartUs || playheadUs >= clipEndUs) return false
    val afterStart = clipStartUs <= Long.MAX_VALUE - minDur && playheadUs > clipStartUs + minDur
    val beforeEnd = clipEndUs >= Long.MIN_VALUE + minDur && playheadUs < clipEndUs - minDur
    return afterStart && beforeEnd
}
/** Strict minimum duration: an exact-minimum clip cannot be trimmed further. */
internal fun safeHasMinDuration(
    startUs: Long,
    endUs: Long,
    minDur: Long,
): Boolean {
    val d = minDur.coerceAtLeast(0L)
    return endUs > startUs && (endUs.toBigInteger() - startUs.toBigInteger()) > d.toBigInteger()
}
/** Trim-in target clamped inside [startUs, endUs] using BigInteger arithmetic. */
internal fun safeTrimInTarget(
    startUs: Long,
    endUs: Long,
    minDur: Long,
    stepUs: Long,
): Long {
    if (endUs <= startUs) return startUs
    val d = minDur.coerceAtLeast(0L)
    val step = stepUs.coerceAtLeast(0L)
    val proposed = startUs.toBigInteger() + step.toBigInteger()
    val limit = endUs.toBigInteger() - d.toBigInteger()
    return maxOf(startUs.toBigInteger(), minOf(endUs.toBigInteger(), proposed.min(limit))).toLong()
}

/** Trim-out target clamped inside [startUs, endUs] using BigInteger arithmetic. */
internal fun safeTrimOutTarget(
    startUs: Long,
    endUs: Long,
    minDur: Long,
    stepUs: Long,
): Long {
    if (endUs <= startUs) return endUs
    val d = minDur.coerceAtLeast(0L)
    val step = stepUs.coerceAtLeast(0L)
    val proposed = endUs.toBigInteger() - step.toBigInteger()
    val limit = startUs.toBigInteger() + d.toBigInteger()
    return maxOf(startUs.toBigInteger(), minOf(endUs.toBigInteger(), proposed.max(limit))).toLong()
}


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
    val baseTarget = minTouchTarget.coerceAtLeast(44.dp)
    val targetHeight = if (LocalLargeTouchTargets.current) baseTarget.coerceAtLeast(48.dp) else baseTarget
    val currentPlayheadProvider by rememberUpdatedState(playheadUsProvider)
    val canSplitAtPlayhead by remember(clipStartUs, clipEndUs, minClipDurationUs) {
        derivedStateOf { canSplitClipAt(clipStartUs, clipEndUs, currentPlayheadProvider(), minClipDurationUs) }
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
                ).semantics {
                    contentDescription = "Contextual Clip Bar"
                    testTagsAsResourceId = true
                }.testTag("contextual_clip_bar"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val splitEnabled = canSplitAtPlayhead && !isSelectedTrackLocked
            ContextChip(
                "Split",
                splitIcon,
                onSplit,
                targetHeight,
                enabled = splitEnabled,
                testTag = "contextual_chip_split",
                onClickLabel = "Split clip",
            )
            val fxTag = "contextual_chip_fx"
            ContextChip("FX", fxIcon, onOpenFx, targetHeight, testTag = fxTag, onClickLabel = "Edit effects")
            ContextChip(
                "Curve",
                curveIcon,
                onOpenCurve,
                targetHeight,
                testTag = "contextual_chip_curve",
                onClickLabel = "Edit curve",
            )
            ContextChip(
                if (muted) "Unmute" else "Mute",
                if (muted) StudioIcons.VolumeOff else StudioIcons.VolumeUp,
                onToggleMute,
                targetHeight,
                enabled = !isSelectedTrackLocked,
                active = muted,
                testTag = "contextual_chip_mute",
            )
            ContextChip(
                speedLabel,
                speedIcon,
                onCycleClipSpeed,
                targetHeight,
                enabled = !isSelectedTrackLocked,
                testTag = "contextual_chip_speed",
                onClickLabel = "Cycle clip speed",
            )
            ContextChip(
                "Delete",
                StudioIcons.Delete,
                onDelete,
                targetHeight,
                enabled = !isSelectedTrackLocked,
                tint = colors.semanticDanger,
                testTag = "contextual_chip_delete",
                onClickLabel = "Delete clip",
            )
            Box {
                ContextChip(
                    "More",
                    moreIcon,
                    { moreExpanded = true },
                    targetHeight,
                    description = "More clip actions",
                    testTag = "contextual_chip_more",
                )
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
                    .clickable(role = Role.Button) { onClose() }
                    .testTag("contextual_bar_dismiss"),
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
    testTag: String? = null,
    onClickLabel: String? = null,
) {
    val colors = LocalKinetixColors.current
    val contentColor = tint ?: if (active) colors.accentPrimary else colors.inkSecondary
    val chipDownscale = LocalDensity.current.fontScale.let { if (it > 1.5f) 1.5f / it else 1f }
    Column(
        modifier =
            Modifier
                .defaultMinSize(52.dp, minTouchTarget)
                .alpha(if (enabled) 1f else 0.38f)
                .clip(RoundedCornerShape(8.dp))
                .background(if (active) colors.accentSoft else Color.Transparent)
                .then(description?.let { desc -> Modifier.semantics { contentDescription = desc } } ?: Modifier)
                .then(testTag?.let { Modifier.testTag(it) } ?: Modifier)
                .clickable(enabled = enabled, role = Role.Button, onClickLabel = onClickLabel) { onClick() }
                .padding(horizontal = 4.dp, vertical = if (chipDownscale < 1f) 3.dp else 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(16.dp))
        Text(
            label,
            color = contentColor,
            fontSize = (11f * chipDownscale).sp,
            lineHeight = if (chipDownscale < 1f) (13f * chipDownscale).sp else TextUnit.Unspecified,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = if (description != null) Modifier.clearAndSetSemantics {} else Modifier,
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
        if (onTrimCommit != null && clipId.isNotEmpty()) {
            val hasMin = safeHasMinDuration(clipStartUs, clipEndUs, minClipDurationUs)
            val canTrim = !locked && hasMin
            val inTarget = safeTrimInTarget(clipStartUs, clipEndUs, minClipDurationUs, TRIM_STEP_US)
            val outTarget = safeTrimOutTarget(clipStartUs, clipEndUs, minClipDurationUs, TRIM_STEP_US)
            ContextMenuRow("Trim In", StudioIcons.TrimIn, enabled = canTrim, testTag = "contextual_menu_trim_in") {
                commit { onTrimCommit(clipId, inTarget, clipEndUs) }
            }
            ContextMenuRow("Trim Out", StudioIcons.TrimOut, enabled = canTrim, testTag = "contextual_menu_trim_out") {
                commit { onTrimCommit(clipId, clipStartUs, outTarget) }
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
    val menuDownscale = LocalDensity.current.fontScale.let { if (it > 1.5f) 1.5f / it else 1f }
    val alpha = if (enabled) 1f else 0.38f
    DropdownMenuItem(
        text = {
            Text(
                label,
                color = colors.inkPrimary.copy(alpha = alpha),
                fontSize = (12f * menuDownscale).sp,
                lineHeight = if (menuDownscale < 1f) (16f * menuDownscale).sp else TextUnit.Unspecified,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        },
        leadingIcon = {
            Icon(
                icon,
                contentDescription = null,
                tint = colors.inkSecondary.copy(alpha = alpha),
                modifier = Modifier.size(18.dp),
            )
        },
        onClick = onClick,
        enabled = enabled,
        modifier =
            Modifier
                .heightIn(min = if (LocalLargeTouchTargets.current) 48.dp else 44.dp)
                .then(testTag?.let { Modifier.testTag(it) } ?: Modifier),
    )
}
