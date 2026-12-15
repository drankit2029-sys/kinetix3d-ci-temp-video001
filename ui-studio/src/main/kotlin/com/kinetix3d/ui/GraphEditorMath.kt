package com.kinetix3d.ui

import com.kinetix3d.evaluator.AnalyticalSpringSolver
import com.kinetix3d.evaluator.CurveVelocitySampler
import com.kinetix3d.evaluator.SpringConfig
import com.kinetix3d.model.Easing
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Self-contained graph-editor math. Velocity is sampled **locally** in
 * `:ui-studio` with a central finite difference; value uses the existing
 * [KeyframeEvaluator.evaluateFloat]. **Zero compile dependency on `4A`**
 * (`4C` deduplicates onto `CurveVelocitySampler`).
 */
object GraphEditorMath {
    /** Bezier-handle hit radius (>= 28.dp). */
    const val HANDLE_HIT_RADIUS_DP = 28f

    /** Keyframe snap targets. */
    const val SNAP_MIN = 0f
    const val SNAP_MID = 0.5f
    const val SNAP_MAX = 1f
    val SNAP_VALUES = listOf(SNAP_MIN, SNAP_MID, SNAP_MAX)

    /** Spring XY pad ranges. */
    const val SPRING_STIFFNESS_MIN = 50f
    const val SPRING_STIFFNESS_MAX = 1200f
    const val SPRING_DAMPING_RATIO_MIN = 0.1f
    const val SPRING_DAMPING_RATIO_MAX = 1.5f

    /** Handle X clamp: `x1, x2 in [0f, 1f]`. */
    const val HANDLE_X_MIN = 0f
    const val HANDLE_X_MAX = 1f

    const val MIN_KEYFRAME_GAP_US = 1_000L
    const val PLAYHEAD_KEY_SNAP_US = 16_667L

    data class BezierHandlePositions(
        val outX: Float,
        val outY: Float,
        val inX: Float,
        val inY: Float,
    )

    fun addOrUpdateKeyframe(
        curve: KeyframeCurve<Float>,
        timeUs: Long,
        value: Float,
        clipDurationUs: Long,
    ): KeyframeCurve<Float> {
        val duration = clipDurationUs.coerceAtLeast(MIN_KEYFRAME_GAP_US)
        val t = timeUs.coerceIn(0L, duration)
        val v = if (value.isFinite()) value else 0f
        val exactIdx = curve.keyframes.indexOfFirst { it.timeUs == t }
        val existingIdx =
            if (exactIdx >= 0) exactIdx else curve.keyframes.indexOfFirst { abs(it.timeUs - t) <= PLAYHEAD_KEY_SNAP_US }
        if (existingIdx >= 0) {
            val keys = curve.keyframes.toMutableList()
            keys[existingIdx] = keys[existingIdx].copy(value = v)
            return curve.copy(keyframes = keys)
        }
        val keys = curve.keyframes.toMutableList()
        var insertAt = keys.indexOfFirst { it.timeUs > t }.let { if (it < 0) keys.size else it }
        var tt = t
        // Nudge to keep strict monotonicity vs neighbours.
        if (insertAt > 0 && tt <= keys[insertAt - 1].timeUs) tt = keys[insertAt - 1].timeUs + MIN_KEYFRAME_GAP_US
        if (insertAt < keys.size && tt >= keys[insertAt].timeUs) {
            tt = keys[insertAt].timeUs - MIN_KEYFRAME_GAP_US
            if (insertAt > 0 && tt <= keys[insertAt - 1].timeUs) {
                // No room between neighbours: shift by inserting after prev+gap and dropping conflict by moving next? fallback: place at prev+gap (may still conflict) - instead bump tt forward and re-find.
                tt = keys[insertAt - 1].timeUs + MIN_KEYFRAME_GAP_US
                // If still >= next, we must move insertAt forward until a gap exists.
                while (insertAt < keys.size && tt >= keys[insertAt].timeUs) {
                    insertAt++
                    if (insertAt > 0 && tt <= keys.getOrNull(insertAt - 1)?.timeUs ?: Long.MIN_VALUE) {
                        tt = (keys.getOrNull(insertAt - 1)?.timeUs ?: tt) + MIN_KEYFRAME_GAP_US
                    }
                }
            }
        }
        tt = tt.coerceIn(0L, duration)
        // Final safety: if tt collides, nudge forward by gap from prev, or backward from next.
        if (insertAt > 0 && tt <= keys[insertAt - 1].timeUs) tt = keys[insertAt - 1].timeUs + MIN_KEYFRAME_GAP_US
        if (insertAt < keys.size && tt >= keys[insertAt].timeUs) tt = keys[insertAt].timeUs - MIN_KEYFRAME_GAP_US
        if (tt < 0L) tt = 0L
        // Recompute insert index based on final tt if needed
        insertAt = keys.indexOfFirst { it.timeUs > tt }.let { if (it < 0) keys.size else it }
        val gapPrev = keys.getOrNull(insertAt - 1)
        val gapNext = keys.getOrNull(insertAt)
        val noSlot =
            (gapPrev != null && tt <= gapPrev.timeUs) ||
                (gapNext != null && tt >= gapNext.timeUs) ||
                (gapPrev != null && gapNext != null && gapNext.timeUs - gapPrev.timeUs < 2L)
        if (noSlot) {
            // No legal slot: update the nearer neighbour in place instead of
            // violating KeyframeCurve's strictly-increasing invariant.
            val target =
                when {
                    gapPrev == null -> insertAt
                    gapNext == null -> insertAt - 1
                    tt - gapPrev.timeUs <= gapNext.timeUs - tt -> insertAt - 1
                    else -> insertAt
                }.coerceIn(0, keys.lastIndex)
            keys[target] = keys[target].copy(value = v)
            return curve.copy(keyframes = keys)
        }
        keys.add(insertAt, Keyframe(tt, v, Easing.Linear))
        return curve.copy(keyframes = keys)
    }

