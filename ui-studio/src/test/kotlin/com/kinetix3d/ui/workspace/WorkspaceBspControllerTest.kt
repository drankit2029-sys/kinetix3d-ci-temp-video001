package com.kinetix3d.ui.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TASK-012D WS-E: pure-JVM coverage for the @Stable BSP workspace controller.
 *
 * 13 tests cover the single-SurfaceView viewport arbiter, zero-recomp sash
 * ratio state, Portrait bottom-pane toggling, maximize/restore, reset, split /
 * join guards and the user-saved custom preset lifecycle. No Robolectric is
 * required: android.util.Log telemetry is wrapped in runCatching by production
 * code, so it degrades to a no-op on the standard JVM.
 */
class WorkspaceBspControllerTest {
    private fun controller(
        formFactor: WorkspaceFormFactor = WorkspaceFormFactor.STANDARD_PORTRAIT,
    ): WorkspaceBspController = WorkspaceBspController(formFactor)

    @Test
    fun `initial state matches the standard portrait preset and viewport arbiter`() {
        val controller = controller()
        assertEquals(WorkspaceFormFactor.STANDARD_PORTRAIT, controller.formFactorState.value)
        assertEquals(defaultWorkspaceBspTree(WorkspaceFormFactor.STANDARD_PORTRAIT), controller.rootState.value)
        assertEquals("pane-viewport", controller.activeViewportPaneIdState.value)
        assertEquals("pane-viewport", controller.focusedPaneIdState.value)
        assertNull(controller.maximizedPaneIdState.value)
        assertEquals(WorkspacePaneType.TIMELINE, controller.priorPortraitBottomPaneType)
        assertFalse(controller.isLayoutHydrated(WorkspaceFormFactor.STANDARD_PORTRAIT))
        assertFalse(controller.isPresetsHydrated(WorkspaceFormFactor.STANDARD_PORTRAIT))
        assertEquals(0L, controller.currentLayoutLoadEpoch(WorkspaceFormFactor.STANDARD_PORTRAIT))
        assertTrue(controller.customPresetsState.value.isEmpty())
    }

    @Test
    fun `updateLiveSashRatio mutates only the sash float state never the root tree`() {
        val controller = controller()
        val rootBefore = controller.rootState.value
        controller.updateLiveSashRatio("split-root", 0.62f, BspSizeDp(412f, 915f))
        assertEquals(0.62f, controller.sashRatioState("split-root", 0.46f).floatValue, 1e-4f)
        // Zero-recomp contract: the committed tree object is untouched by a live drag.
        assertSame(rootBefore, controller.rootState.value)
        assertEquals(0.46f, (rootBefore as WorkspaceBspNode.Split).ratio, 1e-4f)
    }

    @Test
    fun `updateLiveSashRatio clamps into the live drag window while commit enforces resting bounds`() {
        val controller = controller()
        controller.updateLiveSashRatio("split-root", 0.05f, BspSizeDp(412f, 915f))
        assertEquals(
            BSP_LIVE_DRAG_MIN_RATIO,
            controller.sashRatioState("split-root", 0.46f).floatValue,
            1e-4f,
        )
        controller.updateLiveSashRatio("split-root", 0.95f, BspSizeDp(412f, 915f))
        assertEquals(
            BSP_LIVE_DRAG_MAX_RATIO,
            controller.sashRatioState("split-root", 0.46f).floatValue,
            1e-4f,
        )
        // Resting Portrait bounds (0.30f..0.72f) apply strictly on pointer-up commit.
        controller.updateLiveSashRatio("split-root", 0.05f, BspSizeDp(412f, 915f))
        controller.commitSashRatio("split-root", BspSizeDp(412f, 915f))
        assertEquals(BSP_PORTRAIT_MIN_RATIO, (controller.rootState.value as WorkspaceBspNode.Split).ratio, 1e-4f)
        controller.updateLiveSashRatio("split-root", 0.95f, BspSizeDp(412f, 915f))
        controller.commitSashRatio("split-root", BspSizeDp(412f, 915f))
        assertEquals(BSP_PORTRAIT_MAX_RATIO, (controller.rootState.value as WorkspaceBspNode.Split).ratio, 1e-4f)
    }

