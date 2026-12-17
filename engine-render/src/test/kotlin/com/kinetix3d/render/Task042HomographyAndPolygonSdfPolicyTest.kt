package com.kinetix3d.render

import com.kinetix3d.model.PolygonShape
import com.kinetix3d.model.PolygonVertex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** TASK-042 WS-1: homography finite guards + polygon-SDF uniform policy. */
class Task042HomographyAndPolygonSdfPolicyTest {
    private val unitQuad = floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)

    @Test
    fun `homography rejects non finite corners`() {
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertNull(Homography.inverseFromUnitSquare(unitQuad.copyOf().also { it[3] = bad }))
        }
    }

    @Test
    fun `homography rejects overflow and never returns negative zero`() {
        val huge = Float.MAX_VALUE
        assertNull(Homography.inverseFromUnitSquare(floatArrayOf(0f, 0f, huge, 0f, huge, huge, 0f, huge)))
        val quads =
            listOf(
                unitQuad,
                floatArrayOf(0.1f, 0.1f, 0.9f, 0.1f, 0.9f, 0.9f, 0.1f, 0.9f),
                floatArrayOf(0.2f, 0.1f, 0.8f, 0.1f, 1f, 0.9f, 0f, 0.9f),
                floatArrayOf(0f, 0f, 0f, 1f, 1f, 1f, 1f, 0f),
            )
        for (quad in quads) {
            val matrix = assertNotNull(Homography.inverseFromUnitSquare(quad))
            matrix.forEach { value ->
                assertTrue(value.isFinite(), "non-finite matrix entry $value")
                if (value == 0f) assertEquals(0, value.toRawBits(), "negative zero leaked")
            }
        }
    }

    @Test
    fun `polygon sdf policy rejects empty dimensions`() {
        assertNull(PolygonSdfDrawPolicy.sanitize(0, 100, null, 0f, 1f, 0, 0.01f))
        assertNull(PolygonSdfDrawPolicy.sanitize(100, -1, null, 0f, 1f, 0, 0.01f))
        assertNotNull(PolygonSdfDrawPolicy.sanitize(1, 1, null, 0f, 1f, 0, 0.01f))
    }

    @Test
    fun `polygon sdf policy sanitizes non finite uniforms and zero tile scale`() {
        val params =
            assertNotNull(
                PolygonSdfDrawPolicy.sanitize(
                    width = 640,
                    height = 480,
                    featherOverride = Float.NaN,
                    shapeFeather = 0.02f,
                    opacity = Float.NaN,
                    mode = 7,
                    strokeWidth = Float.NaN,
                    tileOffsetX = Float.NaN,
                    tileOffsetY = Float.POSITIVE_INFINITY,
                    tileScaleX = 0f,
                    tileScaleY = Float.NaN,
                ),
            )
        assertEquals(0f, params.effectiveFeather)
        assertEquals(0f, params.opacity)
        assertEquals(2, params.mode)
        assertEquals(0.01f, params.strokeWidth)
        assertEquals(0f, params.tileOffsetX)
        assertEquals(0f, params.tileOffsetY)
        assertEquals(1f, params.tileScaleX)
        assertEquals(1f, params.tileScaleY)
    }

    @Test
    fun `polygon sdf policy clamps finite values and modes`() {
        val params =
            assertNotNull(
                PolygonSdfDrawPolicy.sanitize(
                    width = 320,
                    height = 240,
                    featherOverride = 0.5f,
                    shapeFeather = 0.02f,
                    opacity = 5f,
                    mode = -3,
                    strokeWidth = 0.0001f,
                    tileOffsetX = 12f,
                    tileOffsetY = -8f,
                    tileScaleX = -2f,
                    tileScaleY = 4f,
                ),
            )
        assertEquals(0.5f, params.effectiveFeather)
        assertEquals(1f, params.opacity)
        assertEquals(0, params.mode)
        assertEquals(0.001f, params.strokeWidth)
        assertEquals(12f, params.tileOffsetX)
        assertEquals(-8f, params.tileOffsetY)
        assertEquals(-2f, params.tileScaleX)
        assertEquals(4f, params.tileScaleY)
        assertEquals(1, PolygonSdfDrawPolicy.sanitize(10, 10, null, 0f, 1f, 1, 0.01f)?.mode)
        assertEquals(2, PolygonSdfDrawPolicy.sanitize(10, 10, null, 0f, 1f, 2, 0.01f)?.mode)
    }

    @Test
    fun `packSegmentsIntoScratch keeps every packed float finite`() {
        val kernel = PolygonSdfKernel()
        val shape =
            PolygonShape(
                polygonId = "hostile",
                vertices =
                    listOf(
                        PolygonVertex(0f, 0f, outX = Float.NaN, outY = Float.POSITIVE_INFINITY),
                        PolygonVertex(1f, 1f, inX = Float.NEGATIVE_INFINITY, inY = Float.NaN),
                        PolygonVertex(Float.NaN, 0.5f),
                        PolygonVertex(0.5f, 0.5f, outX = 0.1f, outY = 0.1f),
                        PolygonVertex(0.6f, 0.6f, inX = -0.1f, inY = -0.1f),
                    ),
            )
        val (segCount, segCount2) = kernel.packSegmentsIntoScratch(shape, shape, Float.NaN)
        assertTrue(segCount > 0)
        assertEquals(segCount, segCount2)
        for (i in 0 until PolygonSdfKernel.MAX_SEGMENTS * 2 * 4) {
            assertTrue(kernel.scratchFloatAt(i).isFinite(), "non-finite scratch at $i")
        }
        val featherBase = PolygonSdfKernel.MAX_SEGMENTS * 4
        for (i in 0 until segCount) {
            assertEquals(0f, kernel.scratchFloatAt(featherBase + i * 4), "unsanitized feather at $i")
        }
    }
}
