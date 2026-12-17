package com.kinetix3d.evaluator

import com.kinetix3d.model.PolygonShape
import com.kinetix3d.model.PolygonVertex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TASK-043 WS-1 (B002-05): maxPoints/tolerance bounds in adaptive flattening. */
class Task043PolygonEvaluatorBoundsTest {
    private fun shape(): PolygonShape =
        PolygonShape(
            polygonId = "p1",
            vertices =
                listOf(
                    PolygonVertex(0f, 0f, outX = 10f),
                    PolygonVertex(100f, 0f, inX = -10f),
                    PolygonVertex(100f, 100f),
                    PolygonVertex(0f, 100f),
                ),
            closed = true,
        )

    @Test
    fun `non positive max points returns empty without throwing`() {
        assertEquals(emptyList(), PolygonEvaluator.flatten(shape(), maxPoints = -1))
        assertEquals(emptyList(), PolygonEvaluator.flatten(shape(), maxPoints = 0))
    }

    @Test
    fun `max points one returns the first vertex`() {
        assertEquals(listOf(PolygonPoint(0f, 0f)), PolygonEvaluator.flatten(shape(), maxPoints = 1))
    }

    @Test
    fun `non finite and negative tolerance fall back to the default`() {
        val baseline = PolygonEvaluator.flatten(shape(), maxPoints = 256, tolerance = 0.002f)
        assertEquals(baseline, PolygonEvaluator.flatten(shape(), maxPoints = 256, tolerance = Float.NaN))
        assertEquals(baseline, PolygonEvaluator.flatten(shape(), maxPoints = 256, tolerance = -1f))
        assertEquals(baseline, PolygonEvaluator.flatten(shape(), maxPoints = 256, tolerance = Float.POSITIVE_INFINITY))
    }

    @Test
    fun `normal max points cap is respected`() {
        val capped = PolygonEvaluator.flatten(shape(), maxPoints = 16)
        assertTrue(capped.isNotEmpty())
        assertTrue(capped.size <= 16, "expected <= 16 points, got ${capped.size}")
        assertTrue(PolygonEvaluator.flatten(shape(), maxPoints = 3).size <= 3)
    }
}
