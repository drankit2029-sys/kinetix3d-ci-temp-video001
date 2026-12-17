/*
 * Kinetix3D Studio — :ui-studio
 * TASK-013B §2.2: zero-recomp 1:1 root-coordinate sash handle.
 *
 * Drags are anchored in root coordinates (never the moving sash's local space),
 * so the thumb tracks the finger exactly while the split's own measured axis
 * pixels supply the denominator. Crossing the slide-to-merge thresholds fires a
 * haptic tick and previews the collapsing child; releasing merges or commits.
 */

package com.kinetix3d.ui.workspace

import android.util.Log
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioMotion
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioMotionSpec
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Converts a sash drag delta in px into a split-ratio delta using the parent
 * split container's axis pixel size. Non-finite inputs return 0f; tiny/zero
 * containers clamp the available track to 1px to avoid divide-by-zero or
 * sign flips.
 */
internal fun computeBspSashRatioDelta(
    deltaPx: Float,
    containerAxisPx: Float,
    sashTouchPx: Float,
): Float {
    if (!deltaPx.isFinite() || !containerAxisPx.isFinite() || !sashTouchPx.isFinite()) return 0f
    val available = (containerAxisPx - sashTouchPx).coerceAtLeast(1f)
    return deltaPx / available
}

/**
 * Sleek tonal OLED sash: 32.dp corridor, 4.dp pill, 1:1 root-coordinate drag,
 * slide-to-merge preview, tap-pill Split | Merge menu and TalkBack actions.
 *
 * Mutates only [WorkspaceBspController.sashRatioState] float values while
 * dragging, so 60fps drags perform zero composition (KinetixRecomp == 0).
 */
