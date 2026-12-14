package com.kinetix3d.ui.screenshots

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.kinetix3d.model.GraphNode
import com.kinetix3d.ui.AudioEqStrip
import com.kinetix3d.ui.ExportState
import com.kinetix3d.ui.OmniTrackpadDeck
import com.kinetix3d.ui.OperatorInspectorPanel
import com.kinetix3d.ui.STAGE_3D_GLSL_TAB
import com.kinetix3d.ui.StudioLayoutMode
import com.kinetix3d.ui.StudioSidePanel
import com.kinetix3d.ui.StudioTopBar
import com.kinetix3d.ui.demoProjectState
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioBottomSheet
import com.kinetix3d.ui.theme.StudioCapsuleSlider
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.StudioThemeId
import com.kinetix3d.ui.workspace.BspMergePreviewTarget
import com.kinetix3d.ui.workspace.WorkspaceBspController
import com.kinetix3d.ui.workspace.WorkspaceFormFactor
import com.kinetix3d.ui.workspace.WorkspacePaneType
import com.kinetix3d.ui.workspace.allLeaves
import com.kinetix3d.ui.workspace.leafCount
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * TASK-013B WS-5 Tier-1 Roborazzi harness for the Blender-style BSP shell.
 *
 * 14 deterministic multi-form-factor goldens (task013b_*) cover the standardized
 * Viewport header, darkened Split Mode (2-pane + 1-pane recovery), the tap-pill
 * Split | Merge menu, slide-to-merge absorption, the pruned top bar overflow,
 * the 3D / GLSL inspector sub-tab, 25%-height Media Pool & Audio Mixer scroll,
 * the responsive on-demand OmniTrackpad sheet (0.75f Portrait / 0.62f
 * Landscape), the narrow Node Studio bottom sheet and the 320.dp 1.3x Split
 * Mode pill + pane header.
 *
 * 4 non-golden Compose contract tests verify the "Open Presets" wiring, the
 * BspSashHandle TalkBack onClick + "Merge panes" custom action, Split Mode
 * TalkBack isolation with focusable split actions, and the 180.dp PHONE_LANDSCAPE
 * 1.3x inspector subset bar + pinned action strip fitting without overflow.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task013bBspShellRoborazziTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val options =
        RoborazziOptions(
            compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.01f),
        )

    private fun capture(name: String) {
        composeRule.onRoot().captureRoboImage("src/test/snapshots/images/$name.png", options)
    }

    private fun captureScreen(name: String) {
        captureScreenRoboImage("src/test/snapshots/images/$name.png", options)
    }

    private fun surface(
        themeId: StudioThemeId,
        fontScale: Float = 1f,
        content: @Composable BoxScope.() -> Unit,
    ) {
        composeRule.setContent {
            ScreenshotSurface(themeId = themeId, fontScale = fontScale, content = content)
        }
    }

    private fun newHolder(): StudioStateHolder = StudioStateHolder(initialProject = demoProjectState())

    private fun bspController(
        formFactor: WorkspaceFormFactor = WorkspaceFormFactor.STANDARD_PORTRAIT,
    ): WorkspaceBspController = WorkspaceBspController(formFactor)

    private fun bspSurface(
        themeId: StudioThemeId,
        controller: WorkspaceBspController = bspController(),
    ) {
        surface(themeId = themeId) { BspWorkspaceFixture(controller) }
    }

    // ------------------------------------------------------------------
    // 14 task013b_* goldens
    // ------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w393dp-h851dp-420dpi")
    fun task013bPortrait7PaneViewportHeaderObsidian() {
        bspSurface(StudioThemeId.OBSIDIAN_PRO)
        capture("task013b_portrait_7pane_viewport_header_obsidian")
    }

    @Test
    @Config(qualifiers = "w851dp-h393dp-land-420dpi")
    fun task013bLandscape7PaneViewportHeaderObsidian() {
        val holder = newHolder()
        surface(StudioThemeId.OBSIDIAN_PRO) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().height(56.dp)) {
                    StudioTopBar(
                        modifier = Modifier.fillMaxWidth(),
                        holder = holder,
                        layoutMode = StudioLayoutMode.COMPACT_LANDSCAPE,
                        minTouchTarget = 36.dp,
                    )
                }
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    BspWorkspaceFixture(holder.bspController)
                }
            }
        }
        capture("task013b_landscape_7pane_viewport_header_obsidian")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-420dpi")
    fun task013bTablet7PanePrunedTopbarGraphite() {
        val holder = newHolder()
        surface(StudioThemeId.GRAPHITE_MONO) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().height(56.dp)) {
                    StudioTopBar(
                        modifier = Modifier.fillMaxWidth(),
                        holder = holder,
                        layoutMode = StudioLayoutMode.EXPANDED_DESKTOP,
                        minTouchTarget = 48.dp,
                    )
                }
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    BspWorkspaceFixture(holder.bspController)
                }
            }
        }
        capture("task013b_tablet_7pane_pruned_topbar_graphite")
    }

    @Test
    @Config(qualifiers = "w393dp-h851dp-420dpi")
    fun task013bSplitModeDarkenedOverlayPortrait() {
        val controller = bspController()
        assertTrue(controller.enterSplitMode())
        bspSurface(StudioThemeId.OBSIDIAN_PRO, controller)
        capture("task013b_split_mode_darkened_overlay_portrait")
    }

    @Test
    @Config(qualifiers = "w393dp-h851dp-420dpi")
    fun task013bSplitModeSinglePaneRecovery() {
        val controller = bspController()
        assertTrue(controller.mergeSplitCollapse("split-root", keepFirst = true))
        assertEquals(1, controller.rootState.value.leafCount())
        assertTrue(controller.enterSplitMode())
        bspSurface(StudioThemeId.OBSIDIAN_PRO, controller)
        capture("task013b_split_mode_single_pane_recovery")
    }

    @Test
    @Config(qualifiers = "w393dp-h851dp-420dpi")
    fun task013bSashTapPillSplitMergeMenu() {
        bspSurface(StudioThemeId.OBSIDIAN_PRO)
        composeRule.onNodeWithContentDescription("Resize split pane").performClick()
        composeRule.waitForIdle()
        captureScreen("task013b_sash_tap_pill_split_merge_menu")
    }

    @Test
    @Config(qualifiers = "w393dp-h851dp-420dpi")
    fun task013bSlideToMergeAbsorptionHighlight() {
        val controller = bspController()
        controller.updateMergePreviewTarget(BspMergePreviewTarget("split-root", collapseFirst = false))
        bspSurface(StudioThemeId.OBSIDIAN_PRO, controller)
        capture("task013b_slide_to_merge_absorption_highlight")
    }

    @Test
    @Config(qualifiers = "w393dp-h851dp-420dpi")
    fun task013bPrunedTopbarOverflowMenu() {
        val holder = newHolder()
        surface(StudioThemeId.OBSIDIAN_PRO) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().height(56.dp)) {
                    StudioTopBar(
                        modifier = Modifier.fillMaxWidth(),
                        holder = holder,
                        layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                        minTouchTarget = 44.dp,
                    )
                }
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    BspWorkspaceFixture(holder.bspController)
                }
            }
        }
        composeRule.onNodeWithContentDescription("More actions").performClick()
        composeRule.waitForIdle()
        captureScreen("task013b_pruned_topbar_overflow_menu")
    }

    @Test
    @Config(qualifiers = "w393dp-h851dp-420dpi")
    fun task013bInspector3dGlslSubtabGizmoFirst() {
        val holder = newHolder()
        holder.sidePanelTabState.intValue = STAGE_3D_GLSL_TAB
        surface(StudioThemeId.CINEMA_TUNGSTEN) {
            StudioSidePanel(
                modifier = Modifier.fillMaxSize(),
                showDeckTabs = false,
                compactFxTabs = true,
                holder = holder,
                layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                deviceProfile = null,
                renderGuard = null,
                exportStateFlow = MutableStateFlow(ExportState.Idle),
                minTouchTarget = 44.dp,
                activeClipProvider = { null },
                rangeStartUs = 0L,
                rangeEndUs = 0L,
                rangeDurationUs = 0L,
                originalSourcePathProvider = { null },
                activeSourcePathProvider = { null },
                overlaySourcePathProvider = { null },
                overlayClipProvider = { null },
            )
        }
        capture("task013b_inspector_3d_glsl_subtab_gizmo_first")
    }

    @Test
    @Config(qualifiers = "w393dp-h851dp-420dpi")
    fun task013bResized25pctMediaPoolAndAudioScroll() {
        surface(StudioThemeId.OBSIDIAN_PRO) { Resized25PctMediaAndAudioFixture() }
        capture("task013b_resized_25pct_media_pool_and_audio_scroll")
    }

    @Test
    @Config(qualifiers = "w393dp-h851dp-420dpi")
    fun task013bTrackpadSheetCompactPortrait075() {
        surface(StudioThemeId.OBSIDIAN_PRO) { TrackpadSheetFixture(maxHeightFraction = 0.75f) }
        captureScreen("task013b_trackpad_sheet_compact_portrait_075")
    }

    @Test
    @Config(qualifiers = "w851dp-h393dp-land-420dpi")
    fun task013bTrackpadSheetPhoneLandscape062() {
        surface(StudioThemeId.OBSIDIAN_PRO) { TrackpadSheetFixture(maxHeightFraction = 0.62f) }
        captureScreen("task013b_trackpad_sheet_phone_landscape_062")
    }

    @Test
    @Config(qualifiers = "w393dp-h851dp-420dpi")
    fun task013bNodeStudioNarrowBottomSheetUnder440dp() {
        surface(StudioThemeId.OBSIDIAN_PRO) { NodeStudioNarrowSheetFixture() }
        captureScreen("task013b_node_studio_narrow_bottom_sheet_under440dp")
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-320dpi")
    fun task013bSplitModePillAndHeader320dpFont13x() {
        val controller = bspController(WorkspaceFormFactor.COMPACT_PORTRAIT)
        assertTrue(controller.enterSplitMode())
        surface(StudioThemeId.OBSIDIAN_PRO, fontScale = 1.3f) { BspWorkspaceFixture(controller) }
        capture("task013b_split_mode_pill_and_header_320dp_font13x")
    }

    // ------------------------------------------------------------------
    // 4 non-golden Compose & Accessibility contract tests
    // ------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w393dp-h851dp-420dpi")
    fun inspectorTab0_openPresetsPillSetsShowPresetManagerStateTrue() {
        val holder = newHolder()
        holder.sidePanelTabState.intValue = 0
        surface(StudioThemeId.OBSIDIAN_PRO) {
            StudioSidePanel(
                modifier = Modifier.fillMaxSize(),
                showDeckTabs = false,
                compactFxTabs = true,
                holder = holder,
                layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                deviceProfile = null,
                renderGuard = null,
                exportStateFlow = MutableStateFlow(ExportState.Idle),
                minTouchTarget = 44.dp,
                activeClipProvider = { null },
                rangeStartUs = 0L,
                rangeEndUs = 0L,
                rangeDurationUs = 0L,
                originalSourcePathProvider = { null },
                activeSourcePathProvider = { null },
                overlaySourcePathProvider = { null },
                overlayClipProvider = { null },
            )
        }
        assertFalse(holder.nodeGraph.showPresetManagerState.value)
        composeRule.onNodeWithContentDescription("Open Presets").performClick()
        composeRule.waitForIdle()
        assertTrue(holder.nodeGraph.showPresetManagerState.value)
    }

    @Test
    @Config(qualifiers = "w393dp-h851dp-420dpi")
    fun bspSashHandle_exposesTalkBackOnClickAndMergePanesCustomAction() {
        val controller = bspController()
        bspSurface(StudioThemeId.OBSIDIAN_PRO, controller)
        val sash = composeRule.onNodeWithContentDescription("Resize split pane").fetchSemanticsNode()
        val onClick = sash.config[SemanticsActions.OnClick]
        assertNotNull(onClick.action)
        onClick.action!!.invoke()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Split")[0].assertExists()
        composeRule.onAllNodesWithText("Merge")[0].assertExists()
        val mergeAction =
            sash.config[SemanticsActions.CustomActions].first { it.label == "Merge panes" }
        mergeAction.action.invoke()
        composeRule.waitForIdle()
        assertEquals(1, controller.rootState.value.leafCount())
        assertTrue(
            controller.rootState.value
                .allLeaves()
                .any { it.type == WorkspacePaneType.VIEWPORT },
        )
    }

    @Test
    @Config(qualifiers = "w393dp-h851dp-420dpi")
    fun bspSplitModeOverlay_hidesUnderlyingPanesAndExposesFocusableSplitActions() {
        val controller = bspController()
        assertTrue(controller.enterSplitMode())
        bspSurface(StudioThemeId.OBSIDIAN_PRO, controller)
        composeRule.onAllNodesWithContentDescription("Switch pane").assertCountEquals(0)
        composeRule.onAllNodesWithContentDescription("Resize split pane").assertCountEquals(0)
        val pill = composeRule.onNodeWithContentDescription("Split Mode — Drag any pane")
        pill.assert(isFocusable())
        val actions = pill.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Split horizontally", "Split vertically"), actions.map { it.label })
        val before = controller.rootState.value.leafCount()
        actions.first { it.label == "Split horizontally" }.action.invoke()
        composeRule.waitForIdle()
        assertEquals(before + 1, controller.rootState.value.leafCount())
        assertFalse(controller.splitModeActiveState.value)
    }

    @Test
    @Config(qualifiers = "w851dp-h393dp-land-420dpi")
    fun inspectorNarrowLandscape13x_fitsSubsetBarAndPinnedActionStripWithoutOverflow() {
        val holder = newHolder()
        holder.sidePanelTabState.intValue = 0
        surface(StudioThemeId.OBSIDIAN_PRO, fontScale = 1.3f) {
            Box(Modifier.width(180.dp).fillMaxHeight().testTag("narrow_container")) {
                StudioSidePanel(
                    modifier = Modifier.fillMaxSize(),
                    showDeckTabs = false,
                    compactFxTabs = true,
                    holder = holder,
                    layoutMode = StudioLayoutMode.COMPACT_LANDSCAPE,
                    deviceProfile = null,
                    renderGuard = null,
                    exportStateFlow = MutableStateFlow(ExportState.Idle),
                    minTouchTarget = 36.dp,
                    activeClipProvider = { null },
                    rangeStartUs = 0L,
                    rangeEndUs = 0L,
                    rangeDurationUs = 0L,
                    originalSourcePathProvider = { null },
                    activeSourcePathProvider = { null },
                    overlaySourcePathProvider = { null },
                    overlayClipProvider = { null },
                )
            }
        }
        // 1.3x font scale on a 180.dp pane uses the compact "3D" stage label while
        // retaining the "3D / GLSL" TalkBack description.
        composeRule.onNodeWithContentDescription("3D / GLSL").assertExists()
        assertTrue(composeRule.onAllNodesWithText("3D").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText("3D/GLSL").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("FX").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText("Mask").fetchSemanticsNodes().isNotEmpty())
        // 2. Both pinned action pills fit inside the 180.dp pane without horizontal clipping.
        val container = composeRule.onNodeWithTag("narrow_container").fetchSemanticsNode()
        val containerLeft = container.positionInRoot.x
        val containerRight = containerLeft + container.size.width
        listOf("Open OmniTrackpad", "Open Presets").forEach { description ->
            val node = composeRule.onNodeWithContentDescription(description).fetchSemanticsNode()
            val left = node.positionInRoot.x
            val right = left + node.size.width
            assertTrue("$description overflows left ($left < $containerLeft)", left >= containerLeft - 0.5f)
            assertTrue("$description overflows right ($right > $containerRight)", right <= containerRight + 0.5f)
        }
    }
}

