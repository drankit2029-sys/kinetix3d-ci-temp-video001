/*
 * Kinetix3D Studio — core-model
 * v1.5 procedural point distribution, deterministic instancing and a
 * fixed-timestep simulation zone. Pure Kotlin/JVM: no android.*, no GL.
 * Every random draw comes from the local SplitMix64/XorShift32 generators.
 */

package com.kinetix3d.model

import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

private const val MIN_SCALE: Float = 1e-6f
private const val TWO_PI_F: Float = 6.2831855f

private fun finiteOr(
    value: Float,
    fallback: Float,
): Float = if (value.isFinite()) value else fallback

private fun positiveOr(value: Float): Float = if (value.isFinite() && value > 0f) value else 1f

/** Flat SoA 2D point cloud: no per-point object allocation. */
class PointCloud2D(
    val capacity: Int,
) {
    private val safeCapacity: Int = capacity.coerceAtLeast(0)

    val posX = FloatArray(safeCapacity)
    val posY = FloatArray(safeCapacity)
    val normalX = FloatArray(safeCapacity)
    val normalY = FloatArray(safeCapacity)
    val rotationRad = FloatArray(safeCapacity)
    val scaleX = FloatArray(safeCapacity)
    val scaleY = FloatArray(safeCapacity)
    val ids = IntArray(safeCapacity)
    val seeds = IntArray(safeCapacity)

    var size: Int = 0
        private set

    /** Appends one finite-guarded point; false once [capacity] is exhausted. */
    fun append(
        x: Float,
        y: Float,
        nx: Float = 0f,
        ny: Float = 1f,
        rotation: Float = 0f,
        sx: Float = 1f,
        sy: Float = 1f,
        id: Int = size,
        seed: Int = 0,
    ): Boolean {
        if (size >= safeCapacity) return false
        val index = size
        posX[index] = finiteOr(x, 0f)
        posY[index] = finiteOr(y, 0f)
        val safeNx = finiteOr(nx, 0f)
        val safeNy = finiteOr(ny, 0f)
        val zeroNormal = safeNx == 0f && safeNy == 0f
        normalX[index] = if (zeroNormal) 0f else safeNx
        normalY[index] = if (zeroNormal) 1f else safeNy
        rotationRad[index] = finiteOr(rotation, 0f)
        scaleX[index] = positiveOr(sx)
        scaleY[index] = positiveOr(sy)
        ids[index] = id
        seeds[index] = seed
        size = index + 1
        return true
    }
}

/** Flat SoA 3D point cloud: no per-point object allocation. */
class PointCloud3D(
    val capacity: Int,
) {
    private val safeCapacity: Int = capacity.coerceAtLeast(0)

    val posX = FloatArray(safeCapacity)
    val posY = FloatArray(safeCapacity)
    val posZ = FloatArray(safeCapacity)
    val normalX = FloatArray(safeCapacity)
    val normalY = FloatArray(safeCapacity)
    val normalZ = FloatArray(safeCapacity)
    val rotX = FloatArray(safeCapacity)
    val rotY = FloatArray(safeCapacity)
    val rotZ = FloatArray(safeCapacity)
    val rotW = FloatArray(safeCapacity)
    val scaleX = FloatArray(safeCapacity)
    val scaleY = FloatArray(safeCapacity)
    val scaleZ = FloatArray(safeCapacity)
    val ids = IntArray(safeCapacity)
    val seeds = IntArray(safeCapacity)

    var size: Int = 0
        private set

    /** Appends one finite-guarded point; false once [capacity] is exhausted. */
    fun append(
        x: Float,
        y: Float,
        z: Float,
        nx: Float = 0f,
        ny: Float = 1f,
        nz: Float = 0f,
        qx: Float = 0f,
        qy: Float = 0f,
        qz: Float = 0f,
        qw: Float = 1f,
        sx: Float = 1f,
        sy: Float = 1f,
        sz: Float = 1f,
        id: Int = size,
        seed: Int = 0,
    ): Boolean {
        if (size >= safeCapacity) return false
        val index = size
        posX[index] = finiteOr(x, 0f)
        posY[index] = finiteOr(y, 0f)
        posZ[index] = finiteOr(z, 0f)
        val safeNx = finiteOr(nx, 0f)
        val safeNy = finiteOr(ny, 0f)
        val safeNz = finiteOr(nz, 0f)
        val zeroNormal = safeNx == 0f && safeNy == 0f && safeNz == 0f
        normalX[index] = if (zeroNormal) 0f else safeNx
        normalY[index] = if (zeroNormal) 1f else safeNy
        normalZ[index] = if (zeroNormal) 0f else safeNz
        val length = sqrt(qx * qx + qy * qy + qz * qz + qw * qw)
        val unitLength = if (length.isFinite() && length > 1e-6f) length else 0f
        rotX[index] = if (unitLength > 0f) qx / unitLength else 0f
        rotY[index] = if (unitLength > 0f) qy / unitLength else 0f
        rotZ[index] = if (unitLength > 0f) qz / unitLength else 0f
        rotW[index] = if (unitLength > 0f) qw / unitLength else 1f
        scaleX[index] = positiveOr(sx)
        scaleY[index] = positiveOr(sy)
        scaleZ[index] = positiveOr(sz)
        ids[index] = id
        seeds[index] = seed
        size = index + 1
        return true
    }
}

/** Primary 64-bit mixer (SplitMix64); deterministic and platform-stable. */
internal class SplitMix64(
    seed: Long,
) {
    private var state: Long = seed

    fun nextLong(): Long {
        state += GOLDEN_GAMMA
        var z = state
        z = (z xor (z ushr 30)) * MIX_A
        z = (z xor (z ushr 27)) * MIX_B
        return z xor (z ushr 31)
    }

    fun nextInt(): Int = (nextLong() ushr 32).toInt()

    /** Uniform float in [0, 1). */
    fun nextFloat(): Float = (nextLong() ushr 40).toFloat() / 16777216f

    private companion object {
        const val GOLDEN_GAMMA: Long = -0x61c8864680b583ebL
        const val MIX_A: Long = -0x40a7b892e31b1a47L
        const val MIX_B: Long = -0x6b2fb644ecceee15L
    }
}

