package com.kinetix3d.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Task044CfrResamplerMonotonicTest {
    @Test
    fun `large PTS jump keeps timestamps monotonic and non-negative without Int wrap`() {
        val r = CfrResampler()
        val first = r.evaluate(0L, 30) as CfrResampler.Decision.Emit
        assertEquals(listOf(0L), first.ptsUsList)

        val huge = r.evaluate(100_000_000_000_000L, 30) as CfrResampler.Decision.Emit
        assertTrue(huge.ptsUsList.isNotEmpty())
        assertTrue(huge.ptsUsList.first() >= 0L)
        assertTrue(huge.ptsUsList.zipWithNext().all { (a, b) -> b > a })

        val next = r.evaluate(100_000_000_033_333L, 30) as CfrResampler.Decision.Emit
        val all = huge.ptsUsList + next.ptsUsList
        assertTrue(all.zipWithNext().all { (a, b) -> b > a })
        assertTrue(all.all { it >= 0L })
    }

    @Test
    fun `consecutive normal frames emit expected 30 fps slots`() {
        val r = CfrResampler()
        val d0 = r.evaluate(0L, 30) as CfrResampler.Decision.Emit
        val d1 = r.evaluate(33_333L, 30) as CfrResampler.Decision.Emit
        val d2 = r.evaluate(66_666L, 30) as CfrResampler.Decision.Emit
        assertEquals(listOf(0L), d0.ptsUsList)
        assertEquals(listOf(33_333L), d1.ptsUsList)
        assertEquals(listOf(66_666L), d2.ptsUsList)
    }

    @Test
    fun `backward PTS drops cleanly`() {
        val r = CfrResampler()
        r.evaluate(0L, 30)
        r.evaluate(33_333L, 30)
        val drop = r.evaluate(10_000L, 30)
        assertTrue(drop is CfrResampler.Decision.Drop)
        val resume = r.evaluate(100_000L, 30) as CfrResampler.Decision.Emit
        assertTrue(resume.ptsUsList.first() >= 66_666L)
    }
}