    fun deleteKeyframeAt(
        curve: KeyframeCurve<Float>,
        index: Int,
    ): KeyframeCurve<Float> {
        if (curve.keyframes.size <= 1 || index !in curve.keyframes.indices) return curve
        val keys = curve.keyframes.toMutableList()
        keys.removeAt(index)
        return curve.copy(keyframes = keys)
    }

    fun retimeAndSetKeyframe(
        curve: KeyframeCurve<Float>,
        index: Int,
        newTimeUs: Long,
        newValue: Float,
        clipDurationUs: Long,
    ): KeyframeCurve<Float> {
        if (index !in curve.keyframes.indices) return curve
        val duration = clipDurationUs.coerceAtLeast(MIN_KEYFRAME_GAP_US)
        val prevTime = if (index > 0) curve.keyframes[index - 1].timeUs else null
        val nextTime = if (index < curve.keyframes.lastIndex) curve.keyframes[index + 1].timeUs else null
        // Strict open interval: a retimed key must stay strictly between neighbours.
        val strictLo = prevTime?.plus(1L) ?: 0L
        val strictHi = nextTime?.minus(1L) ?: maxOf(duration, curve.keyframes[index].timeUs)
        val paddedLo = maxOf(strictLo, prevTime?.plus(MIN_KEYFRAME_GAP_US) ?: strictLo)
        val paddedHi = minOf(strictHi, nextTime?.minus(MIN_KEYFRAME_GAP_US) ?: strictHi)
        val t =
            when {
                strictLo > strictHi -> curve.keyframes[index].timeUs
                paddedLo <= paddedHi -> newTimeUs.coerceIn(paddedLo, paddedHi)
                else -> ((strictLo + strictHi) / 2L).coerceIn(strictLo, strictHi)
            }
        val v = if (newValue.isFinite()) newValue else curve.keyframes[index].value
        val keys = curve.keyframes.toMutableList()
        keys[index] = keys[index].copy(timeUs = t, value = v)
        return curve.copy(keyframes = keys)
    }

    fun prevKeyframeTimeUs(
        curve: KeyframeCurve<Float>,
        playheadUs: Long,
    ): Long? =
        curve.keyframes
            .map { it.timeUs }
            .filter { it < playheadUs - PLAYHEAD_KEY_SNAP_US }
            .maxOrNull()
            ?: curve.keyframes
                .map { it.timeUs }
                .filter { it < playheadUs }
                .maxOrNull()

    fun nextKeyframeTimeUs(
        curve: KeyframeCurve<Float>,
        playheadUs: Long,
    ): Long? =
        curve.keyframes
            .map { it.timeUs }
            .filter { it > playheadUs + PLAYHEAD_KEY_SNAP_US }
            .minOrNull()
            ?: curve.keyframes
                .map { it.timeUs }
                .filter { it > playheadUs }
                .minOrNull()

