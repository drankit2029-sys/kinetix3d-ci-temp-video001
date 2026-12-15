package com.kinetix3d.render

import com.kinetix3d.model.PolygonShape
import com.kinetix3d.model.PolygonVertex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PolygonSdfKernelZeroAllocTest {
    private val featherBase = PolygonSdfKernel.MAX_SEGMENTS * 4

    private fun triangle(): PolygonShape =
        PolygonShape(
            polygonId = "triangle",
            vertices =
                listOf(
                    PolygonVertex(0f, 0f),
                    PolygonVertex(1f, 0f),
                    PolygonVertex(1f, 1f),
                ),
            closed = true,
        )

    private fun hexagon(): PolygonShape =
        PolygonShape(
            polygonId = "hexagon",
            vertices =
                (0 until 6).map { i ->
                    val angle = (Math.PI * 2.0 * i / 6.0).toFloat()
                    PolygonVertex(0.5f + 0.25f * kotlin.math.cos(angle), 0.5f + 0.25f * kotlin.math.sin(angle))
                },
            closed = true,
        )

    @Test
    fun `packSegmentsIntoScratch reuses the same float buffer across frames`() {
        val kernel = PolygonSdfKernel()
        val shape = triangle()
        val identity = kernel.scratchBufferIdentityHash()
        repeat(20) {
            kernel.packSegmentsIntoScratch(shape, null, 0.01f)
            assertEquals(identity, kernel.scratchBufferIdentityHash(), "scratch buffer was reallocated on frame $it")
        }
    }

    @Test
    fun `packSegmentsIntoScratch zeroes stale tail when segment count shrinks`() {
        val kernel = PolygonSdfKernel()
        val (six, six2) = kernel.packSegmentsIntoScratch(hexagon(), null, 0.01f)
        assertEquals(6, six)
        assertEquals(0, six2)
        val (three, three2) = kernel.packSegmentsIntoScratch(triangle(), null, 0.01f)
        assertEquals(3, three)
        assertEquals(0, three2)
        for (i in 3 until 6) {
            for (component in 0 until 4) {
                assertEquals(0f, kernel.scratchFloatAt(i * 4 + component), "stale segment $i component $component")
                assertEquals(
                    0f,
                    kernel.scratchFloatAt(featherBase + i * 4 + component),
                    "stale feather $i component $component",
                )
            }
        }
    }

    @Test
    fun `packSegmentsIntoScratch packs primary and secondary csg polygons within max segments`() {
        val kernel = PolygonSdfKernel()
        val secondary =
            PolygonShape(
                polygonId = "secondary",
                vertices = listOf(PolygonVertex(0.25f, 0.25f), PolygonVertex(0.75f, 0.25f)),
                closed = false,
            )
        val (count, count2) = kernel.packSegmentsIntoScratch(triangle(), secondary, 0.02f)
        assertEquals(3, count)
        assertEquals(1, count2)
        // Primary segment 0: (0,0) -> (1,0).
        assertEquals(0f, kernel.scratchFloatAt(0))
        assertEquals(0f, kernel.scratchFloatAt(1))
        assertEquals(1f, kernel.scratchFloatAt(2))
        assertEquals(0f, kernel.scratchFloatAt(3))
        // Secondary segment lands right after the primary block: (0.25,0.25) -> (0.75,0.25).
        assertEquals(0.25f, kernel.scratchFloatAt(3 * 4 + 0))
        assertEquals(0.25f, kernel.scratchFloatAt(3 * 4 + 1))
        assertEquals(0.75f, kernel.scratchFloatAt(3 * 4 + 2))
        assertEquals(0.25f, kernel.scratchFloatAt(3 * 4 + 3))
        // Feathers mirror the same layout.
        assertEquals(0.02f, kernel.scratchFloatAt(featherBase + 0))
        assertEquals(0.02f, kernel.scratchFloatAt(featherBase + 1))
        assertEquals(0.02f, kernel.scratchFloatAt(featherBase + 3 * 4))
        assertEquals(0.02f, kernel.scratchFloatAt(featherBase + 3 * 4 + 1))

        val oversized =
            PolygonShape(
                polygonId = "oversized",
                vertices = (0 until 600).map { PolygonVertex(it / 600f, (it % 2).toFloat()) },
                closed = true,
            )
        val (capped, capped2) = kernel.packSegmentsIntoScratch(oversized, secondary, 0f)
        assertEquals(PolygonSdfKernel.MAX_SEGMENTS, capped)
        assertEquals(0, capped2)
        assertTrue(capped + capped2 <= PolygonSdfKernel.MAX_SEGMENTS)
    }

    @Test
    fun `packSegmentsIntoScratch handles fewer than two vertices cleanly`() {
        val kernel = PolygonSdfKernel()
        kernel.packSegmentsIntoScratch(hexagon(), null, 0.01f)
        val single = PolygonShape(polygonId = "single", vertices = listOf(PolygonVertex(0.5f, 0.5f)))
        val (count, count2) = kernel.packSegmentsIntoScratch(single, single, 0.01f)
        assertEquals(0, count)
        assertEquals(0, count2)
        for (i in 0 until PolygonSdfKernel.MAX_SEGMENTS * 2 * 4) {
            assertEquals(0f, kernel.scratchFloatAt(i), "scratch float $i not zeroed")
        }
    }
}
