package com.kinetix3d.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Task044ExportProgressSanitizerTest {
    @Test
    fun `sanitizeExportProgress clamps NaN and infinities`() {
        assertEquals(0f, sanitizeExportProgress(Float.NaN), 0f)
        assertEquals(0f, sanitizeExportProgress(Float.NEGATIVE_INFINITY), 0f)
        assertEquals(0f, sanitizeExportProgress(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, sanitizeExportProgress(-1f), 0f)
        assertEquals(1f, sanitizeExportProgress(2f), 0f)
        assertEquals(0.5f, sanitizeExportProgress(0.5f), 0f)
    }

    @Test
    fun `NaN progress cannot bypass 100ms throttle`() {
        val safe = sanitizeExportProgress(Float.NaN)
        assertTrue(shouldThrottleExportProgress(nowMs = 1050L, lastEmitMs = 1000L, safeProgress = safe))
        assertFalse(shouldThrottleExportProgress(nowMs = 1201L, lastEmitMs = 1000L, safeProgress = safe))
        val inf = sanitizeExportProgress(Float.POSITIVE_INFINITY)
        assertTrue(shouldThrottleExportProgress(nowMs = 1050L, lastEmitMs = 1000L, safeProgress = inf))
    }

    @Test
    fun `safe progress 1 bypasses throttle and valid values pass through`() {
        assertFalse(shouldThrottleExportProgress(nowMs = 1050L, lastEmitMs = 1000L, safeProgress = 1f))
        assertTrue(shouldThrottleExportProgress(nowMs = 1050L, lastEmitMs = 1000L, safeProgress = 0.99f))
        assertEquals(0f, sanitizeExportProgress(0f), 0f)
        assertEquals(1f, sanitizeExportProgress(1f), 0f)
    }
}
