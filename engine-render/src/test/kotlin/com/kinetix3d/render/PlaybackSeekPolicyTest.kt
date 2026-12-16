package com.kinetix3d.render

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackSeekPolicyTest {
    @Test
    fun `normal forward playback with a small decode lead does not seek`() {
        assertFalse(
            PlaybackSeekPolicy.needsSeek(
                targetUs = 1_000_000L,
                decodedPtsUs = 1_016_000L,
                lastTargetUs = 1_000_000L,
                playing = true,
            ),
        )
        assertFalse(
            PlaybackSeekPolicy.shouldWaitForClock(
                decodedPtsUs = 1_016_000L,
                lastTargetUs = 1_000_000L,
            ),
        )
    }

    @Test
    fun `decode lead beyond one frame waits for the clock`() {
        assertTrue(
            PlaybackSeekPolicy.shouldWaitForClock(
                decodedPtsUs = 1_100_000L,
                lastTargetUs = 1_000_000L,
            ),
        )
    }

    @Test
    fun `small lag drops frames without seeking`() {
        val target = 1_000_000L
        assertFalse(PlaybackSeekPolicy.needsSeek(target, 950_000L, target, true))
        assertTrue(PlaybackSeekPolicy.shouldDropFrame(850_000L, target))
        assertFalse(PlaybackSeekPolicy.shouldDropFrame(980_000L, target))
    }

    @Test
    fun `large forward jump and backward scrub both seek`() {
        assertTrue(
            PlaybackSeekPolicy.needsSeek(
                targetUs = 3_000_000L,
                decodedPtsUs = 1_000_000L,
                lastTargetUs = 1_000_000L,
                playing = true,
            ),
        )
        assertTrue(
            PlaybackSeekPolicy.needsSeek(
                targetUs = 1_000_000L,
                decodedPtsUs = 1_500_000L,
                lastTargetUs = 1_000_000L,
                playing = true,
            ),
        )
        assertFalse(
            PlaybackSeekPolicy.needsSeek(
                targetUs = 1_000_000L,
                decodedPtsUs = 1_100_000L,
                lastTargetUs = 1_000_000L,
                playing = true,
            ),
        )
    }

    @Test
    fun `paused scrubbing seeks exactly`() {
        assertTrue(
            PlaybackSeekPolicy.needsSeek(
                targetUs = 1_000_001L,
                decodedPtsUs = 1_000_000L,
                lastTargetUs = 1_000_000L,
                playing = false,
            ),
        )
        assertFalse(
            PlaybackSeekPolicy.needsSeek(
                targetUs = 1_000_000L,
                decodedPtsUs = 1_000_000L,
                lastTargetUs = 1_000_000L,
                playing = false,
            ),
        )
    }

    @Test
    fun `boundaries and cold start and negative target`() {
        // boundaries (backward: decoded ahead of target)
        assertFalse(PlaybackSeekPolicy.needsSeek(1_000_000L, 1_150_000L, 1_000_000L, true)) // 150k edge
        assertTrue(PlaybackSeekPolicy.needsSeek(1_000_000L, 1_150_001L, 1_000_000L, true))
        // forward lag: a discontinuous jump of >= 1s seeks
        assertTrue(PlaybackSeekPolicy.needsSeek(2_000_000L, 1_000_000L, 1_000_000L, true)) // exactly 1s
        assertFalse(PlaybackSeekPolicy.needsSeek(1_999_999L, 1_000_000L, 1_000_000L, true))
        assertFalse(PlaybackSeekPolicy.shouldDropFrame(900_000L, 1_000_000L)) // exactly 100k
        assertTrue(PlaybackSeekPolicy.shouldDropFrame(899_999L, 1_000_000L))
        assertTrue(PlaybackSeekPolicy.shouldWaitForClock(1_033_000L, 1_000_000L)) // exactly 33k
        assertTrue(PlaybackSeekPolicy.shouldWaitForClock(1_033_001L, 1_000_000L))

        // paused cold start
        assertTrue(PlaybackSeekPolicy.needsSeek(0L, -1L, -1L, false))
        // paused cold start after the decoder already auto-seeded 0L: no redundant second seek
        assertFalse(PlaybackSeekPolicy.needsSeek(0L, 0L, -1L, false))
        // negative target
        assertFalse(PlaybackSeekPolicy.needsSeek(-1L, -1L, -1L, true))
        assertFalse(PlaybackSeekPolicy.needsSeek(-1L, 0L, 0L, false))
    }

    @Test
    fun `shouldSuppressSeek respects playing and paused`() {
        assertFalse(PlaybackSeekPolicy.shouldSuppressSeek(0L, Long.MIN_VALUE, true))
        assertTrue(PlaybackSeekPolicy.shouldSuppressSeek(1_100_000L, 1_000_000L, true))
        assertFalse(PlaybackSeekPolicy.shouldSuppressSeek(2_100_000L, 1_000_000L, true))
        assertTrue(PlaybackSeekPolicy.shouldSuppressSeek(1_000_000L, 1_000_000L, false))
        assertFalse(PlaybackSeekPolicy.shouldSuppressSeek(1_000_001L, 1_000_000L, false))
    }

    @Test
    fun `continuous playback lag uses 3s threshold while discontinuous jump keeps 1s`() {
        // Continuous playback lag of 1.5s: no seek (decoder can catch up by dropping).
        assertFalse(
            PlaybackSeekPolicy.needsSeek(
                targetUs = 1_500_000L,
                decodedPtsUs = 0L,
                lastTargetUs = 1_484_000L,
                playing = true,
            ),
        )
        // Continuous playback lag > 3.0s: seek to recover.
        assertTrue(
            PlaybackSeekPolicy.needsSeek(
                targetUs = 3_500_000L,
                decodedPtsUs = 0L,
                lastTargetUs = 3_484_000L,
                playing = true,
            ),
        )
        // Discontinuous forward jump of 1.5s (scrub/jump): seek.
        assertTrue(
            PlaybackSeekPolicy.needsSeek(
                targetUs = 1_500_000L,
                decodedPtsUs = 0L,
                lastTargetUs = 0L,
                playing = true,
            ),
        )
    }

    @Test
    fun `steady playback past eof does not seek at first lag target`() {
        assertFalse(
            PlaybackSeekPolicy.needsSeek(
                targetUs = 8_999_640L,
                decodedPtsUs = 5_983_055L,
                lastTargetUs = 8_983_000L,
                playing = true,
                eofReached = true,
            ),
        )
    }

    @Test
    fun `steady playback past eof does not seek at second lag target`() {
        assertFalse(
            PlaybackSeekPolicy.needsSeek(
                targetUs = 12_016_186L,
                decodedPtsUs = 5_983_055L,
                lastTargetUs = 12_000_000L,
                playing = true,
                eofReached = true,
            ),
        )
    }

    @Test
    fun `backward scrub at eof still seeks`() {
        assertTrue(
            PlaybackSeekPolicy.needsSeek(
                targetUs = 2_000_000L,
                decodedPtsUs = 5_983_055L,
                lastTargetUs = 5_983_055L,
                playing = true,
                eofReached = true,
            ),
        )
    }
}
