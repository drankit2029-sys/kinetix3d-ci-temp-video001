package com.kinetix3d.ui

import com.kinetix3d.media.AudioDuckingRole
import com.kinetix3d.media.FadeCurveType
import com.kinetix3d.model.AudioClipPayload
import com.kinetix3d.model.BlendMode
import com.kinetix3d.model.BuiltInTransitions
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.CutTransition
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.ParamChannelSource
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.render.demoCompositeGraph
import com.kinetix3d.ui.state.TimelineEditCoordinator
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * TASK-012B WS-C creator-control mutators: lockstep undo/redo, freeze-frame
 * splitting, cut transitions, and Stage3D curve preservation.
 */
class Task012BCreatorControlsTest {
    private fun projectState(): ProjectState {
        val settings = CompSettings(width = 1920, height = 1080, fps = 30.0)
        val tracks =
            persistentListOf(
                TrackNode("V2", TrackType.VIDEO),
                TrackNode("V1", TrackType.VIDEO),
                TrackNode("A1", TrackType.AUDIO),
            )
        val clips =
            persistentMapOf(
                "clipA" to
                    ClipNode(
                        clipId = "clipA",
                        trackId = "V1",
                        timelineInUs = 0L,
                        timelineOutUs = 4_000_000L,
                        sourceInUs = 0L,
                        sourceOutUs = 4_000_000L,
                    ),
                "clipB" to
                    ClipNode(
                        clipId = "clipB",
                        trackId = "V1",
                        timelineInUs = 4_000_000L,
                        timelineOutUs = 8_000_000L,
                        sourceInUs = 0L,
                        sourceOutUs = 4_000_000L,
                    ),
                "clipC" to
                    ClipNode(
                        clipId = "clipC",
                        trackId = "V2",
                        timelineInUs = 0L,
                        timelineOutUs = 5_000_000L,
                        sourceInUs = 0L,
                        sourceOutUs = 5_000_000L,
                    ),
                "music" to
                    ClipNode(
                        clipId = "music",
                        trackId = "A1",
                        timelineInUs = 0L,
                        timelineOutUs = 8_000_000L,
                        payload = AudioClipPayload,
                        nodeGraph = NodeGraph(),
                    ),
            )
        val composition =
            CompositionGraph(
                compositionId = "main",
                name = "Test",
                settings = settings,
                clips = clips,
                tracks = tracks,
            )
        return ProjectState(
            projectId = "test",
            settings = settings,
            compositions = persistentMapOf("main" to composition),
            activeCompId = "main",
        )
    }

    private fun TimelineEditCoordinator.clips(): Map<String, ClipNode> = demoState.activeComposition().clips

    private fun graphWithStageNode(
        modelUri: String? = "/data/models/ws_c.glb",
        fovChannel: ParamChannel = ParamChannel.constant(45f),
        keyLightChannel: ParamChannel = ParamChannel.constant(1f),
    ): NodeGraph {
        val stage =
            GraphNode(
                nodeId = "my-stage",
                schemaId = Stage3DAndSimSchemas.STAGE3D_ID,
                inputs =
                    if (modelUri != null) {
                        persistentMapOf(
                            "clipSource" to NodeInput.FromNode(NodeSchemaIds.GROUP_INPUT),
                            "modelUri" to NodeInput.Literal(modelUri),
                        )
                    } else {
                        persistentMapOf("clipSource" to NodeInput.FromNode(NodeSchemaIds.GROUP_INPUT))
                    },
                params =
                    persistentMapOf(
                        "fov" to fovChannel,
                        "keyLight" to keyLightChannel,
                    ),
            )
        val entries = linkedMapOf<String, GraphNode>()
        entries[NodeSchemaIds.GROUP_INPUT] = GraphNode(NodeSchemaIds.GROUP_INPUT, NodeSchemaIds.GROUP_INPUT)
        entries[stage.nodeId] = stage
        entries[NodeSchemaIds.GROUP_OUTPUT] =
            GraphNode(
                nodeId = NodeSchemaIds.GROUP_OUTPUT,
                schemaId = NodeSchemaIds.GROUP_OUTPUT,
                inputs = persistentMapOf("clipSource" to NodeInput.FromNode("my-stage")),
            )
        return NodeGraph(nodes = entries.toPersistentHashMap())
    }

