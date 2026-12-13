package com.kinetix3d.studio

import com.kinetix3d.media.AudioDuckingRole
import com.kinetix3d.media.ClipAudioDuckingConfig
import com.kinetix3d.media.FadeCurveType
import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.AudioClipPayload
import com.kinetix3d.model.BlendMode
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.CutTransition
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.model.VideoClipPayload
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pure-JVM coverage for [ExportProjectPlanBuilder]: multi-clip + transition
 * planning, canonical audio mix plan, mute/solo visibility, ducking
 * propagation, reverse/freeze/blend/node-graph preservation, canonical V<n>
 * Z-order on the [V2, V1, A1] UI list, and the null-project fallback.
 */
class ExportProjectPlanBuilderTest {
    private val compSettings = CompSettings(width = 1920, height = 1080, fps = 30.0)

    private fun asset(
        id: String,
        uri: String = "/sdcard/DCIM/$id.mp4",
        kind: AssetKind = AssetKind.VIDEO,
        proxyUri: String? = null,
    ) = MediaAssetDescriptor(
        assetId = id,
        uri = uri,
        mimeType = if (kind == AssetKind.AUDIO) "audio/mpeg" else "video/mp4",
        sizeBytes = 1024L,
        kind = kind,
        durationUs = 10_000_000L,
        proxyUri = proxyUri,
    )

    private fun clip(
        id: String,
        trackId: String,
        timelineInUs: Long = 0L,
        timelineOutUs: Long = 1_000_000L,
        sourceInUs: Long = 0L,
        sourceOutUs: Long = 1_000_000L,
        assetId: String = "a-$id",
        reversed: Boolean = false,
        blendMode: BlendMode = BlendMode.NORMAL,
        nodeGraph: NodeGraph = NodeGraph(),
        payload: com.kinetix3d.model.ClipPayload = VideoClipPayload,
    ) = ClipNode(
        clipId = id,
        trackId = trackId,
        timelineInUs = timelineInUs,
        timelineOutUs = timelineOutUs,
        sourceInUs = sourceInUs,
        sourceOutUs = sourceOutUs,
        assetId = assetId,
        payload = payload,
        reversed = reversed,
        blendMode = blendMode,
        nodeGraph = nodeGraph,
    )

    private fun track(
        id: String,
        type: TrackType,
        muted: Boolean = false,
        solo: Boolean = false,
    ) = TrackNode(trackId = id, type = type, isMuted = muted, isSolo = solo)

    private fun project(
        clips: List<ClipNode>,
        tracks: List<TrackNode>,
        assets: List<MediaAssetDescriptor>,
        transitions: List<CutTransition> = emptyList(),
    ) = ProjectState(
        projectId = "p1",
        settings = compSettings,
        compositions =
            persistentMapOf(
                "c1" to
                    CompositionGraph(
                        compositionId = "c1",
                        name = "Comp",
                        settings = compSettings,
                        clips = clips.associateBy { it.clipId }.toPersistentMap(),
                        tracks = tracks.toPersistentList(),
                        transitions = transitions.toPersistentList(),
                    ),
            ),
        activeCompId = "c1",
        mediaPool = assets.associateBy { it.assetId }.toPersistentMap(),
    )

    @Test
    fun `multi clip V1 plan carries cut transition`() {
        val project =
            project(
                clips = listOf(clip("a", "V1", 0L, 2_000_000L), clip("b", "V1", 2_000_000L, 4_000_000L)),
                tracks = listOf(track("V1", TrackType.VIDEO)),
                assets = listOf(asset("a-a"), asset("a-b")),
                transitions =
                    listOf(
                        CutTransition(
                            transitionId = "t1",
                            outgoingClipId = "a",
                            incomingClipId = "b",
                            durationUs = 500_000L,
                        ),
                    ),
            )
        val built = ExportProjectPlanBuilder.build(project, "/fallback.mp4", 0L, 4_000_000L, includeAudio = true)
        val plan = assertNotNull(built.multiClipPlan)
        assertEquals(listOf("a", "b"), plan.videoSegments.map { it.clipId })
        assertEquals(1, plan.transitions.size)
        assertEquals("t1", plan.transitions.single().transitionId)
    }

