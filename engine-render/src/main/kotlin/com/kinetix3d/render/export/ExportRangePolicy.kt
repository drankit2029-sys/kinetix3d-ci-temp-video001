package com.kinetix3d.render.export

import kotlin.math.roundToInt

object ExportRangePolicy {
    fun effectiveRangeUs(durationUs: Long): Long = durationUs.coerceAtLeast(1L)

    /** A usable frame rate: finite, positive and within 1..240 fps; otherwise 30 fps. */
    fun sanitizeFps(fps: Double): Double = if (fps.isFinite() && fps > 0.0) fps.coerceIn(1.0, 240.0) else 30.0

    fun frameCount(
        durationUs: Long,
        fps: Double,
    ): Int =
        ((effectiveRangeUs(durationUs) / 1_000_000.0) * sanitizeFps(fps))
            .roundToInt()
            .coerceAtLeast(1)

    fun relativePtsUs(
        frameIndex: Int,
        fps: Double,
    ): Long = Math.round(frameIndex.coerceAtLeast(0).toDouble() * 1_000_000.0 / sanitizeFps(fps))

    fun sourcePtsUs(
        startUs: Long,
        frameIndex: Int,
        fps: Double,
    ): Long = startUs.coerceAtLeast(0L) + relativePtsUs(frameIndex, fps)

    fun encoderPtsNs(
        frameIndex: Int,
        fps: Double,
    ): Long = relativePtsUs(frameIndex, fps) * 1_000L
}
