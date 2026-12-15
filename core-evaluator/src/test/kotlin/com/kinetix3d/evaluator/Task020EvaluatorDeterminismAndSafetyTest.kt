package com.kinetix3d.evaluator

import com.kinetix3d.model.Easing
import com.kinetix3d.model.Extrapolation
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.ParametricPolygons
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * TASK-020 WS-A: parser recursion bounds, evaluation re-entrancy bounds, the shared
 * wiggle noise source, and NaN/Long-overflow hardening across the evaluator surface.
 */
class Task020EvaluatorDeterminismAndSafetyTest {
    private fun evaluate(
        source: String,
        context: ExpressionContext = Task020StubContext(),
    ): Float = ExpressionBytecodeVm.compile(source).evaluate(context)

    // ------------------------------------------------------------------ parser depth

    @Test
    fun `deeply nested parentheses fail with a bounded ExpressionException`() {
        val nested = "(".repeat(2_000) + "1" + ")".repeat(2_000)
        val error = assertFailsWith<ExpressionException> { ExpressionBytecodeVm.compile(nested) }
        assertTrue(error.message.orEmpty().contains("nesting depth"), error.message.orEmpty())
    }

    @Test
    fun `parenthesis nesting within the limit still compiles and evaluates`() {
        val nested = "(".repeat(60) + "1 + 2" + ")".repeat(60)
        assertEquals(3f, evaluate(nested))
    }

    @Test
    fun `long unary chains parse iteratively without stack overflow`() {
        assertEquals(1f, evaluate("-".repeat(5_000) + "1"))
        assertEquals(-1f, evaluate("-".repeat(5_001) + "1"))
        assertEquals(7f, evaluate("+".repeat(5_000) + "7"))
    }

    @Test
    fun `right associative power chains are depth bounded`() {
        assertEquals(512f, evaluate("2 ^ 3 ^ 2"))
        val deep = List(100) { "2" }.joinToString(" ^ ")
        val error = assertFailsWith<ExpressionException> { ExpressionBytecodeVm.compile(deep) }
        assertTrue(error.message.orEmpty().contains("nesting depth"), error.message.orEmpty())
    }

    @Test
    fun `nested function arguments are depth bounded`() {
        val nested = "add(".repeat(200) + "1" + ")".repeat(200)
        val error = assertFailsWith<ExpressionException> { ExpressionBytecodeVm.compile(nested) }
        assertTrue(error.message.orEmpty().contains("nesting depth"), error.message.orEmpty())
    }

    @Test
    fun `runtime cache falls back instead of crashing on excessive nesting`() {
        val cache = ExpressionRuntimeCache()
        val nested = "(".repeat(2_000) + "1" + ")".repeat(2_000)
        assertEquals(42f, cache.evaluateOrFallback(nested, DagExpressionContext(), 42f))
    }

    // ------------------------------------------------------------------ re-entrancy

    @Test
    fun `cyclic re-entrant evaluation is depth bounded`() {
        lateinit var compiled: CompiledExpression
        compiled = ExpressionBytecodeVm.compile("recurse()")
        val context =
            object : ExpressionContext {
                override fun loadVariable(name: String): Float? = null

                override fun callFunction(call: ExpressionCall): Float? =
                    if (call.functionName == "recurse") compiled.evaluate(this) else null
            }
        val error = assertFailsWith<ExpressionException> { compiled.evaluate(context) }
        assertTrue(error.message.orEmpty().contains("re-entrancy depth"), error.message.orEmpty())
        // The thread-local scratch is fully unwound after the failure.
        assertEquals(1f, evaluate("1"))
    }

    @Test
    fun `re-entrancy allows eight nested runs and rejects the ninth`() {
        lateinit var compiled: CompiledExpression
        compiled = ExpressionBytecodeVm.compile("recurse()")

        fun contextWith(remaining: Int): ExpressionContext {
            var left = remaining
            return object : ExpressionContext {
                override fun loadVariable(name: String): Float? = null

                override fun callFunction(call: ExpressionCall): Float? {
                    if (call.functionName != "recurse") return null
                    if (left == 0) return 1f
                    left--
                    return compiled.evaluate(this)
                }
            }
        }

        assertEquals(1f, compiled.evaluate(contextWith(7)))
        assertFailsWith<ExpressionException> { compiled.evaluate(contextWith(8)) }
    }