    @Test
    fun `simultaneous V1 and A1 audio appear in mix plan`() {
        val project =
            project(
                clips =
                    listOf(
                        clip("v", "V1"),
                        clip("a", "A1", payload = AudioClipPayload, assetId = "a-a"),
                    ),
                tracks = listOf(track("V1", TrackType.VIDEO), track("A1", TrackType.AUDIO)),
                assets = listOf(asset("a-v"), asset("a-a", kind = AssetKind.AUDIO)),
            )
        val built = ExportProjectPlanBuilder.build(project, "/fallback.mp4", 0L, 1_000_000L, includeAudio = true)
        val mix = assertNotNull(built.mixPlan)
        val clipIds = mix.tracks.flatMap { t -> t.clips.map { "${t.trackId}:${it.clipId}" } }
        assertTrue("V1:v" in clipIds, "V1 embedded audio missing: $clipIds")
        assertTrue("A1:a" in clipIds, "A1 audio missing: $clipIds")
    }

    @Test
    fun `muted track is excluded from the video plan`() {
        val project =
            project(
                clips = listOf(clip("a", "V1")),
                tracks = listOf(track("V1", TrackType.VIDEO, muted = true)),
                assets = listOf(asset("a-a")),
            )
        val built = ExportProjectPlanBuilder.build(project, "/fallback.mp4", 0L, 1_000_000L, includeAudio = true)
        assertTrue(assertNotNull(built.multiClipPlan).videoSegments.isEmpty())
    }

    @Test
    fun `muted track never un-mutes via fallback source path`() {
        val project =
            project(
                clips = listOf(clip("a", "V1")),
                tracks = listOf(track("V1", TrackType.VIDEO, muted = true)),
                assets = listOf(asset("a-a")),
            )
        val built = ExportProjectPlanBuilder.build(project, "/fallback.mp4", 0L, 1_000_000L, includeAudio = true)
        assertTrue(built.audioClips.isEmpty(), "fallbackSourcePath must not un-mute: ${built.audioClips}")
    }

    @Test
    fun `solo track excludes non solo video tracks`() {
        val project =
            project(
                clips = listOf(clip("v1", "V1"), clip("v2", "V2")),
                tracks = listOf(track("V1", TrackType.VIDEO, solo = true), track("V2", TrackType.VIDEO)),
                assets = listOf(asset("a-v1"), asset("a-v2")),
            )
        val built = ExportProjectPlanBuilder.build(project, "/fallback.mp4", 0L, 1_000_000L, includeAudio = true)
        assertEquals(listOf("v1"), assertNotNull(built.multiClipPlan).videoSegments.map { it.clipId })
    }

    @Test
    fun `ducking by clip id propagates into mix plan`() {
        val project =
            project(
                clips = listOf(clip("v", "V1")),
                tracks = listOf(track("V1", TrackType.VIDEO)),
                assets = listOf(asset("a-v")),
            )
        val ducking =
            mapOf(
                "v" to
                    ClipAudioDuckingConfig(
                        fadeCurve = FadeCurveType.LINEAR,
                        duckingRole = AudioDuckingRole.DUCKED,
                        duckGainDb = -14f,
                    ),
            )
        val built = ExportProjectPlanBuilder.build(project, "/fallback.mp4", 0L, 1_000_000L, true, ducking)
        val entry = assertNotNull(built.mixPlan).tracks.flatMap { it.clips }.first { it.clipId == "v" }
        assertEquals(FadeCurveType.LINEAR, entry.fadeCurve)
        assertEquals(AudioDuckingRole.DUCKED, entry.duckingRole)
        assertEquals(-14f, entry.duckGainDb)
    }

    @Test
    fun `reversed flag flows into video segments`() {
        val project =
            project(
                clips = listOf(clip("r", "V1", reversed = true)),
                tracks = listOf(track("V1", TrackType.VIDEO)),
                assets = listOf(asset("a-r")),
            )
        val built = ExportProjectPlanBuilder.build(project, "/fallback.mp4", 0L, 1_000_000L, includeAudio = true)
        assertTrue(assertNotNull(built.multiClipPlan).videoSegments.single().reversed)
    }

    @Test
    fun `freeze frame flag flows into plan and is excluded from mix plan`() {
        val project =
            project(
                clips = listOf(clip("f", "V1", sourceInUs = 500_000L, sourceOutUs = 500_000L)),
                tracks = listOf(track("V1", TrackType.VIDEO)),
                assets = listOf(asset("a-f")),
            )
        val built = ExportProjectPlanBuilder.build(project, "/fallback.mp4", 0L, 1_000_000L, includeAudio = true)
        val seg = assertNotNull(built.multiClipPlan).videoSegments.single()
        assertTrue(seg.isFreezeFrame)
        assertEquals(500_000L, seg.clipSourceInUs)
        assertEquals(500_000L, seg.clipSourceOutUs)
        assertTrue(
            built.mixPlan == null || built.mixPlan.tracks.all { it.clips.isEmpty() },
            "freeze frame must not open an audio reader",
        )
    }

