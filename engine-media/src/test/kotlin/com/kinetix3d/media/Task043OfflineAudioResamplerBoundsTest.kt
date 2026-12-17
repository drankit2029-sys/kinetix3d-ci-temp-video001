package com.kinetix3d.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** TASK-043 WS-1 (B002-03): resampler size validation and overflow-safe output frames. */
class Task043OfflineAudioResamplerBoundsTest {
    @Test
    fun `oversized resampled frame count is rejected instead of truncating`() {
        // 50 source frames * 30_000_000 / 1 = 1_500_000_000 frames, above
        // Int.MAX_VALUE / OUTPUT_CHANNELS; must throw before allocating.
        val error =
            assertFailsWith<IllegalArgumentException> {
                OfflineAudioResampler.resample(
                    FloatArray(100),
                    sourceSampleRate = 1,
                    sourceChannels = 2,
                    outputSampleRate = 30_000_000,
                )
            }
        assertTrue(error.message.orEmpty().contains("exceeds Int.MAX_VALUE"))
    }

    @Test
    fun `non positive source channels is rejected`() {
        val error =
            assertFailsWith<IllegalArgumentException> {
                OfflineAudioResampler.resample(FloatArray(8), sourceSampleRate = 48_000, sourceChannels = 0)
            }
        assertTrue(error.message.orEmpty().contains("sourceChannels must be > 0"))
    }

    @Test
    fun `non positive sample rates are rejected`() {
        assertFailsWith<IllegalArgumentException> {
            OfflineAudioResampler.resample(FloatArray(8), sourceSampleRate = 0, sourceChannels = 2)
        }
        assertFailsWith<IllegalArgumentException> {
            OfflineAudioResampler.resample(
                FloatArray(8),
                sourceSampleRate = 48_000,
                sourceChannels = 2,
                outputSampleRate = -1,
            )
        }
    }

    @Test
    fun `non positive to stereo channels is rejected`() {
        assertFailsWith<IllegalArgumentException> {
            OfflineAudioResampler.toStereo(FloatArray(8), channels = 0, frames = 4)
        }
    }

    @Test
    fun `normal 44_100 to 48_000 resampling is finite and frame-scaled`() {
        val mono = OfflineAudioResampler.resample(FloatArray(441) { 0.5f }, 44_100, 1, 48_000)
        assertEquals(480 * OfflineAudioResampler.OUTPUT_CHANNELS, mono.size)
        assertTrue(mono.all { it.isFinite() })
        val stereo = OfflineAudioResampler.resample(FloatArray(882) { 0.25f }, 44_100, 2, 48_000)
        assertEquals(480 * OfflineAudioResampler.OUTPUT_CHANNELS, stereo.size)
        assertTrue(stereo.all { it.isFinite() })
    }

    @Test
    fun `same rate stereo passthrough preserves samples exactly`() {
        val input = floatArrayOf(0.1f, -0.2f, 0.3f, -0.4f)
        val out = OfflineAudioResampler.resample(input, 48_000, 2, 48_000)
        assertEquals(input.size, out.size)
        for (i in input.indices) assertEquals(input[i], out[i], 0f)
    }
}
