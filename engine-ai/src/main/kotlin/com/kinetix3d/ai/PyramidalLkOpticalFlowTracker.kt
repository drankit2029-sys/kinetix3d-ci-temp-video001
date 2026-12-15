/*
 * Kinetix3D Studio — engine-ai
 * Multi-scale pyramidal Lucas-Kanade sparse optical flow (pure Kotlin/JVM).
 */

package com.kinetix3d.ai

import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A point in normalized [0, 1] top-down image coordinates (y = 0 is the top row). */
data class TrackPoint(
    val x: Float,
    val y: Float,
    val confidence: Float = 1f,
)

/** One tracked position of a point at [timeUs], in normalized top-down coordinates. */
data class PointTrackSample(
    val timeUs: Long,
    val x: Float,
    val y: Float,
    val confidence: Float,
)

/** A single-point track: per-frame samples plus the count of frames where the point was lost. */
data class PointTrackResult(
    val samples: List<PointTrackSample>,
    val lostFrameCount: Int,
)

/**
 * 3-level pyramidal Lucas-Kanade tracker over [LumaFrameBuffer] inputs
 * (<= 320x180). Each pyramid level stores luma plus central-difference
 * gradients; a 320x180 three-level pyramid (320x180, 160x90, 80x45) uses
 * 302,400 B of Float luma per frame, ~605 KB for two pyramids.
 */
class PyramidalLkOpticalFlowTracker {
    internal var pyramidsBuiltForTest: Int = 0
        private set

    private class PyramidLevel(
        val width: Int,
        val height: Int,
        val pixels: FloatArray,
        val gradX: FloatArray,
        val gradY: FloatArray,
    )

    private data class TrackCoreResult(
        val xNorm: Float,
        val yNorm: Float,
        val confidence: Float,
    )

    private data class LevelResult(
        val x: Float,
        val y: Float,
        val valid: Boolean,
        val minEigenvalue: Float,
        val residual: Float,
    )

    /**
     * Tracks [points] from [prev] to [curr] with a forward-backward
     * consistency check. Degenerate (textureless) patches and points whose
     * forward-backward error exceeds [FB_ERROR_THRESHOLD_PX] come back with
     * reduced confidence; returned coordinates are clamped to [0, 1].
     */
    fun trackStep(
        prev: LumaFrameBuffer,
        curr: LumaFrameBuffer,
        points: List<TrackPoint>,
    ): List<TrackPoint> {
        if (points.isEmpty()) return emptyList()
        return trackStepWithPyramids(buildPyramid(prev), buildPyramid(curr), points)
    }

    private fun trackStepWithPyramids(
        prevPyramid: List<PyramidLevel>,
        currPyramid: List<PyramidLevel>,
        points: List<TrackPoint>,
    ): List<TrackPoint> {
        if (points.isEmpty()) return emptyList()
        val srcW = prevPyramid.first().width
        val srcH = prevPyramid.first().height
        val dstW = currPyramid.first().width
        val dstH = currPyramid.first().height
        return points.map { point ->
            val srcX = clampNormalized(point.x)
            val srcY = clampNormalized(point.y)
            val forward = trackWithPyramids(prevPyramid, currPyramid, srcX, srcY)
            if (forward.confidence <= 0f) {
                return@map TrackPoint(srcX, srcY, confidence = 0f)
            }
            val backward = trackWithPyramids(currPyramid, prevPyramid, forward.xNorm, forward.yNorm)
            val fbDxPx = (backward.xNorm - srcX) * (srcW - 1).coerceAtLeast(1)
            val fbDyPx = (backward.yNorm - srcY) * (srcH - 1).coerceAtLeast(1)
            val fbErrorPx = hypot(fbDxPx, fbDyPx)
            var confidence = forward.confidence
            var outX = forward.xNorm
            var outY = forward.yNorm
            if (fbErrorPx > FB_ERROR_THRESHOLD_PX) {
                val scale = fbConfidenceScale(fbErrorPx)
                confidence *= scale
                // Clamp the displacement toward the source point to stop drift.
                val dispXPx = (outX - srcX) * (dstW - 1).coerceAtLeast(1)
                val dispYPx = (outY - srcY) * (dstH - 1).coerceAtLeast(1)
                val dispPx = hypot(dispXPx, dispYPx)
                if (dispPx > 0f) {
                    val clamped = min(dispPx, dispPx * scale + FB_ERROR_THRESHOLD_PX)
                    val keep = clamped / dispPx
                    outX = srcX + dispXPx * keep / (dstW - 1).coerceAtLeast(1)
                    outY = srcY + dispYPx * keep / (dstH - 1).coerceAtLeast(1)
                }
            }
            TrackPoint(
                x = clampNormalized(outX),
                y = clampNormalized(outY),
                confidence = confidence.coerceIn(0f, 1f).takeIf(Float::isFinite) ?: 0f,
            )
        }
    }

