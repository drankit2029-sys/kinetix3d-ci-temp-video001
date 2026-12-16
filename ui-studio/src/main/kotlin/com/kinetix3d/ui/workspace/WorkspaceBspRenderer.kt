/*
 * Kinetix3D Studio — :ui-studio
 * TASK-012D §2.2.2 / TASK-013B §2.1: zero-recomp BSP renderer.
 *
 * BspSplitLayout reads the live sash ratio exclusively inside its MeasurePolicy,
 * so dragging a sash invalidates layout only (KinetixRecomp == 0). Sashes are
 * 32.dp in-flow touch corridors (BspSashHandle); every pane renders the same
 * borderless adaptive BspPaneHeader with a compact pane switcher.
 */

package com.kinetix3d.ui.workspace

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import kotlin.math.roundToInt

/**
 * Renders the active BSP tree. Reads [WorkspaceBspController.rootState] and the
 * maximize state inside this leaf scope (never from the app root composition).
 */
@Composable
fun WorkspaceBspRenderer(
    controller: WorkspaceBspController,
    modifier: Modifier = Modifier,
    headerActions: (@Composable RowScope.(WorkspaceBspNode.Leaf) -> Unit)? = null,
    hoistViewportSwitcher: Boolean = false,
    paneContent: @Composable (WorkspaceBspNode.Leaf, Modifier) -> Unit,
) {
    val root = controller.rootState.value
    val formFactor = controller.formFactorState.value
    val maximizedId = controller.maximizedPaneIdState.value
    val maximizedLeaf = maximizedId?.let { root.findLeaf(it) }
    val splitModeActive = controller.splitModeActiveState.value
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val containerSizeDp = BspSizeDp(maxWidth.value, maxHeight.value)
        // Split Mode isolates TalkBack / Switch Access to the overlay: the whole
        // underlying pane subtree is stripped from the active semantics tree.
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .then(
                        if (splitModeActive) {
                            Modifier.clearAndSetSemantics {}
                        } else {
                            Modifier
                        },
                    ),
        ) {
            if (maximizedLeaf != null) {
                BspLeaf(
                    leaf = maximizedLeaf,
                    controller = controller,
                    containerSizeDp = containerSizeDp,
                    paneContent = paneContent,
                    headerActions = headerActions,
                    hoistViewportSwitcher = hoistViewportSwitcher,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                BspNode(
                    node = root,
                    controller = controller,
                    formFactor = formFactor,
                    containerSizeDp = containerSizeDp,
                    paneContent = paneContent,
                    headerActions = headerActions,
                    hoistViewportSwitcher = hoistViewportSwitcher,
                )
            }
        }
        if (splitModeActive) {
            BspSplitModeOverlay(
                root = root,
                controller = controller,
                containerSizeDp = containerSizeDp,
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
    headerActions: (@Composable RowScope.(WorkspaceBspNode.Leaf) -> Unit)? = null,
    hoistViewportSwitcher: Boolean = false,
) {
    when (node) {
        is WorkspaceBspNode.Leaf -> {
            BspLeaf(
                leaf = node,
                controller = controller,
                containerSizeDp = containerSizeDp,
                paneContent = paneContent,
                headerActions = headerActions,
                hoistViewportSwitcher = hoistViewportSwitcher,
                modifier = Modifier.fillMaxSize(),
            )
        }

        is WorkspaceBspNode.Split -> {
            val splitAxisPxRef = remember(node.splitId) { FloatArray(1) }
            BspSplitLayout(
                split = node,
                controller = controller,
                splitAxisPxRef = splitAxisPxRef,
                modifier = Modifier.fillMaxSize(),
                first = {
                    Box(Modifier.fillMaxSize()) {
                        BspNode(
                            node.first,
                            controller,
                            formFactor,
                            containerSizeDp,
                            paneContent,
                            headerActions,
                            hoistViewportSwitcher,
                        )
                        BspMergeAbsorptionScrim(
                            visible =
                                controller.mergePreviewTargetState.value?.let {
                                    it.splitId == node.splitId && it.collapseFirst
                                } == true,
                        )
                    }
                },
                sash = {
                    BspSashHandle(
                        split = node,
                        controller = controller,
                        formFactor = formFactor,
                        containerSizeDp = containerSizeDp,
                        splitAxisPxRef = splitAxisPxRef,
                        canSplitMore = controller.rootState.value.leafCount() < BSP_MAX_LEAVES,
                    )
                },
                second = {
                    Box(Modifier.fillMaxSize()) {
                        BspNode(
                            node.second,
                            controller,
                            formFactor,
                            containerSizeDp,
                            paneContent,
                            headerActions,
                            hoistViewportSwitcher,
                        )
                        BspMergeAbsorptionScrim(
                            visible =
                                controller.mergePreviewTargetState.value?.let {
                                    it.splitId == node.splitId && !it.collapseFirst
                                } == true,
                        )
                    }
                },
            )
        }
    }
}

/**
 * Ratio-aware split: the live ratio is read ONLY inside the measure policy, so
 * 60fps sash drags never recompose (KinetixRecomp == 0). [splitAxisPxRef] receives
 * this split's own measured axis pixels for the 1:1 root-coordinate drag denominator.
 */
@Composable
private fun BspSplitLayout(
    split: WorkspaceBspNode.Split,
    controller: WorkspaceBspController,
    splitAxisPxRef: FloatArray,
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
        splitAxisPxRef[0] =
            if (split.axis == BspSplitAxis.HORIZONTAL) {
                constraints.maxWidth.toFloat()
            } else {
                constraints.maxHeight.toFloat()
            }
        val ratio =
            controller
                .sashRatioState(split.splitId, split.ratio)
                .floatValue
                .coerceIn(BSP_LIVE_DRAG_MIN_RATIO, BSP_LIVE_DRAG_MAX_RATIO)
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

/** Borderless OLED pane chrome: standardized header on ALL seven pane types. */
@Composable
private fun BspLeaf(
    leaf: WorkspaceBspNode.Leaf,
    controller: WorkspaceBspController,
    containerSizeDp: BspSizeDp,
    paneContent: @Composable (WorkspaceBspNode.Leaf, Modifier) -> Unit,
    modifier: Modifier = Modifier,
    headerActions: (@Composable RowScope.(WorkspaceBspNode.Leaf) -> Unit)? = null,
    hoistViewportSwitcher: Boolean = false,
) {
    val colors = LocalKinetixColors.current
    Column(
        modifier =
            modifier
                .background(colors.canvas)
                .semantics(mergeDescendants = false) { contentDescription = leaf.type.displayTitle },
    ) {
        // VIEWPORT with a hoisted switcher renders no internal header row at all:
        // StudioViewportContainer mounts BspPaneSwitcherChip above KinetixRenderView.
        if (!(leaf.type == WorkspacePaneType.VIEWPORT && hoistViewportSwitcher)) {
            BspPaneHeader(leaf = leaf, controller = controller, headerActions = headerActions)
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
    headerActions: (@Composable RowScope.(WorkspaceBspNode.Leaf) -> Unit)? = null,
) {
    val colors = LocalKinetixColors.current
    val headerHeight =
        when (controller.formFactorState.value) {
            // 44.dp guarantees the switcher chip and inline header actions are never
            // vertically clipped on PHONE_LANDSCAPE.
            WorkspaceFormFactor.PHONE_LANDSCAPE -> 44.dp

            WorkspaceFormFactor.COMPACT_PORTRAIT -> 44.dp

            else -> 48.dp
        }
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(headerHeight)
                .background(colors.surfaceChrome),
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BspPaneSwitcherChip(leaf = leaf, controller = controller, headerHeight = headerHeight)
            if (headerActions != null) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    headerActions(leaf)
                }
            } else {
                Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** Reusable compact pane switcher: 28.dp visual pill inside a >= 44.dp touch wrapper. */
@Composable
internal fun BspPaneSwitcherChip(
    leaf: WorkspaceBspNode.Leaf,
    controller: WorkspaceBspController,
    headerHeight: Dp,
) {
    val colors = LocalKinetixColors.current
    var switcherOpen by remember { mutableStateOf(false) }
    Box {
        Row(
            modifier =
                Modifier
                    .defaultMinSize(minWidth = 44.dp, minHeight = headerHeight.coerceAtLeast(44.dp))
                    .semantics(mergeDescendants = true) { role = Role.Button }
                    .background(colors.surfaceControl, RoundedCornerShape(StudioShapeTokens.radiusSm))
                    .clickable(role = Role.Button) { switcherOpen = true }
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
        DropdownMenu(
            expanded = switcherOpen,
            onDismissRequest = { switcherOpen = false },
            modifier = Modifier.semantics { testTagsAsResourceId = true },
        ) {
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
}
