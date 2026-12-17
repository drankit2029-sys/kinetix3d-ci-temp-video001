/*
 * Kinetix3D Studio — core-evaluator
 * Universal keyframe evaluation across every animatable value type.
 */

package com.kinetix3d.evaluator

import com.kinetix3d.model.Color4f
import com.kinetix3d.model.Easing
import com.kinetix3d.model.Extrapolation
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.OklabColor
import com.kinetix3d.model.Quaternion
import com.kinetix3d.model.Vec2
import com.kinetix3d.model.Vec3
import java.math.BigInteger
import kotlin.math.roundToInt
import kotlin.math.sqrt

private fun finiteFloatOr(
    value: Float,
    fallback: Float,
): Float = if (value.isFinite()) value else fallback.takeIf { it.isFinite() } ?: 0f

/**
 * Type-specific interpolation used by [KeyframeEvaluator].
 *
 * [spring] receives a *normalized* incoming velocity (segment progress per second),
 * so the same spring law works for scalars, vectors, colours and quaternions.
 */
interface KeyframeValueLerp<T> {
    fun lerp(
        from: T,
        to: T,
        t: Float,
    ): T

    fun spring(
        from: T,
        to: T,
        config: SpringConfig,
        normalizedInitialVelocity: Float,
        timeSeconds: Float,
    ): T = lerp(from, to, KeyframeEvaluator.springProgress(config, normalizedInitialVelocity, timeSeconds))
}

object FloatKeyframeLerp : KeyframeValueLerp<Float> {
    override fun lerp(
        from: Float,
        to: Float,
        t: Float,
    ): Float {
        if (!from.isFinite() || !to.isFinite() || !t.isFinite()) return finiteFloatOr(from, to)
        if (t == 0f) return from
        if (t == 1f) return to
        val out = from.toDouble() + (to.toDouble() - from.toDouble()) * t.toDouble()
        return out.coerceIn(-Float.MAX_VALUE.toDouble(), Float.MAX_VALUE.toDouble()).toFloat()
    }

    override fun spring(
        from: Float,
        to: Float,
        config: SpringConfig,
        normalizedInitialVelocity: Float,
        timeSeconds: Float,
    ): Float =
        AnalyticalSpringSolver.solve(
            config = config,
            fromValue = from,
            toValue = to,
            initialVelocity = normalizedInitialVelocity * (to - from),
            timeSeconds = timeSeconds,
        )
}

object IntKeyframeLerp : KeyframeValueLerp<Int> {
    override fun lerp(
        from: Int,
        to: Int,
        t: Float,
    ): Int {
        if (!t.isFinite()) return from
        val interpolated = from.toDouble() + (to.toDouble() - from.toDouble()) * t.toDouble()
        return interpolated.coerceIn(Int.MIN_VALUE.toDouble(), Int.MAX_VALUE.toDouble()).roundToInt()
    }
}

object BoolKeyframeLerp : KeyframeValueLerp<Boolean> {
    override fun lerp(
        from: Boolean,
        to: Boolean,
        t: Float,
    ): Boolean = if (t < 0.5f) from else to
}

object Vec2KeyframeLerp : KeyframeValueLerp<Vec2> {
    override fun lerp(
        from: Vec2,
        to: Vec2,
        t: Float,
    ): Vec2 = Vec2(FloatKeyframeLerp.lerp(from.x, to.x, t), FloatKeyframeLerp.lerp(from.y, to.y, t))
}

object Vec3KeyframeLerp : KeyframeValueLerp<Vec3> {
    override fun lerp(
        from: Vec3,
        to: Vec3,
        t: Float,
    ): Vec3 =
        Vec3(
            FloatKeyframeLerp.lerp(from.x, to.x, t),
            FloatKeyframeLerp.lerp(from.y, to.y, t),
            FloatKeyframeLerp.lerp(from.z, to.z, t),
        )
}

object QuaternionKeyframeLerp : KeyframeValueLerp<Quaternion> {
    private fun finite(q: Quaternion): Boolean = q.x.isFinite() && q.y.isFinite() && q.z.isFinite() && q.w.isFinite()

