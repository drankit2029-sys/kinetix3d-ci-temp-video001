/*
 * Kinetix3D Studio — :ui-studio
 * Non-modal Portrait inspector half-sheet: docked bottom overlay with zero
 * scrim, drag-down dismissal, single-owner compact 4-pill header (pin + close),
 * dynamic height capped below the viewport scrubber, IME/navigation-bar
 * clearance and LIFO BackHandler dismissal.
 */

package com.kinetix3d.ui.inspector

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioMotion
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioMotionSpec

/** The 4 canonical inspector pills: FX Stack | Transform | Color / Mask | 3D / GLSL. */
internal val InspectorPillLabels = listOf("FX Stack", "Transform", "Color / Mask", "3D / GLSL")

/**
 * Non-modal Portrait inspector overlay. The sheet is bottom-aligned in a
 * transparent full-size box (zero scrim) so the live Viewport above stays
 * fully interactive.
 *
 * @param rootMaxHeightDp un-padded edge-to-edge root height (`maxHeight` of the app's
 *   outer `BoxWithConstraints`), never `LocalConfiguration.screenHeightDp`.
 * @param viewportBottomPx bottom edge of the live preview bounds; the sheet is capped
 *   below the viewport scrubber while keeping a 220.dp usability floor.
 * @param content caller-owned inspector body (mounted with `showHeader = false`).
 */
@Composable
internal fun InspectorHalfSheetHost(
    visible: Boolean,
    onDismiss: () -> Unit,
    rootMaxHeightDp: Dp,
    modifier: Modifier = Modifier,
    viewportBottomPx: Int = 0,
    selectedTab: Int = 0,
    onTabSelected: (Int) -> Unit = {},
    isPinned: Boolean = false,
    onPinToggle: () -> Unit = {},
    isLocked: Boolean = false,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val colors = LocalKinetixColors.current
    val density = LocalDensity.current
    val viewportBottomDp = with(density) { viewportBottomPx.toDp() }
    val maxSheetHeightDp =
        minOf(
            rootMaxHeightDp * 0.50f,
            (rootMaxHeightDp - viewportBottomDp).coerceAtLeast(220.dp),
        )
    val navigationBarBottom = WindowInsets.navigationBars.getBottom(density)
    val sheetShape =
        RoundedCornerShape(
            topStart = StudioShapeTokens.radiusLg,
            topEnd = StudioShapeTokens.radiusLg,
        )
    var dragOffsetPx by remember { mutableFloatStateOf(0f) }
    val dismissThresholdPx = with(density) { 72.dp.toPx() }

    BackHandler(enabled = visible) { onDismiss() }

    Box(modifier = modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = visible,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter =
                slideInVertically(
                    animationSpec =
                        studioMotionSpec(tween(StudioMotion.SHEET_IN_MS, easing = StudioMotion.EnterEasing)),
                    initialOffsetY = { it },
                ),
            exit =
                slideOutVertically(
                    animationSpec =
                        studioMotionSpec(tween(StudioMotion.SHEET_OUT_MS, easing = StudioMotion.ExitEasing)),
                    targetOffsetY = { it },
                ),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = maxSheetHeightDp)
                        .graphicsLayer { translationY = dragOffsetPx }
                        .clip(sheetShape)
                        .background(colors.surfaceElevated, sheetShape)
                        .then(
                            if (navigationBarBottom > 0) {
                                Modifier.windowInsetsPadding(
                                    WindowInsets.navigationBars.only(WindowInsetsSides.Bottom),
                                )
                            } else {
                                Modifier
                            },
                        ).imePadding()
                        .semantics { testTagsAsResourceId = true }
                        .testTag("inspector_half_sheet"),
            ) {
                // Drag-down dismissal handle (>= 44.dp touch target, tonal pill only).
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .pointerInput(visible) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) break
                                        dragOffsetPx =
                                            (change.position.y - down.position.y).coerceAtLeast(0f)
                                        change.consume()
                                    }
                                    if (dragOffsetPx > dismissThresholdPx) {
                                        dragOffsetPx = 0f
                                        onDismiss()
                                    } else {
                                        dragOffsetPx = 0f
                                    }
                                }
                            },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .width(36.dp)
                                .height(4.dp)
                                .clip(RoundedCornerShape(StudioShapeTokens.radiusPill))
                                .background(colors.inkMuted),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    InspectorHalfSheetPills(
                        selectedTab = selectedTab,
                        onTabSelected = onTabSelected,
                        modifier = Modifier.weight(1f),
                    )
                    InspectorPinButton(
                        isPinned = isPinned,
                        onPinToggle = onPinToggle,
                        modifier = Modifier.testTag("inspector_pin_button"),
                    )
                    ObsidianIconButton(
                        icon = StudioIcons.Close,
                        contentDescription = "Close Inspector",
                        onClick = onDismiss,
                        minTouchTarget = 44.dp,
                        tint = colors.inkSecondary,
                        modifier = Modifier.testTag("inspector_half_sheet_close"),
                    )
                }
                if (isLocked) {
                    InspectorLockedTrackBanner(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                }
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    content = content,
                )
            }
        }
    }
}

/** Horizontally scrollable 4-pill switcher: 28.dp–32.dp visual chips in >= 44.dp targets. */
@Composable
private fun InspectorHalfSheetPills(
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
            val isSelected = index == selectedTab
            Box(
                modifier =
                    Modifier
                        .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                        .clickable(role = Role.Tab) { onTabSelected(index) }
                        .semantics {
                            selected = isSelected
                            contentDescription = label
                        }.testTag("inspector_half_sheet_pill_$index"),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier =
                        Modifier
                            .heightIn(min = 28.dp)
                            .clip(RoundedCornerShape(StudioShapeTokens.radiusPill))
                            .background(if (isSelected) colors.accentSoft else colors.surfaceControl)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        color = if (isSelected) colors.accentPrimary else colors.inkSecondary,
                        fontSize = 11.sp,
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

/** >= 44.dp pin/unpin toggle pinned at the trailing end of the header row. */
@Composable
private fun InspectorPinButton(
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
                },
        contentAlignment = Alignment.Center,
    ) {
        PinGlyph(pinned = isPinned, tint = if (isPinned) colors.accentPrimary else colors.inkSecondary)
    }
}

/** Hand-drawn pushpin glyph (no Unicode chrome characters, no extended icon pack). */
@Composable
private fun PinGlyph(
    pinned: Boolean,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier.size(18.dp)) {
        val w = size.width
        val h = size.height
        val headRadius = w * 0.24f
        val headCenter = Offset(w / 2f, h * 0.30f)
        val body =
            Path().apply {
                moveTo(w / 2f - headRadius * 0.85f, h * 0.44f)
                lineTo(w / 2f + headRadius * 0.85f, h * 0.44f)
                lineTo(w / 2f, h * 0.76f)
                close()
            }
        drawPath(body, color = tint)
        drawLine(
            color = tint,
            start = Offset(w / 2f, h * 0.74f),
            end = Offset(w / 2f, h * 0.94f),
            strokeWidth = w * 0.12f,
        )
        if (pinned) {
            drawCircle(color = tint, radius = headRadius, center = headCenter)
        } else {
            drawCircle(
                color = tint,
                radius = headRadius,
                center = headCenter,
                style = Stroke(width = w * 0.10f),
            )
        }
    }
}