@Composable
internal fun BspSashHandle(
    split: WorkspaceBspNode.Split,
    controller: WorkspaceBspController,
    formFactor: WorkspaceFormFactor,
    containerSizeDp: BspSizeDp,
    splitAxisPxRef: FloatArray,
    canSplitMore: Boolean,
) {
    val colors = LocalKinetixColors.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val horizontal = split.axis == BspSplitAxis.HORIZONTAL
    var dragging by remember { mutableStateOf(false) }
    var pillMenuOpen by remember { mutableStateOf(false) }
    val mergePreviewTarget = controller.mergePreviewTargetState.value
    val pillColorState =
        animateColorAsState(
            targetValue =
                when {
                    mergePreviewTarget?.splitId == split.splitId -> colors.semanticDanger
                    dragging -> colors.accentPrimary
                    else -> colors.inkMuted
                },
            animationSpec = studioMotionSpec(tween(StudioMotion.SHORT_MS)),
            label = "bspSashPill",
        )
    val sashCoordsRef = remember { arrayOfNulls<LayoutCoordinates>(1) }
    var lastTelemetry by remember { mutableStateOf("") }
    val currentController by rememberUpdatedState(controller)
    val currentContainerSize by rememberUpdatedState(containerSizeDp)
    val currentSplit by rememberUpdatedState(split)
    val sashTouchPx = with(density) { BSP_SASH_TOUCH_DP.dp.toPx() }
    val fallbackAxisPx =
        with(density) {
            if (horizontal) {
                containerSizeDp.widthDp.dp.toPx()
            } else {
                containerSizeDp.heightDp.dp.toPx()
            }
        }
    val sashModifier =
        if (horizontal) {
            Modifier.width(BSP_SASH_TOUCH_DP.dp).fillMaxHeight()
        } else {
            Modifier.fillMaxWidth().height(BSP_SASH_TOUCH_DP.dp)
        }
    Box(
        modifier =
            sashModifier
                .background(colors.surfaceChrome)
                .semantics {
                    contentDescription = "Resize split pane"
                    val ratio = currentController.sashRatioState(split.splitId, split.ratio).floatValue
                    progressBarRangeInfo = ProgressBarRangeInfo(ratio, BSP_MIN_RATIO..BSP_MAX_RATIO)
                    setProgress { target ->
                        currentController.updateLiveSashRatio(
                            split.splitId,
                            target,
                            currentContainerSize,
                        )
                        currentController.commitSashRatio(split.splitId, currentContainerSize)
                        true
                    }
                    onClick(label = "Open split and merge menu") {
                        pillMenuOpen = true
                        true
                    }
                    customActions =
                        listOf(
                            CustomAccessibilityAction("Reset split ratio") {
                                currentController.resetSplitRatio(split.splitId)
                                true
                            },
                            CustomAccessibilityAction("Merge panes") {
                                currentController.mergeSplitCollapse(
                                    split.splitId,
                                    keepFirst = resolvePreferredMergeKeepFirst(currentSplit),
                                )
                            },
                        )
                }.onGloballyPositioned { coords ->
                    sashCoordsRef[0] = coords
                    val root = currentController.rootState.value
                    val bounds = root.computeLeafBounds(currentContainerSize)

                    fun rectOf(type: WorkspacePaneType): String {
                        val entry =
                            bounds.entries
                                .firstOrNull { (paneId, _) ->
                                    root.findLeaf(paneId)?.type == type
                                }?.value ?: return "none"
                        return String.format(
                            Locale.US,
                            "%d,%d,%d,%d",
                            entry.leftDp.roundToInt(),
                            entry.topDp.roundToInt(),
                            entry.widthDp.roundToInt(),
                            entry.heightDp.roundToInt(),
                        )
                    }

                    val pos = coords.positionOnScreen()
                    val sashX = (pos.x + coords.size.width / 2f).roundToInt()
                    val sashY = (pos.y + coords.size.height / 2f).roundToInt()
                    val ratio = currentController.sashRatioState(split.splitId, split.ratio).floatValue
                    val message =
                        "event=layout formFactor=${formFactor.name} leaves=${root.leafCount()} " +
                            "viewportRect=${rectOf(WorkspacePaneType.VIEWPORT)} " +
                            "timelineRect=${rectOf(WorkspacePaneType.TIMELINE)} " +
                            "splitId=${split.splitId} axis=${split.axis.name} " +
                            "sashX=$sashX sashY=$sashY ratio=${String.format(Locale.US, "%.4f", ratio)}"
                    if (message != lastTelemetry) {
                        lastTelemetry = message
                        runCatching { Log.i("KinetixBspLayout", message) }
                    }
                }.pointerInput(split.splitId, horizontal) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startRoot =
                            sashCoordsRef[0]
                                ?.takeIf { it.isAttached }
                                ?.localToRoot(down.position) ?: down.position
                        val startRatio =
                            currentController
                                .sashRatioState(split.splitId, split.ratio)
                                .floatValue
                        var dragStarted = false
                        var total = Offset.Zero
                        var lastMergeTarget: BspMergePreviewTarget? = null
                        var gestureCompleted = false
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                total += change.positionChange()
                                if (!dragStarted && total.getDistance() > viewConfiguration.touchSlop) {
                                    dragStarted = true
                                    dragging = true
                                }
                                if (dragStarted) {
                                    change.consume()
                                    val curRoot =
                                        sashCoordsRef[0]
                                            ?.takeIf { it.isAttached }
                                            ?.localToRoot(change.position) ?: change.position
                                    val totalRootDeltaPx =
                                        if (horizontal) curRoot.x - startRoot.x else curRoot.y - startRoot.y
                                    val rawRatio =
                                        computeRootCoordSashRatio(
                                            startRatio = startRatio,
                                            totalRootDeltaPx = totalRootDeltaPx,
                                            splitAxisPx = splitAxisPxRef[0].takeIf { it > 1f } ?: fallbackAxisPx,
                                            sashTouchPx = sashTouchPx,
                                        )
                                    val mergeTarget = resolveSlideToMergeTarget(split.splitId, rawRatio)
                                    if (mergeTarget != lastMergeTarget) {
                                        if (mergeTarget != null) {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        }
                                        lastMergeTarget = mergeTarget
                                        currentController.updateMergePreviewTarget(mergeTarget)
                                    }
                                    currentController.updateLiveSashRatio(
                                        split.splitId,
                                        rawRatio,
                                        currentContainerSize,
                                    )
                                }
                            }
                            if (dragStarted) {
                                dragging = false
                                val mergeTarget = lastMergeTarget
                                if (mergeTarget != null) {
                                    currentController.mergeSplitCollapse(
                                        split.splitId,
                                        keepFirst = !mergeTarget.collapseFirst,
                                    )
                                } else {
                                    currentController.commitSashRatio(split.splitId, currentContainerSize)
                                }
                            } else {
                                pillMenuOpen = true
                            }
                            currentController.updateMergePreviewTarget(null)
                            gestureCompleted = true
                        } finally {
                            if (!gestureCompleted) {
                                if (dragStarted) {
                                    dragging = false
                                    currentController.commitSashRatio(split.splitId, currentContainerSize)
                                }
                                currentController.updateMergePreviewTarget(null)
                            }
                        }
                    }
                },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .let { if (horizontal) it.width(4.dp).height(32.dp) else it.width(32.dp).height(4.dp) }
                    .background(
                        pillColorState.value,
                        RoundedCornerShape(StudioShapeTokens.radiusPill),
                    ),
        )
        DropdownMenu(expanded = pillMenuOpen, onDismissRequest = { pillMenuOpen = false }) {
            DropdownMenuItem(
                text = {
                    Text(
                        text = "Split",
                        color = colors.inkPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = StudioIcons.SplitVertical,
                        contentDescription = "Split pane",
                        tint = if (canSplitMore) colors.inkSecondary else colors.inkMuted,
                        modifier = Modifier.width(16.dp).height(16.dp),
                    )
                },
                enabled = canSplitMore,
                onClick = {
                    pillMenuOpen = false
                    currentController.enterSplitMode()
                },
            )
            DropdownMenuItem(
                text = {
                    Text(
                        text = "Merge",
                        color = colors.inkPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = StudioIcons.JoinPane,
                        contentDescription = "Merge panes",
                        tint = colors.inkSecondary,
                        modifier = Modifier.width(16.dp).height(16.dp),
                    )
                },
                onClick = {
                    pillMenuOpen = false
                    currentController.mergeSplitCollapse(
                        split.splitId,
                        keepFirst = resolvePreferredMergeKeepFirst(currentSplit),
                    )
                },
            )
        }
    }
}
