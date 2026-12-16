package com.kinetix3d.render

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * TASK-025 WS-1 pure-JVM policy contracts (no Android Looper / EGL required):
 * bounded unlatched retry scheduling and post-seek autoplay ticket posting.
 */
class Task025RenderWatchdogTest {
    private fun latch(
        retries: Int,
        scheduled: Boolean = false,
        hasEgl: Boolean = true,
        paused: Boolean = false,
        max: Int = LatchWatchdogPolicy.DEFAULT_MAX_RETRIES,
    ): WatchdogDecision =
        LatchWatchdogPolicy.nextRetryDecision(
            currentRetries = retries,
            maxRetries = max,
            watchdogAlreadyScheduled = scheduled,
            hasEgl = hasEgl,
            pausedForExport = paused,
        )

    private fun autoplay(
        cold: Boolean = false,
        playhead: Long = 0L,
        lastPlayhead: Long = -1L,
        overlay: Long = 0L,
        lastOverlay: Long = -1L,
        playing: Boolean = false,
        current: Boolean = false,
    ): Boolean =
        AutoloadPlaybackPolicy.shouldPostPlaybackTicket(
            isColdStart = cold,
            playheadUs = playhead,
            lastPostedPlayheadUs = lastPlayhead,
            overlayPtsUs = overlay,
            lastPostedOverlayPtsUs = lastOverlay,
            playing = playing,
            currentPlaying = current,
        )

    @Test
    fun `first unlatched retry schedules a single watchdog`() {
        val decision = latch(0)
        assertEquals(1, decision.nextRetries)
        assertFalse(decision.clearPendingTicket)
        assertTrue(decision.scheduleWatchdog)
        assertFalse(decision.cancelWatchdog)
    }

    @Test
    fun `watchdog scheduling is single flight`() {
        val decision = latch(2, scheduled = true)
        assertEquals(3, decision.nextRetries)
        assertFalse(decision.scheduleWatchdog)
        assertFalse(decision.clearPendingTicket)
        assertFalse(decision.cancelWatchdog)
    }

    @Test
    fun `missing EGL suppresses the watchdog`() {
        val decision = latch(1, hasEgl = false)
        assertFalse(decision.scheduleWatchdog)
        assertFalse(decision.clearPendingTicket)
    }

    @Test
    fun `export pause suppresses the watchdog`() {
        val decision = latch(1, paused = true)
        assertFalse(decision.scheduleWatchdog)
        assertFalse(decision.clearPendingTicket)
    }

    @Test
    fun `retry budget exhaustion clears the ticket and cancels the watchdog`() {
        val lastAllowed = latch(5, scheduled = true)
        assertEquals(6, lastAllowed.nextRetries)
        assertTrue(lastAllowed.clearPendingTicket)
        assertTrue(lastAllowed.cancelWatchdog)
        assertFalse(lastAllowed.scheduleWatchdog)

        val beyond = latch(6)
        assertTrue(beyond.clearPendingTicket)
        assertTrue(beyond.cancelWatchdog)
        assertFalse(beyond.scheduleWatchdog)
    }

    @Test
    fun `default budget is six retries and a custom budget is honored`() {
        assertEquals(6, LatchWatchdogPolicy.DEFAULT_MAX_RETRIES)
        val custom = latch(2, max = 3)
        assertEquals(3, custom.nextRetries)
        assertTrue(custom.clearPendingTicket)
        assertTrue(custom.cancelWatchdog)
    }

    @Test
    fun `retry counter is monotonic across the entire budget`() {
        var retries = 0
        repeat(LatchWatchdogPolicy.DEFAULT_MAX_RETRIES - 1) {
            val decision = latch(retries)
            assertTrue(decision.nextRetries > retries)
            assertTrue(decision.scheduleWatchdog)
            assertFalse(decision.clearPendingTicket)
            retries = decision.nextRetries
        }
        assertEquals(LatchWatchdogPolicy.DEFAULT_MAX_RETRIES - 1, retries)
    }

    @Test
    fun `cold start paused demo posts once and stays paused`() {
        assertTrue(autoplay(cold = true))
        // After the post the view records playhead 0 / overlay 0 and is still paused.
        assertFalse(autoplay(lastPlayhead = 0L, lastOverlay = 0L))
    }

    @Test
    fun `identical paused ticks are deduplicated`() {
        assertFalse(
            autoplay(playhead = 1_000_000L, lastPlayhead = 1_000_000L, overlay = 500_000L, lastOverlay = 500_000L),
        )
    }

    @Test
    fun `paused seek to autoplay posts without a playhead delta`() {
        assertTrue(autoplay(playhead = 1_000_000L, lastPlayhead = 1_000_000L, playing = true))
    }

    @Test
    fun `autoplay back to pause also posts`() {
        assertTrue(autoplay(playhead = 1_000_000L, lastPlayhead = 1_000_000L, current = true))
    }

    @Test
    fun `playhead or overlay delta posts even while paused`() {
        assertTrue(autoplay(playhead = 2_000_000L, lastPlayhead = 1_000_000L))
        assertTrue(autoplay(playhead = 1_000_000L, lastPlayhead = 1_000_000L, overlay = 250_000L))
    }

    @Test
    fun `unchanged playing ticks are deduplicated`() {
        assertFalse(
            autoplay(
                playhead = 1_033_333L,
                lastPlayhead = 1_033_333L,
                lastOverlay = 0L,
                playing = true,
                current = true,
            ),
        )
    }
}