/** Small deterministic 32-bit PRNG (xorshift32); zero seed is guarded. */
internal class XorShift32(
    seed: Long,
) {
    private var state: Int = (seed xor (seed ushr 32)).toInt().let { if (it == 0) ZERO_SEED_GUARD else it }

    fun nextInt(): Int {
        var x = state
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        state = x
        return x
    }

    /** Uniform float in [0, 1). */
    fun nextFloat(): Float = (nextInt() ushr 8).toFloat() / 16777216f

    private companion object {
        const val ZERO_SEED_GUARD: Int = 0x6D2B79F5
    }
}

/** Supported point distribution strategies for `kinetix.v15.distribute-points`. */
enum class DistributionMode {
    POISSON_DISK,
    GRID,
    PATH_SAMPLES,
    MESH_SURFACE,
}

/** Deterministic procedural point distribution kernels. */
object DistributePoints {
    /** Upper bound on the spatial-hash grid, shared by every distribution mode. */
    const val MAX_GRID_CELLS: Long = 1_000_000L

    /** Absolute point ceiling for any single distribution call. */
    const val HARD_MAX_POINTS: Int = 50_000

    /**
     * Bridson Poisson-disk sampling over a [width] x [height] rectangle.
     *
     * The spatial hash is coarsened until `cols * rows <= [MAX_GRID_CELLS]` using
     * overflow-safe `Long` division, then stored as an intrusive linked list so
     * the exact `dist >= minDistance` invariant survives coarsening.
     */
    fun poissonDisk(
        width: Float,
        height: Float,
        minDistance: Float,
        seed: Long = 0L,
        maxPoints: Int = 2_000,
        kAttempts: Int = 30,
    ): PointCloud2D {
        val limit = maxPoints.coerceIn(0, HARD_MAX_POINTS)
        if (!width.isFinite() ||
            !height.isFinite() ||
            width <= 0f ||
            height <= 0f ||
            !minDistance.isFinite() ||
            minDistance <= 0f ||
            limit <= 0
        ) {
            return PointCloud2D(0)
        }
        val attempts = kAttempts.coerceIn(1, 64)
        var cellSize = minDistance.toDouble() / sqrt(2.0)
        if (!cellSize.isFinite() || cellSize <= 0.0) return PointCloud2D(0)
        val areaTerm =
            sqrt(width.toDouble() * height.toDouble() / MAX_GRID_CELLS.toDouble())
        cellSize =
            maxOf(
                cellSize,
                areaTerm,
                width.toDouble() / MAX_GRID_CELLS.toDouble(),
                height.toDouble() / MAX_GRID_CELLS.toDouble(),
            )
        var cols = ceil(width / cellSize).toLong()
        var rows = ceil(height / cellSize).toLong()
        while (cols <= 0L || rows <= 0L || cols > MAX_GRID_CELLS / rows) {
            cellSize *= 1.05
            if (!cellSize.isFinite()) return PointCloud2D(0)
            cols = ceil(width / cellSize).toLong()
            rows = ceil(height / cellSize).toLong()
        }
        val colsI = cols.toInt()
        val rowsI = rows.toInt()
        val head = IntArray(colsI * rowsI) { -1 }
        val cloud = PointCloud2D(limit)
        val next = IntArray(limit) { -1 }
        val active = IntArray(limit)
        val rng = SplitMix64(seed)
        val minDistanceSq = minDistance.toDouble() * minDistance.toDouble()
        val searchRadius = ceil(minDistance / cellSize).toInt().coerceIn(1, 2)

        fun cellOf(
            x: Float,
            y: Float,
        ): Int {
            val ix = (x / cellSize).toInt().coerceIn(0, colsI - 1)
            val iy = (y / cellSize).toInt().coerceIn(0, rowsI - 1)
            return iy * colsI + ix
        }

        fun insert(
            x: Float,
            y: Float,
        ): Int {
            val index = cloud.size
            cloud.append(x, y, id = index)
            val cell = cellOf(x, y)
            next[index] = head[cell]
            head[cell] = index
            return index
        }

        fun hasNeighbor(
            x: Float,
            y: Float,
        ): Boolean {
            val ix = (x / cellSize).toInt().coerceIn(0, colsI - 1)
            val iy = (y / cellSize).toInt().coerceIn(0, rowsI - 1)
            for (dy in -searchRadius..searchRadius) {
                val gy = iy + dy
                if (gy < 0 || gy >= rowsI) continue
                for (dx in -searchRadius..searchRadius) {
                    val gx = ix + dx
                    if (gx < 0 || gx >= colsI) continue
                    var point = head[gy * colsI + gx]
                    while (point >= 0) {
                        val ddx = cloud.posX[point].toDouble() - x
                        val ddy = cloud.posY[point].toDouble() - y
                        if (ddx * ddx + ddy * ddy < minDistanceSq) return true
                        point = next[point]
                    }
                }
            }
            return false
        }

        var activeCount = 0
        active[activeCount++] = insert(rng.nextFloat() * width, rng.nextFloat() * height)
        while (activeCount > 0 && cloud.size < limit) {
            val activeIndex = (rng.nextInt() ushr 1) % activeCount
            val source = active[activeIndex]
            var placed = false
            var attempt = 0
            while (attempt < attempts && cloud.size < limit && !placed) {
                attempt++
                val angle = rng.nextFloat() * TWO_PI_F
                val radius = minDistance * (1f + rng.nextFloat())
                val candidateX = cloud.posX[source] + cos(angle) * radius
                val candidateY = cloud.posY[source] + sin(angle) * radius
                if (!candidateX.isFinite() || !candidateY.isFinite()) continue
                if (candidateX < 0f || candidateY < 0f || candidateX >= width || candidateY >= height) continue
                if (hasNeighbor(candidateX, candidateY)) continue
                active[activeCount++] = insert(candidateX, candidateY)
                placed = true
            }
            if (!placed) {
                activeCount--
                active[activeIndex] = active[activeCount]
            }
        }
        return cloud
    }

