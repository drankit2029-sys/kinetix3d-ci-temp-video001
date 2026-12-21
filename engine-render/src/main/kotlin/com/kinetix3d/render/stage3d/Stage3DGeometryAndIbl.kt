/*
 * Kinetix3D Studio — engine-render
 * Phase 6B Stage 3D geometry: procedural image-plane and extruded-text mesh
 * builders plus a 9-band L2 spherical-harmonics auto-IBL probe.
 * Pure Kotlin/JVM only: no android.opengl.* imports and no Filament runtime
 * calls here, so every builder and sampler is unit-testable on the JVM.
 */

package com.kinetix3d.render.stage3d

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** CPU-side interleaved mesh: 8 floats per vertex (position3, normal3, uv2). */
data class Stage3DMeshData(
    val vertices: FloatArray,
    val indices: ShortArray,
    val vertexCount: Int,
    val triangleCount: Int,
) {
    /** True when every attribute is finite and every index is inside `0 until vertexCount`. */
    fun hasFiniteAttributes(): Boolean {
        for (value in vertices) {
            if (!value.isFinite()) return false
        }
        for (index in indices) {
            val value = index.toInt()
            if (value < 0 || value >= vertexCount) return false
        }
        return true
    }

    companion object {
        const val VERTEX_STRIDE: Int = 8

        val EMPTY: Stage3DMeshData = Stage3DMeshData(FloatArray(0), ShortArray(0), 0, 0)
    }
}

/** Axis-aligned image/text quad in the XY plane, facing +Z (single) or both ways. */
object ImagePlane3DBuilder {
    private const val MIN_ASPECT = 0.05f
    private const val MAX_ASPECT = 20f
    private const val MIN_HEIGHT = 0.01f
    private const val MAX_HEIGHT = 1_000f
    private val FRONT_INDICES = shortArrayOf(0, 1, 2, 0, 2, 3)
    private val FRONT_AND_BACK_INDICES = shortArrayOf(0, 1, 2, 0, 2, 3, 4, 6, 5, 4, 7, 6)
    private val BASE_U = floatArrayOf(0f, 1f, 1f, 0f)
    private val BASE_V = floatArrayOf(0f, 0f, 1f, 1f)

    fun build(
        aspectRatio: Float,
        heightMeters: Float = 1.0f,
        doubleSided: Boolean = false,
        flipV: Boolean = false,
    ): Stage3DMeshData {
        val safeAspect =
            if (aspectRatio.isFinite() && aspectRatio > 0f) aspectRatio.coerceIn(MIN_ASPECT, MAX_ASPECT) else 1f
        val safeHeight =
            if (heightMeters.isFinite() && heightMeters > 0f) {
                heightMeters.coerceIn(MIN_HEIGHT, MAX_HEIGHT)
            } else {
                1f
            }
        val halfWidth = safeAspect * safeHeight * 0.5f
        val halfHeight = safeHeight * 0.5f
        val cornersX = floatArrayOf(-halfWidth, halfWidth, halfWidth, -halfWidth)
        val cornersY = floatArrayOf(-halfHeight, -halfHeight, halfHeight, halfHeight)
        val vertexCount = if (doubleSided) 8 else 4
        val triangleCount = if (doubleSided) 4 else 2
        val vertices = FloatArray(vertexCount * Stage3DMeshData.VERTEX_STRIDE)
        for (i in 0 until 4) {
            val v = if (flipV) 1f - BASE_V[i] else BASE_V[i]
            writeVertex(vertices, i, cornersX[i], cornersY[i], 1f, BASE_U[i], v)
        }
        if (doubleSided) {
            for (i in 0 until 4) {
                val v = if (flipV) 1f - BASE_V[i] else BASE_V[i]
                // Mirrored U + reversed winding keep text/images readable from behind.
                writeVertex(vertices, 4 + i, cornersX[i], cornersY[i], -1f, 1f - BASE_U[i], v)
            }
        }
        val indices = if (doubleSided) FRONT_AND_BACK_INDICES.copyOf() else FRONT_INDICES.copyOf()
        return Stage3DMeshData(vertices, indices, vertexCount, triangleCount)
    }

