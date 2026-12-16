package com.kinetix3d.ui

import com.kinetix3d.media.AudioDuckingRole
import com.kinetix3d.media.ClipAudioDuckingConfig
import com.kinetix3d.media.FadeCurveType
import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.CutTransition
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.MIN_CLIP_DURATION_US
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.ui.state.NodeGraphCoordinator
import com.kinetix3d.ui.state.PlaybackCoordinator
import com.kinetix3d.ui.state.TimelineEditCoordinator
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * TASK-022 WS-B hardening contracts: NLE track partitioning, legacy-order
 * normalization, cross-track drag geometry, coordinator no-op/guard behavior and
 * node-graph channel preservation.
 */
class Task022HardeningTest {
    private fun videoAsset(
        id: String,
        durationUs: Long = 2_000_000L,
    ) = MediaAssetDescriptor(
        assetId = id,
        uri = "/tmp/$id.mp4",
        mimeType = "video/mp4",
        sizeBytes = 1024,
        kind = AssetKind.VIDEO,
        durationUs = durationUs,
    )

    private fun audioAsset(
        id: String,
        durationUs: Long = 2_000_000L,
    ) = MediaAssetDescriptor(
        assetId = id,
        uri = "/tmp/$id.wav",
        mimeType = "audio/wav",
        sizeBytes = 1024,
        kind = AssetKind.AUDIO,
        durationUs = durationUs,
    )

    private fun stateWithTracks(
        base: ProjectState = emptyProjectState(),
        tracks: List<TrackNode>,
    ): ProjectState {
        val comp = base.activeComposition()
        return base.copy(
            compositions = base.compositions.putting(comp.compositionId, comp.copy(tracks = tracks.toPersistentList())),
        )
    }

    private fun TimelineEditCoordinator.trackIds() = demoState.activeComposition().tracks.map { it.trackId }

    // ---------------- TRK-01 / TRK-02: partition order ----------------

    @Test
    fun orderTracksForTimelinePutsVideoAboveAudioAndKeepsRelativeOrder() {
        val tracks =
            listOf(
                TrackNode("V1", TrackType.VIDEO),
                TrackNode("A1", TrackType.AUDIO),
                TrackNode("V3", TrackType.VIDEO),
                TrackNode("A2", TrackType.AUDIO),
                TrackNode("V2", TrackType.VIDEO),
            )
        assertEquals(listOf("V1", "V3", "V2", "A1", "A2"), orderTracksForTimeline(tracks).map { it.trackId })
        val demo = demoProjectState().activeComposition().tracks
        assertEquals(demo.map { it.trackId }, orderTracksForTimeline(demo).map { it.trackId })
    }

    @Test
    fun toTimelineProjectUiNormalizesLegacyOutOfOrderProject() {
        val settings = CompSettings(width = 1920, height = 1080, fps = 30.0)
        val comp =
            CompositionGraph(
                compositionId = "main",
                name = "Legacy",
                settings = settings,
                clips = persistentMapOf("c-v1" to ClipNode("c-v1", "V1", 0L, 1_000_000L)),
                tracks =
                    persistentListOf(
                        TrackNode("V1", TrackType.VIDEO),
                        TrackNode("A1", TrackType.AUDIO),
                        TrackNode("V2", TrackType.VIDEO),
                    ),
            )
        assertEquals(listOf("V1", "V2", "A1"), comp.toTimelineProjectUi().tracks.map { it.trackId })
    }

    @Test
    fun resolveTrackAtYRejectsNonFiniteAndEmptyInput() {
        val project = demoProjectState().activeComposition().toTimelineProjectUi()
        assertEquals("V2", resolveTrackAtY(10f, project, rulerPx = 0f, trackPx = 44f)?.trackId)
        assertNull(resolveTrackAtY(Float.NaN, project, rulerPx = 0f, trackPx = 44f))
        assertNull(resolveTrackAtY(Float.POSITIVE_INFINITY, project, rulerPx = 0f, trackPx = 44f))
        assertNull(resolveTrackAtY(Float.NEGATIVE_INFINITY, project, rulerPx = 0f, trackPx = 44f))
        assertNull(resolveTrackAtY(10f, project, rulerPx = Float.NaN, trackPx = 44f))
        assertNull(resolveTrackAtY(10f, project, rulerPx = 0f, trackPx = Float.NaN))
        assertNull(resolveTrackAtY(10f, project, rulerPx = 0f, trackPx = 0f))
        val empty = project.copy(tracks = emptyList())
        assertNull(resolveTrackAtY(10f, empty, rulerPx = 0f, trackPx = 44f))
    }

    // ---------------- TRK-01 / MD-01: coordinator reorder ----------------

