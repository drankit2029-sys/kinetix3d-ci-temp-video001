package com.kinetix3d.render

/** Pure-JVM policy governing initial-frame poster latch after cold start or proxy source swap. */
internal object MediaCodecProxyLatchPolicy {
    const val MAX_CONSECUTIVE_SEEK_FAILURES: Int = 3
    const val SEEK_RETRY_BASE_COOLDOWN_NANOS: Long = 500_000_000L
    const val SEEK_RETRY_MAX_SHIFT: Int = 3

    /**
     * Returns true when a paused decoder has never latched an initial frame and must auto-seed
     * a seek to [lastTargetUs] instead of parking indefinitely in `waitForWake`.
     * [allowUnlatchedRecovery] re-arms the seed after a failed `updateTexImage()` latch so a
     * bounded number of recovery decodes can repaint the SurfaceTexture.
     */
    fun shouldAutoSeedInitialSeek(
        playing: Boolean,
        hasLatchedFrame: Boolean,
        decodedPtsUs: Long,
        eofReached: Boolean,
        consecutiveSeekFailures: Int,
        maxFailures: Int = MAX_CONSECUTIVE_SEEK_FAILURES,
        allowUnlatchedRecovery: Boolean = false,
    ): Boolean =
        !playing &&
            !hasLatchedFrame &&
            (decodedPtsUs < 0L || allowUnlatchedRecovery) &&
            !eofReached &&
            consecutiveSeekFailures < maxFailures

    /**
     * Monotonic cooldown deadline after [failures] consecutive failed seeks: 500 ms, 1 s, 2 s,
     * then 4 s (shift capped at [SEEK_RETRY_MAX_SHIFT] so `shl` never underflows).
     */
    fun computeNextSeekAllowedNanos(
        failures: Int,
        nowNanos: Long,
    ): Long {
        val shift = (failures - MAX_CONSECUTIVE_SEEK_FAILURES).coerceIn(0, SEEK_RETRY_MAX_SHIFT)
        return nowNanos + (SEEK_RETRY_BASE_COOLDOWN_NANOS shl shift)
    }

    /**
     * Returns true when [RenderThread] may mark the current ticket as fully rendered.
     * Prevents locking `hasRenderedTicket = true` after swapping in an unlatched proxy source
     * while either the active or the overlay source still awaits its first decoded frame.
     */
    fun shouldMarkTicketRendered(
        hasActiveSource: Boolean,
        isSourceFrameReady: Boolean,
        hasOverlaySource: Boolean = false,
        isOverlayFrameReady: Boolean = true,
    ): Boolean =
        (!hasActiveSource || isSourceFrameReady) &&
            (!hasOverlaySource || isOverlayFrameReady)
}