    @Test
    fun `runtime cache falls back when re-entrant evaluation runs away`() {
        val cache = ExpressionRuntimeCache()
        val expression = "recurse()"
        lateinit var compiled: CompiledExpression
        compiled = ExpressionBytecodeVm.compile(expression)
        val context =
            object : ExpressionContext {
                override fun loadVariable(name: String): Float? = null

                override fun callFunction(call: ExpressionCall): Float? =
                    if (call.functionName == "recurse") compiled.evaluate(this) else null
            }
        assertEquals(9f, cache.evaluateOrFallback(expression, context, 9f))
    }

    // ------------------------------------------------------------------ shared noise

    @Test
    fun `standard and dag contexts agree bit for bit on wiggle`() {
        val compiled = ExpressionBytecodeVm.compile("wiggle(3.7, 12.5, 42)")
        val unseeded = ExpressionBytecodeVm.compile("wiggle(4, 25)")
        for (step in -5..20) {
            val time = step * 0.173f
            val standard = StandardExpressionContext(timeSeconds = time)
            val dag = DagExpressionContext().update(timeSeconds = time, baseValue = 0f)
            assertEquals(compiled.evaluate(standard), compiled.evaluate(dag), 0f, "seed mismatch at t=$time")
            assertEquals(unseeded.evaluate(standard), unseeded.evaluate(dag), 0f, "unseeded mismatch at t=$time")
        }
    }

    @Test
    fun `shared noise is deterministic and bounded`() {
        val value = ExpressionNoise.valueNoise(12_345, 7)
        assertEquals(value, ExpressionNoise.valueNoise(12_345, 7), 0f)
        assertTrue(value >= -1f && value < 1f, "noise out of range: $value")
    }

    @Test
    fun `wiggle sanitizes non finite parameters`() {
        val context = StandardExpressionContext(timeSeconds = 1f)
        assertEquals(0f, evaluate("wiggle(0 / 0, 10)", context), 0f)
        assertEquals(0f, evaluate("wiggle(4, 0 / 0)", context), 0f)
        assertEquals(0f, evaluate("wiggle()", context), 0f)
        assertEquals(0f, evaluate("wiggle(-4, 10)", context), 0f)
        assertEquals(0f, evaluate("wiggle(4, 0)", context), 0f)
        val unseeded = evaluate("wiggle(4, 10, 0)", context)
        assertEquals(unseeded, evaluate("wiggle(4, 10, 1 / 0)", context), 0f)
        assertEquals(unseeded, evaluate("wiggle(4, 10, 0 / 0)", context), 0f)
        assertTrue(evaluate("wiggle(1e30, 1e30)", context).isFinite())
        assertTrue(evaluate("wiggle(3, 10)", StandardExpressionContext(timeSeconds = Float.NaN)).isFinite())
    }

    // ------------------------------------------------------------------ expression math

    @Test
    fun `round and clamp sanitize non finite inputs`() {
        assertEquals(2f, evaluate("round(1.6)"))
        assertEquals(0f, evaluate("round(1 / 0)"))
        assertEquals(0f, evaluate("round(0 / 0)"))
        assertEquals(1f, evaluate("clamp(2, 0, 1)"))
        assertEquals(-1f, evaluate("clamp(-2, -1, 1)"))
        assertEquals(0f, evaluate("clamp(0 / 0, 0, 1)"))
        assertEquals(0.5f, evaluate("clamp(0.5, 0 / 0, 1)"))
        assertEquals(0.5f, evaluate("clamp(0.5, 0, 0 / 0)"))
    }

    @Test
    fun `ramp intrinsics sanitize non finite inputs`() {
        assertEquals(5f, evaluate("linear(0.5, 0, 1, 0, 10)"))
        assertEquals(5f, evaluate("linear(0 / 0, 0, 1, 5, 10)"))
        assertEquals(5f, evaluate("linear(0.5, 0 / 0, 1, 5, 10)"))
        assertEquals(5f, evaluate("linear(0.5, 0, 1, 5, 0 / 0)"))
        assertEquals(0f, evaluate("ease(0.5, 0, 1, 0 / 0, 10)"))
        assertEquals(0f, evaluate("linear(0.5, 2, 2, 0, 10)"))
        assertEquals(10f, evaluate("linear(2, 0, 1, 0, 10)"))
    }

    @Test
    fun `host functions validate argument counts before indexing`() {
        val context = StandardExpressionContext(audioBandProvider = { 0.25f })
        assertFailsWith<ExpressionException> { evaluate("posterizeTime()", context) }
        assertFailsWith<ExpressionException> { evaluate("valueAtTime()", context) }
        assertEquals(0.25f, evaluate("audioBand()", context))
    }

