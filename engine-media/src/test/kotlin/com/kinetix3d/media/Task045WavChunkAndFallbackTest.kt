package com.kinetix3d.media

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** TASK-045 WS-1: RIFF subchunk parsing, dataChunkSize clamping and decoder fallback. */
class Task045WavChunkAndFallbackTest {
    private fun u16(value: Int): ByteArray = byteArrayOf((value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte())

    private fun u32(value: Long): ByteArray =
        byteArrayOf(
            (value and 0xFF).toByte(),
            ((value shr 8) and 0xFF).toByte(),
            ((value shr 16) and 0xFF).toByte(),
            ((value shr 24) and 0xFF).toByte(),
        )

    private fun chunk(
        id: String,
        payload: ByteArray,
    ): ByteArray {
        val pad = if (payload.size % 2 == 1) byteArrayOf(0) else ByteArray(0)
        return id.toByteArray(Charsets.US_ASCII) + u32(payload.size.toLong()) + payload + pad
    }

    private fun fmtChunk(
        audioFormat: Int,
        channels: Int,
        rate: Int,
        bits: Int,
    ): ByteArray =
        chunk(
            "fmt ",
            u16(audioFormat) + u16(channels) + u32(rate.toLong()) + u32(rate.toLong() * channels * bits / 8) +
                u16(channels * bits / 8) + u16(bits),
        )

    private fun wav(vararg chunks: ByteArray): ByteArray {
        val body = chunks.fold(ByteArray(0)) { acc, c -> acc + c }
        return "RIFF".toByteArray(Charsets.US_ASCII) + u32(body.size.toLong() + 4L) +
            "WAVE".toByteArray(Charsets.US_ASCII) + body
    }

    private fun pcm16(samples: IntArray): ByteArray {
        val out = ByteArray(samples.size * 2)
        samples.forEachIndexed { i, s ->
            out[i * 2] = (s and 0xFF).toByte()
            out[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun tempWav(bytes: ByteArray): File {
        val file = File.createTempFile("task045", ".wav")
        file.deleteOnExit()
        file.writeBytes(bytes)
        return file
    }

    @Test
    fun skipsJunkBextListChunksBeforeFmtAndData() {
        val samples = intArrayOf(1000, -1000, 32767, -32768)
        val file =
            tempWav(
                wav(
                    chunk("JUNK", ByteArray(12)),
                    chunk("bext", ByteArray(5)),
                    chunk("LIST", "INFOhello".toByteArray()),
                    fmtChunk(1, 1, 48_000, 16),
                    chunk("data", pcm16(samples)),
                ),
            )
        val out = WavFileReader.readRange(file, 0L, 0L)
        assertTrue(out != null)
        assertEquals(8, out!!.size)
        assertEquals(1000f / 32768f, out[0], 1e-6f)
        assertEquals(-1000f / 32768f, out[2], 1e-6f)
        assertEquals(32767f / 32768f, out[4], 1e-6f)
        assertEquals(-1f, out[6], 1e-6f)
    }

    @Test
    fun clampsToDataChunkSizeIgnoringTrailingListInfo() {
        val samples = IntArray(100) { it * 100 }
        val file =
            tempWav(
                wav(
                    fmtChunk(1, 1, 48_000, 16),
                    chunk("data", pcm16(samples)),
                    chunk("LIST", "INFO".toByteArray() + ByteArray(40)),
                ),
            )
        val out = WavFileReader.readRange(file, 0L, 0L)
        assertTrue(out != null)
        assertEquals(200, out!!.size)
        assertEquals(samples[99] / 32768f, out[198], 1e-6f)
    }

    @Test
    fun returnsNullFor24BitAnd32BitFloatWavs() {
        val pcm24 = tempWav(wav(fmtChunk(1, 1, 48_000, 24), chunk("data", ByteArray(30))))
        assertNull(WavFileReader.readRange(pcm24, 0L, 0L))
        val pcmFloat = tempWav(wav(fmtChunk(3, 1, 48_000, 32), chunk("data", ByteArray(40))))
        assertNull(WavFileReader.readRange(pcmFloat, 0L, 0L))
    }

    @Test
    fun returnsNullForMissingWaveMarkerFmtChunkOrOutOfRangeRate() {
        val noWave = "RIFF".toByteArray() + u32(4L) + "AVI ".toByteArray()
        assertNull(WavFileReader.readRange(tempWav(noWave), 0L, 0L))
        assertNull(WavFileReader.readRange(tempWav(wav(chunk("data", ByteArray(8)))), 0L, 0L))
        assertNull(
            WavFileReader.readRange(tempWav(wav(fmtChunk(1, 1, 500_000, 16), chunk("data", ByteArray(8)))), 0L, 0L),
        )
        assertNull(WavFileReader.readRange(tempWav(wav(fmtChunk(1, 1, 0, 16), chunk("data", ByteArray(8)))), 0L, 0L))
    }

    @Test
    fun topLevelDecodeFallsThroughPastWavNullToOpenFailedOnPureJvm() {
        val pcm24 = tempWav(wav(fmtChunk(1, 1, 48_000, 24), chunk("data", ByteArray(30))))
        var reported: ClipDecoderState? = null
        val out = decodeRangeToStereo48k(pcm24.absolutePath, 0L, 100_000L, context = null) { reported = it }
        assertNull(out)
        assertEquals(ClipDecoderState.OPEN_FAILED, reported)
    }
}
