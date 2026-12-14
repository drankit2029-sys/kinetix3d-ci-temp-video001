package com.kinetix3d.render

/** Pure-JVM policy governing initial-frame poster latch after cold start or proxy source swap. */
internal object MediaCodecProxyLatchPolicy {
    const val MAX_CONSECUTIVE_SEEK_FAILURES: Int = 3

    /**
     * Returns true when a paused decoder has never latched an initial frame and must auto-seed
     * a seek to [lastTargetUs] instead of parking indefinitely in `waitForWake`.
     */
    fun shouldAutoSeedInitialSeek(
        playing: Boolean,
        hasLatchedFrame: Boolean,
        decodedPtsUs: Long,
        eofReached: Boolean,
        consecutiveSeekFailures: Int,
        maxFailures: Int = MAX_CONSECUTIVE_SEEK_FAILURES,
    ): Boolean =
        !playing &&
            !hasLatchedFrame &&
            decodedPtsUs < 0L &&
            !eofReached &&
            consecutiveSeekFailures < maxFailures

    /**
     * Returns true when [RenderThread] may mark the current ticket as fully rendered.
     * Prevents locking `hasRenderedTicket = true` after swapping in an unlatched proxy source.
     */
    fun shouldMarkTicketRendered(
        hasActiveSource: Boolean,
        isSourceFrameReady: Boolean,
    ): Boolean = !hasActiveSource || isSourceFrameReady
}