    /** Regular 2D lattice with deterministic per-cell jitter (cell centers by default). */
    fun grid2D(
        width: Float,
        height: Float,
        countX: Int,
        countY: Int,
        jitter: Float = 0f,
        seed: Long = 0L,
        maxPoints: Int = 2_000,
    ): PointCloud2D {
        val limit = maxPoints.coerceIn(0, HARD_MAX_POINTS)
        if (!width.isFinite() ||
            !height.isFinite() ||
            width <= 0f ||
            height <= 0f ||
            countX <= 0 ||
            countY <= 0 ||
            limit <= 0
        ) {
            return PointCloud2D(0)
        }
        val capacity = minOf(countX.toLong() * countY.toLong(), limit.toLong()).toInt()
        val cloud = PointCloud2D(capacity)
        val rng = SplitMix64(seed)
        val jitterFraction = if (jitter.isFinite()) jitter.coerceIn(0f, 1f) else 0f
        val cellWidth = width / countX
        val cellHeight = height / countY
        outer@ for (y in 0 until countY) {
            for (x in 0 until countX) {
                if (cloud.size >= capacity) break@outer
                val offsetX = (rng.nextFloat() - 0.5f) * jitterFraction
                val offsetY = (rng.nextFloat() - 0.5f) * jitterFraction
                cloud.append((x + 0.5f + offsetX) * cellWidth, (y + 0.5f + offsetY) * cellHeight)
            }
        }
        return cloud
    }

    /** Regular 3D lattice with deterministic per-cell jitter (cell centers by default). */
    fun grid3D(
        width: Float,
        height: Float,
        depth: Float,
        countX: Int,
        countY: Int,
        countZ: Int,
        jitter: Float = 0f,
        seed: Long = 0L,
        maxPoints: Int = 2_000,
    ): PointCloud3D {
        val limit = maxPoints.coerceIn(0, HARD_MAX_POINTS)
        if (!width.isFinite() ||
            !height.isFinite() ||
            !depth.isFinite() ||
            width <= 0f ||
            height <= 0f ||
            depth <= 0f ||
            countX <= 0 ||
            countY <= 0 ||
            countZ <= 0 ||
            limit <= 0
        ) {
            return PointCloud3D(0)
        }
        val totalXY = countX.toLong() * countY.toLong()
        val total = if (totalXY > Long.MAX_VALUE / countZ) Long.MAX_VALUE else totalXY * countZ
        val capacity = minOf(total, limit.toLong()).toInt()
        val cloud = PointCloud3D(capacity)
        val rng = SplitMix64(seed)
        val jitterFraction = if (jitter.isFinite()) jitter.coerceIn(0f, 1f) else 0f
        val cellWidth = width / countX
        val cellHeight = height / countY
        val cellDepth = depth / countZ
        outer@ for (z in 0 until countZ) {
            for (y in 0 until countY) {
                for (x in 0 until countX) {
                    if (cloud.size >= capacity) break@outer
                    val offsetX = (rng.nextFloat() - 0.5f) * jitterFraction
                    val offsetY = (rng.nextFloat() - 0.5f) * jitterFraction
                    val offsetZ = (rng.nextFloat() - 0.5f) * jitterFraction
                    cloud.append(
                        (x + 0.5f + offsetX) * cellWidth,
                        (y + 0.5f + offsetY) * cellHeight,
                        (z + 0.5f + offsetZ) * cellDepth,
                    )
                }
            }
        }
        return cloud
    }

    /** Uniform arc-length samples along an xy polyline (stride 2) or packed stride. */
    fun pathSamples2D(
        points: FloatArray,
        stride: Int = 2,
        count: Int = 100,
        maxPoints: Int = 2_000,
    ): PointCloud2D {
        val limit = minOf(count, maxPoints).coerceIn(0, HARD_MAX_POINTS)
        if (limit <= 0) return PointCloud2D(0)
        val cdf = buildPathCdf(points, stride) ?: return PointCloud2D(0)
        val cloud = PointCloud2D(limit)
        for (index in 0 until limit) {
            val target = cdf.target(index, limit)
            val segment = cdf.segmentFor(target)
            val fraction = cdf.fractionAt(segment, target)
            val start = cdf.segmentStarts[segment]
            val ax = points[start]
            val ay = points[start + 1]
            val bx = points[start + stride]
            val by = points[start + stride + 1]
            val x = ax + (bx - ax) * fraction
            val y = ay + (by - ay) * fraction
            val tx = bx - ax
            val ty = by - ay
            val length = sqrt(tx * tx + ty * ty)
            if (length > 1e-9f) {
                cloud.append(x, y, nx = -ty / length, ny = tx / length, id = index, seed = segment)
            } else {
                cloud.append(x, y, id = index, seed = segment)
            }
        }
        return cloud
    }

