/*
 * Kinetix3D Studio — :engine-media
 *
 * Pure-JVM PCM decode helpers shared by the offline mixer, streaming
 * multi-track mixer, playback and hardware smoke tests. Keeps MediaFormat
 * key lookups defensive (API 26–28 decoders omit keys) and decodes 16-bit,
 * 24-bit packed, 32-bit and float PCM without touching android.media.* at
 * decode time.
 */

package com.kinetix3d.media

import android.media.AudioFormat
import android.media.MediaFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder

object AudioFormatDecodeHelper {
    // Compile-time PCM encoding values: the pure-JVM overload never performs
    // API 31+ AudioFormat constant lookups at runtime.
    private const val PCM_16BIT = 2
    private const val PCM_FLOAT = 4
    private const val PCM_24BIT_PACKED = 21
    private const val PCM_32BIT = 22

    fun intOrDefault(
        format: MediaFormat,
        key: String,
        default: Int,
    ): Int = if (format.containsKey(key)) format.getInteger(key) else default

    fun resolvePcmEncoding(format: MediaFormat): Int =
        resolvePcmEncoding(
            intOrDefault(format, MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT),
        )

    fun resolvePcmEncoding(rawEncoding: Int?): Int =
        when (rawEncoding) {
            PCM_FLOAT -> PCM_FLOAT
            PCM_24BIT_PACKED -> PCM_24BIT_PACKED
            PCM_32BIT -> PCM_32BIT
            PCM_16BIT -> PCM_16BIT
            else -> PCM_16BIT
        }

    fun decodePcmBytesToFloats(
        buffer: ByteBuffer,
        offset: Int,
        size: Int,
        pcmEncoding: Int,
    ): FloatArray {
        val cap = buffer.capacity()
        if (offset < 0 || size <= 0 || offset >= cap) return FloatArray(0)
        val safeSize = minOf(size.toLong(), cap.toLong() - offset.toLong()).toInt()
        return when (pcmEncoding) {
            PCM_FLOAT -> decodeFloat(buffer, offset, safeSize)
            PCM_24BIT_PACKED -> decode24Bit(buffer, offset, safeSize)
            PCM_32BIT -> decode32Bit(buffer, offset, safeSize)
            else -> decode16Bit(buffer, offset, safeSize)
        }
    }

    private fun slice(
        buffer: ByteBuffer,
        offset: Int,
        byteCount: Int,
    ): ByteBuffer {
        val dup = buffer.duplicate()
        val cap = dup.capacity()
        val safeOffset = offset.coerceIn(0, cap)
        val end =
            minOf(
                cap.toLong(),
                safeOffset.toLong() + byteCount.coerceAtLeast(0).toLong(),
            ).toInt()
        dup.clear()
        dup.limit(end)
        dup.position(safeOffset)
        return dup.slice().order(ByteOrder.nativeOrder())
    }

    private fun decode16Bit(
        buffer: ByteBuffer,
        offset: Int,
        size: Int,
    ): FloatArray {
        val byteCount = (size / 2) * 2
        if (byteCount <= 0) return FloatArray(0)
        val shorts = ShortArray(byteCount / 2)
        slice(buffer, offset, byteCount).asShortBuffer().get(shorts)
        return FloatArray(shorts.size) { shorts[it] / 32768f }
    }

    private fun decodeFloat(
        buffer: ByteBuffer,
        offset: Int,
        size: Int,
    ): FloatArray {
        val byteCount = (size / 4) * 4
        if (byteCount <= 0) return FloatArray(0)
        val raw = FloatArray(byteCount / 4)
        slice(buffer, offset, byteCount).asFloatBuffer().get(raw)
        for (i in raw.indices) {
            val v = raw[i]
            raw[i] = if (v.isFinite()) v.coerceIn(-1f, 1f) else 0f
        }
        return raw
    }

    private fun decode24Bit(
        buffer: ByteBuffer,
        offset: Int,
        size: Int,
    ): FloatArray {
        val byteCount = (size / 3) * 3
        if (byteCount <= 0) return FloatArray(0)
        val pcm = slice(buffer, offset, byteCount)
        val out = FloatArray(byteCount / 3)
        for (i in out.indices) {
            val b0 = pcm.get().toInt() and 0xFF
            val b1 = pcm.get().toInt() and 0xFF
            val b2 = pcm.get().toInt() shl 16
            out[i] = ((b0 or (b1 shl 8) or b2) / 8388608f).coerceIn(-1f, 1f)
        }
        return out
    }

    private fun decode32Bit(
        buffer: ByteBuffer,
        offset: Int,
        size: Int,
    ): FloatArray {
        val byteCount = (size / 4) * 4
        if (byteCount <= 0) return FloatArray(0)
        val ints = IntArray(byteCount / 4)
        slice(buffer, offset, byteCount).asIntBuffer().get(ints)
        return FloatArray(ints.size) { (ints[it] / 2147483648.0).toFloat().coerceIn(-1f, 1f) }
    }
}
