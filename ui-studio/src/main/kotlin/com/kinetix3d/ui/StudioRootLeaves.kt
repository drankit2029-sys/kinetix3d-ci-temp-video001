/*
 * Kinetix3D Studio — :ui-studio
 * Root leaf composables extracted from KinetixStudioApp.kt: the transient
 * status banner and the isolated BSP back-handler stack (LIFO precedence).
 */

package com.kinetix3d.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.ui.state.StatusBannerEvent
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.workspace.WorkspacePaneType
import com.kinetix3d.ui.workspace.allLeaves
import com.kinetix3d.ui.workspace.findViewportPaneIds
import kotlinx.coroutines.delay

/**
 * TASK-009A §3.1: transient status-banner leaf. The event state is read ONLY
 * here (never in KinetixStudioApp's root body) so posting a banner can never
 * recompose the app root. [StatusBannerEvent.seq] is strictly monotonic, so
 * consecutive identical messages always re-trigger the 2.8 s auto-dismiss.
 */
@Composable
internal fun StudioStatusBanner(
    bannerEventState: State<StatusBannerEvent?>,
    modifier: Modifier = Modifier,
) {
    val event = bannerEventState.value
    var visibleEvent by remember { mutableStateOf<StatusBannerEvent?>(null) }
    LaunchedEffect(event?.seq) {
        if (event != null) {
            visibleEvent = event
            delay(2_800L)
            visibleEvent = null
        }
    }
    val shown = visibleEvent ?: return
    Box(
        modifier =
            modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(LocalKinetixColors.current.surfaceElevated, RoundedCornerShape(999.dp))
                .border(1.dp, LocalKinetixColors.current.accentPrimary, RoundedCornerShape(999.dp))
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                .clickable(role = Role.Button, onClickLabel = "Dismiss status message") { visibleEvent = null }
                .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = shown.message,
            color = LocalKinetixColors.current.inkPrimary,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
    }
}

/**
 * TASK-012D: isolated BSP back stack. Composed before every modal host so
 * dialogs (registered later) always keep LIFO BackHandler precedence.
 * Dispatch order: maximize -> Portrait bottom pane -> Timeline -> clear clip.
 */
@Composable
internal fun BspBackHandlerLeaf(holder: StudioStateHolder) {
    val controller = holder.bspController
    BackHandler(enabled = holder.selectedClipIdState.value != null) {
        holder.selectedClipIdState.value = null
    }
    BackHandler(
        enabled =
            controller.rootState.value
                .findViewportPaneIds()
                .isNotEmpty() ||
                controller.rootState.value
                    .allLeaves()
                    .size > 1,
    ) {
        val root = controller.rootState.value
        val lower =
            (root as? com.kinetix3d.ui.workspace.WorkspaceBspNode.Split)
                ?.second
                ?.allLeaves()
                ?.firstOrNull { it.type != WorkspacePaneType.VIEWPORT }
        if (lower != null && lower.type != WorkspacePaneType.TIMELINE) {
            controller.togglePortraitBottomPane(WorkspacePaneType.TIMELINE)
        }
    }
    BackHandler(enabled = controller.maximizedPaneIdState.value != null) {
        controller.maximizedPaneIdState.value = null
    }
    // Registered LAST so LIFO precedence exits Split Mode before restoring
    // maximize, swapping panes, or deselecting clips.
    BackHandler(enabled = controller.splitModeActiveState.value) {
        controller.exitSplitMode()
    }
}
