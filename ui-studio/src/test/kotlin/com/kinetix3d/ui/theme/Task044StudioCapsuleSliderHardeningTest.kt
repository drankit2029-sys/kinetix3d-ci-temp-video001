package com.kinetix3d.ui.theme

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task044StudioCapsuleSliderHardeningTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `nan value and inverted range compose cleanly`() {
        composeRule.setContent {
            KinetixTheme {
                StudioCapsuleSlider(
                    label = "Opacity",
                    value = Float.NaN,
                    valueRange = 10f..0f,
                    formattedValue = "nan",
                    onValueChange = {},
                    onValueChangeFinished = {},
                )
            }
        }
        composeRule.onNodeWithText("Opacity").assertIsDisplayed()
    }

    @Test
    fun `computeCapsuleFillSpan returns finite pairs for NaN infinity and inverted ranges`() {
        val cases =
            listOf(
                Triple(Float.NaN, 0f..1f, false),
                Triple(Float.POSITIVE_INFINITY, 0f..1f, false),
                Triple(0.5f, 1f..0f, false),
                Triple(0.5f, Float.NaN..1f, true),
            )
        for ((value, range, bipolar) in cases) {
            val (start, end) = computeCapsuleFillSpan(value, range, bipolar)
            assertTrue(start.isFinite() && end.isFinite())
            assertTrue(start in 0f..1f)
            assertTrue(end in 0f..1f)
            assertTrue(start <= end)
        }
    }

    @Test
    fun `sanitizeSliderRange handles NaN bounds and produces valid range`() {
        val nanStart = sanitizeSliderRange(Float.NaN..1f)
        assertTrue(nanStart.start.isFinite() && nanStart.endInclusive.isFinite())
        assertTrue(nanStart.endInclusive > nanStart.start)
        val nanBoth = sanitizeSliderRange(Float.NaN..Float.NaN)
        assertTrue(nanBoth.endInclusive > nanBoth.start)
        val inverted = sanitizeSliderRange(5f..2f)
        assertEquals(2f, inverted.start, 0f)
        assertEquals(5f, inverted.endInclusive, 0f)
    }

    @Test
    fun `mid drag cancellation restores pre drag value and invokes callback`() {
        var value by mutableStateOf(0.5f)
        var cancelled = false
        composeRule.setContent {
            KinetixTheme {
                StudioCapsuleSlider(
                    label = "Gain",
                    value = value,
                    valueRange = 0f..1f,
                    formattedValue = "%.2f".format(value),
                    onValueChange = { value = it },
                    onValueChangeFinished = {},
                    onValueChangeCancelled = { cancelled = true },
                )
            }
        }
        composeRule.onNodeWithText("Gain").performTouchInput {
            down(center)
            moveBy(
                androidx.compose.ui.geometry
                    .Offset(viewConfiguration.touchSlop + 40f, 0f),
            )
            cancel()
        }
        composeRule.waitForIdle()
        assertEquals(0.5f, value, 0.001f)
        assertTrue(cancelled)
    }
}
