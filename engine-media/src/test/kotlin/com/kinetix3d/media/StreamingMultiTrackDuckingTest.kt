package com.kinetix3d.media

import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.AudioBusSpec
import com.kinetix3d.model.AudioClipPayload
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StreamingMultiTrackDuckingTest {
    /** Fake 48 kHz stereo reader: constant level. */
    private class LevelReader(
        private val level: Float,
    ) : ClipBlockReader {
        override fun seekSourceUs(sourceUs: Long) = Unit

        override fun readStereo48k(
            out: FloatArray,
            maxFrames: Int,
        ): Int {
            for (i in 0 until maxFrames * 2) out[i] = level
            return maxFrames
        }

        override fun close() = Unit
    }

    /** Fake reader whose per-read level follows [levels] (0f after the list ends). */
    private class ScheduleReader(
        private val levels: List<Float>,
    ) : ClipBlockReader {
        private var reads = 0

        override fun seekSourceUs(sourceUs: Long) = Unit

        override fun readStereo48k(
            out: FloatArray,
            maxFrames: Int,
        ): Int {
            val level = levels.getOrElse(reads) { 0f }
            reads++
            for (i in 0 until maxFrames * 2) out[i] = level
            return maxFrames
        }

        override fun close() = Unit
    }

    private val stepUs =
        StreamingMultiTrackMixer.BLOCK_FRAMES * 1_000_000L / StreamingMultiTrackMixer.SAMPLE_RATE_HZ

    private fun clip(
        id: String,
        role: AudioDuckingRole,
        levelDb: Float = 0f,
        duckGainDb: Float = -36f,
        fadeInUs: Long = 0L,
        fadeCurve: FadeCurveType = FadeCurveType.RAISED_COSINE,
    ) = ClipMixEntry(
        clipId = id,
        trackId = "track-$id",
        sourcePath = "/tmp/$id.wav",
        timelineInUs = 0L,
        timelineOutUs = 10_000_000L,
        sourceInUs = 0L,
        sourceOutUs = 10_000_000L,
        volumeDb = levelDb,
        fadeInUs = fadeInUs,
        fadeCurve = fadeCurve,
        duckingRole = role,
        duckGainDb = duckGainDb,
    )

    private fun track(
        id: String,
        clips: List<ClipMixEntry>,
        bus: AudioBusSpec = AudioBusSpec(),
    ) = TrackMixEntry(id, id, bus, clips)

    private fun plan(tracks: List<TrackMixEntry>) = TimelineAudioMixPlan(tracks, MasterDspConfig())

    private fun renderBlocks(
        plan: TimelineAudioMixPlan,
        blocks: Int = 1,
        readerFactory: (ClipMixEntry) -> ClipBlockReader,
    ): List<FloatArray> {
        val mixer = StreamingMultiTrackMixer(plan, readerFactory = readerFactory)
        val out = ArrayList<FloatArray>(blocks)
        for (i in 0 until blocks) {
            val block = FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2)
            mixer.renderBlock(i * stepUs, block)
            out.add(block)
        }
        mixer.close()
        return out
    }

    private fun renderBlocks(
        plan: TimelineAudioMixPlan,
        levels: Map<String, Float>,
        blocks: Int = 1,
    ): List<FloatArray> = renderBlocks(plan, blocks) { entry -> LevelReader(levels[entry.clipId] ?: 0f) }

    private fun renderFrames(
        plan: TimelineAudioMixPlan,
        levels: Map<String, Float>,
        blocks: Int,
    ): FloatArray {
        val rendered = renderBlocks(plan, levels, blocks)
        val joined = FloatArray(rendered.sumOf { it.size })
        var offset = 0
        for (block in rendered) {
            System.arraycopy(block, 0, joined, offset, block.size)
            offset += block.size
        }
        return joined
    }

    private fun sampleAt(
        frames: FloatArray,
        frame: Int,
    ): Float = frames[frame * 2]

    @Test
    fun `trigger and ducked clips attenuate the ducked bus`() {
        val plan =
            plan(
                listOf(
                    track("T", listOf(clip("t", AudioDuckingRole.TRIGGER))),
                    track("D", listOf(clip("d", AudioDuckingRole.DUCKED, duckGainDb = -36f))),
                ),
            )
        // Same plan with a silent trigger: no ducking, identical ducked source.
        val ducked = renderBlocks(plan, mapOf("t" to 0.08f, "d" to 0.5f))[0]
        val unducked = renderBlocks(plan, mapOf("t" to 0f, "d" to 0.5f))[0]
        val tail = StreamingMultiTrackMixer.BLOCK_FRAMES - 1
        assertTrue(
            ducked[tail * 2] < unducked[tail * 2] * 0.5f,
            "ducked=${ducked[tail * 2]} unducked=${unducked[tail * 2]}",
        )
        assertTrue(ducked.all { it.isFinite() })
    }

    @Test
    fun `ducked bus releases when trigger goes silent`() {
        val plan =
            plan(
                listOf(
                    track("T", listOf(clip("t", AudioDuckingRole.TRIGGER))),
                    track("D", listOf(clip("d", AudioDuckingRole.DUCKED, duckGainDb = -36f))),
                ),
            )
        val rendered =
            renderBlocks(plan, 2) { entry ->
                if (entry.clipId == "t") ScheduleReader(listOf(0.08f, 0f)) else LevelReader(0.5f)
            }
        val triggerOnly =
            renderBlocks(plan.copy(tracks = plan.tracks.take(1)), 2) { entry ->
                if (entry.clipId == "t") ScheduleReader(listOf(0.08f, 0f)) else LevelReader(0f)
            }
        val tail = StreamingMultiTrackMixer.BLOCK_FRAMES - 1
        val ducked0 = rendered[0][tail * 2] - triggerOnly[0][tail * 2]
        val ducked1 = rendered[1][tail * 2] - triggerOnly[1][tail * 2]
        assertTrue(ducked1 > ducked0 * 2f, "release should recover gain: ducked0=$ducked0 ducked1=$ducked1")
        assertTrue(ducked1 < 0.5f * 0.25f, "still ducked after one block: $ducked1")
    }

    @Test
    fun `none role track is unaffected by ducking`() {
        val tracks =
            listOf(
                track("T", listOf(clip("t", AudioDuckingRole.TRIGGER))),
                track("D", listOf(clip("d", AudioDuckingRole.DUCKED, duckGainDb = -36f))),
                track("N", listOf(clip("n", AudioDuckingRole.NONE))),
            )
        val duckingPlan = plan(tracks)
        val plainPlan =
            plan(
                tracks.map { t ->
                    t.copy(clips = t.clips.map { c -> c.copy(duckingRole = AudioDuckingRole.NONE) })
                },
            )
        val levels = mapOf("t" to 0.08f, "d" to 0f, "n" to 0.3f)
        val duckedMix = renderBlocks(duckingPlan, levels)[0]
        val plainMix = renderBlocks(plainPlan, levels)[0]
        for (i in duckedMix.indices) {
            assertEquals(plainMix[i], duckedMix[i], 1e-6f, "sample $i")
        }
    }

    @Test
    fun `linear and raised cosine agree at fade midpoint`() {
        val plan = plan(listOf(track("A", listOf(clip("a", AudioDuckingRole.NONE, fadeInUs = 1_000_000L)))))
        val linear =
            renderFrames(
                plan.copy(
                    tracks =
                        plan.tracks.map { t ->
                            t.copy(clips = t.clips.map { it.copy(fadeCurve = FadeCurveType.LINEAR) })
                        },
                ),
                mapOf("a" to 0.5f),
                48,
            )
        val raised = renderFrames(plan, mapOf("a" to 0.5f), 48)
        val steady = sampleAt(raised, 96_000)
        assertEquals(0.5f, sampleAt(linear, 24_000) / steady, 0.01f)
        assertEquals(0.5f, sampleAt(raised, 24_000) / steady, 0.01f)
    }

    @Test
    fun `linear and raised cosine differ at fade quarter point`() {
        val plan = plan(listOf(track("A", listOf(clip("a", AudioDuckingRole.NONE, fadeInUs = 1_000_000L)))))
        val linear =
            renderFrames(
                plan.copy(
                    tracks =
                        plan.tracks.map { t ->
                            t.copy(clips = t.clips.map { it.copy(fadeCurve = FadeCurveType.LINEAR) })
                        },
                ),
                mapOf("a" to 0.5f),
                48,
            )
        val raised = renderFrames(plan, mapOf("a" to 0.5f), 48)
        val steady = sampleAt(raised, 96_000)
        val linearQuarter = sampleAt(linear, 12_000) / steady
        val raisedQuarter = sampleAt(raised, 12_000) / steady
        assertEquals(0.25f, linearQuarter, 0.02f)
        assertEquals(0.1464f, raisedQuarter, 0.02f)
        assertTrue(linearQuarter > raisedQuarter + 0.05f)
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
        sourceInUs: Long,
        sourceOutUs: Long,
    ) = ClipNode(
        clipId = id,
        trackId = trackId,
        timelineInUs = 0L,
        timelineOutUs = 5_000_000L,
        sourceInUs = sourceInUs,
        sourceOutUs = sourceOutUs,
        assetId = assetId,
        payload = AudioClipPayload,
    )

    @Test
    fun `fromProjectState skips freeze frame clips`() {
        val state =
            projectState(
                tracks = listOf(TrackNode("A1", TrackType.AUDIO)),
                clips = listOf(nodeClip("freeze", "A1", "asset1", 1_000_000L, 1_000_000L)),
            )
        val plan = TimelineAudioMixPlan.fromProjectState(state)
        assertTrue(
            plan.tracks
                .first()
                .clips
                .isEmpty(),
            "freeze-frame clip must not open an audio reader",
        )
    }

    @Test
    fun `fromProjectState applies ducking config by clip id`() {
        val state =
            projectState(
                tracks = listOf(TrackNode("A1", TrackType.AUDIO)),
                clips = listOf(nodeClip("a1", "A1", "asset1", 0L, 5_000_000L)),
            )
        val plan =
            TimelineAudioMixPlan.fromProjectState(
                state,
                mapOf(
                    "a1" to
                        ClipAudioDuckingConfig(
                            fadeCurve = FadeCurveType.LINEAR,
                            duckingRole = AudioDuckingRole.TRIGGER,
                            duckGainDb = -20f,
                        ),
                ),
            )
        val entry =
            plan.tracks
                .first()
                .clips
                .single()
        assertEquals(FadeCurveType.LINEAR, entry.fadeCurve)
        assertEquals(AudioDuckingRole.TRIGGER, entry.duckingRole)
        assertEquals(-20f, entry.duckGainDb, 1e-6f)
        // Defaulted lookup for an unconfigured clip.
        val plain =
            TimelineAudioMixPlan
                .fromProjectState(state)
                .tracks
                .first()
                .clips
                .single()
        assertEquals(FadeCurveType.RAISED_COSINE, plain.fadeCurve)
        assertEquals(AudioDuckingRole.NONE, plain.duckingRole)
        assertEquals(-12f, plain.duckGainDb, 1e-6f)
    }

    @Test
    fun `ducking store save load round trip`() {
        val dir = Files.createTempDirectory("duck-store").toFile()
        val projectId = "project-1"
        val saved =
            mapOf(
                "clip-a" to ClipAudioDuckingConfig(FadeCurveType.LINEAR, AudioDuckingRole.TRIGGER, -6f),
                "clip-\"quoted\"/b" to
                    ClipAudioDuckingConfig(FadeCurveType.RAISED_COSINE, AudioDuckingRole.DUCKED, -18.5f),
            )
        ClipAudioDuckingStore.save(dir, projectId, saved)
        assertEquals(saved, ClipAudioDuckingStore.load(dir, projectId))
        assertEquals("$projectId.audioduck.json", ClipAudioDuckingStore.fileFor(dir, projectId).name)
        // Missing projects load as empty, never throw.
        assertTrue(ClipAudioDuckingStore.load(dir, "absent").isEmpty())
    }

    @Test
    fun `ducking store clamps duck gain db`() {
        val encoded =
            ClipAudioDuckingStore.encode(
                mapOf(
                    "too-low" to ClipAudioDuckingConfig(duckGainDb = -80f),
                    "too-high" to ClipAudioDuckingConfig(duckGainDb = 12f),
                    "nan" to ClipAudioDuckingConfig(duckGainDb = Float.NaN),
                ),
            )
        val decoded = ClipAudioDuckingStore.decode(encoded)
        assertEquals(-36f, decoded.getValue("too-low").duckGainDb, 1e-6f)
        assertEquals(0f, decoded.getValue("too-high").duckGainDb, 1e-6f)
        assertEquals(-12f, decoded.getValue("nan").duckGainDb, 1e-6f)
        // Hand-written out-of-range JSON is clamped on decode too.
        val fromJson =
            ClipAudioDuckingStore.decode(
                """{"c":{"fadeCurve":"LINEAR","duckingRole":"DUCKED","duckGainDb":-50}}""",
            )
        assertEquals(-36f, fromJson.getValue("c").duckGainDb, 1e-6f)
    }

    @Test
    fun `ducking store corrupt json returns empty map`() {
        assertTrue(ClipAudioDuckingStore.decode("").isEmpty())
        assertTrue(ClipAudioDuckingStore.decode("{not json").isEmpty())
        assertTrue(ClipAudioDuckingStore.decode("[1,2,3]").isEmpty())
        assertTrue(ClipAudioDuckingStore.decode("""{"a":{"duckGainDb":}}""").isEmpty())
        // Unknown keys/fields are ignored, known fields still parse.
        val partial =
            ClipAudioDuckingStore.decode(
                """{"a":{"fadeCurve":"LINEAR","bogus":123,"duckingRole":"TRIGGER"},"b":{"other":{"x":[1,2]}}}""",
            )
        assertEquals(FadeCurveType.LINEAR, partial.getValue("a").fadeCurve)
        assertEquals(AudioDuckingRole.TRIGGER, partial.getValue("a").duckingRole)
        assertEquals(AudioDuckingRole.NONE, partial.getValue("b").duckingRole)
    }

    @Test
    fun `streaming timeline assembler stays bounded and emits full range`() {
        val blocks = ArrayList<FloatArray>()
        val assembler = StreamingTimelineAssembler(48_000, 2048) { blocks.add(it) }
        assembler.beginSegment(0L, 48_000L)
        assembler.acceptSegmentBlock(FloatArray(2048 * 2) { 0.25f })
        assembler.endSegment()
        assembler.finish(48_000L)
        assertEquals(48_000L, assembler.emittedTimelineFrames)
        assertEquals(48_000 * 2, blocks.sumOf { it.size })
        assertTrue(assembler.peakHeapBytes < 100_000, "bounded heap=${assembler.peakHeapBytes}")
    }

    @Test
    fun `offline mixer default constructor has null context`() {
        val mixer = OfflineAudioMixer()
        assertEquals(OFFLINE_BLOCK_FRAMES, OfflineAudioMixer.BLOCK_FRAMES)
        val output = mixer.applyNative(FloatArray(480 * 2) { 0.1f }, OfflineAudioMixer.NativeDspState())
        assertEquals(480 * 2, output.size)
        assertTrue(output.all { it.isFinite() })
        // Explicit null context stays source-compatible with pure-JVM callers.
        OfflineAudioMixer(context = null).applyNative(FloatArray(2), null)
    }

    @Test
    fun `ducking store save is atomic and leaves no temp file`() {
        val dir = Files.createTempDirectory("duck-atomic").toFile()
        val projectId = "proj-atomic"
        ClipAudioDuckingStore.save(
            dir,
            projectId,
            mapOf(
                "c1" to
                    ClipAudioDuckingConfig(
                        fadeCurve = FadeCurveType.LINEAR,
                        duckingRole = AudioDuckingRole.DUCKED,
                        duckGainDb = -9f,
                    ),
            ),
        )
        val target = ClipAudioDuckingStore.fileFor(dir, projectId)
        assertTrue(target.isFile)
        assertFalse(File(dir, "$projectId.audioduck.json.tmp").exists(), "tmp file must be published away")
        assertEquals(1, ClipAudioDuckingStore.load(dir, projectId).size)
    }
}