    fun hasKeyframeNear(
        curve: KeyframeCurve<Float>,
        playheadUs: Long,
        toleranceUs: Long = PLAYHEAD_KEY_SNAP_US,
    ): Int = curve.keyframes.indexOfFirst { abs(it.timeUs - playheadUs) <= toleranceUs }

    fun computeBezierHandles(
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        bezier: Easing.CubicBezier,
        canvasHeightPx: Float,
    ): BezierHandlePositions {
        val segDx = (x1 - x0).coerceAtLeast(1f)
        val rawDy = y1 - y0
        val segDy = if (abs(rawDy) < 12f) -canvasHeightPx * 0.25f else rawDy
        return BezierHandlePositions(
            outX = x0 + bezier.x1.coerceIn(0f, 1f) * segDx,
            outY = y0 + bezier.y1 * segDy,
            inX = x0 + bezier.x2.coerceIn(0f, 1f) * segDx,
            inY = y0 + bezier.y2 * segDy,
        )
    }

    fun bezierFromHandleDrag(
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        touchX: Float,
        touchY: Float,
        isOutHandle: Boolean,
        current: Easing.CubicBezier,
        canvasHeightPx: Float,
    ): Pair<Easing.CubicBezier, Boolean> {
        val segDx = (x1 - x0).let { if (it.isFinite()) it.coerceAtLeast(1f) else 1f }
        val rawDy = y1 - y0
        val segDy = if (rawDy.isFinite() && abs(rawDy) < 12f) -canvasHeightPx * 0.25f else rawDy
        val safeSegDy = if (!segDy.isFinite() || abs(segDy) < 1e-4f) 1f else segDy
        var nx = ((touchX - x0) / segDx)
        nx = if (nx.isFinite()) nx.coerceIn(0f, 1f) else 0.5f
        var ny = ((touchY - y0) / safeSegDy)
        ny = if (ny.isFinite()) ny.coerceIn(-1.5f, 2.5f) else 0f
        var snapped = false
        for (target in SNAP_VALUES) {
            if (abs(nx - target) <= 0.05f) {
                nx = target
                snapped = true
            }
            if (abs(ny - target) <= 0.05f) {
                ny = target
                snapped = true
            }
        }
        val updated =
            if (isOutHandle) {
                current.copy(x1 = nx, y1 = ny)
            } else {
                current.copy(x2 = nx, y2 = ny)
            }
        return updated to snapped
    }

    fun computeDynamicYRange(
        curve: KeyframeCurve<Float>,
        bounds: CurveValueBounds,
        mode: GraphEditorMode,
    ): Pair<Float, Float> {
        if (mode == GraphEditorMode.VELOCITY) {
            var minV = 0f
            var maxV = 0f
            val rangeUs = curve.endTimeUs - curve.startTimeUs
            if (rangeUs > 0L) {
                for (i in 0..24) {
                    val v = sampleVelocityCurve(curve, curve.startTimeUs + rangeUs * i / 24)
                    if (v.isFinite()) {
                        minV = minOf(minV, v)
                        maxV = maxOf(maxV, v)
                    }
                }
            }
            if (curve.keyframes.size < 2) {
                for (k in curve.keyframes) {
                    if (!k.value.isFinite()) continue
                    if (k.value < minV) minV = k.value
                    if (k.value > maxV) maxV = k.value
                }
            }
            return (minOf(0f, minV * 1.1f)) to maxOf(4f, maxV * 1.1f)
        }
        var minV = bounds.min
        var maxV = bounds.max
        if (minV > maxV) {
            val tmp = minV
            minV = maxV
            maxV = tmp
        }
        for (k in curve.keyframes) {
            if (k.value < minV) minV = k.value
            if (k.value > maxV) maxV = k.value
        }
        // Sample overshoot points
        if (curve.keyframes.size >= 2) {
            val dur = (curve.endTimeUs - curve.startTimeUs).coerceAtLeast(1L)
            for (i in 0..20) {
                val t = curve.startTimeUs + dur * i / 20
                val v =
                    runCatching {
                        com.kinetix3d.evaluator.KeyframeEvaluator
                            .evaluateFloat(curve, t)
                    }.getOrNull()
                        ?: continue
                if (v < minV) minV = v
                if (v > maxV) maxV = v
            }
        }
        val range = (maxV - minV).coerceAtLeast(1e-4f)
        val head = range * 0.1f
        return (minV - head) to (maxV + head)
    }

    // ------------------------------------------------------------------
    // Value & velocity sampling
    // ------------------------------------------------------------------