    private fun writeVertex(
        out: FloatArray,
        vertex: Int,
        x: Float,
        y: Float,
        normalZ: Float,
        u: Float,
        v: Float,
    ) {
        val base = vertex * Stage3DMeshData.VERTEX_STRIDE
        out[base] = x
        out[base + 1] = y
        out[base + 2] = 0f
        out[base + 3] = 0f
        out[base + 4] = 0f
        out[base + 5] = normalZ
        out[base + 6] = u
        out[base + 7] = v
    }
}

/**
 * Extrudes a sanitized CCW text/glyph contour into a capped, ear-clipped mesh.
 * A bevel insets the caps by one ring (sharp corners fall back to no bevel);
 * budget or shape violations yield [Stage3DMeshData.EMPTY], never a partial mesh.
 */
object Text3DExtrusionBuilder {
    const val MAX_VERTICES_TIER3: Int = 8_192
    const val MAX_TRIANGLES_TIER3: Int = 12_000
    private const val PLAIN_RING_COUNT = 4
    private const val BEVEL_RING_COUNT = 8
    private const val MIN_CONTOUR_AREA = 1e-6f
    private const val MIN_EDGE_LENGTH = 1e-6f
    private const val MIN_BEVEL = 1e-5f
    private const val MIN_MITER_COSINE = 0.25f
    private const val DEFAULT_DEPTH = 0.05f
    private const val MAX_DEPTH = 1_000f

    fun buildFromContour(
        contourXY: FloatArray,
        depth: Float,
        bevelSize: Float = 0f,
        maxVertices: Int = MAX_VERTICES_TIER3,
    ): Stage3DMeshData {
        val contour = sanitizeContour(contourXY) ?: return Stage3DMeshData.EMPTY
        val pointCount = contour.size / 2
        val area = shoelaceArea(contour, pointCount)
        if (abs(area) <= MIN_CONTOUR_AREA) return Stage3DMeshData.EMPTY
        val ccw = if (area < 0f) reverseContour(contour, pointCount) else contour
        val safeDepth =
            if (depth.isFinite() && depth > 0f) depth.coerceIn(MIN_EDGE_LENGTH, MAX_DEPTH) else DEFAULT_DEPTH
        val halfDepth = safeDepth * 0.5f
        val safeLimit = maxVertices.coerceIn(0, Short.MAX_VALUE.toInt())
        val minEdge = minEdgeLength(ccw, pointCount)
        val requestedBevel = if (bevelSize.isFinite() && bevelSize > 0f) bevelSize else 0f
        val cappedBevel = minOf(requestedBevel, minEdge * 0.25f, halfDepth * 0.5f)
        val inset = if (cappedBevel > MIN_BEVEL) insetContour(ccw, pointCount, cappedBevel) else null
        val bevel = if (inset != null) cappedBevel else 0f
        val capContour = inset ?: ccw
        val ears = earClip(capContour, pointCount) ?: return Stage3DMeshData.EMPTY
        val rings = if (bevel > 0f) BEVEL_RING_COUNT else PLAIN_RING_COUNT
        val vertexCount = pointCount * rings
        val triangleCount = if (bevel > 0f) 8 * pointCount - 4 else 4 * pointCount - 4
        if (vertexCount > safeLimit || vertexCount > Short.MAX_VALUE.toInt()) return Stage3DMeshData.EMPTY
        if (triangleCount > MAX_TRIANGLES_TIER3) return Stage3DMeshData.EMPTY
        val vertices = FloatArray(vertexCount * Stage3DMeshData.VERTEX_STRIDE)
        val indices = ShortArray(triangleCount * 3)
        val capUv = uvBoundsOf(capContour, pointCount)
        val wallU = cumulativeU(ccw, pointCount)
        val outward = outwardNormals(ccw, pointCount)
        if (bevel > 0f) {
            writeCapRing(vertices, 0, capContour, pointCount, halfDepth, 1f, capUv)
            writeCapRing(vertices, pointCount, capContour, pointCount, -halfDepth, -1f, capUv)
            writeWallRing(vertices, 2 * pointCount, capContour, pointCount, halfDepth, 1f, halfDepth, wallU, outward)
            writeWallRing(vertices, 3 * pointCount, ccw, pointCount, halfDepth - bevel, 1f, halfDepth, wallU, outward)
            writeWallRing(vertices, 4 * pointCount, ccw, pointCount, halfDepth - bevel, 0f, halfDepth, wallU, outward)
            writeWallRing(vertices, 5 * pointCount, ccw, pointCount, -halfDepth + bevel, 0f, halfDepth, wallU, outward)
            writeWallRing(vertices, 6 * pointCount, ccw, pointCount, -halfDepth + bevel, -1f, halfDepth, wallU, outward)
            writeWallRing(vertices, 7 * pointCount, capContour, pointCount, -halfDepth, -1f, halfDepth, wallU, outward)
            var cursor = writeCapIndices(indices, 0, 0, ears, false)
            cursor = writeCapIndices(indices, cursor, pointCount, ears, true)
            cursor = writeBandIndices(indices, cursor, 2 * pointCount, 3 * pointCount, pointCount)
            cursor = writeBandIndices(indices, cursor, 4 * pointCount, 5 * pointCount, pointCount)
            writeBandIndices(indices, cursor, 6 * pointCount, 7 * pointCount, pointCount)
        } else {
            writeCapRing(vertices, 0, ccw, pointCount, halfDepth, 1f, capUv)
            writeCapRing(vertices, pointCount, ccw, pointCount, -halfDepth, -1f, capUv)
            writeWallRing(vertices, 2 * pointCount, ccw, pointCount, halfDepth, 0f, halfDepth, wallU, outward)
            writeWallRing(vertices, 3 * pointCount, ccw, pointCount, -halfDepth, 0f, halfDepth, wallU, outward)
            var cursor = writeCapIndices(indices, 0, 0, ears, false)
            cursor = writeCapIndices(indices, cursor, pointCount, ears, true)
            writeBandIndices(indices, cursor, 2 * pointCount, 3 * pointCount, pointCount)
        }
        return Stage3DMeshData(vertices, indices, vertexCount, triangleCount)
    }

