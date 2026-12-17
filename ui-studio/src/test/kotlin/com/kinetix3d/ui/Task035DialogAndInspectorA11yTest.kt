package com.kinetix3d.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.inspector.ColorWheelDefaults
import com.kinetix3d.ui.inspector.ColorWheelsSection
import com.kinetix3d.ui.inspector.InspectorParamSlider
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.theme.isCompactLandscapeIme
import com.kinetix3d.ui.workspace.BspSizeDp
import com.kinetix3d.ui.workspace.BspSplitModeOverlay
import com.kinetix3d.ui.workspace.WorkspaceBspController
import com.kinetix3d.ui.workspace.WorkspaceFormFactor
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** TASK-035 WS-2: pill dialog semantics/IME + opt-in 48.dp inspector/BSP targets. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task035DialogAndInspectorA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    @Config(qualifiers = "w412dp-h360dp-420dpi")
    fun `precision pill dialog at 360dp keeps keypad ok cancel reachable`() {
        composeRule.setContent {
            KinetixTheme {
                PrecisionValuePill(label = "Opacity", valueText = "0.500")
            }
        }
        composeRule.onNodeWithText("0.500").performClick()
        listOf("7", "4", "1", "0", ".", "-", "CLR").forEach { key ->
            composeRule.onNodeWithText(key).assertExists()
        }
        composeRule.onNodeWithText("CLR").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("OK").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").assertIsDisplayed()
    }

    @Test
    fun `precision pill ime done commits draft and field exposes label value semantics`() {
        var committed: String? = null
        composeRule.setContent {
            KinetixTheme {
                PrecisionValuePill(label = "Opacity", valueText = "12", onCommit = { committed = it })
            }
        }
        composeRule.onNodeWithText("12").performClick()
        composeRule.onNodeWithContentDescription("Opacity value").performImeAction()
        composeRule.runOnIdle { assertEquals("12", committed) }
        composeRule.onNodeWithText("OK").assertDoesNotExist()
    }

    @Test
    fun `value only pill exposes merged label colon value semantics`() {
        composeRule.setContent {
            KinetixTheme {
                PrecisionValuePill(label = "Opacity", valueText = "0.500", showLabel = false)
            }
        }
        composeRule.onNodeWithContentDescription("Opacity: 0.500").assertExists()
        // Child Text stays un-cleared: text-based lookups keep matching.
        composeRule.onAllNodesWithText("0.500").assertCountEquals(1)
    }

    @Test
    fun `compact landscape ime trigger requires short screen and visible ime`() {
        assertTrue(isCompactLandscapeIme(360, 600))
        assertFalse(isCompactLandscapeIme(360, 0))
    }

    @Test
    fun `color wheels section forwards 48dp target to segment items`() {
        composeRule.setContent {
            KinetixTheme {
                ColorWheelsSection(
                    nodeId = "node-1",
                    wheels =
                        listOf(
                            ColorWheelDefaults.lift,
                            ColorWheelDefaults.gamma,
                            ColorWheelDefaults.gain,
                        ),
                    minTouchTarget = 48.dp,
                )
            }
        }
        listOf("Lift", "Gamma", "Gain").forEach { label ->
            composeRule.onNodeWithText(label).assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        }
    }

    @Test
    fun `inspector param slider forwards 48dp target to pill reset and keyframe`() {
        composeRule.setContent {
            KinetixTheme {
                InspectorParamSlider(
                    pointerKey = "exposure",
                    tagKey = "exposure",
                    label = "Exposure",
                    valueText = "0.50",
                    min = 0f,
                    max = 1f,
                    currentValue = 0.5f,
                    isInt = false,
                    defaultValue = 0.5f,
                    showReset = true,
                    showPrecisionInput = true,
                    showKeyframe = true,
                    minTouchTarget = 48.dp,
                )
            }
        }
        composeRule
            .onNode(hasContentDescription("Exposure: 0.50") and hasClickAction())
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithContentDescription("Reset Exposure")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithContentDescription("Toggle keyframe for Exposure")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    private fun assertCancelTarget(formFactor: WorkspaceFormFactor) {
        val controller = WorkspaceBspController(formFactor)
        composeRule.setContent {
            KinetixTheme {
                BspSplitModeOverlay(
                    root = controller.rootState.value,
                    controller = controller,
                    containerSizeDp = BspSizeDp(widthDp = 412f, heightDp = 915f),
                    minTouchTarget = 48.dp,
                )
            }
        }
        val cancel = composeRule.onNodeWithContentDescription("Cancel split mode")
        cancel.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        cancel.assert(hasClickAction())
        cancel.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
    }

    @Test
    fun `bsp split mode cancel meets 48dp in phone landscape`() {
        assertCancelTarget(WorkspaceFormFactor.PHONE_LANDSCAPE)
    }

    @Test
    fun `bsp split mode cancel meets 48dp in compact portrait`() {
        assertCancelTarget(WorkspaceFormFactor.COMPACT_PORTRAIT)
    }
}
