package com.kinetix3d.ui.inspector

import androidx.compose.ui.unit.dp
import com.kinetix3d.model.BlendMode
import com.kinetix3d.model.CopiedFxStack
import com.kinetix3d.model.Easing
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.PolygonShape
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.render.ClipTransformMath
import com.kinetix3d.ui.DEFAULT_PARTICLES3D_NODE_ID
import com.kinetix3d.ui.DEFAULT_STAGE3D_NODE_ID
import com.kinetix3d.ui.Particles3DPhysicsState
import com.kinetix3d.ui.Stage3DAndParticlesGraphBinding
import com.kinetix3d.ui.Stage3DInspectorState
import com.kinetix3d.ui.Stage3DViewportMath
import com.kinetix3d.ui.StudioLayoutMode
import com.kinetix3d.ui.clipLocalTimeUsFor
import com.kinetix3d.ui.demoProjectState
import com.kinetix3d.ui.state.NodeGraphCoordinator
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.state.TimelineEditCoordinator
import kotlinx.collections.immutable.persistentMapOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * TASK-013D W1 WS-1 oracle: curve-preserving slider commits, clip-local keyframe
 * time, track-lock guards across every inspector mutator, camera-only Stage3D
 * reset, single-Undo OmniTrackpad commits, Tier-3 capability enforcement,
 * 44.dp viewport touch floor, GLSL validation and inspector sheet state defaults.
 */
class InspectorBugFixAndLockTest {
    private fun graphWithBlur(): NodeGraph {
        val base = NodeGraph.passthrough()
        return base.copy(nodes = base.nodes.put("blur-1", GraphNode("blur-1", "kinetix.blur")))
    }

    private fun curve(vararg values: Pair<Long, Float>) =
        KeyframeCurve(values.map { (timeUs, value) -> Keyframe(timeUs, value, Easing.Linear) })

    // ---------------- updateChannelPreservingCurve ----------------

    @Test
    fun updateChannelPreservingCurveUpdatesKeyframeAndKeepsCurveMetadata() {
        val coordinator = NodeGraphCoordinator()
        val existing =
            ParamChannel(
                value = 1f,
                curve = curve(0L to 1f, 1_000_000L to 2f),
                valueY = 7f,
                expression = "a + b",
            )
        // Within KEYFRAME_SNAP_TOLERANCE_US: the existing keyframe updates in place.
        val updated = coordinator.updateChannelPreservingCurve(existing, 5f, 1_016_000L)
        val updatedCurve = assertNotNull(updated.curve)
        assertEquals(2, updatedCurve.keyframes.size)
        assertEquals(1_000_000L, updatedCurve.keyframes[1].timeUs)
        assertEquals(5f, updatedCurve.keyframes[1].value)
        assertEquals(7f, updated.valueY)
        assertEquals("a + b", updated.expression)
        // Outside the tolerance: a new keyframe is inserted in time order.
        val inserted = coordinator.updateChannelPreservingCurve(existing, 3f, 400_000L)
        val insertedCurve = assertNotNull(inserted.curve)
        assertEquals(listOf(0L, 400_000L, 1_000_000L), insertedCurve.keyframes.map { it.timeUs })
        assertEquals(listOf(1f, 3f, 2f), insertedCurve.keyframes.map { it.value })
    }

    @Test
    fun updateChannelPreservingCurveWritesVecYWithoutZeroingX() {
        val coordinator = NodeGraphCoordinator()
        val existing = ParamChannel.constant(2f, 3f)
        val yCommit = coordinator.updateChannelPreservingCurve(existing, existing.value, 0L, newValueY = 9f)
        assertEquals(2f, yCommit.value)
        assertEquals(9f, yCommit.valueY)
        val scalarCommit = coordinator.updateChannelPreservingCurve(existing, 4f, 0L)
        assertEquals(4f, scalarCommit.value)
        assertEquals(3f, scalarCommit.valueY)
        val fromNull = coordinator.updateChannelPreservingCurve(null, 6f, 0L, newValueY = 1.5f)
        assertEquals(6f, fromNull.value)
        assertEquals(1.5f, fromNull.valueY)
    }

    // ---------------- clip-local keyframe time ----------------

    @Test
    fun clipLocalTimeUsIsClipRelativeAndClamped() {
        val holder = StudioStateHolder(initialProject = demoProjectState())
        // "B-Roll" spans 8s..14s on the timeline.
        holder.playheadUsState.longValue = 10_000_000L
        assertEquals(2_000_000L, clipLocalTimeUsFor(holder, "B-Roll"))
        holder.playheadUsState.longValue = 1_000_000L
        assertEquals(0L, clipLocalTimeUsFor(holder, "B-Roll"))
        holder.playheadUsState.longValue = 20_000_000L
        assertEquals(6_000_000L, clipLocalTimeUsFor(holder, "B-Roll"))
        assertEquals(0L, clipLocalTimeUsFor(holder, "missing-clip"))
    }

