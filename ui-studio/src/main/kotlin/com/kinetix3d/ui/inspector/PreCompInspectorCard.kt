package com.kinetix3d.ui.inspector

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioCard
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.StudioSwitch
import com.kinetix3d.ui.theme.studioSurfaceClickable
import com.kinetix3d.ui.theme.studioTimecodeStyle
import com.kinetix3d.ui.theme.studioTouchTarget
import java.util.Locale

/** TASK-061 WS-2: single HH:MM:SS.mmm formatter for the pre-comp inspector metadata row. */
internal fun formatTimecodeMs(durationUs: Long): String {
    val totalMs = durationUs.coerceAtLeast(0L) / 1_000L
    val hours = totalMs / 3_600_000L
    val minutes = (totalMs / 60_000L) % 60L
    val seconds = (totalMs / 1_000L) % 60L
    val millis = totalMs % 1_000L
    return String.format(Locale.US, "%02d:%02d:%02d.%03d", hours, minutes, seconds, millis)
}

/** TASK-061 WS-2: pre-comp inspector card with lock-safe actions and a two-tap unpack confirm. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PreCompInspectorCard(
    clipId: String,
    targetCompId: String,
    targetCompName: String?,
    nestedClipCount: Int,
    durationUs: Long,
    nestingDepth: Int,
    collapseTransformations: Boolean,
    isTargetMissing: Boolean,
    cycleOrDepthWarning: String?,
    isLocked: Boolean,
    onToggleCollapse: (Boolean) -> Unit,
    onEnterSubComp: () -> Unit,
    onUnpackPreComp: () -> Unit,
    onLockedAttempt: () -> Unit,
    onRemoveClip: (() -> Unit)? = null,
    enableScroll: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    val lockedBorder = colors.inkMuted.copy(alpha = 0.75f)
    val warningBackground = colors.semanticWarn.copy(alpha = 0.14f)
    var confirmingUnpack by remember(clipId) { mutableStateOf(false) }
    LaunchedEffect(clipId, isLocked, isTargetMissing) { confirmingUnpack = false }
    StudioCard(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("precomp_inspector_card")
                .semantics { if (isLocked) stateDescription = "Locked" },
        containerColor = colors.surfaceElevated,
        contentPadding = PaddingValues(12.dp),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .then(if (enableScroll) Modifier.verticalScroll(rememberScrollState()) else Modifier),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = StudioIcons.Layers,
                    contentDescription = null,
                    tint = colors.accentPrimary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = targetCompName?.ifBlank { targetCompId } ?: targetCompId,
                    color = colors.inkPrimary,
                    fontSize = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(StudioShapeTokens.radiusPill))
                            .background(colors.surfaceControl)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                            .testTag("precomp_depth_badge"),
                ) {
                    Text(text = "D$nestingDepth", color = colors.inkSecondary, fontSize = 10.sp, maxLines = 1)
                }
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = targetCompId,
                    color = colors.inkMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (nestedClipCount == 1) "1 clip" else "$nestedClipCount clips",
                    color = colors.inkSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                )
                Text(
                    text = formatTimecodeMs(durationUs.coerceAtLeast(0L)),
                    style = studioTimecodeStyle(colors.inkSecondary),
                )
            }
            val missingMsg =
                if (!isTargetMissing) {
                    null
                } else if (isLocked) {
                    "Target composition is missing. Unlock the track to remove this clip."
                } else {
                    "Target composition is missing."
                }
            val bannerText = listOfNotNull(cycleOrDepthWarning, missingMsg).joinToString(" ").ifEmpty { null }
            if (bannerText != null) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .background(warningBackground, RoundedCornerShape(StudioShapeTokens.radiusMd))
                            .padding(8.dp)
                            .testTag("precomp_warning_banner"),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = StudioIcons.Warning,
                            contentDescription = null,
                            tint = colors.semanticWarn,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = bannerText,
                            color = colors.semanticWarn,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            maxLines = Int.MAX_VALUE,
                            softWrap = true,
                            modifier = Modifier.testTag("precomp_warning_banner_text"),
                        )
                    }
                    if (isTargetMissing && !isLocked && onRemoveClip != null) {
                        CompactActionButton(
                            text = "Remove Clip",
                            tag = "precomp_remove_missing_button",
                            onClick = onRemoveClip,
                            containerColor = colors.surfaceControl,
                            ink = colors.inkPrimary,
                            borderColor = colors.semanticWarn,
                        )
                    }
                }
            }
            if (isLocked) {
                CompactActionButton(
                    text = "Unlock track",
                    tag = "precomp_unlock_button",
                    onClick = onLockedAttempt,
                    icon = StudioIcons.LockOpen,
                    containerColor = colors.surfaceControl,
                    ink = colors.inkPrimary,
                    borderColor = lockedBorder,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Collapse Transformations",
                    color = colors.inkPrimary,
                    fontSize = 13.sp,
                    maxLines = 2,
                    softWrap = true,
                    modifier = Modifier.weight(1f),
                )
                if (isLocked) {
                    Icon(
                        imageVector = StudioIcons.Lock,
                        contentDescription = null,
                        tint = colors.inkMuted,
                        modifier = Modifier.size(14.dp),
                    )
                }
                Box(contentAlignment = Alignment.Center) {
                    val switchAlpha =
                        if (isLocked && !isTargetMissing && collapseTransformations) 0.62f else 1f
                    val onOff = if (collapseTransformations) "On" else "Off"
                    val switchState = if (isLocked) "Locked, $onOff" else onOff
                    val switchAction =
                        if (isLocked) "Request unlock" else "Toggle Collapse Transformations"
                    StudioSwitch(
                        checked = collapseTransformations,
                        enabled = !isTargetMissing,
                        onCheckedChange = { if (isLocked) onLockedAttempt() else onToggleCollapse(it) },
                        modifier =
                            Modifier
                                .graphicsLayer { alpha = switchAlpha }
                                .testTag("precomp_collapse_switch")
                                .semantics {
                                    contentDescription = "Collapse Transformations"
                                    stateDescription = switchState
                                    if (!isTargetMissing) onClick(label = switchAction, action = null)
                                },
                    )
                    if (isLocked && !isTargetMissing && !collapseTransformations) {
                        Box(
                            modifier =
                                Modifier
                                    .size(width = 36.dp, height = 20.dp)
                                    .border(
                                        1.dp,
                                        lockedBorder,
                                        RoundedCornerShape(StudioShapeTokens.radiusPill),
                                    ).testTag("precomp_collapse_locked_border"),
                        )
                    }
                }
            }
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val fontScale = LocalDensity.current.fontScale
                val stackActions =
                    maxWidth <= 320.dp ||
                        (maxWidth <= 380.dp && fontScale >= 1.15f) ||
                        (maxWidth <= 420.dp && fontScale >= 1.5f)
                val enterEnabled = !isTargetMissing && cycleOrDepthWarning == null
                val unpackEnabled = !isLocked && !isTargetMissing
                if (confirmingUnpack) {
                    ActionPair(
                        stackActions = stackActions,
                        first = {
                            CompactActionButton(
                                text = "Confirm Unpack",
                                tag = "precomp_unpack_confirm_button",
                                onClick = {
                                    confirmingUnpack = false
                                    onUnpackPreComp()
                                },
                                containerColor = if (unpackEnabled) colors.semanticWarn else colors.surfaceControl,
                                ink = if (unpackEnabled) colors.onAccent else colors.inkMuted,
                                alpha = if (unpackEnabled) 1f else 0.45f,
                            )
                        },
                        second = {
                            CompactActionButton(
                                text = "Cancel",
                                tag = "precomp_unpack_cancel_button",
                                onClick = { confirmingUnpack = false },
                                containerColor = colors.surfaceControl,
                                ink = colors.inkPrimary,
                                borderColor = lockedBorder,
                            )
                        },
                    )
                } else {
                    ActionPair(
                        stackActions = stackActions,
                        first = {
                            CompactActionButton(
                                text = "Enter Sub-Comp",
                                tag = "precomp_enter_button",
                                onClick = onEnterSubComp,
                                containerColor = if (enterEnabled) colors.accentPrimary else colors.surfaceControl,
                                ink = if (enterEnabled) colors.onAccent else colors.inkMuted,
                                alpha = if (enterEnabled) 1f else 0.45f,
                            )
                        },
                        second = {
                            CompactActionButton(
                                text = "Unpack Pre-Comp",
                                tag = "precomp_unpack_button",
                                onClick = { confirmingUnpack = true },
                                containerColor = colors.surfaceControl,
                                ink = if (unpackEnabled) colors.inkPrimary else colors.inkMuted,
                                alpha = if (unpackEnabled) 1f else 0.45f,
                                semanticsExtra = { if (isLocked) stateDescription = "Locked" },
                            )
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ActionPair(
    stackActions: Boolean,
    first: @Composable () -> Unit,
    second: @Composable () -> Unit,
) {
    if (stackActions) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            first()
            second()
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(modifier = Modifier.weight(1f)) { first() }
            Box(modifier = Modifier.weight(1f)) { second() }
        }
    }
}

@Composable
private fun CompactActionButton(
    text: String,
    tag: String,
    onClick: () -> Unit,
    containerColor: Color,
    ink: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    borderColor: Color? = null,
    alpha: Float = 1f,
    semanticsExtra: SemanticsPropertyReceiver.() -> Unit = {},
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .graphicsLayer { this.alpha = alpha }
                .studioSurfaceClickable(
                    shape = RoundedCornerShape(StudioShapeTokens.radiusMd),
                    containerColor = containerColor,
                    borderWidth = if (borderColor != null) 1.dp else 0.dp,
                    borderColor = borderColor ?: Color.Transparent,
                    minTouchH = studioTouchTarget(compactDp = 32.dp),
                    enabled = alpha >= 1f,
                    role = Role.Button,
                    innerH = 8.dp,
                    innerV = 4.dp,
                    onClick = onClick,
                ).semantics { semanticsExtra() }
                .testTag(tag),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = ink,
                modifier = Modifier.size(14.dp),
            )
        }
        Text(
            text = text,
            color = ink,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            maxLines = 2,
            softWrap = true,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}
