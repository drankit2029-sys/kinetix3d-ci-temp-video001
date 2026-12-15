package com.kinetix3d.evaluator

import com.kinetix3d.model.Easing
import com.kinetix3d.model.KeyframeCurve
import kotlin.math.hypot

object CurveVelocitySampler {
    /** Finite-difference velocity magnitude along an arc-length table. */
    fun sampleVelocity(
        table: ArcLengthTable,
        progress: Float,
    ): Float {
        val total = table.totalLength
        if (total <= 1e-6f || table.points.size < 2) return 0f
        val safeProgress = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
        val d = safeProgress * total
        val eps = (total * 0.01f).coerceAtLeast(0.001f)
        val a = PolygonEvaluator.sampleAtArcLength(table, (d - eps).coerceIn(0f, total))
        val b = PolygonEvaluator.sampleAtArcLength(table, (d + eps).coerceIn(0f, total))
        val dt = ((d + eps).coerceIn(0f, total) - (d - eps).coerceIn(0f, total)).coerceAtLeast(1e-6f)
        return hypot(b.x - a.x, b.y - a.y) / dt
    }

    /** Convenience: velocity from shape vertices (flattened). */
    fun sampleVelocity(
        points: List<PolygonPoint>,
        progress: Float,
    ): Float = sampleVelocity(PolygonEvaluator.toArcLengthTable(points), progress)

    /**
     * Sample scalar value at [timeUs] via existing [KeyframeEvaluator.evaluateFloat].
     * Single source of truth shared with `:ui-studio` graph editor math.
     */
    fun sampleValueCurve(
        curve: KeyframeCurve<Float>,
        timeUs: Long,
    ): Float = KeyframeEvaluator.evaluateFloat(curve, timeUs)

    /**
     * `sampleVelocityCurve(...)`: central finite difference
     * `(v(t + dt) - v(t - dt)) / (2 * dtSeconds)`, **one-sided at boundaries**,
     * exact `0f` on [Easing.Hold], `0f` when fewer than two keyframes.
     */
    fun sampleVelocityCurve(
        curve: KeyframeCurve<Float>,
        timeUs: Long,
        dtSeconds: Float = 1f / 240f,
    ): Float {
        val keys = curve.keyframes
        if (keys.size < 2) return 0f
        if (activeSegmentEasing(curve, timeUs) == Easing.Hold) return 0f

        val dt = if (dtSeconds.isFinite()) dtSeconds.coerceAtLeast(1e-6f) else 1f / 240f
        val dtUs = (dt * 1_000_000f).toLong().coerceAtLeast(1L)
        val startUs = curve.startTimeUs
        val endUs = curve.endTimeUs
        val tPlus = if (timeUs > Long.MAX_VALUE - dtUs) Long.MAX_VALUE else timeUs + dtUs
        val tMinus = if (timeUs < Long.MIN_VALUE + dtUs) Long.MIN_VALUE else timeUs - dtUs

        fun v(t: Long): Float = KeyframeEvaluator.evaluateFloat(curve, t)

        return when {
            timeUs <= startUs -> (v(tPlus) - v(timeUs)) / dt

            // one-sided forward
            timeUs >= endUs -> (v(timeUs) - v(tMinus)) / dt

            // one-sided backward
            else -> (v(tPlus) - v(tMinus)) / (2f * dt) // central
        }
    }

    /** Easing shaping the segment containing [timeUs], if any. */
    fun activeSegmentEasing(
        curve: KeyframeCurve<Float>,
        timeUs: Long,
    ): Easing? {
        val keys = curve.keyframes
        if (keys.size < 2) return null
        if (timeUs <= keys.first().timeUs) return curve.segmentEasing(0)
        if (timeUs >= keys.last().timeUs) return curve.segmentEasing(keys.size - 2)
        for (i in 0 until keys.size - 1) {
            if (timeUs >= keys[i].timeUs && timeUs < keys[i + 1].timeUs) return curve.segmentEasing(i)
        }
        return null
    }
}