    /** Drops non-finite and consecutive-duplicate vertices; null when < 3 survive. */
    private fun sanitizeContour(contourXY: FloatArray): FloatArray? {
        if (contourXY.size % 2 != 0 || contourXY.size < 6) return null
        val out = FloatArray(contourXY.size)
        var written = 0
        var i = 0
        while (i < contourXY.size) {
            val x = contourXY[i]
            val y = contourXY[i + 1]
            i += 2
            if (!x.isFinite() || !y.isFinite()) continue
            val duplicate =
                written >= 2 &&
                    abs(out[written - 2] - x) <= MIN_EDGE_LENGTH &&
                    abs(out[written - 1] - y) <= MIN_EDGE_LENGTH
            if (duplicate) continue
            out[written++] = x
            out[written++] = y
        }
        // A repeated closing vertex (first == last) is not a corner.
        if (written >= 4 &&
            abs(out[written - 2] - out[0]) <= MIN_EDGE_LENGTH &&
            abs(out[written - 1] - out[1]) <= MIN_EDGE_LENGTH
        ) {
            written -= 2
        }
        if (written < 6) return null
        return out.copyOf(written)
    }

    private fun shoelaceArea(
        points: FloatArray,
        count: Int,
    ): Float {
        var sum = 0f
        for (i in 0 until count) {
            val j = (i + 1) % count
            sum += points[i * 2] * points[j * 2 + 1] - points[j * 2] * points[i * 2 + 1]
        }
        return sum * 0.5f
    }

    private fun reverseContour(
        points: FloatArray,
        count: Int,
    ): FloatArray {
        val out = FloatArray(points.size)
        for (i in 0 until count) {
            val j = count - 1 - i
            out[i * 2] = points[j * 2]
            out[i * 2 + 1] = points[j * 2 + 1]
        }
        return out
    }

