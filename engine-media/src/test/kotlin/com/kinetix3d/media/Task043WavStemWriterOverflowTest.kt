package com.kinetix3d.media

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/** TASK-043 WS-1 (B002-04): offset + count overflow safety in the WAV stem writer. */
class Task043WavStemWriterOverflowTest {
    private fun tempTarget(name: String): File = File(Files.createTempDirectory("wavstem-overflow").toFile(), name)

    private fun dataSize(file: File): Int {
        val bytes = file.readBytes()
        return (bytes[40].toInt() and 0xFF) or
            ((bytes[41].toInt() and 0xFF) shl 8) or
            ((bytes[42].toInt() and 0xFF) shl 16) or
            ((bytes[43].toInt() and 0xFF) shl 24)
    }

    @Test
    fun `write samples with huge count clamps to buffer end`() {
        val target = tempTarget("samples.wav")
        val writer = WavStemWriter(target)
        writer.writeSamples(FloatArray(100), offset = 10, count = Int.MAX_VALUE)
        writer.finish()
        // [10, 100) = 90 samples = 45 stereo frames = 180 PCM16 bytes.
        assertEquals(180, dataSize(target))
    }

    @Test
    fun `write pcm16 with huge count clamps to buffer end`() {
        val target = tempTarget("pcm16.wav")
        val writer = WavStemWriter(target)
        writer.writePcm16(ShortArray(64), offset = 4, count = Int.MAX_VALUE)
        writer.finish()
        // [4, 64) = 60 samples = 30 stereo frames = 120 PCM16 bytes.
        assertEquals(120, dataSize(target))
    }

    @Test
    fun `negative and out of range offsets never overflow`() {
        val target = tempTarget("offsets.wav")
        val writer = WavStemWriter(target)
        writer.writeSamples(FloatArray(20), offset = -5, count = 5)
        writer.writeSamples(FloatArray(20), offset = 0, count = -1)
        writer.writePcm16(ShortArray(20), offset = -2, count = -2)
        writer.writeSamples(FloatArray(20), offset = Int.MAX_VALUE, count = Int.MAX_VALUE)
        writer.finish()
        // Only [-5 -> 0, count 5) = 4 aligned samples = 2 stereo frames = 8 bytes.
        assertEquals(8, dataSize(target))
    }
}