    @Test
    fun `updateLiveSashRatio tracks live drag past the 42 percent inspector floor until commit`() {
        val controller = controller()
        assertTrue(controller.togglePortraitBottomPane(WorkspacePaneType.INSPECTOR_FX))
        controller.updateLiveSashRatio("split-root", 0.20f, BspSizeDp(412f, 915f))
        // 0.20f is inside the live drag window (0.08f..0.92f): the thumb tracks 1:1.
        assertEquals(
            0.20f,
            controller.sashRatioState("split-root", 0.46f).floatValue,
            1e-4f,
        )
        controller.commitSashRatio("split-root", BspSizeDp(412f, 915f))
        assertTrue(
            (controller.rootState.value as WorkspaceBspNode.Split).ratio >= BSP_PORTRAIT_INSPECTOR_MIN_RATIO,
        )
        assertTrue(
            controller.sashRatioState("split-root", 0.46f).floatValue >= BSP_PORTRAIT_INSPECTOR_MIN_RATIO,
        )
    }

    @Test
    fun `commitSashRatio writes the clamped ratio to root and persists it`() {
        val controller = controller()
        var persisted: Pair<WorkspaceFormFactor, WorkspaceBspNode>? = null
        controller.onPersist = { formFactor, tree -> persisted = formFactor to tree }
        controller.updateLiveSashRatio("split-root", 0.62f, BspSizeDp(412f, 915f))
        controller.commitSashRatio("split-root", BspSizeDp(412f, 915f))
        val root = controller.rootState.value as WorkspaceBspNode.Split
        assertEquals(0.62f, root.ratio, 1e-4f)
        assertNotNull(persisted)
        assertEquals(WorkspaceFormFactor.STANDARD_PORTRAIT, persisted?.first)
        assertEquals(controller.rootState.value, persisted?.second)
        // A local mutation hydrates the layout and bumps the monotonic epoch.
        assertTrue(controller.isLayoutHydrated(WorkspaceFormFactor.STANDARD_PORTRAIT))
        assertEquals(1L, controller.currentLayoutLoadEpoch(WorkspaceFormFactor.STANDARD_PORTRAIT))
    }

    @Test
    fun `resetSplitRatio restores the preset ratio exactly once`() {
        val controller = controller()
        controller.updateLiveSashRatio("split-root", 0.62f, BspSizeDp(412f, 915f))
        controller.commitSashRatio("split-root", BspSizeDp(412f, 915f))
        assertTrue(controller.resetSplitRatio("split-root"))
        assertEquals(
            0.46f,
            (controller.rootState.value as WorkspaceBspNode.Split).ratio,
            1e-4f,
        )
        // Already at the preset ratio -> no-op.
        assertFalse(controller.resetSplitRatio("split-root"))
        // Unknown split id is rejected.
        assertFalse(controller.resetSplitRatio("split-missing"))
    }

    @Test
    fun `togglePortraitBottomPane swaps inspector then returns to timeline`() {
        val controller = controller()
        assertTrue(controller.togglePortraitBottomPane(WorkspacePaneType.INSPECTOR_FX))
        val root = controller.rootState.value as WorkspaceBspNode.Split
        assertEquals(
            WorkspacePaneType.INSPECTOR_FX,
            root.second
                .allLeaves()
                .first()
                .type,
        )
        assertTrue(root.ratio >= BSP_PORTRAIT_INSPECTOR_MIN_RATIO)
        // 1-tap return to the previous lower pane type.
        assertTrue(controller.togglePortraitBottomPane(WorkspacePaneType.INSPECTOR_FX))
        val restored = controller.rootState.value as WorkspaceBspNode.Split
        assertEquals(
            WorkspacePaneType.TIMELINE,
            restored.second
                .allLeaves()
                .first()
                .type,
        )
    }

