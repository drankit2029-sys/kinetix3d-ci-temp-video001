package com.kinetix3d.render.export

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * TASK-040: NaN / infinite fps must fall back to the 12 fps default instead
 * of surviving coerceIn and crashing roundToInt in [GifLimits.delayHundredths].
 */
class Task040GifLimitsNonFiniteFpsTest {
    @Test
    fun `non finite fps falls back to twelve`() {
        for (fps in listOf(Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY)) {
            assertEquals(12.0, GifLimits.clampFps(fps), "clampFps($fps)")
            assertEquals(8, GifLimits.delayHundredths(fps), "delayHundredths($fps)")
        }
    }

    @Test
    fun `negative zero is finite and clamps to the lower bound`() {
        assertEquals(1.0, GifLimits.clampFps(-0.0))
        assertEquals(100, GifLimits.delayHundredths(-0.0))
    }

    @Test
    fun `finite fps keeps the existing coerceIn behavior`() {
        assertEquals(1.0, GifLimits.clampFps(0.0))
        assertEquals(1.0, GifLimits.clampFps(0.5))
        assertEquals(1.0, GifLimits.clampFps(1.0))
        assertEquals(12.0, GifLimits.clampFps(12.0))
        assertEquals(GifLimits.MAX_FPS, GifLimits.clampFps(GifLimits.MAX_FPS))
        assertEquals(GifLimits.MAX_FPS, GifLimits.clampFps(240.0))
        assertEquals(100, GifLimits.delayHundredths(1.0))
        assertEquals(8, GifLimits.delayHundredths(12.0))
        assertEquals(4, GifLimits.delayHundredths(GifLimits.MAX_FPS))
    }

    @Test
    fun `encode with NaN fps no longer crashes`() {
        val frame = IntArray(4 * 4) { 0xFF00FF00.toInt() }
        val result = GifExporter().encode(listOf(frame), width = 4, height = 4, fps = Double.NaN)
        assertEquals(12.0, result.fps)
        assertEquals(1, result.frameCount)
    }
}
