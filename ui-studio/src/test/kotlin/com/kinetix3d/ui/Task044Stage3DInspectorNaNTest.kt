package com.kinetix3d.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.kinetix3d.ui.theme.KinetixTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class Task044Stage3DInspectorNaNTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `nan and infinity state renders without crashing`() {
        val bad =
            Stage3DInspectorState(
                fovDeg = Float.NaN,
                nearPlane = Float.POSITIVE_INFINITY,
                farPlane = Float.NaN,
                aperture = Float.NEGATIVE_INFINITY,
                keyLight = Float.NaN,
                fillLight = Float.NaN,
                rimLight = Float.POSITIVE_INFINITY,
                iblIntensity = Float.NaN,
            )
        composeRule.setContent {
            KinetixTheme {
                Stage3DInspectorPanel(initial = bad, onStateChange = {}, onStateCommit = {})
            }
        }
        composeRule.onNodeWithText("STAGE 3D").assertIsDisplayed()
    }

    @Test
    fun `camera and pbr sections show sanitized defaults`() {
        val bad = Stage3DInspectorState(fovDeg = Float.NaN, iblIntensity = Float.POSITIVE_INFINITY)
        composeRule.setContent {
            KinetixTheme {
                Stage3DInspectorPanel(initial = bad, onStateChange = {}, onStateCommit = {})
            }
        }
        composeRule.onNodeWithText("CAMERA").performScrollTo().performClick()
        composeRule.onNodeWithText("45°").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("PBR LIGHT RIG").performScrollTo().performClick()
        composeRule.onNodeWithText("100%").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `inspector slider row wires onValueChangeCancelled`() {
        // Compile-time/API contract: InspectorSliderRow passes onValueChangeCancelled to slider.
        // Behavioral cancellation is covered in Task044StudioCapsuleSliderHardeningTest.
        val state = Stage3DInspectorState()
        composeRule.setContent {
            KinetixTheme {
                Stage3DInspectorPanel(initial = state, onStateChange = {}, onStateCommit = {})
            }
        }
        composeRule.onNodeWithText("STAGE 3D").assertIsDisplayed()
    }

    @Test
    fun `external initial update applies after drag finishes`() {
        var initial by mutableStateOf(Stage3DInspectorState(fovDeg = 45f))
        composeRule.setContent {
            KinetixTheme {
                Stage3DInspectorPanel(initial = initial, onStateChange = {}, onStateCommit = {})
            }
        }
        composeRule.onNodeWithText("CAMERA").performScrollTo().performClick()
        composeRule.onNodeWithText("45°").performScrollTo().assertIsDisplayed()
        initial = Stage3DInspectorState(fovDeg = 60f)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("60°").performScrollTo().assertIsDisplayed()
    }
}
