package com.kinetix3d.ui.inspector

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.kinetix3d.ui.theme.KinetixTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TASK-043 WS-2: inspector readout/slider math never leaks NaN/Infinity into strings or ranges. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task043InspectorParamControlsNaNTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `format inspector value sanitizes non finite input`() {
        assertEquals("0", formatInspectorValue(Float.NaN, true))
        assertEquals("0.00", formatInspectorValue(Float.POSITIVE_INFINITY, false))
        assertEquals("0.00", formatInspectorValue(Float.NEGATIVE_INFINITY, false))
        assertEquals("42", formatInspectorValue(42.4f, true))
        assertEquals("1.50", formatInspectorValue(1.5f, false))
    }

    @Test
    fun `normalize slider value handles NaN and inverted or non finite ranges`() {
        assertEquals(0f, normalizeSliderValue(Float.NaN, true, 0f, 10f))
        assertEquals(0f, normalizeSliderValue(Float.POSITIVE_INFINITY, false, 0f, 10f))
        // Inverted range is ordered instead of throwing from coerceIn.
        assertEquals(5f, normalizeSliderValue(5f, false, 10f, 0f))
        assertEquals(10f, normalizeSliderValue(50f, false, 10f, 0f))
        // Non-finite bounds collapse onto the finite fallback range.
        assertEquals(0f, normalizeSliderValue(Float.NaN, false, Float.NaN, Float.POSITIVE_INFINITY))
        val collapsed = normalizeSliderValue(7f, false, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY)
        assertTrue(collapsed.isFinite())
        assertEquals(0f, collapsed)
    }

    @Test
    fun `inspector slider composes with NaN current value and finite range`() {
        composeRule.setContent {
            KinetixTheme {
                InspectorParamSlider(
                    pointerKey = "nan",
                    tagKey = "nan",
                    label = "Opacity",
                    valueText = "NaN",
                    min = 0f,
                    max = 1f,
                    currentValue = Float.NaN,
                    isInt = false,
                )
            }
        }
        val info =
            composeRule
                .onNodeWithTag("inspector_slider_nan")
                .fetchSemanticsNode()
                .config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(0f..1f, info.range)
        assertEquals(0f, info.current)
    }

    @Test
    fun `inspector slider sanitizes non finite bounds and default`() {
        composeRule.setContent {
            KinetixTheme {
                InspectorParamSlider(
                    pointerKey = "bounds",
                    tagKey = "bounds",
                    label = "Gain",
                    valueText = "x",
                    min = Float.NaN,
                    max = Float.POSITIVE_INFINITY,
                    currentValue = Float.NaN,
                    isInt = false,
                    defaultValue = Float.NaN,
                )
            }
        }
        val info =
            composeRule
                .onNodeWithTag("inspector_slider_bounds")
                .fetchSemanticsNode()
                .config[SemanticsProperties.ProgressBarRangeInfo]
        // TASK-044 B003-07: a degenerate range is widened to nextUp so ProgressBarRangeInfo never
        // receives an empty range (see RESULT-WAVE-044.md).
        assertEquals(0f..Math.nextUp(0f), info.range)
        composeRule.onNodeWithTag("inspector_reset_bounds").assertDoesNotExist()
    }
}
