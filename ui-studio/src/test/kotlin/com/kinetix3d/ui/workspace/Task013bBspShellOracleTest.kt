package com.kinetix3d.ui.workspace

import com.kinetix3d.ui.CURVE_TAB
import com.kinetix3d.ui.MASK_TAB
import com.kinetix3d.ui.STAGE_3D_GLSL_TAB
import com.kinetix3d.ui.TRACKPAD_TAB
import com.kinetix3d.ui.resolveEffectiveSidePanelTabWithStage3d
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TASK-013B WS-5: pure-JVM oracle tests pinning the BSP shell invariants that the
 * Roborazzi/Compose harness can only observe visually.
 *
 * 11 @Tests cover the side-panel tab resolver (STAGE_3D_GLSL_TAB = 8, stale
 * TRACKPAD_TAB coercion, compact MASK/CURVE deck parity), the responsive Node
 * Studio rail clamp, 1-pane Split Mode recovery, slide-to-merge boundaries,
 * nested-split denominator isolation, the 7-pane switcher vocabulary and the
 * deterministic Split Mode axis tie-break. No Robolectric is required.
 */
class Task013bBspShellOracleTest {
    private fun controller(
        formFactor: WorkspaceFormFactor = WorkspaceFormFactor.STANDARD_PORTRAIT,
    ): WorkspaceBspController = WorkspaceBspController(formFactor)

    // ---------------- side-panel tab resolver ----------------

    @Test
    fun stage3dGlslTab8_preservedAndStaleTrackpadTabCoercedToZeroInSidePanelResolver() {
        // STAGE_3D_GLSL_TAB = 8 is a first-class compact-deck tab, never clamped to 0 itself.
        assertEquals(
            0 to STAGE_3D_GLSL_TAB,
            resolveEffectiveSidePanelTabWithStage3d(STAGE_3D_GLSL_TAB, showDeckTabs = false),
        )
        assertEquals(
            0 to STAGE_3D_GLSL_TAB,
            resolveEffectiveSidePanelTabWithStage3d(
                STAGE_3D_GLSL_TAB,
                showDeckTabs = true,
                allowCompactDeckTabs = true,
            ),
        )
        // A stale TRACKPAD_TAB = 4 is defensively coerced to FX & Color (0) in every configuration.
        assertEquals(0 to 0, resolveEffectiveSidePanelTabWithStage3d(TRACKPAD_TAB, showDeckTabs = true))
        assertEquals(
            0 to 0,
            resolveEffectiveSidePanelTabWithStage3d(TRACKPAD_TAB, showDeckTabs = false, allowCompactDeckTabs = true),
        )
    }

    @Test
    fun maskAndCurveTabs_preservedWhenCompactDeckTabsEnabledAndShowDeckTabsFalse() {
        assertEquals(
            0 to MASK_TAB,
            resolveEffectiveSidePanelTabWithStage3d(MASK_TAB, showDeckTabs = false, allowCompactDeckTabs = true),
        )
        assertEquals(
            0 to CURVE_TAB,
            resolveEffectiveSidePanelTabWithStage3d(CURVE_TAB, showDeckTabs = false, allowCompactDeckTabs = true),
        )
        // Same parity when the full deck tab row is visible.
        assertEquals(0 to MASK_TAB, resolveEffectiveSidePanelTabWithStage3d(MASK_TAB, showDeckTabs = true))
        assertEquals(0 to CURVE_TAB, resolveEffectiveSidePanelTabWithStage3d(CURVE_TAB, showDeckTabs = true))
    }

    // ---------------- responsive Node Studio rail ----------------

    @Test
    fun nodeStudioRailWidth_fallsBackToBottomSheetBelow440dp() {
        assertNull(resolveNodeStudioRailWidthDp(0f))
        assertNull(resolveNodeStudioRailWidthDp(320f))
        assertNull(resolveNodeStudioRailWidthDp(439.9f))
        // Exactly at the threshold the side rail is already viable.
        assertEquals(242f, resolveNodeStudioRailWidthDp(NODE_STUDIO_RAIL_SHEET_THRESHOLD_DP)!!, 1e-4f)
    }

