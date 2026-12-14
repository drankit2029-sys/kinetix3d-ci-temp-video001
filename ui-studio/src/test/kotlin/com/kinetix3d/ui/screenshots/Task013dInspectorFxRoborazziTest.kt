package com.kinetix3d.ui.screenshots

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.kinetix3d.model.Color4f
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.render.demoClipGraph
import com.kinetix3d.render.glsl.BuiltinGlslRecipes
import com.kinetix3d.ui.GlslParamUi
import com.kinetix3d.ui.GlslRecipeUi
import com.kinetix3d.ui.GlslValidationUi
import com.kinetix3d.ui.LiveGlslEditorSheet
import com.kinetix3d.ui.NodeStudioCanvas
import com.kinetix3d.ui.ObsidianColorPickerSheet
import com.kinetix3d.ui.StudioFormFactor
import com.kinetix3d.ui.StudioLayoutMode
import com.kinetix3d.ui.TelemetryStatusPillLeaf
import com.kinetix3d.ui.TimelineClipUi
import com.kinetix3d.ui.TimelinePanel
import com.kinetix3d.ui.TimelineProjectUi
import com.kinetix3d.ui.TimelineTrackUi
import com.kinetix3d.ui.ViewportFrameScrubber
import com.kinetix3d.ui.demoProjectState
import com.kinetix3d.ui.inspector.AddFxBrowserSheetHost
import com.kinetix3d.ui.inspector.AddFxOperatorItem
import com.kinetix3d.ui.inspector.InspectorBspHeaderActions
import com.kinetix3d.ui.inspector.InspectorFxRootPanel
import com.kinetix3d.ui.inspector.InspectorHalfSheetHost
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioThemeId
import com.kinetix3d.ui.workspace.BspPaneSwitcherChip
import com.kinetix3d.ui.workspace.WorkspaceBspController
import com.kinetix3d.ui.workspace.WorkspaceBspRenderer
import com.kinetix3d.ui.workspace.WorkspaceFormFactor
import com.kinetix3d.ui.workspace.WorkspacePaneType
import com.kinetix3d.ui.workspace.allLeaves
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * TASK-013D W2 WS-3 Tier-1 Roborazzi coverage: 11 real-composable task013d_*
 * goldens across the 3 themes, 320dp/fontScale 1.5 and the full 360×640
 * Portrait 2-pane shell, plus 4 non-golden Compose semantics contract tests.
 * Every fixture is deterministic pure Compose (no SurfaceView / Filament /
 * MediaCodec), so the goldens render identically on a plain JVM.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task013dInspectorFxRoborazziTest {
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

    private fun holder(): StudioStateHolder = StudioStateHolder(initialProject = demoProjectState())

    private fun graph(): NodeGraph = demoClipGraph()

    private fun halfSheet(
        themeId: StudioThemeId = StudioThemeId.OBSIDIAN_PRO,
        tab: Int = 0,
        fontScale: Float = 1f,
        isLocked: Boolean = false,
        isPinned: Boolean = false,
        isTier3: Boolean = false,
        layoutMode: StudioLayoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
    ) {
        val h = holder()
        composeRule.setContent {
            ScreenshotSurface(themeId = themeId, fontScale = fontScale) {
                Box(Modifier.fillMaxSize()) {
                    InspectorHalfSheetHost(
                        visible = true,
                        onDismiss = {},
                        rootMaxHeightDp = 640.dp,
                        viewportBottomPx = 0,
                        selectedTab = tab,
                        isPinned = isPinned,
                        isLocked = isLocked,
                    ) {
                        InspectorFxRootPanel(
                            holder = h,
                            effectiveNodeGraph = graph(),
                            activeClipProvider = { null },
                            layoutMode = layoutMode,
                            minTouchTarget = 44.dp,
                            showHeader = false,
                            selectedTab = tab,
                            isPinned = isPinned,
                            isTier3 = isTier3,
                        )
                    }
                }
            }
        }
    }

    private fun timelineProject(): TimelineProjectUi {
        val second = 1_000_000L
        val tracks =
            listOf(
                TimelineTrackUi(
                    name = "V1",
                    type = "VIDEO",
                    trackId = "V1",
                    clips =
                        listOf(
                            TimelineClipUi(
                                id = "c0",
                                label = "Interview",
                                startUs = 0L,
                                durationUs = 6 * second,
                                color = Color(0xFF5E9EFF),
                            ),
                            TimelineClipUi(
                                id = "c1",
                                label = "B-Roll",
                                startUs = 8 * second,
                                durationUs = 4 * second,
                                color = Color(0xFF7A6FA8),
                            ),
                        ),
                ),
                TimelineTrackUi(
                    name = "A1",
                    type = "AUDIO",
                    trackId = "A1",
                    clips =
                        listOf(
                            TimelineClipUi(
                                id = "c2",
                                label = "Music",
                                startUs = 0L,
                                durationUs = 9 * second,
                                color = Color(0xFF4F8F7A),
                                isVideo = false,
                            ),
                        ),
                ),
            )
        return TimelineProjectUi(name = "Task 013D Timeline", durationUs = 24 * second, tracks = tracks, fps = 60.0)
    }

    // ------------------------------------------------------------------
    // 11 real-composable task013d_* goldens
    // ------------------------------------------------------------------

    @Test
    fun task013dHalfSheetFxStackObsidian() {
        halfSheet(themeId = StudioThemeId.OBSIDIAN_PRO, tab = 0)
        capture("task013d_half_sheet_fx_stack_obsidian")
    }

    @Test
    fun task013dHalfSheetTransformGraphite() {
        halfSheet(themeId = StudioThemeId.GRAPHITE_MONO, tab = 1)
        capture("task013d_half_sheet_transform_graphite")
    }

    @Test
    fun task013dHalfSheetColorMaskTungsten() {
        halfSheet(themeId = StudioThemeId.CINEMA_TUNGSTEN, tab = 2)
        capture("task013d_half_sheet_color_mask_tungsten")
    }

    @Test
    fun task013dHalfSheet3dGlslTier3() {
        halfSheet(themeId = StudioThemeId.OBSIDIAN_PRO, tab = 3, isTier3 = true)
        capture("task013d_half_sheet_3d_glsl_tier3")
    }

    @Test
    fun task013dHalfSheetLockedTrackBanner() {
        val h = holder()
        h.timeline.toggleTrackLock("V1")
        composeRule.setContent {
            ScreenshotSurface(themeId = StudioThemeId.OBSIDIAN_PRO) {
                Box(Modifier.fillMaxSize()) {
                    InspectorHalfSheetHost(
                        visible = true,
                        onDismiss = {},
                        rootMaxHeightDp = 640.dp,
                        isLocked = true,
                    ) {
                        InspectorFxRootPanel(
                            holder = h,
                            effectiveNodeGraph = graph(),
                            activeClipProvider = { null },
                            layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                            minTouchTarget = 44.dp,
                            showHeader = false,
                        )
                    }
                }
            }
        }
        capture("task013d_half_sheet_locked_track_banner")
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun task013dAddFxBrowserSheet320dpFont15() {
        composeRule.setContent {
            ScreenshotSurface(themeId = StudioThemeId.OBSIDIAN_PRO, fontScale = 1.5f) {
                AddFxBrowserSheetHost(
                    visible = true,
                    onDismiss = {},
                    items =
                        listOf(
                            AddFxOperatorItem("blur", "Gaussian Blur", "Blur", "Gaussian", "Soft optical blur"),
                            AddFxOperatorItem("glow", "Bloom Glow", "Color", "Screen", "Additive highlight bloom"),
                            AddFxOperatorItem("color-suite", "Color Suite", "Color", "CDL", "Lift / gamma / gain"),
                            AddFxOperatorItem("particles3d", "Particles 3D", "Particle", null, "GPU particle system"),
                        ),
                    onInsertOperator = {},
                )
            }
        }
        captureScreen("task013d_add_fx_browser_sheet_320dp_font15")
    }

    @Test
    fun task013dGlslEditorSheetParamSliders() {
        val recipe = BuiltinGlslRecipes.ALL.first()
        composeRule.setContent {
            ScreenshotSurface(themeId = StudioThemeId.OBSIDIAN_PRO) {
                LiveGlslEditorSheet(
                    source = recipe.source,
                    onSourceChange = {},
                    onApply = {},
                    onReset = {},
                    onDismiss = {},
                    onTextInputOrModalActiveChange = {},
                    visible = true,
                    sheetHosted = false,
                    recipes = listOf(GlslRecipeUi(recipe.id, recipe.name, recipe.source)),
                    validateGlsl = {
                        GlslValidationUi(
                            error = null,
                            params =
                                listOf(
                                    GlslParamUi("gain", "float", listOf(1f), 0f, 2f),
                                    GlslParamUi("tint", "vec3", listOf(1f, 0.5f, 0.25f), 0f, 1f),
                                ),
                        )
                    },
                )
            }
        }
        capture("task013d_glsl_editor_sheet_param_sliders")
    }

    @Test
    fun task013dColorPickerSwatchContrast() {
        composeRule.setContent {
            ScreenshotSurface(themeId = StudioThemeId.CINEMA_TUNGSTEN) {
                ObsidianColorPickerSheet(
                    visible = true,
                    initialColor = Color4f(0.85f, 0.25f, 0.1f, 1f),
                    onDismiss = {},
                    onApply = {},
                )
            }
        }
        captureScreen("task013d_color_picker_swatch_contrast")
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-420dpi")
    fun task013dViewportFrameScrubberPortrait() {
        composeRule.setContent {
            ScreenshotSurface(themeId = StudioThemeId.OBSIDIAN_PRO) {
                Column(Modifier.fillMaxSize()) {
                    val colors = LocalKinetixColors.current
                    Box(
                        modifier =
                            Modifier
                                .weight(0.55f)
                                .fillMaxWidth()
                                .background(colors.canvas),
                    ) {
                        Text(
                            text = "VIEWPORT · 360×640 PORTRAIT",
                            color = colors.inkPrimary,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(12.dp),
                        )
                        ViewportFrameScrubber(
                            playheadUsProvider = { 1_000_000L },
                            durationUsProvider = { 10_000_000L },
                            onSeek = {},
                            frameRate = 30f,
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                    TimelinePanel(
                        project = timelineProject(),
                        playheadUsProvider = { 1_000_000L },
                        onPlayheadChange = {},
                        isPlaying = false,
                        onPlayingChange = {},
                        selectedClipId = "c0",
                        onSelectClip = {},
                        compactChrome = true,
                        formFactor = StudioFormFactor.STANDARD_PORTRAIT,
                        modifier = Modifier.weight(0.45f).fillMaxWidth(),
                    )
                }
            }
        }
        capture("task013d_viewport_frame_scrubber_portrait")
    }

    @Test
    fun task013dNodeStudioEmptyCta() {
        composeRule.setContent {
            ScreenshotSurface(themeId = StudioThemeId.GRAPHITE_MONO) {
                NodeStudioCanvas(
                    graph = NodeGraph.passthrough(),
                    modifier = Modifier.fillMaxSize(),
                    layoutMode = StudioLayoutMode.EXPANDED_DESKTOP,
                    hasSelectedClip = true,
                    onOpenAddFx = {},
                )
            }
        }
        capture("task013d_node_studio_empty_cta")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-420dpi")
    fun task013dInspectorDockedTabletLandscape() {
        val h = holder()
        val controller = WorkspaceBspController(WorkspaceFormFactor.TABLET_LANDSCAPE)
        controller.focusOrSwapWorkspacePane(WorkspacePaneType.INSPECTOR_FX)
        composeRule.setContent {
            ScreenshotSurface(themeId = StudioThemeId.OBSIDIAN_PRO) {
                WorkspaceBspRenderer(
                    controller = controller,
                    headerActions = { leaf -> InspectorBspHeaderActions(h, leaf) },
                ) { leaf, mod ->
                    if (leaf.type == WorkspacePaneType.INSPECTOR_FX) {
                        InspectorFxRootPanel(
                            holder = h,
                            effectiveNodeGraph = graph(),
                            activeClipProvider = { null },
                            layoutMode = StudioLayoutMode.EXPANDED_DESKTOP,
                            minTouchTarget = 48.dp,
                            modifier = mod,
                            showHeader = false,
                            selectedTab = 0,
                        )
                    } else {
                        Box(modifier = mod.background(LocalKinetixColors.current.canvas))
                    }
                }
            }
        }
        capture("task013d_inspector_docked_tablet_landscape")
    }

    // ------------------------------------------------------------------
    // 4 non-golden Compose semantics @Tests
    // ------------------------------------------------------------------

    @Test
    fun halfSheetOwnsSinglePillStripAndPin() {
        halfSheet()
        composeRule.onNodeWithTag("inspector_half_sheet").fetchSemanticsNode()
        composeRule.onAllNodesWithTag("inspector_pill_strip").assertCountEquals(1)
        composeRule.onAllNodesWithTag("inspector_pin_button").assertCountEquals(1)
        composeRule.onNodeWithTag("inspector_half_sheet_close").fetchSemanticsNode()
    }

    @Test
    fun dockedInspectorWithoutHeaderHasNoDuplicateHeaderNodes() {
        val h = holder()
        composeRule.setContent {
            ScreenshotSurface(themeId = StudioThemeId.OBSIDIAN_PRO) {
                InspectorFxRootPanel(
                    holder = h,
                    effectiveNodeGraph = graph(),
                    activeClipProvider = { null },
                    layoutMode = StudioLayoutMode.EXPANDED_DESKTOP,
                    minTouchTarget = 48.dp,
                    showHeader = false,
                )
            }
        }
        composeRule.onAllNodesWithTag("inspector_pill_strip").assertCountEquals(0)
        composeRule.onAllNodesWithTag("inspector_pin_button").assertCountEquals(0)
    }

    @Test
    fun addFxBrowserExposesSearchAndCategories() {
        composeRule.setContent {
            ScreenshotSurface(themeId = StudioThemeId.OBSIDIAN_PRO) {
                AddFxBrowserSheetHost(
                    visible = true,
                    onDismiss = {},
                    items = listOf(AddFxOperatorItem("blur", "Gaussian Blur", "Blur")),
                    onInsertOperator = {},
                )
            }
        }
        composeRule.onNodeWithTag("add_fx_browser_sheet").fetchSemanticsNode()
        composeRule.onNodeWithTag("add_fx_search_field").fetchSemanticsNode()
        composeRule.onNodeWithTag("add_fx_item_blur").fetchSemanticsNode()
    }

    @Test
    fun paneSwitcherChipAndTelemetryStatusPillBoundsDoNotIntersect() {
        composeRule.setContent {
            ScreenshotSurface(themeId = StudioThemeId.OBSIDIAN_PRO) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val controller = remember { WorkspaceBspController(WorkspaceFormFactor.STANDARD_PORTRAIT) }
                    val leaf =
                        controller.rootState.value
                            .allLeaves()
                            .first()
                    BspPaneSwitcherChip(leaf = leaf, controller = controller, headerHeight = 44.dp)
                    TelemetryStatusPillLeaf(displayName = "v1_base", fpsProvider = { 60 })
                }
            }
        }
        val chip = composeRule.onNodeWithContentDescription("Switch pane").fetchSemanticsNode().boundsInRoot
        val pill =
            composeRule
                .onNodeWithContentDescription("Active Live: v1_base 60 fps")
                .fetchSemanticsNode()
                .boundsInRoot
        assertFalse("Switch pane chip $chip overlaps telemetry pill $pill", chip.overlaps(pill))
    }
}
