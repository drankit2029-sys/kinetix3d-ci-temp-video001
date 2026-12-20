// Kinetix3D Studio — engine-ai: Subspace Warp Stabilizer (pure Kotlin/JVM).

package com.kinetix3d.ai

import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import kotlinx.coroutines.CancellationException
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/** Tunables for [VideoStabilizerEngine]. All bounds are validated on construction. */
data class StabilizerConfig(
    val gridCols: Int = 6,
    val gridRows: Int = 4,
    val gridMarginNorm: Float = 0.1f,
    val smoothingRadiusFrames: Int = 6,
    val strength: Float = 0.85f,
    val correctRollingShutter: Boolean = true,
    val minConfidence: Float = 0.25f,
    val viewportWidth: Int = 1920,
    val viewportHeight: Int = 1080,
) {
    init {
        require(gridCols >= 2) { "gridCols must be >= 2" }
        require(gridRows >= 2) { "gridRows must be >= 2" }
        require(gridMarginNorm in 0f..0.4f) { "gridMarginNorm must be in 0..0.4" }
        require(smoothingRadiusFrames >= 0) { "smoothingRadiusFrames must be >= 0" }
        require(strength in 0f..1f) { "strength must be in 0..1" }
        require(minConfidence in 0f..1f) { "minConfidence must be in 0..1" }
        require(viewportWidth > 0 && viewportHeight > 0) { "viewport must be positive" }
    }
}

/** Per-frame motion estimate and the stabilization correction applied to it. */
data class FrameMotionSample(
    val timeUs: Long,
    val dx: Float,
    val dy: Float,
    val dThetaRad: Float,
    val dScale: Float,
    val skewX: Float,
    val skewY: Float,
    val correctionDx: Float,
    val correctionDy: Float,
    val correctionThetaRad: Float,
    val correctionScale: Float,
    val confidence: Float,
)

/** Full stabilizer output: per-frame samples, crop factor and baked corner-pin curves. */
data class StabilizationResult(
    val samples: List<FrameMotionSample>,
    val autoCropScale: Float,
    val cornerPinCurves: CornerPinCurves,
    val averageConfidence: Float,
)

/**
 * Subspace Warp Stabilizer. Tracks an interior feature grid with
 * [PyramidalLkOpticalFlowTracker], fits a robust similarity + scanline skew,
 * smooths the accumulated trajectory and bakes the compensating CornerPin.
 */
