/*
 * Kinetix3D Studio — engine-ai
 * Four-point planar tracker: pyramidal LK seeds + Hartley-normalized DLT
 * homography, baked to Y-up `kinetix.corner-pin` offset curves (pure JVM).
 */

package com.kinetix3d.ai

import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/** A quad in normalized [0, 1] top-down image coordinates (y = 0 is the top row). */
data class PlanarQuad(
    val tlX: Float,
    val tlY: Float,
    val trX: Float,
    val trY: Float,
    val brX: Float,
    val brY: Float,
    val blX: Float,
    val blY: Float,
)

/** One tracked quad at [timeUs] with its 3x3 homography (row-major, h33 = 1 when finite). */
data class PlanarTrackSample(
    val timeUs: Long,
    val quad: PlanarQuad,
    val homography3x3: FloatArray,
    val confidence: Float,
) {
    override fun equals(other: Any?): Boolean =
        this === other || (
            other is PlanarTrackSample &&
                timeUs == other.timeUs &&
                quad == other.quad &&
                confidence == other.confidence &&
                homography3x3.contentEquals(other.homography3x3)
        )

    override fun hashCode(): Int {
        var r = timeUs.hashCode()
        r = 31 * r + quad.hashCode()
        r = 31 * r + homography3x3.contentHashCode()
        r = 31 * r + confidence.hashCode()
        return r
    }
}

/** The eight Y-up `kinetix.corner-pin` offset curves (one per GL corner coordinate). */
data class CornerPinCurves(
    val tlX: KeyframeCurve<Float>,
    val tlY: KeyframeCurve<Float>,
    val trX: KeyframeCurve<Float>,
    val trY: KeyframeCurve<Float>,
    val brX: KeyframeCurve<Float>,
    val brY: KeyframeCurve<Float>,
    val blX: KeyframeCurve<Float>,
    val blY: KeyframeCurve<Float>,
)

/**
 * Tracks a planar quad between luma frames. Thirteen seed points (the four
 * corners plus a 3x3 interior grid) are tracked with
 * [PyramidalLkOpticalFlowTracker]; inliers (confidence >= 0.25) fit a
 * homography via Hartley-normalized DLT with one median-residual outlier
 * pass. Degenerate or flipped solves fall back to the median translation
 * of the inliers; with fewer than four inliers the previous quad is held
 * at confidence 0.
 */
