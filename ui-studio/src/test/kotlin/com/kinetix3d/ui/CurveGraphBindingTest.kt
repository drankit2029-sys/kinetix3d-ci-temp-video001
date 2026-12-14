package com.kinetix3d.ui

import com.kinetix3d.model.ClipAudioSpec
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.Easing
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.TimeRemapSpec
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.ui.state.TimelineEditCoordinator
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CurveGraphBindingTest {
    private fun graph(): NodeGraph {
        val color =
            GraphNode(
                nodeId = "color",
                schemaId = "kinetix.color-suite",
                inputs = persistentMapOf("clipSource" to NodeInput.FromNode(NodeSchemaIds.GROUP_INPUT)),
                params =
                    persistentMapOf(
                        "contrast" to ParamChannel.constant(1.15f),
                        "saturation" to ParamChannel.constant(1.3f),
                    ),
            )
        // No authored params: editable params must come from the catalog.
        val blur =
            GraphNode(
                nodeId = "blur",
                schemaId = "kinetix.blur",
                inputs = persistentMapOf("clipSource" to NodeInput.FromNode("color")),
            )
        val entries = linkedMapOf<String, GraphNode>()
        entries[NodeSchemaIds.GROUP_INPUT] = GraphNode(NodeSchemaIds.GROUP_INPUT, NodeSchemaIds.GROUP_INPUT)
        entries[color.nodeId] = color
        entries[blur.nodeId] = blur
        entries[NodeSchemaIds.GROUP_OUTPUT] =
            GraphNode(
                nodeId = NodeSchemaIds.GROUP_OUTPUT,
                schemaId = NodeSchemaIds.GROUP_OUTPUT,
                inputs = persistentMapOf("clipSource" to NodeInput.FromNode("blur")),
            )
        return NodeGraph(nodes = entries.toPersistentHashMap())
    }

    @Test
    fun listEditableParamsSkipsIoNodesAndUsesCatalogFallback() {
        val targets = CurveGraphBinding.listEditableParams(graph())
        assertTrue(targets.none { it.nodeId == NodeSchemaIds.GROUP_INPUT })
        assertTrue(targets.none { it.nodeId == NodeSchemaIds.GROUP_OUTPUT })

        val contrast = targets.firstOrNull { it.nodeId == "color" && it.paramKey == "contrast" }
        assertNotNull(contrast)
        assertEquals("ColorSuite · contrast", contrast.label)

        // blur has no authored params -> catalog FloatParam keys are offered.
        val blurParams = targets.filter { it.nodeId == "blur" }.map { it.paramKey }
        assertTrue("radius" in blurParams, "blur params $blurParams should include catalog radius")
    }

    @Test
    fun resolveValueCurveSeedsFromStaticValueAndCommitRoundTrips() {
        val graph = graph()
        val target = CurveParamTarget("color", "contrast", "ColorSuite · contrast")

        val seeded = CurveGraphBinding.resolveValueCurve(graph, target, clipDurationUs = 4_000_000L)
        assertEquals(2, seeded.keyframes.size)
        assertEquals(0L, seeded.keyframes[0].timeUs)
        assertEquals(4_000_000L, seeded.keyframes[1].timeUs)
        assertEquals(1.15f, seeded.keyframes[0].value)
        assertEquals(1.15f, seeded.keyframes[1].value)

        val authored =
            KeyframeCurve(
                listOf(
                    Keyframe(0L, 1f, Easing.CubicBezier(0.42f, 0f, 0.58f, 1f)),
                    Keyframe(4_000_000L, 2f, Easing.Linear),
                ),
            )
        val committed = CurveGraphBinding.commitValueCurve(graph, target, authored)
        val channel =
            committed.nodes
                .getValue("color")
                .params
                .getValue("contrast")
        assertEquals(authored, channel.curve)
        assertEquals(1f, channel.value)
        assertEquals(authored, CurveGraphBinding.resolveValueCurve(committed, target, 4_000_000L))
    }

    @Test
    fun resolveSpeedCurveSynthesisesConstantRateAndCommitRoundTrips() {
        val state = demoProjectState()
        val clipId = "Winter Olympics"
        val clip = state.activeComposition().clips.getValue(clipId)
        val constantClip = clip.copy(timeRemap = TimeRemapSpec.ConstantRate(2f))

        val resolved = CurveGraphBinding.resolveSpeedCurve(constantClip)
        assertEquals(2, resolved.keyframes.size)
        assertEquals(2f, resolved.keyframes[0].value)
        assertEquals(2f, resolved.keyframes[1].value)
        assertEquals(constantClip.durationUs, resolved.keyframes[1].timeUs)

        val withSpeed = CurveGraphBinding.commitSpeedCurve(state, clipId, resolved)
        val remap =
            withSpeed
                .activeComposition()
                .clips
                .getValue(clipId)
                .timeRemap
        assertTrue(remap is TimeRemapSpec.VelocityBezierCurve)
        assertEquals(resolved, (remap as TimeRemapSpec.VelocityBezierCurve).curve)
        assertEquals(
            resolved,
            CurveGraphBinding.resolveSpeedCurve(withSpeed.activeComposition().clips.getValue(clipId)),
        )

        val reset = CurveGraphBinding.resetSpeedToConstant(withSpeed, clipId, 1f)
        val resetRemap =
            reset
                .activeComposition()
                .clips
                .getValue(clipId)
                .timeRemap
        assertEquals(TimeRemapSpec.ConstantRate(1f), resetRemap)

        // Non-finite / non-positive rates are sanitised to 1x instead of throwing.
        val guarded = CurveGraphBinding.resetSpeedToConstant(withSpeed, clipId, Float.POSITIVE_INFINITY)
        assertEquals(
            TimeRemapSpec.ConstantRate(1f),
            guarded
                .activeComposition()
                .clips
                .getValue(clipId)
                .timeRemap,
        )
    }

    @Test
    fun applyEasingToCurveAndActiveEasingOfRoundTrip() {
        val linear =
            KeyframeCurve(
                listOf(
                    Keyframe(0L, 0f, Easing.Linear),
                    Keyframe(1_000_000L, 1f, Easing.Linear),
                ),
            )
        assertEquals(Easing.Linear, CurveGraphBinding.activeEasingOf(linear))
        assertEquals(Easing.Linear, CurveGraphBinding.activeEasingOf(KeyframeCurve()))

        val easing = Easing.CubicBezier(0.42f, 0f, 0.58f, 1f)
        val eased = CurveGraphBinding.applyEasingToCurve(linear, easing)
        assertTrue(eased.keyframes.all { it.easing == easing })
        assertEquals(easing, CurveGraphBinding.activeEasingOf(eased))
        // Values and times are untouched by an easing swap.
        assertEquals(linear.keyframes.map { it.value }, eased.keyframes.map { it.value })
        assertEquals(linear.keyframes.map { it.timeUs }, eased.keyframes.map { it.timeUs })
    }

    @Test
    fun timelineCoordinatorSpeedCurveUndoRedoAndPersist() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        val persists = mutableListOf<String>()
        coordinator.onPersist = { _, message -> persists += message }
        val clipId = "Winter Olympics"
        val speedCurve =
            KeyframeCurve(
                listOf(
                    Keyframe(0L, 0.5f, Easing.Linear),
                    Keyframe(8_000_000L, 2f, Easing.Linear),
                ),
            )

        coordinator.updateClipSpeedCurve(clipId, speedCurve)
        val afterCommit =
            coordinator.demoState
                .activeComposition()
                .clips
                .getValue(clipId)
                .timeRemap
        assertTrue(afterCommit is TimeRemapSpec.VelocityBezierCurve)
        assertEquals(listOf("speed curve saved"), persists)
        assertTrue(coordinator.canUndo)

        coordinator.undo()
        val afterUndo =
            coordinator.demoState
                .activeComposition()
                .clips
                .getValue(clipId)
                .timeRemap
        assertEquals(TimeRemapSpec.ConstantRate(1f), afterUndo)

        coordinator.redo()
        val afterRedo =
            coordinator.demoState
                .activeComposition()
                .clips
                .getValue(clipId)
                .timeRemap
        assertTrue(afterRedo is TimeRemapSpec.VelocityBezierCurve)

        coordinator.resetClipSpeedToConstant(clipId, 1f)
        val afterReset =
            coordinator.demoState
                .activeComposition()
                .clips
                .getValue(clipId)
                .timeRemap
        assertEquals(TimeRemapSpec.ConstantRate(1f), afterReset)
        assertEquals("speed curve reset", persists.last())
    }

    @Test
    fun timelineCoordinatorClipTransformPersists() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        val persists = mutableListOf<String>()
        coordinator.onPersist = { _, message -> persists += message }
        val clipId = "Winter Olympics"
        val committed =
            TransientOverrideMap.of(
                mapOf(
                    OverrideKey(clipId, "transform.pos.x") to 0.25f,
                    OverrideKey(clipId, "transform.scale.z") to 2f,
                ),
            )

        coordinator.updateClipTransform(clipId, committed)
        assertEquals(listOf("clip transform saved"), persists)
        val transform =
            coordinator.demoState
                .activeComposition()
                .clips
                .getValue(clipId)
                .transform
        assertEquals(0.25f, transform.position.x)
        assertEquals(2f, transform.scale.z)
        assertEquals(1f, transform.scale.x)
        assertNull(coordinator.redoStack.firstOrNull())
    }

    // ------------------------------------------------------------------
    // TASK-013C D-18: all-keyframes curve editor
    // ------------------------------------------------------------------

    private fun animatedCurve(vararg points: Pair<Long, Float>): KeyframeCurve<Float> =
        KeyframeCurve(points.map { (us, value) -> Keyframe(us, value, Easing.Linear) })

    private fun clipFixture(): ClipNode = demoProjectState().activeComposition().clips.getValue("Winter Olympics")

    private fun unionGraph(radiusKeyframes: Int = 0): NodeGraph {
        val radiusChannel =
            if (radiusKeyframes > 0) {
                ParamChannel.animated(
                    KeyframeCurve(
                        (0 until radiusKeyframes).map { index ->
                            Keyframe(index * 100_000L, index.toFloat(), Easing.Linear)
                        },
                    ),
                )
            } else {
                ParamChannel.constant(0.2f)
            }
        val entries = linkedMapOf<String, GraphNode>()
        entries[NodeSchemaIds.GROUP_INPUT] = GraphNode(NodeSchemaIds.GROUP_INPUT, NodeSchemaIds.GROUP_INPUT)
        entries["color"] =
            GraphNode(
                nodeId = "color",
                schemaId = "kinetix.color-suite",
                params = persistentMapOf("contrast" to ParamChannel.constant(1.15f)),
            )
        entries["blur"] =
            GraphNode(nodeId = "blur", schemaId = "kinetix.blur", params = persistentMapOf("radius" to radiusChannel))
        entries["corner"] = GraphNode(nodeId = "corner", schemaId = "kinetix.corner-pin")
        entries[NodeSchemaIds.GROUP_OUTPUT] = GraphNode(NodeSchemaIds.GROUP_OUTPUT, NodeSchemaIds.GROUP_OUTPUT)
        return NodeGraph(nodes = entries.toPersistentHashMap())
    }

    @Test
    fun listEditableParamsUnionsAuthoredAndCatalogChannelsWithCounts() {
        val targets = CurveGraphBinding.listEditableParams(unionGraph(radiusKeyframes = 3))
        val colorTargets = targets.filter { it.nodeId == "color" }
        // Authored channel survives...
        assertNotNull(colorTargets.firstOrNull { it.paramKey == "contrast" })
        // ...and never hides the remaining catalog channels (Float + Color4f components).
        assertTrue(colorTargets.any { it.paramKey == "exposure" })
        assertTrue(colorTargets.any { it.paramKey == "lift.r" })
        assertTrue(colorTargets.any { it.paramKey == "lift.a" })
        // Vec2 expansion for corner-pin.
        assertTrue(targets.any { it.nodeId == "corner" && it.paramKey == "topLeft.x" })
        assertTrue(targets.any { it.nodeId == "corner" && it.paramKey == "topLeft.y" })
        // Live keyframe counts from the authored ParamChannel.
        assertEquals(3, targets.first { it.nodeId == "blur" && it.paramKey == "radius" }.keyframeCount)
        // catalogFloatDefault resolves non-FloatParam defaults (Color4f alpha defaults to 1f).
        val alphaTarget = targets.first { it.nodeId == "color" && it.paramKey == "lift.a" }
        val seeded = CurveGraphBinding.resolveValueCurve(unionGraph(), alphaTarget, clipDurationUs = 2_000_000L)
        assertEquals(1f, seeded.keyframes.first().value)
        assertEquals(1f, seeded.keyframes.last().value)
    }

    @Test
    fun listAllClipTargetsSurfacesTransformFxAudioAndSpeed() {
        val clip =
            clipFixture().copy(
                audio =
                    ClipAudioSpec(
                        volumeCurve = animatedCurve(0L to -3f, 500_000L to 0f),
                        panCurve = animatedCurve(0L to -0.5f, 500_000L to 0.5f),
                    ),
                timeRemap = TimeRemapSpec.VelocityBezierCurve(animatedCurve(0L to 1f, 500_000L to 2f)),
            )
        val targets = CurveGraphBinding.listAllClipTargets(clip, unionGraph())
        assertTrue(targets.any { it.kind == CurveTargetKind.TRANSFORM_CHANNEL && it.label == "Position X" })
        assertTrue(targets.any { it.kind == CurveTargetKind.NODE_PARAM && it.label == "Blur · radius" })
        assertTrue(targets.any { it.kind == CurveTargetKind.AUDIO_CHANNEL && it.label == "Audio · Volume" })
        assertTrue(targets.any { it.kind == CurveTargetKind.AUDIO_CHANNEL && it.label == "Audio · Pan" })
        assertTrue(targets.any { it.kind == CurveTargetKind.SPEED_CHANNEL && it.label == "Speed · Rate" })
    }

    @Test
    fun keyframedChannelsSortFirstAndFormatBadges() {
        val targets = CurveGraphBinding.listAllClipTargets(clipFixture(), unionGraph(radiusKeyframes = 3))
        val first = targets.first()
        assertEquals("Blur · radius", first.label)
        assertEquals(3, first.keyframeCount)
        assertEquals("Blur · radius (3)", CurveGraphBinding.formatParamChipLabel(first))
        val firstZero = targets.indexOfFirst { it.keyframeCount == 0 }
        assertTrue(firstZero > 0)
        assertTrue(targets.drop(firstZero).all { it.keyframeCount == 0 })
        assertEquals("Position X", CurveGraphBinding.formatParamChipLabel(targets.first { it.label == "Position X" }))
    }

    @Test
    fun keyframedOnlyFiltersStrictlyToAuthoredChannels() {
        val clip =
            clipFixture().copy(
                timeRemap = TimeRemapSpec.VelocityBezierCurve(animatedCurve(0L to 1f, 500_000L to 2f)),
            )
        val all = CurveGraphBinding.listAllClipTargets(clip, unionGraph(radiusKeyframes = 3))
        val filtered = CurveGraphBinding.listAllClipTargets(clip, unionGraph(radiusKeyframes = 3), keyframedOnly = true)
        assertTrue(filtered.isNotEmpty())
        assertTrue(filtered.all { it.keyframeCount >= 1 })
        assertEquals(all.count { it.keyframeCount >= 1 }, filtered.size)
    }

    @Test
    fun resolveAutoSelectedTargetPreservesExplicitZeroKeyframeSelection() {
        val targets = CurveGraphBinding.listAllClipTargets(clipFixture(), unionGraph(radiusKeyframes = 3))
        val keyframed = targets.first { it.keyframeCount >= 1 }
        val zero = targets.first { it.keyframeCount == 0 }
        // Null selection, clip switch and stale (removed-node) targets auto-select the first keyframed channel.
        assertEquals(keyframed, CurveGraphBinding.resolveAutoSelectedTarget(targets, null))
        assertEquals(keyframed, CurveGraphBinding.resolveAutoSelectedTarget(targets, zero, isClipSwitch = true))
        val stale = zero.copy(nodeId = "removed-node")
        assertEquals(keyframed, CurveGraphBinding.resolveAutoSelectedTarget(targets, stale))
        // Explicit user selection of a 0-keyframe chip is preserved.
        assertEquals(zero, CurveGraphBinding.resolveAutoSelectedTarget(targets, zero))
        // No keyframed channels -> first target.
        val flat = targets.map { it.copy(keyframeCount = 0) }
        assertEquals(flat.first(), CurveGraphBinding.resolveAutoSelectedTarget(flat, null))
    }

    @Test
    fun audioCurveCommitRoundTripsThroughCoordinatorUndoRedoAndLock() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        val persists = mutableListOf<String>()
        coordinator.onPersist = { _, message -> persists += message }
        val clipId = "Winter Olympics"
        val clip = coordinator.demoState.activeComposition().clips.getValue(clipId)
        val seeded = CurveGraphBinding.resolveAudioCurve(clip.audio, AudioCurveKeys.VOLUME_DB, clip.durationUs)
        assertEquals(clip.audio.volumeDb, seeded.keyframes.first().value)
        val curve = animatedCurve(0L to -6f, 1_000_000L to 3f)
        coordinator.updateClipAudioCurve(clipId, AudioCurveKeys.VOLUME_DB, curve)
        assertEquals(listOf("audio curve saved"), persists)
        assertTrue(coordinator.canUndo)
        assertEquals(curve, coordinator.demoState.activeComposition().clips.getValue(clipId).audio.volumeCurve)
        // The pure commit matches the coordinator result exactly.
        val committed = CurveGraphBinding.commitAudioCurve(demoProjectState(), clipId, AudioCurveKeys.VOLUME_DB, curve)
        assertEquals(curve, committed.activeComposition().clips.getValue(clipId).audio.volumeCurve)
        coordinator.undo()
        assertNull(coordinator.demoState.activeComposition().clips.getValue(clipId).audio.volumeCurve)
        coordinator.redo()
        assertEquals(curve, coordinator.demoState.activeComposition().clips.getValue(clipId).audio.volumeCurve)
        // Locked track: no further undo entry, no persist, no mutation.
        coordinator.toggleTrackLock(clip.trackId)
        val depth = coordinator.undoStackDepth
        val persistedBefore = persists.size
        coordinator.updateClipAudioCurve(clipId, AudioCurveKeys.PAN, animatedCurve(0L to -0.25f, 1_000_000L to 0.25f))
        assertEquals(depth, coordinator.undoStackDepth)
        assertEquals(persistedBefore, persists.size)
        assertNull(coordinator.demoState.activeComposition().clips.getValue(clipId).audio.panCurve)
    }

    @Test
    fun overrideKeyForAudioAndSpeedChannels() {
        val clip = clipFixture()
        val volume = CurveGraphBinding.listAudioTargets(clip).first { it.paramKey == AudioCurveKeys.VOLUME_DB }
        assertEquals(OverrideKey(clip.clipId, AudioCurveKeys.VOLUME_DB), CurveGraphBinding.overrideKeyFor(volume))
        val speed = CurveGraphBinding.listSpeedTarget(clip)
        assertEquals(OverrideKey(clip.clipId, SPEED_CURVE_PARAM_KEY), CurveGraphBinding.overrideKeyFor(speed))
    }
}