class VideoStabilizerEngine(
    private val lkTracker: PyramidalLkOpticalFlowTracker = PyramidalLkOpticalFlowTracker(),
) {
    private class Correspondence(
        val u: Double,
        val v: Double,
        val du: Double,
        val dv: Double,
        val confidence: Double,
    )

    private class PairMotion(
        val dx: Double = 0.0,
        val dy: Double = 0.0,
        val theta: Double = 0.0,
        val scale: Double = 1.0,
        val skewX: Double = 0.0,
        val skewY: Double = 0.0,
        val confidence: Double = 0.0,
    )

    fun stabilize(
        frames: List<LumaFrameBuffer>,
        timestampsUs: List<Long>? = null,
        frameIntervalUs: Long = 33_333L,
        config: StabilizerConfig = StabilizerConfig(),
        shouldCancel: () -> Boolean = { false },
        onProgress: (completedFrames: Int, totalFrames: Int) -> Unit = { _, _ -> },
    ): StabilizationResult {
        if (shouldCancel()) throw CancellationException("Video stabilization cancelled")
        require(timestampsUs == null || timestampsUs.size == frames.size) {
            "timestampsUs size must match frames"
        }
        require(frameIntervalUs > 0L) { "frameIntervalUs must be > 0" }
        require(frames.all { it.width > 0 && it.height > 0 }) { "frame dimensions must be positive" }

        fun timeAt(i: Int): Long = timestampsUs?.get(i) ?: (i.toLong() * frameIntervalUs)

        if (frames.isEmpty()) {
            return StabilizationResult(emptyList(), 1f, zeroCornerPinCurves(listOf(0L)), 0f)
        }
        if (frames.size == 1) {
            val identity = identitySample(timeAt(0), confidence = 1f)
            return StabilizationResult(listOf(identity), 1f, zeroCornerPinCurves(listOf(timeAt(0))), 1f)
        }
        if (config.strength <= 0f) {
            val samples = frames.indices.map { identitySample(timeAt(it), confidence = 0f) }
            return StabilizationResult(samples, 1f, zeroCornerPinCurves(samples.map { it.timeUs }), 0f)
        }

        val seeds = seedGrid(config)
        val motions = ArrayList<PairMotion>(frames.size - 1)
        for (i in 1 until frames.size) {
            if (shouldCancel()) throw CancellationException("Video stabilization cancelled")
            val tracked = lkTracker.trackStep(frames[i - 1], frames[i], seeds)
            val pairs = buildCorrespondences(seeds, tracked, config.minConfidence)
            motions += fitPairMotion(pairs, config)
            onProgress(i, frames.size)
        }

        // Trajectory accumulation in normalized units (frame 0 at the origin).
        val n = frames.size
        val rawX = DoubleArray(n)
        val rawY = DoubleArray(n)
        val rawTheta = DoubleArray(n)
        val rawLogScale = DoubleArray(n)
        for (i in 1 until n) {
            val m = motions[i - 1]
            rawX[i] = rawX[i - 1] + m.dx
            rawY[i] = rawY[i - 1] + m.dy
            rawTheta[i] = rawTheta[i - 1] + m.theta
            rawLogScale[i] = rawLogScale[i - 1] + ln(m.scale)
        }
        val radius = config.smoothingRadiusFrames
        val smoothX = gaussianSmooth(rawX, radius)
        val smoothY = gaussianSmooth(rawY, radius)
        val smoothTheta = gaussianSmooth(rawTheta, radius)
        val smoothLogScale = gaussianSmooth(rawLogScale, radius)
        val strength = config.strength.toDouble()

        val corrections = ArrayList<DoubleArray>(n)
        for (i in 0 until n) {
            val corrDx = (smoothX[i] - rawX[i]) * strength
            val corrDy = (smoothY[i] - rawY[i]) * strength
            val corrTheta = (smoothTheta[i] - rawTheta[i]) * strength
            val corrScale = exp((smoothLogScale[i] - rawLogScale[i]) * strength).coerceIn(0.5, 2.0)
            val m = if (i == 0) null else motions[i - 1]
            val counterSkewX = -(m?.skewX ?: 0.0) * strength
            val counterSkewY = -(m?.skewY ?: 0.0) * strength
            corrections += doubleArrayOf(corrDx, corrDy, corrTheta, corrScale, counterSkewX, counterSkewY)
        }

        val crop = solveAutoCropScale(corrections)
        val quadSamples =
            (0 until n).map { i ->
                val c = corrections[i]
                PlanarTrackSample(
                    timeUs = timeAt(i),
                    quad = stabilizedQuad(c[0], c[1], c[2], c[3], c[4], c[5], crop.toDouble()),
                    homography3x3 = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f),
                    confidence = 1f,
                )
            }
        val cornerPin =
            PlanarHomographyTracker().bakeCornerPinCurves(
                samples = quadSamples,
                viewportWidth = config.viewportWidth,
                viewportHeight = config.viewportHeight,
            )

        val samples = ArrayList<FrameMotionSample>(n)
        for (i in 0 until n) {
            val m = if (i == 0) null else motions[i - 1]
            val c = corrections[i]
            samples +=
                FrameMotionSample(
                    timeUs = timeAt(i),
                    dx = finiteOrZero(m?.dx),
                    dy = finiteOrZero(m?.dy),
                    dThetaRad = finiteOrZero(m?.theta),
                    dScale = finiteOrDefault(m?.scale, 1.0),
                    skewX = finiteOrZero(m?.skewX),
                    skewY = finiteOrZero(m?.skewY),
                    correctionDx = finiteOrZero(c[0]),
                    correctionDy = finiteOrZero(c[1]),
                    correctionThetaRad = finiteOrZero(c[2]),
                    correctionScale = finiteOrDefault(c[3], 1.0),
                    confidence =
                        (m?.confidence ?: motions.firstOrNull()?.confidence ?: 1.0)
                            .toFloat()
                            .coerceIn(0f, 1f),
                )
        }
        val average =
            motions
                .map { it.confidence }
                .average()
                .takeIf { it.isFinite() }
                ?.toFloat() ?: 0f
        return StabilizationResult(samples, crop, cornerPin, average.coerceIn(0f, 1f))
    }

    private fun seedGrid(config: StabilizerConfig): List<TrackPoint> {
        val margin = config.gridMarginNorm.toDouble()
        val span = 1.0 - 2.0 * margin
        val cols = config.gridCols
        val rows = config.gridRows
        return buildList(cols * rows) {
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    val u = margin + span * c / (cols - 1).toDouble()
                    val v = margin + span * r / (rows - 1).toDouble()
                    add(TrackPoint(u.toFloat(), v.toFloat()))
                }
            }
        }
    }

    private fun buildCorrespondences(
        seeds: List<TrackPoint>,
        tracked: List<TrackPoint>,
        minConfidence: Float,
    ): List<Correspondence> {
        val out = ArrayList<Correspondence>(seeds.size)
        for (i in seeds.indices) {
            val src = seeds[i]
            val dst = tracked.getOrNull(i) ?: continue
            if (dst.confidence < minConfidence) continue
            if (!dst.x.isFinite() || !dst.y.isFinite()) continue
            val u = src.x.toDouble() - 0.5
            val v = src.y.toDouble() - 0.5
            val du = dst.x.toDouble() - src.x.toDouble()
            val dv = dst.y.toDouble() - src.y.toDouble()
            if (!du.isFinite() || !dv.isFinite()) continue
            out += Correspondence(u, v, du, dv, dst.confidence.toDouble())
        }
        return out
    }

    private fun fitPairMotion(
        pairs: List<Correspondence>,
        config: StabilizerConfig,
    ): PairMotion {
        if (pairs.size < 2) {
            return if (pairs.size == 1) {
                PairMotion(dx = pairs[0].du, dy = pairs[0].dv, confidence = pairs[0].confidence * 0.5)
            } else {
                PairMotion()
            }
        }
        var tx = 0.0
        var ty = 0.0
        var a = 0.0
        var b = 0.0
        var solved = false
        repeat(IRLS_ITERATIONS) {
            val ata = Array(4) { DoubleArray(4) }
            val atb = DoubleArray(4)
            val residuals = ArrayList<Double>(pairs.size)
            for (p in pairs) {
                val ru = p.du - (tx + a * p.u - b * p.v)
                val rv = p.dv - (ty + b * p.u + a * p.v)
                residuals += hypot(ru, rv)
            }
            val delta = huberDelta(residuals)
            for (p in pairs) {
                val ru = p.du - (tx + a * p.u - b * p.v)
                val rv = p.dv - (ty + b * p.u + a * p.v)
                val w = p.confidence * huberWeight(hypot(ru, rv), delta)
                accumulate(ata, atb, doubleArrayOf(1.0, 0.0, p.u, -p.v), w, p.du)
                accumulate(ata, atb, doubleArrayOf(0.0, 1.0, p.v, p.u), w, p.dv)
            }
            val solution = solveLinear(ata, atb) ?: return weightedFallback(pairs)
            tx = solution[0]
            ty = solution[1]
            a = solution[2]
            b = solution[3]
            solved = true
        }
        if (!solved || !listOf(tx, ty, a, b).all { it.isFinite() }) return weightedFallback(pairs)
        val scale = hypot(1.0 + a, b).coerceIn(0.5, 2.0)
        val theta = atan2(b, 1.0 + a)
        var skewX = 0.0
        var skewY = 0.0
        if (config.correctRollingShutter && pairs.size >= 4) {
            val resU = pairs.map { it.du - (tx + a * it.u - b * it.v) }
            val resV = pairs.map { it.dv - (ty + b * it.u + a * it.v) }
            skewX = fitScanlineSlope(pairs, resU).coerceIn(-0.25, 0.25)
            skewY = fitScanlineSlope(pairs, resV).coerceIn(-0.25, 0.25)
        }
        val confidence = pairs.map { it.confidence }.average().coerceIn(0.0, 1.0)
        return PairMotion(
            dx = tx,
            dy = ty,
            theta = theta,
            scale = scale,
            skewX = skewX,
            skewY = skewY,
            confidence = confidence,
        )
    }

    /** Huber IRLS slope+c intercept of [values] against the scanline offset v. */
    private fun fitScanlineSlope(
        pairs: List<Correspondence>,
        values: List<Double>,
    ): Double {
        var slope = 0.0
        var intercept = values.average()
        repeat(IRLS_ITERATIONS) {
            val ata = Array(2) { DoubleArray(2) }
            val atb = DoubleArray(2)
            val residuals = pairs.indices.map { abs(values[it] - (slope * clampScanline(pairs[it].v) + intercept)) }
            val delta = huberDelta(residuals)
            for (i in pairs.indices) {
                val v = clampScanline(pairs[i].v)
                val w = pairs[i].confidence * huberWeight(abs(values[i] - (slope * v + intercept)), delta)
                accumulate(ata, atb, doubleArrayOf(v, 1.0), w, values[i])
            }
            val solution = solveLinear(ata, atb) ?: return slope
            slope = solution[0]
            intercept = solution[1]
        }
        return if (slope.isFinite()) slope else 0.0
    }

    private fun clampScanline(v: Double): Double = v.coerceIn(-0.25, 0.25)

    private fun weightedFallback(pairs: List<Correspondence>): PairMotion {
        val total = pairs.sumOf { it.confidence }.coerceAtLeast(1e-6)
        val tx = pairs.sumOf { it.du * it.confidence } / total
        val ty = pairs.sumOf { it.dv * it.confidence } / total
        val confidence = if (pairs.size < 2) 0.0 else pairs.map { it.confidence }.average()
        return PairMotion(dx = tx, dy = ty, confidence = confidence)
    }

    private fun huberDelta(residuals: List<Double>): Double {
        if (residuals.isEmpty()) return HUBER_DELTA_FLOOR
        val sorted = residuals.sorted()
        val median = sorted[sorted.size / 2]
        val mad = residuals.map { abs(it - median) }.sorted()[residuals.size / 2]
        return max(HUBER_DELTA_FLOOR, 1.4826 * mad).coerceAtMost(0.05)
    }

    private fun huberWeight(
        residual: Double,
        delta: Double,
    ): Double {
        if (!residual.isFinite()) return 0.0
        return if (residual <= delta) 1.0 else delta / residual
    }

    private fun accumulate(
        ata: Array<DoubleArray>,
        atb: DoubleArray,
        row: DoubleArray,
        weight: Double,
        target: Double,
    ) {
        for (r in row.indices) {
            for (c in row.indices) ata[r][c] += weight * row[r] * row[c]
            atb[r] += weight * row[r] * target
        }
    }

    /** Gaussian elimination with partial pivoting; null on singular systems. */
    private fun solveLinear(
        matrix: Array<DoubleArray>,
        rhs: DoubleArray,
    ): DoubleArray? {
        val n = rhs.size
        val m = Array(n) { matrix[it].copyOf() }
        val y = rhs.copyOf()
        for (col in 0 until n) {
            var pivot = col
            for (r in col + 1 until n) if (abs(m[r][col]) > abs(m[pivot][col])) pivot = r
            if (abs(m[pivot][col]) < 1e-12) return null
            if (pivot != col) {
                val tmp = m[col]
                m[col] = m[pivot]
                m[pivot] = tmp
                val t = y[col]
                y[col] = y[pivot]
                y[pivot] = t
            }
            for (r in col + 1 until n) {
                val factor = m[r][col] / m[col][col]
                if (factor == 0.0) continue
                for (c in col until n) m[r][c] -= factor * m[col][c]
                y[r] -= factor * y[col]
            }
        }
        val x = DoubleArray(n)
        for (r in n - 1 downTo 0) {
            var sum = y[r]
            for (c in r + 1 until n) sum -= m[r][c] * x[c]
            x[r] = sum / m[r][r]
            if (!x[r].isFinite()) return null
        }
        return x
    }

    private fun gaussianSmooth(
        values: DoubleArray,
        radius: Int,
    ): DoubleArray {
        if (radius <= 0 || values.isEmpty()) return values.copyOf()
        val sigma = max(1.0, radius.toDouble())
        val weights = DoubleArray(radius + 1) { k -> exp(-0.5 * (k / sigma).pow(2)) }
        return DoubleArray(values.size) { i ->
            var sum = 0.0
            var weightSum = 0.0
            for (k in -radius..radius) {
                val j = i + k
                if (j in values.indices) {
                    val w = weights[abs(k)]
                    sum += values[j] * w
                    weightSum += w
                }
            }
            if (weightSum > 0.0) sum / weightSum else values[i]
        }
    }

    /** Minimal crop in [1, 1.5] keeping every warped corner inside the source frame. */
    private fun solveAutoCropScale(corrections: List<DoubleArray>): Float {
        var required = 1.0
        for (c in corrections) {
            if (warpedCornersInside(c, 1.0)) continue
            var lo = 1.0
            var hi = MAX_AUTO_CROP.toDouble()
            if (warpedCornersInside(c, hi)) {
                repeat(BISECTION_STEPS) {
                    val mid = (lo + hi) / 2.0
                    if (warpedCornersInside(c, mid)) hi = mid else lo = mid
                }
                required = max(required, hi)
            } else {
                required = MAX_AUTO_CROP.toDouble()
            }
        }
        return required.coerceIn(1.0, MAX_AUTO_CROP.toDouble()).toFloat().let { if (it.isFinite()) it else 1f }
    }

    private val unitCorners = listOf(0.0 to 0.0, 1.0 to 0.0, 1.0 to 1.0, 0.0 to 1.0)

    private fun warpedCornersInside(
        c: DoubleArray,
        crop: Double,
    ): Boolean {
        val cosT = cos(c[2]) * c[3]
        val sinT = sin(c[2]) * c[3]
        for ((cx, cy) in unitCorners) {
            val u = (cx - 0.5) / crop
            val v = (cy - 0.5) / crop
            val x = 0.5 + cosT * u - sinT * v + c[0] + c[4] * v
            val y = 0.5 + sinT * u + cosT * v + c[1] + c[5] * v
            if (x < -1e-4 || x > 1.0 + 1e-4 || y < -1e-4 || y > 1.0 + 1e-4) return false
        }
        return true
    }

    private fun stabilizedQuad(
        dx: Double,
        dy: Double,
        theta: Double,
        scale: Double,
        skewX: Double,
        skewY: Double,
        crop: Double,
    ): PlanarQuad {
        val cosT = cos(theta) * scale
        val sinT = sin(theta) * scale

        fun map(
            cx: Double,
            cy: Double,
        ): Pair<Float, Float> {
            val u = (cx - 0.5) / crop
            val v = (cy - 0.5) / crop
            val x = 0.5 + cosT * u - sinT * v + dx + skewX * v
            val y = 0.5 + sinT * u + cosT * v + dy + skewY * v
            return finiteOrZero(x).toFloat() to finiteOrZero(y).toFloat()
        }
        val tl = map(0.0, 0.0)
        val tr = map(1.0, 0.0)
        val br = map(1.0, 1.0)
        val bl = map(0.0, 1.0)
        return PlanarQuad(
            tlX = tl.first,
            tlY = tl.second,
            trX = tr.first,
            trY = tr.second,
            brX = br.first,
            brY = br.second,
            blX = bl.first,
            blY = bl.second,
        )
    }

    private fun zeroCornerPinCurves(timesUs: List<Long>): CornerPinCurves {
        val times = timesUs.ifEmpty { listOf(0L) }.distinct().sorted()

        fun curve() = KeyframeCurve(times.map { Keyframe(it, 0f) })
        return CornerPinCurves(curve(), curve(), curve(), curve(), curve(), curve(), curve(), curve())
    }

    private fun identitySample(
        timeUs: Long,
        confidence: Float,
    ): FrameMotionSample =
        FrameMotionSample(
            timeUs = timeUs,
            dx = 0f,
            dy = 0f,
            dThetaRad = 0f,
            dScale = 1f,
            skewX = 0f,
            skewY = 0f,
            correctionDx = 0f,
            correctionDy = 0f,
            correctionThetaRad = 0f,
            correctionScale = 1f,
            confidence = confidence,
        )

    private fun finiteOrZero(value: Double?): Float = if (value != null && value.isFinite()) value.toFloat() else 0f

    private fun finiteOrDefault(
        value: Double?,
        fallback: Double,
    ): Float = if (value != null && value.isFinite()) value.toFloat() else fallback.toFloat()

    private companion object {
        const val IRLS_ITERATIONS = 4
        const val HUBER_DELTA_FLOOR = 1e-4
        const val MAX_AUTO_CROP = 1.5f
        const val BISECTION_STEPS = 18
    }
}