    /**
     * Tracks a single [seedPoint] through [frames]. The sample at index 0 is
     * the seed itself; every later frame is tracked from its predecessor and
     * a frame counts as lost when confidence drops below [LOW_CONFIDENCE].
     * While lost, tracking re-acquires against the last good pyramid and
     * position so an occluded intermediate frame is never used as the LK
     * template; the current pyramid carries forward as the next previous one.
     */
    fun trackSequence(
        frames: List<LumaFrameBuffer>,
        seedPoint: TrackPoint,
        timestampsUs: List<Long>? = null,
        frameIntervalUs: Long = 33_333L,
    ): PointTrackResult {
        if (frames.isEmpty()) return PointTrackResult(emptyList(), lostFrameCount = 0)
        require(timestampsUs == null || timestampsUs.size == frames.size) {
            "timestampsUs size ${timestampsUs?.size} != frames size ${frames.size}"
        }

        fun timeAt(index: Int): Long = timestampsUs?.get(index) ?: index.toLong() * frameIntervalUs
        val seedX = clampNormalized(seedPoint.x)
        val seedY = clampNormalized(seedPoint.y)
        val samples = ArrayList<PointTrackSample>(frames.size)
        samples += PointTrackSample(timeAt(0), seedX, seedY, seedPoint.confidence.coerceIn(0f, 1f))
        var lost = 0
        var current = TrackPoint(seedX, seedY, seedPoint.confidence)
        var lastGoodPoint = current
        var prevPyramid = buildPyramid(frames[0])
        var lastGoodPyramid = prevPyramid
        var wasLost = false
        for (index in 1 until frames.size) {
            val currPyramid = buildPyramid(frames[index])
            var tracked =
                if (wasLost) {
                    trackStepWithPyramids(lastGoodPyramid, currPyramid, listOf(lastGoodPoint)).single()
                } else {
                    trackStepWithPyramids(prevPyramid, currPyramid, listOf(current)).single()
                }
            if (!wasLost && tracked.confidence < LOW_CONFIDENCE && prevPyramid !== lastGoodPyramid) {
                tracked = trackStepWithPyramids(lastGoodPyramid, currPyramid, listOf(lastGoodPoint)).single()
            }
            if (tracked.confidence < LOW_CONFIDENCE) {
                lost++
                wasLost = true
                samples += PointTrackSample(timeAt(index), lastGoodPoint.x, lastGoodPoint.y, tracked.confidence)
            } else {
                current = tracked
                lastGoodPoint = tracked
                lastGoodPyramid = currPyramid
                wasLost = false
                samples += PointTrackSample(timeAt(index), tracked.x, tracked.y, tracked.confidence)
            }
            prevPyramid = currPyramid
        }
        return PointTrackResult(samples, lost)
    }

