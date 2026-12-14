/*
 * Kinetix3D Studio — :ui-studio
 * TASK-012D §2.2.2: zero-recomp BSP renderer.
 *
 * BspSplitLayout reads the live sash ratio exclusively inside its MeasurePolicy,
 * so dragging a sash invalidates layout only (KinetixRecomp == 0). Sashes are
 * 32.dp in-flow touch corridors with a 4.dp tonal pill; pane headers are
 * borderless OLED bars with a compact pane switcher and width-aware actions.
 */

package com.kinetix3d.ui.workspace

import android.util.Log
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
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
 * Renders the active BSP tree. Reads [WorkspaceBspController.rootState] and the
 * maximize state inside this leaf scope (never from the app root composition).
 */
@Composable
fun WorkspaceBspRenderer(
    controller: WorkspaceBspController,
    modifier: Modifier = Modifier,
    paneContent: @Composable (WorkspaceBspNode.Leaf, Modifier) -> Unit,
) {
    val root = controller.rootState.value
    val formFactor = controller.formFactorState.value
    val maximizedId = controller.maximizedPaneIdState.value
    val maximizedLeaf = maximizedId?.let { root.findLeaf(it) }
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val containerSizeDp = BspSizeDp(maxWidth.value, maxHeight.value)
        if (maximizedLeaf != null) {
            BspLeaf(
                leaf = maximizedLeaf,
                controller = controller,
                containerSizeDp = containerSizeDp,
                paneContent = paneContent,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            BspNode(
                node = root,
                controller = controller,
                formFactor = formFactor,
                containerSizeDp = containerSizeDp,
                paneContent = paneContent,
            )
        }
    }
}

@Composable
private fun BspNode(
    node: WorkspaceBspNode,
    controller: WorkspaceBspController,
    formFactor: WorkspaceFormFactor,
    containerSizeDp: BspSizeDp,
    paneContent: @Composable (WorkspaceBspNode.Leaf, Modifier) -> Unit,
) {
    when (node) {
        is WorkspaceBspNode.Leaf -> {
            BspLeaf(
                leaf = node,
                controller = controller,
                containerSizeDp = containerSizeDp,
                paneContent = paneContent,
                modifier = Modifier.fillMaxSize(),
            )
        }

        is WorkspaceBspNode.Split -> {
            var containerAxisPx by remember(node.splitId, node.axis) { mutableFloatStateOf(0f) }
            BspSplitLayout(
                split = node,
                controller = controller,
                containerSizeDp = containerSizeDp,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .onSizeChanged { sz ->
                            containerAxisPx =
                                if (node.axis == BspSplitAxis.HORIZONTAL) {
                                    sz.width.toFloat()
                                } else {
                                    sz.height.toFloat()
                                }
                        },
                first = {
                    BspNode(node.first, controller, formFactor, containerSizeDp, paneContent)
                },
                sash = {
                    BspSashHandle(
                        split = node,
                        controller = controller,
                        formFactor = formFactor,
                        containerSizeDp = containerSizeDp,
                        containerAxisPx = containerAxisPx,
                    )
                },
                second = {
                    BspNode(node.second, controller, formFactor, containerSizeDp, paneContent)
                },
            )
        }
    }
}

/**
 * Ratio-aware split: the live ratio is read ONLY inside the measure policy, so
 * 60fps sash drags never recompose (KinetixRecomp == 0).
 */
@Composable
private fun BspSplitLayout(
    split: WorkspaceBspNode.Split,
    controller: WorkspaceBspController,
    containerSizeDp: BspSizeDp,
    modifier: Modifier,
    first: @Composable () -> Unit,
    sash: @Composable () -> Unit,
    second: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val sashTouchPx = with(density) { BSP_SASH_TOUCH_DP.dp.roundToPx() }
    Layout(
        modifier = modifier,
        content = {
            first()
            sash()
            second()
        },
    ) { measurables, constraints ->
        val ratio =
            controller
                .sashRatioState(split.splitId, split.ratio)
                .floatValue
                .coerceIn(BSP_MIN_RATIO, BSP_MAX_RATIO)
        val firstMeasurable = measurables[0]
        val sashMeasurable = measurables[1]
        val secondMeasurable = measurables[2]
        when (split.axis) {
            BspSplitAxis.HORIZONTAL -> {
                val available = (constraints.maxWidth - sashTouchPx).coerceAtLeast(1)
                val firstWidth = (available * ratio).roundToInt().coerceIn(0, available)
                val secondWidth = (available - firstWidth).coerceAtLeast(0)
                val firstPlaceable = firstMeasurable.measure(Constraints.fixed(firstWidth, constraints.maxHeight))
                val sashPlaceable = sashMeasurable.measure(Constraints.fixed(sashTouchPx, constraints.maxHeight))
                val secondPlaceable = secondMeasurable.measure(Constraints.fixed(secondWidth, constraints.maxHeight))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    firstPlaceable.placeRelative(0, 0)
                    sashPlaceable.placeRelative(firstWidth, 0)
                    secondPlaceable.placeRelative(firstWidth + sashTouchPx, 0)
                }
            }

            BspSplitAxis.VERTICAL -> {
                val available = (constraints.maxHeight - sashTouchPx).coerceAtLeast(1)
                val firstHeight = (available * ratio).roundToInt().coerceIn(0, available)
                val secondHeight = (available - firstHeight).coerceAtLeast(0)
                val firstPlaceable = firstMeasurable.measure(Constraints.fixed(constraints.maxWidth, firstHeight))
                val sashPlaceable = sashMeasurable.measure(Constraints.fixed(constraints.maxWidth, sashTouchPx))
                val secondPlaceable = secondMeasurable.measure(Constraints.fixed(constraints.maxWidth, secondHeight))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    firstPlaceable.placeRelative(0, 0)
                    sashPlaceable.placeRelative(0, firstHeight)
                    secondPlaceable.placeRelative(0, firstHeight + sashTouchPx)
                }
            }
        }
    }
}

