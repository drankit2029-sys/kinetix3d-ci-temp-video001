/*
 * Kinetix3D Studio — :ui-studio
 * TASK-013B §2.3: darkened interactive Split Mode overlay + merge absorption scrim.
 *
 * Split Mode dims the whole BSP container, isolates TalkBack traversal to its own
 * floating pill, and lets the thumb drag anywhere inside a pane to cut it: a
 * glowing cut-line + live % badge preview the new split before release calls
 * controller.splitPane(paneId, axis, ratio).
 */

package com.kinetix3d.ui.workspace

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioShapeTokens
import kotlin.math.roundToInt

/**
 * Translucent danger scrim over the child that a slide-to-merge drag is about to
 * absorb. The centered pill never wraps (maxLines = 1, softWrap = false) and
 * ellipsizes instead of clipping on 320.dp–360.dp panes or at 1.3x font scale.
 */
@Composable
internal fun BspMergeAbsorptionScrim(visible: Boolean) {
    if (!visible) return
    val colors = LocalKinetixColors.current
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(colors.semanticDanger.copy(alpha = 0.24f)),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .padding(horizontal = 8.dp)
                    .background(
                        colors.surfaceElevated,
                        RoundedCornerShape(StudioShapeTokens.radiusPill),
                    ).padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            Text(
                text = "Release to Merge",
                color = colors.inkPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Darkened, interactive Split Mode. Works on a 1-pane fullscreen root (the old
 * 2-pane minimum trap is gone): touching a pane and dragging past
 * [BSP_SPLIT_MODE_MIN_DRAG_PX] resolves an axis + ratio cut that is previewed with
 * a glowing line and % badge, then applied on release via [WorkspaceBspController.splitPane].
 */
@Composable
internal fun BspSplitModeOverlay(
    root: WorkspaceBspNode,
    controller: WorkspaceBspController,
    containerSizeDp: BspSizeDp,
    minTouchTarget: Dp? = null,
) {
    val colors = LocalKinetixColors.current
    val density = LocalDensity.current
    val formFactor = controller.formFactorState.value
    val cancelHeight =
        minTouchTarget
            ?: when (formFactor) {
                WorkspaceFormFactor.PHONE_LANDSCAPE -> 44.dp
                WorkspaceFormFactor.COMPACT_PORTRAIT -> 44.dp
                else -> 48.dp
            }
    var activeLeaf by remember { mutableStateOf<WorkspaceBspNode.Leaf?>(null) }
    var activeBoundsPx by remember { mutableStateOf<Rect?>(null) }
    var cut by remember { mutableStateOf<BspSplitModeCut?>(null) }
    val focusedLeaf =
        controller.focusedPaneIdState.value?.let { root.findLeaf(it) }
            ?: root.allLeaves().firstOrNull()

    fun splitFocused(axis: BspSplitAxis): Boolean {
        val leaf = focusedLeaf ?: return false
        return controller.splitPane(paneId = leaf.paneId, axis = axis, ratio = 0.5f)
    }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.56f))
                .testTag("bsp_split_mode_overlay")
                .semantics { isTraversalGroup = true },
    ) {
        // Background gesture sibling: full-size drag surface drawn behind the
        // floating pill so thumb jitter while tapping "Cancel" never starts a cut.
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .pointerInput(root, containerSizeDp) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val bounds = root.computeLeafBounds(containerSizeDp)
                            val touchX =
                                down.position.x
                                    .toDp()
                                    .value
                            val touchY =
                                down.position.y
                                    .toDp()
                                    .value
                            val hit =
                                bounds.entries.firstOrNull { (_, b) ->
                                    touchX >= b.leftDp && touchX <= b.rightDp &&
                                        touchY >= b.topDp && touchY <= b.bottomDp
                                } ?: return@awaitEachGesture
                            val leaf = root.findLeaf(hit.key) ?: return@awaitEachGesture
                            val b = hit.value
                            activeLeaf = leaf
                            activeBoundsPx =
                                Rect(
                                    left = b.leftDp.dp.toPx(),
                                    top = b.topDp.dp.toPx(),
                                    right = b.rightDp.dp.toPx(),
                                    bottom = b.bottomDp.dp.toPx(),
                                )
                            val widthPx = b.widthDp.dp.toPx()
                            val heightPx = b.heightDp.dp.toPx()
                            var finalCut: BspSplitModeCut? = null
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                val next =
                                    resolveSplitModeCut(
                                        startX = down.position.x,
                                        startY = down.position.y,
                                        currentX = change.position.x,
                                        currentY = change.position.y,
                                        leafWidthPx = widthPx,
                                        leafHeightPx = heightPx,
                                    )
                                if (next != null) change.consume()
                                finalCut = next
                                cut = next
                            }
                            val resolved = finalCut
                            if (resolved != null) {
                                controller.splitPane(
                                    paneId = leaf.paneId,
                                    axis = resolved.axis,
                                    ratio = resolved.ratio,
                                )
                            }
                            cut = null
                            activeLeaf = null
                            activeBoundsPx = null
                        }
                    },
        )
        // Glowing pane highlight + live cut-line.
        Canvas(Modifier.fillMaxSize()) {
            val b = activeBoundsPx ?: return@Canvas
            val c = cut ?: return@Canvas
            drawRect(
                color = colors.accentPrimary.copy(alpha = 0.14f),
                topLeft = Offset(b.left, b.top),
                size = Size(b.width, b.height),
            )
            drawRect(
                color = colors.accentPrimary,
                topLeft = Offset(b.left, b.top),
                size = Size(b.width, b.height),
                style = Stroke(width = 2.dp.toPx()),
            )
            if (c.axis == BspSplitAxis.HORIZONTAL) {
                val x = b.left + b.width * c.ratio
                drawLine(
                    color = colors.accentPrimary.copy(alpha = 0.35f),
                    start = Offset(x, b.top),
                    end = Offset(x, b.bottom),
                    strokeWidth = 9.dp.toPx(),
                )
                drawLine(
                    color = colors.accentPrimary,
                    start = Offset(x, b.top),
                    end = Offset(x, b.bottom),
                    strokeWidth = 3.dp.toPx(),
                )
            } else {
                val y = b.top + b.height * c.ratio
                drawLine(
                    color = colors.accentPrimary.copy(alpha = 0.35f),
                    start = Offset(b.left, y),
                    end = Offset(b.right, y),
                    strokeWidth = 9.dp.toPx(),
                )
                drawLine(
                    color = colors.accentPrimary,
                    start = Offset(b.left, y),
                    end = Offset(b.right, y),
                    strokeWidth = 3.dp.toPx(),
                )
            }
        }
        // Compact % ratio badge near the cut-line midpoint.
        val b = activeBoundsPx
        val c = cut
        if (b != null && c != null) {
            val first = (c.ratio * 100).roundToInt()
            val badgeX: Float
            val badgeY: Float
            if (c.axis == BspSplitAxis.HORIZONTAL) {
                badgeX = b.left + b.width * c.ratio + with(density) { 8.dp.toPx() }
                badgeY = b.center.y - with(density) { 10.dp.toPx() }
            } else {
                badgeX = b.center.x + with(density) { 8.dp.toPx() }
                badgeY = b.top + b.height * c.ratio - with(density) { 10.dp.toPx() }
            }
            Box(
                modifier =
                    Modifier
                        .offset(x = with(density) { badgeX.toDp() }, y = with(density) { badgeY.toDp() })
                        .background(
                            colors.surfaceElevated,
                            RoundedCornerShape(StudioShapeTokens.radiusPill),
                        ).padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(
                    text = "$first% / ${100 - first}%",
                    color = colors.inkPrimary,
                    style =
                        TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    maxLines = 1,
                )
            }
        }
        // Floating focusable status pill with TalkBack split actions + Cancel.
        // BottomCenter keeps it clear of the Viewport header chip.
        val navBarBottomPx = WindowInsets.navigationBars.getBottom(density)
        val safeHorizontalInsets = WindowInsets.navigationBars.union(WindowInsets.displayCutout)
        val layoutDirection = LocalLayoutDirection.current
        val insetLeftDp = with(density) { safeHorizontalInsets.getLeft(density, layoutDirection).toDp() }
        val insetRightDp = with(density) { safeHorizontalInsets.getRight(density, layoutDirection).toDp() }
        Row(
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(
                        bottom =
                            if (navBarBottomPx > 0) {
                                16.dp + with(density) { navBarBottomPx.toDp() }
                            } else {
                                16.dp
                            },
                    ).absolutePadding(left = 12.dp + insetLeftDp, right = 12.dp + insetRightDp)
                    .background(
                        colors.surfaceElevated,
                        RoundedCornerShape(StudioShapeTokens.radiusPill),
                    ).padding(start = 10.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "Split Mode — Drag any pane",
                modifier =
                    Modifier
                        .weight(1f, fill = false)
                        .focusable()
                        .semantics {
                            contentDescription = "Split Mode — Drag any pane"
                            customActions =
                                listOf(
                                    CustomAccessibilityAction("Split horizontally") {
                                        splitFocused(BspSplitAxis.HORIZONTAL)
                                    },
                                    CustomAccessibilityAction("Split vertically") {
                                        splitFocused(BspSplitAxis.VERTICAL)
                                    },
                                )
                        }.padding(vertical = 10.dp),
                color = colors.inkPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(
                modifier =
                    Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = cancelHeight)
                        .clickable(role = Role.Button) { controller.exitSplitMode() }
                        .semantics { contentDescription = "Cancel split mode" }
                        .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Cancel",
                    color = colors.inkSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
    }
}
