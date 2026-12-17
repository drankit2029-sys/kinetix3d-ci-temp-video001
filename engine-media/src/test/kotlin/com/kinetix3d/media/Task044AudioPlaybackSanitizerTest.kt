package com.kinetix3d.media

import kotlin.test.Test
import kotlin.test.assertEquals

/** TASK-044 WS-1: pure-JVM guards for gains, EQ, PCM16 packing and PTS. */
class Task044AudioPlaybackSanitizerTest {
    @Test
    fun `sanitizeUnitGain clamps and sanitizes the fallback`() {
        assertEquals(1f, AudioPlaybackSanitizer.sanitizeUnitGain(Float.NaN))
        assertEquals(1f, AudioPlaybackSanitizer.sanitizeUnitGain(Float.NaN, Float.NaN))
        assertEquals(0.5f, AudioPlaybackSanitizer.sanitizeUnitGain(Float.NaN, 0.5f))
        assertEquals(0f, AudioPlaybackSanitizer.sanitizeUnitGain(-1f))
        assertEquals(1f, AudioPlaybackSanitizer.sanitizeUnitGain(2f))
        assertEquals(0.25f, AudioPlaybackSanitizer.sanitizeUnitGain(0.25f))
    }

    @Test
    fun `sanitizeEqDb clamps to twelve db and flattens non finite`() {
        assertEquals(0f, AudioPlaybackSanitizer.sanitizeEqDb(Float.NaN))
        assertEquals(0f, AudioPlaybackSanitizer.sanitizeEqDb(Float.POSITIVE_INFINITY))
        assertEquals(-12f, AudioPlaybackSanitizer.sanitizeEqDb(-20f))
        assertEquals(12f, AudioPlaybackSanitizer.sanitizeEqDb(20f))
        assertEquals(3f, AudioPlaybackSanitizer.sanitizeEqDb(3f))
    }

    @Test
    fun `pcm packing and pts sanitize`() {
        assertEquals(0.toShort(), AudioPlaybackSanitizer.sanitizePcmSampleToShort(Float.NaN))
        assertEquals(0.toShort(), AudioPlaybackSanitizer.sanitizePcmSampleToShort(Float.NEGATIVE_INFINITY))
        assertEquals(32767.toShort(), AudioPlaybackSanitizer.sanitizePcmSampleToShort(2f))
        assertEquals((-32767).toShort(), AudioPlaybackSanitizer.sanitizePcmSampleToShort(-2f))
        assertEquals(16383.toShort(), AudioPlaybackSanitizer.sanitizePcmSampleToShort(0.5f))
        assertEquals(0L, AudioPlaybackSanitizer.sanitizePtsUs(-1L))
        assertEquals(7L, AudioPlaybackSanitizer.sanitizePtsUs(7L))
    }
}
