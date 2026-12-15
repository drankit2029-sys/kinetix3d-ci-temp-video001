package com.kinetix3d.evaluator

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

data class FollowPathTransform(
    val x: Float,
    val y: Float,
    val rotationDegrees: Float,
)

object FollowPathEvaluator {
    fun evaluate(
        table: ArcLengthTable,
        progress: Float,
        orientToPath: Boolean,
        rotationOffsetDegrees: Float = 0f,
        loopMode: Int = 0,
    ): FollowPathTransform {
        val safeProgress = if (progress.isFinite()) progress else 0f
        val safeOffset = if (rotationOffsetDegrees.isFinite()) rotationOffsetDegrees else 0f
        val total = table.totalLength
        if (table.points.isEmpty() || total <= 0f) {
            val p = table.points.firstOrNull() ?: PolygonPoint(0f, 0f)
            return FollowPathTransform(p.x, p.y, safeOffset)
        }
        val raw = safeProgress * total
        val d =
            when (loopMode) {
                1 -> {
                    ((raw % total) + total) % total
                }

                // loop
                2 -> { // ping-pong
                    val period = total * 2f
                    val m = ((raw % period) + period) % period
                    if (m <= total) m else period - m
                }

                else -> {
                    raw.coerceIn(0f, total)
                } // clamp (also default for unknown)
            }
        val safeDistance = if (d.isFinite()) d else 0f
        val p = PolygonEvaluator.sampleAtArcLength(table, safeDistance)
        val angle = if (orientToPath) tangentDegrees(table, safeDistance) else 0f
        return FollowPathTransform(p.x, p.y, angle + safeOffset)
    }

    fun tangentDegrees(
        table: ArcLengthTable,
        distance: Float,
    ): Float {
        if (!distance.isFinite() || table.totalLength <= 0f) return 0f
        val eps = (table.totalLength * 0.001f).coerceAtLeast(0.001f)
        val a = PolygonEvaluator.sampleAtArcLength(table, (distance - eps).coerceIn(0f, table.totalLength))
        val b = PolygonEvaluator.sampleAtArcLength(table, (distance + eps).coerceIn(0f, table.totalLength))
        val dx = b.x - a.x
        val dy = b.y - a.y
        if (hypot(dx, dy) <= 1e-6f) return 0f
        return Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
    }

    /** Packs arc-length LUT as 512x3 RGBA32F-friendly floats: [x,y,angleRadians] per sample. */
    fun packArcLengthLut(
        table: ArcLengthTable,
        samples: Int = 512,
    ): FloatArray {
        val n = samples.coerceAtLeast(2)
        val out = FloatArray(n * 4)
        val total = table.totalLength
        for (i in 0 until n) {
            val t = if (n == 1) 0f else i.toFloat() / (n - 1).toFloat()
            val d = t * total
            val p = PolygonEvaluator.sampleAtArcLength(table, d)
            val angle = Math.toRadians(tangentDegrees(table, d).toDouble()).toFloat()
            val o = i * 4
            out[o + 0] = p.x
            out[o + 1] = p.y
            out[o + 2] = angle
            out[o + 3] = if (total <= 0f) 0f else d / total
        }
        return out
    }
}