class CurveGraphBindingP0BTest {
    @org.junit.Test fun transformTargetsAndOverrideKeys() {
        val targets = CurveGraphBinding.listTransformTargets("clip1")
        org.junit.Assert.assertEquals(8, targets.size)
        val rot = targets.first { it.paramKey == "rotationDeg" }
        org.junit.Assert.assertEquals("transform.rotation.z", CurveGraphBinding.overrideKeyFor(rot).propertyPath)
        val op = targets.first { it.paramKey == "opacity" }
        org.junit.Assert.assertEquals("transform.opacity", CurveGraphBinding.overrideKeyFor(op).propertyPath)
        org.junit.Assert.assertEquals(com.kinetix3d.render.ClipTransformMath.PROP_OPACITY, "transform.opacity")
    }

    @org.junit.Test fun applyEasingToSegmentIsolation() {
        val curve =
            com.kinetix3d.model.KeyframeCurve(
                listOf(
                    com.kinetix3d.model.Keyframe(0L, 0f, com.kinetix3d.model.Easing.Linear),
                    com.kinetix3d.model.Keyframe(1_000_000L, 1f, com.kinetix3d.model.Easing.Linear),
                    com.kinetix3d.model.Keyframe(2_000_000L, 2f, com.kinetix3d.model.Easing.Linear),
                ),
            )
        val snap =
            com.kinetix3d.model.Easing
                .CubicBezier(0.19f, 1f, 0.22f, 1f)
        val out = CurveGraphBinding.applyEasingToSegment(curve, 0, snap)
        org.junit.Assert.assertEquals(snap, out.segmentEasing(0))
        org.junit.Assert.assertEquals(com.kinetix3d.model.Easing.Linear, out.segmentEasing(1))
        val reset = CurveGraphBinding.applyEasingToSegment(out, 0, com.kinetix3d.model.Easing.Linear)
        org.junit.Assert.assertEquals(com.kinetix3d.model.Easing.Linear, reset.segmentEasing(0))
    }

    @org.junit.Test fun resolveTransformCurveSeedsStatic() {
        val tb =
            com.kinetix3d.model.TransformBlock(
                position = com.kinetix3d.model.Vec3(0.25f, -0.5f, 0f),
                opacity = 0.75f,
            )
        val c = CurveGraphBinding.resolveTransformCurve(tb, "posX", 3_000_000L)
        org.junit.Assert.assertEquals(0.25f, c.keyframes[0].value, 0.001f)
        val oc = CurveGraphBinding.resolveTransformCurve(tb, "opacity", 3_000_000L)
        org.junit.Assert.assertEquals(0.75f, oc.keyframes[0].value, 0.001f)
    }
}
