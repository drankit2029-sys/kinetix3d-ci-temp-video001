package com.kinetix3d.ui

import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsToggleable
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.timeline.TimelineClipContextMenu
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TASK-036 WS-2: low-RAM export insets/wrapping, particle & inspector toggleable semantics, clip menu 48.dp. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task036ExportAndPanelA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun setContentWithFontScale(
        fontScale: Float,
        content: @Composable () -> Unit,
    ) {
        composeRule.setContent {
            KinetixTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                    content()
                }
            }
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp")
    fun `low ram running at 320dp applies safe drawing insets and keeps 48dp targets`() {
        val exportState =
            MutableStateFlow<ExportState>(
                ExportState.Running(progress = 0.4f, completedFrames = 10, totalFrames = 25, etaSeconds = 12),
            )
        var hostView: View? = null
        setContentWithFontScale(1.5f) {
            hostView = LocalView.current
            LowRamExportProgressScreen(
                exportStateFlow = exportState,
                onCancel = {},
                projectLabel = "Holiday montage final cut with a very long project label",
            )
        }
        composeRule.onNodeWithTag("low_ram_export_root").assertExists()
        composeRule.onNodeWithText("Cancel").assertHeightIsAtLeast(48.dp)
        val rootBefore = composeRule.onNodeWithTag("low_ram_export_root").getBoundsInRoot()
        val cardBefore = composeRule.onNodeWithTag("low_ram_export_card").getBoundsInRoot()
        composeRule.runOnUiThread {
            ViewCompat.dispatchApplyWindowInsets(
                hostView!!,
                WindowInsetsCompat
                    .Builder()
                    .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 96, 0, 0))
                    .build(),
            )
        }
        composeRule.waitForIdle()
        val rootAfter = composeRule.onNodeWithTag("low_ram_export_root").getBoundsInRoot()
        val cardAfter = composeRule.onNodeWithTag("low_ram_export_card").getBoundsInRoot()
        // fillMaxSize root keeps the full window; only the centered card shifts by insetTop / 2.
        assertEquals(rootBefore, rootAfter)
        val topShiftDp = (cardAfter.top - cardBefore.top).value
        val bottomShiftDp = (cardAfter.bottom - cardBefore.bottom).value
        assertTrue(abs(topShiftDp - 48f) <= 1f, "card top shift $topShiftDp != 48dp")
        assertTrue(abs(bottomShiftDp - 48f) <= 1f, "card bottom shift $bottomShiftDp != 48dp")

        composeRule.runOnIdle { exportState.value = ExportState.Success(uri = "content://out.mp4", frames = 25) }
        listOf("Open", "Share", "Done").forEach { label ->
            composeRule.onNodeWithText(label).assertHeightIsAtLeast(48.dp)
        }
        composeRule.runOnIdle { exportState.value = ExportState.Failure("Encoder failed on frame 12: surface lost") }
        composeRule.onNodeWithText("Retry").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Done").assertHeightIsAtLeast(48.dp)
    }

    @Test
    @Config(qualifiers = "w568dp-h320dp-320dpi")
    fun `low ram compact landscape keeps cancel and done scroll reachable at 48dp`() {
        val exportState =
            MutableStateFlow<ExportState>(
                ExportState.Running(progress = 0.2f, completedFrames = 5, totalFrames = 30),
            )
        composeRule.setContent {
            KinetixTheme {
                LowRamExportProgressScreen(exportStateFlow = exportState, onCancel = {}, projectLabel = "Compact")
            }
        }
        composeRule
            .onNodeWithText("Cancel")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.runOnIdle { exportState.value = ExportState.Success(uri = "content://out.mp4", frames = 30) }
        composeRule
            .onNodeWithText("Done")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    @Config(qualifiers = "w840dp-h600dp-320dpi")
    fun `low ram wide layout caps the card at 520dp`() {
        val exportState = MutableStateFlow<ExportState>(ExportState.Running(progress = 0.5f))
        composeRule.setContent {
            KinetixTheme {
                LowRamExportProgressScreen(exportStateFlow = exportState, onCancel = {})
            }
        }
        val cardBounds = composeRule.onNodeWithTag("low_ram_export_card").getBoundsInRoot()
        val cardWidth = cardBounds.right - cardBounds.left
        assertTrue(cardWidth <= 520.dp + 1.dp, "card width $cardWidth exceeds 520dp")
        val rootBounds = composeRule.onNodeWithTag("low_ram_export_root").getBoundsInRoot()
        assertTrue(cardWidth < rootBounds.right - rootBounds.left, "card $cardWidth not narrower than root")
    }

    @Test
    fun `particles physics toggles expose toggleable state and 48dp targets`() {
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Particles3DPhysicsPanel(layoutMode = StudioLayoutMode.COMPACT_PORTRAIT)
                }
            }
        }
        composeRule
            .onNodeWithText("Ground plane")
            .performScrollTo()
            .assertIsToggleable()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule
            .onNodeWithText("Ground plane")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
        composeRule
            .onNodeWithText("Sphere collider")
            .performScrollTo()
            .assertIsToggleable()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule
            .onNodeWithText("Sphere collider")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp")
    fun `clip context menu keeps 48dp row and single line label at 15x font scale`() {
        setContentWithFontScale(1.5f) {
            Box(Modifier.fillMaxSize()) {
                TimelineClipContextMenu(expanded = true, onDismissRequest = {}, onOpenNodeStudio = {})
            }
        }
        composeRule
            .onNodeWithTag("clip_long_press_open_node_comp")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        // Unmerged text bounds: a wrapped two-line label would exceed the 48.dp row at 1.5x.
        val textBounds =
            composeRule
                .onNodeWithText(
                    "Open in Node Comp",
                    useUnmergedTree = true,
                ).getBoundsInRoot()
        val textHeight = textBounds.bottom - textBounds.top
        assertTrue(textHeight <= 48.dp, "label wrapped: $textHeight > 48dp")
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp")
    fun `stage 3d inspector at 320dp keeps glb camera and rig controls at 48dp`() {
        setContentWithFontScale(1.5f) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                Stage3DInspectorPanel(
                    loadedModelName = "model.glb",
                    onRemoveGlb = {},
                    glbError = "bad header",
                )
            }
        }
        composeRule
            .onNodeWithTag("stage3d_replace_glb")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
        composeRule.onNodeWithText("Replace .glb").assertExists()
        composeRule
            .onNodeWithTag("stage3d_clear_glb")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
        composeRule
            .onNodeWithText("Dismiss")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
        composeRule
            .onNodeWithText(
                "Reset Camera",
            ).performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)

        composeRule.onNodeWithText("CAMERA").performScrollTo().performClick()
        composeRule
            .onNodeWithContentDescription("Insert 3D camera keyframe")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
        composeRule.onNodeWithText("Key Camera").assertExists()

        composeRule.onNodeWithText("PBR LIGHT RIG").performScrollTo().performClick()
        composeRule
            .onNodeWithText("Auto-IBL probe")
            .performScrollTo()
            .assertIsToggleable()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
            .assertHeightIsAtLeast(48.dp)

        composeRule.onNodeWithText("TRANSPARENCY").performScrollTo().performClick()
        composeRule
            .onNodeWithText("WBOIT (weighted blended OIT)")
            .performScrollTo()
            .assertIsToggleable()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
            .assertHeightIsAtLeast(48.dp)
    }
}
