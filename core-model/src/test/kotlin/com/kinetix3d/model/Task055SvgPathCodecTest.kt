/*
 * Kinetix3D Studio - core-model
 * TASK-055 WS-1: pure-JVM tests for SvgPathCodec (JUnit5 + kotlin.test).
 */

package com.kinetix3d.model

import org.junit.jupiter.api.Test
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Task055SvgPathCodecTest {
    private fun parse(
        d: String,
        viewBox: SvgViewBox? = null,
    ): SvgPathParseResult = SvgPathCodec.parseSvgPath(d, viewBox = viewBox)

    private fun codes(result: SvgPathParseResult): List<SvgPathDiagnosticCode> = result.diagnostics.map { it.code }

    private fun vertex(
        result: SvgPathParseResult,
        shapeIndex: Int = 0,
        vertexIndex: Int = 0,
    ): PolygonVertex = result.shapes[shapeIndex].vertices[vertexIndex]

    @Test
    fun `empty and whitespace-only input is fatal`() {
        listOf("", "   ", " \t\r\n\u000C ").forEach { input ->
            val result = parse(input)
            assertTrue(result.diagnostics.first().isFatal())
            assertEquals(SvgPathDiagnosticCode.EMPTY_INPUT, codes(result).first())
            assertFalse(result.isValid)
        }
    }

    @Test
    fun `oversized UTF-8 input is rejected without allocation`() {
        val ascii = "M 0 0" + "x".repeat(SvgPathCodec.MAX_INPUT_BYTES)
        assertEquals(SvgPathDiagnosticCode.INPUT_TOO_LARGE, codes(parse(ascii)).first())
        val multibyte = "M 0 0" + "é".repeat(SvgPathCodec.MAX_INPUT_BYTES / 2 + 1)
        assertTrue(multibyte.length < SvgPathCodec.MAX_INPUT_BYTES)
        assertEquals(SvgPathDiagnosticCode.INPUT_TOO_LARGE, codes(parse(multibyte)).first())
    }

    @Test
    fun `invalid viewBox is fatal`() {
        listOf(
            SvgViewBox(0f, 0f, 0f, 10f),
            SvgViewBox(0f, 0f, 10f, -1f),
            SvgViewBox(Float.NaN, 0f, 10f, 10f),
            SvgViewBox(0f, 0f, Float.POSITIVE_INFINITY, 10f),
        ).forEach { box ->
            val result = parse("M 0 0 L 1 1", box)
            assertEquals(SvgPathDiagnosticCode.INVALID_VIEWBOX, codes(result).first())
            assertFalse(result.isValid)
        }
    }

    @Test
    fun `missing initial moveto is fatal`() {
        assertEquals(SvgPathDiagnosticCode.MISSING_INITIAL_MOVETO, codes(parse("L 10 10")).first())
        assertEquals(SvgPathDiagnosticCode.MISSING_INITIAL_MOVETO, codes(parse("5 5 L 10 10")).first())
    }

    @Test
    fun `unknown command is fatal`() {
        val result = parse("M 0 0 X 10 10")
        assertEquals(SvgPathDiagnosticCode.UNKNOWN_COMMAND, codes(result).first())
        assertFalse(result.isValid)
    }

    @Test
    fun `malformed numbers are fatal`() {
        listOf("M - 0", "M 1e 2", "M . 0", "M 1e+ 2", "M 1e999 0").forEach { input ->
            assertEquals(SvgPathDiagnosticCode.MALFORMED_NUMBER, codes(parse(input)).first(), input)
        }
    }

    @Test
    fun `malformed arc flags are fatal`() {
        assertEquals(
            SvgPathDiagnosticCode.MALFORMED_ARC_FLAG,
            codes(parse("M 0 0 A 10 10 0 2 0 20 0")).first(),
        )
    }

    @Test
    fun `missing parameters are fatal`() {
        listOf("M 0 0 L 10", "M 0 0 C 1 2 3 4 5", "M 0 0 A 10 10 0 0", "M 0 0 Q 1 2 3").forEach { input ->
            assertEquals(SvgPathDiagnosticCode.MISSING_PARAMETER, codes(parse(input)).first(), input)
        }
    }

    @Test
    fun `command limit triggers fatal diagnostic`() {
        val d = "M 0 0" + " Z".repeat(SvgPathCodec.MAX_COMMANDS)
        val result = parse(d)
        assertTrue(codes(result).contains(SvgPathDiagnosticCode.COMMAND_LIMIT_EXCEEDED), "${codes(result).take(3)}")
        assertTrue(result.diagnostics.any { it.isFatal() })
    }

    @Test
    fun `subpath limit triggers fatal diagnostic`() {
        val d = "M 0 0 L 1 1".repeat(SvgPathCodec.MAX_SUBPATHS + 2)
        assertEquals(SvgPathDiagnosticCode.SUBPATH_LIMIT_EXCEEDED, codes(parse(d)).first())
    }

    @Test
    fun `vertex limit triggers fatal diagnostic`() {
        val d = "M 0 0" + " L 1 1".repeat(SvgPathCodec.MAX_VERTICES_PER_SUBPATH)
        assertEquals(SvgPathDiagnosticCode.VERTEX_LIMIT_EXCEEDED, codes(parse(d)).first())
    }

    @Test
    fun `implicit repeated lineto builds triangles and polylines`() {
        val triangle = parse("M 0 0 10 0 10 10 Z")
        assertTrue(triangle.isValid)
        assertEquals(1, triangle.shapes.size)
        assertEquals(3, triangle.shapes[0].vertices.size)
        assertTrue(triangle.shapes[0].closed)
        assertEquals(10f, vertex(triangle, 0, 1).x)
        val polyline = parse("M 0 0 10 0 10 10")
        assertEquals(3, polyline.shapes[0].vertices.size)
        assertFalse(polyline.shapes[0].closed)
    }

    @Test
    fun `horizontal and vertical commands work absolute and relative`() {
        val result = parse("M 5 5 H 10 V 15 h 5 v 5")
        val points = result.shapes[0].vertices.map { it.x to it.y }
        assertEquals(listOf(5f to 5f, 10f to 5f, 10f to 15f, 15f to 15f, 15f to 20f), points)
    }

    @Test
    fun `scientific notation and compact chained numbers parse`() {
        val result = parse("M 1.5e-2 -2.5E+1 L 10-20.5-5 3")
        assertTrue(result.isValid, "${result.diagnostics}")
        val points = result.shapes[0].vertices.map { it.x to it.y }
        assertEquals(3, points.size)
        assertTrue(abs(points[0].first - 0.015f) < 1e-5f)
        assertTrue(abs(points[0].second + 25f) < 1e-5f)
        assertTrue(abs(points[1].first - 10f) < 1e-5f)
        assertTrue(abs(points[1].second + 20.5f) < 1e-5f)
        assertTrue(abs(points[2].first + 5f) < 1e-5f)
        assertTrue(abs(points[2].second - 3f) < 1e-5f)
    }

    @Test
    fun `cubic converts absolute control points into relative handles`() {
        val result = parse("M 0 0 C 1 2 3 4 5 6")
        val start = vertex(result, 0, 0)
        val end = vertex(result, 0, 1)
        assertEquals(1f, start.outX)
        assertEquals(2f, start.outY)
        assertEquals(-2f, end.inX)
        assertEquals(-2f, end.inY)
        assertEquals(5f, end.x)
        assertEquals(6f, end.y)
    }

    @Test
    fun `smooth cubic reflects previous cubic c2 and collapses after a line`() {
        val reflected = parse("M 0 0 C 1 2 3 4 5 6 S 7 8 9 10")
        val v2 = vertex(reflected, 0, 2)
        assertEquals(-2f, v2.inX)
        assertEquals(-2f, v2.inY)
        val collapsed = parse("M 0 0 C 1 2 3 4 5 6 L 8 8 S 9 9 10 10")
        val last = collapsed.shapes[0].vertices.last()
        assertTrue(last.inX.isFinite())
        assertEquals(-1f, last.inX)
    }

    @Test
    fun `quadratic to cubic conversion is exact`() {
        val result = parse("M 0 0 Q 3 6 6 0")
        val start = vertex(result, 0, 0)
        val end = vertex(result, 0, 1)
        assertEquals(2f, start.outX, 1e-5f)
        assertEquals(4f, start.outY, 1e-5f)
        assertEquals(-2f, end.inX, 1e-5f)
        assertEquals(4f, end.inY, 1e-5f)
    }

    @Test
    fun `smooth quadratic chain reflects the previous q control`() {
        val result = parse("M 0 0 Q 3 6 6 0 T 12 0")
        val mid = vertex(result, 0, 1)
        val end = vertex(result, 0, 2)
        assertEquals(-2f, mid.inX, 1e-5f)
        assertEquals(4f, mid.inY, 1e-5f)
        assertEquals(2f, mid.outX, 1e-5f)
        assertEquals(-4f, mid.outY, 1e-5f)
        assertEquals(-2f, end.inX, 1e-5f)
        assertEquals(-4f, end.inY, 1e-5f)
    }

    @Test
    fun `compact arc flags parse as separate bits`() {
        val result = parse("M 0 0 a25,25 0 0150,0")
        assertTrue(result.isValid, "${result.diagnostics}")
        assertFalse(codes(result).contains(SvgPathDiagnosticCode.MALFORMED_ARC_FLAG))
        val last = result.shapes[0].vertices.last()
        assertTrue(abs(last.x - 50f) < 1e-3f, "endpoint ${last.x}")
        assertTrue(abs(last.y) < 1e-3f, "endpoint ${last.y}")
        assertTrue(result.shapes[0].vertices.size in 2..5)
    }

    @Test
    fun `semicircle splits into two cubics and the midpoint lies on the circle`() {
        val result = parse("M 1 0 A 1 1 0 0 1 -1 0")
        assertTrue(result.isValid, "${result.diagnostics}")
        val verts = result.shapes[0].vertices
        assertEquals(3, verts.size)
        val p0 = verts[0]
        val p3 = verts[1]
        val c1x = p0.x + p0.outX
        val c1y = p0.y + p0.outY
        val c2x = p3.x + p3.inX
        val c2y = p3.y + p3.inY
        val mx = (p0.x + 3 * c1x + 3 * c2x + p3.x) / 8f
        val my = (p0.y + 3 * c1y + 3 * c2y + p3.y) / 8f
        assertTrue(abs(hypot(mx, my) - 1f) < 1e-3f, "radius ${hypot(mx, my)}")
        assertTrue(abs(verts.last().x + 1f) < 1e-3f)
        assertEquals(3, verts.size)
    }

    @Test
    fun `large arc sweep splits into at most four cubics`() {
        val result = parse("M 1 0 A 1 1 0 1 1 -0.99 0.1")
        assertTrue(result.isValid, "${result.diagnostics}")
        val verts = result.shapes[0].vertices
        assertTrue(verts.size in 2..5, "segments ${verts.size - 1}")
        assertTrue(verts.drop(1).all { it.x.isFinite() && it.y.isFinite() })
    }

    @Test
    fun `zero radii arc degrades to a line with a warning`() {
        val result = parse("M 0 0 A 0 5 0 0 1 10 0")
        assertTrue(codes(result).contains(SvgPathDiagnosticCode.ARC_DEGENERATED_TO_LINE))
        val verts = result.shapes[0].vertices
        assertEquals(2, verts.size)
        assertEquals(10f, verts[1].x)
        assertEquals(0f, verts[0].outX)
    }

    @Test
    fun `undersized radii are scaled with a warning`() {
        val result = parse("M 0 0 A 1 1 0 0 1 10 0")
        assertTrue(codes(result).contains(SvgPathDiagnosticCode.ARC_RADII_SCALED))
        val last = result.shapes[0].vertices.last()
        assertTrue(abs(last.x - 10f) < 1e-3f)
        assertTrue(abs(last.y) < 1e-3f)
    }

    @Test
    fun `closing segment coinciding with start folds the handle`() {
        val result = parse("M 0 0 L 5 0 C 4 8 1 4 0 0 Z")
        assertTrue(codes(result).contains(SvgPathDiagnosticCode.CLOSING_SEGMENT_REUSED_START))
        val shape = result.shapes[0]
        assertTrue(shape.closed)
        assertEquals(2, shape.vertices.size)
        assertEquals(1f, shape.vertices[0].inX)
        assertEquals(4f, shape.vertices[0].inY)
    }

    @Test
    fun `multi subpath input returns independent shapes and skips empty subpaths`() {
        val multi = parse("M 0 0 L 1 0 L 1 1 Z M 2 2 L 3 2 L 3 3 Z")
        assertEquals(2, multi.shapes.size)
        assertTrue(multi.shapes.all { it.closed })
        assertTrue(multi.shapes[0].polygonId != multi.shapes[1].polygonId)
        val empty = parse("M 0 0 M 1 1 L 2 2")
        assertEquals(1, empty.shapes.size)
        assertEquals(2, empty.shapes[0].vertices.size)
        assertTrue(codes(empty).contains(SvgPathDiagnosticCode.EMPTY_SUBPATH_SKIPPED))
    }

    @Test
    fun `viewBox normalizes vertices and handles into unit space`() {
        val box = SvgViewBox(0f, 0f, 100f, 200f)
        val result = parse("M 10 20 C 30 60 70 140 90 180", box)
        val start = vertex(result, 0, 0)
        val end = vertex(result, 0, 1)
        assertEquals(0.1f, start.x, 1e-5f)
        assertEquals(0.1f, start.y, 1e-5f)
        assertEquals(0.2f, start.outX, 1e-5f)
        assertEquals(0.2f, start.outY, 1e-5f)
        assertEquals(0.9f, end.x, 1e-5f)
        assertEquals(0.9f, end.y, 1e-5f)
        assertEquals(-0.2f, end.inX, 1e-5f)
        assertEquals(-0.2f, end.inY, 1e-5f)
        assertEquals("M 10 20 C 30 60 70 140 90 180", SvgPathCodec.exportSvgPath(result.shapes[0], box))
    }

    @Test
    fun `export round-trips geometry through parse`() {
        val source = parse("M 0 0 L 10 0 C 12 2 14 4 16 6 Z")
        val exported = SvgPathCodec.exportSvgPath(source.shapes[0])
        assertTrue(exported.startsWith("M 0 0 L 10 0 C"), exported)
        assertTrue(exported.endsWith("Z"), exported)
        val reparsed = parse(exported)
        assertTrue(reparsed.isValid, "${reparsed.diagnostics}")
        assertEquals(source.shapes[0].vertices.size, reparsed.shapes[0].vertices.size)
        assertTrue(reparsed.shapes[0].closed)
    }

    @Test
    fun `export is locale independent`() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.FRANCE)
            val shape =
                PolygonShape(
                    polygonId = "p",
                    vertices = listOf(PolygonVertex(0.5f, 1.25f), PolygonVertex(2f, 3f)),
                    closed = false,
                )
            val out = SvgPathCodec.exportSvgPath(shape)
            assertEquals("M 0.5 1.25 L 2 3", out)
            assertTrue(!out.contains(','))
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun `export sanitizes non-finite coordinates`() {
        val shape =
            PolygonShape(
                polygonId = "p",
                vertices =
                    listOf(
                        PolygonVertex(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN),
                        PolygonVertex(1f, 1f, Float.NaN, Float.NaN),
                    ),
            )
        val out = SvgPathCodec.exportSvgPath(shape)
        assertTrue(out.isNotBlank())
        assertFalse(out.contains("NaN"))
        assertFalse(out.contains("Infinity"))
    }

    @Test
    fun `exportSvgPaths joins non-empty shapes with a space`() {
        val a = PolygonShape("a", vertices = listOf(PolygonVertex(0f, 0f), PolygonVertex(1f, 0f)), closed = false)
        val b = PolygonShape("b", vertices = listOf(PolygonVertex(2f, 2f), PolygonVertex(3f, 3f)), closed = false)
        val empty = PolygonShape("c")
        val joined = SvgPathCodec.exportSvgPaths(listOf(a, empty, b))
        assertEquals("M 0 0 L 1 0 M 2 2 L 3 3", joined)
        assertEquals("", SvgPathCodec.exportSvgPath(empty))
    }

    @Test
    fun `open subpath is emitted as an open shape`() {
        val result = parse("M 0 0 L 5 0 L 5 5")
        assertEquals(1, result.shapes.size)
        assertFalse(result.shapes[0].closed)
        assertEquals(3, result.shapes[0].vertices.size)
    }

    @Test
    fun `relative moveto and lineto track the current point`() {
        val result = parse("m 10 10 l 5 0 5 5 l -5 0")
        val points = result.shapes[0].vertices.map { it.x to it.y }
        assertEquals(listOf(10f to 10f, 15f to 10f, 20f to 15f, 15f to 15f), points)
    }
}