/** Sleek tonal OLED sash: 32.dp corridor, 4.dp pill, drag + double-tap reset + telemetry. */
@Composable
private fun BspSashHandle(
    split: WorkspaceBspNode.Split,
    controller: WorkspaceBspController,
    formFactor: WorkspaceFormFactor,
    containerSizeDp: BspSizeDp,
    containerAxisPx: Float,
) {
    val colors = LocalKinetixColors.current
    val horizontal = split.axis == BspSplitAxis.HORIZONTAL
    var dragging by remember { mutableStateOf(false) }
    val pillColorState =
        animateColorAsState(
            targetValue = if (dragging) colors.accentPrimary else colors.inkMuted,
            animationSpec =
                studioMotionSpec(
                    androidx.compose.animation.core
                        .tween(StudioMotion.SHORT_MS),
                ),
            label = "bspSashPill",
        )
    val sashCoordsRef = remember { arrayOfNulls<LayoutCoordinates>(1) }
    var lastTelemetry by remember { mutableStateOf("") }
    val currentController by rememberUpdatedState(controller)
    val currentContainerSize by rememberUpdatedState(containerSizeDp)
    val currentContainerAxisPx by rememberUpdatedState(containerAxisPx)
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
                    customActions =
                        listOf(
                            CustomAccessibilityAction("Reset split ratio") {
                                currentController.resetSplitRatio(split.splitId)
                                true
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
                    val ratio =
                        currentController.sashRatioState(split.splitId, split.ratio).floatValue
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
                    var lastTapUpMillis = 0L
                    var lastTapPos = Offset.Zero
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var dragStarted = false
                        var total = Offset.Zero
                        var upPos = down.position
                        var upTime = 0L
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                upPos = change.position
                                upTime = change.uptimeMillis
                                break
                            }
                            val delta = change.positionChange()
                            total += delta
                            if (!dragStarted && total.getDistance() > viewConfiguration.touchSlop) {
                                dragStarted = true
                                dragging = true
                            }
                            if (dragStarted) {
                                change.consume()
                                val deltaPx = if (horizontal) delta.x else delta.y
                                val ratioDelta =
                                    computeBspSashRatioDelta(
                                        deltaPx = deltaPx,
                                        containerAxisPx = currentContainerAxisPx,
                                        sashTouchPx = BSP_SASH_TOUCH_DP.dp.toPx(),
                                    )
                                val current =
                                    currentController
                                        .sashRatioState(split.splitId, split.ratio)
                                        .floatValue
                                currentController.updateLiveSashRatio(
                                    split.splitId,
                                    current + ratioDelta,
                                    currentContainerSize,
                                )
                            }
                        }
                        if (dragStarted) {
                            dragging = false
                            lastTapUpMillis = 0L
                            currentController.commitSashRatio(split.splitId, currentContainerSize)
                        } else {
                            val elapsed = upTime - lastTapUpMillis
                            val tapDistance = (upPos - lastTapPos).getDistance()
                            if (lastTapUpMillis > 0L &&
                                elapsed in 0L..viewConfiguration.doubleTapTimeoutMillis &&
                                tapDistance <= viewConfiguration.touchSlop * 2f
                            ) {
                                currentController.resetSplitRatio(split.splitId)
                                lastTapUpMillis = 0L
                            } else {
                                lastTapUpMillis = upTime
                                lastTapPos = upPos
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
                        androidx.compose.foundation.shape
                            .RoundedCornerShape(StudioShapeTokens.radiusPill),
                    ),
        )
    }
}

