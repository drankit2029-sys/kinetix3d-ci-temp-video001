/*
 * Kinetix3D Studio — engine-render
 * Low-level GIF89a block writer, LZW encoder, and growable byte sink.
 * No android.*: JVM-testable.
 */

package com.kinetix3d.render.export

import kotlin.math.max
import kotlin.math.min

/** Low-level GIF89a block writer + LZW. */
class GifWriter {
    /** Serialize indexed frames + palette into GIF89a bytes. */
    fun write(
        frames: List<IndexedGifFrame>,
        palette: IntArray,
        fps: Double,
        loop: Boolean,
    ): ByteArray {
        require(frames.isNotEmpty()) { "frames required" }
        val width = frames[0].width
        val height = frames[0].height
        frames.forEach { require(it.width == width && it.height == height) { "frame size mismatch" } }

        // Pad palette to a power of two (2..256) for the global color table.
        val paletteBits = paletteBits(palette.size)
        val tableSize = 1 shl paletteBits

        val out = ByteBufferWriter()
        // Header.
        out.writeAscii("GIF89a")
        // Logical Screen Descriptor.
        out.writeShortLe(width)
        out.writeShortLe(height)
        val globalTableFlag = 1 shl 7
        val colorResolution = 7 shl 4 // 8 bits per primary
        val sortFlag = 0
        out.writeByte(globalTableFlag or colorResolution or sortFlag or (paletteBits - 1))
        out.writeByte(0) // background color index
        out.writeByte(0) // aspect ratio
        // Global Color Table.
        for (i in 0 until tableSize) {
            val c = if (i < palette.size) palette[i] else 0xFF000000.toInt()
            out.writeByte((c ushr 16) and 0xFF)
            out.writeByte((c ushr 8) and 0xFF)
            out.writeByte(c and 0xFF)
        }
        // Netscape looping extension.
        if (loop) {
            out.writeByte(0x21)
            out.writeByte(0xFF)
            out.writeByte(0x0B)
            out.writeAscii("NETSCAPE2.0")
            out.writeByte(0x03)
            out.writeByte(0x01)
            out.writeShortLe(0) // infinite loop
            out.writeByte(0x00)
        }
        val delay = GifLimits.delayHundredths(fps)
        for (frame in frames) {
            // Graphic Control Extension.
            out.writeByte(0x21)
            out.writeByte(0xF9)
            out.writeByte(0x04)
            out.writeByte(0x04) // disposal = restore to background, no transparency
            out.writeShortLe(delay)
            out.writeByte(0) // transparent color index (unused)
            out.writeByte(0) // block terminator
            // Image Descriptor.
            out.writeByte(0x2C)
            out.writeShortLe(0)
            out.writeShortLe(0)
            out.writeShortLe(frame.width)
            out.writeShortLe(frame.height)
            out.writeByte(0) // no local color table, no interlace
            // LZW image data.
            val minCodeSize = max(2, paletteBits)
            out.writeByte(minCodeSize)
            val lzw = LzwEncoder(minCodeSize)
            val compressed = lzw.encode(frame.indices)
            writeSubBlocks(out, compressed)
        }
        // Trailer.
        out.writeByte(0x3B)
        return out.toByteArray()
    }

    /** Bits per palette index: 1..8. */
    fun paletteBits(paletteSize: Int): Int {
        var bits = 1
        while ((1 shl bits) < paletteSize.coerceAtLeast(2) && bits < 8) bits++
        return bits
    }

    private fun writeSubBlocks(
        out: ByteBufferWriter,
        data: ByteArray,
    ) {
        var offset = 0
        while (offset < data.size) {
            val len = min(255, data.size - offset)
            out.writeByte(len)
            out.writeBytes(data, offset, len)
            offset += len
        }
        out.writeByte(0) // block terminator
    }
}

/** GIF variable-length LZW encoder (LSB-first bit packing). */
class LzwEncoder(
    private val minCodeSize: Int,
) {
    private val clearCode = 1 shl minCodeSize
    private val endCode = clearCode + 1

    /** Encode palette [indices] into GIF LZW-compressed bytes. */
    fun encode(indices: ByteArray): ByteArray {
        val out = BitPacker()
        var codeSize = minCodeSize + 1
        var nextCode = endCode + 1
        var dictionary = HashMap<Long, Int>()

        out.write(clearCode, codeSize)
        if (indices.isEmpty()) {
            out.write(endCode, codeSize)
            return out.finish()
        }
        var prefix = indices[0].toInt() and 0xFF
        for (i in 1 until indices.size) {
            val k = indices[i].toInt() and 0xFF
            val key = (prefix.toLong() shl 8) or k.toLong()
            val existing = dictionary[key]
            if (existing != null) {
                prefix = existing
            } else {
                out.write(prefix, codeSize)
                if (nextCode < 4096) {
                    dictionary[key] = nextCode
                    nextCode++
                    if (nextCode > (1 shl codeSize) && codeSize < 12) codeSize++
                } else {
                    out.write(clearCode, codeSize)
                    dictionary = HashMap()
                    codeSize = minCodeSize + 1
                    nextCode = endCode + 1
                }
                prefix = k
            }
        }
        out.write(prefix, codeSize)
        // Code size may have grown after the final dictionary insert.
        if (nextCode > (1 shl codeSize) && codeSize < 12) codeSize++
        out.write(endCode, codeSize)
        return out.finish()
    }

    private class BitPacker {
        private val bytes = ByteBufferWriter()
        private var accum: Int = 0
        private var bitCount: Int = 0

        fun write(
            value: Int,
            bits: Int,
        ) {
            var v = value
            var remaining = bits
            while (remaining > 0) {
                val take = min(8 - bitCount, remaining)
                accum = accum or ((v and ((1 shl take) - 1)) shl bitCount)
                bitCount += take
                v = v ushr take
                remaining -= take
                if (bitCount == 8) {
                    bytes.writeByte(accum and 0xFF)
                    accum = 0
                    bitCount = 0
                }
            }
        }

        fun finish(): ByteArray {
            if (bitCount > 0) {
                bytes.writeByte(accum and 0xFF)
                accum = 0
                bitCount = 0
            }
            return bytes.toByteArray()
        }
    }
}

/** Growable byte sink with little-endian helpers. */
internal class ByteBufferWriter {
    private var buffer = ByteArray(1024)
    private var size = 0

    fun writeByte(value: Int) {
        ensure(1)
        buffer[size++] = (value and 0xFF).toByte()
    }

    fun writeBytes(
        data: ByteArray,
        offset: Int,
        length: Int,
    ) {
        ensure(length)
        System.arraycopy(data, offset, buffer, size, length)
        size += length
    }

    fun writeShortLe(value: Int) {
        writeByte(value and 0xFF)
        writeByte((value ushr 8) and 0xFF)
    }

    fun writeAscii(text: String) {
        for (c in text) writeByte(c.code)
    }

    fun toByteArray(): ByteArray = buffer.copyOf(size)

    private fun ensure(extra: Int) {
        if (size + extra <= buffer.size) return
        var newSize = buffer.size
        while (newSize < size + extra) newSize *= 2
        buffer = buffer.copyOf(newSize)
    }
}
