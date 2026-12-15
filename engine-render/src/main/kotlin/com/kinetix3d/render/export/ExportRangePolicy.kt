package com.kinetix3d.render.export

import kotlin.math.roundToInt

object ExportRangePolicy {
    fun effectiveRangeUs(durationUs: Long): Long = durationUs.coerceAtLeast(1L)

    fun frameCount(
        durationUs: Long,
        fps: Double,
    ): Int =
        ((effectiveRangeUs(durationUs) / 1_000_000.0) * fps.coerceAtLeast(1.0))
            .roundToInt()
            .coerceAtLeast(1)

    fun relativePtsUs(
        frameIndex: Int,
        fps: Double,
    ): Long = Math.round(frameIndex.toDouble() * 1_000_000.0 / fps.coerceAtLeast(1.0))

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
