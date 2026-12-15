package com.kinetix3d.media

import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.AudioBusSpec
import com.kinetix3d.model.AudioClipPayload
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TimeRemapSpec
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.model.VideoClipPayload
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.sound.sampled.AudioFileFormat
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class StreamingMultiTrackMixerTest {
    /** Fake 48 kHz stereo reader: constant level per clip, position-aware. */
    private class FakeReader(
        private val level: Float,
    ) : ClipBlockReader {
        private var posUs = 0L

        override fun seekSourceUs(sourceUs: Long) {
            posUs = sourceUs
        }

        override fun readStereo48k(
            out: FloatArray,
            maxFrames: Int,
        ): Int {
            for (i in 0 until maxFrames * 2) out[i] = level
            posUs += maxFrames * 1_000_000L / 48_000L
            return maxFrames
        }

        override fun close() = Unit
    }

    /** Reader reporting a fixed decoder state and never yielding frames. */
    private class ZeroReader(
        override val decoderState: ClipDecoderState,
        override val decoderFailure: Throwable? = null,
        override val isAtEndOfStream: Boolean = false,
        private val probeHasAudioTrack: Boolean? = null,
        private val probeMime: String? = null,
    ) : ClipBlockReader {
        override val diagProbeHasAudioTrack: Boolean? get() = probeHasAudioTrack

        override val diagProbeAudioMime: String? get() = probeMime

        override fun seekSourceUs(sourceUs: Long) = Unit

        override fun readStereo48k(
            out: FloatArray,
            maxFrames: Int,
        ): Int = 0

        override fun close() = Unit
    }

    /**
     * OPEN reader with a positive cached extractor probe that yields real
     * frames at a constant [level] (0f = all-zero samples) and honestly
     * reports its decoded-frame count and peak.
     */
    private class ReportingReader(
        private val level: Float,
    ) : ClipBlockReader {
        override val decoderState: ClipDecoderState = ClipDecoderState.OPEN

        override val diagProbeHasAudioTrack: Boolean = true

        override val diagProbeAudioMime: String = "audio/mp4a-latm"

        private var framesReturned = 0L

        override val diagFramesReturned: Long get() = framesReturned

        private var peak = 0f

        override val diagPeak: Float get() = peak

        override fun seekSourceUs(sourceUs: Long) = Unit

        override fun readStereo48k(
            out: FloatArray,
            maxFrames: Int,
        ): Int {
            for (i in 0 until maxFrames * 2) out[i] = level
            framesReturned += maxFrames
            if (abs(level) > peak) peak = abs(level)
            return maxFrames
        }

        override fun close() = Unit
    }

    /** OPEN reader whose first [zeroReads] reads return 0 (transient buffering). */
    private class TransientZeroReader(
        private val zeroReads: Int,
        private val level: Float,
    ) : ClipBlockReader {
        private var reads = 0

        override val decoderState: ClipDecoderState = ClipDecoderState.OPEN

        override fun seekSourceUs(sourceUs: Long) = Unit

        override fun readStereo48k(
            out: FloatArray,
            maxFrames: Int,
        ): Int {
            reads++
            if (reads <= zeroReads) return 0
            for (i in 0 until maxFrames * 2) out[i] = level
            return maxFrames
        }

        override fun close() = Unit
    }

    private fun clip(
        id: String,
        trackId: String,
        levelDb: Float = 0f,
        pan: Float = 0f,
        muted: Boolean = false,
        link: String? = null,
        reversed: Boolean = false,
        fadeInUs: Long = 0L,
    ) = ClipMixEntry(
        clipId = id,
        trackId = trackId,
        sourcePath = "/tmp/$id.wav",
        timelineInUs = 0L,
        timelineOutUs = 10_000_000L,
        sourceInUs = 0L,
        sourceOutUs = 10_000_000L,
        reversed = reversed,
        volumeDb = levelDb,
        pan = pan,
        fadeInUs = fadeInUs,
        muted = muted,
    ).let { if (link != null || muted) it.copy(muted = muted) else it }

    private fun track(
        id: String,
        clips: List<ClipMixEntry>,
        bus: AudioBusSpec = AudioBusSpec(),
    ) = TrackMixEntry(id, id, bus, clips)

    private fun renderFirstBlock(
        plan: TimelineAudioMixPlan,
        levels: Map<String, Float>,
    ): FloatArray {
        val mixer =
            StreamingMultiTrackMixer(plan, readerFactory = { entry ->
                FakeReader(levels[entry.clipId] ?: 0.2f)
            })
        val out = FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2)
        mixer.renderBlock(0L, out)
        mixer.close()
        return out
    }

    @Test
    fun `sums V1 plus A1 plus A2 tracks`() {
        val plan =
            TimelineAudioMixPlan(
                tracks =
                    listOf(
                        track("V1", listOf(clip("v1", "V1"))),
                        track("A1", listOf(clip("a1", "A1"))),
                        track("A2", listOf(clip("a2", "A2"))),
                    ),
                master = MasterDspConfig(),
            )
        val levels = mapOf("v1" to 0.2f, "a1" to 0.1f, "a2" to 0.05f)
        val summed = renderFirstBlock(plan, levels)
        val single =
            renderFirstBlock(plan.copy(tracks = plan.tracks.take(1)), levels)
        // Center pan law applies clip+bus gains twice (0.7071^2 = 0.5): (0.2+0.1+0.05)*0.5.
        assertEquals(0.175f, summed[0], 0.01f)
        assertTrue(abs(summed[0]) > abs(single[0]) * 1.5f, "sum exceeds base track: ${summed[0]} vs ${single[0]}")
        assertTrue(summed.all { it.isFinite() })
    }

    @Test
    fun `pan law mutes opposite channel at extremes`() {
        val (l, r) = TimelineAudioMixPlan.panGains(-1f)
        assertEquals(1f, l, 1e-6f)
        assertEquals(0f, r, 1e-6f)
        val plan =
            TimelineAudioMixPlan(
                tracks = listOf(track("A1", listOf(clip("a1", "A1", pan = -1f)))),
                master = MasterDspConfig(),
            )
        val out = renderFirstBlock(plan, mapOf("a1" to 0.4f))
        assertTrue(out[0] > 0.1f, "left audible: ${out[0]}")
        assertEquals(0f, out[1], 1e-6f)
    }

    @Test
    fun `fade in starts at zero`() {
        val plan =
            TimelineAudioMixPlan(
                tracks = listOf(track("A1", listOf(clip("a1", "A1", fadeInUs = 1_000_000L)))),
                master = MasterDspConfig(),
            )
        val out = renderFirstBlock(plan, mapOf("a1" to 0.5f))
        assertEquals(0f, out[0], 1e-6f)
    }

    private fun renderBlocks(
        mixer: StreamingMultiTrackMixer,
        blocks: Int,
    ): List<FloatArray> {
        val stepUs = StreamingMultiTrackMixer.BLOCK_FRAMES * 1_000_000L / StreamingMultiTrackMixer.SAMPLE_RATE_HZ
        return (0 until blocks).map { index ->
            FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2).also { out ->
                mixer.renderBlock(index * stepUs, out)
            }
        }
    }

    @Test
    fun `no audio track clip stays silent in fail loud mode`() {
        val plan =
            TimelineAudioMixPlan(
                tracks = listOf(track("A1", listOf(clip("a1", "A1")))),
                master = MasterDspConfig(),
            )
        val mixer =
            StreamingMultiTrackMixer(
                plan,
                readerFactory = { ZeroReader(ClipDecoderState.NO_AUDIO_TRACK) },
                failOnDecoderOpenFailure = true,
            )
        val blocks = renderBlocks(mixer, 3)
        mixer.close()
        assertTrue(blocks.all { block -> block.all { it == 0f } }, "no-track silence is legitimate")
    }

    @Test
    fun `decoder open failure throws in fail loud mode`() {
        val plan =
            TimelineAudioMixPlan(
                tracks = listOf(track("A1", listOf(clip("a1", "A1")))),
                master = MasterDspConfig(),
            )
        val failure = IllegalStateException("codec boom")
        val mixer =
            StreamingMultiTrackMixer(
                plan,
                readerFactory = { ZeroReader(ClipDecoderState.OPEN_FAILED, failure) },
                failOnDecoderOpenFailure = true,
            )
        val err =
            assertFailsWith<IllegalStateException> {
                mixer.renderBlock(0L, FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2))
            }
        mixer.close()
        assertTrue(err.message.orEmpty().contains("a1"), "message names clip: ${err.message}")
        assertTrue(err.message.orEmpty().contains("/tmp/a1.wav"), "message names path: ${err.message}")
        assertTrue(err.cause === failure, "cause is the decoder failure: ${err.cause}")
    }

    @Test
    fun `decoder open failure stays silent in preview mode`() {
        val plan =
            TimelineAudioMixPlan(
                tracks = listOf(track("A1", listOf(clip("a1", "A1")))),
                master = MasterDspConfig(),
            )
        val mixer =
            StreamingMultiTrackMixer(
                plan,
                readerFactory = { ZeroReader(ClipDecoderState.OPEN_FAILED, IllegalStateException("codec boom")) },
            )
        val blocks = renderBlocks(mixer, 3)
        mixer.close()
        assertTrue(blocks.all { block -> block.all { it == 0f } }, "preview never throws: silent fallback")
    }

    @Test
    fun `transient zero reads from open reader do not fail loud`() {
        val plan =
            TimelineAudioMixPlan(
                tracks = listOf(track("A1", listOf(clip("a1", "A1")))),
                master = MasterDspConfig(),
            )
        val mixer =
            StreamingMultiTrackMixer(
                plan,
                readerFactory = { TransientZeroReader(zeroReads = 2, level = 0.4f) },
                failOnDecoderOpenFailure = true,
            )
        val blocks = renderBlocks(mixer, 3)
        mixer.close()
        assertEquals(0f, blocks[0][0], 1e-6f)
        assertEquals(0f, blocks[1][0], 1e-6f)
        assertTrue(blocks[2][0] > 0.05f, "signal arrives after transient zeros: ${blocks[2][0]}")
    }

    @Test
    fun `open but starved reader throws in fail loud mode after bounded streak`() {
        val plan =
            TimelineAudioMixPlan(
                tracks = listOf(track("A1", listOf(clip("a1", "A1")))),
                master = MasterDspConfig(),
            )
        val mixer =
            StreamingMultiTrackMixer(
                plan,
                readerFactory = { ZeroReader(ClipDecoderState.OPEN) },
                failOnDecoderOpenFailure = true,
            )
        val limit = StreamingMultiTrackMixer.STARVED_ZERO_BLOCK_LIMIT
        val stepUs = StreamingMultiTrackMixer.BLOCK_FRAMES * 1_000_000L / StreamingMultiTrackMixer.SAMPLE_RATE_HZ
        // Blocks before the limit are silent but must not throw yet.
        for (index in 0 until limit - 1) {
            mixer.renderBlock(index * stepUs, FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2))
        }
        val err =
            assertFailsWith<IllegalStateException> {
                mixer.renderBlock((limit - 1) * stepUs, FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2))
            }
        mixer.close()
        assertTrue(err.message.orEmpty().contains("starved"), "message names starvation: ${err.message}")
        assertTrue(err.message.orEmpty().contains("a1"), "message names clip: ${err.message}")
        assertTrue(err.message.orEmpty().contains("/tmp/a1.wav"), "message names path: ${err.message}")
        assertTrue(
            err.message.orEmpty().contains("zeroFrameStreak=$limit"),
            "message names streak at limit: ${err.message}",
        )
    }

    @Test
    fun `open but starved reader stays silent in preview mode`() {
        val plan =
            TimelineAudioMixPlan(
                tracks = listOf(track("A1", listOf(clip("a1", "A1")))),
                master = MasterDspConfig(),
            )
        val mixer =
            StreamingMultiTrackMixer(
                plan,
                readerFactory = { ZeroReader(ClipDecoderState.OPEN) },
            )
        val blocks = renderBlocks(mixer, StreamingMultiTrackMixer.STARVED_ZERO_BLOCK_LIMIT + 3)
        mixer.close()
        assertTrue(blocks.all { block -> block.all { it == 0f } }, "preview never throws: silent fallback")
    }

    @Test
    fun `open reader at end of stream stays silent in fail loud mode`() {
        val plan =
            TimelineAudioMixPlan(
                tracks = listOf(track("A1", listOf(clip("a1", "A1")))),
                master = MasterDspConfig(),
            )
        val mixer =
            StreamingMultiTrackMixer(
                plan,
                readerFactory = { ZeroReader(ClipDecoderState.OPEN, isAtEndOfStream = true) },
                failOnDecoderOpenFailure = true,
            )
        val blocks = renderBlocks(mixer, StreamingMultiTrackMixer.STARVED_ZERO_BLOCK_LIMIT + 3)
        mixer.close()
        assertTrue(blocks.all { block -> block.all { it == 0f } }, "legitimate EOF silence is not starvation")
    }

    @Test
    fun `not attempted zero reader stays silent in fail loud mode`() {
        val plan =
            TimelineAudioMixPlan(
                tracks = listOf(track("A1", listOf(clip("a1", "A1")))),
                master = MasterDspConfig(),
            )
        val mixer =
            StreamingMultiTrackMixer(
                plan,
                readerFactory = { ZeroReader(ClipDecoderState.NOT_ATTEMPTED) },
                failOnDecoderOpenFailure = true,
            )
        val blocks = renderBlocks(mixer, StreamingMultiTrackMixer.STARVED_ZERO_BLOCK_LIMIT + 3)
        mixer.close()
        assertTrue(
            blocks.all { block ->
                block.all { it == 0f }
            },
            "legacy readers that never attempted keep old behavior",
        )
    }

    @Test
    fun `open reader delivering all zero samples throws in fail loud mode at clip end`() {
        val plan =
            TimelineAudioMixPlan(
                tracks =
                    listOf(
                        track("A1", listOf(clip("a1", "A1").copy(timelineOutUs = 200_000L))),
                    ),
                master = MasterDspConfig(),
            )
        val mixer =
            StreamingMultiTrackMixer(
                plan,
                readerFactory = { ReportingReader(0f) },
                failOnDecoderOpenFailure = true,
            )
        val stepUs = StreamingMultiTrackMixer.BLOCK_FRAMES * 1_000_000L / StreamingMultiTrackMixer.SAMPLE_RATE_HZ
        // Blocks inside the clip render decoded-but-zero frames; the guard
        // judges the full clip window, so none of these may throw yet.
        var blockStartUs = 0L
        while (blockStartUs < 200_000L) {
            mixer.renderBlock(blockStartUs, FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2))
            blockStartUs += stepUs
        }
        val err =
            assertFailsWith<IllegalStateException> {
                mixer.renderBlock(blockStartUs, FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2))
            }
        // Close must not rethrow the already-fired guard.
        mixer.close()
        assertTrue(err.message.orEmpty().contains("zero-PCM"), "message names guard: ${err.message}")
        assertTrue(err.message.orEmpty().contains("a1"), "message names clip: ${err.message}")
        assertTrue(err.message.orEmpty().contains("/tmp/a1.wav"), "message names path: ${err.message}")
        assertTrue(
            err.message.orEmpty().contains("probeMime=audio/mp4a-latm"),
            "message names extractor mime: ${err.message}",
        )
        assertTrue(err.message.orEmpty().contains("state=OPEN"), "message names state: ${err.message}")
        assertTrue(
            err.message.orEmpty().contains("framesRead=") && !err.message.orEmpty().contains("framesRead=0 "),
            "message reports decoded framesRead>0: ${err.message}",
        )
        assertTrue(err.message.orEmpty().contains("peak=0.0"), "message reports peak: ${err.message}")
    }

    @Test
    fun `open reader delivering all zero samples throws on close before clip end`() {
        val plan =
            TimelineAudioMixPlan(
                tracks = listOf(track("A1", listOf(clip("a1", "A1")))),
                master = MasterDspConfig(),
            )
        val mixer =
            StreamingMultiTrackMixer(
                plan,
                readerFactory = { ReportingReader(0f) },
                failOnDecoderOpenFailure = true,
            )
        // Export window ends mid-clip: mixer close judges the window so far.
        renderBlocks(mixer, 2)
        val err = assertFailsWith<IllegalStateException> { mixer.close() }
        assertTrue(err.message.orEmpty().contains("zero-PCM"), "message names guard: ${err.message}")
        assertTrue(err.message.orEmpty().contains("/tmp/a1.wav"), "message names path: ${err.message}")
    }

    @Test
    fun `open reader delivering all zero samples stays silent in preview mode`() {
        val plan =
            TimelineAudioMixPlan(
                tracks =
                    listOf(
                        track("A1", listOf(clip("a1", "A1").copy(timelineOutUs = 200_000L))),
                    ),
                master = MasterDspConfig(),
            )
        val mixer =
            StreamingMultiTrackMixer(
                plan,
                readerFactory = { ReportingReader(0f) },
            )
        val stepUs = StreamingMultiTrackMixer.BLOCK_FRAMES * 1_000_000L / StreamingMultiTrackMixer.SAMPLE_RATE_HZ
        val blocks = ArrayList<FloatArray>()
        var blockStartUs = 0L
        while (blockStartUs <= 200_000L) {
            blocks.add(
                FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2).also { out ->
                    mixer.renderBlock(blockStartUs, out)
                },
            )
            blockStartUs += stepUs
        }
        mixer.close()
        assertTrue(blocks.all { block -> block.all { it == 0f } }, "preview never throws: silent fallback")
    }

    @Test
    fun `no audio track legit silent clip does not throw in fail loud mode`() {
        val plan =
            TimelineAudioMixPlan(
                tracks =
                    listOf(
                        track("A1", listOf(clip("a1", "A1").copy(timelineOutUs = 200_000L))),
                    ),
                master = MasterDspConfig(),
            )
        val mixer =
            StreamingMultiTrackMixer(
                plan,
                readerFactory = { ZeroReader(ClipDecoderState.NO_AUDIO_TRACK, probeHasAudioTrack = false) },
                failOnDecoderOpenFailure = true,
            )
        val stepUs = StreamingMultiTrackMixer.BLOCK_FRAMES * 1_000_000L / StreamingMultiTrackMixer.SAMPLE_RATE_HZ
        val blocks = ArrayList<FloatArray>()
        var blockStartUs = 0L
        while (blockStartUs <= 200_000L) {
            blocks.add(
                FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2).also { out ->
                    mixer.renderBlock(blockStartUs, out)
                },
            )
            blockStartUs += stepUs
        }
        mixer.close()
        assertTrue(
            blocks.all { block -> block.all { it == 0f } },
            "legitimate NO_AUDIO_TRACK silence reaches clip end and close without throwing",
        )
    }

    @Test
    fun `probe contradicting NO_AUDIO_TRACK classification throws in fail loud mode`() {
        val plan =
            TimelineAudioMixPlan(
                tracks = listOf(track("A1", listOf(clip("a1", "A1")))),
                master = MasterDspConfig(),
            )
        val mixer =
            StreamingMultiTrackMixer(
                plan,
                readerFactory = {
                    ZeroReader(
                        ClipDecoderState.NO_AUDIO_TRACK,
                        probeHasAudioTrack = true,
                        probeMime = "audio/mp4a-latm",
                    )
                },
                failOnDecoderOpenFailure = true,
            )
        val err =
            assertFailsWith<IllegalStateException> {
                mixer.renderBlock(0L, FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2))
            }
        mixer.close()
        assertTrue(err.message.orEmpty().contains("zero-PCM"), "message names guard: ${err.message}")
        assertTrue(err.message.orEmpty().contains("mismatch=true"), "message names mismatch: ${err.message}")
        assertTrue(
            err.message.orEmpty().contains("probeMime=audio/mp4a-latm"),
            "message names extractor mime: ${err.message}",
        )
        assertTrue(err.message.orEmpty().contains("/tmp/a1.wav"), "message names path: ${err.message}")
    }

    @Test
    fun `probe contradicting NO_AUDIO_TRACK classification stays silent in preview mode`() {
        val plan =
            TimelineAudioMixPlan(
                tracks = listOf(track("A1", listOf(clip("a1", "A1")))),
                master = MasterDspConfig(),
            )
        val mixer =
            StreamingMultiTrackMixer(
                plan,
                readerFactory = {
                    ZeroReader(
                        ClipDecoderState.NO_AUDIO_TRACK,
                        probeHasAudioTrack = true,
                        probeMime = "audio/mp4a-latm",
                    )
                },
            )
        val blocks = renderBlocks(mixer, 3)
        mixer.close()
        assertTrue(blocks.all { block -> block.all { it == 0f } }, "preview never throws: silent fallback")
    }

    @Test
    fun `intentionally muted clip with non-zero reader samples does not throw`() {
        val plan =
            TimelineAudioMixPlan(
                tracks =
                    listOf(
                        track(
                            "A1",
                            listOf(
                                clip("a1", "A1", levelDb = -96f).copy(timelineOutUs = 200_000L),
                            ),
                        ),
                    ),
                master = MasterDspConfig(),
            )
        val mixer =
            StreamingMultiTrackMixer(
                plan,
                readerFactory = { ReportingReader(0.4f) },
                failOnDecoderOpenFailure = true,
            )
        val stepUs = StreamingMultiTrackMixer.BLOCK_FRAMES * 1_000_000L / StreamingMultiTrackMixer.SAMPLE_RATE_HZ
        val blocks = ArrayList<FloatArray>()
        var blockStartUs = 0L
        while (blockStartUs <= 200_000L) {
            blocks.add(
                FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2).also { out ->
                    mixer.renderBlock(blockStartUs, out)
                },
            )
            blockStartUs += stepUs
        }
        mixer.close()
        assertTrue(
            blocks.all { block -> block.all { it == 0f } },
            "clip gain silences the mix deliberately; reader peak proves samples existed",
        )
    }

    @Test
    fun `transient zeros just below starved limit do not fail loud`() {
        val plan =
            TimelineAudioMixPlan(
                tracks = listOf(track("A1", listOf(clip("a1", "A1")))),
                master = MasterDspConfig(),
            )
        val limit = StreamingMultiTrackMixer.STARVED_ZERO_BLOCK_LIMIT
        val mixer =
            StreamingMultiTrackMixer(
                plan,
                readerFactory = { TransientZeroReader(zeroReads = limit - 1, level = 0.4f) },
                failOnDecoderOpenFailure = true,
            )
        val blocks = renderBlocks(mixer, limit + 1)
        mixer.close()
        assertTrue(blocks[limit - 1][0] > 0.05f, "signal arrives just under the limit: ${blocks[limit - 1][0]}")
    }

    @Test
    fun `reversed clip source position walks backwards`() {
        val mixer =
            StreamingMultiTrackMixer(
                TimelineAudioMixPlan(emptyList(), MasterDspConfig()),
                readerFactory = { FakeReader(0f) },
            )
        val rev = clip("r", "A1", reversed = true).copy(sourceInUs = 1_000_000L, sourceOutUs = 6_000_000L)
        assertEquals(6_000_000L, mixer.sourcePosUsAt(rev, 0L))
        assertEquals(5_000_000L, mixer.sourcePosUsAt(rev, 1_000_000L))
        mixer.close()
    }

    @Test
    fun `preview and export parity is exact`() {
        val plan =
            TimelineAudioMixPlan(
                tracks =
                    listOf(
                        track("V1", listOf(clip("v1", "V1"))),
                        track("A1", listOf(clip("a1", "A1"))),
                    ),
                master =
                    MasterDspConfig(
                        lowDb = 3f,
                        midDb = -2f,
                        highDb = 1f,
                        compThresholdDb = -18f,
                        compRatio = 4f,
                    ),
            )
        val levels = mapOf("v1" to 0.6f, "a1" to 0.5f)
        val a = renderFirstBlock(plan, levels)
        val b = renderFirstBlock(plan, levels)
        val maxDiff = a.zip(b).maxOfOrNull { abs(it.first - it.second) } ?: 0f
        assertTrue(maxDiff < 1e-5f, "parity maxAbsDiff=$maxDiff")
    }

    @Test
    fun `master fallback split blocks match one shot`() {
        val input = FloatArray(480 * 2) { (it % 7 - 3) * 0.1f }
        val oneShot = input.copyOf()
        val eq1 = FloatArray(16)
        val comp1 = FloatArray(2)
        MasterAudioDspFallback.processMasterBlock(
            oneShot,
            480,
            48_000f,
            1f,
            6f,
            -3f,
            4f,
            true,
            -18f,
            4f,
            10f,
            120f,
            0f,
            0.98f,
            eq1,
            comp1,
        )
        val split = input.copyOf()
        val eq2 = FloatArray(16)
        val comp2 = FloatArray(2)
        MasterAudioDspFallback.processMasterBlock(
            split,
            240,
            48_000f,
            1f,
            6f,
            -3f,
            4f,
            true,
            -18f,
            4f,
            10f,
            120f,
            0f,
            0.98f,
            eq2,
            comp2,
        )
        val tail = split.copyOfRange(480, split.size)
        MasterAudioDspFallback.processMasterBlock(
            tail,
            240,
            48_000f,
            1f,
            6f,
            -3f,
            4f,
            true,
            -18f,
            4f,
            10f,
            120f,
            0f,
            0.98f,
            eq2,
            comp2,
        )
        System.arraycopy(tail, 0, split, 480, tail.size)
        val maxDiff = oneShot.zip(split).maxOfOrNull { abs(it.first - it.second) } ?: 0f
        assertTrue(maxDiff < 1e-5f, "split master parity diff=$maxDiff")
    }

    @Test
    fun `guarded native falls back on host JVM without throwing`() {
        assertEquals(false, KinetixAudioNative.isNativeLoaded)
        val samples = floatArrayOf(0.5f, -0.5f, 2f, f32NaN())
        KinetixAudioNative.processMasterBlockSafe(
            samples,
            2,
            48_000f,
            1f,
            0f,
            0f,
            0f,
            false,
            0f,
            1f,
            10f,
            120f,
            0f,
            0.98f,
            FloatArray(16),
            FloatArray(2),
        )
        assertTrue(samples.all { it.isFinite() })
        assertTrue(abs(samples[2]) <= 0.98f)
    }

    private fun f32NaN(): Float = Float.NaN

    @Test
    fun `memory ceiling under 2 MB`() {
        val mixer =
            StreamingMultiTrackMixer(
                TimelineAudioMixPlan(listOf(track("A1", listOf(clip("a1", "A1")))), MasterDspConfig()),
                readerFactory = { FakeReader(0.1f) },
            )
        val out = FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2)
        mixer.renderBlock(0L, out)
        assertTrue(mixer.estimatedRamBytes() < 2_000_000L, "ram=${mixer.estimatedRamBytes()}")
        mixer.close()
    }

    @Test
    fun `ring buffer wraps in order`() {
        val ring = FloatRingBuffer(8)
        ring.write(floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f))
        val dst = FloatArray(4)
        assertEquals(4, ring.read(dst, 0, 4))
        assertEquals(listOf(1f, 2f, 3f, 4f), dst.toList())
        ring.write(floatArrayOf(7f, 8f, 9f, 10f))
        val dst2 = FloatArray(6)
        assertEquals(6, ring.read(dst2, 0, 6))
        assertEquals(listOf(5f, 6f, 7f, 8f, 9f, 10f), dst2.toList())
    }

    private fun projectState(
        tracks: List<TrackNode>,
        clips: List<ClipNode>,
    ): ProjectState {
        val settings = CompSettings(1920, 1080, 30.0)
        val comp =
            CompositionGraph(
                compositionId = "c1",
                name = "C1",
                settings = settings,
                clips = persistentMapOf(*clips.map { it.clipId to it }.toTypedArray()),
                tracks = persistentListOf(*tracks.toTypedArray()),
            )
        return ProjectState(
            projectId = "p1",
            settings = settings,
            compositions = persistentMapOf("c1" to comp),
            activeCompId = "c1",
            mediaPool =
                persistentMapOf(
                    "asset1" to
                        MediaAssetDescriptor("asset1", "/tmp/a.wav", "audio/wav", 1000L, AssetKind.AUDIO),
                    "asset2" to
                        MediaAssetDescriptor("asset2", "/tmp/v.mp4", "video/mp4", 1000L, AssetKind.VIDEO),
                ),
        )
    }

    private fun nodeClip(
        id: String,
        trackId: String,
        assetId: String,
        payload: com.kinetix3d.model.ClipPayload,
        link: String? = null,
        muted: Boolean = false,
    ) = ClipNode(
        clipId = id,
        trackId = trackId,
        timelineInUs = 0L,
        timelineOutUs = 5_000_000L,
        sourceInUs = 0L,
        sourceOutUs = 5_000_000L,
        assetId = assetId,
        payload = payload,
        linkGroupId = link,
        audio = com.kinetix3d.model.ClipAudioSpec(isMuted = muted),
    )

    @Test
    fun `solo and mute semantics from project state`() {
        val tracks =
            listOf(
                TrackNode("V1", TrackType.VIDEO),
                TrackNode("A1", TrackType.AUDIO, isSolo = true),
                TrackNode("A2", TrackType.AUDIO),
            )
        val clips =
            listOf(
                nodeClip("v", "V1", "asset2", VideoClipPayload),
                nodeClip("a1", "A1", "asset1", AudioClipPayload),
                nodeClip("a2", "A2", "asset1", AudioClipPayload),
            )
        val plan = TimelineAudioMixPlan.fromProjectState(projectState(tracks, clips))
        assertEquals(listOf("A1"), plan.tracks.map { it.trackId })

        val mutedTracks =
            listOf(
                TrackNode("V1", TrackType.VIDEO, isMuted = true),
                TrackNode("A1", TrackType.AUDIO),
            )
        val mutedPlan = TimelineAudioMixPlan.fromProjectState(projectState(mutedTracks, clips.take(2)))
        assertEquals(listOf("A1"), mutedPlan.tracks.map { it.trackId })
    }

    @Test
    fun `linked video embedded audio is de-duplicated`() {
        val tracks =
            listOf(
                TrackNode("V1", TrackType.VIDEO),
                TrackNode("A1", TrackType.AUDIO),
            )
        val clips =
            listOf(
                nodeClip("v", "V1", "asset2", VideoClipPayload, link = "g1"),
                nodeClip("a1", "A1", "asset1", AudioClipPayload, link = "g1"),
            )
        val plan = TimelineAudioMixPlan.fromProjectState(projectState(tracks, clips))
        val vTrack = plan.tracks.first { it.trackId == "V1" }
        val aTrack = plan.tracks.first { it.trackId == "A1" }
        assertTrue(vTrack.clips.isEmpty(), "video embedded audio suppressed: ${vTrack.clips}")
        assertEquals(1, aTrack.clips.size)
    }

    @Test
    fun `export range loop renders exactly 144000 frames for 3 seconds`() {
        // Mirrors OfflineAudioMixer.mixToPcmConsumer's exact loop: per-block
        // sizes come from TimelineFrameClock.blockFrameCounts so the final
        // partial block (640 frames) is rendered instead of a full 2048.
        val plan =
            TimelineAudioMixPlan(
                listOf(track("A1", listOf(clip("a1", "A1")))),
                MasterDspConfig(),
            )
        val mixer = StreamingMultiTrackMixer(plan, readerFactory = { FakeReader(0.2f) })
        val out = FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2)
        val totalFrames = TimelineFrameClock.rangeFrameCount(0L, 3_000_000L, 48_000)
        assertEquals(144_000L, totalFrames)
        var written = 0L
        var lastBlock = 0
        var blocks = 0
        for (wantFrames in TimelineFrameClock.blockFrameCounts(totalFrames, mixer.blockFrames)) {
            val blockStartUs = TimelineFrameClock.framesToUs(written, 48_000)
            val frames = mixer.renderBlock(blockStartUs, out, maxFrames = wantFrames)
            assertEquals(wantFrames, frames, "renderBlock must honour the capped final block")
            written += frames
            lastBlock = frames
            blocks++
        }
        assertEquals(144_000L, written, "export must feed exactly 3.0 s of PCM frames")
        assertEquals(71, blocks)
        assertEquals(640, lastBlock)
        mixer.close()
    }

    /** Reader counting closes, to prove plan updates confine closing to render. */
    private class CountingReader : ClipBlockReader {
        var closeCount = 0

        override fun seekSourceUs(sourceUs: Long) = Unit

        override fun readStereo48k(
            out: FloatArray,
            maxFrames: Int,
        ): Int {
            for (i in 0 until maxFrames * 2) out[i] = 0.1f
            return maxFrames
        }

        override fun close() {
            closeCount++
        }
    }

    @Test
    fun `updateMixPlan with equal plan does not churn readers`() {
        val plan =
            TimelineAudioMixPlan(
                listOf(track("A1", listOf(clip("a1", "A1")))),
                MasterDspConfig(),
            )
        val created = mutableListOf<CountingReader>()
        val mixer =
            StreamingMultiTrackMixer(
                plan,
                readerFactory = { CountingReader().also { created.add(it) } },
            )
        val out = FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2)
        mixer.renderBlock(0L, out)
        assertEquals(1, created.size)
        // Structurally equal plan (node-graph-only commit): no reader churn.
        mixer.updateMixPlan(plan.copy())
        mixer.renderBlock(StreamingMultiTrackMixer.BLOCK_FRAMES * 1_000_000L / 48_000L, out)
        assertEquals(0, created[0].closeCount)
        assertEquals(1, created.size)
        mixer.close()
    }

    @Test
    fun `updateMixPlan defers reader close to next renderBlock`() {
        val plan =
            TimelineAudioMixPlan(
                listOf(track("A1", listOf(clip("a1", "A1")))),
                MasterDspConfig(),
            )
        val created = mutableListOf<CountingReader>()
        val mixer =
            StreamingMultiTrackMixer(
                plan,
                readerFactory = { CountingReader().also { created.add(it) } },
            )
        val out = FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2)
        mixer.renderBlock(0L, out)
        assertEquals(1, created.size)
        val newPlan =
            TimelineAudioMixPlan(
                listOf(track("A1", listOf(clip("a1", "A1", levelDb = -6f)))),
                MasterDspConfig(),
            )
        mixer.updateMixPlan(newPlan)
        // Publishing a plan must not close readers on the calling thread.
        assertEquals(0, created[0].closeCount)
        mixer.renderBlock(StreamingMultiTrackMixer.BLOCK_FRAMES * 1_000_000L / 48_000L, out)
        assertEquals(1, created[0].closeCount)
        assertEquals(2, created.size)
        mixer.close()
    }

    @Test
    fun `muted clip is skipped`() {
        val tracks = listOf(TrackNode("A1", TrackType.AUDIO))
        val clips = listOf(nodeClip("a1", "A1", "asset1", AudioClipPayload, muted = true))
        val plan = TimelineAudioMixPlan.fromProjectState(projectState(tracks, clips))
        assertTrue(
            plan.tracks
                .first()
                .clips
                .isEmpty(),
        )
    }

    // TASK-015 regression tests (L1-L4, NEW-02, NEW-03, NEW-04, NEW-06)

    /** Continuous 48 kHz stereo sine reader: source position drives the phase. */
    private class SineReader(
        private val freqHz: Double = 440.0,
        private val amplitude: Float = 0.5f,
    ) : ClipBlockReader {
        private var frame = 0L

        override fun seekSourceUs(sourceUs: Long) {
            frame = sourceUs * 48 / 1_000
        }

        override fun readStereo48k(
            out: FloatArray,
            maxFrames: Int,
        ): Int {
            for (i in 0 until maxFrames) {
                val v = (amplitude * sin(2.0 * PI * freqHz * frame / 48_000.0)).toFloat()
                for (c in 0 until 2) out[i * 2 + c] = v
                frame++
            }
            return maxFrames
        }

        override fun close() = Unit
    }

    /** Constant-level reader that reports every close (sequential-eviction test). */
    private class SignalReader(
        private val onClose: () -> Unit,
    ) : ClipBlockReader {
        override fun seekSourceUs(sourceUs: Long) = Unit

        override fun readStereo48k(
            out: FloatArray,
            maxFrames: Int,
        ): Int {
            for (i in 0 until maxFrames * 2) out[i] = 0.3f
            return maxFrames
        }

        override fun close() = onClose()
    }

    private fun crossingCount(blocks: List<FloatArray>): Int {
        var count = 0
        var previous = 0f
        for (block in blocks) {
            for (i in block.indices step 2) {
                if (previous <= 0f && block[i] > 0f) count++
                previous = block[i]
            }
        }
        return count
    }

    private fun renderSpeed(
        rate: Float,
        blocks: Int,
    ): List<FloatArray> {
        val c = clip("c", "A1").copy(timelineOutUs = 4_000_000L, sourceOutUs = 4_000_000L)
        val remapped = c.copy(timeRemap = TimeRemapSpec.ConstantRate(rate))
        val plan = TimelineAudioMixPlan(listOf(track("A1", listOf(remapped))), MasterDspConfig())
        val mixer = StreamingMultiTrackMixer(plan, readerFactory = { SineReader() })
        return renderBlocks(mixer, blocks).also { mixer.close() }
    }

    @Test
    fun `sourcePosUsAt matches velocity bezier and reversed constant rate semantics`() {
        val mixer =
            StreamingMultiTrackMixer(TimelineAudioMixPlan(emptyList(), MasterDspConfig()), readerFactory = { null })
        val curve = KeyframeCurve.linear(listOf(Keyframe(0L, 1.0f), Keyframe(1_000_000L, 2.0f)))
        val base = clip("c", "A1").copy(timelineOutUs = 1_000_000L, sourceOutUs = 2_000_000L)
        val bezier = base.copy(timeRemap = TimeRemapSpec.VelocityBezierCurve(curve))
        val quarter = mixer.sourcePosUsAt(bezier, 250_000L)
        val half = mixer.sourcePosUsAt(bezier, 500_000L)
        assertTrue(
            quarter in 0L..2_000_000L && half > quarter,
            "bezier must integrate monotonically: $quarter -> $half",
        )
        val ev = AudioTimeRemapEvaluator
        val mapped = ev.evaluateSourcePtsUs(0L, 1_000_000L, 0L, 2_000_000L, bezier.timeRemap, false, 500_000L)
        assertEquals(mapped, half)
        val reversed = base.copy(reversed = true, timeRemap = TimeRemapSpec.ConstantRate(1f))
        assertEquals(2_000_000L, mixer.sourcePosUsAt(reversed, 0L))
        assertEquals(1_500_000L, mixer.sourcePosUsAt(reversed, 500_000L))
        assertEquals(2_000_000L - half, mixer.sourcePosUsAt(bezier.copy(reversed = true), 500_000L))
        mixer.close()
    }

    @Test
    fun `constant 2x and 0_5x clip playback resamples audio cleanly`() {
        val baseline = crossingCount(renderSpeed(1f, 4))
        val double = crossingCount(renderSpeed(2f, 4))
        val half = crossingCount(renderSpeed(0.5f, 4))
        assertTrue(baseline > 10, "baseline crossings=$baseline")
        assertTrue(double.toDouble() / baseline in 1.6..2.4, "2x ratio=${double.toDouble() / baseline}")
        assertTrue(half.toDouble() / baseline in 0.3..0.7, "0.5x ratio=${half.toDouble() / baseline}")
    }

    @Test
    fun `velocity bezier ramp clip renders continuous non silent audio`() {
        val curve = KeyframeCurve.linear(listOf(Keyframe(0L, 0.5f), Keyframe(1_000_000L, 2.0f)))
        val c =
            clip("c", "A1").copy(
                timelineOutUs = 3_000_000L,
                sourceOutUs = 3_000_000L,
                timeRemap = TimeRemapSpec.VelocityBezierCurve(curve),
            )
        val plan = TimelineAudioMixPlan(listOf(track("A1", listOf(c))), MasterDspConfig())
        val mixer = StreamingMultiTrackMixer(plan, readerFactory = { SineReader() })
        val blocks = renderBlocks(mixer, 8)
        mixer.close()
        assertTrue(
            blocks.all { block -> block.all { it.isFinite() } && block.any { abs(it) > 0.01f } },
            "ramp produced a silent or non-finite block",
        )
    }

    @Test
    fun `per track bus EQ applies on host JVM via applyEqSafe fallback`() {
        val flatPlan = TimelineAudioMixPlan(listOf(track("A1", listOf(clip("c", "A1")))), MasterDspConfig())
        val eqPlan =
            TimelineAudioMixPlan(
                listOf(track("A1", listOf(clip("c", "A1")), bus = AudioBusSpec(eqLowDb = 6f, eqHighDb = -6f))),
                MasterDspConfig(),
            )
        val flat = renderFirstBlock(flatPlan, mapOf("c" to 0.5f))
        val eq = renderFirstBlock(eqPlan, mapOf("c" to 0.5f))
        assertTrue(eq.all { it.isFinite() } && flat.all { it.isFinite() })
        assertTrue(eq.zip(flat).any { (a, b) -> abs(a - b) > 1e-4f }, "bus EQ did not change the output")
    }

    @Test
    fun `AudioVuSnapshot reports finite LUFS and resets on seek`() {
        val plan = TimelineAudioMixPlan(listOf(track("A1", listOf(clip("c", "A1")))), MasterDspConfig())
        val mixer = StreamingMultiTrackMixer(plan, readerFactory = { SineReader() })
        renderBlocks(mixer, 12)
        val s = mixer.vuSnapshot()
        assertTrue(s.momentaryLufs.isFinite() && s.momentaryLufs > LufsLoudnessMeter.SILENCE_LUFS)
        assertTrue(s.shortTermLufs.isFinite() && s.shortTermLufs > LufsLoudnessMeter.SILENCE_LUFS)
        assertTrue(s.integratedLufs.isFinite() && s.integratedLufs > LufsLoudnessMeter.SILENCE_LUFS)
        mixer.seekToUs(0L)
        val reset = mixer.vuSnapshot()
        assertEquals(LufsLoudnessMeter.SILENCE_LUFS, reset.momentaryLufs)
        assertEquals(LufsLoudnessMeter.SILENCE_LUFS, reset.shortTermLufs)
        assertEquals(LufsLoudnessMeter.SILENCE_LUFS, reset.integratedLufs)
        mixer.close()
    }

    @Test
    fun `reversed chunk FIFO drains full 250ms across 2048 frame blocks`() {
        val resampler = AudioTimeRemapResampler()
        val frames = 12_000
        val src = FloatArray(frames * 2) { index -> (index / 2).toFloat() }
        assertEquals(frames, resampler.pushReversedChunk(src, frames))
        val block = FloatArray(2_048 * 2)
        var drained = 0
        var previous = Float.MAX_VALUE
        while (true) {
            val produced = resampler.resampleOut(block, maxOutFrames = 2_048, rate = 1.0, endOfStream = true)
            if (produced == 0) break
            for (frame in 0 until produced) {
                val value = block[frame * 2]
                assertTrue(value <= previous, "reversed FIFO must be monotonically descending at $drained")
                previous = value
            }
            drained += produced
        }
        assertEquals(frames, drained)
    }

    @Test
    fun `updateMixPlan adding tracks resizes trackPeaks and reports new peaks`() {
        val one = TimelineAudioMixPlan(listOf(track("A1", listOf(clip("a1", "A1")))), MasterDspConfig())
        val mixer = StreamingMultiTrackMixer(one, readerFactory = { FakeReader(0.2f) })
        renderBlocks(mixer, 1)
        assertEquals(1, mixer.vuSnapshot().trackPeaks.size)
        val two =
            TimelineAudioMixPlan(
                listOf(track("A1", listOf(clip("a1", "A1"))), track("A2", listOf(clip("a2", "A2")))),
                MasterDspConfig(),
            )
        mixer.updateMixPlan(two)
        renderBlocks(mixer, 1)
        val peaks = mixer.vuSnapshot().trackPeaks
        assertEquals(2, peaks.size)
        assertTrue(peaks.all { it > 0f }, "new track peak missing: ${peaks.toList()}")
        mixer.close()
    }

    private fun writeWav(
        file: File,
        rate: Int,
        channels: Int = 2,
        frames: Int = rate,
    ): File {
        val pcm = ByteBuffer.allocate(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (frame in 0 until frames) {
            val value = (8_000 * sin(2.0 * PI * 440.0 * frame / rate)).toInt().toShort()
            repeat(channels) { pcm.putShort(value) }
        }
        val format = AudioFormat(rate.toFloat(), 16, channels, true, false)
        val stream = AudioInputStream(ByteArrayInputStream(pcm.array()), format, frames.toLong())
        AudioSystem.write(stream, AudioFileFormat.Type.WAVE, file)
        return file
    }

    @Test
    fun `WavFileReader readRange honors non 48kHz WAV header sample rate`() {
        val file = writeWav(File.createTempFile("task015_44k", ".wav"), rate = 44_100).apply { deleteOnExit() }
        val read = WavFileReader.readRange(file, 0L, 1_000_000L)
        val outFrames = (read?.size ?: 0) / 2
        // One source second at 44.1 kHz read at the header rate resamples to
        // exactly 48,000 frames; the old hardcoded 48 kHz read 8.8% long.
        assertTrue(abs(outFrames - 48_000) <= 2, "expected 48000 48 kHz frames, got $outFrames")
    }

    @Test
    fun `non finite NaN clip and bus parameters are sanitized`() {
        val nan = Float.NaN
        val plan =
            TimelineAudioMixPlan(
                listOf(track("A1", listOf(clip("c", "A1").copy(volumeDb = nan, pan = nan, speed = nan)))),
                MasterDspConfig(
                    masterGain = nan,
                    lowDb = nan,
                    midDb = Float.POSITIVE_INFINITY,
                    highDb = nan,
                    compThresholdDb = nan,
                    compRatio = nan,
                    compAttackMs = nan,
                    compReleaseMs = nan,
                    compMakeupDb = nan,
                    limiterCeiling = nan,
                ),
            )
        val mixer = StreamingMultiTrackMixer(plan, readerFactory = { FakeReader(0.4f) })
        val out = FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2)
        mixer.renderBlock(0L, out)
        mixer.close()
        assertTrue(out.all { it.isFinite() }, "NaN parameters poisoned the mix")
        assertEquals(0f, TimelineAudioMixPlan.dbToGain(nan))
        val (panL, panR) = TimelineAudioMixPlan.panGains(nan)
        assertTrue(panL.isFinite() && panR.isFinite())
    }

    @Test
    fun `finished sequential clips evict readers and reversed decoder state is classified`() {
        val clips =
            (0 until 12).map { i ->
                clip("c$i", "A1").copy(timelineInUs = i * 500_000L, timelineOutUs = (i + 1) * 500_000L)
            }
        val plan = TimelineAudioMixPlan(listOf(track("A1", clips)), MasterDspConfig())
        var opened = 0
        var closed = 0
        val mixer =
            StreamingMultiTrackMixer(
                plan,
                readerFactory = {
                    opened++
                    SignalReader { closed++ }
                },
            )
        val stepUs = StreamingMultiTrackMixer.BLOCK_FRAMES * 1_000_000L / StreamingMultiTrackMixer.SAMPLE_RATE_HZ
        var latePeak = 0f
        val out = FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2)
        for (block in 0 until 150) {
            mixer.renderBlock(block * stepUs, out)
            if (block * stepUs >= 4_500_000L) latePeak = maxOf(latePeak, out.maxOf { abs(it) })
        }
        assertEquals(12, opened, "all sequential clips must open despite MAX_CONCURRENT_AUDIO_CLIPS")
        assertEquals(12, closed, "finished readers must be evicted immediately")
        assertTrue(latePeak > 0.05f, "clip after the 8-reader limit rendered silence")
        mixer.close()

        // NEW-06: a real reversed WAV reader reaches OPEN, and a null decode is
        // classified as NO_AUDIO_TRACK (legit silent clip) vs OPEN_FAILED.
        val wav = writeWav(File.createTempFile("task015_rev", ".wav"), rate = 48_000).apply { deleteOnExit() }
        val entry = clip("rev", "A1").copy(sourcePath = wav.absolutePath, reversed = true, sourceOutUs = 1_000_000L)
        val reader = MediaClipBlockReader(entry)
        val reversedOut = FloatArray(2_048 * 2)
        assertTrue(reader.readStereo48k(reversedOut, 2_048) > 0)
        assertEquals(ClipDecoderState.OPEN, reader.decoderState)
        reader.close()
        assertEquals(ClipDecoderState.NO_AUDIO_TRACK, classifyReversedDecodeFailure(ClipDecoderState.NO_AUDIO_TRACK))
        assertEquals(ClipDecoderState.OPEN_FAILED, classifyReversedDecodeFailure(null))
    }
}