    @Test
    fun nodeStudioRailWidth_scalesProportionallyBetween440And545dp() {
        // 55% of the available pane width until the 300.dp cap is reached.
        assertEquals(440f * 0.55f, resolveNodeStudioRailWidthDp(440f)!!, 1e-4f)
        assertEquals(500f * 0.55f, resolveNodeStudioRailWidthDp(500f)!!, 1e-4f)
        assertEquals(545f * 0.55f, resolveNodeStudioRailWidthDp(545f)!!, 1e-4f)
    }

    @Test
    fun nodeStudioRailWidth_capsAt300dpOnWidePanesAndRejectsNonFinite() {
        assertEquals(NODE_STUDIO_RAIL_MAX_WIDTH_DP, resolveNodeStudioRailWidthDp(545.5f)!!, 1e-4f)
        assertEquals(NODE_STUDIO_RAIL_MAX_WIDTH_DP, resolveNodeStudioRailWidthDp(1280f)!!, 1e-4f)
        assertNull(resolveNodeStudioRailWidthDp(Float.NaN))
        assertNull(resolveNodeStudioRailWidthDp(Float.POSITIVE_INFINITY))
        assertNull(resolveNodeStudioRailWidthDp(Float.NEGATIVE_INFINITY))
    }

    // ---------------- Split Mode ----------------

    @Test
    fun singlePaneFullscreen_canEnterSplitModeAndSplitIntoTwoPanes() {
        val controller = controller()
        assertTrue(controller.mergeSplitCollapse("split-root", keepFirst = true))
        assertEquals(1, controller.rootState.value.leafCount())
        // The 1-pane fullscreen trap is gone: Split Mode is reachable with a single leaf.
        assertTrue(controller.enterSplitMode())
        assertTrue(controller.splitModeActiveState.value)
        assertEquals(1, controller.rootState.value.leafCount())
        assertTrue(
            controller.splitPane(
                paneId = "pane-viewport",
                axis = BspSplitAxis.HORIZONTAL,
                ratio = 0.4f,
            ),
        )
        assertEquals(2, controller.rootState.value.leafCount())
        assertFalse(controller.splitModeActiveState.value)
        // The explicit ratio lands on the generated root split.
        val split = controller.rootState.value as WorkspaceBspNode.Split
        assertEquals(0.4f, split.ratio, 1e-4f)
        assertEquals(
            WorkspacePaneType.VIEWPORT,
            split.first
                .allLeaves()
                .first()
                .type,
        )
    }

    @Test
    fun slideToMerge_fromTwoPanesToOneThenSplitModeRecoversTwoPanes() {
        val controller = controller()
        controller.updateLiveSashRatio("split-root", 0.9f, BspSizeDp(412f, 915f))
        val live = controller.sashRatioState("split-root", 0.46f).floatValue
        val target = resolveSlideToMergeTarget("split-root", live)
        assertNotNull(target)
        assertFalse(target!!.collapseFirst)
        assertTrue(controller.mergeSplitCollapse(target.splitId, keepFirst = !target.collapseFirst))
        assertEquals(1, controller.rootState.value.leafCount())
        // Split Mode recovers a second pane from the single-pane state.
        assertTrue(controller.enterSplitMode())
        assertTrue(
            controller.splitPane(
                paneId =
                    controller.rootState.value
                        .allLeaves()
                        .first()
                        .paneId,
                axis = BspSplitAxis.VERTICAL,
                newType = WorkspacePaneType.VIEWPORT,
            ),
        )
        assertEquals(2, controller.rootState.value.leafCount())
        assertTrue(
            controller.rootState.value
                .allLeaves()
                .any { it.type == WorkspacePaneType.VIEWPORT },
        )
    }

    // ---------------- nested split geometry ----------------