    private fun assertStrictlyNonEmpty(state: ProjectState) {
        for (clip in state.activeComposition().clips.values) {
            assertTrue(
                clip.timelineOutUs > clip.timelineInUs,
                "clip ${clip.clipId} must stay non-empty (${clip.timelineInUs}..${clip.timelineOutUs})",
            )
        }
    }

    @Test
    fun toggleReverseClipFlipsFlagAndUndoRestores() {
        val coordinator = TimelineEditCoordinator(projectState())
        assertFalse(coordinator.clips().getValue("clipA").reversed)

        assertTrue(coordinator.toggleReverseClip("clipA"))
        assertTrue(coordinator.clips().getValue("clipA").reversed)
        assertEquals(1, coordinator.undoStack.size)

        coordinator.undo()
        assertFalse(coordinator.clips().getValue("clipA").reversed)

        coordinator.redo()
        assertTrue(coordinator.clips().getValue("clipA").reversed)
        assertFalse(coordinator.toggleReverseClip("missing"), "unknown clip is a no-op")
    }

    @Test
    fun insertFreezeFrameForwardSplitsSourceSpan() {
        val coordinator = TimelineEditCoordinator(projectState())
        val freeze = coordinator.insertFreezeFrame("clipA", playheadUs = 1_500_000L, freezeDurationUs = 500_000L)
        assertNotNull(freeze)

        // ConstantRate(1x) forward: freeze source == playhead offset.
        assertEquals(1_500_000L, freeze.sourceInUs)
        assertEquals(1_500_000L, freeze.sourceOutUs)
        assertEquals(1_500_000L, freeze.timelineInUs)
        assertEquals(2_000_000L, freeze.timelineOutUs)

        val clips = coordinator.clips()
        val left = clips.getValue("clipA")
        assertEquals(0L, left.timelineInUs)
        assertEquals(1_500_000L, left.timelineOutUs)
        assertEquals(0L, left.sourceInUs)
        assertEquals(1_500_000L, left.sourceOutUs)

        val right = clips.getValue("clipA-b")
        assertEquals(2_000_000L, right.timelineInUs)
        assertEquals(4_500_000L, right.timelineOutUs)
        assertEquals(1_500_000L, right.sourceInUs)
        assertEquals(4_000_000L, right.sourceOutUs)

        // Downstream clip on the same track ripples by the freeze duration.
        assertEquals(4_500_000L, clips.getValue("clipB").timelineInUs)
        assertEquals(8_500_000L, clips.getValue("clipB").timelineOutUs)
        // Other tracks are untouched.
        assertEquals(5_000_000L, clips.getValue("clipC").timelineOutUs)
        assertStrictlyNonEmpty(coordinator.demoState)

        coordinator.undo()
        assertFalse(coordinator.clips().containsKey("clipA-b"))
        assertEquals(4_000_000L, coordinator.clips().getValue("clipB").timelineInUs)
    }

    @Test
    fun insertFreezeFrameReversedSplitsSourceSpanCleanly() {
        val state = projectState()
        val composition = state.activeComposition()
        val reversedClip =
            composition.clips
                .getValue("clipA")
                .copy(
                    reversed = true,
                    sourceInUs = 1_000_000L,
                    sourceOutUs = 5_000_000L,
                )
        val seeded =
            state.copy(
                compositions =
                    state.compositions.putting(
                        composition.compositionId,
                        composition.copy(clips = composition.clips.putting("clipA", reversedClip)),
                    ),
            )
        val coordinator = TimelineEditCoordinator(seeded)
        val freeze = coordinator.insertFreezeFrame("clipA", playheadUs = 1_000_000L, freezeDurationUs = 250_000L)
        assertNotNull(freeze)
        // Reversed playback walks sourceOut -> sourceIn: at 1s of 4s we are at source 4s.
        assertEquals(4_000_000L, freeze.sourceInUs)
        assertEquals(4_000_000L, freeze.sourceOutUs)

        val left = coordinator.clips().getValue("clipA")
        assertEquals(1_000_000L, left.timelineOutUs)
        assertEquals(4_000_000L, left.sourceInUs, "left half is the later source span")
        assertEquals(5_000_000L, left.sourceOutUs)

        val right = coordinator.clips().getValue("clipA-b")
        assertEquals(1_250_000L, right.timelineInUs)
        assertEquals(1_000_000L, right.sourceInUs)
        assertEquals(4_000_000L, right.sourceOutUs, "right half is the earlier source span")
        assertStrictlyNonEmpty(coordinator.demoState)
    }

