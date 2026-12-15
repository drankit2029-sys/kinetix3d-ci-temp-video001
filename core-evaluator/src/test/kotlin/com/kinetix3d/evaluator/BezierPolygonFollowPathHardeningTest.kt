package com.kinetix3d.evaluator

import com.kinetix3d.model.ParametricPolygons
import com.kinetix3d.model.PolygonShape
import com.kinetix3d.model.PolygonVertex
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BezierPolygonFollowPathHardeningTest {
    private val nonFinite = listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)

    /** Left half of this cubic is flat; the right half stays sharply curved. */
    private fun flatLeftCurvedRight(): PolygonShape =
        PolygonShape(
            polygonId = "flat-left-curved-right",
            vertices =
                listOf(
                    PolygonVertex(0f, 0f),
                    PolygonVertex(1f, 0f, inX = -0.5f, inY = 0.015f),
                ),
            closed = false,
        )

    private fun openCurvedShape(): PolygonShape =
        PolygonShape(
            polygonId = "open-curved",
            vertices =
                listOf(
                    PolygonVertex(0f, 0f, outX = 0.3f, outY = 0.4f),
                    PolygonVertex(0.5f, 0.5f, inX = -0.2f, inY = -0.3f, outX = 0.2f, outY = 0.3f),
                    PolygonVertex(1f, 0f, inX = -0.3f, inY = 0.4f),
                ),
            closed = false,
        )

    private fun curvedTable(): ArcLengthTable =
        PolygonEvaluator.toArcLengthTable(
            PolygonEvaluator.flatten(ParametricPolygons.ellipse("path", segments = 16)),
        )

    @Test
    fun `evaluateX sanitizes NaN parameter to zero`() {
        val value = CubicBezierSolver.evaluateX(0.25f, 0.75f, Float.NaN)
        assertTrue(value.isFinite())
        assertEquals(0f, value)
    }

    @Test
    fun `evaluateX stays finite for infinite and NaN control points`() {
        val inputs = nonFinite + 0.5f
        for (x1 in inputs) {
            for (x2 in inputs) {
                for (u in inputs) {
                    val value = CubicBezierSolver.evaluateX(x1, x2, u)
                    assertTrue(
                        value.isFinite(),
                        "evaluateX($x1, $x2, $u) returned $value",
                    )
                }
            }
        }
    }

    @Test
    fun `flatten subdivides curved right half even when left half is flat`() {
        val points = PolygonEvaluator.flatten(flatLeftCurvedRight())
        assertTrue(points.size > 3, "expected right-half subdivision, got $points")
        assertTrue(
            points.any { it.x > 0.4f && it.x < 0.9f && abs(it.y) > 1e-5f },
            "right-half curvature was dropped: $points",
        )
        assertEquals(0f, points.first().x)
        assertEquals(1f, points.last().x)
    }

    @Test
    fun `flatten respects maxPoints and depth cap on extreme handles`() {
        val shape =
            PolygonShape(
                polygonId = "extreme",
                vertices =
                    listOf(
                        PolygonVertex(0f, 0f, outX = 1e6f, outY = -1e6f),
                        PolygonVertex(1f, 1f, inX = -1e6f, inY = 1e6f),
                    ),
                closed = false,
            )
        for (maxPoints in listOf(4, 32, 256)) {
            val points = PolygonEvaluator.flatten(shape, maxPoints = maxPoints)
            assertTrue(points.size <= maxPoints, "flatten exceeded maxPoints=$maxPoints (${points.size})")
            assertTrue(points.all { it.x.isFinite() && it.y.isFinite() }, "non-finite point in $points")
        }
    }

    @Test
    fun `sampleAtArcLength returns finite start point for non finite distance`() {
        val table =
            PolygonEvaluator.toArcLengthTable(
                listOf(PolygonPoint(0.25f, 0.5f), PolygonPoint(1f, 0.5f)),
            )
        for (distance in nonFinite) {
            val point = PolygonEvaluator.sampleAtArcLength(table, distance)
            assertTrue(point.x.isFinite() && point.y.isFinite(), "sampleAtArcLength($distance) = $point")
            assertEquals(0.25f, point.x)
            assertEquals(0.5f, point.y)
        }
    }

    @Test
    fun `followPath evaluate stays finite for non finite progress across loop modes`() {
        val table = curvedTable()
        for (loopMode in 0..2) {
            for (progress in nonFinite) {
                val transform =
                    FollowPathEvaluator.evaluate(
                        table,
                        progress,
                        orientToPath = true,
                        rotationOffsetDegrees = 15f,
                        loopMode = loopMode,
                    )
                assertTrue(
                    transform.x.isFinite() && transform.y.isFinite() && transform.rotationDegrees.isFinite(),
                    "loopMode=$loopMode progress=$progress -> $transform",
                )
            }
        }
    }

    @Test
    fun `followPath evaluate sanitizes non finite rotation offset to zero`() {
        val table = curvedTable()
        val expected = FollowPathEvaluator.evaluate(table, 0.25f, orientToPath = true)
        for (offset in nonFinite) {
            val transform =
                FollowPathEvaluator.evaluate(
                    table,
                    0.25f,
                    orientToPath = true,
                    rotationOffsetDegrees = offset,
                )
            assertEquals(expected.rotationDegrees, transform.rotationDegrees)
        }
        for (offset in nonFinite) {
            val unoriented =
                FollowPathEvaluator.evaluate(
                    table,
                    0.25f,
                    orientToPath = false,
                    rotationOffsetDegrees = offset,
                )
            assertEquals(0f, unoriented.rotationDegrees)
        }
    }

    @Test
    fun `tangentDegrees returns zero for non finite distance or empty table`() {
        val table = curvedTable()
        for (distance in nonFinite) {
            assertEquals(0f, FollowPathEvaluator.tangentDegrees(table, distance))
        }
        val empty = PolygonEvaluator.toArcLengthTable(emptyList())
        assertEquals(0f, FollowPathEvaluator.tangentDegrees(empty, 0.5f))
    }

    @Test
    fun `packArcLengthLut produces all finite floats for closed and open curved polygons`() {
        val shapes =
            listOf(
                ParametricPolygons.ellipse("closed", segments = 12),
                openCurvedShape(),
            )
        for (shape in shapes) {
            val table = PolygonEvaluator.toArcLengthTable(PolygonEvaluator.flatten(shape))
            val lut = FollowPathEvaluator.packArcLengthLut(table, samples = 64)
            assertEquals(64 * 4, lut.size)
            assertTrue(
                lut.all { it.isFinite() },
                "non-finite LUT float for ${shape.polygonId}",
            )
        }
    }
}