    /** Uniform arc-length samples along an xyz polyline (stride 3) or packed stride. */
    fun pathSamples3D(
        points: FloatArray,
        stride: Int = 3,
        count: Int = 100,
        maxPoints: Int = 2_000,
    ): PointCloud3D {
        val limit = minOf(count, maxPoints).coerceIn(0, HARD_MAX_POINTS)
        if (limit <= 0 || stride < 3) return PointCloud3D(0)
        val cdf = buildPathCdf(points, stride) ?: return PointCloud3D(0)
        val cloud = PointCloud3D(limit)
        for (index in 0 until limit) {
            val target = cdf.target(index, limit)
            val segment = cdf.segmentFor(target)
            val fraction = cdf.fractionAt(segment, target)
            val start = cdf.segmentStarts[segment]
            val ax = points[start]
            val ay = points[start + 1]
            val az = points[start + 2]
            val bx = points[start + stride]
            val by = points[start + stride + 1]
            val bz = points[start + stride + 2]
            val x = ax + (bx - ax) * fraction
            val y = ay + (by - ay) * fraction
            val z = az + (bz - az) * fraction
            val tangent = Vec3(bx - ax, by - ay, bz - az).normalized()
            val normal = tangent.anyPerpendicular()
            cloud.append(x, y, z, nx = normal.x, ny = normal.y, nz = normal.z, id = index, seed = segment)
        }
        return cloud
    }

    /** Area-weighted samples over an indexed triangle mesh (unit face normals). */
    fun meshSurface(
        vertices: FloatArray,
        indices: IntArray,
        count: Int = 100,
        seed: Long = 0L,
        maxPoints: Int = 2_000,
    ): PointCloud3D {
        val limit = minOf(count, maxPoints).coerceIn(0, HARD_MAX_POINTS)
        val vertexCount = vertices.size / 3
        if (limit <= 0 || vertexCount < 3 || indices.size < 3) return PointCloud3D(0)
        val triangleCount = indices.size / 3
        val areaEnds = DoubleArray(triangleCount)
        val triangleIds = IntArray(triangleCount)
        var totalArea = 0.0
        var validTriangles = 0
        for (triangle in 0 until triangleCount) {
            val area = triangleArea(vertices, indices, triangle, vertexCount)
            if (!area.isFinite() || area <= 0.0) continue
            totalArea += area
            areaEnds[validTriangles] = totalArea
            triangleIds[validTriangles] = triangle
            validTriangles++
        }
        if (validTriangles == 0 || !totalArea.isFinite() || totalArea <= 0.0) return PointCloud3D(0)
        val cloud = PointCloud3D(limit)
        val rng = SplitMix64(seed)
        for (index in 0 until limit) {
            val target = totalArea * (index + 0.5) / limit
            var low = 0
            var high = validTriangles - 1
            while (low < high) {
                val mid = (low + high) ushr 1
                if (areaEnds[mid] < target) low = mid + 1 else high = mid
            }
            val triangle = triangleIds[low]
            val i0 = indices[triangle * 3] * 3
            val i1 = indices[triangle * 3 + 1] * 3
            val i2 = indices[triangle * 3 + 2] * 3
            val ax = vertices[i0]
            val ay = vertices[i0 + 1]
            val az = vertices[i0 + 2]
            val bx = vertices[i1]
            val by = vertices[i1 + 1]
            val bz = vertices[i1 + 2]
            val cx = vertices[i2]
            val cy = vertices[i2 + 1]
            val cz = vertices[i2 + 2]
            var u = rng.nextFloat()
            var v = rng.nextFloat()
            if (u + v > 1f) {
                u = 1f - u
                v = 1f - v
            }
            val w = 1f - u - v
            val x = ax * w + bx * u + cx * v
            val y = ay * w + by * u + cy * v
            val z = az * w + bz * u + cz * v
            val normal = Vec3(bx - ax, by - ay, bz - az).cross(Vec3(cx - ax, cy - ay, cz - az)).normalized()
            cloud.append(x, y, z, nx = normal.x, ny = normal.y, nz = normal.z, id = index, seed = triangle)
        }
        return cloud
    }
}

/** Compact arc-length CDF over the valid segments of a polyline. */
private class PathCdf(
    val count: Int,
    val totalLength: Double,
    val segmentEnds: DoubleArray,
    val segmentStarts: IntArray,
) {
    fun target(
        index: Int,
        samples: Int,
    ): Double = totalLength * (index + 0.5) / samples

    fun segmentFor(target: Double): Int {
        var low = 0
        var high = count - 1
        while (low < high) {
            val mid = (low + high) ushr 1
            if (segmentEnds[mid] < target) low = mid + 1 else high = mid
        }
        return low
    }

    fun fractionAt(
        segment: Int,
        target: Double,
    ): Float {
        val previous = if (segment == 0) 0.0 else segmentEnds[segment - 1]
        val length = segmentEnds[segment] - previous
        if (length <= 0.0) return 0f
        return ((target - previous) / length).coerceIn(0.0, 1.0).toFloat()
    }
}

private fun buildPathCdf(
    points: FloatArray,
    stride: Int,
): PathCdf? {
    if (stride < 2 || points.size < stride * 2) return null
    val segments = points.size / stride - 1
    if (segments <= 0) return null
    val ends = DoubleArray(segments)
    val starts = IntArray(segments)
    var total = 0.0
    var valid = 0
    for (segment in 0 until segments) {
        val start = segment * stride
        var lengthSq = 0.0
        var finite = true
        for (axis in 0 until stride) {
            val delta = points[start + stride + axis].toDouble() - points[start + axis].toDouble()
            if (!delta.isFinite()) finite = false
            lengthSq += delta * delta
        }
        val length = if (finite) sqrt(lengthSq) else 0.0
        if (!length.isFinite() || length <= 1e-9) continue
        total += length
        ends[valid] = total
        starts[valid] = start
        valid++
    }
    if (valid == 0 || !total.isFinite() || total <= 0.0) return null
    return PathCdf(valid, total, ends, starts)
}

