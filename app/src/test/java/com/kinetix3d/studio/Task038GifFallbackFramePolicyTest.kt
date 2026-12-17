package com.kinetix3d.studio

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** TASK-038 WS-1: pure-JVM policy for the GIF retriever fallback frame path. */
class Task038GifFallbackFramePolicyTest {
    @Test
    fun `isValidFrameSize rejects non-positive dimensions`() {
        assertTrue(GifFallbackFramePolicy.isValidFrameSize(1, 1))
        assertTrue(GifFallbackFramePolicy.isValidFrameSize(1920, 1080))
        assertFalse(GifFallbackFramePolicy.isValidFrameSize(0, 1))
        assertFalse(GifFallbackFramePolicy.isValidFrameSize(1, 0))
        assertFalse(GifFallbackFramePolicy.isValidFrameSize(-1, 10))
    }

    @Test
    fun `needsScaling compares both dimensions`() {
        assertFalse(GifFallbackFramePolicy.needsScaling(640, 480, 640, 480))
        assertTrue(GifFallbackFramePolicy.needsScaling(1920, 1080, 640, 480))
        assertTrue(GifFallbackFramePolicy.needsScaling(640, 481, 640, 480))
        assertTrue(GifFallbackFramePolicy.needsScaling(641, 480, 640, 480))
    }

    @Test
    fun `expectedPixelCount validates dimensions and detects overflow`() {
        assertEquals(1, GifFallbackFramePolicy.expectedPixelCount(1, 1))
        assertEquals(1920 * 1080, GifFallbackFramePolicy.expectedPixelCount(1920, 1080))
        assertFailsWith<IllegalArgumentException> { GifFallbackFramePolicy.expectedPixelCount(0, 10) }
        assertFailsWith<IllegalArgumentException> { GifFallbackFramePolicy.expectedPixelCount(10, -1) }
        assertFailsWith<ArithmeticException> { GifFallbackFramePolicy.expectedPixelCount(Int.MAX_VALUE, 2) }
        assertFailsWith<ArithmeticException> { GifFallbackFramePolicy.expectedPixelCount(65536, 65536) }
    }

    @Test
    fun `shouldRecycleBitmap only recycles retriever-owned bitmaps`() {
        assertTrue(GifFallbackFramePolicy.shouldRecycleBitmap(fromRetriever = true))
        assertFalse(GifFallbackFramePolicy.shouldRecycleBitmap(fromRetriever = false))
    }
}