    @Test
    fun nestedSplit_rootCoordDeltaUnaffectedByOuterContainerSize() {
        val tree =
            WorkspaceBspNode.Split(
                splitId = "split-root",
                axis = BspSplitAxis.HORIZONTAL,
                ratio = 0.5f,
                first =
                    WorkspaceBspNode.Split(
                        splitId = "split-secondary",
                        axis = BspSplitAxis.VERTICAL,
                        ratio = 0.5f,
                        first = WorkspaceBspNode.Leaf("pane-viewport", WorkspacePaneType.VIEWPORT),
                        second = WorkspaceBspNode.Leaf("pane-inspector", WorkspacePaneType.INSPECTOR_FX),
                    ),
                second = WorkspaceBspNode.Leaf("pane-timeline", WorkspacePaneType.TIMELINE),
            )

        fun nestedAxis(containerWidth: Float): Float {
            val bounds = tree.computeLeafBounds(BspSizeDp(containerWidth, 800f))
            return bounds.getValue("pane-viewport").heightDp +
                bounds.getValue("pane-inspector").heightDp +
                BSP_SASH_TOUCH_DP
        }
        val narrowAxis = nestedAxis(500f)
        val wideAxis = nestedAxis(1200f)
        // The nested split's own axis is driven by the outer HEIGHT, not the outer width.
        assertEquals(800f, narrowAxis, 1e-4f)
        assertEquals(800f, wideAxis, 1e-4f)
        val narrowRatio = computeRootCoordSashRatio(0.5f, 40f, narrowAxis, BSP_SASH_TOUCH_DP)
        val wideRatio = computeRootCoordSashRatio(0.5f, 40f, wideAxis, BSP_SASH_TOUCH_DP)
        assertEquals(narrowRatio, wideRatio, 1e-4f)
        // Using the outer container width as the denominator would break 1:1 tracking.
        assertNotEquals(
            computeRootCoordSashRatio(0.5f, 40f, 500f, BSP_SASH_TOUCH_DP),
            computeRootCoordSashRatio(0.5f, 40f, 1200f, BSP_SASH_TOUCH_DP),
        )
    }

    // ---------------- pane vocabulary ----------------

    @Test
    fun allSevenPaneTypes_exposeUniqueShortLabelsAndDisplayTitles() {
        val types = WorkspacePaneType.entries
        assertEquals(7, types.size)
        assertEquals(7, types.map { it.shortLabel }.toSet().size)
        assertEquals(7, types.map { it.displayTitle }.toSet().size)
        assertTrue(types.none { it.name == "STAGE_3D_GLSL" })
        assertTrue(types.all { it.shortLabel.isNotBlank() && it.displayTitle.isNotBlank() })
    }

    // ---------------- slide-to-merge boundaries ----------------

    @Test
    fun slideToMerge_boundaryExact014And086TriggerWhile0141And0859DoNot() {
        assertEquals(
            BspMergePreviewTarget("split-root", collapseFirst = true),
            resolveSlideToMergeTarget("split-root", 0.14f),
        )
        assertEquals(
            BspMergePreviewTarget("split-root", collapseFirst = false),
            resolveSlideToMergeTarget("split-root", 0.86f),
        )
        assertNull(resolveSlideToMergeTarget("split-root", 0.141f))
        assertNull(resolveSlideToMergeTarget("split-root", 0.859f))
    }

    // ---------------- Split Mode cut resolution ----------------

    @Test
    fun splitModeCut_diagonalTieBreaksDeterministicallyToHorizontal() {
        // |dx| == |dy| and the drag passes the 24px slop -> horizontal drag wins the tie.
        val diagonal = resolveSplitModeCut(10f, 10f, 210f, 210f, leafWidthPx = 400f, leafHeightPx = 300f)
        assertNotNull(diagonal)
        assertEquals(BspSplitAxis.HORIZONTAL, diagonal!!.axis)
        assertEquals(210f / 400f, diagonal.ratio, 1e-4f)
        // Sub-slop drags are rejected; predominantly vertical drags resolve the other axis.
        assertNull(resolveSplitModeCut(10f, 10f, 20f, 20f, leafWidthPx = 400f, leafHeightPx = 300f))
        val vertical = resolveSplitModeCut(10f, 10f, 30f, 130f, leafWidthPx = 400f, leafHeightPx = 300f)
        assertNotNull(vertical)
        assertEquals(BspSplitAxis.VERTICAL, vertical!!.axis)
    }
}
