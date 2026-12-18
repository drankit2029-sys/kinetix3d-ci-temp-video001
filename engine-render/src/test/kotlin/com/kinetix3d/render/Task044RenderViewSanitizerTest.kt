package com.kinetix3d.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Task044RenderViewSanitizerTest {
    @Test
    fun `sanitizePreviewScale returns default for NaN and infinities and clamps finite`() {
        assertEquals(0.25f, RenderViewInputSanitizer.sanitizePreviewScale(Float.NaN), 0f)
        assertEquals(0.25f, RenderViewInputSanitizer.sanitizePreviewScale(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0.25f, RenderViewInputSanitizer.sanitizePreviewScale(Float.NEGATIVE_INFINITY), 0f)
        assertEquals(0.1f, RenderViewInputSanitizer.sanitizePreviewScale(0f), 0f)
        assertEquals(1f, RenderViewInputSanitizer.sanitizePreviewScale(2f), 0f)
    }

    @Test
    fun `sanitizeViewerSplitFraction returns 1 for NaN and infinities and clamps finite`() {
        assertEquals(1f, RenderViewInputSanitizer.sanitizeViewerSplitFraction(Float.NaN), 0f)
        assertEquals(1f, RenderViewInputSanitizer.sanitizeViewerSplitFraction(Float.POSITIVE_INFINITY), 0f)
        assertEquals(1f, RenderViewInputSanitizer.sanitizeViewerSplitFraction(Float.NEGATIVE_INFINITY), 0f)
        assertEquals(0f, RenderViewInputSanitizer.sanitizeViewerSplitFraction(-1f), 0f)
        assertEquals(1f, RenderViewInputSanitizer.sanitizeViewerSplitFraction(2f), 0f)
    }

    @Test
    fun `sanitizers pass through valid values`() {
        assertEquals(0.5f, RenderViewInputSanitizer.sanitizePreviewScale(0.5f), 0f)
        assertEquals(0.1f, RenderViewInputSanitizer.sanitizePreviewScale(0.1f), 0f)
        assertEquals(1f, RenderViewInputSanitizer.sanitizePreviewScale(1f), 0f)
        assertEquals(0f, RenderViewInputSanitizer.sanitizeViewerSplitFraction(0f), 0f)
        assertEquals(0.25f, RenderViewInputSanitizer.sanitizeViewerSplitFraction(0.25f), 0f)
        assertEquals(1f, RenderViewInputSanitizer.sanitizeViewerSplitFraction(1f), 0f)
        val zero = RenderViewInputSanitizer.sanitizeViewerSplitFraction(-0f)
        assertTrue(zero == 0f && 1f / zero == Float.POSITIVE_INFINITY)
    }
}
