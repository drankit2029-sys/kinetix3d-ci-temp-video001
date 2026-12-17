package com.kinetix3d.media

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** TASK-045 WS-1: chunked stream fingerprint must equal the seekable file fingerprint. */
class Task045MediaImportProbeStreamTest {
    private fun payload(size: Int): ByteArray = ByteArray(size) { i -> ((i * 31 + 7) and 0xFF).toByte() }

    private fun withFile(
        size: Int,
        block: (File) -> Unit,
    ) {
        val dir = Files.createTempDirectory("kinetix-probe").toFile()
        try {
            val file = File(dir, "media.bin").apply { writeBytes(payload(size)) }
            block(file)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `stream fingerprint matches the seekable file fingerprint at boundary sizes`() {
        for (size in listOf(0, 1024, 65536, 65537, 200000)) {
            withFile(size) { file ->
                val expected = MediaImportProbe.computeFastFingerprint(file)
                val streamed = MediaImportProbe.fingerprintStream(ByteArrayInputStream(file.readBytes()))
                assertEquals(expected, streamed, "size $size")
            }
        }
    }

    @Test
    fun `uneven seventeen byte chunks stay bit identical`() {
        withFile(200_000) { file ->
            val expected = MediaImportProbe.computeFastFingerprint(file)
            val bytes = file.readBytes()
            val uneven =
                object : InputStream() {
                    private var position = 0

                    override fun read(): Int = if (position < bytes.size) bytes[position++].toInt() and 0xFF else -1

                    override fun read(
                        b: ByteArray,
                        off: Int,
                        len: Int,
                    ): Int {
                        if (position >= bytes.size) return -1
                        val count = minOf(len, 17, bytes.size - position)
                        bytes.copyInto(b, off, position, position + count)
                        position += count
                        return count
                    }
                }
            assertEquals(expected, MediaImportProbe.fingerprintStream(uneven))
        }
    }

    @Test
    fun `single byte tail change over 128 kb changes the fingerprint`() {
        withFile(200_000) { file ->
            val original = MediaImportProbe.computeFastFingerprint(file)
            val mutated = file.readBytes().also { it[150_000] = (it[150_000] + 1).toByte() }
            assertNotEquals(original, MediaImportProbe.fingerprintStream(ByteArrayInputStream(mutated)))
        }
    }
}