    private fun minEdgeLength(
        points: FloatArray,
        count: Int,
    ): Float {
        var shortest = Float.MAX_VALUE
        for (i in 0 until count) {
            val j = (i + 1) % count
            val dx = points[j * 2] - points[i * 2]
            val dy = points[j * 2 + 1] - points[i * 2 + 1]
            shortest = min(shortest, sqrt(dx * dx + dy * dy))
        }
        return if (shortest.isFinite()) shortest else 0f
    }

    /**
     * Uniform miter inset of a CCW contour by [distance]. Returns null when any
     * corner exceeds the miter-ratio guard or the inset loses its orientation,
     * in which case the caller falls back to an un-beveled extrusion.
     */
    private fun insetContour(
        points: FloatArray,
        count: Int,
        distance: Float,
    ): FloatArray? {
        val inward = FloatArray(count * 2)
        for (edge in 0 until count) {
            val next = (edge + 1) % count
            val dx = points[next * 2] - points[edge * 2]
            val dy = points[next * 2 + 1] - points[edge * 2 + 1]
            val length = sqrt(dx * dx + dy * dy).coerceAtLeast(MIN_EDGE_LENGTH)
            inward[edge * 2] = -dy / length
            inward[edge * 2 + 1] = dx / length
        }
        val out = FloatArray(count * 2)
        for (i in 0 until count) {
            val prev = (i + count - 1) % count
            val nxPrev = inward[prev * 2]
            val nyPrev = inward[prev * 2 + 1]
            val nxNext = inward[i * 2]
            val nyNext = inward[i * 2 + 1]
            var bisectorX = nxPrev + nxNext
            var bisectorY = nyPrev + nyNext
            val length = sqrt(bisectorX * bisectorX + bisectorY * bisectorY)
            if (!length.isFinite() || length < MIN_EDGE_LENGTH) return null
            bisectorX /= length
            bisectorY /= length
            val cosHalfAngle = nxNext * bisectorX + nyNext * bisectorY
            if (!cosHalfAngle.isFinite() || cosHalfAngle < MIN_MITER_COSINE) return null
            val miter = distance / cosHalfAngle
            out[i * 2] = points[i * 2] + bisectorX * miter
            out[i * 2 + 1] = points[i * 2 + 1] + bisectorY * miter
        }
        if (shoelaceArea(out, count) <= MIN_CONTOUR_AREA) return null
        return out
    }

    /** Averaged unit outward normal per vertex of a CCW polygon. */
    private fun outwardNormals(
        points: FloatArray,
        count: Int,
    ): FloatArray {
        val out = FloatArray(count * 2)
        for (i in 0 until count) {
            val prev = (i + count - 1) % count
            val next = (i + 1) % count
            val prevDx = points[i * 2] - points[prev * 2]
            val prevDy = points[i * 2 + 1] - points[prev * 2 + 1]
            val nextDx = points[next * 2] - points[i * 2]
            val nextDy = points[next * 2 + 1] - points[i * 2 + 1]
            val prevLen = sqrt(prevDx * prevDx + prevDy * prevDy).coerceAtLeast(MIN_EDGE_LENGTH)
            val nextLen = sqrt(nextDx * nextDx + nextDy * nextDy).coerceAtLeast(MIN_EDGE_LENGTH)
            var nx = prevDy / prevLen + nextDy / nextLen
            var ny = -prevDx / prevLen - nextDx / nextLen
            val length = sqrt(nx * nx + ny * ny)
            if (!length.isFinite() || length < MIN_EDGE_LENGTH) {
                nx = nextDy / nextLen
                ny = -nextDx / nextLen
                val fallback = sqrt(nx * nx + ny * ny).coerceAtLeast(MIN_EDGE_LENGTH)
                nx /= fallback
                ny /= fallback
            } else {
                nx /= length
                ny /= length
            }
            out[i * 2] = nx
            out[i * 2 + 1] = ny
        }
        return out
    }

