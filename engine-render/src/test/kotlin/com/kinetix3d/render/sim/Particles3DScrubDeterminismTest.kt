package com.kinetix3d.render.sim

import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pure-JVM oracle tests for [Particles3DSolver] fixed-step determinism,
 * checkpoint-ring reuse, and zero-alloc seek helpers. No Robolectric, no GL.
 */
class Particles3DScrubDeterminismTest {
    private fun config(count: Int = 64) =
        Particles3DConfig(
            count = count,
            seed = 7,
            gravityY = -9.8f,
            turbulence = 0.75f,
            restitution = 0.5f,
            floorY = -2f,
            initialRadius = 1f,
            initialSpeed = 0.5f,
        )

    private fun playFrames(
        solver: Particles3DSolver,
        frames: Int,
        fps: Int,
    ) {
        repeat(frames) { frame -> solver.seekTo((frame + 1) / fps.toFloat()) }
    }

    private fun assertBitExact(
        expected: Particles3DSolver,
        actual: Particles3DSolver,
    ) {
        assertEquals(expected.count, actual.count)
        assertEquals(expected.stepIndex, actual.stepIndex)
        assertEquals(expected.timeSeconds.toRawBits(), actual.timeSeconds.toRawBits(), "timeSeconds diverged")
        val pa = expected.positions()
        val pb = actual.positions()
        assertEquals(pa.size, pb.size)
        for (i in pa.indices) {
            assertEquals(pa[i].toRawBits(), pb[i].toRawBits(), "position float $i diverged")
        }
    }

    @Test
    fun `60fps 30fps and jump seek are bit exact`() {
        val sixty = Particles3DSolver(config())
        val thirty = Particles3DSolver(config())
        val jump = Particles3DSolver(config())

        playFrames(sixty, frames = 60, fps = 60)
        playFrames(thirty, frames = 30, fps = 30)
        jump.seekTo(1.0f)

        assertEquals(60, sixty.stepIndex)
        assertEquals(60, thirty.stepIndex)
        assertEquals(60, jump.stepIndex)
        assertBitExact(sixty, thirty)
        assertBitExact(sixty, jump)
    }

    @Test
    fun `long horizon 10s sequential jump and scrub are bit exact`() {
        val sequential = Particles3DSolver(config())
        playFrames(sequential, frames = 600, fps = 60)

        val jump = Particles3DSolver(config())
        jump.seekTo(10.0f)

        val scrub = Particles3DSolver(config())
        scrub.seekTo(10.0f)
        scrub.seekTo(1.0f)
        scrub.seekTo(10.0f)

        assertEquals(600, sequential.stepIndex)
        assertEquals(10.0f, sequential.timeSeconds)
        assertBitExact(sequential, jump)
        assertBitExact(sequential, scrub)
    }

    @Test
    fun `backward scrub with checkpoint hit is bit exact`() {
        val solver = Particles3DSolver(config())
        solver.seekTo(1.0f)
        solver.seekTo(0.5f)

        val halfReference = Particles3DSolver(config())
        playFrames(halfReference, frames = 30, fps = 60)
        assertBitExact(halfReference, solver)

        solver.seekTo(0.4f)

        val pointFourReference = Particles3DSolver(config())
        playFrames(pointFourReference, frames = 24, fps = 60)
        assertBitExact(pointFourReference, solver)
    }

    @Test
    fun `backward scrub after checkpoint eviction rewinds from zero`() {
        // A tiny ring only retains the newest checkpoints, so a rewind before
        // the oldest retained checkpoint must report "no checkpoint".
        val ring = CheckpointRingBuffer(maxBytes = 2L * 4L * Float.SIZE_BYTES, snapshotFloats = 4)
        ring.pushInto(0, 0f) { it[0] = 1f }
        ring.pushInto(30, 0.5f) { it[0] = 2f }
        ring.pushInto(60, 1f) { it[0] = 3f } // evicts step 0
        assertNull(ring.findNearestAtOrBeforeStep(29))
        assertFalse(ring.restoreNearestAtOrBeforeStep(29) { _, _, _ -> })

        // Solver-level: after eviction a backward scrub re-seeds at step 0 and
        // replays deterministically to a bit-exact state.
        val solver = Particles3DSolver(config())
        solver.seekTo(5.0f)
        solver.checkpoints.clear() // simulate full checkpoint eviction
        solver.seekTo(1.0f)

        val reference = Particles3DSolver(config())
        playFrames(reference, frames = 60, fps = 60)
        assertBitExact(reference, solver)
    }