    @Test
    fun `blend mode is preserved on the export segment`() {
        val project =
            project(
                clips = listOf(clip("b", "V1", blendMode = BlendMode.SOFT_LIGHT)),
                tracks = listOf(track("V1", TrackType.VIDEO)),
                assets = listOf(asset("a-b")),
            )
        val built = ExportProjectPlanBuilder.build(project, "/fallback.mp4", 0L, 1_000_000L, includeAudio = true)
        assertEquals(BlendMode.SOFT_LIGHT, assertNotNull(built.multiClipPlan).videoSegments.single().blendMode)
    }

    @Test
    fun `node graph is preserved on the export segment`() {
        val graph =
            NodeGraph(
                nodes =
                    persistentMapOf(
                        "fx" to
                            com.kinetix3d.model.GraphNode(
                                nodeId = "fx",
                                schemaId = "kinetix.blur",
                                modeId = "directional_motion",
                            ),
                    ),
                outputNodeId = "fx",
            )
        val project =
            project(
                clips = listOf(clip("n", "V1", nodeGraph = graph)),
                tracks = listOf(track("V1", TrackType.VIDEO)),
                assets = listOf(asset("a-n")),
            )
        val built = ExportProjectPlanBuilder.build(project, "/fallback.mp4", 0L, 1_000_000L, includeAudio = true)
        assertEquals(graph, assertNotNull(built.multiClipPlan).videoSegments.single().nodeGraph)
    }

    @Test
    fun `canonical V n z order on V2 V1 A1 track list`() {
        // UI list order is top-to-bottom [V2, V1, A1]; Z-order must be V1 then V2.
        val project =
            project(
                clips = listOf(clip("top", "V2"), clip("bottom", "V1")),
                tracks =
                    listOf(
                        track("V2", TrackType.VIDEO),
                        track("V1", TrackType.VIDEO),
                        track("A1", TrackType.AUDIO),
                    ),
                assets = listOf(asset("a-top"), asset("a-bottom")),
            )
        val built = ExportProjectPlanBuilder.build(project, "/fallback.mp4", 0L, 1_000_000L, includeAudio = true)
        val plan = assertNotNull(built.multiClipPlan)
        val segments = plan.videoSegments
        val v1 = segments.first { it.clipId == "bottom" }
        val v2 = segments.first { it.clipId == "top" }
        assertEquals(1, v1.trackOrder)
        assertEquals(2, v2.trackOrder)
        val ordered =
            com.kinetix3d.render.export.MultiClipExportTimeline
                .activeSegmentsAt(plan, 500_000L)
                .map { it.clipId }
        assertEquals(listOf("bottom", "top"), ordered)
    }

    @Test
    fun `null project falls back to a single source audio clip`() {
        val built = ExportProjectPlanBuilder.build(null, "/fallback.mp4", 100_000L, 2_000_000L, includeAudio = true)
        assertNull(built.multiClipPlan)
        assertNull(built.mixPlan)
        val audio = built.audioClips.single()
        assertEquals("/fallback.mp4", audio.sourcePath)
        assertEquals(100_000L, audio.timelineInUs)
        assertEquals(2_100_000L, audio.timelineOutUs)
    }

    @Test
    fun `include audio false yields no mix plan and no audio clips`() {
        val project =
            project(
                clips = listOf(clip("v", "V1")),
                tracks = listOf(track("V1", TrackType.VIDEO)),
                assets = listOf(asset("a-v")),
            )
        val built = ExportProjectPlanBuilder.build(project, "/fallback.mp4", 0L, 1_000_000L, includeAudio = false)
        assertNull(built.mixPlan)
        assertTrue(built.audioClips.isEmpty())
        assertNotNull(built.multiClipPlan)
    }

    @Test
    fun `original asset uri is used and never the proxy uri`() {
        val project =
            project(
                clips = listOf(clip("p", "V1")),
                tracks = listOf(track("V1", TrackType.VIDEO)),
                assets = listOf(asset("a-p", uri = "/sdcard/DCIM/original.mp4", proxyUri = "/cache/proxy.mp4")),
            )
        val built = ExportProjectPlanBuilder.build(project, "/fallback.mp4", 0L, 1_000_000L, includeAudio = true)
        val seg = assertNotNull(built.multiClipPlan).videoSegments.single()
        assertEquals("/sdcard/DCIM/original.mp4", seg.sourcePath)
        assertTrue(!seg.sourcePath.contains("proxy"))
    }
}
