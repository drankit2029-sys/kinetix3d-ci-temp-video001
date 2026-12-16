/*
 * Kinetix3D Studio — engine-render
 * Pure, JVM-testable policy for MediaCodec playback pacing and seek decisions.
 */

package com.kinetix3d.render

import kotlin.math.abs

/**
 * Decides when the decode thread must seek and when it should pace or drop
 * frames. Keeping this pure lets the JVM tests cover the 4K60 stutter bug
 * without an Android device.
 */
object PlaybackSeekPolicy {
    const val SEEK_THRESHOLD_US: Long = 1_000_000L
    const val CONTINUOUS_LAG_SEEK_THRESHOLD_US: Long = 3_000_000L
    const val BACKWARD_SEEK_TOLERANCE_US: Long = 150_000L
    const val DROP_THRESHOLD_US: Long = 100_000L
    const val PLAYBACK_LEAD_US: Long = 33_000L

    /**
     * True when the extractor/decoder must be flushed and re-seeked.
     * During playback a small decode lead is normal and must not trigger a
     * seek on every rendered frame; paused scrubbing always seeks exactly.
     */
    fun needsSeek(
        targetUs: Long,
        decodedPtsUs: Long,
        lastTargetUs: Long,
        playing: Boolean,
        eofReached: Boolean = false,
    ): Boolean {
        if (targetUs < 0L) return false
        if (!playing) {
            // Cold start: the decoder already auto-seeded 0L, so a paused 0L target is not a seek.
            if (lastTargetUs < 0L && targetUs == 0L && decodedPtsUs >= 0L) return false
            return targetUs != lastTargetUs || decodedPtsUs < 0L
        }
        if (decodedPtsUs < 0L) return false
        if (decodedPtsUs - targetUs > BACKWARD_SEEK_TOLERANCE_US) return true
        // At EOF the decoder has no more frames to give: a target at or past the
        // last decoded pts is steady playback past the clip end, not lag.
        if (eofReached && targetUs >= decodedPtsUs) return false
        val forwardLag = targetUs - decodedPtsUs
        val discontinuousForwardJump =
            lastTargetUs >= 0L && targetUs - lastTargetUs >= SEEK_THRESHOLD_US
        return if (discontinuousForwardJump) {
            forwardLag >= SEEK_THRESHOLD_US
        } else {
            forwardLag > CONTINUOUS_LAG_SEEK_THRESHOLD_US
        }
    }

    fun shouldSuppressSeek(
        targetUs: Long,
        inFlightSeekTargetUs: Long,
        playing: Boolean,
    ): Boolean {
        if (inFlightSeekTargetUs == Long.MIN_VALUE) return false
        return if (playing) {
            abs(targetUs - inFlightSeekTargetUs) <= SEEK_THRESHOLD_US
        } else {
            targetUs == inFlightSeekTargetUs
        }
    }

    /** True when the decoder is too far ahead of the playback clock. */
    fun shouldWaitForClock(
        decodedPtsUs: Long,
        lastTargetUs: Long,
    ): Boolean =
        decodedPtsUs >= 0L &&
            lastTargetUs >= 0L &&
            decodedPtsUs >= lastTargetUs + PLAYBACK_LEAD_US

    /** True when a decoded frame is stale and should be dropped, not rendered. */
    fun shouldDropFrame(
        ptsUs: Long,
        lastTargetUs: Long,
    ): Boolean = lastTargetUs >= 0L && ptsUs < lastTargetUs - DROP_THRESHOLD_US
}
