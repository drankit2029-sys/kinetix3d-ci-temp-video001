package com.kinetix3d.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.theme.KinetixTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TASK-060 WS-2: responsive Stage3D / Particles IBL, Bokeh, culling and lock behaviour. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task060Stage3DInspectorUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun compactFontScale(content: @Composable () -> Unit) {
        composeRule.setContent {
            KinetixTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f),
                ) {
                    content()
                }
            }
        }
    }

    private fun scrollColumn(content: @Composable () -> Unit) {
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    content()
                }
            }
        }
    }

    private fun stateDescriptionOf(tag: String): String? {
        val config = composeRule.onNodeWithTag(tag).fetchSemanticsNode().config
        return config.getOrNull(SemanticsProperties.StateDescription)
    }

    // ---------------- 1. compact portrait, fontScale 2.0 ----------------

    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h640dp-420dpi")
    fun `compact 2x font scale keeps stage camera and pbr controls usable`() {
        compactFontScale {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                Stage3DInspectorPanel()
            }
        }
        composeRule.onNodeWithText("CAMERA").performScrollTo().performClick()
        composeRule.onNodeWithTag("stage3d_fov").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("stage3d_aperture_bokeh").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("stage3d_focus_distance").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Scene camera focus & aperture").performScrollTo().assertExists()

        composeRule.onNodeWithText("PBR LIGHT RIG").performScrollTo().performClick()
        val rootRight = composeRule.onRoot().getBoundsInRoot().right
        listOf("stage3d_ibl_mode_scalar", "stage3d_ibl_mode_sh_l2").forEach { tag ->
            val chip = composeRule.onNodeWithTag(tag).performScrollTo()
            chip.assertHeightIsAtLeast(48.dp)
            assertTrue(chip.getBoundsInRoot().right <= rootRight, "$tag overflows the panel")
        }
        composeRule.onNodeWithText("SH-L2 Cubemap").assertExists()
        composeRule.onNodeWithTag("stage3d_toggle_auto_ibl").performScrollTo().assertHeightIsAtLeast(48.dp)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h640dp-420dpi")
    fun `compact 2x font scale stacks the locked pbr unlock button`() {
        var attempts = 0
        compactFontScale {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                Stage3DInspectorPanel(isLocked = true, onLockedAttempt = { attempts++ })
            }
        }
        composeRule.onNodeWithText("PBR LIGHT RIG").performScrollTo().performClick()
        val slider = composeRule.onNodeWithTag("stage3d_ibl_intensity").performScrollTo()
        slider.assertIsNotEnabled()
        val unlock = composeRule.onNodeWithTag("stage3d_ibl_intensity_lock").performScrollTo()
        unlock.assertHeightIsAtLeast(48.dp)
        val sliderBounds = slider.getBoundsInRoot()
        val unlockBounds = unlock.getBoundsInRoot()
        assertTrue(
            unlockBounds.top >= sliderBounds.bottom - 1.dp,
            "unlock must stack below the slider: slider=$sliderBounds unlock=$unlockBounds",
        )
        unlock.performClick()
        assertEquals(1, attempts)
    }

    // ---------------- 2. compact landscape ----------------

    @Test
    @Config(sdk = [35], qualifiers = "w640dp-h320dp-320dpi")
    fun `compact landscape renders scrolls and commits both panels`() {
        var stageCommits = 0
        var particleCommits = 0
        scrollColumn {
            Stage3DInspectorPanel(onStateCommit = { stageCommits++ })
            Particles3DPhysicsPanel(onStateCommit = { particleCommits++ })
        }
        composeRule.onNodeWithText("CAMERA").performScrollTo().performClick()
        composeRule
            .onNodeWithTag("stage3d_focus_distance")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(10f) }
        assertEquals(1, stageCommits)

        composeRule.onNodeWithTag("particles3d_culling_bokeh_header").performScrollTo().performClick()
        composeRule.onNodeWithTag("particles3d_toggle_bokeh_dof").performScrollTo().performClick()
        assertEquals(1, particleCommits)
    }

    // ---------------- 3. phone ----------------

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp-420dpi")
    fun `phone probe mode toggles to sh l2 and commits once`() {
        val commits = mutableListOf<Stage3DInspectorState>()
        scrollColumn { Stage3DInspectorPanel(onStateCommit = { commits += it }) }
        composeRule.onNodeWithText("PBR LIGHT RIG").performScrollTo().performClick()
        composeRule.onNodeWithTag("stage3d_ibl_mode_scalar").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("stage3d_ibl_mode_sh_l2").performScrollTo().performClick()
        composeRule.onNodeWithTag("stage3d_ibl_mode_sh_l2").assertIsSelected()
        assertEquals(1, commits.size)
        assertEquals(IBL_PROBE_SH_L2, commits.last().iblProbeMode)
    }

    // ---------------- 4. foldable ----------------

    @Test
    @Config(sdk = [35], qualifiers = "w673dp-h841dp-420dpi")
    fun `foldable expands both panels and reaches all controls`() {
        scrollColumn {
            Stage3DInspectorPanel()
            Particles3DPhysicsPanel()
        }
        composeRule.onNodeWithText("CAMERA").performScrollTo().performClick()
        composeRule.onNodeWithTag("stage3d_focus_distance").performScrollTo().assertExists()
        composeRule.onNodeWithText("PBR LIGHT RIG").performScrollTo().performClick()
        composeRule.onNodeWithTag("stage3d_ibl_mode_sh_l2").performScrollTo().assertExists()
        composeRule.onNodeWithTag("particles3d_culling_bokeh_header").performScrollTo().performClick()
        composeRule.onNodeWithTag("particles3d_bokeh_fstop").performScrollTo().assertExists()
    }

    // ---------------- 5. tablet ----------------

    @Test
    @Config(sdk = [35], qualifiers = "w840dp-h1280dp-320dpi")
    fun `tablet lays out stage bokeh and particles bokeh card`() {
        scrollColumn {
            Stage3DInspectorPanel()
            Particles3DPhysicsPanel()
        }
        composeRule.onNodeWithText("CAMERA").performScrollTo().performClick()
        composeRule.onNodeWithTag("stage3d_aperture_bokeh").performScrollTo().assertExists()
        composeRule.onNodeWithTag("stage3d_focus_distance").performScrollTo().assertExists()
        composeRule.onNodeWithTag("particles3d_culling_bokeh_header").performScrollTo().performClick()
        composeRule.onNodeWithTag("particles3d_bokeh_focus_distance").performScrollTo().assertExists()
        composeRule.onNodeWithTag("particles3d_bokeh_fstop").performScrollTo().assertExists()
    }

    // ---------------- 6. desktop ----------------

    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h800dp-160dpi")
    fun `desktop lays out probe selector and culling card`() {
        scrollColumn {
            Stage3DInspectorPanel()
            Particles3DPhysicsPanel()
        }
        composeRule.onNodeWithText("PBR LIGHT RIG").performScrollTo().performClick()
        composeRule.onNodeWithTag("stage3d_ibl_mode_scalar").performScrollTo().assertExists()
        composeRule.onNodeWithTag("stage3d_ibl_mode_sh_l2").performScrollTo().assertExists()
        composeRule.onNodeWithTag("particles3d_culling_bokeh_header").performScrollTo().performClick()
        listOf(
            "particles3d_toggle_frustum_cull",
            "particles3d_toggle_depth_sort",
            "particles3d_toggle_bokeh_dof",
        ).forEach { tag -> composeRule.onNodeWithTag(tag).performScrollTo().assertExists() }
    }

    // ---------------- 7. cap badges ----------------

    @Test
    fun `tier1 cap badge shows 50k export`() {
        scrollColumn { Particles3DPhysicsPanel(isTier3 = false) }
        composeRule.onNodeWithText("≤ 20k prev · ≤ 50k exp").assertExists()
    }

    @Test
    fun `tier3 cap badge shows 8k export`() {
        scrollColumn { Particles3DPhysicsPanel(isTier3 = true) }
        composeRule.onNodeWithText("≤ 2k prev · ≤ 8k exp").assertExists()
    }

    // ---------------- 8. culling & bokeh card ----------------

    @Test
    fun `culling bokeh card is collapsed by default and enables sliders with bokeh`() {
        scrollColumn { Particles3DPhysicsPanel() }
        val header = composeRule.onNodeWithTag("particles3d_culling_bokeh_header").performScrollTo()
        header.assertHeightIsAtLeast(48.dp)
        assertEquals("Collapsed", stateDescriptionOf("particles3d_culling_bokeh_header"))
        header.performClick()
        assertEquals("Expanded", stateDescriptionOf("particles3d_culling_bokeh_header"))
        listOf(
            "particles3d_toggle_frustum_cull" to "On",
            "particles3d_toggle_depth_sort" to "On",
            "particles3d_toggle_bokeh_dof" to "Off",
        ).forEach { (tag, expected) ->
            composeRule
                .onNodeWithTag(tag)
                .performScrollTo()
                .assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expected))
        }
        composeRule.onNodeWithTag("particles3d_bokeh_focus_distance").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("particles3d_bokeh_fstop").performScrollTo().assertIsNotEnabled()

        composeRule.onNodeWithTag("particles3d_toggle_bokeh_dof").performScrollTo().performClick()
        val focus = composeRule.onNodeWithTag("particles3d_bokeh_focus_distance").performScrollTo()
        focus.assertHeightIsAtLeast(48.dp)
        focus.assert(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        composeRule
            .onNodeWithTag("particles3d_bokeh_fstop")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(4f) }
        composeRule.onNodeWithContentDescription("f-stop: f/4.0").assertExists()
    }

    // ---------------- 9. lock guard & NaN resilience ----------------

    @Test
    fun `locked particles route attempts and sanitize non finite bokeh`() {
        var attempts = 0
        scrollColumn {
            Particles3DPhysicsPanel(
                initial =
                    Particles3DPhysicsState(
                        bokehFocusDistance = Float.NaN,
                        bokehFStop = Float.POSITIVE_INFINITY,
                    ),
                isLocked = true,
                onLockedAttempt = { attempts++ },
            )
        }
        composeRule
            .onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Locked"))
            .assertExists()
        composeRule.onNodeWithTag("particles3d_culling_bokeh_header").performScrollTo().performClick()
        composeRule.onNodeWithTag("particles3d_toggle_frustum_cull").performScrollTo().performClick()
        assertEquals(1, attempts)
        composeRule.onNodeWithTag("particles3d_bokeh_focus_distance").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("particles3d_bokeh_focus_distance_lock").performScrollTo().performClick()
        assertEquals(2, attempts)
        composeRule.onNodeWithContentDescription("Focus: 5.0m").assertExists()
        composeRule.onNodeWithContentDescription("f-stop: f/2.8").assertExists()
    }

    // ---------------- 10. reset, presets and re-sync ----------------

    @Test
    fun `reset camera commits defaults and shows polite feedback`() {
        val commits = mutableListOf<Stage3DInspectorState>()
        scrollColumn {
            Stage3DInspectorPanel(
                initial = Stage3DInspectorState(fovDeg = 60f, focusDistance = 20f),
                onStateCommit = { commits += it },
            )
        }
        composeRule.onNodeWithTag("stage3d_reset_camera").performScrollTo().performClick()
        assertEquals(1, commits.size)
        assertEquals(45f, commits.last().fovDeg)
        assertEquals(5f, commits.last().focusDistance)
        val feedback = composeRule.onNodeWithText("Camera reset to defaults").performScrollTo().fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, feedback.config[SemanticsProperties.LiveRegion])
    }

    @Test
    fun `reset camera delegates to host without double commit`() {
        var hostResets = 0
        val commits = mutableListOf<Stage3DInspectorState>()
        scrollColumn {
            Stage3DInspectorPanel(
                onResetCamera = { hostResets++ },
                onStateCommit = { commits += it },
            )
        }
        composeRule.onNodeWithTag("stage3d_reset_camera").performScrollTo().performClick()
        assertEquals(1, hostResets)
        assertEquals(0, commits.size)
        composeRule.onNodeWithText("Camera reset to defaults").performScrollTo().assertExists()
    }

    @Test
    fun `light presets preserve probe mode while reset restores scalar`() {
        val commits = mutableListOf<Stage3DInspectorState>()
        scrollColumn {
            Stage3DInspectorPanel(
                initial = Stage3DInspectorState(iblProbeMode = IBL_PROBE_SH_L2),
                onStateCommit = { commits += it },
            )
        }
        composeRule.onNodeWithText("PBR LIGHT RIG").performScrollTo().performClick()
        composeRule.onNodeWithTag("stage3d_light_preset_studio").performScrollTo().performClick()
        assertEquals(IBL_PROBE_SH_L2, commits.last().iblProbeMode)
        composeRule.onNodeWithTag("stage3d_light_preset_reset").performScrollTo().performClick()
        assertEquals(IBL_PROBE_SCALAR, commits.last().iblProbeMode)
    }

    @Test
    fun `external initial update resyncs bokeh focus`() {
        var initial by mutableStateOf(Particles3DPhysicsState(bokehDofEnabled = true))
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Particles3DPhysicsPanel(initial = initial, onStateCommit = { initial = it })
                }
            }
        }
        composeRule.onNodeWithTag("particles3d_culling_bokeh_header").performScrollTo().performClick()
        composeRule
            .onNodeWithTag("particles3d_bokeh_focus_distance")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(12f) }
        composeRule.onNodeWithContentDescription("Focus: 12.0m").assertExists()
        composeRule.runOnIdle {
            initial = Particles3DPhysicsState(bokehDofEnabled = true, bokehFocusDistance = 30f)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Focus: 30.0m").assertExists()
    }
}