    override fun lerp(
        from: Quaternion,
        to: Quaternion,
        t: Float,
    ): Quaternion {
        if (!t.isFinite() || !finite(from) || !finite(to)) {
            return when {
                finite(from) -> from
                finite(to) -> to
                else -> Quaternion.IDENTITY
            }
        }
        val q = Quaternion.slerp(from, to, t)
        if (finite(q)) return q
        // Double-precision normalized lerp: Float.MAX_VALUE components must never yield (0,0,0,0).
        val nx = FloatKeyframeLerp.lerp(from.x, to.x, t)
        val ny = FloatKeyframeLerp.lerp(from.y, to.y, t)
        val nz = FloatKeyframeLerp.lerp(from.z, to.z, t)
        val nw = FloatKeyframeLerp.lerp(from.w, to.w, t)
        val dx = nx.toDouble()
        val dy = ny.toDouble()
        val dz = nz.toDouble()
        val dw = nw.toDouble()
        val len = sqrt(dx * dx + dy * dy + dz * dz + dw * dw)
        return if (!len.isFinite() || len <= 1e-6) {
            Quaternion.IDENTITY
        } else {
            Quaternion((dx / len).toFloat(), (dy / len).toFloat(), (dz / len).toFloat(), (dw / len).toFloat())
        }
    }
}

object Color4fKeyframeLerp : KeyframeValueLerp<Color4f> {
    override fun lerp(
        from: Color4f,
        to: Color4f,
        t: Float,
    ): Color4f =
        Color4f(
            FloatKeyframeLerp.lerp(from.r, to.r, t),
            FloatKeyframeLerp.lerp(from.g, to.g, t),
            FloatKeyframeLerp.lerp(from.b, to.b, t),
            FloatKeyframeLerp.lerp(from.a, to.a, t),
        )
}

/** Perceptual Oklab interpolation; see [OklabColor.lerpOklab]. Linear alpha, NaN-safe, gamut-clamped. */
object OklabColor4fKeyframeLerp : KeyframeValueLerp<Color4f> {
    override fun lerp(
        from: Color4f,
        to: Color4f,
        t: Float,
    ): Color4f = OklabColor.lerpOklab(from, to, t)
}

/** Color interpolation space for [KeyframeEvaluator.evaluateColor]. */
enum class ColorInterpolationSpace {
    /** Component-wise linear-light sRGBA (default; backwards compatible). */
    LINEAR_RGBA,

    /** Perceptual Oklab (linear alpha). */
    OKLAB,
}

/** Best-effort spline morph: vertex counts must match, otherwise a step is used. */
object SplineVerticesKeyframeLerp : KeyframeValueLerp<List<BezierVertex>> {
    private fun sanitizeVec3(v: Vec3): Vec3 =
        Vec3(
            if (v.x.isFinite()) v.x else 0f,
            if (v.y.isFinite()) v.y else 0f,
            if (v.z.isFinite()) v.z else 0f,
        )

    private fun sanitizeVertices(verts: List<BezierVertex>): List<BezierVertex> =
        verts.map { v ->
            BezierVertex(
                position = sanitizeVec3(v.position),
                inTangent = sanitizeVec3(v.inTangent),
                outTangent = sanitizeVec3(v.outTangent),
                featherRadius = if (v.featherRadius.isFinite()) v.featherRadius else 0f,
            )
        }

    override fun lerp(
        from: List<BezierVertex>,
        to: List<BezierVertex>,
        t: Float,
    ): List<BezierVertex> {
        if (!t.isFinite()) return sanitizeVertices(from)
        if (from.size != to.size) return sanitizeVertices(if (t < 0.5f) from else to)
        return List(from.size) { index ->
            val a = from[index]
            val b = to[index]
            BezierVertex(
                position = Vec3KeyframeLerp.lerp(a.position, b.position, t),
                inTangent = Vec3KeyframeLerp.lerp(a.inTangent, b.inTangent, t),
                outTangent = Vec3KeyframeLerp.lerp(a.outTangent, b.outTangent, t),
                featherRadius = FloatKeyframeLerp.lerp(a.featherRadius, b.featherRadius, t),
            )
        }
    }
}

/**
 * Evaluates a [KeyframeCurve] at an arbitrary timestamp.
 *
 * * binary-searches the active segment,
 * * honours [Extrapolation.HOLD], `LINEAR`, `LOOP` and `PING_PONG`,
 * * uses the outgoing keyframe's easing, falling back to the target keyframe's
 *   easing when the outgoing one is the default [Easing.Linear],
 * * feeds the incoming segment derivative to [AnalyticalSpringSolver] so a spring
 *   segment does not restart from zero velocity.
 */
