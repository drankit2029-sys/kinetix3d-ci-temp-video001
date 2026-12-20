/*
 * Kinetix3D Studio — engine-render
 * TASK-049 WS-1: pure-JVM video scopes analysis (histogram, luma waveform,
 * RGB parade, Rec.709/Rec.601 vectorscope) with SMPTE and skin-tone
 * graticule references.
 *
 * Strict purity invariant: zero android.* imports so every entrypoint is
 * unit-testable on the JVM. Luma coefficients match
 * kernels/ColorAndTimeKernels.kt (Rec.709: 0.2126 / 0.7152 / 0.0722) and
 * unpremultiplied alpha is clamped to [0f, 1f].
 */

package com.kinetix3d.render.scopes

import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/** Luma/chroma coefficient sets used by the scopes. */
enum class ColorMatrixStandard(
    val kr: Float,
    val kg: Float,
    val kb: Float,
) {
    REC_709(kr = 0.2126f, kg = 0.7152f, kb = 0.0722f),
    REC_601(kr = 0.299f, kg = 0.587f, kb = 0.114f),
}

/** Which scopes to compute plus their resolution knobs. Invalid values are sanitized, never thrown. */
data class ScopeConfig(
    val includeHistogram: Boolean = true,
    val includeWaveform: Boolean = true,
    val includeParade: Boolean = true,
    val includeVectorscope: Boolean = true,
    val waveformColumns: Int = 128,
    val waveformRows: Int = 64,
    val vectorscopeSize: Int = 128,
    val sampleStride: Int = 1,
    val unpremultiplyAlpha: Boolean = false,
    val logScale: Boolean = true,
    val standard: ColorMatrixStandard = ColorMatrixStandard.REC_709,
) {
    internal fun sanitized(): ScopeConfig =
        copy(
            waveformColumns = waveformColumns.coerceIn(1, 512),
            waveformRows = waveformRows.coerceIn(1, 256),
            vectorscopeSize = vectorscopeSize.coerceIn(8, 512),
            sampleStride = sampleStride.coerceAtLeast(1),
        )
}

/** 256-bin per-channel histogram with normalized arrays and luma statistics. */
data class HistogramData(
    val rCounts: IntArray,
    val gCounts: IntArray,
    val bCounts: IntArray,
    val lumaCounts: IntArray,
    val rNormalized: FloatArray,
    val gNormalized: FloatArray,
    val bNormalized: FloatArray,
    val lumaNormalized: FloatArray,
    val shadowClipFraction: Float,
    val highlightClipFraction: Float,
    val meanLuma: Float,
    val medianLuma: Float,
    val p05Luma: Float,
    val p95Luma: Float,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HistogramData) return false
        return rCounts.contentEquals(other.rCounts) &&
            gCounts.contentEquals(other.gCounts) &&
            bCounts.contentEquals(other.bCounts) &&
            lumaCounts.contentEquals(other.lumaCounts) &&
            rNormalized.contentEquals(other.rNormalized) &&
            gNormalized.contentEquals(other.gNormalized) &&
            bNormalized.contentEquals(other.bNormalized) &&
            lumaNormalized.contentEquals(other.lumaNormalized) &&
            shadowClipFraction == other.shadowClipFraction &&
            highlightClipFraction == other.highlightClipFraction &&
            meanLuma == other.meanLuma &&
            medianLuma == other.medianLuma &&
            p05Luma == other.p05Luma &&
            p95Luma == other.p95Luma
    }

    override fun hashCode(): Int {
        var result = rCounts.contentHashCode()
        result = 31 * result + gCounts.contentHashCode()
        result = 31 * result + bCounts.contentHashCode()
        result = 31 * result + lumaCounts.contentHashCode()
        result = 31 * result + rNormalized.contentHashCode()
        result = 31 * result + gNormalized.contentHashCode()
        result = 31 * result + bNormalized.contentHashCode()
        result = 31 * result + lumaNormalized.contentHashCode()
        result = 31 * result + shadowClipFraction.hashCode()
        result = 31 * result + highlightClipFraction.hashCode()
        result = 31 * result + meanLuma.hashCode()
        result = 31 * result + medianLuma.hashCode()
        result = 31 * result + p05Luma.hashCode()
        result = 31 * result + p95Luma.hashCode()
        return result
    }
}