    @Test
    fun `togglePortraitBottomPane audio mixer is inspector-like and restores prior pane`() {
        val controller = controller()
        assertTrue(controller.togglePortraitBottomPane(WorkspacePaneType.AUDIO_MIXER))
        val root = controller.rootState.value as WorkspaceBspNode.Split
        assertEquals(
            WorkspacePaneType.AUDIO_MIXER,
            root.second
                .allLeaves()
                .first()
                .type,
        )
        assertTrue(root.ratio >= BSP_PORTRAIT_INSPECTOR_MIN_RATIO)
        assertEquals(WorkspacePaneType.TIMELINE, controller.priorPortraitBottomPaneType)
        assertTrue(controller.togglePortraitBottomPane(WorkspacePaneType.AUDIO_MIXER))
        assertEquals(
            WorkspacePaneType.TIMELINE,
            (controller.rootState.value as WorkspaceBspNode.Split)
                .second
                .allLeaves()
                .first()
                .type,
        )
    }

    @Test
    fun `setPortraitBottomPaneType is absolute and never toggles back`() {
        val controller = controller()
        var persistCount = 0
        controller.onPersist = { _, _ -> persistCount++ }
        assertTrue(controller.setPortraitBottomPaneType(WorkspacePaneType.INSPECTOR_FX))
        val root = controller.rootState.value as WorkspaceBspNode.Split
        assertEquals(WorkspacePaneType.INSPECTOR_FX, root.second.allLeaves().first().type)
        assertTrue(root.ratio >= BSP_PORTRAIT_INSPECTOR_MIN_RATIO)
        // Repeating the same request keeps FX (unlike the 1-tap toggle, which returns).
        assertTrue(controller.setPortraitBottomPaneType(WorkspacePaneType.INSPECTOR_FX))
        assertEquals(
            WorkspacePaneType.INSPECTOR_FX,
            (controller.rootState.value as WorkspaceBspNode.Split)
                .second
                .allLeaves()
                .first()
                .type,
        )
        assertEquals(1, persistCount)
    }

    @Test
    fun `split and join panes respect the six leaf ceiling`() {
        val controller = controller()
        assertEquals(2, controller.rootState.value.leafCount())
        while (controller.rootState.value.leafCount() < BSP_MAX_LEAVES) {
            assertTrue(controller.splitPane("pane-viewport"))
        }
        assertEquals(BSP_MAX_LEAVES, controller.rootState.value.leafCount())
        // Ceiling reached -> the tree refuses another split.
        assertFalse(controller.splitPane("pane-viewport"))
        assertTrue(controller.joinPane("pane-timeline"))
        assertEquals(BSP_MAX_LEAVES - 1, controller.rootState.value.leafCount())
        // Unknown pane ids are rejected without mutating the tree.
        assertFalse(controller.joinPane("pane-missing"))
        assertFalse(controller.splitPane("pane-missing"))
    }

    @Test
    fun `swapPaneType retypes in place and focusOrSwap focuses an existing pane`() {
        val controller = controller()
        assertTrue(controller.swapPaneType("pane-timeline", WorkspacePaneType.CURVE_EDITOR))
        assertEquals(
            WorkspacePaneType.CURVE_EDITOR,
            controller.rootState.value
                .findLeaf("pane-timeline")
                ?.type,
        )
        // Same type again -> no-op.
        assertFalse(controller.swapPaneType("pane-timeline", WorkspacePaneType.CURVE_EDITOR))
        // Existing pane of the requested type is focused, not duplicated.
        val leavesBefore = controller.rootState.value.leafCount()
        assertTrue(controller.focusOrSwapWorkspacePane(WorkspacePaneType.CURVE_EDITOR))
        assertEquals("pane-timeline", controller.focusedPaneIdState.value)
        assertEquals(leavesBefore, controller.rootState.value.leafCount())
    }