object KeyframeEvaluator {
    private const val MAX_NORMALIZED_VELOCITY = 1_000f
    private const val BEZIER_SLOPE_EPSILON = 1e-4f

    fun <T> evaluate(
        curve: KeyframeCurve<T>,
        timeUs: Long,
        lerp: KeyframeValueLerp<T>,
    ): T {
        val keys = curve.keyframes
        require(keys.isNotEmpty()) { "Cannot evaluate an empty keyframe curve" }
        if (keys.size == 1) return keys.first().value

        val startUs = keys.first().timeUs
        val endUs = keys.last().timeUs
        if (timeUs in startUs..endUs) {
            return evaluateInRange(curve, timeUs, lerp)
        }

        return when (curve.extrapolation) {
            Extrapolation.HOLD -> if (timeUs < startUs) keys.first().value else keys.last().value
            Extrapolation.LINEAR -> extrapolateLinear(curve, timeUs, lerp)
            Extrapolation.LOOP -> evaluateInRange(curve, wrapLoop(timeUs, startUs, endUs), lerp)
            Extrapolation.PING_PONG -> evaluateInRange(curve, wrapPingPong(timeUs, startUs, endUs), lerp)
        }
    }

    fun evaluateFloat(
        curve: KeyframeCurve<Float>,
        timeUs: Long,
    ): Float = evaluate(curve, timeUs, FloatKeyframeLerp)

    fun evaluateInt(
        curve: KeyframeCurve<Int>,
        timeUs: Long,
    ): Int = evaluate(curve, timeUs, IntKeyframeLerp)

    fun evaluateBool(
        curve: KeyframeCurve<Boolean>,
        timeUs: Long,
    ): Boolean = evaluate(curve, timeUs, BoolKeyframeLerp)

    fun evaluateVec2(
        curve: KeyframeCurve<Vec2>,
        timeUs: Long,
    ): Vec2 = evaluate(curve, timeUs, Vec2KeyframeLerp)

    fun evaluateVec3(
        curve: KeyframeCurve<Vec3>,
        timeUs: Long,
    ): Vec3 = evaluate(curve, timeUs, Vec3KeyframeLerp)

    fun evaluateQuaternion(
        curve: KeyframeCurve<Quaternion>,
        timeUs: Long,
    ): Quaternion = evaluate(curve, timeUs, QuaternionKeyframeLerp)

    fun evaluateColor(
        curve: KeyframeCurve<Color4f>,
        timeUs: Long,
    ): Color4f = evaluate(curve, timeUs, Color4fKeyframeLerp)

    fun evaluateColor(
        curve: KeyframeCurve<Color4f>,
        timeUs: Long,
        space: ColorInterpolationSpace = ColorInterpolationSpace.LINEAR_RGBA,
    ): Color4f =
        evaluate(
            curve,
            timeUs,
            if (space == ColorInterpolationSpace.OKLAB) OklabColor4fKeyframeLerp else Color4fKeyframeLerp,
        )

    fun evaluateSplineVertices(
        curve: KeyframeCurve<List<BezierVertex>>,
        timeUs: Long,
    ): List<BezierVertex> = evaluate(curve, timeUs, SplineVerticesKeyframeLerp)

    /** Normalized `0 → 1` spring progress for callers that interpolate generically. */
    fun springProgress(
        config: SpringConfig,
        normalizedInitialVelocity: Float,
        timeSeconds: Float,
    ): Float {
        val safeVel =
            if (normalizedInitialVelocity.isFinite()) {
                normalizedInitialVelocity.coerceIn(-MAX_NORMALIZED_VELOCITY, MAX_NORMALIZED_VELOCITY)
            } else {
                0f
            }
        val safeTime = if (timeSeconds.isFinite()) timeSeconds else 0f
        return AnalyticalSpringSolver.solve(
            config = config,
            fromValue = 0f,
            toValue = 1f,
            initialVelocity = safeVel,
            timeSeconds = safeTime,
        )
    }

