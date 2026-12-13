package com.kinetix3d.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AudioDuckingEnvelopeTest {
    @Test
    fun `linear fade in ramps zero half one`() {
        val duration = 1_000_000L
        val fadeIn = 400_000L
        assertEquals(0f, AudioFadeMath.fadeGainAt(0L, duration, fadeIn, 0L, FadeCurveType.LINEAR), 1e-6f)
        assertEquals(0.5f, AudioFadeMath.fadeGainAt(200_000L, duration, fadeIn, 0L, FadeCurveType.LINEAR), 1e-6f)
        assertEquals(1f, AudioFadeMath.fadeGainAt(400_000L, duration, fadeIn, 0L, FadeCurveType.LINEAR), 1e-6f)
        assertEquals(1f, AudioFadeMath.fadeGainAt(700_000L, duration, fadeIn, 0L, FadeCurveType.LINEAR), 1e-6f)
    }

    @Test
    fun `raised cosine fade in ramps zero half one`() {
        val duration = 1_000_000L
        val fadeIn = 400_000L
        assertEquals(
            0f,
            AudioFadeMath.fadeGainAt(0L, duration, fadeIn, 0L, FadeCurveType.RAISED_COSINE),
            1e-6f,
        )
        assertEquals(
            0.5f,
            AudioFadeMath.fadeGainAt(200_000L, duration, fadeIn, 0L, FadeCurveType.RAISED_COSINE),
            1e-6f,
        )
        assertEquals(
            1f,
            AudioFadeMath.fadeGainAt(400_000L, duration, fadeIn, 0L, FadeCurveType.RAISED_COSINE),
            1e-6f,
        )
        // Quarter point: raised cosine is below the linear curve.
        val raised = AudioFadeMath.fadeGainAt(100_000L, duration, fadeIn, 0L, FadeCurveType.RAISED_COSINE)
        val linear = AudioFadeMath.fadeGainAt(100_000L, duration, fadeIn, 0L, FadeCurveType.LINEAR)
        assertTrue(raised < linear, "raised=$raised linear=$linear")
    }

    @Test
    fun `linear and raised cosine fade out ramp one half zero`() {
        val duration = 1_000_000L
        val fadeOut = 400_000L
        for (curve in listOf(FadeCurveType.LINEAR, FadeCurveType.RAISED_COSINE)) {
            assertEquals(1f, AudioFadeMath.fadeGainAt(500_000L, duration, 0L, fadeOut, curve), 1e-6f)
            assertEquals(0.5f, AudioFadeMath.fadeGainAt(800_000L, duration, 0L, fadeOut, curve), 1e-6f)
            assertEquals(0f, AudioFadeMath.fadeGainAt(1_000_000L, duration, 0L, fadeOut, curve), 1e-6f)
        }
    }

    @Test
    fun `overlapping fades clamp proportionally without jump`() {
        val duration = 1_000_000L
        val fadeIn = 800_000L
        val fadeOut = 800_000L
        // Sum 1.6M > 1M: both scale by 0.625 -> 500k each.
        assertEquals(0f, AudioFadeMath.fadeGainAt(0L, duration, fadeIn, fadeOut), 1e-6f)
        assertEquals(0.5f, AudioFadeMath.fadeGainAt(250_000L, duration, fadeIn, fadeOut), 1e-6f)
        assertEquals(1f, AudioFadeMath.fadeGainAt(500_000L, duration, fadeIn, fadeOut), 1e-6f)
        assertEquals(0.5f, AudioFadeMath.fadeGainAt(750_000L, duration, fadeIn, fadeOut), 1e-6f)
        assertEquals(0f, AudioFadeMath.fadeGainAt(1_000_000L, duration, fadeIn, fadeOut), 1e-6f)
        // No discontinuity at the scaled fade boundary.
        val before = AudioFadeMath.fadeGainAt(499_999L, duration, fadeIn, fadeOut)
        val after = AudioFadeMath.fadeGainAt(500_001L, duration, fadeIn, fadeOut)
        assertTrue(kotlin.math.abs(before - after) < 0.01f, "before=$before after=$after")
    }

    @Test
    fun `db to linear is accurate`() {
        assertEquals(1f, AudioFadeMath.dbToLinear(0f), 1e-6f)
        assertEquals(0.5011872f, AudioFadeMath.dbToLinear(-6f), 1e-4f)
        assertEquals(0.25118864f, AudioFadeMath.dbToLinear(-12f), 1e-4f)
        assertEquals(3.9810717f, AudioFadeMath.dbToLinear(12f), 1e-3f)
        // Clamped to -60 dB floor.
        assertEquals(0.001f, AudioFadeMath.dbToLinear(-120f), 1e-6f)
        // Non-finite input is unity, never NaN.
        assertEquals(1f, AudioFadeMath.dbToLinear(Float.NaN), 1e-6f)
    }

    @Test
    fun `sidechain ducking attenuates ducked block above threshold`() {
        val envelope = AudioDuckingEnvelope(sampleRate = 48_000, duckGainDb = -12f)
        val trigger = FloatArray(480 * 2) { 0.5f }
        val ducked = FloatArray(480 * 2) { 1f }
        val gain = envelope.applyInPlace(trigger, ducked, channels = 2, frameLimit = 480)
        assertTrue(gain < 0.9f, "gain=$gain")
        assertTrue(ducked.last() < 0.9f, "tail=${ducked.last()}")
        assertTrue(ducked.last() < ducked.first(), "envelope should ramp down")
        assertTrue(ducked.all { it.isFinite() })
    }

    @Test
    fun `ducking releases toward unity during trigger silence`() {
        val envelope = AudioDuckingEnvelope(sampleRate = 48_000, duckGainDb = -12f)
        val loudTrigger = FloatArray(960) { 0.5f }
        val low = envelope.applyInPlace(loudTrigger, FloatArray(960) { 1f })
        val silence = FloatArray(960)
        val released = envelope.applyInPlace(silence, FloatArray(960) { 1f })
        assertTrue(released > low, "released=$released low=$low")
        assertTrue(released < 1f, "release is gradual, not instant: $released")
    }

    @Test
    fun `custom duck gain db is honored`() {
        val trigger = FloatArray(960) { 0.5f }
        val shallow = AudioDuckingEnvelope(sampleRate = 48_000, duckGainDb = -12f)
        val deep = AudioDuckingEnvelope(sampleRate = 48_000, duckGainDb = -14f)
        val shallowGain = shallow.applyInPlace(trigger, FloatArray(960) { 1f })
        val deepGain = deep.applyInPlace(trigger, FloatArray(960) { 1f })
        assertTrue(deepGain < shallowGain, "deep=$deepGain shallow=$shallowGain")
        // Both converge below unity toward their distinct targets.
        assertTrue(shallowGain < 1f && deepGain < 1f)
    }

    @Test
    fun `nan and infinite trigger samples are ignored`() {
        val envelope = AudioDuckingEnvelope(sampleRate = 48_000)
        val trigger =
            FloatArray(96) {
                when (it % 3) {
                    0 -> Float.NaN
                    1 -> Float.POSITIVE_INFINITY
                    else -> Float.NEGATIVE_INFINITY
                }
            }
        val ducked = FloatArray(96) { 1f }
        val gain = envelope.applyInPlace(trigger, ducked)
        assertEquals(1f, gain, 1e-6f)
        assertTrue(ducked.all { it.isFinite() && it == 1f }, "non-finite trigger must not duck or poison output")
    }

    @Test
    fun `reset clears envelope state`() {
        val envelope = AudioDuckingEnvelope(sampleRate = 48_000, duckGainDb = -12f)
        envelope.applyInPlace(FloatArray(960) { 0.5f }, FloatArray(960) { 1f })
        assertTrue(envelope.currentGain() < 1f)
        envelope.reset()
        assertEquals(1f, envelope.currentGain(), 1e-6f)
        val gain = envelope.applyInPlace(FloatArray(960), FloatArray(960) { 1f })
        assertEquals(1f, gain, 1e-6f)
    }
}