    /** `sampleValueCurve(...)` deduplicated onto [CurveVelocitySampler.sampleValueCurve]. */
    fun sampleValueCurve(
        curve: KeyframeCurve<Float>,
        timeUs: Long,
    ): Float = CurveVelocitySampler.sampleValueCurve(curve, timeUs)

    /**
     * `sampleVelocityCurve(...)` deduplicated onto [CurveVelocitySampler.sampleVelocityCurve]:
     * central finite difference `(v(t+dt)-v(t-dt))/(2dt)`, one-sided at boundaries,
     * exact `0f` on [Easing.Hold], `0f` when fewer than two keyframes.
     */
    fun sampleVelocityCurve(
        curve: KeyframeCurve<Float>,
        timeUs: Long,
        dtSeconds: Float = 1f / 240f,
    ): Float = CurveVelocitySampler.sampleVelocityCurve(curve, timeUs, dtSeconds)

    /** Easing shaping the segment containing [timeUs], if any. */
    fun activeSegmentEasing(
        curve: KeyframeCurve<Float>,
        timeUs: Long,
    ): Easing? = CurveVelocitySampler.activeSegmentEasing(curve, timeUs)

    /** Curve the easing commit shapes for [mode]: the matching draft wins over the resolved curve. */
    fun segmentEasingBaseCurve(
        mode: GraphEditorMode,
        draftSpeedCurve: KeyframeCurve<Float>?,
        resolvedSpeedCurve: KeyframeCurve<Float>,
        draftValueCurve: KeyframeCurve<Float>?,
        resolvedValueCurve: KeyframeCurve<Float>,
    ): KeyframeCurve<Float> =
        if (mode == GraphEditorMode.VELOCITY) {
            draftSpeedCurve ?: resolvedSpeedCurve
        } else {
            draftValueCurve ?: resolvedValueCurve
        }

    /** Easing shown/edited for [segmentIndex]; Linear when the curve has no segment. */
    fun easingForEditor(
        curve: KeyframeCurve<Float>,
        segmentIndex: Int,
    ): Easing =
        if (curve.keyframes.size >= 2) {
            curve.segmentEasing(segmentIndex.coerceIn(0, curve.keyframes.size - 2))
        } else {
            Easing.Linear
        }

    /**
     * Retained skeleton API: finite-difference velocity from sampled values.
     * Central difference `(v(t+dt)-v(t-dt))/(2dt)`, one-sided at boundaries.
     */
    fun finiteDifferenceVelocity(
        values: List<Float>,
        timesSec: List<Float>,
        index: Int,
    ): Float {
        if (values.size < 2 || index !in values.indices) return 0f
        val i0 = (index - 1).coerceAtLeast(0)
        val i1 = (index + 1).coerceAtMost(values.lastIndex)
        val dt = (timesSec.getOrElse(i1) { 0f } - timesSec.getOrElse(i0) { 0f })
        if (abs(dt) < 1e-6f) return 0f
        return (values[i1] - values[i0]) / dt
    }

    // ------------------------------------------------------------------
    // Bezier handle hit-testing (>= 28.dp)
    // ------------------------------------------------------------------

    /** Pixel hit radius for a [hitRadiusDp]-dp handle at [density]. */
    fun bezierHandleHitRadiusPx(
        density: Float,
        hitRadiusDp: Float = HANDLE_HIT_RADIUS_DP,
    ): Float = hitRadiusDp * (if (density.isFinite() && density > 0f) density else 1f)

    /** Hit-test a Bezier handle; `hitRadiusPx` defaults to >= 28.dp at density 1. */
    fun hitTestBezierHandle(
        touchXPx: Float,
        touchYPx: Float,
        handleXPx: Float,
        handleYPx: Float,
        hitRadiusPx: Float = HANDLE_HIT_RADIUS_DP,
    ): Boolean = hypot((touchXPx - handleXPx).toDouble(), (touchYPx - handleYPx).toDouble()).toFloat() <= hitRadiusPx

    /** Hit-test in dp. */
    fun hitTestBezierHandleDp(
        touchXDp: Float,
        touchYDp: Float,
        handleXDp: Float,
        handleYDp: Float,
        hitRadiusDp: Float = HANDLE_HIT_RADIUS_DP,
    ): Boolean = hypot((touchXDp - handleXDp).toDouble(), (touchYDp - handleYDp).toDouble()).toFloat() <= hitRadiusDp

    // ------------------------------------------------------------------
    // Snapping
    // ------------------------------------------------------------------

