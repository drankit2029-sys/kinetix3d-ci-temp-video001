/*
 * Kinetix3D Studio — engine-render
 * Phase 6B 3D particle CPU helpers: Gribb-Hartmann frustum culling,
 * back-to-front depth sorting under the particle budget, analytic thin-lens
 * bokeh CoC and GLES3 instance-batch packing.
 * Pure Kotlin/JVM: zero GL calls and no :core-model graph types beyond
 * HardwareTier, so every helper here is unit-testable on the JVM.
 */

package com.kinetix3d.render.sim

import com.kinetix3d.model.HardwareTier
import com.kinetix3d.render.kernels.ParticleBudgetPolicy
import kotlin.math.abs
import kotlin.math.sqrt

/** Six normalized clip planes (nx, ny, nz, d): 24 floats, Left/Right/Bottom/Top/Near/Far. */
class FrustumPlanes3D(
    val planes: FloatArray,
) {
    /** Conservative sphere test; non-finite coordinates are rejected and radius is clamped to >= 0. */
    fun isSphereVisible(
        x: Float,
        y: Float,
        z: Float,
        radius: Float,
    ): Boolean {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return false
        if (planes.size < PLANE_FLOATS) return false
        val r = if (radius.isFinite()) radius.coerceAtLeast(0f) else 0f
        var i = 0
        while (i < PLANE_FLOATS) {
            val distance = planes[i] * x + planes[i + 1] * y + planes[i + 2] * z + planes[i + 3]
            if (!distance.isFinite() || distance < -r) return false
            i += 4
        }
        return true
    }

    companion object {
        const val PLANE_FLOATS: Int = 24
        private const val MIN_NORMAL_LENGTH = 1e-6f

        /** Gribb-Hartmann extraction from a column-major view-projection matrix. */
        fun fromViewProjection(vp: FloatArray): FrustumPlanes3D? {
            if (vp.size < 16) return null
            for (i in 0 until 16) {
                if (!vp[i].isFinite()) return null
            }
            val planes = FloatArray(PLANE_FLOATS)
            val ok =
                fillPlane(vp, 0, 1f, planes, 0) &&
                    fillPlane(vp, 0, -1f, planes, 4) &&
                    fillPlane(vp, 1, 1f, planes, 8) &&
                    fillPlane(vp, 1, -1f, planes, 12) &&
                    fillPlane(vp, 2, 1f, planes, 16) &&
                    fillPlane(vp, 2, -1f, planes, 20)
            return if (ok) FrustumPlanes3D(planes) else null
        }

        /**
         * Writes the normalized `row3 + sign * row` plane (row-major access into
         * a column-major matrix) at [offset]; false when the normal degenerates.
         */
        private fun fillPlane(
            vp: FloatArray,
            row: Int,
            sign: Float,
            out: FloatArray,
            offset: Int,
        ): Boolean {
            val nx = vp[3] + sign * vp[row]
            val ny = vp[7] + sign * vp[4 + row]
            val nz = vp[11] + sign * vp[8 + row]
            val d = vp[15] + sign * vp[12 + row]
            val length = sqrt(nx * nx + ny * ny + nz * nz)
            if (!length.isFinite() || length < MIN_NORMAL_LENGTH) return false
            out[offset] = nx / length
            out[offset + 1] = ny / length
            out[offset + 2] = nz / length
            out[offset + 3] = d / length
            return true
        }
    }
}

/** Outcome of one cull/sort pass; [sortedIndices] is the caller's reusable buffer prefix. */
data class CullSortResult(
    val visibleCount: Int,
    val sortedIndices: IntArray,
    val culledCount: Int,
    val budgetClampedCount: Int,
)

/**
 * Culls [instanceData] (8-float stride: x, y, z, size, r, g, b, a) against
 * [frustum], applies the [ParticleBudgetPolicy] ceiling and sorts survivors
 * back-to-front with stable tie-breaking. Writes into reusable [outIndices] /
 * [outDepths]; no allocation besides the result holder.
 */
