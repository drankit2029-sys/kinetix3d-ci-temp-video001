/*
 * Kinetix3D Studio — engine-ai
 * Zero-model-weight offline subject matte: border background prior +
 * foreground saliency + integral-image guided filter (pure Kotlin/JVM).
 */

package com.kinetix3d.ai

import com.kinetix3d.platform.api.PreferredNpuBackend
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.exp

/**
 * Estimates a subject alpha matte from an [RgbFrameBuffer] (<= 256x144)
 * without any model weights or native libraries.
 */
class OfflineSubjectMatteEngine : AiMatteEngine {
    internal var guidedAllocCountForTest: Int = 0
        private set
    private val scratchRef = AtomicReference<GuidedFilterScratch?>(null)

    override suspend fun estimateMatte(
        frame: RgbFrameBuffer,
        backend: PreferredNpuBackend,
    ): SubjectMatteResult {
        currentCoroutineContext().ensureActive()
        val w = frame.width
        val h = frame.height
        val pixelCount = w * h
        val borderW = maxOf(1, (w * BORDER_FRACTION).toInt())
        val borderH = maxOf(1, (h * BORDER_FRACTION).toInt())

        // Border background prior + overall per-channel statistics.
        var borderCount = 0.0
        var borderSumR = 0.0
        var borderSumG = 0.0
        var borderSumB = 0.0
        var sumR = 0.0
        var sumG = 0.0
        var sumB = 0.0
        var sumSqR = 0.0
        var sumSqG = 0.0
        var sumSqB = 0.0
        for (y in 0 until h) {
            for (x in 0 until w) {
                val offset = (y * w + x) * 3
                val r = (frame.rgbBytes[offset].toInt() and 0xFF).toDouble()
                val g = (frame.rgbBytes[offset + 1].toInt() and 0xFF).toDouble()
                val b = (frame.rgbBytes[offset + 2].toInt() and 0xFF).toDouble()
                sumR += r
                sumG += g
                sumB += b
                sumSqR += r * r
                sumSqG += g * g
                sumSqB += b * b
                if (x < borderW || x >= w - borderW || y < borderH || y >= h - borderH) {
                    borderCount += 1.0
                    borderSumR += r
                    borderSumG += g
                    borderSumB += b
                }
            }
        }
        currentCoroutineContext().ensureActive()
        val count = pixelCount.toDouble()

        fun channelVariance(
            sum: Double,
            sumSq: Double,
        ): Double {
            val mean = sum / count
            return (sumSq / count - mean * mean).coerceAtLeast(0.0)
        }
        val overallVariance =
            (
                channelVariance(sumR, sumSqR) +
                    channelVariance(sumG, sumSqG) +
                    channelVariance(sumB, sumSqB)
            ) / 3.0
        if (!overallVariance.isFinite() || overallVariance < UNIFORM_VARIANCE_THRESHOLD) {
            return SubjectMatteResult(w, h, ByteArray(pixelCount), backend, foregroundCoverage = 0f)
        }

        val bgR = borderSumR / borderCount
        val bgG = borderSumG / borderCount
        val bgB = borderSumB / borderCount
        var borderSqR = 0.0
        var borderSqG = 0.0
        var borderSqB = 0.0
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (x < borderW || x >= w - borderW || y < borderH || y >= h - borderH) {
                    val offset = (y * w + x) * 3
                    val dr = (frame.rgbBytes[offset].toInt() and 0xFF) - bgR
                    val dg = (frame.rgbBytes[offset + 1].toInt() and 0xFF) - bgG
                    val db = (frame.rgbBytes[offset + 2].toInt() and 0xFF) - bgB
                    borderSqR += dr * dr
                    borderSqG += dg * dg
                    borderSqB += db * db
                }
            }
        }
        val varR = maxOf(borderSqR / borderCount, MIN_BORDER_VARIANCE.toDouble())
        val varG = maxOf(borderSqG / borderCount, MIN_BORDER_VARIANCE.toDouble())
        val varB = maxOf(borderSqB / borderCount, MIN_BORDER_VARIANCE.toDouble())

        val scratch = scratchRef.getAndSet(null) ?: GuidedFilterScratch()
        try {
            if (scratch.ensureCapacity(w, h)) guidedAllocCountForTest++
            val luma = scratch.luma
            val p0 = scratch.p0
            for (y in 0 until h) {
                val ny = if (h > 1) y.toFloat() / (h - 1) else 0.5f
                for (x in 0 until w) {
                    val index = y * w + x
                    val offset = index * 3
                    val r = (frame.rgbBytes[offset].toInt() and 0xFF).toDouble()
                    val g = (frame.rgbBytes[offset + 1].toInt() and 0xFF).toDouble()
                    val b = (frame.rgbBytes[offset + 2].toInt() and 0xFF).toDouble()
                    luma[index] = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
                    val dr = r - bgR
                    val dg = g - bgG
                    val db = b - bgB
                    val distance2 = (dr * dr / varR + dg * dg / varG + db * db / varB) / 3.0
                    val saliency = (1.0 - exp(-distance2 / SALIENCY_SCALE)).coerceIn(0.0, 1.0)
                    val nx = if (w > 1) x.toFloat() / (w - 1) else 0.5f
                    val centreDx = nx - 0.5f
                    val centreDy = ny - 0.5f
                    val centrePrior =
                        exp(-((centreDx * centreDx) / 0.32f + (centreDy * centreDy) / 0.36f).toDouble())
                    val combined = saliency * (0.25 + 0.75 * centrePrior)
                    p0[index] = combined.coerceIn(0.0, 1.0).toFloat()
                }
            }
            currentCoroutineContext().ensureActive()

            val guided = guidedFilter(scratch, w, h, GUIDE_RADIUS, GUIDE_EPSILON.toDouble())

            var guidedSum = 0.0
            for (i in 0 until pixelCount) guidedSum += guided[i]
            val meanGuided = guidedSum / count
            // Adaptive contrast sigmoid around a mean-shifted threshold, then a
            // light binomial feather so isolated specks soften without moving edges.
            val threshold = ((meanGuided + 0.5) / 2.0).coerceIn(0.25, 0.65)
            val alpha = scratch.alpha
            for (i in 0 until pixelCount) {
                val p = guided[i].toDouble()
                val z = (p - threshold) * SIGMOID_STEEPNESS.toDouble()
                val s = 1.0 / (1.0 + exp(-z))
                alpha[i] = (s.takeIf(Double::isFinite) ?: 0.0).coerceIn(0.0, 1.0).toFloat()
            }
            currentCoroutineContext().ensureActive()
            featherInto(alpha, scratch.feathered, w, h)
            val alphaBytes = ByteArray(pixelCount)
            var coverageSum = 0.0
            for (i in 0 until pixelCount) {
                val value = (scratch.feathered[i] * 255f).toInt().coerceIn(0, 255)
                alphaBytes[i] = value.toByte()
                coverageSum += value / 255.0
            }
            val coverage = (coverageSum / count).toFloat().takeIf(Float::isFinite) ?: 0f
            return SubjectMatteResult(w, h, alphaBytes, backend, coverage.coerceIn(0f, 1f))
        } finally {
            scratchRef.compareAndSet(null, scratch)
        }
    }

    private class GuidedFilterScratch {
        private var pixelCapacity = 0
        private var satCapacity = 0
        var luma = DoubleArray(0)
        var inputDouble = DoubleArray(0)
        var sat = DoubleArray(0)
        var meanI = DoubleArray(0)
        var meanP = DoubleArray(0)
        var tmpProd = DoubleArray(0)
        var meanII = DoubleArray(0)
        var meanIp = DoubleArray(0)
        var a = DoubleArray(0)
        var b = DoubleArray(0)
        var meanA = DoubleArray(0)
        var meanB = DoubleArray(0)
        var p0 = FloatArray(0)
        var guided = FloatArray(0)
        var alpha = FloatArray(0)
        var feathered = FloatArray(0)

        fun ensureCapacity(
            w: Int,
            h: Int,
        ): Boolean {
            val pixels = w * h
            val satSize = (w + 1) * (h + 1)
            val grewPixels = pixels > pixelCapacity
            val grewSat = satSize > satCapacity
            if (grewPixels) {
                pixelCapacity = pixels
                luma = DoubleArray(pixels)
                inputDouble = DoubleArray(pixels)
                meanI = DoubleArray(pixels)
                meanP = DoubleArray(pixels)
                tmpProd = DoubleArray(pixels)
                meanII = DoubleArray(pixels)
                meanIp = DoubleArray(pixels)
                a = DoubleArray(pixels)
                b = DoubleArray(pixels)
                meanA = DoubleArray(pixels)
                meanB = DoubleArray(pixels)
                p0 = FloatArray(pixels)
                guided = FloatArray(pixels)
                alpha = FloatArray(pixels)
                feathered = FloatArray(pixels)
            }
            if (grewSat) {
                satCapacity = satSize
                sat = DoubleArray(satSize)
            }
            return grewPixels || grewSat
        }
    }

    /** O(1)-per-pixel box guided filter via summed-area tables, bounded to w * h. */
    private suspend fun guidedFilter(
        scratch: GuidedFilterScratch,
        w: Int,
        h: Int,
        radius: Int,
        eps: Double,
    ): FloatArray {
        val pixelCount = w * h
        val luma = scratch.luma
        val p0 = scratch.p0
        val sat = scratch.sat
        boxMeanOf(luma, w, h, radius, sat, scratch.meanI)
        for (i in 0 until pixelCount) scratch.inputDouble[i] = p0[i].toDouble()
        boxMeanOf(scratch.inputDouble, w, h, radius, sat, scratch.meanP)
        for (i in 0 until pixelCount) scratch.tmpProd[i] = luma[i] * luma[i]
        boxMeanOf(scratch.tmpProd, w, h, radius, sat, scratch.meanII)
        for (i in 0 until pixelCount) scratch.tmpProd[i] = luma[i] * scratch.inputDouble[i]
        boxMeanOf(scratch.tmpProd, w, h, radius, sat, scratch.meanIp)
        currentCoroutineContext().ensureActive()
        val meanI = scratch.meanI
        val meanP = scratch.meanP
        val meanII = scratch.meanII
        val meanIp = scratch.meanIp
        val a = scratch.a
        val b = scratch.b
        for (i in 0 until pixelCount) {
            val covariance = meanIp[i] - meanI[i] * meanP[i]
            val variance = (meanII[i] - meanI[i] * meanI[i]).coerceAtLeast(0.0)
            a[i] = covariance / (variance + eps)
            b[i] = meanP[i] - a[i] * meanI[i]
        }
        boxMeanOf(a, w, h, radius, sat, scratch.meanA)
        currentCoroutineContext().ensureActive()
        boxMeanOf(b, w, h, radius, sat, scratch.meanB)
        val meanA = scratch.meanA
        val meanB = scratch.meanB
        val guided = scratch.guided
        for (i in 0 until pixelCount) {
            val q = meanA[i] * luma[i] + meanB[i]
            guided[i] = (if (q.isFinite()) q else 0.0).coerceIn(0.0, 1.0).toFloat()
        }
        return guided
    }

    /** Integral image of [values] followed by the radius box mean, in-place into [sat] / [out]. */
    private fun boxMeanOf(
        values: DoubleArray,
        w: Int,
        h: Int,
        radius: Int,
        sat: DoubleArray,
        out: DoubleArray,
    ) {
        val stride = w + 1
        for (x in 0..w) sat[x] = 0.0
        for (y in 0..h) sat[y * stride] = 0.0
        for (y in 0 until h) {
            var rowSum = 0.0
            val rowBase = (y + 1) * stride
            val prevBase = y * stride
            val valueBase = y * w
            for (x in 0 until w) {
                rowSum += values[valueBase + x]
                sat[rowBase + x + 1] = sat[prevBase + x + 1] + rowSum
            }
        }
        for (y in 0 until h) {
            val y0 = maxOf(0, y - radius)
            val y1 = minOf(h, y + radius + 1)
            for (x in 0 until w) {
                val x0 = maxOf(0, x - radius)
                val x1 = minOf(w, x + radius + 1)
                val sum =
                    sat[y1 * stride + x1] - sat[y0 * stride + x1] -
                        sat[y1 * stride + x0] + sat[y0 * stride + x0]
                out[y * w + x] = sum / ((x1 - x0) * (y1 - y0))
            }
        }
    }

    private fun featherInto(
        alpha: FloatArray,
        out: FloatArray,
        w: Int,
        h: Int,
    ) {
        for (y in 0 until h) {
            for (x in 0 until w) {
                var weighted = 0f
                var weightSum = 0f
                for (dy in -1..1) {
                    val sy = (y + dy).coerceIn(0, h - 1)
                    for (dx in -1..1) {
                        val sx = (x + dx).coerceIn(0, w - 1)
                        val weight = ((2 - abs(dx)) * (2 - abs(dy))).toFloat()
                        weighted += weight * alpha[sy * w + sx]
                        weightSum += weight
                    }
                }
                val blurred = if (weightSum > 0f) weighted / weightSum else alpha[y * w + x]
                out[y * w + x] = (0.75f * alpha[y * w + x] + 0.25f * blurred).coerceIn(0f, 1f)
            }
        }
    }

    companion object {
        const val BORDER_FRACTION: Float = 0.10f
        const val MIN_BORDER_VARIANCE: Float = 16f
        const val UNIFORM_VARIANCE_THRESHOLD: Float = 4f
        const val GUIDE_RADIUS: Int = 4
        const val GUIDE_EPSILON: Float = 0.01f
        const val SALIENCY_SCALE: Double = 9.0
        const val SIGMOID_STEEPNESS: Float = 12f
    }
}