    @Test
    fun `posterizeTime sanitizes non finite frame rates`() {
        val context = StandardExpressionContext(timeSeconds = 1f, frameRate = 60f)
        assertEquals(0f, evaluate("posterizeTime(1 / 0)", context))
        assertEquals(30f, evaluate("frameRate", context))
        assertEquals(0f, evaluate("posterizeTime(0 / 0)", context))
        assertEquals(30f, evaluate("frameRate", context))
        assertEquals(0f, evaluate("posterizeTime(0)", context))
        assertEquals(1f, evaluate("frameRate", context))
    }

    @Test
    fun `valueAtTime sanitizes non finite time`() {
        val context = StandardExpressionContext(timeSeconds = 2f, valueProvider = { it })
        assertEquals(2f, evaluate("valueAtTime(1 / 0)", context))
        assertEquals(3f, evaluate("valueAtTime(3)", context))
        assertFailsWith<ExpressionException> { evaluate("valueAtTime()", context) }
    }

    // ------------------------------------------------------------------ cubic bezier

    @Test
    fun `newton exhaustion falls back to bisection`() {
        val u = CubicBezierSolver.solveParameter(1f, 0.05f, 0.5f)
        assertEquals(0.5f, CubicBezierSolver.evaluateX(1f, 0.05f, u), 1e-4f)
    }

    @Test
    fun `cubic sampling with huge control points stays finite`() {
        for (step in 0..10) {
            val progress = step / 10f
            val value = CubicBezierSolver.evaluate(0.42f, 1e38f, 0.58f, -1e38f, progress)
            assertTrue(value.isFinite(), "non-finite at progress $progress: $value")
        }
    }

    // ------------------------------------------------------------------ keyframe evaluator

    @Test
    fun `int lerp handles NaN and wide ranges`() {
        assertEquals(3, IntKeyframeLerp.lerp(3, 9, Float.NaN))
        assertEquals(3, IntKeyframeLerp.lerp(3, 9, Float.POSITIVE_INFINITY))
        assertEquals(Int.MIN_VALUE, IntKeyframeLerp.lerp(Int.MIN_VALUE, Int.MAX_VALUE, 0f))
        assertEquals(Int.MAX_VALUE, IntKeyframeLerp.lerp(Int.MIN_VALUE, Int.MAX_VALUE, 1f))
        assertTrue(IntKeyframeLerp.lerp(Int.MIN_VALUE, Int.MAX_VALUE, 0.5f) in -1..0)
    }

