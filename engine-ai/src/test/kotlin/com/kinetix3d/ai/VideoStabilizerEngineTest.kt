package com.kinetix3d.ai

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** TASK-048 WS-1: pure-JVM coverage for [VideoStabilizerEngine]. */
class VideoStabilizerEngineTest {
    private val width = 160
    private val height = 90

    private fun pattern(
        x: Int,
        y: Int,
    ): Byte {
        val value = 128.0 + 60.0 * sin(x * 0.31) + 40.0 * cos(y * 0.23) + 30.0 * sin((x + y) * 0.17)
        return value.coerceIn(0.0, 255.0).toInt().toByte()
    }

    private fun frameWithShift(
        shiftX: Double,
        shiftY: Double,
        shear: Double = 0.0,
    ): LumaFrameBuffer {
        val bytes =
            ByteArray(width * height) { idx ->
                val x = idx % width
                val y = idx / width
                val srcX = (x - shiftX - shear * y).toInt().coerceIn(0, width - 1)
                val srcY = (y - shiftY).toInt().coerceIn(0, height - 1)
                pattern(srcX, srcY)
            }
        return LumaFrameBuffer(width, height, bytes)
    }

    private fun shakySequence(count: Int = 12): List<LumaFrameBuffer> =
        (0 until count).map { i ->
            frameWithShift(
                shiftX = 1.5 * i + 3.0 * sin(i * 1.7),
                shiftY = 2.0 * cos(i * 2.3),
            )
        }

    private fun rms(values: List<Float>): Double {
        if (values.isEmpty()) return 0.0
        return sqrt(values.sumOf { it.toDouble() * it }.toDouble() / values.size)
    }

    @Test
    fun `shaky sequence reduces rms jitter and keeps a valid crop`() {
        val result = VideoStabilizerEngine().stabilize(shakySequence())
        assertEquals(12, result.samples.size)
        assertTrue("autoCropScale ${result.autoCropScale}", result.autoCropScale in 1.0f..1.5f)

        fun jitter(values: List<Float>): Double {
            // High-pass: remove the intentional pan trend with a 5-tap moving average.
            val window = 5
            val trend =
                values.indices.map { i ->
                    values.subList(maxOf(0, i - window / 2), minOf(values.size, i + window / 2 + 1)).average().toFloat()
                }
            return rms(values.indices.map { values[it] - trend[it] })
        }
        val raw = jitter(result.samples.map { it.dx })
        var rawPos = 0.0
        var lastStabilized = 0.0
        val stabilizedDeltas =
            result.samples.map {
                rawPos += it.dx
                val stabilized = rawPos + it.correctionDx
                val delta = stabilized - lastStabilized
                lastStabilized = stabilized
                delta.toFloat()
            }
        val corrected = jitter(stabilizedDeltas)
        assertTrue("raw rms $raw corrected rms $corrected", raw > 0.0)
        assertTrue("jitter reduction below 70%: raw=$raw corrected=$corrected", corrected <= raw * 0.3)
    }

    @Test
    fun `rolling shutter shear is estimated only when enabled`() {
        val sheared = (0 until 8).map { i -> frameWithShift(i * 0.5, 0.0, shear = 0.05 * i) }
        val corrected = VideoStabilizerEngine().stabilize(sheared).samples
        assertTrue(
            "expected non-zero skewX estimation, got ${corrected.map { it.skewX }}",
            corrected.any { abs(it.skewX) > 0.005f && it.skewX.isFinite() },
        )
        val disabled =
            VideoStabilizerEngine().stabilize(sheared, config = StabilizerConfig(correctRollingShutter = false)).samples
        assertTrue("skewX must stay zero when disabled", disabled.all { it.skewX == 0f })
    }

    @Test
    fun `static uniform frames are degenerate safe`() {
        val frames = (0 until 5).map { LumaFrameBuffer(width, height, ByteArray(width * height) { 0x80.toByte() }) }
        val result = VideoStabilizerEngine().stabilize(frames)
        assertEquals(5, result.samples.size)
        assertEquals(1f, result.autoCropScale)
        assertTrue("averageConfidence ${result.averageConfidence}", result.averageConfidence in 0f..1f)
        result.samples.forEach {
            assertEquals(0f, it.correctionDx)
            assertEquals(0f, it.correctionDy)
            assertEquals(1f, it.correctionScale)
            assertTrue(it.dScale.isFinite() && it.dThetaRad.isFinite())
        }
    }

    @Test
    fun `empty single and zero strength are identity safe`() {
        val engine = VideoStabilizerEngine()
        val empty = engine.stabilize(emptyList())
        assertTrue(empty.samples.isEmpty())
        assertEquals(1f, empty.autoCropScale)
        assertEquals(0f, empty.averageConfidence)
        assertEquals(1, empty.cornerPinCurves.tlX.keyframes.size)
        assertEquals(
            0f,
            empty.cornerPinCurves.tlX.keyframes[0]
                .value,
        )

        val single = engine.stabilize(listOf(frameWithShift(0.0, 0.0)))
        assertEquals(1, single.samples.size)
        assertEquals(1f, single.averageConfidence)
        assertEquals(1f, single.autoCropScale)

        val zero = engine.stabilize(shakySequence(6), config = StabilizerConfig(strength = 0f))
        assertEquals(6, zero.samples.size)
        assertEquals(1f, zero.autoCropScale)
        zero.samples.forEach {
            assertEquals(0f, it.correctionDx)
            assertEquals(0f, it.correctionDy)
            assertEquals(1f, it.correctionScale)
        }
    }

    @Test
    fun `corner pin curves are strictly increasing and bounded`() {
        val result = VideoStabilizerEngine().stabilize(shakySequence())
        val curves =
            listOf(
                result.cornerPinCurves.tlX,
                result.cornerPinCurves.tlY,
                result.cornerPinCurves.trX,
                result.cornerPinCurves.trY,
                result.cornerPinCurves.brX,
                result.cornerPinCurves.brY,
                result.cornerPinCurves.blX,
                result.cornerPinCurves.blY,
            )
        curves.forEach { curve ->
            val times = curve.keyframes.map { it.timeUs }
            assertEquals(times.size, times.distinct().size)
            assertTrue("not increasing: $times", times.zipWithNext().all { (a, b) -> b > a })
            curve.keyframes.forEach {
                assertTrue("non-finite ${it.value}", it.value.isFinite())
                assertTrue("unbounded ${it.value}", abs(it.value) <= 10f)
            }
        }
    }

    @Test
    fun `cooperative cancellation throws cleanly`() {
        val frames = shakySequence(10)
        var calls = 0
        assertFailsWith<CancellationException> {
            VideoStabilizerEngine().stabilize(frames, shouldCancel = { calls++ >= 2 })
        }
        assertTrue("frames list must stay untouched", frames.size == 10)
        assertFailsWith<CancellationException> {
            VideoStabilizerEngine().stabilize(frames, shouldCancel = { true })
        }
    }

    @Test
    fun `config validates bounds`() {
        assertFailsWith<IllegalArgumentException> { StabilizerConfig(gridCols = 1) }
        assertFailsWith<IllegalArgumentException> { StabilizerConfig(strength = 1.5f) }
        assertFailsWith<IllegalArgumentException> { StabilizerConfig(gridMarginNorm = 0.5f) }
        val default = StabilizerConfig()
        val fovCheck = hypot(default.viewportWidth.toDouble(), default.viewportHeight.toDouble())
        assertTrue(fovCheck > 0.0 && (2 * PI).isFinite())
    }
}
