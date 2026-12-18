package com.kinetix3d.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Task044AudioTimeRemapOverflowTest {
    @Test
    fun `sourceFramesNeeded saturates at Int_MAX_VALUE instead of overflowing`() {
        val remap = AudioTimeRemapResampler()
        val needed = remap.sourceFramesNeeded(Int.MAX_VALUE, 16.0)
        assertEquals(Int.MAX_VALUE, needed)
        val neededHuge = remap.sourceFramesNeeded(1_000_000_000, 4.0)
        assertEquals(Int.MAX_VALUE, neededHuge)
    }

    @Test
    fun `constructor clamps extreme and negative capacities without OOM`() {
        val huge = AudioTimeRemapResampler(capacityFrames = Int.MAX_VALUE)
        assertEquals(AudioTimeRemapResampler.MAX_CAPACITY_FRAMES, huge.freeInputFrames())
        val tiny = AudioTimeRemapResampler(capacityFrames = -10)
        assertEquals(4, tiny.freeInputFrames())
        val mid = AudioTimeRemapResampler(capacityFrames = 100)
        assertEquals(100, mid.freeInputFrames())
        // basic push still works
        val src = FloatArray(8) { 0.1f }
        assertEquals(4, tiny.pushStereoFrames(src, 0, 4))
    }

    @Test
    fun `normal sourceFramesNeeded returns expected CUBIC lookahead`() {
        val remap = AudioTimeRemapResampler(quality = ResampleQuality.CUBIC)
        assertEquals(1027, remap.sourceFramesNeeded(512, 2.0))
        val linear = AudioTimeRemapResampler(quality = ResampleQuality.LINEAR)
        assertEquals(1026, linear.sourceFramesNeeded(512, 2.0))
        assertTrue(remap.sourceFramesNeeded(0, 2.0) >= 3)
    }
}
