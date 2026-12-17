package com.kinetix3d.render.export

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TASK-045 WS-1: non-finite frame-rate guards + monotonic frame timestamps. */
class Task045ExportRangePolicySanitizeTest {
    @Test
    fun `sanitizeFps rejects non finite and out of range rates`() {
        assertEquals(30.0, ExportRangePolicy.sanitizeFps(Double.NaN))
        assertEquals(30.0, ExportRangePolicy.sanitizeFps(Double.POSITIVE_INFINITY))
        assertEquals(30.0, ExportRangePolicy.sanitizeFps(Double.NEGATIVE_INFINITY))
        assertEquals(30.0, ExportRangePolicy.sanitizeFps(0.0))
        assertEquals(30.0, ExportRangePolicy.sanitizeFps(-24.0))
        assertEquals(1.0, ExportRangePolicy.sanitizeFps(0.5))
        assertEquals(240.0, ExportRangePolicy.sanitizeFps(500.0))
        assertEquals(29.97, ExportRangePolicy.sanitizeFps(29.97))
    }

    @Test
    fun `frameCount treats nan and infinity as thirty fps`() {
        assertEquals(60, ExportRangePolicy.frameCount(2_000_000L, Double.NaN))
        assertEquals(60, ExportRangePolicy.frameCount(2_000_000L, Double.POSITIVE_INFINITY))
        assertEquals(60, ExportRangePolicy.frameCount(2_000_000L, 30.0))
    }

    @Test
    fun `relative source and encoder pts stay monotonic`() {
        val fps = 29.97
        var previous = -1L
        for (frame in 0..10) {
            val relative = ExportRangePolicy.relativePtsUs(frame, fps)
            assertTrue(relative > previous, "frame $frame not monotonic")
            previous = relative
            assertEquals(5_000_000L + relative, ExportRangePolicy.sourcePtsUs(5_000_000L, frame, fps))
            assertEquals(relative * 1_000L, ExportRangePolicy.encoderPtsNs(frame, fps))
        }
        assertEquals(0L, ExportRangePolicy.relativePtsUs(-5, fps))
        assertEquals(0L, ExportRangePolicy.relativePtsUs(0, Double.NaN))
    }
}