    private fun cumulativeU(
        points: FloatArray,
        count: Int,
    ): FloatArray {
        val out = FloatArray(count)
        var total = 0f
        for (i in 0 until count) {
            val next = (i + 1) % count
            val dx = points[next * 2] - points[i * 2]
            val dy = points[next * 2 + 1] - points[i * 2 + 1]
            total += sqrt(dx * dx + dy * dy)
        }
        val perimeter = if (total.isFinite() && total > MIN_EDGE_LENGTH) total else 1f
        var walked = 0f
        for (i in 0 until count) {
            out[i] = walked / perimeter
            val next = (i + 1) % count
            val dx = points[next * 2] - points[i * 2]
            val dy = points[next * 2 + 1] - points[i * 2 + 1]
            walked += sqrt(dx * dx + dy * dy)
        }
        return out
    }

    /** `[minX, minY, spanX, spanY]` with non-zero spans for cap UV mapping. */
    private fun uvBoundsOf(
        points: FloatArray,
        count: Int,
    ): FloatArray {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (i in 0 until count) {
            minX = min(minX, points[i * 2])
            maxX = max(maxX, points[i * 2])
            minY = min(minY, points[i * 2 + 1])
            maxY = max(maxY, points[i * 2 + 1])
        }
        return floatArrayOf(minX, minY, max(maxX - minX, 1e-4f), max(maxY - minY, 1e-4f))
    }

    /**
     * Robust ear clipping for a simple CCW polygon. Returns triangle corner
     * indices or null when the contour is self-intersecting (bounded guard).
     */
    private fun earClip(
        points: FloatArray,
        count: Int,
    ): IntArray? {
        val remaining = ArrayList<Int>(count)
        for (i in 0 until count) remaining.add(i)
        val out = IntArray((count - 2) * 3)
        var written = 0
        var guard = 0
        val guardLimit = count * count
        while (remaining.size > 3 && guard < guardLimit) {
            guard++
            var clipped = false
            for (k in remaining.indices) {
                val size = remaining.size
                val i0 = remaining[(k + size - 1) % size]
                val i1 = remaining[k]
                val i2 = remaining[(k + 1) % size]
                if (cross2(points, i0, i1, i2) <= 0f) continue
                if (containsOtherPoint(points, remaining, i0, i1, i2)) continue
                out[written++] = i0
                out[written++] = i1
                out[written++] = i2
                remaining.removeAt(k)
                clipped = true
                break
            }
            if (!clipped) return null
        }
        if (remaining.size != 3) return null
        out[written++] = remaining[0]
        out[written++] = remaining[1]
        out[written++] = remaining[2]
        return out
    }

    /** Twice the signed area of triangle (a, b, c); positive for a CCW turn. */
    private fun cross2(
        points: FloatArray,
        a: Int,
        b: Int,
        c: Int,
    ): Float {
        val ax = points[a * 2]
        val ay = points[a * 2 + 1]
        return (points[b * 2] - ax) * (points[c * 2 + 1] - ay) -
            (points[b * 2 + 1] - ay) * (points[c * 2] - ax)
    }

    private fun containsOtherPoint(
        points: FloatArray,
        remaining: List<Int>,
        a: Int,
        b: Int,
        c: Int,
    ): Boolean {
        for (p in remaining) {
            if (p == a || p == b || p == c) continue
            if (triangleContainsPoint(points, a, b, c, p)) return true
        }
        return false
    }

    private fun triangleContainsPoint(
        points: FloatArray,
        a: Int,
        b: Int,
        c: Int,
        p: Int,
    ): Boolean {
        val px = points[p * 2]
        val py = points[p * 2 + 1]
        val d1 = edgeSign(points, a, b, px, py)
        val d2 = edgeSign(points, b, c, px, py)
        val d3 = edgeSign(points, c, a, px, py)
        val hasNegative = d1 < 0f || d2 < 0f || d3 < 0f
        val hasPositive = d1 > 0f || d2 > 0f || d3 > 0f
        return !(hasNegative && hasPositive)
    }