/** Luma waveform density: row 0 is the top (luma 1.0), row rows - 1 the bottom (luma 0.0). */
data class WaveformData(
    val columns: Int,
    val rows: Int,
    val density: FloatArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WaveformData) return false
        return columns == other.columns && rows == other.rows && density.contentEquals(other.density)
    }

    override fun hashCode(): Int {
        var result = columns
        result = 31 * result + rows
        result = 31 * result + density.contentHashCode()
        return result
    }
}

/** Per-channel RGB parade density: row 0 is the top (channel 1.0), row rows - 1 the bottom (0.0). */
data class RgbParadeData(
    val columns: Int,
    val rows: Int,
    val rDensity: FloatArray,
    val gDensity: FloatArray,
    val bDensity: FloatArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RgbParadeData) return false
        return columns == other.columns &&
            rows == other.rows &&
            rDensity.contentEquals(other.rDensity) &&
            gDensity.contentEquals(other.gDensity) &&
            bDensity.contentEquals(other.bDensity)
    }

    override fun hashCode(): Int {
        var result = columns
        result = 31 * result + rows
        result = 31 * result + rDensity.contentHashCode()
        result = 31 * result + gDensity.contentHashCode()
        result = 31 * result + bDensity.contentHashCode()
        return result
    }
}

/** Vectorscope density on a size x size grid centered at (0.5, 0.5). */
data class VectorscopeData(
    val size: Int,
    val density: FloatArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VectorscopeData) return false
        return size == other.size && density.contentEquals(other.density)
    }

    override fun hashCode(): Int = 31 * size + density.contentHashCode()
}

/** Static graticule reference point in (Cb, Cr) chroma space and normalized grid space. */
data class VectorscopeTarget(
    val label: String,
    val cb: Float,
    val cr: Float,
    val gridX: Float,
    val gridY: Float,
)

/** All requested scopes for one analyzed frame plus the number of sampled pixels. */
data class VideoScopeFrame(
    val width: Int,
    val height: Int,
    val sampledPixelCount: Int,
    val histogram: HistogramData?,
    val waveform: WaveformData?,
    val parade: RgbParadeData?,
    val vectorscope: VectorscopeData?,
)

object VideoScopeAnalyzer {
    /** Analyzes an RGBA8888 byte buffer (byte order R, G, B, A; unsigned). */
    fun analyzeRgba8888(
        rgbaBytes: ByteArray,
        width: Int,
        height: Int,
        rowStrideBytes: Int = width * 4,
        config: ScopeConfig = ScopeConfig(),
    ): VideoScopeFrame {
        val cfg = config.sanitized()
        if (width <= 0 || height <= 0) {
            return emptyFrame(width.coerceAtLeast(0), height.coerceAtLeast(0), cfg)
        }
        if (rowStrideBytes.toLong() < width.toLong() * 4L) return emptyFrame(width, height, cfg)
        val size = rgbaBytes.size.toLong()
        val acc = Accumulator(width, cfg)
        rowLoop@ for (y in 0 until height step cfg.sampleStride) {
            val rowBase = y.toLong() * rowStrideBytes.toLong()
            if (rowBase + 4L > size) break
            var x = 0
            while (x < width) {
                val offset = rowBase + x.toLong() * 4L
                if (offset + 4L > size) break@rowLoop
                val i = offset.toInt()
                acc.add(
                    x = x,
                    r = (rgbaBytes[i].toInt() and 0xFF) / 255f,
                    g = (rgbaBytes[i + 1].toInt() and 0xFF) / 255f,
                    b = (rgbaBytes[i + 2].toInt() and 0xFF) / 255f,
                    a = (rgbaBytes[i + 3].toInt() and 0xFF) / 255f,
                )
                x++
            }
        }
        return acc.build(width, height)
    }