class PlanarHomographyTracker(
    private val lkTracker: PyramidalLkOpticalFlowTracker = PyramidalLkOpticalFlowTracker(),
) {
    internal data class Correspondence(
        val srcX: Float,
        val srcY: Float,
        val dstX: Float,
        val dstY: Float,
        val confidence: Float,
    )

    fun trackStep(
        prev: LumaFrameBuffer,
        curr: LumaFrameBuffer,
        quad: PlanarQuad,
        timeUs: Long = 0L,
    ): PlanarTrackSample {
        requireQuadInBounds(quad)
        val seeds = seedPoints(quad)
        val tracked = lkTracker.trackStep(prev, curr, seeds)
        val inliers =
            seeds.indices.mapNotNull { index ->
                val dst = tracked[index]
                if (dst.confidence >= MIN_INLIER_CONFIDENCE) {
                    Correspondence(seeds[index].x, seeds[index].y, dst.x, dst.y, dst.confidence)
                } else {
                    null
                }
            }
        if (inliers.size < MIN_INLIERS) {
            return PlanarTrackSample(timeUs, quad, identityHomography(), confidence = 0f)
        }
        var active = inliers
        val ransac = if (active.size > MIN_INLIERS) solveHomographyRansac(active) else null
        if (ransac != null) active = ransac.second
        var homography = ransac?.first ?: solveHomography(active)
        if (homography != null && active.size >= OUTLIER_REJECTION_MIN_INLIERS) {
            val residuals = residuals(active, homography)
            val medianResidual = median(residuals)
            val threshold = maxOf(medianResidual * 3f, MIN_OUTLIER_THRESHOLD)
            val kept = active.filterIndexed { index, _ -> residuals[index] <= threshold }
            if (kept.size >= MIN_INLIERS && kept.size < active.size) {
                val refit = solveHomography(kept)
                if (refit != null) {
                    active = kept
                    homography = refit
                }
            }
        }
        val averageConfidence = active.map { it.confidence }.average().toFloat()
        if (homography != null && homography.all(Float::isFinite)) {
            val cx = (quad.tlX + quad.trX + quad.brX + quad.blX) * 0.25f
            val cy = (quad.tlY + quad.trY + quad.brY + quad.blY) * 0.25f
            val jacDet = projectiveJacobianDet(homography, cx, cy)
            val projected = projectQuad(homography, quad)
            if (jacDet.isFinite() && jacDet > MIN_JACOBIAN_DET && projected != null) {
                val clamped = clampQuad(projected)
                if (isConvexPositive(clamped)) {
                    val medianResidual = median(residuals(active, homography))
                    val factor = 1f / (1f + medianResidual * 50f)
                    val confidence = (averageConfidence * factor).coerceIn(0f, 1f)
                    return PlanarTrackSample(timeUs, clamped, homography, confidence)
                }
            }
        }
        // Degenerate / flipped solve: translation-only median displacement.
        return translationFallback(timeUs, quad, active, averageConfidence)
    }

    // Translation fallback: hold the previous convex quad when clamping collapses it.
    internal fun translationFallback(
        timeUs: Long,
        quad: PlanarQuad,
        active: List<Correspondence>,
        averageConfidence: Float,
    ): PlanarTrackSample {
        val medianDx = median(active.map { it.dstX - it.srcX })
        val medianDy = median(active.map { it.dstY - it.srcY })
        val translated =
            clampQuad(
                PlanarQuad(
                    tlX = quad.tlX + medianDx,
                    tlY = quad.tlY + medianDy,
                    trX = quad.trX + medianDx,
                    trY = quad.trY + medianDy,
                    brX = quad.brX + medianDx,
                    brY = quad.brY + medianDy,
                    blX = quad.blX + medianDx,
                    blY = quad.blY + medianDy,
                ),
            )
        if (isConvexPositive(quad) && !isConvexPositive(translated)) {
            return PlanarTrackSample(timeUs, quad, identityHomography(), confidence = 0f)
        }
        val translation = floatArrayOf(1f, 0f, medianDx, 0f, 1f, medianDy, 0f, 0f, 1f)
        val confidence = (averageConfidence * FALLBACK_CONFIDENCE_FACTOR).coerceIn(0f, 1f)
        return PlanarTrackSample(timeUs, translated, translation, confidence)
    }

    /**
     * Tracks [initialQuad] through [frames], returning one sample per frame
     * after the first (or a single identity sample for a one-frame input).
     */
    fun trackSequence(
        frames: List<LumaFrameBuffer>,
        initialQuad: PlanarQuad,
        timestampsUs: List<Long>? = null,
        frameIntervalUs: Long = 33_333L,
    ): List<PlanarTrackSample> {
        if (frames.isEmpty()) return emptyList()
        require(timestampsUs == null || timestampsUs.size == frames.size) {
            "timestampsUs size ${timestampsUs?.size} != frames size ${frames.size}"
        }
        requireQuadInBounds(initialQuad)

        fun timeAt(index: Int): Long = timestampsUs?.get(index) ?: index.toLong() * frameIntervalUs
        if (frames.size == 1) {
            return listOf(PlanarTrackSample(timeAt(0), initialQuad, identityHomography(), confidence = 1f))
        }
        val samples = ArrayList<PlanarTrackSample>(frames.size - 1)
        var current = initialQuad
        for (index in 1 until frames.size) {
            val sample = trackStep(frames[index - 1], frames[index], current, timeAt(index))
            samples += sample
            current = sample.quad
        }
        return samples
    }

    /** Convenience overload taking (timeUs, frame) pairs. */
    fun trackSequence(
        framesWithTimes: List<Pair<Long, LumaFrameBuffer>>,
        initialQuad: PlanarQuad,
    ): List<PlanarTrackSample> =
        trackSequence(
            frames = framesWithTimes.map { it.second },
            initialQuad = initialQuad,
            timestampsUs = framesWithTimes.map { it.first },
        )

    /**
     * Maps top-down image quads to Y-up GLES `execCornerPin` UV offsets:
     * topLeft (GL bottom-left) <- bl, topRight (GL bottom-right) <- br,
     * bottomRight (GL top-right) <- tr, bottomLeft (GL top-left) <- tl.
     * The identity quad (0,0), (1,0), (1,1), (0,1) bakes to 0f on all eight
     * channels. Sample times are sorted and deduplicated to stay strictly
     * increasing.
     */
    fun bakeCornerPinCurves(
        samples: List<PlanarTrackSample>,
        viewportWidth: Int = 1920,
        viewportHeight: Int = 1080,
    ): CornerPinCurves {
        val aspect =
            if (viewportWidth > 0 && viewportHeight > 0) {
                viewportHeight.toFloat() / viewportWidth.toFloat()
            } else {
                1080f / 1920f
            }.takeIf { it.isFinite() && it > 0f } ?: (1080f / 1920f)
        val sorted = samples.sortedBy { it.timeUs }
        val deduped = ArrayList<PlanarTrackSample>(sorted.size)
        for (sample in sorted) {
            if (deduped.isNotEmpty() && deduped.last().timeUs == sample.timeUs) {
                deduped[deduped.lastIndex] = sample
            } else {
                deduped += sample
            }
        }
        val tlX = ArrayList<Keyframe<Float>>()
        val tlY = ArrayList<Keyframe<Float>>()
        val trX = ArrayList<Keyframe<Float>>()
        val trY = ArrayList<Keyframe<Float>>()
        val brX = ArrayList<Keyframe<Float>>()
        val brY = ArrayList<Keyframe<Float>>()
        val blX = ArrayList<Keyframe<Float>>()
        val blY = ArrayList<Keyframe<Float>>()
        for (sample in deduped) {
            val q = sample.quad
            tlX += Keyframe(sample.timeUs, q.blX / aspect)
            tlY += Keyframe(sample.timeUs, 1f - q.blY)
            trX += Keyframe(sample.timeUs, (q.brX - 1f) / aspect)
            trY += Keyframe(sample.timeUs, 1f - q.brY)
            brX += Keyframe(sample.timeUs, (q.trX - 1f) / aspect)
            brY += Keyframe(sample.timeUs, -q.trY)
            blX += Keyframe(sample.timeUs, q.tlX / aspect)
            blY += Keyframe(sample.timeUs, -q.tlY)
        }
        return CornerPinCurves(
            tlX = KeyframeCurve(tlX),
            tlY = KeyframeCurve(tlY),
            trX = KeyframeCurve(trX),
            trY = KeyframeCurve(trY),
            brX = KeyframeCurve(brX),
            brY = KeyframeCurve(brY),
            blX = KeyframeCurve(blX),
            blY = KeyframeCurve(blY),
        )
    }

    private fun seedPoints(quad: PlanarQuad): List<TrackPoint> {
        val points = ArrayList<TrackPoint>(13)
        points += TrackPoint(quad.tlX, quad.tlY)
        points += TrackPoint(quad.trX, quad.trY)
        points += TrackPoint(quad.brX, quad.brY)
        points += TrackPoint(quad.blX, quad.blY)
        for (v in floatArrayOf(0.25f, 0.5f, 0.75f)) {
            for (u in floatArrayOf(0.25f, 0.5f, 0.75f)) {
                val topX = lerp(quad.tlX, quad.trX, u)
                val topY = lerp(quad.tlY, quad.trY, u)
                val bottomX = lerp(quad.blX, quad.brX, u)
                val bottomY = lerp(quad.blY, quad.brY, u)
                points += TrackPoint(lerp(topX, bottomX, v), lerp(topY, bottomY, v))
            }
        }
        return points
    }

    private fun solveHomography(pairs: List<Correspondence>): FloatArray? {
        val srcNorm = hartleyNormalize(pairs.map { it.srcX to it.srcY }) ?: return null
        val dstNorm = hartleyNormalize(pairs.map { it.dstX to it.dstY }) ?: return null
        val ata = Array(8) { DoubleArray(8) }
        val atb = DoubleArray(8)
        for (i in pairs.indices) {
            val (x, y) = srcNorm.first[i]
            val (xp, yp) = dstNorm.first[i]
            val row1 = doubleArrayOf(-x, -y, -1.0, 0.0, 0.0, 0.0, x * xp, y * xp)
            val row2 = doubleArrayOf(0.0, 0.0, 0.0, -x, -y, -1.0, x * yp, y * yp)
            accumulateNormalEquations(ata, atb, row1, -xp)
            accumulateNormalEquations(ata, atb, row2, -yp)
        }
        val h = solveLinear8(ata, atb) ?: return null
        val hn =
            arrayOf(
                doubleArrayOf(h[0], h[1], h[2]),
                doubleArrayOf(h[3], h[4], h[5]),
                doubleArrayOf(h[6], h[7], 1.0),
            )
        val combined = multiply3x3(multiply3x3(inverseSimilarity(dstNorm.second), hn), srcNorm.second)
        var scale = combined[2][2]
        if (abs(scale) < 1e-12) {
            scale = combined.flatMap { it.asIterable() }.maxOf { abs(it) }
            if (abs(scale) < 1e-12) return null
        }
        val out = FloatArray(9)
        for (r in 0..2) {
            for (c in 0..2) {
                val v = (combined[r][c] / scale).toFloat()
                if (!v.isFinite()) return null
                out[r * 3 + c] = v
            }
        }
        return out
    }

    /**
     * Deterministic bounded 4-point RANSAC: enumerates up to
     * [MAX_RANSAC_ITERATIONS] fixed-stride 4-subsets, keeps the consensus with
     * the most reprojection inliers (ties by minimum clamped residual sum) and
     * refits on that consensus. Null when every candidate is degenerate.
     */
    internal fun solveHomographyRansac(pairs: List<Correspondence>): Pair<FloatArray, List<Correspondence>>? {
        val n = pairs.size
        if (n < MIN_INLIERS) return null
        val totalCombos = n * (n - 1) * (n - 2) * (n - 3) / 24
        val step = maxOf(1, totalCombos / MAX_RANSAC_ITERATIONS)
        var bestConsensus: List<Correspondence>? = null
        var bestError = Float.MAX_VALUE
        var comboIndex = 0
        var attempts = 0
        outer@ for (a in 0 until n - 3) {
            for (b in a + 1 until n - 2) {
                for (c in b + 1 until n - 1) {
                    for (d in c + 1 until n) {
                        val rank = comboIndex++
                        if (rank % step != 0) continue
                        if (attempts >= MAX_RANSAC_ITERATIONS) break@outer
                        attempts++
                        val subset = listOf(pairs[a], pairs[b], pairs[c], pairs[d])
                        if (hasNearCollinearTriple(subset)) continue
                        val candidate = solveHomography(subset) ?: continue
                        val consensus = ArrayList<Correspondence>(n)
                        var errorSum = 0f
                        for (pair in pairs) {
                            val mapped = applyHomography(candidate, pair.srcX, pair.srcY)
                            val residual =
                                mapped?.let { hypot(it.first - pair.dstX, it.second - pair.dstY) } ?: Float.MAX_VALUE
                            if (residual <= RANSAC_INLIER_THRESHOLD) {
                                consensus += pair
                                errorSum += residual
                            }
                        }
                        if (consensus.size < MIN_INLIERS) continue
                        val bestSize = bestConsensus?.size ?: 0
                        if (consensus.size > bestSize || (consensus.size == bestSize && errorSum < bestError)) {
                            bestConsensus = consensus
                            bestError = errorSum
                        }
                    }
                }
            }
        }
        val best = bestConsensus ?: return null
        val refit = solveHomography(best) ?: return null
        return refit to best
    }

    private fun hasNearCollinearTriple(points: List<Correspondence>): Boolean {
        for (i in 0 until points.size - 2) {
            for (j in i + 1 until points.size - 1) {
                for (k in j + 1 until points.size) {
                    val cross =
                        (points[j].srcX - points[i].srcX) * (points[k].srcY - points[i].srcY) -
                            (points[j].srcY - points[i].srcY) * (points[k].srcX - points[i].srcX)
                    if (abs(cross) < RANSAC_COLLINEAR_EPSILON) return true
                }
            }
        }
        return false
    }

    private fun accumulateNormalEquations(
        ata: Array<DoubleArray>,
        atb: DoubleArray,
        row: DoubleArray,
        rhs: Double,
    ) {
        for (i in 0 until 8) {
            atb[i] += row[i] * rhs
            for (j in 0 until 8) {
                ata[i][j] += row[i] * row[j]
            }
        }
    }

    /** 8x8 Gaussian elimination with partial pivoting; null when (near-)singular. */
    private fun solveLinear8(
        ata: Array<DoubleArray>,
        atb: DoubleArray,
    ): DoubleArray? {
        val n = 8
        val aug = Array(n) { i -> DoubleArray(n + 1) { j -> if (j < n) ata[i][j] else atb[i] } }
        for (col in 0 until n) {
            var pivotRow = col
            var pivotAbs = abs(aug[col][col])
            for (row in col + 1 until n) {
                val candidate = abs(aug[row][col])
                if (candidate > pivotAbs) {
                    pivotAbs = candidate
                    pivotRow = row
                }
            }
            if (pivotAbs < PIVOT_EPSILON) return null
            if (pivotRow != col) {
                val tmp = aug[col]
                aug[col] = aug[pivotRow]
                aug[pivotRow] = tmp
            }
            val pivot = aug[col][col]
            for (row in col + 1 until n) {
                val factor = aug[row][col] / pivot
                if (factor == 0.0) continue
                for (k in col until n + 1) {
                    aug[row][k] -= factor * aug[col][k]
                }
            }
        }
        val solution = DoubleArray(n)
        for (i in n - 1 downTo 0) {
            var sum = aug[i][n]
            for (j in i + 1 until n) {
                sum -= aug[i][j] * solution[j]
            }
            if (abs(aug[i][i]) < PIVOT_EPSILON) return null
            solution[i] = sum / aug[i][i]
        }
        return if (solution.all(Double::isFinite)) solution else null
    }

    private fun hartleyNormalize(
        points: List<Pair<Float, Float>>,
    ): Pair<List<Pair<Double, Double>>, Array<DoubleArray>>? {
        if (points.isEmpty()) return null
        val cx = points.map { it.first.toDouble() }.average()
        val cy = points.map { it.second.toDouble() }.average()
        val meanDist = points.map { hypot(it.first.toDouble() - cx, it.second.toDouble() - cy) }.average()
        if (!meanDist.isFinite() || meanDist < 1e-12) return null
        val scale = sqrt(2.0) / meanDist
        val transform =
            arrayOf(
                doubleArrayOf(scale, 0.0, -scale * cx),
                doubleArrayOf(0.0, scale, -scale * cy),
                doubleArrayOf(0.0, 0.0, 1.0),
            )
        val normalized =
            points.map { (x, y) ->
                (scale * (x.toDouble() - cx)) to (scale * (y.toDouble() - cy))
            }
        return normalized to transform
    }

    private fun inverseSimilarity(t: Array<DoubleArray>): Array<DoubleArray> {
        // t = [[s,0,-s*cx],[0,s,-s*cy],[0,0,1]]; recover cx, cy from the offsets.
        val s = t[0][0]
        if (abs(s) < 1e-12) return t
        val cx = -t[0][2] / s
        val cy = -t[1][2] / s
        return arrayOf(
            doubleArrayOf(1.0 / s, 0.0, cx),
            doubleArrayOf(0.0, 1.0 / s, cy),
            doubleArrayOf(0.0, 0.0, 1.0),
        )
    }

    private fun multiply3x3(
        a: Array<DoubleArray>,
        b: Array<DoubleArray>,
    ): Array<DoubleArray> {
        val out = Array(3) { DoubleArray(3) }
        for (r in 0..2) {
            for (c in 0..2) {
                var sum = 0.0
                for (k in 0..2) sum += a[r][k] * b[k][c]
                out[r][c] = sum
            }
        }
        return out
    }

    private fun residuals(
        pairs: List<Correspondence>,
        homography: FloatArray,
    ): List<Float> =
        pairs.map { pair ->
            val projected = applyHomography(homography, pair.srcX, pair.srcY)
            if (projected == null) {
                Float.MAX_VALUE
            } else {
                hypot(projected.first - pair.dstX, projected.second - pair.dstY)
            }
        }

    private fun projectQuad(
        homography: FloatArray,
        quad: PlanarQuad,
    ): PlanarQuad? {
        val tl = applyHomography(homography, quad.tlX, quad.tlY) ?: return null
        val tr = applyHomography(homography, quad.trX, quad.trY) ?: return null
        val br = applyHomography(homography, quad.brX, quad.brY) ?: return null
        val bl = applyHomography(homography, quad.blX, quad.blY) ?: return null
        return PlanarQuad(tl.first, tl.second, tr.first, tr.second, br.first, br.second, bl.first, bl.second)
    }

    private fun median(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.filter(Float::isFinite).sorted()
        if (sorted.isEmpty()) return 0f
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2f
    }

    private fun clampQuad(quad: PlanarQuad): PlanarQuad =
        PlanarQuad(
            tlX = quad.tlX.coerceIn(0f, 1f),
            tlY = quad.tlY.coerceIn(0f, 1f),
            trX = quad.trX.coerceIn(0f, 1f),
            trY = quad.trY.coerceIn(0f, 1f),
            brX = quad.brX.coerceIn(0f, 1f),
            brY = quad.brY.coerceIn(0f, 1f),
            blX = quad.blX.coerceIn(0f, 1f),
            blY = quad.blY.coerceIn(0f, 1f),
        )

    private fun requireQuadInBounds(quad: PlanarQuad) {
        val coords =
            floatArrayOf(quad.tlX, quad.tlY, quad.trX, quad.trY, quad.brX, quad.brY, quad.blX, quad.blY)
        require(coords.all { it.isFinite() && it in 0f..1f }) {
            "PlanarQuad coordinates must be finite and in [0, 1]: $quad"
        }
    }

    companion object {
        const val MIN_INLIER_CONFIDENCE: Float = 0.25f
        const val MIN_INLIERS: Int = 4
        const val MIN_JACOBIAN_DET: Float = 1e-4f
        const val MAX_RANSAC_ITERATIONS: Int = 64
        const val RANSAC_INLIER_THRESHOLD: Float = 0.008f
        const val RANSAC_COLLINEAR_EPSILON: Float = 1e-4f
        const val OUTLIER_REJECTION_MIN_INLIERS: Int = 6
        const val MIN_OUTLIER_THRESHOLD: Float = 0.005f
        const val FALLBACK_CONFIDENCE_FACTOR: Float = 0.5f
        private const val PIVOT_EPSILON: Double = 1e-10

        fun identityHomography(): FloatArray =
            floatArrayOf(
                1f,
                0f,
                0f,
                0f,
                1f,
                0f,
                0f,
                0f,
                1f,
            )

        /** Applies a row-major 3x3 homography; null when the point lands at infinity. */
        fun applyHomography(
            homography: FloatArray,
            x: Float,
            y: Float,
        ): Pair<Float, Float>? {
            require(homography.size == 9) { "homography3x3 must have 9 elements" }
            val denom =
                homography[6] * x + homography[7] * y + homography[8]
            if (!denom.isFinite() || abs(denom) < 1e-12f) return null
            val px = (homography[0] * x + homography[1] * y + homography[2]) / denom
            val py = (homography[3] * x + homography[4] * y + homography[5]) / denom
            if (!px.isFinite() || !py.isFinite()) return null
            return px to py
        }

        /**
         * Determinant of the projective Jacobian of [h] at (x, y): positive for
         * orientation-preserving zoom/perspective, negative for reflections and
         * zero at singularities. NaN when the point maps to infinity.
         */
        internal fun projectiveJacobianDet(
            h: FloatArray,
            x: Float,
            y: Float,
        ): Float {
            require(h.size == 9) { "homography3x3 must have 9 elements" }
            val w = h[6] * x + h[7] * y + h[8]
            if (!w.isFinite() || abs(w) < 1e-6f) return Float.NaN
            val u = h[0] * x + h[1] * y + h[2]
            val v = h[3] * x + h[4] * y + h[5]
            val invW2 = 1f / (w * w)
            val duDx = (h[0] * w - u * h[6]) * invW2
            val duDy = (h[1] * w - u * h[7]) * invW2
            val dvDx = (h[3] * w - v * h[6]) * invW2
            val dvDy = (h[4] * w - v * h[7]) * invW2
            return duDx * dvDy - duDy * dvDx
        }

        /** True when every successive edge cross product is strictly positive (top-down winding). */
        fun isConvexPositive(quad: PlanarQuad): Boolean {
            val xs = floatArrayOf(quad.tlX, quad.trX, quad.brX, quad.blX)
            val ys = floatArrayOf(quad.tlY, quad.trY, quad.brY, quad.blY)
            for (i in 0..3) {
                val j = (i + 1) % 4
                val k = (i + 2) % 4
                val e1x = xs[j] - xs[i]
                val e1y = ys[j] - ys[i]
                val e2x = xs[k] - xs[j]
                val e2y = ys[k] - ys[j]
                if (e1x * e2y - e1y * e2x <= 1e-12f) return false
            }
            return true
        }
    }

    private fun lerp(
        a: Float,
        b: Float,
        t: Float,
    ): Float = a + (b - a) * t
}