    private fun edgeSign(
        points: FloatArray,
        from: Int,
        to: Int,
        px: Float,
        py: Float,
    ): Float {
        val fx = points[from * 2]
        val fy = points[from * 2 + 1]
        return (points[to * 2] - fx) * (py - fy) - (points[to * 2 + 1] - fy) * (px - fx)
    }

    private fun writeCapRing(
        vertices: FloatArray,
        ringBase: Int,
        points: FloatArray,
        count: Int,
        z: Float,
        normalZ: Float,
        capUv: FloatArray,
    ) {
        for (i in 0 until count) {
            val base = (ringBase + i) * Stage3DMeshData.VERTEX_STRIDE
            val x = points[i * 2]
            val y = points[i * 2 + 1]
            vertices[base] = x
            vertices[base + 1] = y
            vertices[base + 2] = z
            vertices[base + 3] = 0f
            vertices[base + 4] = 0f
            vertices[base + 5] = normalZ
            vertices[base + 6] = ((x - capUv[0]) / capUv[2]).coerceIn(0f, 1f)
            vertices[base + 7] = ((y - capUv[1]) / capUv[3]).coerceIn(0f, 1f)
        }
    }

    private fun writeWallRing(
        vertices: FloatArray,
        ringBase: Int,
        points: FloatArray,
        count: Int,
        z: Float,
        normalZ: Float,
        halfDepth: Float,
        wallU: FloatArray,
        outward: FloatArray,
    ) {
        val v = (0.5f + z / (2f * halfDepth)).coerceIn(0f, 1f)
        for (i in 0 until count) {
            val base = (ringBase + i) * Stage3DMeshData.VERTEX_STRIDE
            val nx = outward[i * 2]
            val ny = outward[i * 2 + 1]
            val length = sqrt(nx * nx + ny * ny + normalZ * normalZ).coerceAtLeast(MIN_EDGE_LENGTH)
            vertices[base] = points[i * 2]
            vertices[base + 1] = points[i * 2 + 1]
            vertices[base + 2] = z
            vertices[base + 3] = nx / length
            vertices[base + 4] = ny / length
            vertices[base + 5] = normalZ / length
            vertices[base + 6] = wallU[i]
            vertices[base + 7] = v
        }
    }

    private fun writeCapIndices(
        indices: ShortArray,
        cursor: Int,
        ringBase: Int,
        ears: IntArray,
        reverse: Boolean,
    ): Int {
        var written = cursor
        var i = 0
        while (i + 2 < ears.size) {
            val a = (ringBase + ears[i]).toShort()
            val b = (ringBase + ears[i + 1]).toShort()
            val c = (ringBase + ears[i + 2]).toShort()
            indices[written++] = a
            indices[written++] = if (reverse) c else b
            indices[written++] = if (reverse) b else c
            i += 3
        }
        return written
    }

    private fun writeBandIndices(
        indices: ShortArray,
        cursor: Int,
        topBase: Int,
        bottomBase: Int,
        count: Int,
    ): Int {
        var written = cursor
        for (i in 0 until count) {
            val j = (i + 1) % count
            val topI = (topBase + i).toShort()
            val topJ = (topBase + j).toShort()
            val bottomI = (bottomBase + i).toShort()
            val bottomJ = (bottomBase + j).toShort()
            indices[written++] = topI
            indices[written++] = bottomJ
            indices[written++] = topJ
            indices[written++] = topI
            indices[written++] = bottomI
            indices[written++] = bottomJ
        }
        return written
    }
}

/** Which environment probe feeds the Stage 3D IBL: scalar luminance or SH L2. */
enum class AutoIblProbeMode {
    SCALAR,
    SH_L2_CUBEMAP,
}

/** L2 SH environment probe result; arrays match the Filament IndirectLight layouts. */
data class AutoIblShResult(
    val shIrradiance: FloatArray,
    val cubeFaceRgb: FloatArray,
    val recommendedIntensity: Float,
    val validPixelCount: Int,
) {
    companion object {
        const val SH_COEFFICIENT_FLOATS: Int = 27
        const val CUBE_FACE_RGB_FLOATS: Int = 18
    }
}

