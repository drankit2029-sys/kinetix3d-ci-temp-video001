/*
 * Kinetix3D Studio — :ui-studio
 * Inspector hosts mounted by the studio root: BSP inline header actions,
 * hoisted VIEWPORT pane switcher and the non-modal Portrait half-sheet.
 */

package com.kinetix3d.ui.inspector

import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kinetix3d.media.ScheduledClip
import com.kinetix3d.model.HardwareTier
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.platform.api.PlatformApi
import com.kinetix3d.ui.StudioLayoutMode
import com.kinetix3d.ui.resolveFxTargetClipId
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.workspace.BspPaneSwitcherChip
import com.kinetix3d.ui.workspace.WorkspaceBspNode
import com.kinetix3d.ui.workspace.WorkspacePaneType
import com.kinetix3d.ui.workspace.allLeaves
import kotlinx.coroutines.CoroutineScope

/**
 * Pin/Unpin lifecycle: unpinning restores TIMELINE in the lower BSP pane and
 * re-opens the half-sheet on the active pill; pinning docks INSPECTOR_FX.
 */
internal fun toggleInspectorPin(holder: StudioStateHolder) {
    if (holder.isInspectorPinnedState.value) {
        holder.isInspectorPinnedState.value = false
        holder.bspController.focusOrSwapWorkspacePane(WorkspacePaneType.TIMELINE)
        holder.showInspectorHalfSheetState.value = true
    } else {
        holder.isInspectorPinnedState.value = true
        holder.showInspectorHalfSheetState.value = false
        holder.bspController.focusOrSwapWorkspacePane(WorkspacePaneType.INSPECTOR_FX)
    }
}

/** INSPECTOR_FX inline header: 4-pill strip (weighted, scrollable) + trailing Pin/Unpin. */
@Composable
internal fun RowScope.InspectorBspHeaderActions(
    holder: StudioStateHolder,
    leaf: WorkspaceBspNode.Leaf,
) {
    if (leaf.type != WorkspacePaneType.INSPECTOR_FX) return
    InspectorPillStrip(
        selectedTab = holder.inspectorHalfSheetTabState.intValue,
        onTabSelected = { holder.inspectorHalfSheetTabState.intValue = it },
        modifier = Modifier.weight(1f),
    )
    InspectorPinToggle(
        isPinned = holder.isInspectorPinnedState.value,
        onPinToggle = { toggleInspectorPin(holder) },
    )
}

/** Hoisted VIEWPORT pane switcher rendered z-above KinetixRenderView. */
@Composable
internal fun ViewportPaneSwitcherSlot(holder: StudioStateHolder) {
    val viewportLeaf =
        holder.bspController.rootState.value
            .allLeaves()
            .firstOrNull { it.type == WorkspacePaneType.VIEWPORT }
    if (viewportLeaf != null) {
        BspPaneSwitcherChip(leaf = viewportLeaf, controller = holder.bspController, headerHeight = 44.dp)
    }
}

/**
 * Non-modal Portrait inspector half-sheet with zero scrim. Mounted after
 * StudioViewportContainer and before modal hosts so BackHandler LIFO
 * precedence dismisses the sheet without deselecting the clip.
 */
@Composable
internal fun InspectorHalfSheetMount(
    holder: StudioStateHolder,
    effectiveNodeGraph: NodeGraph,
    activeClipProvider: () -> ScheduledClip?,
    layoutMode: StudioLayoutMode,
    minTouchTarget: Dp,
    isTier3: Boolean,
    beatDetectionScope: CoroutineScope?,
    platformApi: PlatformApi?,
    rootMaxHeightDp: Dp,
    onGraphChanged: () -> Unit,
    showHeader: Boolean = false,
) {
    val targetClipId =
        resolveFxTargetClipId(
            holder.timeline.demoState,
            holder.selectedClipIdState.value,
            activeClipProvider(),
        )
    InspectorHalfSheetHost(
        visible = holder.showInspectorHalfSheetState.value,
        onDismiss = { holder.showInspectorHalfSheetState.value = false },
        rootMaxHeightDp = rootMaxHeightDp,
        viewportBottomPx = holder.previewBoundsState.value.bottom,
        selectedTab = holder.inspectorHalfSheetTabState.intValue,
        onTabSelected = { holder.inspectorHalfSheetTabState.intValue = it },
        isPinned = holder.isInspectorPinnedState.value,
        onPinToggle = { toggleInspectorPin(holder) },
        isLocked = targetClipId?.let { holder.timeline.isClipOnLockedTrack(it) } == true,
    ) {
        InspectorFxRootPanel(
            holder = holder,
            effectiveNodeGraph = effectiveNodeGraph,
            activeClipProvider = activeClipProvider,
            layoutMode = layoutMode,
            minTouchTarget = minTouchTarget,
            showHeader = showHeader,
            selectedTab = holder.inspectorHalfSheetTabState.intValue,
            onTabSelected = { holder.inspectorHalfSheetTabState.intValue = it },
            isPinned = holder.isInspectorPinnedState.value,
            onPinToggle = { toggleInspectorPin(holder) },
            isTier3 = isTier3,
            beatDetectionScope = beatDetectionScope,
            platformApi = platformApi,
            onAddEffectClick = { holder.showAddFxSheetState.value = true },
            onGraphChanged = onGraphChanged,
        )
    }
}

/** Tier-3 capability flag helper shared by inspector mounts. */
internal fun isTier3Profile(tier: HardwareTier?): Boolean = tier == HardwareTier.TIER_3
