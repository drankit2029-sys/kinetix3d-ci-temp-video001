package com.kinetix3d.render.export

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** TASK-044 WS-1: bounded dequeue retries + PCM/start sanitizing for AAC export. */
class Task044HardwareAudioEncoderPolicyTest {
    @Test
    fun `isTryAgainExceeded trips at the 512 cap`() {
        assertEquals(512, HardwareAudioEncoderPolicy.MAX_DEQUEUE_TRY_AGAIN)
        assertFalse(HardwareAudioEncoderPolicy.isTryAgainExceeded(0))
        assertFalse(HardwareAudioEncoderPolicy.isTryAgainExceeded(511))
        assertTrue(HardwareAudioEncoderPolicy.isTryAgainExceeded(512))
        assertFalse(HardwareAudioEncoderPolicy.isTryAgainExceeded(3, maxTryAgain = 4))
        assertTrue(HardwareAudioEncoderPolicy.isTryAgainExceeded(4, maxTryAgain = 4))
    }

    @Test
    fun `pcm sample sanitizes non finite to silence`() {
        assertEquals(0.toShort(), HardwareAudioEncoderPolicy.sanitizePcmSampleToShort(Float.NaN))
        assertEquals(0.toShort(), HardwareAudioEncoderPolicy.sanitizePcmSampleToShort(Float.POSITIVE_INFINITY))
        assertEquals(32767.toShort(), HardwareAudioEncoderPolicy.sanitizePcmSampleToShort(1f))
        assertEquals((-32767).toShort(), HardwareAudioEncoderPolicy.sanitizePcmSampleToShort(-1f))
        assertEquals((-32767).toShort(), HardwareAudioEncoderPolicy.sanitizePcmSampleToShort(-5f))
    }

    @Test
    fun `start timestamp is floored at zero`() {
        assertEquals(0L, HardwareAudioEncoderPolicy.sanitizeStartUs(-1_000L))
        assertEquals(0L, HardwareAudioEncoderPolicy.sanitizeStartUs(Long.MIN_VALUE))
        assertEquals(42L, HardwareAudioEncoderPolicy.sanitizeStartUs(42L))
    }
}
