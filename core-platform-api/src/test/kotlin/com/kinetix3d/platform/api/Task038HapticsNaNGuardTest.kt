package com.kinetix3d.platform.api

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * TASK-038 WS-1: NaN/Infinity vernier detent intensities must normalize to a
 * valid VibrationEffect scale instead of reaching addPrimitive and throwing.
 */
class Task038HapticsNaNGuardTest {
    @Test
    fun `NaN intensity normalizes to zero`() {
        assertEquals(0f, normalizeVernierDetentIntensity(Float.NaN))
    }

    @Test
    fun `negative infinity normalizes to zero`() {
        assertEquals(0f, normalizeVernierDetentIntensity(Float.NEGATIVE_INFINITY))
    }

    @Test
    fun `positive infinity clamps to one`() {
        assertEquals(1f, normalizeVernierDetentIntensity(Float.POSITIVE_INFINITY))
    }

    @Test
    fun `negative and zero intensities normalize to zero`() {
        assertEquals(0f, normalizeVernierDetentIntensity(-0.5f))
        assertEquals(0f, normalizeVernierDetentIntensity(-1f))
        assertEquals(0f, normalizeVernierDetentIntensity(0f))
    }

    @Test
    fun `valid intensity is preserved and upper bound clamps`() {
        assertEquals(0.4f, normalizeVernierDetentIntensity(0.4f))
        assertEquals(1f, normalizeVernierDetentIntensity(1f))
        assertEquals(1f, normalizeVernierDetentIntensity(2.5f))
    }
}
