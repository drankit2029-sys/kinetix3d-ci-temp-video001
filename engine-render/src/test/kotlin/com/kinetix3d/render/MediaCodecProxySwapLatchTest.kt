package com.kinetix3d.render

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MediaCodecProxySwapLatchTest {
    @Test
    fun autoSeedTrue_whenPausedUnlatchedNegativePts() {
        assertTrue(
            MediaCodecProxyLatchPolicy.shouldAutoSeedInitialSeek(
                playing = false,
                hasLatchedFrame = false,
                decodedPtsUs = -1L,
                eofReached = false,
                consecutiveSeekFailures = 0,
            ),
        )
        // A swap-in source that has not decoded yet (Long.MIN_VALUE sentinel-ish) also seeds.
        assertTrue(
            MediaCodecProxyLatchPolicy.shouldAutoSeedInitialSeek(
                playing = false,
                hasLatchedFrame = false,
                decodedPtsUs = Long.MIN_VALUE,
                eofReached = false,
                consecutiveSeekFailures = 2,
            ),
        )
    }

    @Test
    fun autoSeedFalse_whenPlaying() {
        assertFalse(
            MediaCodecProxyLatchPolicy.shouldAutoSeedInitialSeek(
                playing = true,
                hasLatchedFrame = false,
                decodedPtsUs = -1L,
                eofReached = false,
                consecutiveSeekFailures = 0,
            ),
        )
    }

    @Test
    fun autoSeedFalse_whenAlreadyLatched() {
        assertFalse(
            MediaCodecProxyLatchPolicy.shouldAutoSeedInitialSeek(
                playing = false,
                hasLatchedFrame = true,
                decodedPtsUs = -1L,
                eofReached = false,
                consecutiveSeekFailures = 0,
            ),
        )
    }

    @Test
    fun autoSeedFalse_whenDecodedPtsNonNegative() {
        assertFalse(
            MediaCodecProxyLatchPolicy.shouldAutoSeedInitialSeek(
                playing = false,
                hasLatchedFrame = false,
                decodedPtsUs = 0L,
                eofReached = false,
                consecutiveSeekFailures = 0,
            ),
        )
        assertFalse(
            MediaCodecProxyLatchPolicy.shouldAutoSeedInitialSeek(
                playing = false,
                hasLatchedFrame = false,
                decodedPtsUs = 1_000_000L,
                eofReached = false,
                consecutiveSeekFailures = 0,
            ),
        )
    }

    @Test
    fun autoSeedFalse_whenEofReached() {
        assertFalse(
            MediaCodecProxyLatchPolicy.shouldAutoSeedInitialSeek(
                playing = false,
                hasLatchedFrame = false,
                decodedPtsUs = -1L,
                eofReached = true,
                consecutiveSeekFailures = 0,
            ),
        )
    }

    @Test
    fun autoSeedFalse_whenConsecutiveFailuresAtCap() {
        assertFalse(
            MediaCodecProxyLatchPolicy.shouldAutoSeedInitialSeek(
                playing = false,
                hasLatchedFrame = false,
                decodedPtsUs = -1L,
                eofReached = false,
                consecutiveSeekFailures = MediaCodecProxyLatchPolicy.MAX_CONSECUTIVE_SEEK_FAILURES,
            ),
        )
        assertTrue(
            MediaCodecProxyLatchPolicy.shouldAutoSeedInitialSeek(
                playing = false,
                hasLatchedFrame = false,
                decodedPtsUs = -1L,
                eofReached = false,
                consecutiveSeekFailures = MediaCodecProxyLatchPolicy.MAX_CONSECUTIVE_SEEK_FAILURES - 1,
            ),
        )
        assertFalse(
            MediaCodecProxyLatchPolicy.shouldAutoSeedInitialSeek(
                playing = false,
                hasLatchedFrame = false,
                decodedPtsUs = -1L,
                eofReached = false,
                consecutiveSeekFailures = 1,
                maxFailures = 1,
            ),
        )
    }

    @Test
    fun shouldMarkTicketRendered_falseWhenSourcePresentAndNotReady() {
        assertFalse(
            MediaCodecProxyLatchPolicy.shouldMarkTicketRendered(
                hasActiveSource = true,
                isSourceFrameReady = false,
            ),
        )
    }

    @Test
    fun shouldMarkTicketRendered_trueWhenNoSourceOrSourceReady() {
        assertTrue(
            MediaCodecProxyLatchPolicy.shouldMarkTicketRendered(
                hasActiveSource = false,
                isSourceFrameReady = false,
            ),
        )
        assertTrue(
            MediaCodecProxyLatchPolicy.shouldMarkTicketRendered(
                hasActiveSource = true,
                isSourceFrameReady = true,
            ),
        )
        assertTrue(
            MediaCodecProxyLatchPolicy.shouldMarkTicketRendered(
                hasActiveSource = false,
                isSourceFrameReady = true,
            ),
        )
    }

    @Test
    fun shouldMarkTicketRendered_waitsForOverlayLatch() {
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
        assertFalse(
            MediaCodecProxyLatchPolicy.shouldMarkTicketRendered(
                hasActiveSource = false,
                isSourceFrameReady = false,
                hasOverlaySource = true,
                isOverlayFrameReady = false,
            ),
        )
        assertTrue(
            MediaCodecProxyLatchPolicy.shouldMarkTicketRendered(
                hasActiveSource = false,
                isSourceFrameReady = false,
                hasOverlaySource = false,
                isOverlayFrameReady = false,
            ),
        )
    }
}