    @Test
    fun insertFreezeFrameRetargetsCutTransitionOutgoing() {
        val state = projectState()
        val composition = state.activeComposition()
        val transition = CutTransition("tr_ab", "clipA", "clipB", durationUs = 400_000L)
        val seeded =
            state.copy(
                compositions =
                    state.compositions.putting(
                        composition.compositionId,
                        composition.copy(transitions = persistentListOf(transition)),
                    ),
            )
        val coordinator = TimelineEditCoordinator(seeded)
        assertNotNull(coordinator.insertFreezeFrame("clipA", playheadUs = 1_000_000L, freezeDurationUs = 500_000L))
        val transitions = coordinator.demoState.activeComposition().transitions
        assertEquals(1, transitions.size)
        assertEquals("clipA-b", transitions.first().outgoingClipId)
        assertEquals("clipB", transitions.first().incomingClipId)
    }

    @Test
    fun insertFreezeFrameRejectsNonPositiveDuration() {
        val coordinator = TimelineEditCoordinator(projectState())
        val before = coordinator.demoState
        assertNull(coordinator.insertFreezeFrame("clipA", playheadUs = 1_000_000L, freezeDurationUs = 0L))
        assertNull(coordinator.insertFreezeFrame("clipA", playheadUs = 1_000_000L, freezeDurationUs = -5L))
        assertEquals(before, coordinator.demoState)
        assertTrue(coordinator.undoStack.isEmpty())
    }

    @Test
    fun insertFreezeFrameBoundaryClampsAtClipStartAndOutsideRange() {
        val coordinator = TimelineEditCoordinator(projectState())
        // playheadUs == timelineInUs on a normal clip clamps to +MIN_CLIP_DURATION_US.
        val atStart = coordinator.insertFreezeFrame("clipA", playheadUs = 0L, freezeDurationUs = 200_000L)
        assertNotNull(atStart)
        val left = coordinator.clips().getValue("clipA")
        assertEquals(100_000L, left.timelineOutUs, "left half keeps at least MIN_CLIP_DURATION_US")
        assertStrictlyNonEmpty(coordinator.demoState)
        coordinator.undo()

        // Out-of-range playhead falls back to the clip midpoint.
        val outside = coordinator.insertFreezeFrame("clipA", playheadUs = 99_000_000L, freezeDurationUs = 200_000L)
        assertNotNull(outside)
        assertEquals(2_000_000L, outside.timelineInUs)
        assertStrictlyNonEmpty(coordinator.demoState)
    }

    @Test
    fun setClipBlendModeUpdatesClipAndCompositeNode() {
        val state = projectState()
        val composition = state.activeComposition()
        val clip = composition.clips.getValue("clipA").copy(nodeGraph = demoCompositeGraph(0f))
        val seeded =
            state.copy(
                compositions =
                    state.compositions.putting(
                        composition.compositionId,
                        composition.copy(clips = composition.clips.putting("clipA", clip)),
                    ),
            )
        val coordinator = TimelineEditCoordinator(seeded)
        assertTrue(coordinator.setClipBlendMode("clipA", BlendMode.OVERLAY))

        val updated = coordinator.clips().getValue("clipA")
        assertEquals(BlendMode.OVERLAY, updated.blendMode)
        val composite =
            updated.nodeGraph.nodes.values
                .first { it.schemaId == "kinetix.composite" }
        assertEquals(4f, composite.params.getValue("blendMode").value, "shader mode for OVERLAY is 4")
        assertEquals(1, coordinator.undoStack.size)

        coordinator.undo()
        assertEquals(BlendMode.NORMAL, coordinator.clips().getValue("clipA").blendMode)
    }

