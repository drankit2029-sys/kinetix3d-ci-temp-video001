package com.kinetix3d.evaluator

import com.kinetix3d.model.Color4f
import com.kinetix3d.model.Extrapolation
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.Quaternion
import com.kinetix3d.model.Vec2
import com.kinetix3d.model.Vec3
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TASK-042 WS-1 (S001-05): keyframe interpolation must never leak NaN/Inf/overflow. */
class Task042KeyframeEvaluatorFinitenessTest {
    private fun <T> linear(vararg keys: Keyframe<T>): KeyframeCurve<T> =
        KeyframeCurve(keys.toList(), Extrapolation.LINEAR)

    private fun assertFinite(v: Float) = assertTrue(v.isFinite(), "expected finite Float, got $v")

    private fun assertFinite(v: Vec3) =
        assertTrue(v.x.isFinite() && v.y.isFinite() && v.z.isFinite(), "expected finite Vec3, got $v")

    @Test
    fun `extrapolating past a huge last keyframe stays finite`() {
        val curve = linear(Keyframe(0L, 0f), Keyframe(1L, 1e30f))
        assertFinite(KeyframeEvaluator.evaluateFloat(curve, 1_000_000_000L))
        assertFinite(FloatKeyframeLerp.lerp(0f, 1e30f, 1_000_000_000f))
    }

    @Test
    fun `extreme slope before the first keyframe stays finite for every lerp type`() {
        val b = 1_000_000L
        val e = 2_000_000L
        val time = -1_000_000_000L
        val splineFrom = listOf(BezierVertex(Vec3(0f, 0f, 0f), featherRadius = 1e30f))
        val splineTo = listOf(BezierVertex(Vec3(1e30f, -1e30f, 1e30f), featherRadius = -1e30f))

        assertFinite(KeyframeEvaluator.evaluateFloat(linear(Keyframe(b, 1e30f), Keyframe(e, -1e30f)), time))
        val v2 =
            KeyframeEvaluator.evaluateVec2(
                linear(Keyframe(b, Vec2(1e30f, -1e30f)), Keyframe(e, Vec2(-1e30f, 1e30f))),
                time,
            )
        assertTrue(v2.x.isFinite() && v2.y.isFinite())
        assertFinite(
            KeyframeEvaluator.evaluateVec3(
                linear(Keyframe(b, Vec3(1e30f, 0f, -1e30f)), Keyframe(e, Vec3(-1e30f, 1f, 1e30f))),
                time,
            ),
        )
        val color =
            KeyframeEvaluator.evaluateColor(
                linear(Keyframe(b, Color4f(1e30f, 0f, -1e30f, 1f)), Keyframe(e, Color4f(-1e30f, 1f, 1e30f, 0f))),
                time,
            )
        assertTrue(color.r.isFinite() && color.g.isFinite() && color.b.isFinite() && color.a.isFinite())
        val q =
            KeyframeEvaluator.evaluateQuaternion(
                linear(Keyframe(b, Quaternion(1e30f, 0f, 0f, 1f)), Keyframe(e, Quaternion(0f, -1e30f, 0f, 1f))),
                time,
            )
        assertTrue(q.x.isFinite() && q.y.isFinite() && q.z.isFinite() && q.w.isFinite())
        val vertex =
            KeyframeEvaluator
                .evaluateSplineVertices(linear(Keyframe(b, splineFrom), Keyframe(e, splineTo)), time)
                .single()
        assertFinite(vertex.position)
        assertFinite(vertex.inTangent)
        assertFinite(vertex.outTangent)
        assertFinite(vertex.featherRadius)
    }

    @Test
    fun `float lerp guards non finite inputs and overflow`() {
        assertEquals(1f, FloatKeyframeLerp.lerp(Float.NaN, 1f, 0.5f))
        assertEquals(2f, FloatKeyframeLerp.lerp(Float.NaN, 2f, 0.5f))
        assertEquals(1f, FloatKeyframeLerp.lerp(1f, Float.POSITIVE_INFINITY, 0.5f))
        assertEquals(1f, FloatKeyframeLerp.lerp(1f, Float.NEGATIVE_INFINITY, 0.5f))
        assertEquals(0f, FloatKeyframeLerp.lerp(Float.NaN, Float.NaN, 0.5f))
        assertEquals(1f, FloatKeyframeLerp.lerp(1f, 2f, Float.NaN))
        assertFinite(FloatKeyframeLerp.lerp(-Float.MAX_VALUE, Float.MAX_VALUE, 0.5f))
        assertFinite(FloatKeyframeLerp.lerp(Float.MAX_VALUE, Float.MAX_VALUE, 2f))
        assertEquals(-Float.MAX_VALUE, FloatKeyframeLerp.lerp(Float.MAX_VALUE, -Float.MAX_VALUE, 2f))
        assertEquals(0f, FloatKeyframeLerp.lerp(Float.MAX_VALUE, -Float.MAX_VALUE, 0.5f))
        assertEquals(0.1f, FloatKeyframeLerp.lerp(0.1f, 0.3f, 0f))
        assertEquals(0.3f, FloatKeyframeLerp.lerp(0.1f, 0.3f, 1f))
    }

    @Test
    fun `finite interpolation is exact at endpoints and dyadic midpoints`() {
        assertEquals(1f, FloatKeyframeLerp.lerp(-3f, 5f, 0.5f), 0f)
        assertEquals(-1f, FloatKeyframeLerp.lerp(-3f, 5f, 0.25f), 0f)
        assertEquals(3f, FloatKeyframeLerp.lerp(-3f, 5f, 0.75f), 0f)
        val a = 0.1f
        val b = 0.3f
        val expectedMid = (a.toDouble() + (b.toDouble() - a.toDouble()) * 0.5).toFloat()
        assertEquals(expectedMid, FloatKeyframeLerp.lerp(a, b, 0.5f), 0f)
        val t = 0.37f
        val expected = (a.toDouble() + (b.toDouble() - a.toDouble()) * t.toDouble()).toFloat()
        assertEquals(expected, FloatKeyframeLerp.lerp(a, b, t), 1e-6f)
        val curve = linear(Keyframe(0L, 0f), Keyframe(1_000_000L, 10f))
        assertEquals(-5f, KeyframeEvaluator.evaluateFloat(curve, -500_000L), 0f)
        assertEquals(15f, KeyframeEvaluator.evaluateFloat(curve, 1_500_000L), 0f)
        assertEquals(2.5f, KeyframeEvaluator.evaluateFloat(curve, 250_000L), 0f)
    }
}