    // ---------------- 6 track-lock guards ----------------

    @Test
    fun updateClipNodeGraphRejectedOnLockedTrack() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        coordinator.toggleTrackLock("V1")
        val before = coordinator.demoState
        val depth = coordinator.undoStackDepth
        coordinator.updateClipNodeGraph("Winter Olympics", graphWithBlur(), "graph saved")
        assertEquals(before, coordinator.demoState)
        assertEquals(depth, coordinator.undoStackDepth)
        // Non-vacuous control: the same call commits on an unlocked track.
        coordinator.updateClipNodeGraph("Title", graphWithBlur(), "graph saved")
        assertEquals(depth + 1, coordinator.undoStackDepth)
    }

    @Test
    fun updateClipTransformRejectedOnLockedTrack() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        coordinator.toggleTrackLock("V1")
        val before = coordinator.demoState
        val depth = coordinator.undoStackDepth
        val overrides =
            TransientOverrideMap.of(mapOf(OverrideKey("Winter Olympics", ClipTransformMath.PROP_POS_X) to 0.25f))
        coordinator.updateClipTransform("Winter Olympics", overrides, 0L)
        assertEquals(before, coordinator.demoState)
        assertEquals(depth, coordinator.undoStackDepth)
        val unlocked =
            TransientOverrideMap.of(mapOf(OverrideKey("Title", ClipTransformMath.PROP_POS_X) to 0.25f))
        coordinator.updateClipTransform("Title", unlocked, 0L)
        assertEquals(depth + 1, coordinator.undoStackDepth)
    }

    @Test
    fun maskPresetAndClearRejectedOnLockedTrack() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        coordinator.applyClipMaskPreset("Winter Olympics", PolygonShape(polygonId = "mask-1"))
        assertTrue(
            coordinator.demoState
                .activeComposition()
                .clips
                .getValue("Winter Olympics")
                .nodeGraph.nodes
                .values
                .any { it.schemaId == "kinetix.polygon" },
        )
        coordinator.toggleTrackLock("V1")
        val before = coordinator.demoState
        val depth = coordinator.undoStackDepth
        coordinator.applyClipMaskPreset("Winter Olympics", PolygonShape(polygonId = "mask-2"))
        coordinator.clearClipMask("Winter Olympics")
        assertEquals(before, coordinator.demoState)
        assertEquals(depth, coordinator.undoStackDepth)
    }

    @Test
    fun setClipBlendModeRejectedOnLockedTrack() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        coordinator.toggleTrackLock("V1")
        val before = coordinator.demoState
        val depth = coordinator.undoStackDepth
        assertFalse(coordinator.setClipBlendMode("Winter Olympics", BlendMode.MULTIPLY))
        assertEquals(before, coordinator.demoState)
        assertEquals(depth, coordinator.undoStackDepth)
        assertTrue(coordinator.setClipBlendMode("Title", BlendMode.MULTIPLY))
    }

    @Test
    fun pasteFxRejectedOnLockedTrack() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        coordinator.toggleTrackLock("V1")
        val before = coordinator.demoState
        val depth = coordinator.undoStackDepth
        val copied = CopiedFxStack(nodeGraph = null, transform = TransformBlock(opacity = 0.5f), summary = "Transform")
        assertFalse(coordinator.pasteFxToClip("Winter Olympics", copied))
        assertEquals(before, coordinator.demoState)
        assertEquals(depth, coordinator.undoStackDepth)
        assertTrue(coordinator.pasteFxToClip("Title", copied))
    }

    @Test
    fun commitClipNodeGraphRejectedOnLockedTrackWithBanner() {
        val holder = StudioStateHolder(initialProject = demoProjectState())
        holder.timeline.toggleTrackLock("V1")
        val depth = holder.timeline.undoStackDepth
        holder.statusBannerEventState.value = null
        val base = NodeGraph.passthrough()
        val returned =
            holder.commitClipNodeGraph("Winter Olympics", base, "commit") { graph ->
                graph.copy(readsUnderlyingComposite = true)
            }
        assertSame(base, returned)
        assertNull(holder.nodeGraph.nodeStudioGraphState.value)
        assertEquals(depth, holder.timeline.undoStackDepth)
        assertEquals("Unlock track to edit", holder.statusBannerEventState.value?.message)
        // Non-vacuous control: an unlocked clip commits one Undo entry.
        val committed =
            holder.commitClipNodeGraph("Title", base, "commit") { graph ->
                graph.copy(readsUnderlyingComposite = true)
            }
        assertTrue(committed.readsUnderlyingComposite)
        assertEquals(depth + 1, holder.timeline.undoStackDepth)
    }

    // ---------------- Stage3D camera-only reset ----------------

    @Test
    fun resetStage3dCameraOnlyPreservesLightsIblAndWboit() {
        val stage =
            GraphNode(
                nodeId = "stage3d-main",
                schemaId = Stage3DAndSimSchemas.STAGE3D_ID,
                modeId = "wboit",
                params =
                    persistentMapOf(
                        "orbitYaw" to ParamChannel.constant(33f),
                        "orbitPitch" to ParamChannel.constant(-12f),
                        "dolly" to ParamChannel.constant(3f),
                        "fov" to ParamChannel.constant(70f),
                        "keyLight" to ParamChannel.constant(1.4f),
                        "fillLight" to ParamChannel.constant(0.6f),
                        "rimLight" to ParamChannel.constant(0.9f),
                        "iblIntensity" to ParamChannel.constant(1.25f),
                        "autoIbl" to ParamChannel.constant(1f),
                        "transparencyMode" to ParamChannel.constant(2f),
                    ),
            )
        val unrelated = GraphNode("blur-1", "kinetix.blur")
        val graph = NodeGraph(nodes = persistentMapOf(stage.nodeId to stage, unrelated.nodeId to unrelated))
        val coordinator = NodeGraphCoordinator()
        val reset = coordinator.resetStage3dCameraOnly(graph)
        val node = reset.nodes.getValue("stage3d-main")
        assertEquals(0f, node.params.getValue("orbitYaw").value)
        assertEquals(0f, node.params.getValue("orbitPitch").value)
        assertEquals(1f, node.params.getValue("dolly").value)
        assertEquals(45f, node.params.getValue("fov").value)
        // PBR lights, IBL, WBOIT and unrelated nodes survive untouched.
        assertEquals("wboit", node.modeId)
        assertEquals(2f, node.params.getValue("transparencyMode").value)
        assertEquals(1.4f, node.params.getValue("keyLight").value)
        assertEquals(0.6f, node.params.getValue("fillLight").value)
        assertEquals(0.9f, node.params.getValue("rimLight").value)
        assertEquals(1.25f, node.params.getValue("iblIntensity").value)
        assertEquals(1f, node.params.getValue("autoIbl").value)
        assertEquals(unrelated, reset.nodes.getValue("blur-1"))
        // No Stage3D node: identity.
        val passthrough = NodeGraph.passthrough()
        assertSame(passthrough, coordinator.resetStage3dCameraOnly(passthrough))
    }

    // ---------------- atomic 1-Undo OmniTrackpad commit ----------------

    @Test
    fun commitClipNodeGraphAndTransformPushesSingleUndoEntry() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        val persisted = mutableListOf<String>()
        coordinator.onPersist = { _, label -> persisted += label }
        val clipId = "Winter Olympics"
        val graph = graphWithBlur()
        val overrides = TransientOverrideMap.of(mapOf(OverrideKey(clipId, ClipTransformMath.PROP_POS_X) to 0.25f))
        assertTrue(coordinator.commitClipNodeGraphAndTransform(clipId, graph, overrides, 0L, "omni commit"))
        assertEquals(1, coordinator.undoStackDepth)
        assertEquals(listOf("omni commit"), persisted)
        val clip =
            coordinator.demoState
                .activeComposition()
                .clips
                .getValue(clipId)
        assertEquals(graph, clip.nodeGraph)
        assertEquals(0.25f, clip.transform.position.x)
        coordinator.undo()
        assertEquals(0, coordinator.undoStackDepth)
        assertEquals(
            NodeGraph.passthrough(),
            coordinator.demoState
                .activeComposition()
                .clips
                .getValue(clipId)
                .nodeGraph,
        )
        // Locked track: rejected with zero state and zero Undo mutation.
        coordinator.toggleTrackLock("V1")
        val depth = coordinator.undoStackDepth
        val before = coordinator.demoState
        assertFalse(coordinator.commitClipNodeGraphAndTransform(clipId, graph, overrides, 0L, "omni commit"))
        assertEquals(before, coordinator.demoState)
        assertEquals(depth, coordinator.undoStackDepth)
    }

    // ---------------- Tier-3 capability enforcement ----------------

    @Test
    fun tier3CapabilityEnforcementSwitchesWboitAndParticleCaps() {
        val state = Stage3DInspectorState(fovDeg = 55f)
        val tier3 = Stage3DAndParticlesGraphBinding.upsertStage3DNode(NodeGraph.passthrough(), state, isTier3 = true)
        val tier3Stage = tier3.nodes.getValue(DEFAULT_STAGE3D_NODE_ID)
        assertEquals("opaque", tier3Stage.modeId)
        assertEquals(0f, tier3Stage.params.getValue("transparencyMode").value)
        val tier1 = Stage3DAndParticlesGraphBinding.upsertStage3DNode(NodeGraph.passthrough(), state, isTier3 = false)
        val tier1Stage = tier1.nodes.getValue(DEFAULT_STAGE3D_NODE_ID)
        assertEquals("wboit", tier1Stage.modeId)
        assertEquals(2f, tier1Stage.params.getValue("transparencyMode").value)
        val heavy = Particles3DPhysicsState(emitterRate = 1_000f, lifetimeSec = 10f)
        val tier3Particles =
            Stage3DAndParticlesGraphBinding.upsertParticles3DNode(
                NodeGraph.passthrough(),
                heavy,
                isTier3 = true,
            )
        val tier1Particles =
            Stage3DAndParticlesGraphBinding.upsertParticles3DNode(
                NodeGraph.passthrough(),
                heavy,
                isTier3 = false,
            )
        val tier3Count =
            tier3Particles.nodes
                .getValue(DEFAULT_PARTICLES3D_NODE_ID)
                .params
                .getValue("count")
                .value
        val tier1Count =
            tier1Particles.nodes
                .getValue(DEFAULT_PARTICLES3D_NODE_ID)
                .params
                .getValue("count")
                .value
        assertTrue(tier3Count < tier1Count, "tier3 preview cap $tier3Count must stay below tier1 $tier1Count")
    }

    // ---------------- 44.dp viewport touch floor ----------------

    @Test
    fun stage3DViewportTouchTargetFloorsAt44Dp() {
        val modes =
            listOf(
                StudioLayoutMode.COMPACT_LANDSCAPE to 360,
                StudioLayoutMode.COMPACT_PORTRAIT to 800,
                StudioLayoutMode.MEDIUM_FOLDABLE to 841,
                StudioLayoutMode.EXPANDED_DESKTOP to 800,
            )
        for ((mode, height) in modes) {
            assertTrue(Stage3DViewportMath.touchTarget(mode, height) >= 44.dp, "touch target below 44.dp for $mode")
        }
        assertEquals(44f, Stage3DViewportMath.COMPACT_LANDSCAPE_TOUCH_FLOOR_DP)
    }

    // ---------------- GLSL validation + safe reset ----------------

    @Test
    fun isGlslValidAndResetNodeParamsSafeHandling() {
        val coordinator = NodeGraphCoordinator()
        assertTrue(coordinator.isGlslValid(NodeGraphCoordinator.DEFAULT_GLSL_SNIPPET))
        assertFalse(coordinator.isGlslValid("#extension GL_OES_EGL_image_external : require"))
        val stage =
            GraphNode(
                nodeId = "stage-1",
                schemaId = Stage3DAndSimSchemas.STAGE3D_ID,
                params =
                    persistentMapOf(
                        "fov" to ParamChannel(curve = curve(0L to 10f)),
                        "customKnob" to ParamChannel.constant(3f),
                    ),
            )
        val graph = NodeGraph(nodes = persistentMapOf("stage-1" to stage))
        coordinator.resetNodeParams(graph, "stage-1")
        val reset = assertNotNull(coordinator.nodeStudioGraphState.value).nodes.getValue("stage-1")
        assertEquals(60f, reset.params.getValue("fov").value)
        assertNull(reset.params.getValue("fov").curve)
        assertEquals(3f, reset.params.getValue("customKnob").value)
        val before = coordinator.nodeStudioGraphState.value
        coordinator.resetNodeParams(graph, "missing-node")
        assertEquals(before, coordinator.nodeStudioGraphState.value)
    }

    // ---------------- Inspector sheet / Add FX / pin defaults ----------------

    @Test
    fun studioStateHolderInspectorSheetAndPinDefaults() {
        val holder = StudioStateHolder(initialProject = demoProjectState())
        assertFalse(holder.showInspectorHalfSheetState.value)
        assertEquals(0, holder.inspectorHalfSheetTabState.intValue)
        assertFalse(holder.showAddFxSheetState.value)
        assertFalse(holder.isInspectorPinnedState.value)
        holder.showInspectorHalfSheetState.value = true
        holder.inspectorHalfSheetTabState.intValue = 2
        holder.showAddFxSheetState.value = true
        holder.isInspectorPinnedState.value = true
        assertTrue(holder.showInspectorHalfSheetState.value)
        assertEquals(2, holder.inspectorHalfSheetTabState.intValue)
        assertTrue(holder.showAddFxSheetState.value)
        assertTrue(holder.isInspectorPinnedState.value)
    }
}
