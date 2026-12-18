package com.kinetix3d.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Task044AudioDecodeSliceBoundsTest {
    @Test
    fun `decode respects prior buffer limit and offset inside capacity`() {
        val backing = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder())
        val shorts = backing.asShortBuffer()
        shorts
            .put(100)
            .put(-200)
            .put(300)
            .put(-400)
        backing.limit(8)
        val out = AudioFormatDecodeHelper.decodePcmBytesToFloats(backing, offset = 2, size = 4, pcmEncoding = 2)
        assertEquals(2, out.size)
        assertEquals(-200 / 32768f, out[0], 0.0001f)
        assertEquals(300 / 32768f, out[1], 0.0001f)
    }

    @Test
    fun `offset plus size overflow clamps to remaining capacity`() {
        val buf = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
        buf
            .asShortBuffer()
            .put(1000)
            .put(-1000)
            .put(500)
            .put(-500)
        val out = AudioFormatDecodeHelper.decodePcmBytesToFloats(buf, offset = 4, size = Int.MAX_VALUE, pcmEncoding = 2)
        assertEquals(2, out.size)
        assertEquals(500 / 32768f, out[0], 0.0001f)
        assertEquals(-500 / 32768f, out[1], 0.0001f)
    }

    @Test
    fun `negative offset or non-positive size returns empty array`() {
        val buf = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
        buf
            .asShortBuffer()
            .put(1)
            .put(2)
            .put(3)
            .put(4)
        assertEquals(0, AudioFormatDecodeHelper.decodePcmBytesToFloats(buf, -1, 4, 2).size)
        assertEquals(0, AudioFormatDecodeHelper.decodePcmBytesToFloats(buf, 0, 0, 2).size)
        assertEquals(0, AudioFormatDecodeHelper.decodePcmBytesToFloats(buf, 0, -4, 2).size)
    }

    @Test
    fun `normal 16bit float 24bit and 32bit decode remains exact`() {
        val pcm16 = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
        pcm16.asShortBuffer().put(32767).put(-32768)
        val out16 = AudioFormatDecodeHelper.decodePcmBytesToFloats(pcm16, 0, 4, 2)
        assertEquals(32767 / 32768f, out16[0], 0.0001f)
        assertEquals(-1f, out16[1], 0.0001f)

        val pcmF = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
        pcmF.asFloatBuffer().put(0.25f).put(-0.5f)
        val outF = AudioFormatDecodeHelper.decodePcmBytesToFloats(pcmF, 0, 8, 4)
        assertArrayEquals(floatArrayOf(0.25f, -0.5f), outF, 0.00001f)

        val pcm24 = ByteBuffer.allocateDirect(6).order(ByteOrder.nativeOrder())
        // 0x7FFFFF = max positive, 0x800000 = min negative (little-endian)
        pcm24.put(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0x7F, 0x00, 0x00, 0x80.toByte()))
        val out24 = AudioFormatDecodeHelper.decodePcmBytesToFloats(pcm24, 0, 6, 21)
        assertEquals(8388607f / 8388608f, out24[0], 0.0001f)
        assertEquals(-1f, out24[1], 0.0001f)

        val pcm32 = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
        pcm32.asIntBuffer().put(Int.MAX_VALUE).put(Int.MIN_VALUE)
        val out32 = AudioFormatDecodeHelper.decodePcmBytesToFloats(pcm32, 0, 8, 22)
        assertEquals(1f, out32[0], 0.0001f)
        assertEquals(-1f, out32[1], 0.0001f)
    }
}
