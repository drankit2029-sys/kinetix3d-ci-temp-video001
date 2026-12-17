package com.kinetix3d.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TASK-044 WS-1: parametric polygon builders never emit NaN/Inf geometry. */
class Task044PolygonShapeFiniteTest {
    private fun assertVerticesFinite(shape: PolygonShape) {
        shape.vertices.forEach { v ->
            assertTrue(v.x.isFinite() && v.y.isFinite(), "non-finite vertex $v")
            assertTrue(
                v.inX.isFinite() && v.inY.isFinite() && v.outX.isFinite() && v.outY.isFinite(),
                "non-finite handle $v",
            )
            assertTrue(v.cornerRadius.isFinite(), "non-finite radius $v")
        }
    }

    @Test
    fun `regular polygon and star sanitize non finite centers and negative radii`() {
        assertVerticesFinite(
            ParametricPolygons.regularPolygon(
                "p",
                centerX = Float.NaN,
                centerY = Float.POSITIVE_INFINITY,
                radius = Float.NaN,
            ),
        )
        assertVerticesFinite(ParametricPolygons.regularPolygon("p", radius = -1f))
        assertVerticesFinite(
            ParametricPolygons.star(
                "s",
                centerX = Float.NEGATIVE_INFINITY,
                outerRadius = Float.NaN,
                innerRadius = -2f,
            ),
        )
        assertVerticesFinite(
            ParametricPolygons.star("s", outerRadius = -1f, innerRadius = Float.POSITIVE_INFINITY),
        )
    }

    @Test
    fun `rounded rect normalizes swapped bounds clamps radius and survives nan`() {
        val swapped =
            ParametricPolygons.roundedRect(
                "r",
                left = 0.8f,
                top = 0.9f,
                right = 0.2f,
                bottom = 0.1f,
                cornerRadius = 10f,
            )
        assertVerticesFinite(swapped)
        val maxRadius = swapped.vertices.maxOf { it.cornerRadius }
        assertTrue(maxRadius <= 0.3f + 1e-6f, "corner radius not clamped: $maxRadius")
        assertTrue(swapped.vertices.all { it.x in 0.2f..0.8f && it.y in 0.1f..0.9f })
        val nan =
            ParametricPolygons.roundedRect(
                "r",
                left = Float.NaN,
                top = Float.NaN,
                right = Float.NaN,
                bottom = Float.NaN,
                cornerRadius = Float.NaN,
            )
        assertVerticesFinite(nan)
        assertEquals(8, nan.vertices.size)
    }

    @Test
    fun `ellipse sanitizes non finite and negative radii including bezier handles`() {
        assertVerticesFinite(
            ParametricPolygons.ellipse(
                "e",
                centerX = Float.NaN,
                centerY = Float.NaN,
                radiusX = Float.NaN,
                radiusY = Float.NEGATIVE_INFINITY,
            ),
        )
        val flat = ParametricPolygons.ellipse("e", radiusX = -1f, radiusY = -2f)
        assertVerticesFinite(flat)
        assertTrue(flat.vertices.all { it.x == 0.5f && it.y == 0.5f })
    }
}
