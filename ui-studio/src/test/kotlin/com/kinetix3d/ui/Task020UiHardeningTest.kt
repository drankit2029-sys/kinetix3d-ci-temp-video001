package com.kinetix3d.ui

import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.render.demoKernelGraph
import com.kinetix3d.ui.state.NodeGraphCoordinator
import com.kinetix3d.ui.workspace.BspSplitAxis
import com.kinetix3d.ui.workspace.WorkspaceBspNode
import com.kinetix3d.ui.workspace.WorkspaceFormFactor
import com.kinetix3d.ui.workspace.WorkspacePaneType
import com.kinetix3d.ui.workspace.classifyWorkspaceFormFactor
import com.kinetix3d.ui.workspace.isPaneAtBottomEdge
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * TASK-020 WS-B hardening contracts: split-brain form-factor classification,
 * window/inset separation, bottom-edge pane resolution and no-op bypass undo.
 */
class Task020UiHardeningTest {
    @Test
    fun `critical points agree between studio and workspace classifiers`() {
        assertEquals(StudioFormFactor.STANDARD_PORTRAIT, classifyStudioFormFactor(360, 780))
        assertEquals(WorkspaceFormFactor.STANDARD_PORTRAIT, classifyWorkspaceFormFactor(360, 780))

        assertEquals(StudioFormFactor.PHONE_LANDSCAPE, classifyStudioFormFactor(540, 360))
        assertEquals(WorkspaceFormFactor.PHONE_LANDSCAPE, classifyWorkspaceFormFactor(540, 360))

        assertEquals(StudioFormFactor.TABLET_LANDSCAPE, classifyStudioFormFactor(900, 490))
        assertEquals(WorkspaceFormFactor.TABLET_LANDSCAPE, classifyWorkspaceFormFactor(900, 490))

        for ((w, h) in listOf(620 to 480, 673 to 841, 756 to 944, 600 to 600)) {
            assertEquals(StudioFormFactor.FOLDABLE_UNFOLDED, classifyStudioFormFactor(w, h), "$w x $h")
            assertEquals(WorkspaceFormFactor.FOLDABLE_UNFOLDED, classifyWorkspaceFormFactor(w, h), "$w x $h")
        }

        for ((w, h) in listOf(1440 to 1440, 1600 to 900)) {
            assertEquals(StudioFormFactor.DESKTOP_EXPANDED, classifyStudioFormFactor(w, h), "$w x $h")
            assertEquals(WorkspaceFormFactor.DESKTOP_EXPANDED, classifyWorkspaceFormFactor(w, h), "$w x $h")
        }

        // The one intentional divergence: only the workspace model has TABLET_PORTRAIT.
        assertEquals(WorkspaceFormFactor.TABLET_PORTRAIT, classifyWorkspaceFormFactor(900, 1000))
        assertEquals(StudioFormFactor.TABLET_LANDSCAPE, classifyStudioFormFactor(900, 1000))
    }

    @Test
    fun `post inset safe height downgrades portrait but never overrides landscape`() {
        assertEquals(StudioFormFactor.STANDARD_PORTRAIT, classifyStudioFormFactor(412, 915, safeHeightDp = 915))
        assertEquals(StudioFormFactor.COMPACT_PORTRAIT, classifyStudioFormFactor(412, 915, safeHeightDp = 433))
        assertEquals(StudioFormFactor.STANDARD_PORTRAIT, classifyStudioFormFactor(412, 915, safeHeightDp = 434))
        // Pre-inset window shape still wins for landscape windows with a short safe area.
        assertEquals(StudioFormFactor.PHONE_LANDSCAPE, classifyStudioFormFactor(540, 360, safeHeightDp = 200))
        assertEquals(StudioFormFactor.TABLET_LANDSCAPE, classifyStudioFormFactor(900, 490, safeHeightDp = 200))
    }

    @Test
    fun `pane at bottom edge follows split orientation`() {
        val tree =
            WorkspaceBspNode.Split(
                splitId = "root",
                axis = BspSplitAxis.VERTICAL,
                ratio = 0.5f,
                first = WorkspaceBspNode.Leaf("top", WorkspacePaneType.VIEWPORT),
                second =
                    WorkspaceBspNode.Split(
                        splitId = "lower",
                        axis = BspSplitAxis.HORIZONTAL,
                        ratio = 0.5f,
                        first = WorkspaceBspNode.Leaf("bottom-left", WorkspacePaneType.TIMELINE),
                        second = WorkspaceBspNode.Leaf("bottom-right", WorkspacePaneType.INSPECTOR_FX),
                    ),
            )
        assertTrue(tree.isPaneAtBottomEdge(WorkspacePaneType.TIMELINE))
        assertTrue(tree.isPaneAtBottomEdge(WorkspacePaneType.INSPECTOR_FX))
        assertFalse(tree.isPaneAtBottomEdge(WorkspacePaneType.VIEWPORT))

        val upperOnly =
            WorkspaceBspNode.Split(
                splitId = "root",
                axis = BspSplitAxis.VERTICAL,
                ratio = 0.5f,
                first = WorkspaceBspNode.Leaf("upper", WorkspacePaneType.CURVE_EDITOR),
                second = WorkspaceBspNode.Leaf("lower", WorkspacePaneType.VIEWPORT),
            )
        assertFalse(upperOnly.isPaneAtBottomEdge(WorkspacePaneType.CURVE_EDITOR))
        assertTrue(upperOnly.isPaneAtBottomEdge(WorkspacePaneType.VIEWPORT))

        // HORIZONTAL splits keep both children on the bottom edge.
        val sideBySide =
            WorkspaceBspNode.Split(
                splitId = "root",
                axis = BspSplitAxis.HORIZONTAL,
                ratio = 0.5f,
                first = WorkspaceBspNode.Leaf("left", WorkspacePaneType.CURVE_EDITOR),
                second = WorkspaceBspNode.Leaf("right", WorkspacePaneType.VIEWPORT),
            )
        assertTrue(sideBySide.isPaneAtBottomEdge(WorkspacePaneType.CURVE_EDITOR))
        assertTrue(sideBySide.isPaneAtBottomEdge(WorkspacePaneType.VIEWPORT))
    }

    @Test
    fun `toggle bypass on io boundary nodes is a true no-op`() {
        val coordinator = NodeGraphCoordinator()
        val graph = demoKernelGraph(listOf("warp"))
        coordinator.nodeStudioGraphState.value = graph
        val before = coordinator.nodeStudioGraphState.value
        coordinator.toggleBypass(graph, NodeSchemaIds.GROUP_INPUT)
        coordinator.toggleBypass(graph, NodeSchemaIds.GROUP_OUTPUT)
        assertSame(
            before,
            coordinator.nodeStudioGraphState.value,
            "IO boundary bypass must not push an undo entry",
        )

        // A real operator toggle still mutates, so callers keep persisting it.
        val warp = graph.nodes.values.first { it.schemaId == "kinetix.warp" }
        coordinator.toggleBypass(graph, warp.nodeId)
        val after = coordinator.nodeStudioGraphState.value
        assertNotSame(before, after)
        assertEquals(!warp.enabled, checkNotNull(after).nodes.getValue(warp.nodeId).enabled)
    }
}