private fun triangleArea(
    vertices: FloatArray,
    indices: IntArray,
    triangle: Int,
    vertexCount: Int,
): Double {
    val i0 = indices[triangle * 3]
    val i1 = indices[triangle * 3 + 1]
    val i2 = indices[triangle * 3 + 2]
    if (i0 < 0 ||
        i1 < 0 ||
        i2 < 0 ||
        i0 >= vertexCount ||
        i1 >= vertexCount ||
        i2 >= vertexCount
    ) {
        return 0.0
    }
    val ax = vertices[i0 * 3].toDouble()
    val ay = vertices[i0 * 3 + 1].toDouble()
    val az = vertices[i0 * 3 + 2].toDouble()
    val bx = vertices[i1 * 3].toDouble()
    val by = vertices[i1 * 3 + 1].toDouble()
    val bz = vertices[i1 * 3 + 2].toDouble()
    val cx = vertices[i2 * 3].toDouble()
    val cy = vertices[i2 * 3 + 1].toDouble()
    val cz = vertices[i2 * 3 + 2].toDouble()
    val e1x = bx - ax
    val e1y = by - ay
    val e1z = bz - az
    val e2x = cx - ax
    val e2y = cy - ay
    val e2z = cz - az
    val nx = e1y * e2z - e1z * e2y
    val ny = e1z * e2x - e1x * e2z
    val nz = e1x * e2y - e1y * e2x
    return 0.5 * sqrt(nx * nx + ny * ny + nz * nz)
}

/** Instancing configuration for `kinetix.v15.instance-on-points`. */
data class InstanceOnPointsConfig(
    val alignToNormal: Boolean = true,
    val baseScale: Vec3 = Vec3.ONE,
    val scaleJitter: Float = 0f,
    val seed: Long = 0L,
)

/** Flat SoA per-instance transforms: translation, rotation, scale, source id. */
data class InstanceTransformSoA(
    val capacity: Int,
) {
    private val safeCapacity: Int = capacity.coerceAtLeast(0)

    val tx = FloatArray(safeCapacity)
    val ty = FloatArray(safeCapacity)
    val tz = FloatArray(safeCapacity)
    val qx = FloatArray(safeCapacity)
    val qy = FloatArray(safeCapacity)
    val qz = FloatArray(safeCapacity)
    val qw = FloatArray(safeCapacity)
    val sx = FloatArray(safeCapacity)
    val sy = FloatArray(safeCapacity)
    val sz = FloatArray(safeCapacity)
    val instanceIds = IntArray(safeCapacity)

    var size: Int = 0
        internal set
}

/** Deterministic instance generation from a point cloud. */
object InstanceOnPoints {
    fun buildInstances(
        points: PointCloud3D,
        config: InstanceOnPointsConfig = InstanceOnPointsConfig(),
    ): InstanceTransformSoA {
        val out = InstanceTransformSoA(points.size)
        val rng = SplitMix64(config.seed)
        val jitter = if (config.scaleJitter.isFinite()) config.scaleJitter.coerceIn(0f, 1f) else 0f
        val baseX = positiveOr(config.baseScale.x)
        val baseY = positiveOr(config.baseScale.y)
        val baseZ = positiveOr(config.baseScale.z)
        for (index in 0 until points.size) {
            val rawNormal = Vec3(points.normalX[index], points.normalY[index], points.normalZ[index])
            val unitNormal = rawNormal.normalized()
            val normal = if (unitNormal == Vec3.ZERO) Vec3.UP else unitNormal
            val jitterX = 1f + (rng.nextFloat() * 2f - 1f) * jitter
            val jitterY = 1f + (rng.nextFloat() * 2f - 1f) * jitter
            val jitterZ = 1f + (rng.nextFloat() * 2f - 1f) * jitter
            val rotation = if (config.alignToNormal) shortestArcTo(normal) else randomRotation(rng)
            out.tx[index] = finiteOr(points.posX[index], 0f)
            out.ty[index] = finiteOr(points.posY[index], 0f)
            out.tz[index] = finiteOr(points.posZ[index], 0f)
            out.qx[index] = rotation.x
            out.qy[index] = rotation.y
            out.qz[index] = rotation.z
            out.qw[index] = rotation.w
            out.sx[index] = jitteredScale(baseX, jitterX)
            out.sy[index] = jitteredScale(baseY, jitterY)
            out.sz[index] = jitteredScale(baseZ, jitterZ)
            out.instanceIds[index] = points.ids[index]
            out.size = index + 1
        }
        return out
    }

    private fun shortestArcTo(target: Vec3): Quaternion {
        val dot = Vec3.UP.dot(target).coerceIn(-1f, 1f)
        if (dot > 0.999999f) return Quaternion.IDENTITY
        if (dot < -0.999999f) return Quaternion.fromAxisAngle(Vec3(1f, 0f, 0f), 3.1415927f)
        return Quaternion.fromAxisAngle(Vec3.UP.cross(target), acos(dot))
    }

    private fun randomRotation(rng: SplitMix64): Quaternion {
        var axis = Vec3.UP
        for (attempt in 0 until 32) {
            val x = rng.nextFloat() * 2f - 1f
            val y = rng.nextFloat() * 2f - 1f
            val z = rng.nextFloat() * 2f - 1f
            val lengthSq = x * x + y * y + z * z
            if (lengthSq <= 1e-6f || lengthSq > 1f) continue
            axis = Vec3(x, y, z) * (1f / sqrt(lengthSq))
            break
        }
        return Quaternion.fromAxisAngle(axis, rng.nextFloat() * TWO_PI_F)
    }

    private fun jitteredScale(
        base: Float,
        factor: Float,
    ): Float {
        val value = base * factor
        if (!value.isFinite() || value <= 0f) return MIN_SCALE
        return value.coerceAtLeast(MIN_SCALE)
    }
}