    @Test
    fun `maximize and restore pane toggles the maximized id`() {
        val controller = controller()
        assertTrue(controller.toggleMaximizePane("pane-timeline"))
        assertEquals("pane-timeline", controller.maximizedPaneIdState.value)
        assertEquals("pane-timeline", controller.focusedPaneIdState.value)
        assertTrue(controller.toggleMaximizePane("pane-timeline"))
        assertNull(controller.maximizedPaneIdState.value)
        assertFalse(controller.toggleMaximizePane("pane-missing"))
    }

    @Test
    fun `resetLayout restores the preset clears maximize and persists`() {
        val controller = controller()
        var persisted = false
        controller.onPersist = { _, _ -> persisted = true }
        controller.toggleMaximizePane("pane-timeline")
        controller.swapPaneType("pane-timeline", WorkspacePaneType.NODE_STUDIO)
        assertTrue(controller.resetLayout())
        assertEquals(
            defaultWorkspaceBspTree(WorkspaceFormFactor.STANDARD_PORTRAIT),
            controller.rootState.value,
        )
        assertNull(controller.maximizedPaneIdState.value)
        assertEquals(WorkspacePaneType.TIMELINE, controller.priorPortraitBottomPaneType)
        assertTrue(persisted)
    }

    @Test
    fun `custom presets save apply and delete persist through callbacks`() {
        val controller = controller()
        var persistedPresets: List<BspCustomPreset>? = null
        controller.onPersistCustomPresets = { _, presets -> persistedPresets = presets }
        // Blank names are rejected by the sanitizer.
        assertNull(controller.saveCustomPreset("   \n  ", nowEpochMs = 1_000L))
        assertTrue(controller.customPresetsState.value.isEmpty())

        val saved = controller.saveCustomPreset("Color Grading", nowEpochMs = 1_000L)
        assertNotNull(saved)
        val savedPreset = saved!!
        assertEquals("Color Grading", savedPreset.name)
        assertEquals(WorkspaceFormFactor.STANDARD_PORTRAIT, savedPreset.formFactor)
        assertEquals(listOf(savedPreset), persistedPresets)

        // Diverge from the saved tree, then apply the preset to restore it.
        controller.swapPaneType("pane-timeline", WorkspacePaneType.CURVE_EDITOR)
        assertTrue(controller.applyCustomPreset(savedPreset.id))
        assertEquals(
            WorkspacePaneType.TIMELINE,
            controller.rootState.value
                .findLeaf("pane-timeline")
                ?.type,
        )

        assertTrue(controller.deleteCustomPreset(savedPreset.id))
        assertTrue(controller.customPresetsState.value.isEmpty())
        assertTrue(persistedPresets!!.isEmpty())
        assertFalse(controller.applyCustomPreset(savedPreset.id))
    }

    // ---------------- TASK-013B WS-1: sole-Viewport guard, split mode & slide-to-merge ----------------

    @Test
    fun focusOrSwapWorkspacePane_preservesSoleViewportAndSwapsSecondaryNonViewportLeaf() {
        val controller = controller()
        assertEquals("pane-viewport", controller.focusedPaneIdState.value)
        assertTrue(controller.focusOrSwapWorkspacePane(WorkspacePaneType.INSPECTOR_FX))
        val root = controller.rootState.value
        assertEquals(WorkspacePaneType.VIEWPORT, root.findLeaf("pane-viewport")?.type)
        assertEquals(WorkspacePaneType.INSPECTOR_FX, root.findLeaf("pane-timeline")?.type)
        assertEquals("pane-timeline", controller.focusedPaneIdState.value)
        assertEquals("pane-viewport", controller.activeViewportPaneIdState.value)
    }