    /**
     * Bakes a point track into Y-up `kinetix.corner-pin` Excel-style offset
     * curves: `dxCornerPin = (x - anchorX) / aspect`,
     * `dyCornerPin = anchorY - y`, where aspect = viewportHeight /
     * viewportWidth. The anchor defaults to the first sample. Applying the
     * pair uniformly to the corner-pin channels moves the rendered clip
     * with the tracked point. Times are strictly increasing; samples whose
     * offset moves less than [minDeltaNorm] from the last kept keyframe
     * (other than the final sample) are deduplicated.
     */
    fun bakeCornerPinTranslationCurves(
        track: PointTrackResult,
        viewportWidth: Int = 1920,
        viewportHeight: Int = 1080,
        minDeltaNorm: Float = 0.0005f,
        anchorX: Float? = null,
        anchorY: Float? = null,
    ): Pair<KeyframeCurve<Float>, KeyframeCurve<Float>> {
        val aspect =
            if (viewportWidth > 0 && viewportHeight > 0) {
                viewportHeight.toFloat() / viewportWidth.toFloat()
            } else {
                1080f / 1920f
            }.takeIf { it.isFinite() && it > 0f } ?: (1080f / 1920f)
        val usable =
            track.samples
                .filter { it.x.isFinite() && it.y.isFinite() }
                .sortedBy { it.timeUs }
        if (usable.isEmpty()) {
            return KeyframeCurve<Float>(emptyList()) to KeyframeCurve<Float>(emptyList())
        }
        val ax = (anchorX ?: usable.first().x).takeIf(Float::isFinite) ?: usable.first().x
        val ay = (anchorY ?: usable.first().y).takeIf(Float::isFinite) ?: usable.first().y
        // Collapse duplicate timestamps (keep the later sample) so times stay strict.
        val dedupedTimes = ArrayList<PointTrackSample>(usable.size)
        for (sample in usable) {
            if (dedupedTimes.isNotEmpty() && dedupedTimes.last().timeUs == sample.timeUs) {
                dedupedTimes[dedupedTimes.lastIndex] = sample
            } else {
                dedupedTimes += sample
            }
        }
        val dxKeys = ArrayList<Keyframe<Float>>(dedupedTimes.size)
        val dyKeys = ArrayList<Keyframe<Float>>(dedupedTimes.size)
        dedupedTimes.forEachIndexed { index, sample ->
            val dx = (sample.x - ax) / aspect
            val dy = ay - sample.y
            val isLast = index == dedupedTimes.lastIndex
            if (!isLast && dxKeys.isNotEmpty()) {
                val move = hypot(dx - dxKeys.last().value, dy - dyKeys.last().value)
                if (move < minDeltaNorm) return@forEachIndexed
            }
            dxKeys += Keyframe(sample.timeUs, dx)
            dyKeys += Keyframe(sample.timeUs, dy)
        }
        return KeyframeCurve(dxKeys) to KeyframeCurve(dyKeys)
    }

    private fun trackWithPyramids(
        srcPyramid: List<PyramidLevel>,
        dstPyramid: List<PyramidLevel>,
        srcXNorm: Float,
        srcYNorm: Float,
    ): TrackCoreResult {
        val srcW = srcPyramid.first().width
        val srcH = srcPyramid.first().height
        val dstW = dstPyramid.first().width
        val dstH = dstPyramid.first().height
        val levels = min(srcPyramid.size, dstPyramid.size)
        if (levels == 0 || srcW <= 1 || srcH <= 1 || dstW <= 1 || dstH <= 1) {
            return TrackCoreResult(srcXNorm, srcYNorm, confidence = 0f)
        }
        val srcPx = srcXNorm * (srcW - 1)
        val srcPy = srcYNorm * (srcH - 1)
        var guessX = srcXNorm * (dstPyramid[levels - 1].width - 1)
        var guessY = srcYNorm * (dstPyramid[levels - 1].height - 1)
        var result: LevelResult? = null
        for (levelIndex in levels - 1 downTo 0) {
            val srcLevel = srcPyramid[levelIndex]
            val dstLevel = dstPyramid[levelIndex]
            // Map the source point and the running guess into this level.
            val levelSrcX = if (srcW > 1) srcPx * (srcLevel.width - 1) / (srcW - 1) else 0f
            val levelSrcY = if (srcH > 1) srcPy * (srcLevel.height - 1) / (srcH - 1) else 0f
            if (levelIndex < levels - 1) {
                val finer = dstPyramid[levelIndex]
                val coarser = dstPyramid[levelIndex + 1]
                guessX = if (coarser.width > 1) guessX * (finer.width - 1) / (coarser.width - 1) else 0f
                guessY = if (coarser.height > 1) guessY * (finer.height - 1) / (coarser.height - 1) else 0f
            }
            result = trackLevel(srcLevel, dstLevel, levelSrcX, levelSrcY, guessX, guessY)
            guessX = result.x
            guessY = result.y
        }
        val final = result ?: return TrackCoreResult(srcXNorm, srcYNorm, confidence = 0f)
        if (!final.valid) return TrackCoreResult(srcXNorm, srcYNorm, confidence = 0f)
        val eigenConfidence = final.minEigenvalue / (final.minEigenvalue + 4f)
        val residualConfidence = 1f / (1f + final.residual / 25f)
        val confidence = (eigenConfidence * residualConfidence).coerceIn(0f, 1f)
        val xNorm = if (dstW > 1) final.x / (dstW - 1) else 0f
        val yNorm = if (dstH > 1) final.y / (dstH - 1) else 0f
        return TrackCoreResult(clampNormalized(xNorm), clampNormalized(yNorm), confidence)
    }