/** Sanitized configuration for [SimulationZoneSolver]. */
data class SimulationZoneConfig(
    val fixedDt: Float = 1f / 60f,
    val maxSubSteps: Int = 8,
    val maxPoints: Int = 2_000,
    val seed: Long = 0L,
    val damping: Float = 0.02f,
    val gravityY: Float = -9.8f,
) {
    val safeFixedDt: Float =
        if (fixedDt.isFinite()) fixedDt.coerceIn(MIN_FIXED_DT, MAX_FIXED_DT) else DEFAULT_FIXED_DT

    val safeMaxSubSteps: Int = maxSubSteps.coerceIn(1, 64)

    val safeMaxPoints: Int = maxPoints.coerceIn(0, DistributePoints.HARD_MAX_POINTS)

    val safeDamping: Float = if (damping.isFinite()) damping.coerceIn(0f, 1f) else DEFAULT_DAMPING

    val safeGravityY: Float = if (gravityY.isFinite()) gravityY else DEFAULT_GRAVITY_Y

    companion object {
        const val DEFAULT_FIXED_DT: Float = 1f / 60f
        const val MIN_FIXED_DT: Float = 1e-4f
        const val MAX_FIXED_DT: Float = 1f
        const val DEFAULT_DAMPING: Float = 0.02f
        const val DEFAULT_GRAVITY_Y: Float = -9.8f
    }
}

/** Bounded ring of reusable simulation snapshots; disables itself at `capacity == 0`. */
class SimZoneCheckpointRing(
    val maxBytes: Long,
    val floatsPerSnapshot: Int,
) {
    private val safeMaxBytes: Long = maxBytes.coerceAtLeast(0L)
    private val bytesPerSnapshot: Long = floatsPerSnapshot.toLong() * 4L

    val capacity: Int =
        if (safeMaxBytes <= 0L || floatsPerSnapshot <= 0 || bytesPerSnapshot > safeMaxBytes) {
            0
        } else {
            (safeMaxBytes / bytesPerSnapshot).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }

    private val slots = arrayOfNulls<FloatArray>(capacity)
    private val slotSteps = IntArray(capacity)
    private var head = 0
    private var count = 0

    val size: Int get() = count

    val usedBytes: Long get() = count.toLong() * bytesPerSnapshot

    private fun slotAt(logicalIndex: Int): Int = if (capacity == 0) -1 else (head + logicalIndex) % capacity

    private fun acquireSlot(): Int {
        if (count < capacity) {
            count++
            return slotAt(count - 1)
        }
        val index = head
        head = (head + 1) % capacity
        return index
    }

    /** Copies the first [floatsPerSnapshot] values of [state] into the next slot. */
    fun push(
        stepIndex: Int,
        state: FloatArray,
    ) {
        if (capacity == 0) return
        require(state.size >= floatsPerSnapshot) { "state must hold at least $floatsPerSnapshot floats" }
        val index = acquireSlot()
        val slot = slots[index] ?: FloatArray(floatsPerSnapshot).also { slots[index] = it }
        System.arraycopy(state, 0, slot, 0, floatsPerSnapshot)
        slotSteps[index] = stepIndex
    }

    /** Newest checkpoint at or before [targetStep] copied into [destination]; returns its step or -1. */
    fun copyNearestInto(
        targetStep: Int,
        destination: FloatArray,
    ): Int {
        if (capacity == 0 || destination.size < floatsPerSnapshot) return -1
        for (logical in count - 1 downTo 0) {
            val index = slotAt(logical)
            if (slotSteps[index] <= targetStep) {
                System.arraycopy(slots[index]!!, 0, destination, 0, floatsPerSnapshot)
                return slotSteps[index]
            }
        }
        return -1
    }

    /** Drops the newest checkpoints whose step exceeds [stepIndex]. */
    fun truncateAfterStep(stepIndex: Int) {
        while (count > 0 && slotSteps[slotAt(count - 1)] > stepIndex) count--
    }

    fun latestStep(): Int? = if (count == 0) null else slotSteps[slotAt(count - 1)]

    fun stepAt(logicalIndex: Int): Int = slotSteps[slotAt(logicalIndex)]

    /** Resets the logical contents while retaining allocated slots for reuse. */
    fun clear() {
        head = 0
        count = 0
    }

    internal fun allocatedSlotCount(): Int = slots.count { it != null }

    companion object {
        const val TIER3_CHECKPOINT_MAX_BYTES: Long = 4L * 1024L * 1024L
        const val TIER12_CHECKPOINT_MAX_BYTES: Long = 16L * 1024L * 1024L

        fun maxBytesForTier(tier: HardwareTier): Long =
            if (tier == HardwareTier.TIER_3) TIER3_CHECKPOINT_MAX_BYTES else TIER12_CHECKPOINT_MAX_BYTES
    }
}

