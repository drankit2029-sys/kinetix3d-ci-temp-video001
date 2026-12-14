package com.kinetix3d.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * TASK-013B W2 · WS-3: pruned Global Top Bar overflow model, gizmos-first anchor
 * drag gate and STAGE_3D_GLSL_TAB = 8 self-scrolling tab contract.
 * Pure JVM (zero Robolectric, zero Compose runtime).
 */
class Task013bTopBarAndGizmoTest {
    @Test
    fun prunedTopBarOverflow_placesSplitPaneFirstAndOmitsLegacyTabSwitchers() {
        val items = resolveTopBarOverflowItems(showRedoInBar = true)
        assertEquals(TopBarOverflowAction.SPLIT_PANE, items.first())
        val labels = items.map { it.label }
        for (legacy in listOf("Inspector", "Timeline", "Node Studio", "Audio Mixer", "Operator search", "Presets")) {
            assertFalse(legacy in labels, "legacy tab switcher '$legacy' must be pruned: $labels")
        }
        assertEquals(
            listOf("Split Pane", "Reset Layout", "Projects", "Settings", "Save Workspace Preset…"),
            labels,
        )
    }

    @Test
    fun prunedTopBarOverflow_addsRedoOnlyWhenHiddenFromBar() {
        assertFalse(TopBarOverflowAction.REDO in resolveTopBarOverflowItems(showRedoInBar = true))
        val withoutRedoInBar = resolveTopBarOverflowItems(showRedoInBar = false)
        assertEquals(TopBarOverflowAction.REDO, withoutRedoInBar.last())
    }

    @Test
    fun prunedTopBarOverflow_hidesSplitPaneAtMaxLeafCeiling() {
        assertTrue(TopBarOverflowAction.SPLIT_PANE in resolveTopBarOverflowItems(showRedoInBar = true))
        assertFalse(
            TopBarOverflowAction.SPLIT_PANE in
                resolveTopBarOverflowItems(showRedoInBar = true, canSplitMore = false),
        )
        assertEquals(
            listOf(
                TopBarOverflowAction.RESET_LAYOUT,
                TopBarOverflowAction.PROJECTS,
                TopBarOverflowAction.SETTINGS,
                TopBarOverflowAction.SAVE_WORKSPACE_PRESET,
            ),
            resolveTopBarOverflowItems(showRedoInBar = true, canSplitMore = false),
        )
    }

    @Test
    fun prunedTopBarOverflow_exactItemCountIsFiveWhenRedoVisible() {
        assertEquals(5, resolveTopBarOverflowItems(showRedoInBar = true).size)
        assertEquals(6, resolveTopBarOverflowItems(showRedoInBar = false).size)
    }

    @Test
    fun gizmoAllowAnchorDrag_decoupledFromOmniTrackpadMode() {
        // The gate takes only clip selection: no OmniTrackpadMode input can ever
        // disable anchor/pivot drag while a clip is selected.
        assertTrue(resolveGizmoAllowAnchorDrag(hasSelectedClip = true))
        assertFalse(resolveGizmoAllowAnchorDrag(hasSelectedClip = false))
        for (mode in OmniTrackpadMode.entries) {
            assertTrue(
                resolveGizmoAllowAnchorDrag(hasSelectedClip = true),
                "gizmo anchor drag must not depend on OmniTrackpadMode.$mode",
            )
        }
    }

    @Test
    fun compactFxSidePanelTabs_replacesTrackpadWithStage3dGlslTab8() {
        assertEquals(8, STAGE_3D_GLSL_TAB)
        val spec = resolveCompactFxSidePanelTabs()
        assertEquals(listOf(0, STAGE_3D_GLSL_TAB, MASK_TAB), spec.tabIds)
        assertEquals(listOf("FX & Color", "3D / GLSL", "Mask"), spec.tabTitles)
        assertFalse(TRACKPAD_TAB in spec.tabIds, "compact FX bar must no longer expose TRACKPAD_TAB")
    }

    @Test
    fun stage3dGlslTab8_isSelfScrollingWhilePreservingWaveP0Constants() {
        // Self-scrolling: STAGE_3D_GLSL_TAB never uses the outer side-panel scroll.
        assertEquals(8, STAGE_3D_GLSL_TAB)
        assertFalse(usesOuterSidePanelScroll(STAGE_3D_GLSL_TAB))

        // WaveP0 constants + resolvers stay byte-identical.
        assertEquals(4, TRACKPAD_TAB)
        assertEquals(5, CURVE_TAB)
        assertEquals(6, MASK_TAB)
        assertEquals(7, AUDIO_TAB)
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6, 7), resolveSidePanelTabs(showDeckTabs = true).tabIds)
        assertEquals(listOf(0, 1, 2, 3, 7), resolveSidePanelTabs(showDeckTabs = false).tabIds)
        assertEquals(4 to AUDIO_TAB, resolveEffectiveSidePanelTab(AUDIO_TAB, showDeckTabs = false))
        assertEquals(0 to 0, resolveEffectiveSidePanelTab(MASK_TAB, showDeckTabs = false))
    }
}