    private fun <T> evaluateInRange(
        curve: KeyframeCurve<T>,
        timeUs: Long,
        lerp: KeyframeValueLerp<T>,
    ): T {
        val keys = curve.keyframes
        val endUs = keys.last().timeUs
        if (timeUs >= endUs) return keys.last().value
        if (timeUs <= keys.first().timeUs) return keys.first().value

        var low = 0
        var high = keys.size - 1
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (keys[mid].timeUs <= timeUs) low = mid else high = mid - 1
        }
        val index = low.coerceAtMost(keys.size - 2)
        val from = keys[index]
        val to = keys[index + 1]
        val span = (to.timeUs.toDouble() - from.timeUs.toDouble()).coerceAtLeast(1.0)
        val x = ((timeUs.toDouble() - from.timeUs.toDouble()) / span).coerceIn(0.0, 1.0).toFloat()

        return when (val easing = curve.segmentEasing(index)) {
            Easing.Linear -> {
                lerp.lerp(from.value, to.value, x)
            }

            Easing.Hold -> {
                from.value
            }

            is Easing.CubicBezier -> {
                lerp.lerp(from.value, to.value, CubicBezierSolver.evaluate(easing, x))
            }

            is Easing.Spring -> {
                val config = SpringConfig(easing.stiffness, easing.damping)
                val seconds = x * AnalyticalSpringSolver.settleSeconds(config)
                lerp.spring(
                    from = from.value,
                    to = to.value,
                    config = config,
                    normalizedInitialVelocity = incomingVelocity(curve, index),
                    timeSeconds = seconds,
                )
            }
        }
    }

    private fun <T> extrapolateLinear(
        curve: KeyframeCurve<T>,
        timeUs: Long,
        lerp: KeyframeValueLerp<T>,
    ): T {
        val keys = curve.keyframes
        return if (timeUs < keys.first().timeUs) {
            val from = keys[0]
            val to = keys[1]
            val durationD = (to.timeUs.toDouble() - from.timeUs.toDouble()).coerceAtLeast(1.0)
            val t = ((timeUs.toDouble() - from.timeUs.toDouble()) / durationD).toFloat()
            if (t.isFinite()) lerp.lerp(from.value, to.value, t) else from.value
        } else {
            val from = keys[keys.size - 2]
            val to = keys.last()
            val durationD = (to.timeUs.toDouble() - from.timeUs.toDouble()).coerceAtLeast(1.0)
            val t = ((timeUs.toDouble() - from.timeUs.toDouble()) / durationD).toFloat()
            if (t.isFinite()) lerp.lerp(from.value, to.value, t) else to.value
        }
    }

    /**
     * Normalized derivative of the segment ending at keyframe [index], expressed in
     * segment-progress units per second. Zero for the first keyframe.
     */
    private fun <T> incomingVelocity(
        curve: KeyframeCurve<T>,
        index: Int,
    ): Float {
        if (index <= 0) return 0f
        val keys = curve.keyframes
        val previous = keys[index - 1]
        val current = keys[index]
        val seconds = ((current.timeUs.toDouble() - previous.timeUs.toDouble()) / 1_000_000.0).toFloat()
        if (seconds <= 0f) return 0f

        val slope =
            when (val easing = curve.segmentEasing(index - 1)) {
                Easing.Linear -> {
                    1f
                }

                Easing.Hold -> {
                    0f
                }

                is Easing.CubicBezier -> {
                    val before = CubicBezierSolver.evaluate(easing, 1f - BEZIER_SLOPE_EPSILON)
                    (1f - before) / BEZIER_SLOPE_EPSILON
                }

                is Easing.Spring -> {
                    0f
                }
            }
        if (!slope.isFinite()) return 0f
        return (slope / seconds).coerceIn(-MAX_NORMALIZED_VELOCITY, MAX_NORMALIZED_VELOCITY)
    }

    private fun wrapLoop(
        timeUs: Long,
        startUs: Long,
        endUs: Long,
    ): Long {
        val span = endUs.toBigInteger() - startUs.toBigInteger()
        if (span <= BigInteger.ZERO) return startUs
        val offset = (timeUs.toBigInteger() - startUs.toBigInteger()).mod(span)
        return (startUs.toBigInteger() + offset).toLong()
    }

    private fun wrapPingPong(
        timeUs: Long,
        startUs: Long,
        endUs: Long,
    ): Long {
        val span = endUs.toBigInteger() - startUs.toBigInteger()
        if (span <= BigInteger.ZERO) return startUs
        val period = span.shiftLeft(1)
        val phase = (timeUs.toBigInteger() - startUs.toBigInteger()).mod(period)
        val offset = if (phase <= span) phase else period - phase
        return (startUs.toBigInteger() + offset).toLong()
    }
}