/** Fixed-timestep deterministic simulation zone with bounded scrub-rewind replay. */
class SimulationZoneSolver(
    val config: SimulationZoneConfig = SimulationZoneConfig(),
    val tier: HardwareTier = HardwareTier.TIER_2,
    val export: Boolean = false,
) {
    val maxPoints: Int = minOf(config.safeMaxPoints, ProceduralPointSystem.maxPointsForTier(tier, export))

    internal val px = FloatArray(maxPoints)
    internal val py = FloatArray(maxPoints)
    internal val pz = FloatArray(maxPoints)
    internal val vx = FloatArray(maxPoints)
    internal val vy = FloatArray(maxPoints)
    internal val vz = FloatArray(maxPoints)

    val fixedStepSeconds: Float get() = config.safeFixedDt

    var pointCount: Int = 0
        private set

    var stepIndex: Int = 0
        private set

    private val fixedDt: Double = config.safeFixedDt.toDouble()
    private var accumulator: Double = 0.0
    private val snapshotFloats: Int = 1 + maxPoints * 6
    private val snapshotScratch = FloatArray(snapshotFloats)
    private val restoreScratch = FloatArray(snapshotFloats)

    internal val checkpointRing =
        SimZoneCheckpointRing(
            maxBytes = if (maxPoints > 0) SimZoneCheckpointRing.maxBytesForTier(tier) else 0L,
            floatsPerSnapshot = snapshotFloats,
        )

    /** Seeds positions from [points] (capped at [maxPoints]) and restarts at step 0. */
    fun loadPoints(points: PointCloud3D) {
        pointCount = minOf(points.size, maxPoints)
        for (index in 0 until pointCount) {
            px[index] = points.posX[index]
            py[index] = points.posY[index]
            pz[index] = points.posZ[index]
            vx[index] = 0f
            vy[index] = 0f
            vz[index] = 0f
        }
        stepIndex = 0
        accumulator = 0.0
        checkpointRing.clear()
        recordCheckpoint(0)
    }

    /** Advances by [frameDt]; returns the executed substeps (<= `maxSubSteps`). */
    fun step(frameDt: Float): Int {
        if (!frameDt.isFinite() || frameDt <= 0f) return 0
        accumulator += frameDt.toDouble()
        var executed = 0
        while (accumulator >= fixedDt && executed < config.safeMaxSubSteps) {
            substep(record = true)
            accumulator -= fixedDt
            executed++
        }
        if (executed == config.safeMaxSubSteps && accumulator >= fixedDt) accumulator = 0.0
        return executed
    }

    /**
     * Rewinds to [targetStep]: restores the nearest checkpoint at or before it,
     * truncates newer checkpoints, then replays exact substeps (max
     * [MAX_SEEK_SUBSTEPS]). Returns the replayed substep count.
     */
    fun seekToStep(targetStep: Int): Int {
        val target = targetStep.coerceAtLeast(0)
        if (checkpointRing.size == 0) {
            resetToStepZero()
            return 0
        }
        val restored = checkpointRing.copyNearestInto(target, restoreScratch)
        if (restored < 0) {
            resetToStepZero()
            return 0
        }
        applySnapshot(restoreScratch)
        stepIndex = restored
        accumulator = 0.0
        checkpointRing.truncateAfterStep(restored)
        var replayed = 0
        while (stepIndex < target && replayed < MAX_SEEK_SUBSTEPS) {
            substep(record = false)
            replayed++
        }
        checkpointRing.truncateAfterStep(stepIndex)
        if (stepIndex % CHECKPOINT_STRIDE_STEPS == 0 && checkpointRing.latestStep() != stepIndex) {
            recordCheckpoint(stepIndex)
        }
        return replayed
    }

    private fun substep(record: Boolean) {
        val dt = config.safeFixedDt
        val damp = 1f - config.safeDamping
        val gravity = config.safeGravityY
        for (index in 0 until pointCount) {
            var velocityX = vx[index]
            var velocityY = vy[index] + gravity * dt
            var velocityZ = vz[index]
            velocityX *= damp
            velocityY *= damp
            velocityZ *= damp
            vx[index] = velocityX
            vy[index] = velocityY
            vz[index] = velocityZ
            px[index] += velocityX * dt
            py[index] += velocityY * dt
            pz[index] += velocityZ * dt
        }
        stepIndex++
        if (record && stepIndex % CHECKPOINT_STRIDE_STEPS == 0) recordCheckpoint(stepIndex)
    }

    private fun recordCheckpoint(step: Int) {
        if (checkpointRing.capacity == 0) return
        snapshotScratch[0] = pointCount.toFloat()
        for (index in 0 until pointCount) {
            snapshotScratch[1 + index] = px[index]
            snapshotScratch[1 + pointCount + index] = py[index]
            snapshotScratch[1 + pointCount * 2 + index] = pz[index]
            snapshotScratch[1 + pointCount * 3 + index] = vx[index]
            snapshotScratch[1 + pointCount * 4 + index] = vy[index]
            snapshotScratch[1 + pointCount * 5 + index] = vz[index]
        }
        checkpointRing.push(step, snapshotScratch)
    }

    private fun applySnapshot(source: FloatArray) {
        val restoredCount = source[0].toInt().coerceIn(0, maxPoints)
        pointCount = restoredCount
        for (index in 0 until restoredCount) {
            px[index] = source[1 + index]
            py[index] = source[1 + restoredCount + index]
            pz[index] = source[1 + restoredCount * 2 + index]
            vx[index] = source[1 + restoredCount * 3 + index]
            vy[index] = source[1 + restoredCount * 4 + index]
            vz[index] = source[1 + restoredCount * 5 + index]
        }
    }

    private fun resetToStepZero() {
        pointCount = 0
        px.fill(0f)
        py.fill(0f)
        pz.fill(0f)
        vx.fill(0f)
        vy.fill(0f)
        vz.fill(0f)
        stepIndex = 0
        accumulator = 0.0
        checkpointRing.clear()
    }

    companion object {
        const val CHECKPOINT_STRIDE_STEPS: Int = 30
        const val MAX_SEEK_SUBSTEPS: Int = 600
    }
}

/** Isolated v1.5 procedural namespace: IDs, tier caps and the plugin registry. */
object ProceduralPointSystem {
    const val V15_DISTRIBUTE_POINTS_ID: String = "kinetix.v15.distribute-points"
    const val V15_INSTANCE_ON_POINTS_ID: String = "kinetix.v15.instance-on-points"
    const val V15_SIMULATION_ZONE_ID: String = "kinetix.v15.simulation-zone"

    const val TIER3_MAX_PREVIEW: Int = 2_000
    const val TIER3_MAX_EXPORT: Int = 8_000
    const val TIER12_MAX_PREVIEW: Int = 20_000
    const val TIER12_MAX_EXPORT: Int = 50_000

