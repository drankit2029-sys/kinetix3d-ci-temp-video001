package com.kinetix3d.ui

import kotlin.test.Test
import kotlin.test.assertEquals

/** TASK-013C D-11: pure-JVM adaptive ruler ticks + focal-point pinch math. */
class TimelineRulerMathTest {
    @Test
    fun adaptiveStepAt24DpPerSecondPicks5s() {
        assertEquals(5_000_000L, computeAdaptiveRulerStepUs(24f))
    }

    @Test
    fun adaptiveStepAt240DpPerSecondPicksHalfSecond() {
        assertEquals(500_000L, computeAdaptiveRulerStepUs(240f))
    }

    @Test
    fun adaptiveStepAt64DpPerSecondPicks1s() {
        assertEquals(1_000_000L, computeAdaptiveRulerStepUs(64f))
    }

    @Test
    fun adaptiveStepAt32DpPerSecondPicks2s() {
        assertEquals(2_000_000L, computeAdaptiveRulerStepUs(32f))
    }

    @Test
    fun adaptiveStepAt12Point8DpPerSecondPicks5s() {
        assertEquals(5_000_000L, computeAdaptiveRulerStepUs(12.8f))
    }

    @Test
    fun adaptiveStepFallsBackToLargestStepWhenEven60sIsTooDense() {
        assertEquals(60_000_000L, computeAdaptiveRulerStepUs(1f))
    }

    @Test
    fun adaptiveStepNonPositiveOrNaNScaleClampsTo5s() {
        listOf(0f, -24f, Float.NaN, Float.POSITIVE_INFINITY).forEach { scale ->
            assertEquals(5_000_000L, computeAdaptiveRulerStepUs(scale), "scale=$scale")
        }
    }

    @Test
    fun adaptiveStepHonorsCustomMinLabelSpacing() {
        assertEquals(2_000_000L, computeAdaptiveRulerStepUs(64f, minLabelSpacingDp = 128f))
        // Invalid spacing falls back to the 64.dp default.
        assertEquals(1_000_000L, computeAdaptiveRulerStepUs(64f, minLabelSpacingDp = 0f))
        assertEquals(1_000_000L, computeAdaptiveRulerStepUs(64f, minLabelSpacingDp = Float.NaN))
    }

    @Test
    fun rulerTickLabelsBelowOneMinute() {
        assertEquals("0s", formatRulerTickLabel(0L))
        assertEquals("0.5s", formatRulerTickLabel(500_000L))
        assertEquals("1s", formatRulerTickLabel(1_000_000L))
        assertEquals("12s", formatRulerTickLabel(12_000_000L))
        assertEquals("59.5s", formatRulerTickLabel(59_500_000L))
    }

    @Test
    fun rulerTickLabelsMinutesWithHalfSecondSuffix() {
        assertEquals("1:00", formatRulerTickLabel(60_000_000L))
        assertEquals("1:00.5", formatRulerTickLabel(60_500_000L))
        assertEquals("2:05", formatRulerTickLabel(125_000_000L))
        assertEquals("2:05.5", formatRulerTickLabel(125_500_000L))
        // Negative timestamps clamp to zero rather than rendering a minus sign.
        assertEquals("0s", formatRulerTickLabel(-1_000_000L))
    }

    @Test
    fun pinchZoomScrollKeepsFocalPointStable() {
        assertEquals(250, computePinchZoomScrollPx(72f, 144f, 100f, 50f))
        assertEquals(25, computePinchZoomScrollPx(72f, 36f, 100f, 50f))
        val scale = 2f
        val oldScroll = 80f
        val focal = 40f
        val newScroll = computePinchZoomScrollPx(50f, 50f * scale, oldScroll, focal)
        assertEquals(((oldScroll + focal) * scale - focal).toInt(), newScroll)
    }

    @Test
    fun pinchZoomScrollGuardsInvalidScale() {
        assertEquals(100, computePinchZoomScrollPx(0f, 144f, 100f, 50f))
        assertEquals(100, computePinchZoomScrollPx(-72f, 144f, 100f, 50f))
        assertEquals(100, computePinchZoomScrollPx(72f, Float.NaN, 100f, 50f))
        assertEquals(0, computePinchZoomScrollPx(72f, 144f, 0f, 0f))
    }
}