    @Test
    fun reorderTrackNormalizesLegacyPartitionOrder() {
        val legacy =
            stateWithTracks(
                tracks =
                    listOf(
                        TrackNode("V1", TrackType.VIDEO),
                        TrackNode("A1", TrackType.AUDIO),
                        TrackNode("V2", TrackType.VIDEO),
                    ),
            )
        val coordinator = TimelineEditCoordinator(legacy)
        assertTrue(coordinator.reorderTrack(0, 1))
        assertEquals(listOf("V2", "V1", "A1"), coordinator.trackIds())
        coordinator.undo()
        assertEquals(listOf("V1", "A1", "V2"), coordinator.trackIds())
    }

    @Test
    fun reorderTrackRejectsCrossPartitionWithoutUndoEntry() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        val before = coordinator.demoState
        assertFalse(coordinator.reorderTrack(0, 2))
        assertEquals(before, coordinator.demoState)
        assertEquals(0, coordinator.undoStackDepth)
    }

    // ---------------- MOD-01 ----------------

    @Test
    fun applyAudioDuckingEditNoOpDoesNotPushUndo() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        val config = ClipAudioDuckingConfig(FadeCurveType.LINEAR, AudioDuckingRole.NONE, -6f)
        assertTrue(coordinator.applyAudioDuckingEdit(mapOf("Winter Olympics" to config), "duck saved"))
        val depth = coordinator.undoStackDepth
        assertFalse(coordinator.applyAudioDuckingEdit(mapOf("Winter Olympics" to config), "duck saved"))
        assertEquals(depth, coordinator.undoStackDepth)
    }

    @Test
    fun applySettingsRejectsInvalidDimensionsAndFps() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        val before = coordinator.demoState
        coordinator.applySettings(0, 1080, 30.0)
        coordinator.applySettings(1920, -1, 30.0)
        coordinator.applySettings(1920, 1080, 0.0)
        coordinator.applySettings(1920, 1080, Double.NaN)
        coordinator.applySettings(1920, 1080, Double.POSITIVE_INFINITY)
        assertEquals(before, coordinator.demoState)
        assertEquals(0, coordinator.undoStackDepth)
        coordinator.applySettings(1280, 720, 24.0)
        assertEquals(1280, coordinator.demoState.settings.width)
        assertEquals(24.0, coordinator.demoState.settings.fps)
    }

    @Test
    fun insertFreezeFrameRetargetsIncomingTransitionWhenLeftHalfIsRemoved() {
        val microClip =
            ClipNode(
                clipId = "C1",
                trackId = "V1",
                timelineInUs = 0L,
                timelineOutUs = MIN_CLIP_DURATION_US,
            )
        val base = emptyProjectState()
        val comp = base.activeComposition()
        val project =
            base.copy(
                compositions =
                    base.compositions.putting(
                        comp.compositionId,
                        comp.copy(
                            clips = persistentMapOf("C1" to microClip),
                            tracks = persistentListOf(TrackNode("V1", TrackType.VIDEO)),
                            transitions = persistentListOf(CutTransition("tr-in", "OTHER", "C1", 50_000L)),
                        ),
                    ),
            )
        val coordinator = TimelineEditCoordinator(project)
        val freeze = coordinator.insertFreezeFrame("C1", playheadUs = 0L)
        assertNotNull(freeze)
        val transitions = coordinator.demoState.activeComposition().transitions
        assertEquals(1, transitions.size)
        assertEquals("OTHER", transitions.single().outgoingClipId)
        assertEquals(freeze.clipId, transitions.single().incomingClipId)
    }

    // ---------------- MOD-02 ----------------

    @Test
    fun deleteNodeRefusesIoBoundaryNodes() {
        val coordinator = NodeGraphCoordinator()
        val graph =
            NodeGraph(
                nodes =
                    persistentMapOf(
                        NodeSchemaIds.GROUP_INPUT to GraphNode(NodeSchemaIds.GROUP_INPUT, NodeSchemaIds.GROUP_INPUT),
                        "io-out" to GraphNode("io-out", NodeSchemaIds.GROUP_OUTPUT),
                        "blur" to GraphNode("blur", "kinetix.blur"),
                    ),
            )
        coordinator.deleteNode(graph, NodeSchemaIds.GROUP_INPUT)
        assertNull(coordinator.nodeStudioGraphState.value)
        coordinator.deleteNode(graph, "io-out")
        assertNull(coordinator.nodeStudioGraphState.value)
        coordinator.deleteNode(graph, "blur")
        val after = coordinator.nodeStudioGraphState.value
        assertNotNull(after)
        assertFalse(after.nodes.containsKey("blur"))
        assertTrue(after.nodes.containsKey(NodeSchemaIds.GROUP_INPUT))
        assertTrue(after.nodes.containsKey("io-out"))
    }

    @Test
    fun toggleKeyframeIgnoresNonFiniteValue() {
        val coordinator = NodeGraphCoordinator()
        val graph = NodeGraph(nodes = persistentMapOf("n1" to GraphNode("n1", "kinetix.blur")))
        coordinator.toggleKeyframe(graph, "n1", "radius", 0L, Float.NaN)
        assertNull(coordinator.nodeStudioGraphState.value)
        coordinator.toggleKeyframe(graph, "n1", "radius", 0L, Float.POSITIVE_INFINITY)
        assertNull(coordinator.nodeStudioGraphState.value)
    }

    @Test
    fun toggleKeyframePreservesExpressionAndYWhenLastKeyframeRemoved() {
        val coordinator = NodeGraphCoordinator()
        val existing =
            ParamChannel(
                value = 1f,
                curve = KeyframeCurve(listOf(Keyframe(0L, 1f))),
                expression = "sin(t)",
                valueY = 2f,
            )
        val graph =
            NodeGraph(
                nodes =
                    persistentMapOf(
                        "n1" to GraphNode("n1", "kinetix.blur", params = persistentMapOf("radius" to existing)),
                    ),
            )
        coordinator.toggleKeyframe(graph, "n1", "radius", 0L, 0.5f)
        val channel =
            coordinator.nodeStudioGraphState.value!!
                .nodes
                .getValue("n1")
                .params
                .getValue("radius")
        assertEquals(0.5f, channel.value)
        assertEquals(2f, channel.valueY)
        assertEquals("sin(t)", channel.expression)
        assertNull(channel.curve)
    }

    @Test
    fun updateChannelPreservingCurveFallsBackOnNonFiniteValues() {
        val coordinator = NodeGraphCoordinator()
        val existing = ParamChannel(value = 2f, valueY = 3f)
        val guarded = coordinator.updateChannelPreservingCurve(existing, Float.NaN, 0L, newValueY = Float.NaN)
        assertEquals(2f, guarded.value)
        assertEquals(3f, guarded.valueY)
        val fromNull = coordinator.updateChannelPreservingCurve(null, Float.NaN, 0L)
        assertEquals(0f, fromNull.value)
        val finite = coordinator.updateChannelPreservingCurve(existing, 4f, 0L, newValueY = 5f)
        assertEquals(4f, finite.value)
        assertEquals(5f, finite.valueY)
    }

    // ---------------- AUD-01 ----------------

    @Test
    fun onPlayheadChangeClampsToTimelineBounds() {
        val coordinator = PlaybackCoordinator(durationUs = 1_000_000L)
        coordinator.onPlayheadChange(5_000_000L)
        assertEquals(1_000_000L, coordinator.playheadUsState.longValue)
        coordinator.onPlayheadChange(-42L)
        assertEquals(0L, coordinator.playheadUsState.longValue)
        coordinator.onPlayheadChange(250_000L)
        assertEquals(250_000L, coordinator.playheadUsState.longValue)
    }

    // ---------------- TRK-01/TRK-02: insertion spill + demo track creation ----------------

    @Test
    fun videoInsertSpillsToNearestFreeTrackAboveV1() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        // V1 is occupied at 8.5s while V2 is free: spill to V2, never past it.
        coordinator.addAssetToTimeline(videoAsset("spill"), playheadUs = 8_500_000L)
        val comp = coordinator.demoState.activeComposition()
        val inserted = comp.clips.values.first { it.assetId == "spill" }
        assertEquals("V2", inserted.trackId)
    }

    @Test
    fun audioInsertCreatesNewAudioTrackAtTheBottom() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        coordinator.toggleTrackLock("A1")
        coordinator.addAssetToTimeline(audioAsset("audio-new"), playheadUs = 30_000_000L)
        val comp = coordinator.demoState.activeComposition()
        val inserted = comp.clips.values.first { it.assetId == "audio-new" }
        assertEquals("A2", inserted.trackId)
        assertEquals(TrackType.AUDIO, comp.tracks.last().type)
    }

    @Test
    fun demoRebindCreatesV1AtTopAndAudioAppendKeepsAudioAtBottom() {
        val videoBase = stateWithTracks(tracks = listOf(TrackNode("A1", TrackType.AUDIO)))
        val (rebound, _) = rebindV1ClipForAsset(videoBase, videoAsset("v1"), playheadUs = 0L)
        assertEquals(listOf("V1", "A1"), rebound.activeComposition().tracks.map { it.trackId })

        val audioBase =
            stateWithTracks(
                tracks = listOf(TrackNode("V1", TrackType.VIDEO), TrackNode("V2", TrackType.VIDEO)),
            )
        val (appended, _) = appendClipNonOverlappingForAsset(audioBase, audioAsset("a1"))
        assertEquals(listOf("V1", "V2", "A1"), appended.activeComposition().tracks.map { it.trackId })
    }
}