    /** Analyzes an ARGB8888 int buffer (0xAARRGGBB); feeds the same accumulation path as RGBA. */
    fun analyzeArgb8888(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        rowStridePixels: Int = width,
        config: ScopeConfig = ScopeConfig(),
    ): VideoScopeFrame {
        val cfg = config.sanitized()
        if (width <= 0 || height <= 0) {
            return emptyFrame(width.coerceAtLeast(0), height.coerceAtLeast(0), cfg)
        }
        if (rowStridePixels < width) return emptyFrame(width, height, cfg)
        val size = argbPixels.size.toLong()
        val acc = Accumulator(width, cfg)
        rowLoop@ for (y in 0 until height step cfg.sampleStride) {
            val rowBase = y.toLong() * rowStridePixels.toLong()
            if (rowBase >= size) break
            var x = 0
            while (x < width) {
                val index = rowBase + x.toLong()
                if (index >= size) break@rowLoop
                val px = argbPixels[index.toInt()]
                acc.add(
                    x = x,
                    r = ((px ushr 16) and 0xFF) / 255f,
                    g = ((px ushr 8) and 0xFF) / 255f,
                    b = (px and 0xFF) / 255f,
                    a = ((px ushr 24) and 0xFF) / 255f,
                )
                x++
            }
        }
        return acc.build(width, height)
    }

    /**
     * SMPTE-style primary/secondary targets (R, G, B, C, M, Y) at [saturation],
     * computed with the same luma/chroma equations used for analyzed frames.
     */
    fun smpteBarTargets(
        standard: ColorMatrixStandard = ColorMatrixStandard.REC_709,
        saturation: Float = 0.75f,
    ): List<VectorscopeTarget> {
        val s = if (saturation.isFinite()) saturation.coerceIn(0f, 1f) else 0f

        data class Bar(
            val label: String,
            val r: Float,
            val g: Float,
            val b: Float,
        )
        val bars =
            listOf(
                Bar("R", s, 0f, 0f),
                Bar("G", 0f, s, 0f),
                Bar("B", 0f, 0f, s),
                Bar("C", 0f, s, s),
                Bar("M", s, 0f, s),
                Bar("Y", s, s, 0f),
            )
        return bars.map { bar ->
            val y = (standard.kr * bar.r + standard.kg * bar.g + standard.kb * bar.b).coerceIn(0f, 1f)
            val cb = ((bar.b - y) / (2f * (1f - standard.kb))).coerceIn(-0.5f, 0.5f)
            val cr = ((bar.r - y) / (2f * (1f - standard.kr))).coerceIn(-0.5f, 0.5f)
            VectorscopeTarget(
                label = bar.label,
                cb = cb,
                cr = cr,
                gridX = 0.5f + cb,
                gridY = 0.5f - cr,
            )
        }
    }

    /** Unit direction of the I-axis skin-tone line in (Cb, Cr) space (123 degrees). */
    fun skinToneLineVector(): Pair<Float, Float> {
        val radians = Math.toRadians(123.0)
        return cos(radians).toFloat() to sin(radians).toFloat()
    }

