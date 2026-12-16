package com.kinetix3d.media

import android.media.AudioFormat
import java.util.concurrent.CancellationException
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class Task026BeatAnalyzerTest {
    private val sampleRate = 48_000
    private val channels = 2

    /** 4 s stereo click track: 10 ms 1 kHz square bursts at 0.5 amplitude every 500 ms. */
    private fun clickTrack(): FloatArray {
        val frames = sampleRate * 4
        val samples = FloatArray(frames * channels)
        val burst = sampleRate / 100
        var start = 0
        while (start < frames) {
            for (i in 0 until burst) {
                val frame = start + i
                if (frame >= frames) break
                val value = if ((i / 24) % 2 == 0) 0.5f else -0.5f
                for (c in 0 until channels) samples[frame * channels + c] = value
            }
            start += sampleRate / 2
        }
        return samples
    }

    /** Feeds 4 s of the click track through one encoding in mixed-size chunks. */
    private fun analyzeEncoding(encoding: Int): StreamingBeatResult {
        val samples = clickTrack()
        val acc = StreamingBeatAccumulator(sampleRate, channelCount = channels)
        var offset = 0
        while (offset < samples.size) {
            // 24-bit chunks stay a multiple of 3 bytes so samples never split.
            val count = minOf(if (encoding == 24) 732 else 731, samples.size - offset)
            val slice = samples.copyOfRange(offset, offset + count)
            when (encoding) {
                8 -> acc.feedInterleavedPcm8(encode8(slice), count)
                16 -> acc.feedInterleavedPcm16(encode16(slice), count)
                24 -> encode24(slice).let { acc.feedInterleavedPcm24Packed(it, it.size) }
                32 -> acc.feedInterleavedPcm32(encode32(slice), count)
                else -> acc.feedInterleavedPcmFloat(slice, count)
            }
            offset += count
        }
        return acc.finish()
    }

    private fun encode8(samples: FloatArray) =
        ByteArray(samples.size) { i -> ((samples[i] * 128f).toInt().coerceIn(-128, 127) + 128).toByte() }

    private fun encode16(samples: FloatArray) =
        ShortArray(samples.size) { i -> (samples[i] * 32768f).toInt().toShort() }

    private fun encode24(samples: FloatArray): ByteArray {
        val bytes = ByteArray(samples.size * 3)
        for (i in samples.indices) {
            val value = (samples[i] * 8_388_608f).toInt().coerceIn(-8_388_608, 8_388_607)
            bytes[i * 3] = value.toByte()
            bytes[i * 3 + 1] = (value shr 8).toByte()
            bytes[i * 3 + 2] = (value shr 16).toByte()
        }
        return bytes
    }

    private fun encode32(samples: FloatArray) =
        IntArray(samples.size) { i ->
            (samples[i] * 2_147_483_648f)
                .toLong()
                .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())
                .toInt()
        }

    private fun envelopeOf(feed: (StreamingBeatAccumulator) -> Unit): AudioEnvelope {
        val acc = StreamingBeatAccumulator(sampleRate, channelCount = 1)
        feed(acc)
        return acc.finish().envelope
    }

    @Test
    fun `all five pcm encodings detect identical beats and bpm`() {
        val reference = analyzeEncoding(16)
        assertTrue(reference.beatPtsUs.isNotEmpty(), "reference detected no beats")
        for (encoding in listOf(8, 24, 32, 4)) {
            val result = analyzeEncoding(encoding)
            assertEquals(reference.beatPtsUs, result.beatPtsUs, "beats differ for encoding $encoding")
            assertEquals(reference.bpm, result.bpm, "bpm differs for encoding $encoding")
        }
    }

    @Test
    fun `unsigned pcm8 matches signed pcm16 polarity and dc symmetry`() {
        val frames = sampleRate

        fun pcm8(byte: Int) =
            envelopeOf { acc ->
                acc.feedInterleavedPcm8(ByteArray(frames) { byte.toByte() }, frames)
            }

        fun pcm16(value: Float) =
            envelopeOf { acc ->
                acc.feedInterleavedPcm16(ShortArray(frames) { (value * 32768f).toInt().toShort() }, frames)
            }

        assertEquals(pcm16(0f).values.toList(), pcm8(0x80).values.toList())
        assertEquals(pcm16(127f / 128f).values.toList(), pcm8(0xFF).values.toList())
        assertEquals(pcm16(-1f).values.toList(), pcm8(0x00).values.toList())
        assertTrue(pcm8(0x80).values.all { it == 0f })
    }

    @Test
    fun `float pcm sanitizes non-finite values`() {
        val raw = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 2f, -2f)
        val expected = floatArrayOf(0f, 0f, 0f, 1f, -1f)
        val repeatedRaw = FloatArray(raw.size * 1_000) { raw[it % raw.size] }
        val repeatedExpected = FloatArray(expected.size * 1_000) { expected[it % expected.size] }

        val actual = envelopeOf { it.feedInterleavedPcmFloat(repeatedRaw, repeatedRaw.size) }
        val reference = envelopeOf { it.feedInterleavedPcmFloat(repeatedExpected, repeatedExpected.size) }
        assertEquals(reference.values.toList(), actual.values.toList())
        assertTrue(actual.values.all { it.isFinite() })
    }

    @Test
    fun `primitive hop storage grows past 256 hops and finish is accurate`() {
        val acc = StreamingBeatAccumulator(sampleRate, channelCount = 1)
        val pcm =
            ShortArray(sampleRate * 4) { i ->
                (16_384.0 * sin(2.0 * PI * 440.0 * i / sampleRate)).toInt().toShort()
            }
        acc.feedInterleavedPcm16(pcm)
        val result = acc.finish()
        val expectedHops = 1 + (pcm.size - StreamingBeatAccumulator.FRAME_SIZE) / StreamingBeatAccumulator.HOP_SIZE

        assertEquals(expectedHops, result.envelope.values.size)
        assertTrue(result.envelope.values.size > 256)
        assertEquals(1f, result.envelope.values.maxOrNull())
        assertTrue(result.envelope.values.all { it in 0f..1f })
        assertEquals(result.envelope.values.size, result.threeBandEnvelope.bass.values.size)
    }

    @Test
    fun `resolve pcm encoding maps known values with 16 bit fallback`() {
        assertEquals(AudioFormat.ENCODING_PCM_16BIT, resolvePcmEncoding(null))
        assertEquals(AudioFormat.ENCODING_PCM_8BIT, resolvePcmEncoding(AudioFormat.ENCODING_PCM_8BIT))
        assertEquals(AudioFormat.ENCODING_PCM_16BIT, resolvePcmEncoding(AudioFormat.ENCODING_PCM_16BIT))
        assertEquals(AudioFormat.ENCODING_PCM_FLOAT, resolvePcmEncoding(AudioFormat.ENCODING_PCM_FLOAT))
        assertEquals(21, resolvePcmEncoding(21))
        assertEquals(22, resolvePcmEncoding(22))
        assertEquals(AudioFormat.ENCODING_PCM_16BIT, resolvePcmEncoding(99))
        assertEquals(AudioFormat.ENCODING_PCM_16BIT, resolvePcmEncoding(-1))
    }

    @Test
    fun `drain policy ignores idle cycles before eos and breaks at the cap`() {
        assertEquals(250, BeatDrainLoopPolicy.MAX_IDLE_OUTPUT_CYCLES_AFTER_EOS)
        assertTrue(!BeatDrainLoopPolicy.shouldBreakStalledDrain(false, 1_000_000))
        assertTrue(
            !BeatDrainLoopPolicy.shouldBreakStalledDrain(
                true,
                BeatDrainLoopPolicy.MAX_IDLE_OUTPUT_CYCLES_AFTER_EOS - 1,
            ),
        )
        assertTrue(
            BeatDrainLoopPolicy.shouldBreakStalledDrain(
                true,
                BeatDrainLoopPolicy.MAX_IDLE_OUTPUT_CYCLES_AFTER_EOS,
            ),
        )
        assertTrue(!BeatDrainLoopPolicy.shouldBreakStalledDrain(true, 2, maxIdleCycles = 3))
        assertTrue(BeatDrainLoopPolicy.shouldBreakStalledDrain(true, 3, maxIdleCycles = 3))
    }

    @Test
    fun `analyze throws cancellation before instantiating the extractor`() {
        assertFailsWith<CancellationException> {
            StreamingBeatAnalyzer.analyze("/nonexistent/path", isCancelled = { true })
        }
    }
}
