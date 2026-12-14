package com.kinetix3d.ui.screenshots

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.kinetix3d.ui.theme.StudioThemeId
import com.kinetix3d.ui.workspace.BspSizeDp
import com.kinetix3d.ui.workspace.WorkspaceBspController
import com.kinetix3d.ui.workspace.WorkspaceFormFactor
import com.kinetix3d.ui.workspace.WorkspacePaneType
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * TASK-012D WS-E Tier-1 Roborazzi JVM Compose screenshot harness.
 *
 * 44 golden PNGs (>= 40 floor) across all 3 themes, all 7 BSP form factors,
 * 1.3x/1.5x font scale, Reduce Motion, compact sheets, dialogs, popovers and
 * the capsule-slider / VU matrices. Fixtures are pure Compose (zero
 * SurfaceView / Filament / MediaCodec), rendered by Robolectric native
 * graphics and captured through Roborazzi with a 1% change threshold.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class StudioRoborazziScreenshotTest {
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
        reduceMotion: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        composeRule.setContent {
            ScreenshotSurface(
                themeId = themeId,
                fontScale = fontScale,
                reduceMotion = reduceMotion,
            ) {
                content()
            }
        }
    }

    private fun bspSurface(
        themeId: StudioThemeId,
        formFactor: WorkspaceFormFactor = WorkspaceFormFactor.STANDARD_PORTRAIT,
        sashRatio: Float? = null,
        lowerPane: WorkspacePaneType? = null,
        reduceMotion: Boolean = false,
    ) {
        val controller = WorkspaceBspController(formFactor)
        if (sashRatio != null) {
            controller.updateLiveSashRatio(
                splitId = "split-root",
                newRatio = sashRatio,
                containerSizeDp = BspSizeDp(412f, 915f),
            )
        }
        if (lowerPane != null) controller.togglePortraitBottomPane(lowerPane)
        surface(themeId = themeId, reduceMotion = reduceMotion) {
            BspWorkspaceFixture(controller)
        }
    }

    // ------------------------------------------------------------------
    // Portrait BSP resizable workspace (5)
    // ------------------------------------------------------------------

    @Test
    fun bspPortraitDefaultObsidian() {
        bspSurface(StudioThemeId.OBSIDIAN_PRO)
        capture("bsp_portrait_default_obsidian")
    }

    @Test
    fun bspPortraitDefaultGraphite() {
        bspSurface(StudioThemeId.GRAPHITE_MONO)
        capture("bsp_portrait_default_graphite")
    }

    @Test
    fun bspPortraitDefaultTungsten() {
        bspSurface(StudioThemeId.CINEMA_TUNGSTEN)
        capture("bsp_portrait_default_tungsten")
    }

    @Test
    fun bspPortraitDraggedSash62Obsidian() {
        bspSurface(StudioThemeId.OBSIDIAN_PRO, sashRatio = 0.62f)
        capture("bsp_portrait_sash_62_obsidian")
    }

    @Test
    fun bspPortraitPaneSwitcherMenuGraphite() {
        bspSurface(StudioThemeId.GRAPHITE_MONO)
        composeRule.onAllNodesWithContentDescription("Switch pane")[0].performClick()
        composeRule.waitForIdle()
        captureScreen("bsp_portrait_pane_switcher_graphite")
    }

    // ------------------------------------------------------------------
    // Portrait hierarchical effects tab (5)
    // ------------------------------------------------------------------

    @Test
    fun effectsHierarchyObsidian() {
        surface(StudioThemeId.OBSIDIAN_PRO) { EffectsHierarchyFixture() }
        capture("effects_hierarchy_obsidian")
    }

    @Test
    fun effectsHierarchyGraphite() {
        surface(StudioThemeId.GRAPHITE_MONO) { EffectsHierarchyFixture() }
        capture("effects_hierarchy_graphite")
    }

    @Test
    fun effectsHierarchyTungsten() {
        surface(StudioThemeId.CINEMA_TUNGSTEN) { EffectsHierarchyFixture() }
        capture("effects_hierarchy_tungsten")
    }

    @Test
    fun effectsHierarchyObsidianFont15() {
        surface(StudioThemeId.OBSIDIAN_PRO, fontScale = 1.5f) { EffectsHierarchyFixture() }
        capture("effects_hierarchy_obsidian_font15")
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-320dpi")
    fun effectsHierarchyGraphite320Font13() {
        surface(StudioThemeId.GRAPHITE_MONO, fontScale = 1.3f) { EffectsHierarchyFixture() }
        capture("effects_hierarchy_graphite_320_font13")
    }

    // ------------------------------------------------------------------
    // Portrait timeline + contextual clip bar + anchored add menu (4)
    // ------------------------------------------------------------------

    @Test
    fun timelineClipBarObsidian() {
        surface(StudioThemeId.OBSIDIAN_PRO) { TimelineClipBarFixture() }
        captureScreen("timeline_clip_bar_obsidian")
    }

    @Test
    fun timelineClipBarGraphite() {
        surface(StudioThemeId.GRAPHITE_MONO) { TimelineClipBarFixture() }
        captureScreen("timeline_clip_bar_graphite")
    }

    @Test
    fun timelineClipBarObsidianFont15() {
        surface(StudioThemeId.OBSIDIAN_PRO, fontScale = 1.5f) { TimelineClipBarFixture() }
        captureScreen("timeline_clip_bar_obsidian_font15")
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-320dpi")
    fun timelineClipBarGraphite320Font13() {
        surface(StudioThemeId.GRAPHITE_MONO, fontScale = 1.3f) { TimelineClipBarFixture() }
        captureScreen("timeline_clip_bar_graphite_320_font13")
    }

    // ------------------------------------------------------------------
    // Portrait BSP AUDIO_MIXER leaf + Reduce Motion (2)
    // ------------------------------------------------------------------

    @Test
    fun bspAudioMixerLeafObsidianReduceMotion() {
        bspSurface(
            StudioThemeId.OBSIDIAN_PRO,
            lowerPane = WorkspacePaneType.AUDIO_MIXER,
            reduceMotion = true,
        )
        capture("bsp_audio_mixer_leaf_obsidian_reduce_motion")
    }

    @Test
    fun bspAudioMixerLeafGraphiteReduceMotion() {
        bspSurface(
            StudioThemeId.GRAPHITE_MONO,
            lowerPane = WorkspacePaneType.AUDIO_MIXER,
            reduceMotion = true,
        )
        capture("bsp_audio_mixer_leaf_graphite_reduce_motion")
    }

    // ------------------------------------------------------------------
    // Phone landscape horizontal BSP split (3)
    // ------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w832dp-h384dp-land-420dpi")
    fun phoneLandscapeObsidian() {
        bspSurface(StudioThemeId.OBSIDIAN_PRO, formFactor = WorkspaceFormFactor.PHONE_LANDSCAPE)
        capture("bsp_landscape_obsidian")
    }

    @Test
    @Config(qualifiers = "w832dp-h384dp-land-420dpi")
    fun phoneLandscapeGraphite() {
        bspSurface(StudioThemeId.GRAPHITE_MONO, formFactor = WorkspaceFormFactor.PHONE_LANDSCAPE)
        capture("bsp_landscape_graphite")
    }

    @Test
    @Config(qualifiers = "w832dp-h384dp-land-420dpi")
    fun phoneLandscapeTungsten() {
        bspSurface(StudioThemeId.CINEMA_TUNGSTEN, formFactor = WorkspaceFormFactor.PHONE_LANDSCAPE)
        capture("bsp_landscape_tungsten")
    }

    // ------------------------------------------------------------------
    // Foldable + Tablet Portrait + Tablet Landscape + Desktop Expanded (5)
    // ------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w756dp-h944dp-420dpi")
    fun foldableUnfoldedObsidian() {
        bspSurface(StudioThemeId.OBSIDIAN_PRO, formFactor = WorkspaceFormFactor.FOLDABLE_UNFOLDED)
        capture("bsp_foldable_obsidian")
    }

    @Test
    @Config(qualifiers = "w768dp-h1024dp-420dpi")
    fun tabletPortraitGraphite() {
        bspSurface(StudioThemeId.GRAPHITE_MONO, formFactor = WorkspaceFormFactor.TABLET_PORTRAIT)
        capture("bsp_tablet_portrait_graphite")
    }

    @Test
    @Config(qualifiers = "w768dp-h1024dp-420dpi")
    fun tabletPortraitTungsten() {
        bspSurface(StudioThemeId.CINEMA_TUNGSTEN, formFactor = WorkspaceFormFactor.TABLET_PORTRAIT)
        capture("bsp_tablet_portrait_tungsten")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-420dpi")
    fun tabletLandscapeObsidian() {
        bspSurface(StudioThemeId.OBSIDIAN_PRO, formFactor = WorkspaceFormFactor.TABLET_LANDSCAPE)
        capture("bsp_tablet_landscape_obsidian")
    }

    @Test
    @Config(qualifiers = "w1440dp-h900dp-land-420dpi")
    fun desktopExpandedGraphite() {
        bspSurface(StudioThemeId.GRAPHITE_MONO, formFactor = WorkspaceFormFactor.DESKTOP_EXPANDED)
        capture("bsp_desktop_expanded_graphite")
    }

    // ------------------------------------------------------------------
    // Compact non-fullscreen sheets (6)
    // ------------------------------------------------------------------

    @Test
    fun compactExportSheetObsidian() {
        surface(StudioThemeId.OBSIDIAN_PRO) { CompactExportSheetFixture() }
        captureScreen("sheet_export_obsidian")
    }

    @Test
    fun compactExportSheetGraphite() {
        surface(StudioThemeId.GRAPHITE_MONO) { CompactExportSheetFixture() }
        captureScreen("sheet_export_graphite")
    }

    @Test
    fun compactExportSheetTungsten() {
        surface(StudioThemeId.CINEMA_TUNGSTEN) { CompactExportSheetFixture() }
        captureScreen("sheet_export_tungsten")
    }

    @Test
    fun compactColorPickerSheetObsidian() {
        surface(StudioThemeId.OBSIDIAN_PRO) { CompactColorPickerSheetFixture() }
        captureScreen("sheet_color_picker_obsidian")
    }

    @Test
    fun compactColorPickerSheetGraphite() {
        surface(StudioThemeId.GRAPHITE_MONO) { CompactColorPickerSheetFixture() }
        captureScreen("sheet_color_picker_graphite")
    }

    @Test
    fun compactColorPickerSheetTungsten() {
        surface(StudioThemeId.CINEMA_TUNGSTEN) { CompactColorPickerSheetFixture() }
        captureScreen("sheet_color_picker_tungsten")
    }

    // ------------------------------------------------------------------
    // Compact StudioDialog + Save preset dialog + overflow preset menu (5)
    // ------------------------------------------------------------------

    @Test
    fun studioDialogObsidian() {
        surface(StudioThemeId.OBSIDIAN_PRO) { StudioDialogFixture() }
        captureScreen("dialog_project_settings_obsidian")
    }

    @Test
    fun studioDialogGraphite() {
        surface(StudioThemeId.GRAPHITE_MONO) { StudioDialogFixture() }
        captureScreen("dialog_project_settings_graphite")
    }

    @Test
    fun studioDialogTungsten() {
        surface(StudioThemeId.CINEMA_TUNGSTEN) { StudioDialogFixture() }
        captureScreen("dialog_project_settings_tungsten")
    }

    @Test
    fun saveWorkspacePresetDialogObsidian() {
        surface(StudioThemeId.OBSIDIAN_PRO) { SaveWorkspacePresetDialogFixture() }
        captureScreen("dialog_save_workspace_preset_obsidian")
    }

    @Test
    fun overflowPresetMenuGraphite() {
        surface(StudioThemeId.GRAPHITE_MONO) { OverflowPresetMenuFixture() }
        captureScreen("menu_workspace_presets_graphite")
    }

    // ------------------------------------------------------------------
    // Audio Mixer + VuBarLeaf Normal/Clipping (3)
    // ------------------------------------------------------------------

    @Test
    fun audioMixerObsidian() {
        surface(StudioThemeId.OBSIDIAN_PRO) { AudioMixerFixture() }
        capture("audio_mixer_obsidian")
    }

    @Test
    fun audioMixerGraphite() {
        surface(StudioThemeId.GRAPHITE_MONO) { AudioMixerFixture() }
        capture("audio_mixer_graphite")
    }

    @Test
    fun audioMixerTungsten() {
        surface(StudioThemeId.CINEMA_TUNGSTEN) { AudioMixerFixture() }
        capture("audio_mixer_tungsten")
    }

    // ------------------------------------------------------------------
    // Bipolar + unsigned StudioCapsuleSlider matrix (3)
    // ------------------------------------------------------------------

    @Test
    fun sliderMatrixObsidian() {
        surface(StudioThemeId.OBSIDIAN_PRO) { SliderMatrixFixture() }
        capture("slider_matrix_obsidian")
    }

    @Test
    fun sliderMatrixGraphite() {
        surface(StudioThemeId.GRAPHITE_MONO) { SliderMatrixFixture() }
        capture("slider_matrix_graphite")
    }

    @Test
    fun sliderMatrixTungsten() {
        surface(StudioThemeId.CINEMA_TUNGSTEN) { SliderMatrixFixture() }
        capture("slider_matrix_tungsten")
    }

    // ------------------------------------------------------------------
    // Empty/Error states + AppearanceSettingsCard (3)
    // ------------------------------------------------------------------

    @Test
    fun emptyStatesAppearanceObsidian() {
        surface(StudioThemeId.OBSIDIAN_PRO) { EmptyStatesAndAppearanceFixture(StudioThemeId.OBSIDIAN_PRO) }
        capture("empty_states_appearance_obsidian")
    }

    @Test
    fun emptyStatesAppearanceGraphite() {
        surface(StudioThemeId.GRAPHITE_MONO) { EmptyStatesAndAppearanceFixture(StudioThemeId.GRAPHITE_MONO) }
        capture("empty_states_appearance_graphite")
    }

    @Test
    fun emptyStatesAppearanceTungsten() {
        surface(StudioThemeId.CINEMA_TUNGSTEN) { EmptyStatesAndAppearanceFixture(StudioThemeId.CINEMA_TUNGSTEN) }
        capture("empty_states_appearance_tungsten")
    }
}