/** Borderless OLED pane chrome with a compact switcher and width-aware actions. */
@Composable
private fun BspLeaf(
    leaf: WorkspaceBspNode.Leaf,
    controller: WorkspaceBspController,
    containerSizeDp: BspSizeDp,
    paneContent: @Composable (WorkspaceBspNode.Leaf, Modifier) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    Column(
        modifier =
            modifier
                .background(colors.canvas)
                .semantics(mergeDescendants = false) { contentDescription = leaf.type.displayTitle },
    ) {
        if (leaf.type != WorkspacePaneType.VIEWPORT) {
            BspPaneHeader(leaf = leaf, controller = controller)
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            paneContent(leaf, Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun BspPaneHeader(
    leaf: WorkspaceBspNode.Leaf,
    controller: WorkspaceBspController,
) {
    val colors = LocalKinetixColors.current
    BoxWithConstraints(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(36.dp)
                .background(colors.surfaceChrome),
    ) {
        val paneWidth = maxWidth
        val wideActions = paneWidth >= 340.dp
        var switcherOpen by remember { mutableStateOf(false) }
        var overflowOpen by remember { mutableStateOf(false) }
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                Row(
                    modifier =
                        Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 36.dp)
                            .background(
                                colors.surfaceControl,
                                androidx.compose.foundation.shape
                                    .RoundedCornerShape(StudioShapeTokens.radiusSm),
                            ).clickable { switcherOpen = true }
                            .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = StudioIcons.WorkspaceGrid,
                        contentDescription = null,
                        tint = colors.inkSecondary,
                        modifier = Modifier.width(14.dp).height(14.dp),
                    )
                    Text(
                        text = leaf.type.shortLabel,
                        color = colors.inkPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Icon(
                        imageVector = StudioIcons.ChevronDown,
                        contentDescription = "Switch pane",
                        tint = colors.inkMuted,
                        modifier = Modifier.width(14.dp).height(14.dp),
                    )
                }
                DropdownMenu(expanded = switcherOpen, onDismissRequest = { switcherOpen = false }) {
                    WorkspacePaneType.entries.forEach { type ->
                        DropdownMenuItem(
                            text = { Text(type.displayTitle) },
                            onClick = {
                                switcherOpen = false
                                controller.swapPaneType(leaf.paneId, type)
                            },
                        )
                    }
                }
            }
            androidx.compose.foundation.layout
                .Spacer(Modifier.weight(1f))
            if (wideActions) {
                BspHeaderAction(
                    icon = StudioIcons.SplitHorizontal,
                    label = "Split horizontally",
                ) { controller.splitPane(leaf.paneId, BspSplitAxis.HORIZONTAL) }
                BspHeaderAction(
                    icon = StudioIcons.SplitVertical,
                    label = "Split vertically",
                ) { controller.splitPane(leaf.paneId, BspSplitAxis.VERTICAL) }
                val maximized = controller.maximizedPaneIdState.value == leaf.paneId
                BspHeaderAction(
                    icon = if (maximized) StudioIcons.FullscreenExit else StudioIcons.Fullscreen,
                    label = if (maximized) "Restore pane" else "Maximize pane",
                ) { controller.toggleMaximizePane(leaf.paneId) }
                BspHeaderAction(
                    icon = StudioIcons.JoinPane,
                    label = "Join pane",
                ) { controller.joinPane(leaf.paneId) }
            } else {
                Box {
                    BspHeaderAction(
                        icon = StudioIcons.MoreVert,
                        label = "Pane actions",
                    ) { overflowOpen = true }
                    DropdownMenu(expanded = overflowOpen, onDismissRequest = { overflowOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("Split horizontally") },
                            onClick = {
                                overflowOpen = false
                                controller.splitPane(leaf.paneId, BspSplitAxis.HORIZONTAL)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Split vertically") },
                            onClick = {
                                overflowOpen = false
                                controller.splitPane(leaf.paneId, BspSplitAxis.VERTICAL)
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (controller.maximizedPaneIdState.value == leaf.paneId) {
                                        "Restore pane"
                                    } else {
                                        "Maximize pane"
                                    },
                                )
                            },
                            onClick = {
                                overflowOpen = false
                                controller.toggleMaximizePane(leaf.paneId)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Join pane") },
                            onClick = {
                                overflowOpen = false
                                controller.joinPane(leaf.paneId)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BspHeaderAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    Box(
        modifier =
            Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 36.dp)
                .clickable { onClick() }
                .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.inkSecondary,
            modifier = Modifier.width(16.dp).height(16.dp),
        )
    }
}