    @Test
    fun applyCutTransitionUpsertsTransition() {
        val coordinator = TimelineEditCoordinator(projectState())
        val preset = BuiltInTransitions.all.first()
        val transition = coordinator.applyCutTransition("clipA", "clipB", preset, durationUs = 500_000L)
        assertNotNull(transition)
        assertEquals("tr_clipA_clipB", transition.transitionId)
        assertEquals(500_000L, transition.durationUs)
        assertTrue(transition.progressCurve.isEmpty)
        assertEquals(preset.graph, transition.nodeGraph)
        assertEquals(
            1,
            coordinator.demoState
                .activeComposition()
                .transitions.size,
        )

        // Upsert replaces rather than duplicates.
        val longer = coordinator.applyCutTransition("clipA", "clipB", preset, durationUs = 900_000L)
        assertNotNull(longer)
        assertEquals(900_000L, longer.durationUs)
        assertEquals(
            1,
            coordinator.demoState
                .activeComposition()
                .transitions.size,
        )

        // Non-adjacent clips are rejected.
        assertNull(coordinator.applyCutTransition("clipA", "clipC", preset))
    }

    @Test
    fun applyCutTransitionGuardsMicroClips() {
        val state = projectState()
        val composition = state.activeComposition()
        val micro = ClipNode("micro", "V1", timelineInUs = 8_000_000L, timelineOutUs = 8_050_000L)
        val neighbour = ClipNode("neighbour", "V1", timelineInUs = 8_050_000L, timelineOutUs = 9_000_000L)
        val seeded =
            state.copy(
                compositions =
                    state.compositions.putting(
                        composition.compositionId,
                        composition.copy(
                            clips =
                                composition.clips
                                    .putting(micro.clipId, micro)
                                    .putting(neighbour.clipId, neighbour),
                        ),
                    ),
            )
        val coordinator = TimelineEditCoordinator(seeded)
        assertNull(coordinator.applyCutTransition("micro", "neighbour", BuiltInTransitions.all.first()))
        assertTrue(coordinator.undoStack.isEmpty())
    }

    @Test
    fun toggleTrackMuteAndSoloAreSingleUndoCommits() {
        val coordinator = TimelineEditCoordinator(projectState())
        val v1 = { coordinator.demoState.activeComposition().trackById("V1")!! }

        assertTrue(coordinator.toggleTrackMute("V1"))
        assertTrue(v1().isMuted)
        assertEquals(1, coordinator.undoStack.size)
        coordinator.undo()
        assertFalse(v1().isMuted)

        assertTrue(coordinator.toggleTrackSolo("V1"))
        assertTrue(v1().isSolo)
        coordinator.undo()
        assertFalse(v1().isSolo)

        assertFalse(coordinator.toggleTrackMute("missing"))
    }

    @Test
    fun setClipAudioDuckingUndoRedoIsLockstep() {
        val coordinator = TimelineEditCoordinator(projectState())
        val persisted = mutableListOf<Pair<ProjectState, String>>()
        coordinator.onPersist = { state, status -> persisted.add(state to status) }
        val timelineBefore = coordinator.demoState

        assertTrue(coordinator.setClipAudioDucking("clipA", FadeCurveType.LINEAR, AudioDuckingRole.TRIGGER, -6f))
        assertEquals(1, coordinator.clipDuckingByClipIdState.value.size)
        assertEquals(timelineBefore, coordinator.demoState, "ducking never mutates ProjectState")
        assertEquals("audio ducking saved", persisted.last().second)

        assertTrue(coordinator.setClipAudioDucking("music", FadeCurveType.RAISED_COSINE, AudioDuckingRole.DUCKED))
        assertEquals(2, coordinator.clipDuckingByClipIdState.value.size)

        coordinator.undo()
        assertEquals(1, coordinator.clipDuckingByClipIdState.value.size)
        assertEquals(
            AudioDuckingRole.TRIGGER,
            coordinator.clipDuckingByClipIdState.value
                .getValue("clipA")
                .duckingRole,
        )
        assertEquals(timelineBefore, coordinator.demoState)

        coordinator.redo()
        assertEquals(2, coordinator.clipDuckingByClipIdState.value.size)
        assertEquals(
            AudioDuckingRole.DUCKED,
            coordinator.clipDuckingByClipIdState.value
                .getValue("music")
                .duckingRole,
        )
        assertFalse(coordinator.setClipAudioDucking("missing", FadeCurveType.LINEAR, AudioDuckingRole.NONE))
    }

