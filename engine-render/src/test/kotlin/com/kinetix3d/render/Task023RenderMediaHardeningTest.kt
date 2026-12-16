package com.kinetix3d.render

import com.kinetix3d.render.export.AudioEncodeCodecCoordinator
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * TASK-023 WS-1 pure-JVM hardening: playback seek park, proxy latch policy,
 * kernel/shader hygiene contracts, and audio encode codec coordination.
 */
class Task023RenderMediaHardeningTest {
    // ---- PlaybackSeekPolicy ----------------------------------------------

    @Test
    fun `paused cold start at zero is not a redundant seek`() {
        assertFalse(PlaybackSeekPolicy.needsSeek(0L, 0L, -1L, false))
        assertTrue(PlaybackSeekPolicy.needsSeek(1L, 0L, -1L, false))
        assertTrue(PlaybackSeekPolicy.needsSeek(0L, -1L, -1L, false))
    }

    @Test
    fun `exact one second discontinuous jump seeks`() {
        assertTrue(PlaybackSeekPolicy.needsSeek(2_000_000L, 1_000_000L, 1_000_000L, true))
        assertFalse(PlaybackSeekPolicy.needsSeek(1_999_999L, 1_000_000L, 1_000_000L, true))
    }

    // ---- MediaCodecProxyLatchPolicy --------------------------------------

    @Test
    fun `overlay readiness gates ticket marking`() {
        assertFalse(
            MediaCodecProxyLatchPolicy.shouldMarkTicketRendered(
                hasActiveSource = true,
                isSourceFrameReady = true,
                hasOverlaySource = true,
                isOverlayFrameReady = false,
            ),
        )
        assertTrue(
            MediaCodecProxyLatchPolicy.shouldMarkTicketRendered(
                hasActiveSource = true,
                isSourceFrameReady = true,
                hasOverlaySource = true,
                isOverlayFrameReady = true,
            ),
        )
        // No overlay keeps the legacy active-source-only contract.
        assertTrue(
            MediaCodecProxyLatchPolicy.shouldMarkTicketRendered(
                hasActiveSource = true,
                isSourceFrameReady = true,
            ),
        )
    }

    @Test
    fun `unlatched recovery re-arms only within the bounded retry budget`() {
        assertFalse(
            MediaCodecProxyLatchPolicy.shouldAutoSeedInitialSeek(
                playing = false,
                hasLatchedFrame = false,
                decodedPtsUs = 0L,
                eofReached = false,
                consecutiveSeekFailures = 0,
            ),
        )
        assertTrue(
            MediaCodecProxyLatchPolicy.shouldAutoSeedInitialSeek(
                playing = false,
                hasLatchedFrame = false,
                decodedPtsUs = 0L,
                eofReached = false,
                consecutiveSeekFailures = 0,
                allowUnlatchedRecovery = true,
            ),
        )
        assertFalse(
            MediaCodecProxyLatchPolicy.shouldAutoSeedInitialSeek(
                playing = false,
                hasLatchedFrame = false,
                decodedPtsUs = 0L,
                eofReached = false,
                consecutiveSeekFailures = MediaCodecProxyLatchPolicy.MAX_CONSECUTIVE_SEEK_FAILURES,
                allowUnlatchedRecovery = true,
            ),
        )
        assertFalse(
            MediaCodecProxyLatchPolicy.shouldAutoSeedInitialSeek(
                playing = false,
                hasLatchedFrame = true,
                decodedPtsUs = 0L,
                eofReached = false,
                consecutiveSeekFailures = 0,
                allowUnlatchedRecovery = true,
            ),
        )
    }