    @Test
    fun mergeSplitCollapse_keepFirstUpdatesRootPersistsAndClearsPreview() {
        val controller = controller()
        var persisted: Pair<WorkspaceFormFactor, WorkspaceBspNode>? = null
        controller.onPersist = { formFactor, tree -> persisted = formFactor to tree }
        controller.updateMergePreviewTarget(BspMergePreviewTarget("split-root", collapseFirst = true))
        assertTrue(controller.mergeSplitCollapse("split-root", keepFirst = true))
        val root = controller.rootState.value
        assertTrue(root is WorkspaceBspNode.Leaf)
        assertEquals("pane-viewport", (root as WorkspaceBspNode.Leaf).paneId)
        assertNull(controller.mergePreviewTargetState.value)
        assertNotNull(persisted)
        assertEquals(controller.rootState.value, persisted?.second)
        assertTrue(controller.isLayoutHydrated(WorkspaceFormFactor.STANDARD_PORTRAIT))
        // The split no longer exists -> a second merge is a clean no-op.
        assertFalse(controller.mergeSplitCollapse("split-root", keepFirst = true))
    }

    @Test
    fun mergeSplitCollapse_collapsingViewportReconcilesActiveViewport() {
        val controller = controller()
        assertTrue(
            controller.splitPane(
                "pane-viewport",
                axis = BspSplitAxis.VERTICAL,
                newType = WorkspacePaneType.VIEWPORT,
            ),
        )
        val nestedSplit = (controller.rootState.value as WorkspaceBspNode.Split).first as WorkspaceBspNode.Split
        val newViewportId = nestedSplit.second.allLeaves().first().paneId
        assertEquals(newViewportId, controller.activeViewportPaneIdState.value)
        assertTrue(controller.mergeSplitCollapse(nestedSplit.splitId, keepFirst = true))
        assertNull(controller.rootState.value.findLeaf(newViewportId))
        assertEquals("pane-viewport", controller.activeViewportPaneIdState.value)
    }

    @Test
    fun enterSplitMode_setsFlagClearsMaximizeAndRejectsAtSixLeafCeiling() {
        val controller = controller()
        assertTrue(controller.toggleMaximizePane("pane-timeline"))
        assertTrue(controller.enterSplitMode())
        assertTrue(controller.splitModeActiveState.value)
        assertNull(controller.maximizedPaneIdState.value)
        while (controller.rootState.value.leafCount() < BSP_MAX_LEAVES) {
            assertTrue(controller.splitPane("pane-viewport"))
        }
        // A successful split exits Split Mode; the ceiling refuses a new one.
        assertFalse(controller.splitModeActiveState.value)
        assertFalse(controller.enterSplitMode())
        assertFalse(controller.splitModeActiveState.value)
    }

    @Test
    fun exitSplitMode_clearsFlagIdempotently() {
        val controller = controller()
        controller.exitSplitMode()
        assertFalse(controller.splitModeActiveState.value)
        assertTrue(controller.enterSplitMode())
        controller.exitSplitMode()
        assertFalse(controller.splitModeActiveState.value)
        controller.exitSplitMode()
        assertFalse(controller.splitModeActiveState.value)
    }

    @Test
    fun splitPane_withExplicitRatioPreservesRatioAndExitsSplitMode() {
        val controller = controller()
        assertTrue(controller.enterSplitMode())
        assertTrue(
            controller.splitPane(
                paneId = "pane-viewport",
                axis = BspSplitAxis.HORIZONTAL,
                newType = WorkspacePaneType.MEDIA_POOL,
                ratio = 0.3f,
            ),
        )
        assertFalse(controller.splitModeActiveState.value)
        val nested = (controller.rootState.value as WorkspaceBspNode.Split).first as WorkspaceBspNode.Split
        assertEquals(0.3f, nested.ratio, 1e-4f)
        assertEquals(WorkspacePaneType.MEDIA_POOL, (nested.second as WorkspaceBspNode.Leaf).type)
    }

