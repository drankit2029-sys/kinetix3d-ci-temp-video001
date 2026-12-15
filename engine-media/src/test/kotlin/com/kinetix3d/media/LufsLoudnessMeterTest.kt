package com.kinetix3d.media

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LufsLoudnessMeterTest {
    /** Per-channel sine amplitude for a stereo level of [dbfs] (both channels carry the same tone). */
    private fun toneAmplitude(dbfs: Double): Double = 10.0.pow(dbfs / 20.0)

    private fun processTone(
        meter: LufsLoudnessMeter,
        freqHz: Double,
        amplitude: Double,
        seconds: Double,
        channels: Int = 2,
        phase: Double = 0.0,
    ) {
        val frames = (48_000 * seconds).toInt()
        val buffer = FloatArray(frames * channels)
        for (i in 0 until frames) {
            val value = (amplitude * sin(2.0 * PI * freqHz * i / 48_000.0 + phase)).toFloat()
            for (c in 0 until channels) buffer[i * channels + c] = value
        }
        meter.process(buffer, frames, channels)
    }

    private fun processSilence(
        meter: LufsLoudnessMeter,
        seconds: Double,
    ) {
        val frames = (48_000 * seconds).toInt()
        meter.process(FloatArray(frames * 2), frames, 2)
    }

    @Test
    fun `silence produces SILENCE_LUFS across all windows`() {
        val meter = LufsLoudnessMeter()
        processSilence(meter, 1.0)
        assertEquals(LufsLoudnessMeter.SILENCE_LUFS, meter.momentaryLufs)
        assertEquals(LufsLoudnessMeter.SILENCE_LUFS, meter.shortTermLufs)
        assertEquals(LufsLoudnessMeter.SILENCE_LUFS, meter.integratedLufs)
        assertEquals(0f, meter.samplePeakLinear)
        assertEquals(0f, meter.truePeakLinear)
    }

    @Test
    fun `stereo 1kHz minus 20 dBFS sine measures minus 20 LUFS`() {
        val meter = LufsLoudnessMeter()
        processTone(meter, 1_000.0, toneAmplitude(-20.0), 3.0)
        assertTrue(abs(meter.integratedLufs - (-20f)) < 0.1f, "integrated=${meter.integratedLufs}")
    }

    @Test
    fun `stereo 997Hz 0 dBFS sine measures 0 LUFS`() {
        val meter = LufsLoudnessMeter()
        processTone(meter, 997.0, toneAmplitude(0.0), 3.0)
        assertTrue(abs(meter.integratedLufs) < 0.1f, "integrated=${meter.integratedLufs}")
    }

    @Test
    fun `mono 1kHz 0 dBFS sine measures 3_01 LU lower than stereo`() {
        val stereo = LufsLoudnessMeter()
        val mono = LufsLoudnessMeter()
        processTone(stereo, 1_000.0, toneAmplitude(0.0), 2.0, channels = 2)
        processTone(mono, 1_000.0, toneAmplitude(0.0), 2.0, channels = 1)
        val delta = stereo.integratedLufs - mono.integratedLufs
        assertTrue(abs(delta - 3.0103f) < 0.05f, "delta=$delta")
    }

    @Test
    fun `low frequency 50Hz sine is attenuated by RLB K-weighting stage`() {
        val meter = LufsLoudnessMeter()
        processTone(meter, 50.0, toneAmplitude(-20.0), 3.0)
        // 50 Hz K-weighting response is -3.934 dB: -20 - 3.934 - 0.691 = -24.625 LUFS.
        assertTrue(abs(meter.integratedLufs - (-24.625f)) < 0.2f, "integrated=${meter.integratedLufs}")
        assertTrue(meter.integratedLufs < -21f, "50 Hz must be attenuated below -20 dBFS")
    }

    @Test
    fun `high frequency 4kHz sine is boosted by 4 dB acoustic head shelf`() {
        val meter = LufsLoudnessMeter()
        processTone(meter, 4_000.0, toneAmplitude(-20.0), 3.0)
        // 4 kHz K-weighting response is +3.968 dB: -20 + 3.968 - 0.691 = -16.723 LUFS.
        assertTrue(abs(meter.integratedLufs - (-16.723f)) < 0.2f, "integrated=${meter.integratedLufs}")
        assertTrue(meter.integratedLufs > -18f, "4 kHz must be boosted above -20 dBFS")
    }

    @Test
    fun `absolute gate ignores blocks below minus 70 LUFS`() {
        val quiet = LufsLoudnessMeter()
        processTone(quiet, 1_000.0, toneAmplitude(-80.0), 2.0)
        assertEquals(LufsLoudnessMeter.SILENCE_LUFS, quiet.integratedLufs)
        val mixed = LufsLoudnessMeter()
        processTone(mixed, 1_000.0, toneAmplitude(-80.0), 0.4)
        processTone(mixed, 1_000.0, toneAmplitude(-20.0), 2.0)
        // The -80 segment is gated; only the transition blocks pull slightly below -20.
        assertTrue(mixed.integratedLufs > -21f && mixed.integratedLufs < -19f, "integrated=${mixed.integratedLufs}")
    }

    @Test
    fun `relative gate ignores quiet minus 30 LUFS tail after loud minus 10 LUFS segment`() {
        val meter = LufsLoudnessMeter()
        processTone(meter, 1_000.0, toneAmplitude(-10.0), 1.0)
        processTone(meter, 1_000.0, toneAmplitude(-30.0), 3.0)
        // Ungated energy average over all 4 s would be ~ -15.9 LUFS; the -30 tail is gated out.
        assertTrue(meter.integratedLufs > -12f, "integrated=${meter.integratedLufs}")
        assertTrue(meter.integratedLufs < -9.5f, "integrated=${meter.integratedLufs}")
    }

    @Test
    fun `short term window tracks 3 second average independently of momentary 400ms`() {
        val meter = LufsLoudnessMeter()
        processTone(meter, 1_000.0, toneAmplitude(-10.0), 2.0)
        processTone(meter, 1_000.0, toneAmplitude(-30.0), 2.0)
        assertTrue(abs(meter.momentaryLufs - (-30f)) < 0.5f, "momentary=${meter.momentaryLufs}")
        // Last 3 s = 1 s at -10 + 2 s at -30 -> ~ -14.7 LUFS.
        assertTrue(meter.shortTermLufs > -16f && meter.shortTermLufs < -13f, "shortTerm=${meter.shortTermLufs}")
        assertTrue(meter.shortTermLufs > meter.momentaryLufs + 5f, "short-term must include the loud segment")
    }

    @Test
    fun `true peak detects inter sample peak above sample peak on phase shifted 12kHz sine`() {
        val meter = LufsLoudnessMeter()
        processTone(meter, 12_000.0, 0.8, 0.5, phase = PI / 4.0)
        assertTrue(meter.samplePeakLinear < 0.6f, "samplePeak=${meter.samplePeakLinear}")
        assertTrue(meter.truePeakLinear > 0.72f, "truePeak=${meter.truePeakLinear}")
        assertTrue(meter.truePeakLinear > meter.samplePeakLinear * 1.2f)
    }

    @Test
    fun `reset clears all windows peaks and filter state cleanly`() {
        val meter = LufsLoudnessMeter()
        processTone(meter, 1_000.0, toneAmplitude(-10.0), 1.0)
        assertTrue(meter.momentaryLufs > -20f)
        meter.reset()
        assertEquals(LufsLoudnessMeter.SILENCE_LUFS, meter.momentaryLufs)
        assertEquals(LufsLoudnessMeter.SILENCE_LUFS, meter.shortTermLufs)
        assertEquals(LufsLoudnessMeter.SILENCE_LUFS, meter.integratedLufs)
        assertEquals(0f, meter.samplePeakLinear)
        assertEquals(0f, meter.truePeakLinear)
        processSilence(meter, 0.5)
        assertEquals(LufsLoudnessMeter.SILENCE_LUFS, meter.momentaryLufs)
    }

    @Test
    fun `target LUFS normalization helpers compute exact gains and clamp bounds`() {
        assertEquals(6f, LufsLoudnessMeter.normalizationGainDb(-20f, LufsLoudnessMeter.TARGET_YOUTUBE_LUFS))
        assertEquals(4f, LufsLoudnessMeter.normalizationGainDb(-20f, LufsLoudnessMeter.TARGET_PODCAST_LUFS))
        assertEquals(-3f, LufsLoudnessMeter.normalizationGainDb(-20f, LufsLoudnessMeter.TARGET_BROADCAST_LUFS))
        assertEquals(12f, LufsLoudnessMeter.normalizationGainDb(-60f, -14f))
        assertEquals(-24f, LufsLoudnessMeter.normalizationGainDb(5f, -23f))
        assertEquals(0f, LufsLoudnessMeter.normalizationGainDb(-120f, -14f))
        assertEquals(0f, LufsLoudnessMeter.normalizationGainDb(Float.NaN, -14f))
        assertEquals(0f, LufsLoudnessMeter.normalizationGainDb(-20f, Float.POSITIVE_INFINITY))
        assertTrue(abs(LufsLoudnessMeter.normalizationGainLinear(-20f, -14f) - 1.9952624f) < 1e-5f)
    }

    @Test
    fun `non finite NaN and Inf input samples are safely ignored`() {
        val frames = 96_000
        val clean = FloatArray(frames * 2)
        for (i in 0 until frames) {
            val value = (toneAmplitude(-20.0) * sin(2.0 * PI * 1_000.0 * i / 48_000.0)).toFloat()
            clean[i * 2] = value
            clean[i * 2 + 1] = value
        }
        val dirty = clean.copyOf()
        for (i in dirty.indices step 997) dirty[i] = Float.NaN
        for (i in 500 until dirty.size step 1_999) dirty[i] = Float.POSITIVE_INFINITY
        for (i in 1_500 until dirty.size step 2_003) dirty[i] = Float.NEGATIVE_INFINITY
        val cleanMeter = LufsLoudnessMeter()
        val dirtyMeter = LufsLoudnessMeter()
        cleanMeter.process(clean, frames, 2)
        dirtyMeter.process(dirty, frames, 2)
        assertTrue(dirtyMeter.momentaryLufs.isFinite())
        assertTrue(dirtyMeter.shortTermLufs.isFinite())
        assertTrue(dirtyMeter.integratedLufs.isFinite())
        assertTrue(
            abs(dirtyMeter.integratedLufs - cleanMeter.integratedLufs) < 0.1f,
            "dirty=${dirtyMeter.integratedLufs} clean=${cleanMeter.integratedLufs}",
        )
    }
}