    @Test
    fun `seek retry cooldown is monotonic and shift-capped`() {
        val now = 1_000_000_000L
        assertEquals(now + 500_000_000L, MediaCodecProxyLatchPolicy.computeNextSeekAllowedNanos(0, now))
        assertEquals(now + 500_000_000L, MediaCodecProxyLatchPolicy.computeNextSeekAllowedNanos(3, now))
        assertEquals(now + 1_000_000_000L, MediaCodecProxyLatchPolicy.computeNextSeekAllowedNanos(4, now))
        assertEquals(now + 2_000_000_000L, MediaCodecProxyLatchPolicy.computeNextSeekAllowedNanos(5, now))
        assertEquals(now + 4_000_000_000L, MediaCodecProxyLatchPolicy.computeNextSeekAllowedNanos(99, now))
        assertEquals(now + 4_000_000_000L, MediaCodecProxyLatchPolicy.computeNextSeekAllowedNanos(Int.MAX_VALUE, now))
        // Never underflows below the base cooldown.
        assertTrue(MediaCodecProxyLatchPolicy.computeNextSeekAllowedNanos(-1, now) >= now)
    }

    // ---- Kernel / GL hygiene contracts -----------------------------------

    @Test
    fun `corner pin shader rejects behind-horizon depth above fp16 minimum normal`() {
        val shader = CornerPinKernel.FRAGMENT_SHADER
        assertTrue(shader.contains("p.z <= 1e-4"))
        assertFalse(shader.contains("abs(p.z)"))
    }

    @Test
    fun `position attribute cleanup disables exactly the enabled location`() {
        var disabled = -1
        with(OesHdrBlitKernel) {
            3.disableAttributeIfEnabled { disabled = it }
        }
        assertEquals(3, disabled)
        disabled = -1
        with(OesHdrBlitKernel) {
            (-1).disableAttributeIfEnabled { disabled = it }
        }
        assertEquals(-1, disabled)
    }

    // ---- AudioEncodeCodecCoordinator -------------------------------------

    @Test
    fun `idle release is immediate and one-shot`() {
        val releases = AtomicInteger(0)
        val coordinator = AudioEncodeCodecCoordinator { releases.incrementAndGet() }
        coordinator.requestReleaseAfterJoin()
        coordinator.requestReleaseAfterJoin()
        assertEquals(1, releases.get())
    }

    @Test
    fun `coordinator releases exactly once after workers exit`() {
        val active = AtomicInteger(0)
        val releases = AtomicInteger(0)
        val releasedWhileActive = AtomicBoolean(false)
        val coordinator =
            AudioEncodeCodecCoordinator {
                if (active.get() != 0) releasedWhileActive.set(true)
                releases.incrementAndGet()
            }
        val gate = CountDownLatch(1)
        val workers =
            (0 until 4).map { index ->
                coordinator.launchWorker("coordinator-worker-$index") {
                    active.incrementAndGet()
                    try {
                        gate.await()
                    } finally {
                        active.decrementAndGet()
                    }
                }
            }
        repeat(4) { coordinator.requestReleaseAfterJoin() }
        gate.countDown()
        workers.forEach { it.join(5_000L) }
        coordinator.requestReleaseAfterJoin()
        assertFalse(releasedWhileActive.get())
        assertEquals(1, releases.get())
    }

    @Test
    fun `concurrent cancel never releases while workers are active`() {
        val active = AtomicInteger(0)
        val releases = AtomicInteger(0)
        val releasedWhileActive = AtomicBoolean(false)
        val coordinator =
            AudioEncodeCodecCoordinator {
                if (active.get() != 0) releasedWhileActive.set(true)
                releases.incrementAndGet()
            }
        val gate = CountDownLatch(1)
        val workers =
            (0 until 6).map { index ->
                coordinator.launchWorker("cancel-stress-$index") {
                    active.incrementAndGet()
                    try {
                        gate.await()
                    } finally {
                        active.decrementAndGet()
                    }
                }
            }
        val cancellers =
            (0 until 4).map {
                Thread {
                    coordinator.cancelAndAwait(workers[0], workers[1], 100L)
                }
            }
        cancellers.forEach { it.start() }
        gate.countDown()
        cancellers.forEach { it.join(5_000L) }
        workers.forEach { it.join(5_000L) }
        coordinator.requestReleaseAfterJoin()
        assertFalse(releasedWhileActive.get())
        assertEquals(1, releases.get())
    }
}