/**
 * Projects an equirectangular RGBA8 frame onto the unit sphere and accumulates
 * Filament-ordered real L2 SH irradiance plus dominant per-cube-face RGB.
 * No per-pixel allocation: all scratch state is preallocated once per call.
 */
object AutoIblShSampler {
    private const val CUBE_FACE_COUNT = 6
    private const val RGB_CHANNELS = 3
    private const val SH_BANDS = 9
    private const val TARGET_SAMPLES_PER_AXIS = 64
    private const val MAX_STRIDE_LIMIT = 64
    private const val SH_CLAMP = 4f
    private const val TWO_PI = 6.2831855f
    private const val NEUTRAL_FACE = 0.5f

    fun sampleFromRgba8888(
        rgbaBytes: ByteArray,
        width: Int,
        height: Int,
        maxStride: Int = 8,
        fallbackSh: FloatArray = PbrLightRig.STUDIO_SH_IRRADIANCE,
    ): AutoIblShResult {
        val requiredBytes = width.toLong() * height.toLong() * 4L
        if (width <= 0 || height <= 0 || rgbaBytes.size.toLong() < requiredBytes) {
            return fallbackResult(fallbackSh)
        }
        val safeMaxStride = if (maxStride > 0) maxStride.coerceAtMost(MAX_STRIDE_LIMIT) else 8
        val stride =
            ((max(width, height) + TARGET_SAMPLES_PER_AXIS - 1) / TARGET_SAMPLES_PER_AXIS)
                .coerceIn(1, safeMaxStride)
        val shAccum = FloatArray(AutoIblShResult.SH_COEFFICIENT_FLOATS)
        val faceSum = FloatArray(AutoIblShResult.CUBE_FACE_RGB_FLOATS)
        val faceCount = IntArray(CUBE_FACE_COUNT)
        val basis = FloatArray(SH_BANDS)
        var totalWeight = 0f
        var validPixels = 0
        var y = 0
        while (y < height) {
            val rowOffset = y * width * 4
            val v = (y + 0.5f) / height
            val theta = v * PI.toFloat()
            val sinTheta = sin(theta)
            val cosTheta = cos(theta)
            var x = 0
            while (x < width) {
                val offset = rowOffset + x * 4
                val r = linearApprox(rgbaBytes[offset].toInt())
                val g = linearApprox(rgbaBytes[offset + 1].toInt())
                val b = linearApprox(rgbaBytes[offset + 2].toInt())
                val u = (x + 0.5f) / width
                val phi = u * TWO_PI
                val sinPhi = sin(phi)
                val cosPhi = cos(phi)
                val dx = sinTheta * cosPhi
                val dy = cosTheta
                val dz = sinTheta * sinPhi
                basis[0] = 0.282095f
                basis[1] = 0.488603f * dy
                basis[2] = 0.488603f * dz
                basis[3] = 0.488603f * dx
                basis[4] = 1.092548f * dx * dy
                basis[5] = 1.092548f * dy * dz
                basis[6] = 0.315392f * (3f * dz * dz - 1f)
                basis[7] = 1.092548f * dx * dz
                basis[8] = 0.546274f * (dx * dx - dy * dy)
                val weight = sinTheta
                for (band in 0 until SH_BANDS) {
                    val weighted = basis[band] * weight
                    val base = band * RGB_CHANNELS
                    shAccum[base] += r * weighted
                    shAccum[base + 1] += g * weighted
                    shAccum[base + 2] += b * weighted
                }
                totalWeight += weight
                val face = cubeFaceOf(dx, dy, dz)
                val faceBase = face * RGB_CHANNELS
                faceSum[faceBase] += r
                faceSum[faceBase + 1] += g
                faceSum[faceBase + 2] += b
                faceCount[face]++
                validPixels++
                x += stride
            }
            y += stride
        }
        return finishResult(shAccum, faceSum, faceCount, totalWeight, validPixels)
    }