    @Test
    fun upsertStage3DNodePreservesCurveAndExpressionChannels() {
        val curve = KeyframeCurve(listOf(Keyframe(0L, 30f), Keyframe(1_000_000L, 40f)))
        val graph =
            graphWithStageNode(
                modelUri = "/data/models/keep.glb",
                fovChannel = ParamChannel(curve = curve),
                keyLightChannel = ParamChannel(expression = "bass * 2f"),
            )
        val updated =
            Stage3DAndParticlesGraphBinding.upsertStage3DNode(
                graph,
                Stage3DInspectorState(fovDeg = 55f, keyLight = 2.5f),
                isTier3 = false,
            )
        assertEquals("/data/models/keep.glb", Stage3DAndParticlesGraphBinding.readStage3DModelUri(updated))
        val node = updated.nodes.getValue("my-stage")
        val fov = node.params.getValue("fov")
        assertEquals(ParamChannelSource.CURVE, fov.source())
        assertEquals(curve, fov.curve)
        assertEquals(55f, fov.value)
        val keyLight = node.params.getValue("keyLight")
        assertEquals(ParamChannelSource.EXPRESSION, keyLight.source())
        assertEquals("bass * 2f", keyLight.expression)
        assertEquals(2.5f, keyLight.value)
    }

    @Test
    fun addStage3DCameraKeyframeSortsChannelsAndKeepsModelUri() {
        val graph =
            graphWithStageNode(
                modelUri = "/data/models/camera.glb",
                fovChannel = ParamChannel.constant(45f),
            )
        val withExisting =
            graph.copy(
                nodes =
                    graph.nodes.putting(
                        "my-stage",
                        graph.nodes
                            .getValue("my-stage")
                            .copy(
                                params =
                                    graph.nodes
                                        .getValue("my-stage")
                                        .params
                                        .putting(
                                            "orbitYaw",
                                            ParamChannel(curve = KeyframeCurve(listOf(Keyframe(2_000_000L, 10f)))),
                                        ),
                            ),
                    ),
            )
        val updated =
            Stage3DAndParticlesGraphBinding.addStage3DCameraKeyframe(
                withExisting,
                ptsUs = 1_000_000L,
                orbitYawDeg = -45f,
                orbitPitchDeg = 15f,
                dolly = 3f,
                fovDeg = 60f,
            )
        assertEquals("/data/models/camera.glb", Stage3DAndParticlesGraphBinding.readStage3DModelUri(updated))
        val node = updated.nodes.getValue("my-stage")
        val yaw = node.params.getValue("orbitYaw").curve!!
        assertEquals(listOf(1_000_000L, 2_000_000L), yaw.keyframes.map { it.timeUs })
        assertEquals(listOf(-45f, 10f), yaw.keyframes.map { it.value })
        assertEquals(
            60f,
            node.params
                .getValue("fov")
                .curve!!
                .keyframes
                .single()
                .value,
        )
        assertEquals(
            15f,
            node.params
                .getValue("orbitPitch")
                .curve!!
                .keyframes
                .single()
                .value,
        )
        assertEquals(
            3f,
            node.params
                .getValue("dolly")
                .curve!!
                .keyframes
                .single()
                .value,
        )

        // Re-keying the same time replaces instead of duplicating.
        val rekeyed =
            Stage3DAndParticlesGraphBinding.addStage3DCameraKeyframe(
                updated,
                ptsUs = 2_000_000L,
                orbitYawDeg = 20f,
                orbitPitchDeg = 0f,
                dolly = 1f,
                fovDeg = 45f,
            )
        val rekeyedYaw =
            rekeyed.nodes
                .getValue("my-stage")
                .params
                .getValue("orbitYaw")
                .curve!!
        assertEquals(listOf(1_000_000L, 2_000_000L), rekeyedYaw.keyframes.map { it.timeUs })
        assertEquals(listOf(-45f, 20f), rekeyedYaw.keyframes.map { it.value })

        // A graph without a stage node gets one seeded with the camera curve.
        val seeded =
            Stage3DAndParticlesGraphBinding.addStage3DCameraKeyframe(
                NodeGraph.passthrough(),
                ptsUs = 0L,
                orbitYawDeg = 5f,
                orbitPitchDeg = 1f,
                dolly = 2f,
                fovDeg = 50f,
            )
        val seededNode = seeded.nodes.values.first { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID }
        assertEquals(
            5f,
            seededNode.params
                .getValue("orbitYaw")
                .curve!!
                .keyframes
                .single()
                .value,
        )
    }
}