    /** Tier-aligned point ceiling for 8 GB RAM budget phones (`PSS < 380 MB`). */
    fun maxPointsForTier(
        tier: HardwareTier,
        export: Boolean,
    ): Int =
        when (tier) {
            HardwareTier.TIER_1 -> if (export) TIER12_MAX_EXPORT else TIER12_MAX_PREVIEW
            HardwareTier.TIER_2 -> if (export) TIER12_MAX_EXPORT else TIER12_MAX_PREVIEW
            HardwareTier.TIER_3 -> if (export) TIER3_MAX_EXPORT else TIER3_MAX_PREVIEW
        }

    /** Fresh isolated registry containing only the 3 v1.5 procedural schemas. */
    fun createV15PluginRegistry(): KinetixPluginRegistry {
        val registry = KinetixPluginRegistry.empty()
        registry.registerProvider(V15DistributePointsPlugin())
        registry.registerProvider(V15InstanceOnPointsPlugin())
        registry.registerProvider(V15SimulationZonePlugin())
        return registry
    }

    val v15Registry: KinetixPluginRegistry by lazy { createV15PluginRegistry() }
}

private val v15DistributePointsSchema: KinetixOperatorSchema =
    KinetixOperatorSchema(
        id = ProceduralPointSystem.V15_DISTRIBUTE_POINTS_ID,
        displayName = "Distribute Points",
        category = OperatorCategory.GEOMETRY,
        sockets =
            listOf(
                SocketSpec("geometryIn", SocketDirection.INPUT, SocketDataType.GEOMETRY, required = false),
                SocketSpec("pointsOut", SocketDirection.OUTPUT, SocketDataType.POINTS),
            ),
        params =
            listOf(
                ParamSpec.IntParam("mode", "Distribution Mode", default = 0, min = 0, max = 3),
                ParamSpec.FloatParam("minDistance", "Min Distance", default = 0.25f, min = 0.01f, max = 100f),
                ParamSpec.IntParam("maxPoints", "Max Points", default = 2_000, min = 1, max = 50_000),
                ParamSpec.IntParam("seed", "Seed", default = 0, min = 0, max = 999_999),
            ),
        tiling = TilingCapability.GlobalSpatialBarrier,
    )

private val v15InstanceOnPointsSchema: KinetixOperatorSchema =
    KinetixOperatorSchema(
        id = ProceduralPointSystem.V15_INSTANCE_ON_POINTS_ID,
        displayName = "Instance on Points",
        category = OperatorCategory.GEOMETRY,
        sockets =
            listOf(
                SocketSpec("pointsIn", SocketDirection.INPUT, SocketDataType.POINTS),
                SocketSpec("geometryOut", SocketDirection.OUTPUT, SocketDataType.GEOMETRY),
            ),
        params =
            listOf(
                ParamSpec.BoolParam("alignToNormal", "Align To Normal", default = true),
                ParamSpec.Vec3Param("baseScale", "Base Scale", defaultX = 1f, defaultY = 1f, defaultZ = 1f),
                ParamSpec.FloatParam("scaleJitter", "Scale Jitter", default = 0f, min = 0f, max = 1f),
                ParamSpec.IntParam("seed", "Seed", default = 0, min = 0, max = 999_999),
            ),
        tiling = TilingCapability.GlobalSpatialBarrier,
    )

private val v15SimulationZoneSchema: KinetixOperatorSchema =
    KinetixOperatorSchema(
        id = ProceduralPointSystem.V15_SIMULATION_ZONE_ID,
        displayName = "Simulation Zone",
        category = OperatorCategory.GEOMETRY,
        sockets =
            listOf(
                SocketSpec("pointsIn", SocketDirection.INPUT, SocketDataType.POINTS),
                SocketSpec("timeIn", SocketDirection.INPUT, SocketDataType.FLOAT, required = false),
                SocketSpec("pointsOut", SocketDirection.OUTPUT, SocketDataType.POINTS),
            ),
        params =
            listOf(
                ParamSpec.FloatParam("fixedDt", "Fixed dt", default = 1f / 60f, min = 1e-4f, max = 1f),
                ParamSpec.IntParam("maxSubSteps", "Max Substeps", default = 8, min = 1, max = 64),
                ParamSpec.FloatParam("damping", "Damping", default = 0.02f, min = 0f, max = 1f),
                ParamSpec.FloatParam("gravityY", "Gravity Y", default = -9.8f, min = -100f, max = 100f),
                ParamSpec.IntParam("maxPoints", "Max Points", default = 2_000, min = 1, max = 50_000),
                ParamSpec.IntParam("seed", "Seed", default = 0, min = 0, max = 999_999),
            ),
        tiling = TilingCapability.GlobalSpatialBarrier,
    )

@KinetixPlugin(id = ProceduralPointSystem.V15_DISTRIBUTE_POINTS_ID, version = 1)
internal class V15DistributePointsPlugin : KinetixPluginProvider {
    override fun provideDescriptor(): PluginOperatorDescriptor =
        PluginOperatorDescriptor(v15DistributePointsSchema, builtIn = false)
}

@KinetixPlugin(id = ProceduralPointSystem.V15_INSTANCE_ON_POINTS_ID, version = 1)
internal class V15InstanceOnPointsPlugin : KinetixPluginProvider {
    override fun provideDescriptor(): PluginOperatorDescriptor =
        PluginOperatorDescriptor(v15InstanceOnPointsSchema, builtIn = false)
}

@KinetixPlugin(id = ProceduralPointSystem.V15_SIMULATION_ZONE_ID, version = 1)
internal class V15SimulationZonePlugin : KinetixPluginProvider {
    override fun provideDescriptor(): PluginOperatorDescriptor =
        PluginOperatorDescriptor(v15SimulationZoneSchema, builtIn = false)
}