fun cullAndDepthSortInstances(
    instanceData: FloatArray,
    count: Int,
    frustum: FrustumPlanes3D?,
    cameraX: Float,
    cameraY: Float,
    cameraZ: Float,
    tier: HardwareTier,
    export: Boolean,
    outIndices: IntArray,
    outDepths: FloatArray,
    radii: FloatArray? = null,
    uniformRadius: Float = 0f,
    thermalScale: Float = 1f,
): CullSortResult {
    val safeCount = count.coerceIn(0, instanceData.size / Particles3DKernel.INSTANCE_FLOATS)
    val writable = minOf(safeCount, outIndices.size, outDepths.size)
    val budget = ParticleBudgetPolicy.maxParticles(tier, export, thermalScale)
    val processed = minOf(writable, budget)
    val budgetClamped = writable - processed
    val camX = if (cameraX.isFinite()) cameraX else 0f
    val camY = if (cameraY.isFinite()) cameraY else 0f
    val camZ = if (cameraZ.isFinite()) cameraZ else 0f
    val safeUniformRadius = if (uniformRadius.isFinite()) uniformRadius.coerceAtLeast(0f) else 0f
    var culled = 0
    var visible = 0
    for (i in 0 until processed) {
        val base = i * Particles3DKernel.INSTANCE_FLOATS
        val x = instanceData[base]
        val y = instanceData[base + 1]
        val z = instanceData[base + 2]
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) {
            culled++
            continue
        }
        val radius =
            if (radii != null && i < radii.size) {
                val raw = radii[i]
                if (raw.isFinite()) raw.coerceAtLeast(0f) else 0f
            } else {
                safeUniformRadius
            }
        if (frustum != null && !frustum.isSphereVisible(x, y, z, radius)) {
            culled++
            continue
        }
        val dx = x - camX
        val dy = y - camY
        val dz = z - camZ
        val depth = dx * dx + dy * dy + dz * dz
        outIndices[visible] = i
        outDepths[visible] = if (depth.isFinite()) depth else Float.MAX_VALUE
        visible++
    }
    heapSortBackToFront(outIndices, outDepths, visible)
    return CullSortResult(visible, outIndices, culled, budgetClamped)
}

/** In-place heapsort of the parallel prefix: farthest first, ties by ascending index. */
private fun heapSortBackToFront(
    indices: IntArray,
    depths: FloatArray,
    count: Int,
) {
    for (start in count / 2 - 1 downTo 0) {
        siftDown(indices, depths, start, count)
    }
    for (end in count - 1 downTo 1) {
        swapEntries(indices, depths, 0, end)
        siftDown(indices, depths, 0, end)
    }
}

private fun siftDown(
    indices: IntArray,
    depths: FloatArray,
    root: Int,
    count: Int,
) {
    var parent = root
    while (true) {
        val left = parent * 2 + 1
        if (left >= count) return
        var largest = left
        val right = left + 1
        if (right < count && comesAfter(indices[right], depths[right], indices[left], depths[left])) {
            largest = right
        }
        if (!comesAfter(indices[largest], depths[largest], indices[parent], depths[parent])) return
        swapEntries(indices, depths, parent, largest)
        parent = largest
    }
}

/** Total order for the heap: nearer depths (and, on ties, larger indices) come later. */
private fun comesAfter(
    aIndex: Int,
    aDepth: Float,
    bIndex: Int,
    bDepth: Float,
): Boolean = aDepth < bDepth || (aDepth == bDepth && aIndex > bIndex)

private fun swapEntries(
    indices: IntArray,
    depths: FloatArray,
    a: Int,
    b: Int,
) {
    val index = indices[a]
    indices[a] = indices[b]
    indices[b] = index
    val depth = depths[a]
    depths[a] = depths[b]
    depths[b] = depth
}

/** Closed-form thin-lens depth-of-field math mirrored by the particle vertex shader. */
object AnalyticBokehDof {
    private const val FOCAL_MIN_MM = 10f
    private const val FOCAL_MAX_MM = 300f
    private const val FSTOP_MIN = 1.0f
    private const val FSTOP_MAX = 22f
    private const val DEFAULT_FSTOP = 2.8f
    private const val DEFAULT_FOCAL_MM = 50f
    private const val DEFAULT_SENSOR_MM = 24f
    private const val DEFAULT_VIEWPORT_PX = 1080f
    private const val DEFAULT_MAX_COC_PX = 48f
    private const val DEFAULT_FOCUS_M = 5f
    private const val MILLIMETERS_PER_METER = 0.001f

