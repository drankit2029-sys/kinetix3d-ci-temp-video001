package com.kinetix3d.render

import com.kinetix3d.model.ParametricPolygons
import com.kinetix3d.model.PolygonShape
import com.kinetix3d.model.PolygonVertex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class CurveDeformParityTest {
    private fun shapeOf(
        vararg vertices: PolygonVertex,
        id: String = "poly",
        closed: Boolean = true,
    ) = PolygonShape(polygonId = id, vertices = vertices.toList(), closed = closed)

    private fun version(shape: PolygonShape) = CurveDeformKernel.computePolygonVersion(shape)

    @Test
    fun `computePolygonVersion is stable for identical shapes`() {
        val a = ParametricPolygons.ellipse("ellipse-a")
        val b = ParametricPolygons.ellipse("ellipse-a")
        assertEquals(version(a), version(b))
        assertEquals(version(a), version(a.copy()))
    }

    @Test
    fun `dragging one vertex position invalidates hash with unchanged vertex count`() {
        val base = shapeOf(PolygonVertex(0.1f, 0.2f), PolygonVertex(0.5f, 0.6f))
        val draggedX = base.copy(vertices = listOf(PolygonVertex(0.15f, 0.2f), PolygonVertex(0.5f, 0.6f)))
        val draggedY = base.copy(vertices = listOf(PolygonVertex(0.1f, 0.25f), PolygonVertex(0.5f, 0.6f)))
        assertEquals(base.vertices.size, draggedX.vertices.size)
        assertNotEquals(version(base), version(draggedX))
        assertNotEquals(version(base), version(draggedY))
    }

    @Test
    fun `bezier handle and corner radius edits each invalidate hash`() {
        val base = shapeOf(PolygonVertex(0.3f, 0.4f))
        val inHandle = base.copy(vertices = listOf(PolygonVertex(0.3f, 0.4f, inX = 0.01f)))
        val inHandleY = base.copy(vertices = listOf(PolygonVertex(0.3f, 0.4f, inY = 0.01f)))
        val outHandle = base.copy(vertices = listOf(PolygonVertex(0.3f, 0.4f, outX = 0.02f)))
        val outHandleY = base.copy(vertices = listOf(PolygonVertex(0.3f, 0.4f, outY = 0.02f)))
        val radius = base.copy(vertices = listOf(PolygonVertex(0.3f, 0.4f, cornerRadius = 0.03f)))
        val versions =
            listOf(inHandle, inHandleY, outHandle, outHandleY, radius).map { version(it) }
        assertEquals(versions.size, versions.toSet().size)
        assertFalse(versions.contains(version(base)))
    }

    @Test
    fun `closed toggle and polygon id change each invalidate hash`() {
        val base = shapeOf(PolygonVertex(0.2f, 0.2f))
        assertNotEquals(version(base), version(base.copy(closed = false)))
        assertNotEquals(version(base), version(base.copy(polygonId = "other")))
    }

    @Test
    fun `negative zero canonicalizes and hash never equals Long MIN_VALUE`() {
        val positive = shapeOf(PolygonVertex(0f, 0f, inX = 0f, inY = 0f, outX = 0f, outY = 0f, cornerRadius = 0f))
        val negativeZeroVertex =
            PolygonVertex(-0f, -0f, inX = -0f, inY = -0f, outX = -0f, outY = -0f, cornerRadius = -0f)
        val negative = shapeOf(negativeZeroVertex)
        assertEquals(version(positive), version(negative))
        val shapes =
            listOf(
                positive,
                negative,
                ParametricPolygons.ellipse("e"),
                ParametricPolygons.star("s"),
                ParametricPolygons.roundedRect("r"),
                shapeOf(PolygonVertex(Float.NaN, Float.POSITIVE_INFINITY), closed = false),
            )
        shapes.forEach { assertNotEquals(Long.MIN_VALUE, version(it)) }
    }

    @Test
    fun `tile projection is identity full-frame and continuous across 2x2 and 4x4 seams`() {
        assertEquals(Pair(0.4f * 2f - 1f, 0.6f * 2f - 1f), CurveDeformKernel.projectToTileClip(0.4f, 0.6f))
        assertEquals(Pair(0.4f, 0.6f), CurveDeformKernel.mapCompUvToTileUv(0.4f, 0.6f))

        // 2x2 tiles: the same composition-space seam maps to +1 on the left tile and -1 on the right.
        val leftEdge2x2 = CurveDeformKernel.projectToTileClip(0.5f, 0.25f, 0f, 0f, 0.5f, 0.5f)
        val rightEdge2x2 = CurveDeformKernel.projectToTileClip(0.5f, 0.25f, 0.5f, 0f, 0.5f, 0.5f)
        assertEquals(1f, leftEdge2x2.first, 1e-6f)
        assertEquals(-1f, rightEdge2x2.first, 1e-6f)
        assertEquals(leftEdge2x2.second, rightEdge2x2.second, 1e-6f)

        // 4x4 tiles.
        val leftEdge4x4 = CurveDeformKernel.projectToTileClip(0.25f, 0.5f, 0f, 0f, 0.25f, 0.25f)
        val rightEdge4x4 = CurveDeformKernel.projectToTileClip(0.25f, 0.5f, 0.25f, 0f, 0.25f, 0.25f)
        assertEquals(1f, leftEdge4x4.first, 1e-6f)
        assertEquals(-1f, rightEdge4x4.first, 1e-6f)

        // UV mapping matches the same seam behaviour.
        assertEquals(1f, CurveDeformKernel.mapCompUvToTileUv(0.5f, 0.25f, 0f, 0f, 0.5f, 0.5f).first, 1e-6f)
        assertEquals(0f, CurveDeformKernel.mapCompUvToTileUv(0.5f, 0.25f, 0.5f, 0f, 0.5f, 0.5f).first, 1e-6f)
    }

    @Test
    fun `CURVE_DEFORM_VERT declares tile uniforms and preserves portability contracts`() {
        val shader = Phase4Shaders.CURVE_DEFORM_VERT
        assertTrue(shader.contains("uniform vec2 uTileOffset;"))
        assertTrue(shader.contains("uniform vec2 uTileScale;"))
        assertTrue(shader.contains("precision highp float;"))
        assertTrue(shader.contains("precision highp sampler2D;"))
        assertTrue(shader.contains("vec4 tangent ="))
        assertFalse(shader.contains("vec4 tan ="))
        assertTrue(shader.contains("vUv = (aUv - uTileOffset) / safeScale;"))
    }

    @Test
    fun `CURVE_DEFORM_FRAG masks out-of-bounds uv to transparent black`() {
        val shader = Phase4Shaders.CURVE_DEFORM_FRAG
        assertTrue(shader.contains("vUv.x < 0.0 || vUv.x > 1.0 || vUv.y < 0.0 || vUv.y > 1.0"))
        assertTrue(shader.contains("outColor = vec4(0.0);"))
        assertFalse(shader.contains("clamp(vUv"))
    }
}
