package com.kinetix3d.render

import com.kinetix3d.render.playback.PlaybackClock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** TASK-041 WS-1: GL cleanup policy + non-finite playback-clock guards. */
class Task041CurveDeformAndClockTest {
    @Test
    fun `verifyOrCleanup keeps two live shaders and deletes none`() {
        val deleted = mutableListOf<Int>()
        assertTrue(CurveDeformShaderCleanupPolicy.verifyOrCleanup(5, 3) { deleted += it })
        assertEquals(emptyList(), deleted)
    }

    @Test
    fun `verifyOrCleanup deletes the surviving shader when one is invalid`() {
        val deleted = mutableListOf<Int>()
        assertFalse(CurveDeformShaderCleanupPolicy.verifyOrCleanup(0, 3) { deleted += it })
        assertEquals(listOf(3), deleted)
        val deletedVertex = mutableListOf<Int>()
        assertFalse(CurveDeformShaderCleanupPolicy.verifyOrCleanup(7, 0) { deletedVertex += it })
        assertEquals(listOf(7), deletedVertex)
    }

    @Test
    fun `verifyOrCleanup treats negative handles as invalid and cleans nothing`() {
        val deleted = mutableListOf<Int>()
        assertFalse(CurveDeformShaderCleanupPolicy.verifyOrCleanup(-1, 5) { deleted += it })
        assertEquals(listOf(5), deleted)
        val deletedBoth = mutableListOf<Int>()
        assertFalse(CurveDeformShaderCleanupPolicy.verifyOrCleanup(-1, -1) { deletedBoth += it })
        assertTrue(deletedBoth.isEmpty())
    }

    @Test
    fun `verifyMeshOrRelease only accepts a fully live program mesh`() {
        var released = 0
        assertTrue(CurveDeformShaderCleanupPolicy.verifyMeshOrRelease(1, 2, 3) { released++ })
        assertEquals(0, released)
        assertFalse(CurveDeformShaderCleanupPolicy.verifyMeshOrRelease(1, 0, 3) { released++ })
        assertEquals(1, released)
    }

    @Test
    fun `playback clock sanitizes non finite frame rates to 60 fps`() {
        val badRates = listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)
        for (bad in badRates) {
            val clock = PlaybackClock(durationUs = 1_000_000L, frameRate = bad)
            assertEquals(60.0, clock.frameRate)
            assertEquals(16_666L, clock.frameDurationUs)
        }
        val clock = PlaybackClock(1_000_000L, 60.0)
        clock.frameRate = Double.NaN
        assertEquals(60.0, clock.frameRate)
    }

    @Test
    fun `playback clock clamps finite rates and huge rates to one microsecond frames`() {
        val clock = PlaybackClock(1_000_000L, 0.25)
        assertEquals(1.0, clock.frameRate)
        clock.frameRate = Double.MAX_VALUE
        assertEquals(1L, clock.frameDurationUs)
    }

    @Test
    fun `playback clock sanitizes speed and ignores backward time`() {
        val clock = PlaybackClock(1_000_000L)
        clock.speed = Float.NaN
        assertEquals(1f, clock.speed)
        clock.speed = Float.POSITIVE_INFINITY
        assertEquals(1f, clock.speed)
        clock.speed = 0.01f
        assertEquals(0.1f, clock.speed)
        clock.speed = 100f
        assertEquals(8f, clock.speed)
        clock.play(nowNanos = 1_000_000L)
        assertEquals(0L, clock.ptsUsAt(nowNanos = 0L))
    }
}