    /** Snap to nearest of [targets] within [threshold], else return [value]. */
    fun snapToPreset(
        value: Float,
        targets: List<Float> = SNAP_VALUES,
        threshold: Float = 0.05f,
    ): Float {
        var best = value
        var bestDist = threshold
        for (t in targets) {
            val d = abs(value - t)
            if (d <= bestDist) {
                bestDist = d
                best = t
            }
        }
        return best
    }

    /** Whether [value] is within snapping distance of a preset. */
    fun isNearSnapTarget(
        value: Float,
        targets: List<Float> = SNAP_VALUES,
        threshold: Float = 0.05f,
    ): Boolean = targets.any { abs(value - it) <= threshold }

    // ------------------------------------------------------------------
    // Spring XY pad + dampingRatio <-> damping
    // ------------------------------------------------------------------

    fun clamp(
        value: Float,
        min: Float,
        max: Float,
    ): Float {
        val lo = if (min.isFinite()) min else 0f
        val hi = if (max.isFinite()) max else lo
        return if (value.isFinite()) value.coerceIn(lo, hi) else lo
    }

    /** X -> stiffness 50..1200. */
    fun springStiffnessFromX(xNormalized: Float): Float =
        lerp(SPRING_STIFFNESS_MIN, SPRING_STIFFNESS_MAX, clamp01(xNormalized))

    /** Y -> dampingRatio zeta 0.1..1.5. */
    fun springDampingRatioFromY(yNormalized: Float): Float =
        lerp(SPRING_DAMPING_RATIO_MIN, SPRING_DAMPING_RATIO_MAX, clamp01(yNormalized))

    /** damping c = 2 * zeta * sqrt(stiffness) (mass = 1). */
    fun dampingRatioToDamping(
        dampingRatio: Float,
        stiffness: Float,
    ): Float {
        val zeta =
            (if (dampingRatio.isFinite()) dampingRatio else SPRING_DAMPING_RATIO_MIN)
                .coerceIn(SPRING_DAMPING_RATIO_MIN, SPRING_DAMPING_RATIO_MAX)
        val k = if (stiffness.isFinite()) stiffness.coerceAtLeast(0f) else 0f
        return 2f * zeta * sqrt(k)
    }

    /** inverse of [dampingRatioToDamping]: zeta = damping / (2 * sqrt(stiffness)). */
    fun dampingToDampingRatio(
        damping: Float,
        stiffness: Float,
    ): Float {
        val omega = sqrt(if (stiffness.isFinite()) stiffness.coerceAtLeast(1e-4f) else 1e-4f)
        if (omega <= 0f) return SPRING_DAMPING_RATIO_MIN
        val c = if (damping.isFinite()) damping else 0f
        return (c / (2f * omega)).coerceIn(SPRING_DAMPING_RATIO_MIN, SPRING_DAMPING_RATIO_MAX)
    }

    /** Spring XY pad -> [SpringConfig]. X -> stiffness 50..1200, Y -> zeta 0.1..1.5. */
    fun springConfigFromXY(
        xNormalized: Float,
        yNormalized: Float,
    ): SpringConfig {
        val stiffness = springStiffnessFromX(xNormalized)
        val zeta = springDampingRatioFromY(yNormalized)
        return SpringConfig(stiffness = stiffness, damping = dampingRatioToDamping(zeta, stiffness))
    }

    /** Spring XY pad -> [Easing.Spring]. */
    fun easingSpringFromXY(
        xNormalized: Float,
        yNormalized: Float,
    ): Easing.Spring {
        val cfg = springConfigFromXY(xNormalized, yNormalized)
        return Easing.Spring(stiffness = cfg.stiffness, damping = cfg.damping)
    }

    /** `settleSeconds` readout for a spring config. */
    fun settleSeconds(config: SpringConfig): Float = AnalyticalSpringSolver.settleSeconds(config)

    /** Closed-form decay sample via [AnalyticalSpringSolver.solve]. */
    fun springSample(
        config: SpringConfig,
        fromValue: Float,
        toValue: Float,
        initialVelocity: Float,
        timeSeconds: Float,
    ): Float = AnalyticalSpringSolver.solve(config, fromValue, toValue, initialVelocity, timeSeconds)

    private fun clamp01(v: Float): Float = if (v.isFinite()) v.coerceIn(0f, 1f) else 0f

    private fun lerp(
        a: Float,
        b: Float,
        t: Float,
    ): Float = a + (b - a) * t
}