    @Test
    fun `extreme jump seek is capped at max substeps`() {
        val solver = Particles3DSolver(config())
        val executed = solver.seekTo(3600.0f)

        assertEquals(Particles3DSolver.MAX_SEEK_SUBSTEPS, executed)
        assertEquals(Particles3DSolver.MAX_SEEK_SUBSTEPS, solver.stepIndex)
        assertEquals(10.0f, solver.timeSeconds)
        solver.positions().forEach { assertTrue(it.isFinite(), "non-finite position after capped seek") }
    }

    @Test
    fun `checkpoint ring reuses slots and keeps steps monotonic`() {
        val ring = CheckpointRingBuffer(maxBytes = 4L * 16L, snapshotFloats = 4)
        repeat(100) { i ->
            ring.push(floatArrayOf(i.toFloat(), i.toFloat(), 0f, 0f), timeSeconds = i * 0.1f, stepIndex = i)
        }
        assertEquals(4, ring.size)
        assertEquals(4, ring.capacitySnapshots)
        assertEquals(100L, ring.totalPushesCount)
        assertEquals(99, ring.findNearestAtOrBeforeStep(100)!!.stepIndex)
        assertEquals(97, ring.findNearestAtOrBeforeStep(97)!!.stepIndex)
        assertNull(ring.findNearestAtOrBeforeStep(95))

        ring.truncateAfterStep(97)
        assertEquals(2, ring.size)
        assertEquals(97f, ring.latest()!![0])
        assertTrue(ring.findNearestAtOrBeforeStep(97)!!.stepIndex <= 97)

        // Once full, pushes reuse existing slots instead of allocating a new
        // FloatArray per snapshot.
        val bean = ManagementFactory.getThreadMXBean()
        if (bean is com.sun.management.ThreadMXBean &&
            bean.isThreadAllocatedMemorySupported &&
            bean.isThreadAllocatedMemoryEnabled
        ) {
            val snapshotFloats = 4096
            val bigRing =
                CheckpointRingBuffer(
                    maxBytes = 8L * snapshotFloats * Float.SIZE_BYTES,
                    snapshotFloats = snapshotFloats,
                )
            val seed = FloatArray(snapshotFloats)
            repeat(8) { bigRing.push(seed) } // fill
            repeat(500) { bigRing.push(seed) } // warm up
            val before = bean.currentThreadAllocatedBytes
            repeat(500) { bigRing.push(seed) }
            val delta = bean.currentThreadAllocatedBytes - before
            // A fresh 16 KB slot per push would be >= 500 * 16384 bytes.
            assertTrue(delta < 500L * 1024L, "allocated $delta bytes across 500 pushes")
        }
    }

    @Test
    fun `copyPositionsInto matches positions bit for bit`() {
        val solver = Particles3DSolver(config())
        playFrames(solver, frames = 45, fps = 60)

        val expected = solver.positions()
        val dest = FloatArray(expected.size)
        val written = solver.copyPositionsInto(dest)

        assertEquals(expected.size, written)
        for (i in expected.indices) {
            assertEquals(expected[i].toRawBits(), dest[i].toRawBits(), "float $i diverged")
        }
        assertFailsWith<IllegalArgumentException> {
            solver.copyPositionsInto(FloatArray(expected.size - 1))
        }
    }

    @Test
    fun `negative target clamps to zero and non finite targets are ignored`() {
        val solver = Particles3DSolver(config())
        solver.seekTo(2.0f)

        assertEquals(0, solver.seekTo(-2.5f))
        assertEquals(0, solver.stepIndex)
        assertEquals(0.0f, solver.timeSeconds)
        assertBitExact(Particles3DSolver(config()), solver)

        solver.seekTo(1.0f)
        val before = solver.positions()
        val stepBefore = solver.stepIndex
        listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY).forEach { target ->
            assertEquals(0, solver.seekTo(target), "target $target should be ignored")
        }
        assertEquals(stepBefore, solver.stepIndex)
        val after = solver.positions()
        for (i in before.indices) {
            assertEquals(before[i].toRawBits(), after[i].toRawBits(), "float $i changed")
        }
    }
}
