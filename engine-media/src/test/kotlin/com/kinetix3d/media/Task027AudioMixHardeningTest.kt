package com.kinetix3d.media

import com.kinetix3d.model.AudioBusSpec
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class Task027AudioMixHardeningTest {
    @Test
    fun `decodes 16-bit PCM from an offset slice`() {
        // Two padding bytes, then 16384, -32768, 0 and 32767 little-endian.
        val pcm = byteArrayOf(1, 2, 0, 0x40, 0, 0x80.toByte(), 0, 0, 0xFF.toByte(), 0x7F)
        val buffer = ByteBuffer.wrap(pcm).order(ByteOrder.nativeOrder())
        val out = AudioFormatDecodeHelper.decodePcmBytesToFloats(buffer, 2, 8, 2)
        assertEquals(4, out.size)
        assertEquals(0.5f, out[0], 1e-4f)
        assertEquals(-1f, out[1])
        assertEquals(0f, out[2])
        assertEquals(32_767f / 32_768f, out[3], 1e-6f)
        assertTrue(AudioFormatDecodeHelper.decodePcmBytesToFloats(buffer, 0, 1, 2).isEmpty())
    }

    @Test
    fun `decodes float PCM sanitizing NaN infinities and out-of-range`() {
        val values = floatArrayOf(0.5f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 2f, -2f, -0.25f)
        val buffer = ByteBuffer.allocate(values.size * 4).order(ByteOrder.nativeOrder())
        values.forEach { buffer.putFloat(it) }
        buffer.flip()
        val out = AudioFormatDecodeHelper.decodePcmBytesToFloats(buffer, 0, values.size * 4, 4)
        assertEquals(values.size, out.size)
        assertContentEquals(floatArrayOf(0.5f, 0f, 0f, 0f, 1f, -1f, -0.25f), out)
        assertTrue(AudioFormatDecodeHelper.decodePcmBytesToFloats(buffer, 0, 3, 4).isEmpty())
    }

    @Test
    fun `decodes 24-bit packed PCM with sign extension`() {
        val buffer = ByteBuffer.allocate(9).order(ByteOrder.nativeOrder())
        // 0x400000 = +0.5, 0x800000 = -1.0, 0x7FFFFF = max positive.
        buffer.put(0.toByte()).put(0.toByte()).put(0x40.toByte())
        buffer.put(0.toByte()).put(0.toByte()).put(0x80.toByte())
        buffer.put(0xFF.toByte()).put(0xFF.toByte()).put(0x7F.toByte())
        buffer.flip()
        val out = AudioFormatDecodeHelper.decodePcmBytesToFloats(buffer, 0, 9, 21)
        assertEquals(3, out.size)
        assertEquals(0.5f, out[0], 1e-6f)
        assertEquals(-1f, out[1])
        assertEquals(8_388_607f / 8_388_608f, out[2], 1e-6f)
    }

    @Test
    fun `decodes 32-bit PCM normalized to minus one to one`() {
        val buffer = ByteBuffer.allocate(12).order(ByteOrder.nativeOrder())
        buffer.putInt(Int.MIN_VALUE)
        buffer.putInt(Int.MAX_VALUE)
        buffer.putInt(0)
        buffer.flip()
        val out = AudioFormatDecodeHelper.decodePcmBytesToFloats(buffer, 0, 12, 22)
        assertEquals(3, out.size)
        assertEquals(-1f, out[0])
        assertEquals(1f, out[1])
        assertEquals(0f, out[2])
    }

    @Test
    fun `resolvePcmEncoding preserves known encodings and falls back to 16-bit`() {
        assertEquals(2, AudioFormatDecodeHelper.resolvePcmEncoding(null))
        assertEquals(2, AudioFormatDecodeHelper.resolvePcmEncoding(99))
        assertEquals(2, AudioFormatDecodeHelper.resolvePcmEncoding(2))
        assertEquals(4, AudioFormatDecodeHelper.resolvePcmEncoding(4))
        assertEquals(21, AudioFormatDecodeHelper.resolvePcmEncoding(21))
        assertEquals(22, AudioFormatDecodeHelper.resolvePcmEncoding(22))
    }

    private fun assembler(
        chunks: MutableList<FloatArray>,
        blockFrames: Int = 64,
    ): StreamingTimelineAssembler = StreamingTimelineAssembler(48_000, blockFrames) { chunks.add(it.copyOf()) }

    private fun feed(
        asm: StreamingTimelineAssembler,
        frames: Int,
        left: Float,
        right: Float,
    ) {
        val block = FloatArray(64 * 2)
        var remaining = frames
        while (remaining > 0) {
            val n = minOf(64, remaining)
            for (f in 0 until n) {
                block[f * 2] = left
                block[f * 2 + 1] = right
            }
            asm.acceptSegmentBlock(if (n == 64) block else block.copyOf(n * 2))
            remaining -= n
        }
    }

    private fun flatten(chunks: List<FloatArray>): FloatArray {
        val flat = FloatArray(chunks.sumOf { it.size })
        var pos = 0
        for (chunk in chunks) {
            System.arraycopy(chunk, 0, flat, pos, chunk.size)
            pos += chunk.size
        }
        return flat
    }

    @Test
    fun `assembler preserves distinct left and right channels across tail flush`() {
        val chunks = ArrayList<FloatArray>()
        val asm = assembler(chunks)
        asm.beginSegment(0L, 1_000L)
        feed(asm, 1_000, 0.8f, -0.6f)
        asm.endSegment()
        // Overlaps the held tail: forces fade-out plus a flush of kept frames.
        asm.beginSegment(940L, 300L)
        feed(asm, 300, 0.35f, 0.15f)
        asm.endSegment()
        asm.finish(1_240L)
        val flat = flatten(chunks)
        // Frames 120..939 belong to segment one: L positive, R negative.
        for (frame in 120 until 940) {
            assertTrue(flat[frame * 2] > 0f, "L @$frame = ${flat[frame * 2]}")
            assertTrue(flat[frame * 2 + 1] < 0f, "R @$frame = ${flat[frame * 2 + 1]}")
        }
        assertEquals(1_240L, asm.emittedTimelineFrames)
    }

    @Test
    fun `overlapping and deep-overlap segments keep exact range frames`() {
        val overlap = assembler(ArrayList())
        overlap.beginSegment(0L, 10_000L)
        feed(overlap, 10_000, 0.5f, 0.5f)
        overlap.endSegment()
        // Starts 60 frames before the tail end (emitted + tail = 10_000).
        overlap.beginSegment(9_940L, 5_000L)
        feed(overlap, 5_000, 0.25f, 0.25f)
        overlap.endSegment()
        overlap.finish(14_940L)
        assertEquals(14_940L, overlap.emittedTimelineFrames)

        val deep = assembler(ArrayList())
        deep.beginSegment(0L, 5_000L)
        feed(deep, 5_000, 0.5f, 0.5f)
        deep.endSegment()
        // Starts behind emitted frames (4_880) and extends past the tail (5_000).
        deep.beginSegment(4_000L, 2_000L)
        feed(deep, 2_000, 0.25f, 0.25f)
        deep.endSegment()
        deep.finish(6_000L)
        assertEquals(6_000L, deep.emittedTimelineFrames)
    }

    @Test
    fun `skipped segment is engulfed and keeps prev fade-out length`() {
        val chunks = ArrayList<FloatArray>()
        val asm = assembler(chunks)
        asm.beginSegment(0L, 1_000L)
        feed(asm, 1_000, 1f, 1f)
        asm.endSegment()
        // Fully engulfed: skipped without discarding the tail, and endSegment
        // must keep prevSegFrames = 1_000.
        asm.beginSegment(950L, 50L)
        feed(asm, 50, 0.5f, 0.5f)
        asm.endSegment()
        assertEquals(880L, asm.emittedTimelineFrames)
        asm.beginSegment(940L, 500L)
        assertEquals(940L, asm.emittedTimelineFrames)
        feed(asm, 500, 0.25f, 0.25f)
        asm.endSegment()
        asm.finish(1_440L)
        val flat = flatten(chunks)
        assertTrue(flat[939 * 2] < 0.01f, "fade-out @939 = ${flat[939 * 2]}")
    }

    private fun planOf(clips: List<ClipMixEntry>): TimelineAudioMixPlan =
        TimelineAudioMixPlan(
            tracks = listOf(TrackMixEntry("a1", "a1", AudioBusSpec(), clips)),
            master = MasterDspConfig(),
        )

    private fun clip(
        id: String,
        timelineInUs: Long = 0L,
        timelineOutUs: Long = 10_000_000L,
    ): ClipMixEntry =
        ClipMixEntry(
            clipId = id,
            trackId = "a1",
            sourcePath = "/tmp/$id.wav",
            timelineInUs = timelineInUs,
            timelineOutUs = timelineOutUs,
            sourceInUs = 0L,
            sourceOutUs = timelineOutUs - timelineInUs,
        )

    private class LoudReader : ClipBlockReader {
        override val decoderState: ClipDecoderState = ClipDecoderState.OPEN
        override val diagProbeHasAudioTrack: Boolean = true
        override val diagPeak: Float = 0.1f

        override fun seekSourceUs(sourceUs: Long) = Unit

        override fun readStereo48k(
            out: FloatArray,
            maxFrames: Int,
        ): Int {
            for (i in 0 until maxFrames * 2) out[i] = 0.1f
            return maxFrames
        }

        override fun close() = Unit
    }

    private class EosEmptyReader : ClipBlockReader {
        override val decoderState: ClipDecoderState = ClipDecoderState.OPEN
        override val isAtEndOfStream: Boolean = true

        override fun seekSourceUs(sourceUs: Long) = Unit

        override fun readStereo48k(
            out: FloatArray,
            maxFrames: Int,
        ): Int = 0

        override fun close() = Unit
    }

    @Test
    fun `nine concurrent clips fail loud instead of dropping the ninth`() {
        val clips = (0 until 9).map { clip("c$it") }
        val mixer =
            StreamingMultiTrackMixer(
                planOf(clips),
                readerFactory = { LoudReader() },
                failOnDecoderOpenFailure = true,
            )
        val out = FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2)
        val failure = assertFailsWith<IllegalStateException> { mixer.renderBlock(0L, out) }
        assertTrue(failure.message.orEmpty().contains("MAX_CONCURRENT_AUDIO_CLIPS"))
    }

    @Test
    fun `ten sequential clips mix with eviction and zero-PCM guard`() {
        val clips = (0 until 10).map { clip("s$it", it * 1_000_000L, it * 1_000_000L + 500_000L) }
        val opens = HashMap<String, Int>()
        val mixer =
            StreamingMultiTrackMixer(
                planOf(clips),
                readerFactory = { entry ->
                    opens[entry.clipId] = (opens[entry.clipId] ?: 0) + 1
                    LoudReader()
                },
                failOnDecoderOpenFailure = true,
            )
        val out = FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2)
        for (i in 0 until 10) {
            mixer.renderBlock(i * 1_000_000L, out)
        }
        for (i in 0 until 10) {
            assertEquals(1, opens["s$i"], "s$i opened more than once")
        }
    }

    @Test
    fun `eos clip stays exhausted after eviction until seek resets`() {
        val clips = (0 until 9).map { clip("c$it") }
        var c0Opens = 0
        val mixer =
            StreamingMultiTrackMixer(
                planOf(clips),
                readerFactory = { entry ->
                    if (entry.clipId == "c0") c0Opens++
                    EosEmptyReader()
                },
            )
        val out = FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2)
        mixer.renderBlock(0L, out)
        assertEquals(1, c0Opens)
        mixer.renderBlock(1L, out)
        assertEquals(1, c0Opens, "exhausted clip must not be re-opened")
        mixer.seekToUs(0L)
        mixer.renderBlock(2L, out)
        assertEquals(2, c0Opens, "seekToUs must reset exhausted clips")
    }
}
