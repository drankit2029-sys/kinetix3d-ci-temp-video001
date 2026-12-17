package com.kinetix3d.evaluator

import com.kinetix3d.model.PolygonShape
import com.kinetix3d.model.PolygonVertex
import kotlin.math.abs
import kotlin.math.hypot

data class PolygonPoint(
    val x: Float,
    val y: Float,
)

data class ArcLengthTable(
    val points: List<PolygonPoint>,
    val cumulative: FloatArray,
    val totalLength: Float,
)

object PolygonEvaluator {
    private const val MAX_SUBDIVIDE_DEPTH = 10

    /** Adaptive de Casteljau flattening; bounded to <= [maxPoints] vertices. */
    fun flatten(
        shape: PolygonShape,
        maxPoints: Int = 256,
        tolerance: Float = 0.002f,
    ): List<PolygonPoint> {
        if (maxPoints <= 0) return emptyList()
        val verts = shape.vertices
        if (verts.isEmpty()) return emptyList()
        if (maxPoints == 1) return listOf(PolygonPoint(verts[0].x, verts[0].y))
        if (verts.size == 1) return listOf(PolygonPoint(verts[0].x, verts[0].y))
        val safeTol = if (tolerance.isFinite() && tolerance >= 0f) tolerance else 0.002f
        val initialCap = minOf(maxPoints.toLong(), verts.size.toLong() * 4L).toInt()
        val out = ArrayList<PolygonPoint>(initialCap)
        val count = verts.size
        val last = if (shape.closed) count else count - 1
        for (i in 0 until last) {
            if (out.size >= maxPoints) break
            val a = verts[i]
            val b = verts[(i + 1) % count]
            if (out.isEmpty()) out += PolygonPoint(a.x, a.y)
            val p0 = PolygonPoint(a.x, a.y)
            val p1 = PolygonPoint(a.x + a.outX, a.y + a.outY)
            val p2 = PolygonPoint(b.x + b.inX, b.y + b.inY)
            val p3 = PolygonPoint(b.x, b.y)
            val flat = isFlat(p0, p1, p2, p3, safeTol)
            if (flat || out.size >= maxPoints - 1) {
                out += p3
            } else {
                subdivide(p0, p1, p2, p3, safeTol, out, maxPoints)
                if (out.isEmpty() || out.last() != p3) out += p3
            }
        }
        if (out.size > maxPoints) return out.take(maxPoints)
        return out
    }

    fun toArcLengthTable(points: List<PolygonPoint>): ArcLengthTable {
        if (points.isEmpty()) return ArcLengthTable(emptyList(), FloatArray(0), 0f)
        val cum = FloatArray(points.size)
        var total = 0f
        for (i in 1 until points.size) {
            total += hypot(points[i].x - points[i - 1].x, points[i].y - points[i - 1].y)
            cum[i] = total
        }
        return ArcLengthTable(points, cum, total)
    }

    fun sampleAtArcLength(
        table: ArcLengthTable,
        distance: Float,
    ): PolygonPoint {
        val pts = table.points
        if (pts.isEmpty()) return PolygonPoint(0f, 0f)
        if (pts.size == 1 || table.totalLength <= 0f) return pts.first()
        val d = if (distance.isFinite()) distance.coerceIn(0f, table.totalLength) else 0f
        var lo = 0
        var hi = table.cumulative.lastIndex
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (table.cumulative[mid] < d) lo = mid + 1 else hi = mid
        }
        val i = lo.coerceIn(1, pts.lastIndex)
        val d0 = table.cumulative[i - 1]
        val d1 = table.cumulative[i]
        val t = if (d1 - d0 <= 1e-6f) 0f else ((d - d0) / (d1 - d0)).coerceIn(0f, 1f)
        val a = pts[i - 1]
        val b = pts[i]
        return PolygonPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
    }

    private fun isFlat(
        p0: PolygonPoint,
        p1: PolygonPoint,
        p2: PolygonPoint,
        p3: PolygonPoint,
        tol: Float,
    ): Boolean {
        val ux = p3.x - p0.x
        val uy = p3.y - p0.y
        val d1 = abs((p1.x - p3.x) * uy - (p1.y - p3.y) * ux)
        val d2 = abs((p2.x - p3.x) * uy - (p2.y - p3.y) * ux)
        return (d1 + d2) <= tol * (abs(ux) + abs(uy) + 1e-6f)
    }

    private fun subdivide(
        p0: PolygonPoint,
        p1: PolygonPoint,
        p2: PolygonPoint,
        p3: PolygonPoint,
        tol: Float,
        out: MutableList<PolygonPoint>,
        maxPoints: Int,
        depth: Int = 0,
    ) {
        if (out.size >= maxPoints) return
        // de Casteljau split at t=0.5
        val p01 = mid(p0, p1)
        val p12 = mid(p1, p2)
        val p23 = mid(p2, p3)
        val p012 = mid(p01, p12)
        val p123 = mid(p12, p23)
        val p0123 = mid(p012, p123)
        val leftFlat = isFlat(p0, p01, p012, p0123, tol)
        val rightFlat = isFlat(p0123, p123, p23, p3, tol)
        if ((leftFlat && rightFlat) || depth >= MAX_SUBDIVIDE_DEPTH || out.size >= maxPoints - 2) {
            out += p0123
        } else {
            if (!leftFlat) subdivide(p0, p01, p012, p0123, tol, out, maxPoints, depth + 1)
            if (out.size < maxPoints) out += p0123
            if (!rightFlat) subdivide(p0123, p123, p23, p3, tol, out, maxPoints, depth + 1)
        }
    }

    private fun mid(
        a: PolygonPoint,
        b: PolygonPoint,
    ) = PolygonPoint((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f)
}
