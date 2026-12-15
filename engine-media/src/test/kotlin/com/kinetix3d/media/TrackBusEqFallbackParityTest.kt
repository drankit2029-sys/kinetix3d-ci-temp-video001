package com.kinetix3d.media

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TrackBusEqFallbackParityTest {
    /** Plain RBJ direct-form-I biquad used as the independent reference. */
    private class RbjBiquad(
        private val b0: Float,
        private val b1: Float,
        private val b2: Float,
        private val a1: Float,
        private val a2: Float,
    ) {
        private var x1 = 0f
        private var x2 = 0f
        private var y1 = 0f
        private var y2 = 0f

        fun process(x: Float): Float {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1
            x1 = x
            y2 = y1
            y1 = y
            return y
        }
    }

    private fun shelf(rate: Float, freq: Float, gainDb: Float, high: Boolean): RbjBiquad {
        val a = 10f.pow(gainDb / 40f)
        val w0 = 2f * PI.toFloat() * freq / rate
        val cosW = cos(w0)
        val alpha = sin(w0) / 2f * sqrt(2f)
        val twoSqrtAAlpha = 2f * sqrt(a) * alpha
        val a0: Float
        val b0: Float
        val b1: Float
        val b2: Float
        val a1: Float
        val a2: Float
        if (high) {
            b0 = a * ((a + 1f) + (a - 1f) * cosW + twoSqrtAAlpha)
            b1 = -2f * a * ((a - 1f) + (a + 1f) * cosW)
            b2 = a * ((a + 1f) + (a - 1f) * cosW - twoSqrtAAlpha)
            a0 = (a + 1f) - (a - 1f) * cosW + twoSqrtAAlpha
            a1 = 2f * ((a - 1f) - (a + 1f) * cosW)
            a2 = (a + 1f) - (a - 1f) * cosW - twoSqrtAAlpha
        } else {
            b0 = a * ((a + 1f) - (a - 1f) * cosW + twoSqrtAAlpha)
            b1 = 2f * a * ((a - 1f) - (a + 1f) * cosW)
            b2 = a * ((a + 1f) - (a - 1f) * cosW - twoSqrtAAlpha)
            a0 = (a + 1f) + (a - 1f) * cosW + twoSqrtAAlpha
            a1 = -2f * ((a - 1f) + (a + 1f) * cosW)
            a2 = (a + 1f) + (a - 1f) * cosW - twoSqrtAAlpha
        }
        return RbjBiquad(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
    }

    private fun sine(
        frames: Int,
        freq: Double,
        amplitude: Double,
        channels: Int = 1,
    ): FloatArray {
        val out = FloatArray(frames * channels)
        for (i in 0 until frames) {
            val value = (amplitude * sin(2.0 * PI * freq * i / 48_000.0)).toFloat()
            for (c in 0 until channels) out[i * channels + c] = value
        }
        return out
    }

    private fun rms(samples: FloatArray): Float {
        var sum = 0.0
        for (s in samples) sum += s.toDouble() * s
        return sqrt(sum / samples.size).toFloat()
    }

    private fun maxDiff(
        a: FloatArray,
        b: FloatArray,
    ): Float {
        var diff = 0f
        for (i in a.indices) diff = maxOf(diff, abs(a[i] - b[i]))
        return diff
    }

    @Test
    fun `flat EQ is bit exact identity and leaves state zero`() {
        val samples = sine(1_024, 440.0, 0.5, channels = 2)
        val original = samples.copyOf()
        val state = FloatArray(12)
        MasterAudioDspFallback.applyEq(samples, 1_024, 0f, 0f, 0f, 48_000f, 2, state)
        assertTrue(samples.contentEquals(original))
        assertTrue(state.all { it == 0f })
    }

    @Test
    fun `low shelf boost increases 100Hz RMS and matches exact RBJ biquad reference within 1e-5`() {
        val frames = 4_096
        val input = sine(frames, 100.0, 0.1)
        val samples = input.copyOf()
        MasterAudioDspFallback.applyEq(samples, frames, 6f, 0f, 0f, 48_000f, 1, FloatArray(6))
        val reference = shelf(48_000f, 200f, 6f, high = false)
        val expected = FloatArray(frames) { reference.process(input[it]) }
        assertTrue(rms(samples) > rms(input), "low shelf boost must raise 100 Hz RMS")
        val diff = maxDiff(samples, expected)
        assertTrue(diff < 1e-5f, "low shelf parity diff=$diff")
    }

    @Test
    fun `mid peak cut attenuates 1kHz RMS while sparing 100Hz and 8kHz`() {
        fun ratio(freq: Double): Float {
            val input = sine(4_096, freq, 0.5)
            val samples = input.copyOf()
            MasterAudioDspFallback.applyEq(samples, 4_096, 0f, -6f, 0f, 48_000f, 1, FloatArray(6))
            return rms(samples) / rms(input)
        }

        val at1k = ratio(1_000.0)
        assertTrue(at1k < 0.6f, "1 kHz must be cut, ratio=$at1k")
        assertTrue(ratio(100.0) > 0.9f, "100 Hz must be spared")
        assertTrue(ratio(8_000.0) > 0.85f, "8 kHz must be spared")
    }

    @Test
    fun `high shelf cut attenuates 8kHz RMS and matches exact RBJ biquad reference within 1e-5`() {
        val frames = 4_096
        val input = sine(frames, 8_000.0, 0.1)
        val samples = input.copyOf()
        MasterAudioDspFallback.applyEq(samples, frames, 0f, 0f, -6f, 48_000f, 1, FloatArray(6))
        val reference = shelf(48_000f, 4_000f, -6f, high = true)
        val expected = FloatArray(frames) { reference.process(input[it]) }
        assertTrue(rms(samples) < rms(input), "high shelf cut must lower 8 kHz RMS")
        val diff = maxDiff(samples, expected)
        assertTrue(diff < 1e-5f, "high shelf parity diff=$diff")
    }

    @Test
    fun `stereo state carries seamlessly across split blocks within 1e-6`() {
        val frames = 4_096
        val input = sine(frames, 440.0, 0.5, channels = 2)
        val oneShot = input.copyOf()
        MasterAudioDspFallback.applyEq(oneShot, frames, 4f, -3f, 2f, 48_000f, 2, FloatArray(12))
        val split = input.copyOf()
        val state = FloatArray(12)
        MasterAudioDspFallback.applyEq(split, frames / 2, 4f, -3f, 2f, 48_000f, 2, state)
        val tail = split.copyOfRange(frames, frames * 2)
        MasterAudioDspFallback.applyEq(tail, frames / 2, 4f, -3f, 2f, 48_000f, 2, state)
        System.arraycopy(tail, 0, split, frames, tail.size)
        val diff = maxDiff(oneShot, split)
        assertTrue(diff < 1e-6f, "split-block stereo parity diff=$diff")
    }

    @Test
    fun `partial frameCount processes only requested prefix and leaves tail untouched`() {
        val samples = sine(200, 440.0, 0.5, channels = 2)
        val original = samples.copyOf()
        MasterAudioDspFallback.applyEq(samples, 100, 6f, 0f, 0f, 48_000f, 2, FloatArray(12))
        var prefixChanged = false
        for (i in 0 until 200) {
            if (samples[i] != original[i]) prefixChanged = true
        }
        for (i in 200 until samples.size) {
            assertEquals(original[i], samples[i], "tail sample $i must be untouched")
        }
        assertTrue(prefixChanged, "processed prefix must change")
    }

    @Test
    fun `applyEqSafe delegates cleanly to fallback on host JVM without throwing`() {
        val frames = 1_024
        val input = sine(frames, 440.0, 0.5, channels = 2)
        val safe = input.copyOf()
        val safeState = FloatArray(12)
        KinetixAudioNative.applyEqSafe(safe, frames, 6f, -3f, 4f, 48_000f, 2, safeState)
        val fallback = input.copyOf()
        val fallbackState = FloatArray(12)
        MasterAudioDspFallback.applyEq(fallback, frames, 6f, -3f, 4f, 48_000f, 2, fallbackState)
        val diff = maxDiff(safe, fallback)
        assertTrue(diff < 1e-5f, "applyEqSafe parity diff=$diff")
        assertTrue(safeState.all { it.isFinite() })
    }

    @Test
    fun `non finite input samples do not poison EQ biquad state`() {
        val frames = 8_192
        val clean = sine(frames, 440.0, 0.5)
        val dirty = clean.copyOf()
        dirty[100] = Float.NaN
        dirty[201] = Float.POSITIVE_INFINITY
        dirty[302] = Float.NEGATIVE_INFINITY
        val cleanState = FloatArray(6)
        MasterAudioDspFallback.applyEq(clean, frames, 6f, 0f, 0f, 48_000f, 1, cleanState)
        val dirtyState = FloatArray(6)
        MasterAudioDspFallback.applyEq(dirty, frames, 6f, 0f, 0f, 48_000f, 1, dirtyState)
        assertTrue(dirty.all { it.isFinite() })
        assertTrue(dirtyState.all { it.isFinite() }, "state must stay finite: ${dirtyState.toList()}")
        var tailDiff = 0f
        for (i in frames - 500 until frames) tailDiff = maxOf(tailDiff, abs(dirty[i] - clean[i]))
        assertTrue(tailDiff < 1e-4f, "tail must converge after non-finite inputs, diff=$tailDiff")
    }

    @Test
    fun `processMasterBlock low shelf matches fixed RBJ low shelf formula within 1e-5`() {
        val frames = 4_096
        val input = sine(frames, 100.0, 0.1, channels = 2)
        val samples = input.copyOf()
        MasterAudioDspFallback.processMasterBlock(
            samples,
            frames,
            48_000f,
            1f,
            6f,
            0f,
            0f,
            false,
            0f,
            1f,
            10f,
            120f,
            0f,
            1f,
            FloatArray(16),
            FloatArray(2),
        )
        val left = shelf(48_000f, 200f, 6f, high = false)
        val right = shelf(48_000f, 200f, 6f, high = false)
        val expected = FloatArray(input.size) { if (it % 2 == 0) left.process(input[it]) else right.process(input[it]) }
        val diff = maxDiff(samples, expected)
        assertTrue(diff < 1e-5f, "master low shelf parity diff=$diff")
    }

    @Test
    fun `non finite DSP parameters NaN and Inf are sanitized without poisoning state`() {
        val frames = 512
        val input = sine(frames, 440.0, 0.5, channels = 2)
        val eq = input.copyOf()
        val eqState = FloatArray(12)
        MasterAudioDspFallback.applyEq(
            eq,
            frames,
            Float.NaN,
            Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY,
            48_000f,
            2,
            eqState,
        )
        assertTrue(eq.contentEquals(input), "NaN/Inf bands sanitize to flat EQ")
        assertTrue(eqState.all { it == 0f })
        val master = input.copyOf()
        val masterEqState = FloatArray(16)
        val compState = FloatArray(2)
        MasterAudioDspFallback.processMasterBlock(
            master,
            frames,
            Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN,
            true,
            Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN,
            masterEqState,
            compState,
        )
        assertTrue(master.all { it.isFinite() }, "output must stay finite")
        assertTrue(masterEqState.all { it.isFinite() }, "eq state must stay finite")
        assertTrue(compState.all { it.isFinite() }, "comp state must stay finite")
    }
}