    private fun trackLevel(
        src: PyramidLevel,
        dst: PyramidLevel,
        srcX: Float,
        srcY: Float,
        guessXIn: Float,
        guessYIn: Float,
    ): LevelResult {
        var gx = guessXIn.coerceIn(0f, (dst.width - 1).coerceAtLeast(0).toFloat())
        var gy = guessYIn.coerceIn(0f, (dst.height - 1).coerceAtLeast(0).toFloat())
        var minEigenvalue = 0f
        var valid = true
        val maxX = (dst.width - 1).coerceAtLeast(0).toFloat()
        val maxY = (dst.height - 1).coerceAtLeast(0).toFloat()
        for (iteration in 0 until MAX_ITERATIONS) {
            var gxx = 0f
            var gxy = 0f
            var gyy = 0f
            var bx = 0f
            var by = 0f
            for (wy in -WIN_RADIUS..WIN_RADIUS) {
                for (wx in -WIN_RADIUS..WIN_RADIUS) {
                    val sampleSrcX = srcX + wx
                    val sampleSrcY = srcY + wy
                    val sampleDstX = gx + wx
                    val sampleDstY = gy + wy
                    val pv = bilinear(src.pixels, src.width, src.height, sampleSrcX, sampleSrcY)
                    val cv = bilinear(dst.pixels, dst.width, dst.height, sampleDstX, sampleDstY)
                    val ix = bilinear(dst.gradX, dst.width, dst.height, sampleDstX, sampleDstY)
                    val iy = bilinear(dst.gradY, dst.width, dst.height, sampleDstX, sampleDstY)
                    val it = cv - pv
                    gxx += ix * ix
                    gxy += ix * iy
                    gyy += iy * iy
                    bx -= ix * it
                    by -= iy * it
                }
            }
            val det = gxx * gyy - gxy * gxy
            val trace = gxx + gyy
            val discriminant = max(0f, trace * trace - 4f * det)
            minEigenvalue = (trace - sqrt(discriminant)) / 2f
            if (!det.isFinite() || !gxx.isFinite() || !gyy.isFinite() ||
                det < MIN_DET || minEigenvalue < MIN_EIGENVALUE
            ) {
                valid = false
                break
            }
            var stepX = (gyy * bx - gxy * by) / det
            var stepY = (-gxy * bx + gxx * by) / det
            if (!stepX.isFinite() || !stepY.isFinite()) {
                valid = false
                break
            }
            // Bound a single Gauss-Newton step so a bad patch cannot jump away.
            val stepMag = hypot(stepX, stepY)
            val maxStep = (2 * WIN_RADIUS).toFloat()
            if (stepMag > maxStep && stepMag > 0f) {
                val scale = maxStep / stepMag
                stepX *= scale
                stepY *= scale
            }
            gx = (gx + stepX).coerceIn(0f, maxX)
            gy = (gy + stepY).coerceIn(0f, maxY)
            if (hypot(stepX, stepY) < CONVERGENCE_EPSILON_PX) break
        }
        var residualSum = 0f
        var residualCount = 0
        for (wy in -WIN_RADIUS..WIN_RADIUS) {
            for (wx in -WIN_RADIUS..WIN_RADIUS) {
                val pv = bilinear(src.pixels, src.width, src.height, srcX + wx, srcY + wy)
                val cv = bilinear(dst.pixels, dst.width, dst.height, gx + wx, gy + wy)
                residualSum += abs(cv - pv)
                residualCount++
            }
        }
        val residual = if (residualCount > 0) residualSum / residualCount else Float.POSITIVE_INFINITY
        return LevelResult(gx, gy, valid, minEigenvalue.coerceAtLeast(0f), residual)
    }