    /**
     * Circle of confusion in pixels for a [viewDepthMeters] sample. Every input
     * is finite-guarded before division; [maxCocPx] bounds the result.
     */
    fun circleOfConfusionPx(
        viewDepthMeters: Float,
        focusDistanceMeters: Float,
        apertureFStop: Float,
        focalLengthMm: Float = 50f,
        sensorHeightMm: Float = 24f,
        viewportHeightPx: Float = 1080f,
        maxCocPx: Float = 48f,
    ): Float {
        val safeFocalMm =
            if (focalLengthMm.isFinite()) focalLengthMm.coerceIn(FOCAL_MIN_MM, FOCAL_MAX_MM) else DEFAULT_FOCAL_MM
        val safeFStop = if (apertureFStop.isFinite()) apertureFStop.coerceIn(FSTOP_MIN, FSTOP_MAX) else DEFAULT_FSTOP
        val safeSensorH =
            if (sensorHeightMm.isFinite() && sensorHeightMm > 0.1f) sensorHeightMm else DEFAULT_SENSOR_MM
        val safeViewportH =
            if (viewportHeightPx.isFinite() && viewportHeightPx > 0f) viewportHeightPx else DEFAULT_VIEWPORT_PX
        val safeMaxCoc = if (maxCocPx.isFinite() && maxCocPx >= 0f) maxCocPx else DEFAULT_MAX_COC_PX
        val focalM = safeFocalMm * MILLIMETERS_PER_METER
        val sensorHM = safeSensorH * MILLIMETERS_PER_METER
        val focusM =
            (if (focusDistanceMeters.isFinite()) focusDistanceMeters else DEFAULT_FOCUS_M)
                .coerceAtLeast(focalM + 0.01f)
        val depthM = (if (viewDepthMeters.isFinite()) viewDepthMeters else focusM).coerceAtLeast(0.01f)
        val cocM = (focalM * focalM / (safeFStop * (focusM - focalM))) * abs(depthM - focusM) / depthM
        return (cocM * (safeViewportH / sensorHM)).coerceIn(0f, safeMaxCoc)
    }

    /** Energy-conserving alpha: spreads the same light over the widened CoC disc. */
    fun energyConservingAlpha(
        baseAlpha: Float,
        cocPx: Float,
        baseSizePx: Float,
    ): Float {
        val safeAlpha = if (baseAlpha.isFinite()) baseAlpha.coerceIn(0f, 1f) else 0f
        val safeCoc = if (cocPx.isFinite()) cocPx.coerceAtLeast(0f) else 0f
        val safeBase = if (baseSizePx.isFinite() && baseSizePx > 1e-3f) baseSizePx else 1e-3f
        val ratio = safeCoc / safeBase
        return (safeAlpha / (1f + ratio * ratio)).coerceIn(0f, 1f)
    }

    /** Sprite radius after defocus: base size plus the CoC blur radius. */
    fun effectiveRadiusPx(
        baseSizePx: Float,
        cocPx: Float,
    ): Float {
        val safeBase = if (baseSizePx.isFinite()) baseSizePx.coerceAtLeast(0f) else 0f
        val safeCoc = if (cocPx.isFinite()) cocPx.coerceAtLeast(0f) else 0f
        return safeBase + safeCoc
    }
}

/** Packs transform data into the 8-float-per-instance GLES3 layout consumed by [Particles3DKernel]. */
object InstanceBatchBuffer {
    private const val MATRIX_STRIDE = 16

    /**
     * Copies [count] instances from [transforms] into [out] (8 floats each).
     * [stride] is 8 (x, y, z, size, r, g, b, a) or 16 (column-major 4x4, taking
     * translation and a unit size/white color). [sortedIndices] reorders sources;
     * out-of-range indices and non-finite components are sanitized. Returns the
     * number of instances written.
     */
    fun pack(
        transforms: FloatArray,
        count: Int,
        out: FloatArray,
        sortedIndices: IntArray? = null,
        stride: Int = Particles3DKernel.INSTANCE_FLOATS,
    ): Int {
        val instanceFloats = Particles3DKernel.INSTANCE_FLOATS
        val safeStride = if (stride == MATRIX_STRIDE) MATRIX_STRIDE else instanceFloats
        val safeCount = count.coerceIn(0, transforms.size / safeStride)
        val maxOut = out.size / instanceFloats
        var written = 0
        for (i in 0 until safeCount) {
            if (written >= maxOut) break
            val source = resolveSourceIndex(sortedIndices, i, safeCount) ?: continue
            val src = source * safeStride
            val dst = written * instanceFloats
            if (safeStride == MATRIX_STRIDE) {
                out[dst] = finiteOrZero(transforms[src + 12])
                out[dst + 1] = finiteOrZero(transforms[src + 13])
                out[dst + 2] = finiteOrZero(transforms[src + 14])
                out[dst + 3] = 1f
                out[dst + 4] = 1f
                out[dst + 5] = 1f
                out[dst + 6] = 1f
                out[dst + 7] = 1f
            } else {
                for (channel in 0 until instanceFloats) {
                    out[dst + channel] = finiteOrZero(transforms[src + channel])
                }
            }
            written++
        }
        return written
    }

    private fun resolveSourceIndex(
        sortedIndices: IntArray?,
        position: Int,
        count: Int,
    ): Int? {
        if (sortedIndices == null) return position
        if (position >= sortedIndices.size) return null
        val source = sortedIndices[position]
        return if (source in 0 until count) source else null
    }

    private fun finiteOrZero(value: Float): Float = if (value.isFinite()) value else 0f
}
