/*
 * Kinetix3D Studio — engine-render
 * TASK-049 WS-1: pure-JVM tests for VideoScopeAnalyzer (junit4 + kotlin.test only).
 */

package com.kinetix3d.render.scopes

import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VideoScopeAnalyzerTest {
    private fun rgbaFrame(
        width: Int,
        height: Int,
        pixel: (x: Int, y: Int) -> IntArray,
    ): ByteArray {
        val out = ByteArray(width * height * 4)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val (r, g, b, a) = pixel(x, y)
                val i = (y * width + x) * 4
                out[i] = r.toByte()
                out[i + 1] = g.toByte()
                out[i + 2] = b.toByte()
                out[i + 3] = a.toByte()
            }
        }
        return out
    }

    private fun argbFrame(
        width: Int,
        height: Int,
        pixel: (x: Int, y: Int) -> IntArray,
    ): IntArray {
        val out = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val (r, g, b, a) = pixel(x, y)
                out[y * width + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return out
    }

    private fun solid(
        width: Int,
        height: Int,
        r: Int,
        g: Int,
        b: Int,
        a: Int = 255,
    ): ByteArray = rgbaFrame(width, height) { _, _ -> intArrayOf(r, g, b, a) }

    private fun peakIndex(density: FloatArray): Int = density.indexOfFirst { it == density.max() }

    private fun assertFinite(values: FloatArray) = values.forEach { assertTrue("non-finite $it", it.isFinite()) }

    @Test
    fun `pure black frame clips shadows and peaks vectorscope center`() {
        val frame = VideoScopeAnalyzer.analyzeRgba8888(solid(4, 2, 0, 0, 0), 4, 2)
        val histogram = requireNotNull(frame.histogram)
        assertEquals(1f, histogram.lumaNormalized[0])
        assertEquals(1f, histogram.shadowClipFraction)
        assertEquals(0f, histogram.meanLuma)
        val vs = requireNotNull(frame.vectorscope)
        val peak = peakIndex(vs.density)
        assertEquals(vs.size / 2, peak % vs.size)
        assertEquals(vs.size / 2, peak / vs.size)
    }

    @Test
    fun `pure white frame clips highlights and peaks vectorscope center`() {
        val frame = VideoScopeAnalyzer.analyzeRgba8888(solid(4, 2, 255, 255, 255), 4, 2)
        val histogram = requireNotNull(frame.histogram)
        assertEquals(1f, histogram.lumaNormalized[255])
        assertEquals(1f, histogram.highlightClipFraction)
        assertEquals(1f, histogram.meanLuma)
        val vs = requireNotNull(frame.vectorscope)
        val peak = peakIndex(vs.density)
        assertEquals(vs.size / 2, peak % vs.size)
        assertEquals(vs.size / 2, peak / vs.size)
    }

    @Test
    fun `mid gray has matching mean and median with zero chroma`() {
        val frame = VideoScopeAnalyzer.analyzeRgba8888(solid(2, 2, 128, 128, 128), 2, 2)
        val histogram = requireNotNull(frame.histogram)
        assertEquals(128f / 255f, histogram.meanLuma, 1e-6f)
        assertEquals(128f / 255f, histogram.medianLuma, 1e-6f)
        val vs = requireNotNull(frame.vectorscope)
        val peak = peakIndex(vs.density)
        assertEquals(vs.size / 2, peak % vs.size)
        assertEquals(vs.size / 2, peak / vs.size)
    }

    @Test
    fun `rec709 vs rec601 luma coefficients differ per primary`() {
        data class Case(
            val r: Int,
            val g: Int,
            val b: Int,
            val bin709: Int,
            val bin601: Int,
        )
        val cases =
            listOf(
                Case(255, 0, 0, 54, 76),
                Case(0, 255, 0, 182, 150),
                Case(0, 0, 255, 18, 29),
            )
        cases.forEach { case ->
            val bytes = solid(2, 1, case.r, case.g, case.b)
            val h709 =
                requireNotNull(
                    VideoScopeAnalyzer
                        .analyzeRgba8888(
                            bytes,
                            2,
                            1,
                            config = ScopeConfig(standard = ColorMatrixStandard.REC_709),
                        ).histogram,
                )
            val h601 =
                requireNotNull(
                    VideoScopeAnalyzer
                        .analyzeRgba8888(
                            bytes,
                            2,
                            1,
                            config = ScopeConfig(standard = ColorMatrixStandard.REC_601),
                        ).histogram,
                )
            assertTrue("709 bin ${case.bin709}", h709.lumaCounts[case.bin709] > 0)
            assertTrue("601 bin ${case.bin601}", h601.lumaCounts[case.bin601] > 0)
        }
    }

    @Test
    fun `vectorscope quadrants follow cr up and cb right`() {
        fun peak(
            r: Int,
            g: Int,
            b: Int,
        ): Pair<Int, Int> {
            val vs = requireNotNull(VideoScopeAnalyzer.analyzeRgba8888(solid(2, 2, r, g, b), 2, 2).vectorscope)
            val index = peakIndex(vs.density)
            return (index % vs.size) to (index / vs.size)
        }
        val (redCol, redRow) = peak(255, 0, 0)
        assertTrue("red cb<0 col=$redCol", redCol < 64)
        assertTrue("red cr>0 row=$redRow", redRow < 64)
        val (blueCol, blueRow) = peak(0, 0, 255)
        assertTrue("blue cb>0 col=$blueCol", blueCol > 64)
        assertTrue("blue cr<0 row=$blueRow", blueRow > 64)
        val (greenCol, greenRow) = peak(0, 255, 0)
        assertTrue("green cb<0 col=$greenCol", greenCol < 64)
        assertTrue("green cr<0 row=$greenRow", greenRow > 64)
    }

    @Test
    fun `smpte bar targets match analyzed peak bins`() {
        val size = 128
        val targets = VideoScopeAnalyzer.smpteBarTargets(ColorMatrixStandard.REC_709, 0.75f)
        assertEquals(listOf("R", "G", "B", "C", "M", "Y"), targets.map { it.label })
        val bars =
            mapOf(
                "R" to intArrayOf(191, 0, 0),
                "G" to intArrayOf(0, 191, 0),
                "B" to intArrayOf(0, 0, 191),
                "C" to intArrayOf(0, 191, 191),
                "M" to intArrayOf(191, 0, 191),
                "Y" to intArrayOf(191, 191, 0),
            )
        targets.forEach { target ->
            val (r, g, b) = bars.getValue(target.label)
            val vs = requireNotNull(VideoScopeAnalyzer.analyzeRgba8888(solid(2, 2, r, g, b), 2, 2).vectorscope)
            val index = peakIndex(vs.density)
            val expectedCol = (target.gridX * (size - 1)).roundToInt()
            val expectedRow = (target.gridY * (size - 1)).roundToInt()
            assertEquals("${target.label} col", expectedCol, index % vs.size)
            assertEquals("${target.label} row", expectedRow, index / vs.size)
        }
    }

    @Test
    fun `skin tone line vector is a unit vector at 123 degrees`() {
        val (cb, cr) = VideoScopeAnalyzer.skinToneLineVector()
        assertTrue("cb<0 $cb", cb < 0f)
        assertTrue("cr>0 $cr", cr > 0f)
        assertEquals(1f, hypot(cb, cr), 1e-3f)
    }

    @Test
    fun `unpremultiply alpha recovers full red`() {
        val bytes = solid(1, 1, 128, 0, 0, 128)
        val plain = requireNotNull(VideoScopeAnalyzer.analyzeRgba8888(bytes, 1, 1).histogram)
        val recovered =
            requireNotNull(
                VideoScopeAnalyzer
                    .analyzeRgba8888(
                        bytes,
                        1,
                        1,
                        config = ScopeConfig(unpremultiplyAlpha = true),
                    ).histogram,
            )
        assertEquals(0.2126f * (128f / 255f), plain.meanLuma, 1e-4f)
        assertEquals(0.2126f, recovered.meanLuma, 1e-4f)
    }

    @Test
    fun `zero alpha unpremultiply is finite zero`() {
        val frame =
            VideoScopeAnalyzer.analyzeRgba8888(
                solid(2, 2, 255, 128, 64, 0),
                2,
                2,
                config = ScopeConfig(unpremultiplyAlpha = true),
            )
        val histogram = requireNotNull(frame.histogram)
        assertEquals(0f, histogram.meanLuma)
        assertTrue(histogram.meanLuma.isFinite())
        assertFinite(histogram.rNormalized)
        assertFinite(requireNotNull(frame.waveform).density)
        assertFinite(requireNotNull(frame.vectorscope).density)
    }

    @Test
    fun `rgba and argb entrypoints are bit identical`() {
        val pixel = { x: Int, y: Int -> intArrayOf(x * 16, y * 32, (x + y) * 8, 255) }
        val rgba = VideoScopeAnalyzer.analyzeRgba8888(rgbaFrame(8, 4, pixel), 8, 4)
        val argb = VideoScopeAnalyzer.analyzeArgb8888(argbFrame(8, 4, pixel), 8, 4)
        assertEquals(rgba.sampledPixelCount, argb.sampledPixelCount)
        assertEquals(rgba.histogram, argb.histogram)
        assertEquals(rgba.waveform, argb.waveform)
        assertEquals(rgba.parade, argb.parade)
        assertEquals(rgba.vectorscope, argb.vectorscope)
    }

    @Test
    fun `padded row strides ignore padding bytes`() {
        val width = 4
        val height = 2
        val tight = rgbaFrame(width, height) { x, _ -> intArrayOf(x * 40, 255 - x * 40, x * 10, 255) }
        val pad = 8
        val padded = ByteArray((width * 4 + pad) * height) { 0xFF.toByte() }
        for (y in 0 until height) {
            for (x in 0 until width * 4) {
                padded[y * (width * 4 + pad) + x] = tight[y * width * 4 + x]
            }
        }
        val a = VideoScopeAnalyzer.analyzeRgba8888(tight, width, height)
        val b = VideoScopeAnalyzer.analyzeRgba8888(padded, width, height, rowStrideBytes = width * 4 + pad)
        assertEquals(a.histogram, b.histogram)
        assertEquals(a.waveform, b.waveform)
        assertEquals(a.parade, b.parade)
        assertEquals(a.vectorscope, b.vectorscope)

        val argb = argbFrame(width, height) { x, _ -> intArrayOf(x * 40, 255 - x * 40, x * 10, 255) }
        val paddedArgb = IntArray((width + 3) * height) { -1 }
        for (y in 0 until height) {
            for (x in 0 until width) {
                paddedArgb[y * (width + 3) + x] = argb[y * width + x]
            }
        }
        assertEquals(
            VideoScopeAnalyzer.analyzeArgb8888(argb, width, height).histogram,
            VideoScopeAnalyzer.analyzeArgb8888(paddedArgb, width, height, rowStridePixels = width + 3).histogram,
        )
    }

    @Test
    fun `sample stride reduces sampled pixel count`() {
        val bytes = rgbaFrame(16, 8) { x, y -> intArrayOf(x * 8, y * 8, 128, 255) }
        val counts =
            listOf(1, 2, 4).map { stride ->
                val frame =
                    VideoScopeAnalyzer.analyzeRgba8888(
                        bytes,
                        16,
                        8,
                        config = ScopeConfig(sampleStride = stride),
                    )
                assertFinite(requireNotNull(frame.waveform).density)
                frame.sampledPixelCount
            }
        assertEquals(listOf(8 * 16, 4 * 16, 2 * 16), counts)
    }

    @Test
    fun `log scale lifts sparse density above linear`() {
        // 8x1 frame: six black pixels, one mid, one white -> skewed counts.
        val bytes =
            rgbaFrame(8, 1) { x, _ ->
                when (x) {
                    7 -> intArrayOf(255, 255, 255, 255)
                    6 -> intArrayOf(128, 128, 128, 255)
                    else -> intArrayOf(0, 0, 0, 255)
                }
            }
        val log =
            requireNotNull(
                VideoScopeAnalyzer.analyzeRgba8888(bytes, 8, 1, config = ScopeConfig(logScale = true)).waveform,
            )
        val linear =
            requireNotNull(
                VideoScopeAnalyzer.analyzeRgba8888(bytes, 8, 1, config = ScopeConfig(logScale = false)).waveform,
            )
        val maxCount = 6f
        val denom = kotlin.math.ln(1.0 + maxCount).toFloat()
        val expectedLog = kotlin.math.ln(1.0 + 1).toFloat() / denom
        val expectedLinear = 1f / maxCount
        val index = linear.density.indexOfFirst { it == expectedLinear }
        assertTrue("mid density present", index >= 0)
        assertTrue(
            "log ${log.density[index]} > linear ${linear.density[index]}",
            log.density[index] > linear.density[index],
        )
        assertEquals(expectedLog, log.density[index], 1e-6f)
    }

    @Test
    fun `selective config flags return null only for disabled scopes`() {
        val bytes = solid(2, 2, 10, 20, 30)
        val frame =
            VideoScopeAnalyzer.analyzeRgba8888(
                bytes,
                2,
                2,
                config =
                    ScopeConfig(
                        includeHistogram = false,
                        includeWaveform = true,
                        includeParade = false,
                        includeVectorscope = true,
                    ),
            )
        assertEquals(null, frame.histogram)
        assertTrue(frame.waveform != null)
        assertEquals(null, frame.parade)
        assertTrue(frame.vectorscope != null)
    }

    @Test
    fun `waveform and parade map bright values to the top row`() {
        val bytes =
            rgbaFrame(4, 4) { _, y ->
                if (y < 2) intArrayOf(255, 255, 255, 255) else intArrayOf(0, 0, 0, 255)
            }
        val frame = VideoScopeAnalyzer.analyzeRgba8888(bytes, 4, 4)
        val waveform = requireNotNull(frame.waveform)
        val parade = requireNotNull(frame.parade)
        val topRow = 0
        val bottomRow = waveform.rows - 1
        val topSum = (0 until waveform.columns).sumOf { waveform.density[topRow * waveform.columns + it].toDouble() }
        val bottomSum =
            (0 until waveform.columns).sumOf {
                waveform.density[bottomRow * waveform.columns + it]
                    .toDouble()
            }
        assertTrue("top $topSum > bottom $bottomSum", topSum > bottomSum)
        val rTop = (0 until parade.columns).sumOf { parade.rDensity[topRow * parade.columns + it].toDouble() }
        val rBottom = (0 until parade.columns).sumOf { parade.rDensity[bottomRow * parade.columns + it].toDouble() }
        assertTrue("r top $rTop > r bottom $rBottom", rTop > rBottom)
    }

    @Test
    fun `percentiles are ordered on a uniform ramp`() {
        val bytes = rgbaFrame(256, 1) { x, _ -> intArrayOf(x, x, x, 255) }
        val histogram = requireNotNull(VideoScopeAnalyzer.analyzeRgba8888(bytes, 256, 1).histogram)
        assertTrue(
            "p05 ${histogram.p05Luma} <= median ${histogram.medianLuma} <= p95 ${histogram.p95Luma}",
            histogram.p05Luma <= histogram.medianLuma && histogram.medianLuma <= histogram.p95Luma,
        )
        assertTrue(histogram.p05Luma in 0f..1f)
        assertTrue(histogram.p95Luma in 0f..1f)
    }

    @Test
    fun `zero and negative dimensions are safe`() {
        listOf(0, -4).forEach { bad ->
            val frame = VideoScopeAnalyzer.analyzeRgba8888(ByteArray(0), bad, 2)
            assertEquals(0, frame.sampledPixelCount)
            assertEquals(0, frame.width)
            val argb = VideoScopeAnalyzer.analyzeArgb8888(IntArray(0), 4, bad)
            assertEquals(0, argb.sampledPixelCount)
            assertEquals(0, argb.height)
        }
    }

    @Test
    fun `invalid strides return empty frames`() {
        val rgba = VideoScopeAnalyzer.analyzeRgba8888(ByteArray(64), 4, 4, rowStrideBytes = 15)
        assertEquals(0, rgba.sampledPixelCount)
        assertEquals(4, rgba.width)
        val argb = VideoScopeAnalyzer.analyzeArgb8888(IntArray(64), 4, 4, rowStridePixels = 3)
        assertEquals(0, argb.sampledPixelCount)
    }

    @Test
    fun `truncated buffers never throw`() {
        val rgba = VideoScopeAnalyzer.analyzeRgba8888(ByteArray(12), 100, 100)
        assertTrue(rgba.sampledPixelCount <= 3)
        val huge = VideoScopeAnalyzer.analyzeRgba8888(ByteArray(12), 10_000, 10_000)
        assertTrue(huge.sampledPixelCount <= 3)
        val argb = VideoScopeAnalyzer.analyzeArgb8888(IntArray(5), 10_000, 10_000)
        assertTrue(argb.sampledPixelCount <= 5)
    }

    @Test
    fun `huge dimensions with oversized stride do not overflow`() {
        val frame =
            VideoScopeAnalyzer.analyzeRgba8888(
                ByteArray(16),
                width = Int.MAX_VALUE,
                height = Int.MAX_VALUE,
                rowStrideBytes = Int.MAX_VALUE,
            )
        assertEquals(0, frame.sampledPixelCount)
        assertFinite(requireNotNull(frame.histogram).lumaNormalized)
    }

    @Test
    fun `invalid config values are sanitized`() {
        val bytes = solid(4, 2, 40, 80, 120)
        val frame =
            VideoScopeAnalyzer.analyzeRgba8888(
                bytes,
                4,
                2,
                config =
                    ScopeConfig(
                        waveformColumns = 0,
                        waveformRows = 0,
                        vectorscopeSize = -1,
                        sampleStride = 0,
                    ),
            )
        assertEquals(4 * 2, frame.sampledPixelCount)
        val waveform = requireNotNull(frame.waveform)
        assertEquals(1, waveform.columns)
        assertEquals(1, waveform.rows)
        assertEquals(8, requireNotNull(frame.vectorscope).size)
        assertFinite(waveform.density)
    }

    @Test
    fun `deterministic repeated runs compare equal`() {
        val bytes = rgbaFrame(12, 8) { x, y -> intArrayOf((x * 21) % 256, (y * 31) % 256, (x * 7 + y * 13) % 256, 255) }
        val first = VideoScopeAnalyzer.analyzeRgba8888(bytes, 12, 8)
        val second = VideoScopeAnalyzer.analyzeRgba8888(bytes, 12, 8)
        assertEquals(first, second)
        assertEquals(first.hashCode(), second.hashCode())
        assertTrue(
            first.histogram != null && first.waveform != null && first.parade != null && first.vectorscope != null,
        )
        assertTrue(abs(first.histogram!!.meanLuma - second.histogram!!.meanLuma) == 0f)
    }
}