    private fun finishResult(
        shAccum: FloatArray,
        faceSum: FloatArray,
        faceCount: IntArray,
        totalWeight: Float,
        validPixels: Int,
    ): AutoIblShResult {
        val sh = FloatArray(AutoIblShResult.SH_COEFFICIENT_FLOATS)
        val weight = if (totalWeight.isFinite() && totalWeight > 0f) totalWeight else 1f
        for (band in 0 until SH_BANDS) {
            val factor = irradianceFactor(band)
            val base = band * RGB_CHANNELS
            for (channel in 0 until RGB_CHANNELS) {
                sh[base + channel] = clampSh(shAccum[base + channel] / weight * factor, band == 0)
            }
        }
        val cubeFaceRgb = averageFaces(faceSum, faceCount)
        val intensity =
            AutoIblProbe().probeLuminance(cubeFaceRgb).coerceIn(AutoIblProbe.MIN_IBL, AutoIblProbe.MAX_IBL)
        return AutoIblShResult(sh, cubeFaceRgb, intensity, validPixels)
    }

    private fun averageFaces(
        faceSum: FloatArray,
        faceCount: IntArray,
    ): FloatArray {
        val out = FloatArray(AutoIblShResult.CUBE_FACE_RGB_FLOATS)
        var sumR = 0f
        var sumG = 0f
        var sumB = 0f
        var total = 0
        for (face in 0 until CUBE_FACE_COUNT) {
            val base = face * RGB_CHANNELS
            sumR += faceSum[base]
            sumG += faceSum[base + 1]
            sumB += faceSum[base + 2]
            total += faceCount[face]
        }
        val fallbackR = if (total > 0) sumR / total else NEUTRAL_FACE
        val fallbackG = if (total > 0) sumG / total else NEUTRAL_FACE
        val fallbackB = if (total > 0) sumB / total else NEUTRAL_FACE
        for (face in 0 until CUBE_FACE_COUNT) {
            val base = face * RGB_CHANNELS
            val count = faceCount[face]
            out[base] = if (count > 0) faceSum[base] / count else fallbackR
            out[base + 1] = if (count > 0) faceSum[base + 1] / count else fallbackG
            out[base + 2] = if (count > 0) faceSum[base + 2] / count else fallbackB
        }
        return out
    }

    /** Max-axis face projection: +X, -X, +Y, -Y, +Z, -Z. */
    private fun cubeFaceOf(
        dx: Float,
        dy: Float,
        dz: Float,
    ): Int {
        val ax = abs(dx)
        val ay = abs(dy)
        val az = abs(dz)
        if (ax >= ay && ax >= az) return if (dx >= 0f) 0 else 1
        if (ay >= az) return if (dy >= 0f) 2 else 3
        return if (dz >= 0f) 4 else 5
    }

    private fun irradianceFactor(band: Int): Float =
        when {
            band <= 0 -> PI.toFloat()
            band <= 3 -> (2.0 * PI / 3.0).toFloat()
            else -> (PI / 4.0).toFloat()
        }

    private fun clampSh(
        value: Float,
        isL0: Boolean,
    ): Float {
        if (!value.isFinite()) return 0f
        return if (isL0) value.coerceIn(0f, SH_CLAMP) else value.coerceIn(-SH_CLAMP, SH_CLAMP)
    }

    /** Cheap gamma-2.0 sRGB approximation into linear light. */
    private fun linearApprox(channelByte: Int): Float {
        val c = (channelByte and 0xFF) / 255f
        return c * c
    }

    private fun fallbackResult(fallbackSh: FloatArray): AutoIblShResult {
        val sh = FloatArray(AutoIblShResult.SH_COEFFICIENT_FLOATS)
        val count = min(fallbackSh.size, AutoIblShResult.SH_COEFFICIENT_FLOATS)
        for (i in 0 until count) {
            sh[i] = clampSh(fallbackSh[i], i < RGB_CHANNELS)
        }
        val cubeFaceRgb = FloatArray(AutoIblShResult.CUBE_FACE_RGB_FLOATS)
        for (i in cubeFaceRgb.indices) cubeFaceRgb[i] = NEUTRAL_FACE
        return AutoIblShResult(sh, cubeFaceRgb, AutoIblProbe.DEFAULT_IBL_INTENSITY, 0)
    }
}