    @Test
    fun `spring progress sanitizes non finite inputs`() {
        val config = SpringConfig(stiffness = 170f, damping = 26f)
        val baseline = KeyframeEvaluator.springProgress(config, 0f, 0.25f)
        assertEquals(baseline, KeyframeEvaluator.springProgress(config, Float.NaN, 0.25f), 0f)
        assertEquals(0f, KeyframeEvaluator.springProgress(config, 0f, Float.NaN), 0f)
        val infinite = KeyframeEvaluator.springProgress(config, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
        assertTrue(infinite.isFinite())
    }

    @Test
    fun `segment progress across the full Long range does not overflow`() {
        val curve = KeyframeCurve(listOf(Keyframe(Long.MIN_VALUE, 0f), Keyframe(Long.MAX_VALUE, 10f)))
        assertEquals(0f, KeyframeEvaluator.evaluateFloat(curve, Long.MIN_VALUE), 0f)
        assertEquals(10f, KeyframeEvaluator.evaluateFloat(curve, Long.MAX_VALUE), 0f)
        assertEquals(5f, KeyframeEvaluator.evaluateFloat(curve, 0L), 0.01f)
    }

    @Test
    fun `linear extrapolation across extreme timestamps stays finite`() {
        val curve =
            KeyframeCurve(
                listOf(
                    Keyframe(Long.MIN_VALUE, 0f),
                    Keyframe(Long.MIN_VALUE + 1_000_000L, 10f),
                ),
                Extrapolation.LINEAR,
            )
        val value = KeyframeEvaluator.evaluateFloat(curve, Long.MAX_VALUE)
        assertTrue(value.isFinite(), "extrapolated value must be finite: $value")
        assertTrue(value > 1e5f, "expected large positive extrapolation, got $value")
    }

    @Test
    fun `loop and ping pong wrapping across extreme spans stays in range`() {
        val keys = listOf(Keyframe(Long.MIN_VALUE, 0f), Keyframe(Long.MAX_VALUE, 10f))
        val looped = KeyframeEvaluator.evaluateFloat(KeyframeCurve(keys, Extrapolation.LOOP), 0L)
        assertTrue(looped.isFinite() && looped in 0f..10f, "loop out of range: $looped")
        val pingPong = KeyframeEvaluator.evaluateFloat(KeyframeCurve(keys, Extrapolation.PING_PONG), 0L)
        assertTrue(pingPong.isFinite() && pingPong in 0f..10f, "ping-pong out of range: $pingPong")
        val pingPongEnd = KeyframeEvaluator.evaluateFloat(KeyframeCurve(keys, Extrapolation.PING_PONG), Long.MAX_VALUE)
        assertTrue(pingPongEnd.isFinite() && pingPongEnd in 0f..10f, "ping-pong out of range: $pingPongEnd")
    }

    // ------------------------------------------------------------------ velocity & speed ramps

    @Test
    fun `velocity sampling sanitizes non finite progress`() {
        val shape = ParametricPolygons.ellipse("e", segments = 32)
        val table = PolygonEvaluator.toArcLengthTable(PolygonEvaluator.flatten(shape))
        val atZero = CurveVelocitySampler.sampleVelocity(table, 0f)
        assertEquals(atZero, CurveVelocitySampler.sampleVelocity(table, Float.NaN), 0f)
        assertTrue(CurveVelocitySampler.sampleVelocity(table, Float.POSITIVE_INFINITY).isFinite())
    }

    @Test
    fun `velocity curve sampling sanitizes non finite dt and extreme timestamps`() {
        val curve = KeyframeCurve(listOf(Keyframe(0L, 0f), Keyframe(1_000_000L, 10f)))
        val normal = CurveVelocitySampler.sampleVelocityCurve(curve, 500_000L)
        val nanDt = CurveVelocitySampler.sampleVelocityCurve(curve, 500_000L, Float.NaN)
        assertEquals(normal, nanDt, 1e-6f)
        assertTrue(CurveVelocitySampler.sampleVelocityCurve(curve, Long.MAX_VALUE).isFinite())
        assertTrue(CurveVelocitySampler.sampleVelocityCurve(curve, Long.MIN_VALUE, Float.MAX_VALUE).isFinite())
    }

    @Test
    fun `speed ramp sanitizes non finite easing and extreme spans`() {
        val nanEasing =
            SpeedRampIntegrator.fromCurve(
                KeyframeCurve(
                    listOf(
                        Keyframe(0L, 1f, Easing.CubicBezier(0.5f, Float.NaN, 0.5f, Float.NaN)),
                        Keyframe(1_000_000L, 2f),
                    ),
                ),
            )
        for (step in 0..20) {
            val progress = step / 20f
            val source = nanEasing.mapProgressToSource(progress)
            assertTrue(source.isFinite() && source in 0f..1f)
            assertTrue(nanEasing.mapSourceToProgress(progress).isFinite())
        }
        assertTrue(nanEasing.createDurationScale().isFinite() && nanEasing.createDurationScale() > 0f)

        val extremeSpan =
            SpeedRampIntegrator.fromCurve(
                KeyframeCurve(listOf(Keyframe(Long.MIN_VALUE, 1f), Keyframe(Long.MAX_VALUE, 3f))),
            )
        for (step in 0..20) {
            val progress = step / 20f
            assertTrue(extremeSpan.mapProgressToSource(progress).isFinite())
            assertTrue(extremeSpan.mapSourceToProgress(progress).isFinite())
        }
        assertTrue(extremeSpan.createDurationScale().isFinite() && extremeSpan.createDurationScale() > 0f)

        val extremeSegments =
            SpeedRampIntegrator.fromCurve(
                KeyframeCurve(
                    listOf(
                        Keyframe(Long.MIN_VALUE, 1f),
                        Keyframe(0L, 2f, Easing.CubicBezier(0.2f, 0.05f, 0.65f, 2.5f)),
                        Keyframe(Long.MAX_VALUE, 3f),
                    ),
                ),
            )
        for (step in 0..20) {
            assertTrue(extremeSegments.mapProgressToSource(step / 20f).isFinite())
        }
    }

    private class Task020StubContext : ExpressionContext {
        override fun loadVariable(name: String): Float? = null

        override fun callFunction(call: ExpressionCall): Float? = null
    }
}