    private fun emptyFrame(
        width: Int,
        height: Int,
        cfg: ScopeConfig,
    ): VideoScopeFrame {
        val histogram =
            if (cfg.includeHistogram) {
                HistogramData(
                    rCounts = IntArray(256),
                    gCounts = IntArray(256),
                    bCounts = IntArray(256),
                    lumaCounts = IntArray(256),
                    rNormalized = FloatArray(256),
                    gNormalized = FloatArray(256),
                    bNormalized = FloatArray(256),
                    lumaNormalized = FloatArray(256),
                    shadowClipFraction = 0f,
                    highlightClipFraction = 0f,
                    meanLuma = 0f,
                    medianLuma = 0f,
                    p05Luma = 0f,
                    p95Luma = 0f,
                )
            } else {
                null
            }
        val waveform =
            if (cfg.includeWaveform) {
                WaveformData(cfg.waveformColumns, cfg.waveformRows, FloatArray(cfg.waveformColumns * cfg.waveformRows))
            } else {
                null
            }
        val parade =
            if (cfg.includeParade) {
                val cells = cfg.waveformColumns * cfg.waveformRows
                RgbParadeData(
                    columns = cfg.waveformColumns,
                    rows = cfg.waveformRows,
                    rDensity = FloatArray(cells),
                    gDensity = FloatArray(cells),
                    bDensity = FloatArray(cells),
                )
            } else {
                null
            }
        val vectorscope =
            if (cfg.includeVectorscope) {
                VectorscopeData(cfg.vectorscopeSize, FloatArray(cfg.vectorscopeSize * cfg.vectorscopeSize))
            } else {
                null
            }
        return VideoScopeFrame(width, height, 0, histogram, waveform, parade, vectorscope)
    }

    private fun normalize(
        counts: IntArray,
        logScale: Boolean,
    ): FloatArray {
        val maxCount = counts.maxOrNull() ?: 0
        if (maxCount <= 0) return FloatArray(counts.size)
        val logDenominator = ln(1.0 + maxCount).toFloat()
        return FloatArray(counts.size) { i ->
            val value =
                if (logScale) {
                    ln(1.0 + counts[i]).toFloat() / logDenominator
                } else {
                    counts[i].toFloat() / maxCount.toFloat()
                }
            if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
        }
    }

    private fun percentile(
        counts: IntArray,
        total: Int,
        p: Float,
    ): Float {
        if (total <= 0) return 0f
        val rank = ceil(p * total).toInt().coerceAtLeast(1)
        var cumulative = 0
        for (bin in counts.indices) {
            cumulative += counts[bin]
            if (cumulative >= rank) return bin / 255f
        }
        return 1f
    }