// ---------------------------------------------------------------------------
// TASK-013B WS-5 fixtures (deterministic pure Compose, no engine state)
// ---------------------------------------------------------------------------

/** 25%-height Media Pool and Audio Mixer panes, both scrollable, EQ strip inside the mixer scroll. */
@Composable
private fun Resized25PctMediaAndAudioFixture() {
    val colors = LocalKinetixColors.current
    val holder = remember { StudioStateHolder(initialProject = demoProjectState()) }
    Column(
        modifier = Modifier.fillMaxSize().padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                    .background(colors.surfaceChrome)
                    .verticalScroll(rememberScrollState())
                    .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("Media Pool", color = colors.inkPrimary, style = MaterialTheme.typography.titleSmall)
            repeat(10) { index ->
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(34.dp)
                            .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                            .background(if (index % 2 == 0) colors.surfaceElevated else colors.surfaceControl)
                            .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "clip_${index + 1}.mp4",
                        color = colors.inkPrimary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "00:${(index + 4).toString().padStart(2, '0')}",
                        color = colors.inkMuted,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(2f)
                    .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                    .background(colors.canvas),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Live Viewport · resized panes",
                color = colors.inkSecondary,
                style = MaterialTheme.typography.labelMedium,
            )
        }
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                    .background(colors.surfaceChrome)
                    .verticalScroll(rememberScrollState())
                    .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("Audio Mixer", color = colors.inkPrimary, style = MaterialTheme.typography.titleSmall)
            repeat(4) { index ->
                StudioCapsuleSlider(
                    label = "Track ${index + 1}",
                    value = -6f + index * 2f,
                    valueRange = -24f..12f,
                    formattedValue = "${-6 + index * 2} dB",
                    onValueChange = {},
                    onValueChangeFinished = {},
                    defaultValue = 0f,
                )
            }
            // AudioEqStrip lives INSIDE the mixer scroll column (never pinned above it).
            AudioEqStrip(holder)
        }
    }
}

/** On-demand OmniTrackpad sheet: portrait 0.75f / landscape 0.62f, gestures disabled. */
@Composable
private fun TrackpadSheetFixture(maxHeightFraction: Float) {
    StudioBottomSheet(
        show = true,
        onDismiss = {},
        title = "OmniTrackpad",
        sheetGesturesEnabled = false,
        maxHeightFraction = maxHeightFraction,
    ) {
        OmniTrackpadDeck(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
        )
    }
}

/** Node Studio inspector as a 0.55f bottom sheet for panes narrower than 440.dp. */
@Composable
private fun NodeStudioNarrowSheetFixture() {
    StudioBottomSheet(
        show = true,
        onDismiss = {},
        title = "Node Inspector",
        maxHeightFraction = 0.55f,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OperatorInspectorPanel(
                node = GraphNode(nodeId = "node-color-suite", schemaId = "kinetix.color-suite"),
            )
            ObsidianSegmentedSectionBar()
        }
    }
}

@Composable
private fun ObsidianSegmentedSectionBar() {
    ObsidianSegmentedBar(
        items = listOf("Params", "Curves", "Notes"),
        selectedIndex = 0,
        onSelect = {},
        equalWeight = true,
    )
}
