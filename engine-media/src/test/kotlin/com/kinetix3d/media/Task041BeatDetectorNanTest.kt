package com.kinetix3d.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TASK-041 WS-1: non-finite envelope/sensitivity guards in the beat detector. */
class Task041BeatDetectorNanTest {
    @Test
    fun `envelope sampleAt sanitizes non finite end values`() {
        val hop = 1_000L
        assertEquals(0f, AudioEnvelope(hop, floatArrayOf(Float.NaN)).sampleAt(0L))
        assertEquals(0f, AudioEnvelope(hop, floatArrayOf(Float.POSITIVE_INFINITY)).sampleAt(5L))
        assertEquals(0f, AudioEnvelope(hop, floatArrayOf(0.5f, Float.NEGATIVE_INFINITY)).sampleAt(1_000L))
    }

    @Test
    fun `envelope sampleAt sanitizes non finite midpoint interpolation`() {
        val hop = 1_000L
        assertEquals(0.4f, AudioEnvelope(hop, floatArrayOf(Float.NaN, 0.8f)).sampleAt(500L))
        assertEquals(0.2f, AudioEnvelope(hop, floatArrayOf(0.4f, Float.NaN)).sampleAt(500L))
    }

    @Test
    fun `analyzePcm16 treats non finite sensitivity as 0_5`() {
        val pcm = clickTrack()
        val expected = BeatDetector.analyzePcm16(pcm, SAMPLE_RATE, sensitivity = 0.5f)
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            val actual = BeatDetector.analyzePcm16(pcm, SAMPLE_RATE, sensitivity = bad)
            assertEquals(expected.beatPtsUs, actual.beatPtsUs)
            assertEquals(expected.bpm, actual.bpm)
        }
    }

    @Test
    fun `analyzePcm16 clamps finite sensitivity`() {
        val pcm = clickTrack()
        val low = BeatDetector.analyzePcm16(pcm, SAMPLE_RATE, sensitivity = 0f)
        assertEquals(low.beatPtsUs, BeatDetector.analyzePcm16(pcm, SAMPLE_RATE, sensitivity = -5f).beatPtsUs)
        val high = BeatDetector.analyzePcm16(pcm, SAMPLE_RATE, sensitivity = 1f)
        assertEquals(high.beatPtsUs, BeatDetector.analyzePcm16(pcm, SAMPLE_RATE, sensitivity = 5f).beatPtsUs)
    }

    @Test
    fun `envelope sampleAt interpolates and clamps finite values`() {
        val env = AudioEnvelope(1_000L, floatArrayOf(0f, 1f))
        assertEquals(0f, env.sampleAt(0L))
        assertEquals(0.5f, env.sampleAt(500L))
        assertEquals(1f, env.sampleAt(1_000L))
        assertEquals(1f, env.sampleAt(10_000L))
        assertEquals(1f, AudioEnvelope(1_000L, floatArrayOf(2f)).sampleAt(0L))
        assertTrue(AudioEnvelope(1_000L, floatArrayOf(-1f)).sampleAt(0L) == 0f)
    }

    private fun clickTrack(): ShortArray {
        val samples = ShortArray(SAMPLE_RATE * 2)
        val period = SAMPLE_RATE / 4
        for (i in samples.indices) {
            samples[i] = if (i % period < 64) Short.MAX_VALUE else 0
        }
        return samples
    }

    private companion object {
        const val SAMPLE_RATE = 8_000
    }
}