    private class Accumulator(
        private val width: Int,
        private val cfg: ScopeConfig,
    ) {
        private var sampled = 0
        private var sumLuma = 0.0
        private val rCounts = IntArray(256)
        private val gCounts = IntArray(256)
        private val bCounts = IntArray(256)
        private val lumaCounts = IntArray(256)
        private val waveformCounts =
            if (cfg.includeWaveform) IntArray(cfg.waveformColumns * cfg.waveformRows) else IntArray(0)
        private val paradeR = if (cfg.includeParade) IntArray(cfg.waveformColumns * cfg.waveformRows) else IntArray(0)
        private val paradeG = if (cfg.includeParade) IntArray(cfg.waveformColumns * cfg.waveformRows) else IntArray(0)
        private val paradeB = if (cfg.includeParade) IntArray(cfg.waveformColumns * cfg.waveformRows) else IntArray(0)
        private val vectorscopeCounts =
            if (cfg.includeVectorscope) IntArray(cfg.vectorscopeSize * cfg.vectorscopeSize) else IntArray(0)

        fun add(
            x: Int,
            r: Float,
            g: Float,
            b: Float,
            a: Float,
        ) {
            var red = r
            var green = g
            var blue = b
            if (cfg.unpremultiplyAlpha) {
                if (a <= 0f) {
                    red = 0f
                    green = 0f
                    blue = 0f
                } else {
                    val invA = 1f / a
                    red = (red * invA).coerceIn(0f, 1f)
                    green = (green * invA).coerceIn(0f, 1f)
                    blue = (blue * invA).coerceIn(0f, 1f)
                }
            }
            val luma = (cfg.standard.kr * red + cfg.standard.kg * green + cfg.standard.kb * blue).coerceIn(0f, 1f)
            val cb = ((blue - luma) / (2f * (1f - cfg.standard.kb))).coerceIn(-0.5f, 0.5f)
            val cr = ((red - luma) / (2f * (1f - cfg.standard.kr))).coerceIn(-0.5f, 0.5f)
            rCounts[bin(red)]++
            gCounts[bin(green)]++
            bCounts[bin(blue)]++
            lumaCounts[bin(luma)]++
            sumLuma += luma.toDouble()
            val col = ((x.toLong() * cfg.waveformColumns) / width).toInt().coerceIn(0, cfg.waveformColumns - 1)
            if (cfg.includeWaveform) {
                waveformCounts[rowIndex(luma) * cfg.waveformColumns + col]++
            }
            if (cfg.includeParade) {
                paradeR[rowIndex(red) * cfg.waveformColumns + col]++
                paradeG[rowIndex(green) * cfg.waveformColumns + col]++
                paradeB[rowIndex(blue) * cfg.waveformColumns + col]++
            }
            if (cfg.includeVectorscope) {
                val vsCol = ((0.5f + cb) * (cfg.vectorscopeSize - 1)).roundToInt().coerceIn(0, cfg.vectorscopeSize - 1)
                val vsRow = ((0.5f - cr) * (cfg.vectorscopeSize - 1)).roundToInt().coerceIn(0, cfg.vectorscopeSize - 1)
                vectorscopeCounts[vsRow * cfg.vectorscopeSize + vsCol]++
            }
            sampled++
        }

        private fun bin(value: Float): Int = (value * 255f).roundToInt().coerceIn(0, 255)

        private fun rowIndex(value: Float): Int =
            ((1f - value) * (cfg.waveformRows - 1)).roundToInt().coerceIn(0, cfg.waveformRows - 1)

        fun build(
            frameWidth: Int,
            frameHeight: Int,
        ): VideoScopeFrame {
            val histogram =
                if (cfg.includeHistogram) {
                    HistogramData(
                        rCounts = rCounts,
                        gCounts = gCounts,
                        bCounts = bCounts,
                        lumaCounts = lumaCounts,
                        rNormalized = normalize(rCounts, cfg.logScale),
                        gNormalized = normalize(gCounts, cfg.logScale),
                        bNormalized = normalize(bCounts, cfg.logScale),
                        lumaNormalized = normalize(lumaCounts, cfg.logScale),
                        shadowClipFraction = if (sampled > 0) lumaCounts[0].toFloat() / sampled else 0f,
                        highlightClipFraction = if (sampled > 0) lumaCounts[255].toFloat() / sampled else 0f,
                        meanLuma = if (sampled > 0) (sumLuma / sampled).toFloat().coerceIn(0f, 1f) else 0f,
                        medianLuma = percentile(lumaCounts, sampled, 0.50f),
                        p05Luma = percentile(lumaCounts, sampled, 0.05f),
                        p95Luma = percentile(lumaCounts, sampled, 0.95f),
                    )
                } else {
                    null
                }
            val waveform =
                if (cfg.includeWaveform) {
                    WaveformData(
                        cfg.waveformColumns,
                        cfg.waveformRows,
                        normalize(waveformCounts, cfg.logScale),
                    )
                } else {
                    null
                }
            val parade =
                if (cfg.includeParade) {
                    RgbParadeData(
                        columns = cfg.waveformColumns,
                        rows = cfg.waveformRows,
                        rDensity = normalize(paradeR, cfg.logScale),
                        gDensity = normalize(paradeG, cfg.logScale),
                        bDensity = normalize(paradeB, cfg.logScale),
                    )
                } else {
                    null
                }
            val vectorscope =
                if (cfg.includeVectorscope) {
                    VectorscopeData(cfg.vectorscopeSize, normalize(vectorscopeCounts, cfg.logScale))
                } else {
                    null
                }
            return VideoScopeFrame(frameWidth, frameHeight, sampled, histogram, waveform, parade, vectorscope)
        }
    }
}
