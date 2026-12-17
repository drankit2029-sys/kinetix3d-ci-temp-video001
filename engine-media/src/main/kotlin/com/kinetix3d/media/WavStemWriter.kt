/*
 * Kinetix3D Studio — :engine-media
 *
 * Pure-JVM streamed WAV stem writer. Emits a 44-byte RIFF/WAV header plus
 * 16-bit or 24-bit PCM. Writes to a unique temp file next to the target,
 * fsyncs, and atomically renames on completion; deletes the temp file inside
 * `finally` on cancel or error so no temp file is ever left behind.
 */

package com.kinetix3d.media

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.max
import kotlin.math.min

/**
 * Streamed 16-bit / 24-bit PCM WAV writer with atomic temp-file publication.
 *
 * Construct, call [writeSamples] any number of times, then [finish]. On any
 * cancellation or error [close]/[cancel] removes the temp file.
 */
class WavStemWriter(
    private val target: File,
    private val sampleRate: Int = 48_000,
    private val channels: Int = 2,
    private val bitsPerSample: Int = 16,
) : AutoCloseable {
    init {
        require(bitsPerSample == 16 || bitsPerSample == 24) { "bitsPerSample must be 16 or 24" }
        require(channels >= 1) { "channels must be >= 1" }
        require(sampleRate >= 1) { "sampleRate must be >= 1" }
    }

    private val tmpFile =
        run {
            val parentDir = target.absoluteFile.parentFile ?: File(".")
            parentDir.mkdirs()
            Files.createTempFile(parentDir.toPath(), "kinetix-${target.name}.", ".tmp").toFile()
        }
    private val blockAlign = channels * (bitsPerSample / 8)

    // TASK-009A §1.1: dedicated 16 KB PCM payload buffer so streaming writes
    // never issue one RandomAccessFile.writeByte syscall per sample byte.
    private val pcmBuf = ByteArray(16 * 1024)
    private var pcmBufPos = 0

    private var raf: RandomAccessFile? = null
    private var finished = false
    private var cancelled = false

    init {
        target.parentFile?.mkdirs()
        val out = RandomAccessFile(tmpFile, "rw")
        raf = out
        try {
            out.setLength(0L)
            writeHeader(out, dataBytes = 0L)
        } catch (t: Throwable) {
            runCatching { out.close() }
            raf = null
            runCatching { tmpFile.delete() }
            throw t
        }
    }

    /** Streamed PCM append: interleaved float samples in [-1, 1]. */
    fun writeSamples(
        samples: FloatArray,
        offset: Int = 0,
        count: Int = samples.size - offset,
    ) {
        check(!finished && !cancelled) { "WavStemWriter already closed" }
        val out = raf ?: error("WavStemWriter not open")
        val safeOffset = offset.coerceIn(0, samples.size)
        val safeCount = count.coerceIn(0, samples.size - safeOffset)
        val end = safeOffset + safeCount
        var i = safeOffset
        // Only whole frames are written; trailing partial frame is dropped.
        val frameAlignedEnd = i + ((end - i) / channels) * channels
        while (i < frameAlignedEnd) {
            var c = 0
            while (c < channels) {
                writePcmSample(out, samples[i + c])
                c++
            }
            i += channels
        }
    }

    /** Streamed PCM append of 16-bit samples (interleaved). */
    fun writePcm16(
        samples: ShortArray,
        offset: Int = 0,
        count: Int = samples.size - offset,
    ) {
        check(!finished && !cancelled) { "WavStemWriter already closed" }
        require(bitsPerSample == 16) { "writePcm16 requires bitsPerSample=16" }
        val out = raf ?: error("WavStemWriter not open")
        val safeOffset = offset.coerceIn(0, samples.size)
        val safeCount = count.coerceIn(0, samples.size - safeOffset)
        val end = safeOffset + safeCount
        var i = safeOffset
        val frameAlignedEnd = i + ((end - i) / channels) * channels
        while (i < frameAlignedEnd) {
            var c = 0
            while (c < channels) {
                appendPcmShortLE(out, samples[i + c])
                c++
            }
            i += channels
        }
    }

    /**
     * TASK-009A §1.1: appends already-packed little-endian 16-bit PCM bytes.
     * Frame-aligned like [writePcm16]; large chunks bypass the buffer after a
     * flush so buffered bytes are never written out of order.
     */
    fun writePcm16Bytes(
        bytes: ByteArray,
        offset: Int = 0,
        length: Int = bytes.size - offset,
    ) {
        check(!finished && !cancelled) { "WavStemWriter already closed" }
        require(bitsPerSample == 16) { "writePcm16Bytes requires bitsPerSample=16" }
        val out = raf ?: error("WavStemWriter not open")
        val safeOffset = offset.coerceIn(0, bytes.size)
        val safeLen = length.coerceIn(0, bytes.size - safeOffset)
        val frameBytes = blockAlign
        val alignedLen = (safeLen / frameBytes) * frameBytes
        if (alignedLen <= 0) return
        if (alignedLen >= pcmBuf.size) {
            // Never let a direct write overtake previously buffered PCM.
            flushPcmBuf(out)
            out.write(bytes, safeOffset, alignedLen)
            return
        }
        val end = safeOffset + alignedLen
        var i = safeOffset
        while (i < end) {
            appendPcmByte(out, bytes[i].toInt())
            i++
        }
    }

    /** Flushes the buffered PCM payload to [out] in one write call. */
    private fun flushPcmBuf(out: RandomAccessFile) {
        if (pcmBufPos > 0) {
            out.write(pcmBuf, 0, pcmBufPos)
            pcmBufPos = 0
        }
    }

    /** Appends one PCM byte, flushing the 16 KB buffer when full. */
    private fun appendPcmByte(
        out: RandomAccessFile,
        b: Int,
    ) {
        if (pcmBufPos == pcmBuf.size) flushPcmBuf(out)
        pcmBuf[pcmBufPos++] = b.toByte()
    }

    /** Appends one little-endian 16-bit PCM sample via the payload buffer. */
    private fun appendPcmShortLE(
        out: RandomAccessFile,
        value: Short,
    ) {
        appendPcmByte(out, value.toInt() and 0xFF)
        appendPcmByte(out, (value.toInt() ushr 8) and 0xFF)
    }

    /**
     * Finalizes the header (RIFF + data sizes), fsyncs, and atomically renames
     * `<target>.tmp` → `<target>`. `<target>.tmp` is removed in `finally`.
     */
    fun finish(): File {
        check(!cancelled) { "WavStemWriter cancelled" }
        if (finished) return target
        try {
            val out = raf ?: error("WavStemWriter not open")
            // TASK-009A §1.1: buffered PCM must land before the header is patched.
            flushPcmBuf(out)
            val totalData = out.length() - HEADER_BYTES
            // Rewrite sizes in header.
            out.seek(4L)
            writeIntLE(out, (RIFF_SIZE_OFFSET_BASE + totalData).toInt())
            out.seek(DATA_SIZE_OFFSET.toLong())
            writeIntLE(out, totalData.toInt())
            out.fd.sync()
            out.close()
            raf = null
            publish(tmpFile, target)
            finished = true
            return target
        } finally {
            runCatching { raf?.close() }
            raf = null
            // 0 leftover temp files on error.
            if (!finished) runCatching { if (tmpFile.exists()) tmpFile.delete() }
        }
    }

    /** Cancel: close and delete `<target>.tmp`. */
    fun cancel() {
        cancelled = true
        try {
            runCatching { raf?.close() }
            raf = null
        } finally {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
        }
    }

    /** AutoCloseable: cancel if not finished; always removes leftover temp. */
    override fun close() {
        if (!finished) cancel() else runCatching { if (tmpFile.exists()) tmpFile.delete() }
    }

    private fun writePcmSample(
        out: RandomAccessFile,
        sample: Float,
    ) {
        val v = if (sample.isFinite()) sample else 0f
        if (bitsPerSample == 16) {
            val s = (max(-1f, min(1f, v)) * 32_767f).toInt().coerceIn(-32_768, 32_767)
            appendPcmShortLE(out, s.toShort())
        } else {
            val s = (max(-1f, min(1f, v)) * 8_388_607f).toInt().coerceIn(-8_388_608, 8_388_607)
            // 24-bit little-endian, 3 bytes.
            appendPcmByte(out, s and 0xFF)
            appendPcmByte(out, (s ushr 8) and 0xFF)
            appendPcmByte(out, (s ushr 16) and 0xFF)
        }
    }

    private fun writeShortLE(
        out: RandomAccessFile,
        value: Short,
    ) {
        out.writeByte(value.toInt() and 0xFF)
        out.writeByte((value.toInt() ushr 8) and 0xFF)
    }

    private fun writeIntLE(
        out: RandomAccessFile,
        value: Int,
    ) {
        out.writeByte(value and 0xFF)
        out.writeByte((value ushr 8) and 0xFF)
        out.writeByte((value ushr 16) and 0xFF)
        out.writeByte((value ushr 24) and 0xFF)
    }

    private fun writeHeader(
        out: RandomAccessFile,
        dataBytes: Long,
    ) {
        val byteRate = sampleRate * blockAlign
        // RIFF chunk descriptor
        out.writeBytes("RIFF")
        writeIntLE(out, (RIFF_SIZE_OFFSET_BASE + dataBytes).toInt())
        out.writeBytes("WAVE")
        // fmt sub-chunk
        out.writeBytes("fmt ")
        writeIntLE(out, 16) // fmt chunk size
        writeShortLE(out, 1.toShort()) // audioFormat = PCM
        writeShortLE(out, channels.toShort())
        writeIntLE(out, sampleRate)
        writeIntLE(out, byteRate)
        writeShortLE(out, blockAlign.toShort())
        writeShortLE(out, bitsPerSample.toShort())
        // data sub-chunk
        out.writeBytes("data")
        writeIntLE(out, dataBytes.toInt())
        // header must be exactly 44 bytes
        check(out.filePointer == HEADER_BYTES.toLong()) { "WAV header must be 44 bytes" }
    }

    private fun publish(
        source: File,
        dest: File,
    ) = WavStemPublishPolicy.publishAtomically(source, dest)

    companion object {
        /** 44-byte header. */
        const val HEADER_BYTES: Int = 44

        // RIFF chunk size = 36 + dataSize (everything after the first 8 bytes).
        private const val RIFF_SIZE_OFFSET_BASE: Int = 36
        private const val DATA_SIZE_OFFSET: Int = 40
    }
}

/**
 * Atomic WAV publication: [dest] is never deleted before the move succeeds, so
 * a failed move leaves any previous stem intact. [source] is always cleaned up.
 */
object WavStemPublishPolicy {
    fun publishAtomically(
        source: File,
        dest: File,
    ) {
        try {
            try {
                Files.move(
                    source.toPath(),
                    dest.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(source.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { if (source.exists()) source.delete() }
        }
    }
}