    @Test
    fun updateMergePreviewTarget_tracksAndClearsTarget() {
        val controller = controller()
        assertNull(controller.mergePreviewTargetState.value)
        val first = BspMergePreviewTarget("split-root", collapseFirst = true)
        controller.updateMergePreviewTarget(first)
        assertEquals(first, controller.mergePreviewTargetState.value)
        val second = BspMergePreviewTarget("split-root", collapseFirst = false)
        controller.updateMergePreviewTarget(second)
        assertEquals(second, controller.mergePreviewTargetState.value)
        controller.updateMergePreviewTarget(null)
        assertNull(controller.mergePreviewTargetState.value)
    }

    @Test
    fun resetLayout_clearsSplitModeAndMergePreview() {
        val controller = controller()
        assertTrue(controller.enterSplitMode())
        controller.updateMergePreviewTarget(BspMergePreviewTarget("split-root", collapseFirst = true))
        assertTrue(controller.resetLayout())
        assertFalse(controller.splitModeActiveState.value)
        assertNull(controller.mergePreviewTargetState.value)
    }

    @Test
    fun portraitInspectorLikePaneTypes_excludesRemovedStage3dGlsl() {
        val controller = controller()
        controller.updateLiveSashRatio("split-root", 0.30f, BspSizeDp(412f, 915f))
        controller.commitSashRatio("split-root", BspSizeDp(412f, 915f))
        assertEquals(0.30f, (controller.rootState.value as WorkspaceBspNode.Split).ratio, 1e-4f)
        // INSPECTOR_FX stays inspector-like and raises the 42 percent floor.
        assertTrue(controller.togglePortraitBottomPane(WorkspacePaneType.INSPECTOR_FX))
        assertTrue(
            (controller.rootState.value as WorkspaceBspNode.Split).ratio >= BSP_PORTRAIT_INSPECTOR_MIN_RATIO,
        )
        // The removed 3D / GLSL pane no longer exists in the canonical enum.
        assertTrue(WorkspacePaneType.entries.none { it.name == "STAGE_3D_GLSL" })
    }

    @Test
    fun portraitLiveDrag_reaches088SmoothlyAndTriggersMergeOnRelease() {
        val controller = controller()
        controller.updateLiveSashRatio("split-root", 0.88f, BspSizeDp(412f, 915f))
        val live = controller.sashRatioState("split-root", 0.46f).floatValue
        assertEquals(0.88f, live, 1e-4f)
        val target = resolveSlideToMergeTarget("split-root", live)
        assertNotNull(target)
        assertFalse(target!!.collapseFirst)
        // "Release" with a merge preview collapses the split into the kept child.
        assertTrue(controller.mergeSplitCollapse(target.splitId, target.collapseFirst))
        val root = controller.rootState.value
        assertTrue(root is WorkspaceBspNode.Leaf)
        assertEquals(WorkspacePaneType.TIMELINE, (root as WorkspaceBspNode.Leaf).type)
    }

    @Test
    fun portraitNonMergeRelease_at080SettlesBackTo072RestingClamp() {
        val controller = controller()
        controller.updateLiveSashRatio("split-root", 0.80f, BspSizeDp(412f, 915f))
        assertEquals(0.80f, controller.sashRatioState("split-root", 0.46f).floatValue, 1e-4f)
        controller.commitSashRatio("split-root", BspSizeDp(412f, 915f))
        assertEquals(BSP_PORTRAIT_MAX_RATIO, (controller.rootState.value as WorkspaceBspNode.Split).ratio, 1e-4f)
        // Even when rootState already rests at 0.72f, the live float settles back.
        controller.updateLiveSashRatio("split-root", 0.80f, BspSizeDp(412f, 915f))
        assertEquals(0.80f, controller.sashRatioState("split-root", 0.46f).floatValue, 1e-4f)
        controller.commitSashRatio("split-root", BspSizeDp(412f, 915f))
        assertEquals(
            BSP_PORTRAIT_MAX_RATIO,
            controller.sashRatioState("split-root", 0.46f).floatValue,
            1e-4f,
        )
    }
}