    private fun buildPyramid(frame: LumaFrameBuffer): List<PyramidLevel> {
        pyramidsBuiltForTest++
        val levels = ArrayList<PyramidLevel>(LEVELS)
        var width = frame.width
        var height = frame.height
        var pixels = FloatArray(width * height) { index -> (frame.lumaBytes[index].toInt() and 0xFF).toFloat() }
        levels += makeLevel(width, height, pixels)
        while (levels.size < LEVELS && width >= MIN_PYRAMID_EDGE && height >= MIN_PYRAMID_EDGE) {
            val nextW = max(1, width / 2)
            val nextH = max(1, height / 2)
            pixels = downsample(pixels, width, height, nextW, nextH)
            width = nextW
            height = nextH
            levels += makeLevel(width, height, pixels)
        }
        return levels
    }

    private fun makeLevel(
        width: Int,
        height: Int,
        pixels: FloatArray,
    ): PyramidLevel {
        val gradX = FloatArray(width * height)
        val gradY = FloatArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val xm = (x - 1).coerceAtLeast(0)
                val xp = (x + 1).coerceAtMost(width - 1)
                val ym = (y - 1).coerceAtLeast(0)
                val yp = (y + 1).coerceAtMost(height - 1)
                val i = y * width + x
                gradX[i] = (pixels[y * width + xp] - pixels[y * width + xm]) / 2f
                gradY[i] = (pixels[yp * width + x] - pixels[ym * width + x]) / 2f
            }
        }
        return PyramidLevel(width, height, pixels, gradX, gradY)
    }

    /** Separable [1, 2, 1] / 4 downsampling, output pixel x centred on input 2x. */
    private fun downsample(
        src: FloatArray,
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int,
    ): FloatArray {
        val dst = FloatArray(dstW * dstH)
        for (y in 0 until dstH) {
            val cy = 2 * y
            for (x in 0 until dstW) {
                val cx = 2 * x
                var sum = 0f
                for (ky in -1..1) {
                    val wy = if (ky == 0) 2f else 1f
                    val sy = (cy + ky).coerceIn(0, srcH - 1)
                    for (kx in -1..1) {
                        val wx = if (kx == 0) 2f else 1f
                        val sx = (cx + kx).coerceIn(0, srcW - 1)
                        sum += wx * wy * src[sy * srcW + sx]
                    }
                }
                dst[y * dstW + x] = sum / 16f
            }
        }
        return dst
    }

    private fun bilinear(
        values: FloatArray,
        width: Int,
        height: Int,
        x: Float,
        y: Float,
    ): Float {
        if (values.isEmpty() || width <= 0 || height <= 0) return 0f
        val cx = x.coerceIn(0f, (width - 1).coerceAtLeast(0).toFloat())
        val cy = y.coerceIn(0f, (height - 1).coerceAtLeast(0).toFloat())
        val x0 = floor(cx).toInt().coerceIn(0, width - 1)
        val y0 = floor(cy).toInt().coerceIn(0, height - 1)
        val x1 = min(x0 + 1, width - 1)
        val y1 = min(y0 + 1, height - 1)
        val fx = cx - x0
        val fy = cy - y0
        val top = values[y0 * width + x0] * (1f - fx) + values[y0 * width + x1] * fx
        val bottom = values[y1 * width + x0] * (1f - fx) + values[y1 * width + x1] * fx
        return top * (1f - fy) + bottom * fy
    }

    private fun clampNormalized(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

    companion object {
        const val LEVELS: Int = 3
        const val WIN_RADIUS: Int = 3
        const val MAX_ITERATIONS: Int = 8
        const val CONVERGENCE_EPSILON_PX: Float = 0.02f
        const val FB_ERROR_THRESHOLD_PX: Float = 2.5f
        const val MIN_DET: Float = 1e-4f
        const val MIN_EIGENVALUE: Float = 0.5f
        const val LOW_CONFIDENCE: Float = 0.25f
        private const val MIN_PYRAMID_EDGE: Int = 8

        /** Confidence decay shaped by a forward-backward error in pixels. */
        fun fbConfidenceScale(fbErrorPx: Float): Float {
            if (!fbErrorPx.isFinite() || fbErrorPx <= FB_ERROR_THRESHOLD_PX) return 1f
            return (FB_ERROR_THRESHOLD_PX / fbErrorPx).coerceIn(0f, 1f)
        }
    }
}
