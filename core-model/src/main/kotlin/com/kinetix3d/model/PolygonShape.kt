package com.kinetix3d.model

import kotlinx.serialization.Serializable

@Serializable
enum class PolygonBooleanOp {
    NONE,
    UNION,
    SUBTRACT,
    INTERSECT,
    XOR,
}

/** One 2D Bezier vertex in composition-normalized space ([0,1] roughly). */
@Serializable
data class PolygonVertex(
    val x: Float,
    val y: Float,
    /** Incoming handle offset from vertex (for cubic Bezier). */
    val inX: Float = 0f,
    val inY: Float = 0f,
    /** Outgoing handle offset from vertex (for cubic Bezier). */
    val outX: Float = 0f,
    val outY: Float = 0f,
    val cornerRadius: Float = 0f,
)

@Serializable
data class PolygonShape(
    val polygonId: String,
    val name: String = "Polygon",
    val vertices: List<PolygonVertex> = emptyList(),
    val closed: Boolean = true,
    val feather: Float = 0f,
    val opacity: Float = 1f,
    val booleanOp: PolygonBooleanOp = PolygonBooleanOp.NONE,
    /** Optional reference to another polygon for boolean operations. */
    val booleanOtherPolygonId: String? = null,
)

/** [v] when finite, else [fallback]: parametric builders must never emit NaN/Inf vertices. */
private fun finiteOr(
    v: Float,
    fallback: Float,
): Float = if (v.isFinite()) v else fallback

object ParametricPolygons {
    fun regularPolygon(
        polygonId: String,
        sides: Int = 6,
        centerX: Float = 0.5f,
        centerY: Float = 0.5f,
        radius: Float = 0.25f,
    ): PolygonShape {
        val n = sides.coerceIn(3, 64)
        val cx = finiteOr(centerX, 0.5f)
        val cy = finiteOr(centerY, 0.5f)
        val r = finiteOr(radius, 0.25f).coerceAtLeast(0f)
        val verts =
            (0 until n).map { i ->
                val a = (Math.PI * 2.0 * i / n - Math.PI / 2.0)
                PolygonVertex(
                    x = cx + (r * kotlin.math.cos(a)).toFloat(),
                    y = cy + (r * kotlin.math.sin(a)).toFloat(),
                )
            }
        return PolygonShape(polygonId = polygonId, name = "Polygon $n", vertices = verts)
    }

    fun star(
        polygonId: String,
        points: Int = 5,
        centerX: Float = 0.5f,
        centerY: Float = 0.5f,
        outerRadius: Float = 0.28f,
        innerRadius: Float = 0.12f,
    ): PolygonShape {
        val n = points.coerceIn(3, 32)
        val cx = finiteOr(centerX, 0.5f)
        val cy = finiteOr(centerY, 0.5f)
        val outer = finiteOr(outerRadius, 0.28f).coerceAtLeast(0f)
        val inner = finiteOr(innerRadius, 0.12f).coerceAtLeast(0f)
        val verts = ArrayList<PolygonVertex>(n * 2)
        for (i in 0 until n) {
            val ao = (Math.PI * 2.0 * i / n - Math.PI / 2.0)
            val ai = ao + Math.PI / n
            verts +=
                PolygonVertex(
                    x = cx + (outer * kotlin.math.cos(ao)).toFloat(),
                    y = cy + (outer * kotlin.math.sin(ao)).toFloat(),
                )
            verts +=
                PolygonVertex(
                    x = cx + (inner * kotlin.math.cos(ai)).toFloat(),
                    y = cy + (inner * kotlin.math.sin(ai)).toFloat(),
                )
        }
        return PolygonShape(polygonId = polygonId, name = "Star $n", vertices = verts)
    }

    fun roundedRect(
        polygonId: String,
        left: Float = 0.2f,
        top: Float = 0.2f,
        right: Float = 0.8f,
        bottom: Float = 0.8f,
        cornerRadius: Float = 0.05f,
    ): PolygonShape {
        val l = finiteOr(left, 0.2f)
        val t = finiteOr(top, 0.2f)
        val rInput = finiteOr(right, 0.8f)
        val bInput = finiteOr(bottom, 0.8f)
        // Normalize swapped edges so an inverted drag never emits a negative span.
        val minX = minOf(l, rInput)
        val maxX = maxOf(l, rInput)
        val minY = minOf(t, bInput)
        val maxY = maxOf(t, bInput)
        val maxRadius = minOf(maxX - minX, maxY - minY) * 0.5f
        val r = finiteOr(cornerRadius, 0.05f).coerceIn(0f, maxRadius.coerceAtLeast(0f))
        // Simple axis-aligned rounded rect as 8 vertices (corner points) with radius metadata.
        val verts =
            listOf(
                PolygonVertex(minX + r, minY, cornerRadius = r),
                PolygonVertex(maxX - r, minY, cornerRadius = r),
                PolygonVertex(maxX, minY + r, cornerRadius = r),
                PolygonVertex(maxX, maxY - r, cornerRadius = r),
                PolygonVertex(maxX - r, maxY, cornerRadius = r),
                PolygonVertex(minX + r, maxY, cornerRadius = r),
                PolygonVertex(minX, maxY - r, cornerRadius = r),
                PolygonVertex(minX, minY + r, cornerRadius = r),
            )
        return PolygonShape(polygonId = polygonId, name = "Rounded Rect", vertices = verts)
    }

    fun ellipse(
        polygonId: String,
        centerX: Float = 0.5f,
        centerY: Float = 0.5f,
        radiusX: Float = 0.3f,
        radiusY: Float = 0.2f,
        segments: Int = 32,
    ): PolygonShape {
        val n = segments.coerceIn(8, 128)
        val k = 0.5522847498f // cubic approx for circle
        val cx = finiteOr(centerX, 0.5f)
        val cy = finiteOr(centerY, 0.5f)
        val rx = finiteOr(radiusX, 0.3f).coerceAtLeast(0f)
        val ry = finiteOr(radiusY, 0.2f).coerceAtLeast(0f)
        val verts =
            (0 until n).map { i ->
                val a = (Math.PI * 2.0 * i / n)
                val ca = kotlin.math.cos(a).toFloat()
                val sa = kotlin.math.sin(a).toFloat()
                val tx = -sa
                val ty = ca
                val handle = (2.0 * Math.PI * maxOf(rx, ry) / n * k).toFloat() * 0.5f
                PolygonVertex(
                    x = cx + rx * ca,
                    y = cy + ry * sa,
                    inX = -tx * handle,
                    inY = -ty * handle,
                    outX = tx * handle,
                    outY = ty * handle,
                )
            }
        return PolygonShape(polygonId = polygonId, name = "Ellipse", vertices = verts)
    }
}
