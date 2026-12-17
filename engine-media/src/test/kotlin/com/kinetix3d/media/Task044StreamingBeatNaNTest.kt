package com.kinetix3d.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

class Task044StreamingBeatNaNTest {
    @Test
    fun `biquad filters produce finite output for NaN cutoff and invalid q`() {
        val filters =
            listOf(
                BiquadFilter.lowPass(sampleRate = 48_000, cutoffHz = Float.NaN, q = 0f),
                BiquadFilter.bandPass(sampleRate = 48_000, cutoffHz = Float.NaN, q = -1f),
                BiquadFilter.highPass(sampleRate = 48_000, cutoffHz = Float.NaN, q = Float.NaN),
            )
        for (filter in filters) {
            var out = 0f
            for (i in 0 until 512) {
                out = filter.process(if (i % 64 == 0) 1f else 0f)
                assertTrue("expected finite output at sample $i", out.isFinite())
            }
            assertTrue(abs(out) <= 10f)
        }
    }

    @Test
    fun `streaming beat accumulator detects beats when sensitivity is NaN`() {
        val acc = StreamingBeatAccumulator(sampleRate = 48_000, hopSize = 512)
        feedPulsedSignal(acc, pulses = 8, gapSamples = 12_000)
        val result = acc.finish(sensitivity = Float.NaN, minSpacingMs = 150)
        assertTrue("expected beats with NaN sensitivity", result.beatPtsUs.isNotEmpty())
        assertTrue(result.bpm.isFinite())
        assertTrue(result.envelope.rms.isNotEmpty())
    }

    @Test
    fun `streaming beat accumulator clamps infinite sensitivity safely`() {
        val accPos = StreamingBeatAccumulator(sampleRate = 48_000, hopSize = 512)
        feedPulsedSignal(accPos, pulses = 8, gapSamples = 12_000)
        val pos = accPos.finish(sensitivity = Float.POSITIVE_INFINITY, minSpacingMs = 150)
        val accNeg = StreamingBeatAccumulator(sampleRate = 48_000, hopSize = 512)
        feedPulsedSignal(accNeg, pulses = 8, gapSamples = 12_000)
        val neg = accNeg.finish(sensitivity = Float.NEGATIVE_INFINITY, minSpacingMs = 150)
        assertTrue(pos.beatPtsUs.isNotEmpty())
        assertTrue(neg.beatPtsUs.size <= pos.beatPtsUs.size + 2)
        assertTrue(pos.bpm.isFinite() && neg.bpm.isFinite())
    }

    @Test
    fun `finite bpm and envelopes remain valid for normal signal`() {
        val acc = StreamingBeatAccumulator(sampleRate = 48_000, hopSize = 512)
        feedPulsedSignal(acc, pulses = 10, gapSamples = 12_000)
        val result = acc.finish(sensitivity = 0.5f, minSpacingMs = 150)
        assertTrue(result.beatPtsUs.isNotEmpty())
        assertTrue(result.bpm > 0f)
        assertEquals(result.envelope.rms.size, result.threeBand.bass.rms.size)
        assertTrue(result.envelope.rms.all { it.isFinite() && it >= 0f })
    }

    private fun feedPulsedSignal(
        acc: StreamingBeatAccumulator,
        pulses: Int,
        gapSamples: Int,
    ) {
        val pulseSamples = 2_000
        val scratch = FloatArray(2)
        for (p in 0 until pulses) {
            for (i in 0 until pulseSamples) {
                val t = i / 48_000f
                val v = (sin(2.0 * Math.PI * 60.0 * t).toFloat() * 0.9f)
                scratch[0] = v
                scratch[1] = v
                acc.feedInterleavedPcmFloat(scratch, 2)
            }
            val silence = FloatArray(gapSamples * 2)
            acc.feedInterleavedPcmFloat(silence, silence.size)
        }
    }
}
