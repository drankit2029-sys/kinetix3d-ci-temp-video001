package com.kinetix3d.ui

import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.TopoSortResult
import com.kinetix3d.ui.state.TimelineEditCoordinator
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Stage3DAndParticlesGraphBindingTest {
    private fun graphWithStageNode(): NodeGraph {
        val stage =
            GraphNode(
                nodeId = "my-stage",
                schemaId = Stage3DAndSimSchemas.STAGE3D_ID,
                inputs = persistentMapOf("clipSource" to NodeInput.FromNode(NodeSchemaIds.GROUP_INPUT)),
                params =
                    persistentMapOf(
                        "orbitYaw" to ParamChannel.constant(30f),
                        "orbitPitch" to ParamChannel.constant(-10f),
                        "dolly" to ParamChannel.constant(2.5f),
                        "fov" to ParamChannel.constant(50f),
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

    private fun stageState(): Stage3DInspectorState =
        Stage3DInspectorState(
            fovDeg = 55f,
            nearPlane = 0.25f,
            farPlane = 250f,
            aperture = 4f,
            keyLight = 1.25f,
            fillLight = 0.5f,
            rimLight = 0.75f,
            autoIbl = true,
            wboitEnabled = true,
            iblIntensity = 1.25f,
        )

    @Test
    fun upsertStage3DInsertsBeforeGroupOutputAndRoundTrips() {
        val graph = NodeGraph.passthrough()
        assertEquals(DEFAULT_STAGE3D_NODE_ID, Stage3DAndParticlesGraphBinding.findStage3DNodeId(graph))

        val updated = Stage3DAndParticlesGraphBinding.upsertStage3DNode(graph, stageState(), isTier3 = false)
        val node = updated.nodes[DEFAULT_STAGE3D_NODE_ID]
        assertNotNull(node)
        assertEquals(Stage3DAndSimSchemas.STAGE3D_ID, node.schemaId)
        assertEquals("wboit", node.modeId)

        val out = updated.nodes.getValue(NodeSchemaIds.GROUP_OUTPUT)
        assertEquals(
            NodeInput.FromNode(DEFAULT_STAGE3D_NODE_ID),
            out.inputs.getValue("clipSource"),
        )
        assertEquals(
            NodeInput.FromNode(NodeSchemaIds.GROUP_INPUT),
            node.inputs.getValue("clipSource"),
        )
        assertTrue(updated.topoSort() is TopoSortResult.Success, "topo: ${updated.topoSort()}")
        assertEquals(DEFAULT_STAGE3D_NODE_ID, Stage3DAndParticlesGraphBinding.findStage3DNodeId(updated))
        assertEquals(stageState(), Stage3DAndParticlesGraphBinding.readStage3DState(updated))
    }

    @Test
    fun upsertStage3DPreservesOrbitChannelsAndRespectsTier3() {
        val existing = graphWithStageNode()
        assertEquals("my-stage", Stage3DAndParticlesGraphBinding.findStage3DNodeId(existing))

        val tier3 =
            Stage3DAndParticlesGraphBinding.upsertStage3DNode(existing, stageState(), isTier3 = true)
        val node = tier3.nodes.getValue("my-stage")
        assertEquals("opaque", node.modeId)
        assertEquals(30f, node.params.getValue("orbitYaw").value)
        assertEquals(-10f, node.params.getValue("orbitPitch").value)
        assertEquals(2.5f, node.params.getValue("dolly").value)
        assertEquals(
            NodeInput.FromNode(NodeSchemaIds.GROUP_INPUT),
            node.inputs.getValue("clipSource"),
            "existing inputs must be preserved",
        )
        assertEquals(0f, node.params.getValue("transparencyMode").value)
        assertEquals(55f, node.params.getValue("fov").value)
        assertTrue(tier3.topoSort() is TopoSortResult.Success)

        val tier1 =
            Stage3DAndParticlesGraphBinding.upsertStage3DNode(existing, stageState(), isTier3 = false)
        assertEquals("wboit", tier1.nodes.getValue("my-stage").modeId)
        assertEquals(
            2f,
            tier1.nodes
                .getValue("my-stage")
                .params
                .getValue("transparencyMode")
                .value,
        )
    }

    @Test
    fun stage3DOverridesMatchExecutorKeysAndSanitizeNaN() {
        val overrides =
            Stage3DAndParticlesGraphBinding.buildStage3DOverrides("stage3d-main", stageState(), isTier3 = false)
        assertEquals(55f, overrides.getValue(OverrideKey("stage3d-main", "fov")))
        assertEquals(1.25f, overrides.getValue(OverrideKey("stage3d-main", "iblIntensity")))
        assertEquals(2f, overrides.getValue(OverrideKey("stage3d-main", "transparencyMode")))

        val manual =
            Stage3DAndParticlesGraphBinding.buildStage3DOverrides(
                "stage3d-main",
                stageState().copy(autoIbl = false),
                isTier3 = true,
            )
        // TASK-P0D §2.3: manual IBL is decoupled from autoIbl (stays 1.25f).
        assertEquals(1.25f, manual.getValue(OverrideKey("stage3d-main", "iblIntensity")))
        assertEquals(0f, manual.getValue(OverrideKey("stage3d-main", "transparencyMode")))
        // All 12 live-drag keys are emitted with worker checks.
        val expectedKeys =
            setOf(
                "fov",
                "iblIntensity",
                "transparencyMode",
                "nearPlane",
                "farPlane",
                "aperture",
                "keyLight",
                "fillLight",
                "rimLight",
                "autoIbl",
                "iblProbeMode",
                "focusDistance",
            )
        assertEquals(expectedKeys, overrides.keys.map { it.propertyPath }.toSet())

        val nan =
            Stage3DAndParticlesGraphBinding.buildStage3DOverrides(
                "stage3d-main",
                stageState().copy(fovDeg = Float.NaN, keyLight = Float.POSITIVE_INFINITY),
                isTier3 = false,
            )
        assertTrue(nan.values.all { it.isFinite() }, "overrides must be finite: $nan")
        assertEquals(45f, nan.getValue(OverrideKey("stage3d-main", "fov")))
        assertEquals(1.25f, nan.getValue(OverrideKey("stage3d-main", "iblIntensity")))
    }

    @Test
    fun stage3DAutoIblOffPersistsManualIblAndPreservesKeyLight() {
        // TASK-P0D §2.3: autoIbl = false keeps the manual studio IBL multiplier
        // (1.25f) while "keyLight" preserves the slider position (2.5f).
        val manual = stageState().copy(autoIbl = false, keyLight = 2.5f)
        val updated =
            Stage3DAndParticlesGraphBinding.upsertStage3DNode(NodeGraph.passthrough(), manual, isTier3 = false)
        val node = updated.nodes.getValue(DEFAULT_STAGE3D_NODE_ID)
        assertEquals(1.25f, node.params.getValue("iblIntensity").value)
        assertEquals(2.5f, node.params.getValue("keyLight").value)

        val restored = Stage3DAndParticlesGraphBinding.readStage3DState(updated)
        assertEquals(false, restored.autoIbl)
        assertEquals(2.5f, restored.keyLight)

        // Legacy graphs without "keyLight" fall back to "iblIntensity".
        val base = graphWithStageNode()
        val legacyNode =
            base.nodes
                .getValue("my-stage")
                .copy(
                    params =
                        base.nodes
                            .getValue(
                                "my-stage",
                            ).params
                            .putting("iblIntensity", ParamChannel.constant(1.75f)),
                )
        val legacy = base.copy(nodes = base.nodes.putting("my-stage", legacyNode))
        assertEquals(1.75f, Stage3DAndParticlesGraphBinding.readStage3DState(legacy).keyLight)
    }

    @Test
    fun stage3DModelUriPersistsInInputsAndClears() {
        val withUri =
            Stage3DAndParticlesGraphBinding.upsertStage3DNode(
                NodeGraph.passthrough(),
                stageState(),
                isTier3 = false,
                modelUri = "/data/models/abc.glb",
            )
        assertEquals("/data/models/abc.glb", Stage3DAndParticlesGraphBinding.readStage3DModelUri(withUri))
        val node = withUri.nodes.getValue(DEFAULT_STAGE3D_NODE_ID)
        assertEquals(NodeInput.Literal("/data/models/abc.glb"), node.inputs.getValue("modelUri"))

        val cleared =
            Stage3DAndParticlesGraphBinding.upsertStage3DNode(
                withUri,
                stageState(),
                isTier3 = false,
                clearModelUri = true,
            )
        assertNull(Stage3DAndParticlesGraphBinding.readStage3DModelUri(cleared))
        assertTrue(cleared.topoSort() is TopoSortResult.Success)
    }

    @Test
    fun particlesPersistPreviewAndExportCapsOnTier3() {
        // FIX-005 §0.2.2: "count" <= particlePreviewCap(true), "exportCount" <= cap.
        val big = particlesState().copy(emitterRate = 1_000f, lifetimeSec = 10f)
        val updated =
            Stage3DAndParticlesGraphBinding.upsertParticles3DNode(NodeGraph.passthrough(), big, isTier3 = true)
        val node = updated.nodes.getValue(DEFAULT_PARTICLES3D_NODE_ID)
        val preview = node.params.getValue("count").value
        val export = node.params.getValue("exportCount").value
        assertTrue(preview <= particlePreviewCap(true).toFloat(), "preview $preview over cap")
        assertTrue(export <= particleExportCap(true).toFloat(), "export $export over cap")
        assertEquals(2_000f, preview)
        assertEquals(8_000f, export)
    }

    private fun particlesState(): Particles3DPhysicsState =
        Particles3DPhysicsState(
            emitterRate = 200f,
            velocity = 3f,
            lifetimeSec = 3.5f,
            gravity = -9.8f,
            turbulence = 0.5f,
            groundCollider = true,
            sphereCollider = true,
        )

    @Test
    fun upsertParticlesInsertsSignInvertsGravityAndRoundTrips() {
        val graph = NodeGraph.passthrough()
        assertEquals(
            DEFAULT_PARTICLES3D_NODE_ID,
            Stage3DAndParticlesGraphBinding.findParticles3DNodeId(graph),
        )

        val updated =
            Stage3DAndParticlesGraphBinding.upsertParticles3DNode(graph, particlesState(), isTier3 = false)
        val node = updated.nodes[DEFAULT_PARTICLES3D_NODE_ID]
        assertNotNull(node)
        assertEquals(Stage3DAndSimSchemas.PARTICLES3D_ID, node.schemaId)

        val out = updated.nodes.getValue(NodeSchemaIds.GROUP_OUTPUT)
        assertEquals(
            NodeInput.FromNode(DEFAULT_PARTICLES3D_NODE_ID),
            out.inputs.getValue("clipSource"),
        )
        assertTrue(updated.topoSort() is TopoSortResult.Success, "topo: ${updated.topoSort()}")

        // DagRenderExecutor negates the stored gravity param (line 1033):
        // state gravity -9.8 must persist as +9.8 and read back as -9.8.
        assertEquals(9.8f, node.params.getValue("gravity").value)
        assertEquals(0.5f, node.params.getValue("restitution").value)
        assertEquals(0.85f, node.params.getValue("floorY").value)
        // 200/s * 3.5 s = 700 live particles, under the Tier-1 caps.
        assertEquals(700f, node.params.getValue("count").value)
        assertEquals(700f, node.params.getValue("exportCount").value)
        assertEquals(particlesState(), Stage3DAndParticlesGraphBinding.readParticles3DState(updated))
    }

    @Test
    fun particlesOverridesClampPreviewAndSanitizeNaN() {
        val big = particlesState().copy(emitterRate = 1_000f, lifetimeSec = 10f)
        val tier3 =
            Stage3DAndParticlesGraphBinding.buildParticles3DOverrides("p", big, isTier3 = true)
        assertEquals(2_000f, tier3.getValue(OverrideKey("p", "count")))
        assertEquals(9.8f, tier3.getValue(OverrideKey("p", "gravity")))
        assertEquals(0.5f, tier3.getValue(OverrideKey("p", "turbulence")))

        val tier1 =
            Stage3DAndParticlesGraphBinding.buildParticles3DOverrides("p", big, isTier3 = false)
        assertEquals(10_000f, tier1.getValue(OverrideKey("p", "count")))

        // FIX-005: persisted "count" is capped at the Tier-3 preview cap (2_000)
        // and "exportCount" at the Tier-3 export cap (8_000).
        val persisted =
            Stage3DAndParticlesGraphBinding.upsertParticles3DNode(NodeGraph.passthrough(), big, isTier3 = true)
        assertEquals(
            2_000f,
            persisted.nodes
                .getValue(DEFAULT_PARTICLES3D_NODE_ID)
                .params
                .getValue("count")
                .value,
        )
        assertEquals(
            8_000f,
            persisted.nodes
                .getValue(DEFAULT_PARTICLES3D_NODE_ID)
                .params
                .getValue("exportCount")
                .value,
        )

        val noGround =
            Stage3DAndParticlesGraphBinding.buildParticles3DOverrides(
                "p",
                particlesState().copy(groundCollider = false),
                isTier3 = false,
            )
        assertEquals(0f, noGround.getValue(OverrideKey("p", "restitution")))
        assertEquals(1.0f, noGround.getValue(OverrideKey("p", "floorY")))

        val nan =
            Stage3DAndParticlesGraphBinding.buildParticles3DOverrides(
                "p",
                particlesState().copy(
                    emitterRate = Float.NaN,
                    lifetimeSec = Float.NaN,
                    gravity = Float.NaN,
                    turbulence = Float.POSITIVE_INFINITY,
                ),
                isTier3 = false,
            )
        assertTrue(nan.values.all { it.isFinite() }, "overrides must be finite: $nan")
        // Sanitized to defaults: 120/s * 2.5 s = 300 estimated live particles.
        assertEquals(300f, nan.getValue(OverrideKey("p", "count")))
        assertEquals(9.8f, nan.getValue(OverrideKey("p", "gravity")))
    }

    @Test
    fun upsertParticlesPreservesUnmanagedParams() {
        val withSeed =
            Stage3DAndParticlesGraphBinding.upsertParticles3DNode(
                NodeGraph.passthrough(),
                particlesState(),
                isTier3 = false,
            )
        val seededNode =
            withSeed.nodes
                .getValue(DEFAULT_PARTICLES3D_NODE_ID)
                .copy(
                    params =
                        withSeed.nodes
                            .getValue(
                                DEFAULT_PARTICLES3D_NODE_ID,
                            ).params
                            .putting("seed", ParamChannel.constant(42f)),
                )
        val seeded =
            withSeed.copy(nodes = withSeed.nodes.putting(DEFAULT_PARTICLES3D_NODE_ID, seededNode))

        val updated =
            Stage3DAndParticlesGraphBinding.upsertParticles3DNode(seeded, particlesState(), isTier3 = true)
        assertEquals(
            42f,
            updated.nodes
                .getValue(DEFAULT_PARTICLES3D_NODE_ID)
                .params
                .getValue("seed")
                .value,
        )
        assertTrue(updated.topoSort() is TopoSortResult.Success)
    }

    @Test
    fun updateClipNodeGraphRecordsOneUndoPersistsAndFiresUndoRedo() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        val persists = mutableListOf<String>()
        val restored = mutableListOf<com.kinetix3d.model.ProjectState>()
        coordinator.onPersist = { _, message -> persists += message }
        coordinator.onUndoRedo = { restored += it }
        val clipId = "Winter Olympics"
        val committedGraph =
            Stage3DAndParticlesGraphBinding.upsertStage3DNode(NodeGraph.passthrough(), stageState(), isTier3 = false)

        coordinator.updateClipNodeGraph(clipId, committedGraph, "stage3d saved")
        assertEquals(listOf("stage3d saved"), persists)
        assertEquals(1, coordinator.undoStack.size)
        assertEquals(
            committedGraph,
            coordinator.demoState
                .activeComposition()
                .clips
                .getValue(clipId)
                .nodeGraph,
        )
        assertTrue(restored.isEmpty(), "commit must not fire onUndoRedo")

        coordinator.undo()
        assertEquals(1, restored.size)
        assertEquals(
            NodeGraph.passthrough(),
            restored
                .last()
                .activeComposition()
                .clips
                .getValue(clipId)
                .nodeGraph,
        )
        assertEquals("undo saved", persists.last())

        coordinator.redo()
        assertEquals(2, restored.size)
        assertEquals(
            committedGraph,
            restored
                .last()
                .activeComposition()
                .clips
                .getValue(clipId)
                .nodeGraph,
        )
        assertEquals("redo saved", persists.last())

        // Unknown / blank clip ids are no-ops (no undo entry, no persist).
        val undoDepth = coordinator.undoStack.size
        coordinator.updateClipNodeGraph("", committedGraph, "stage3d saved")
        coordinator.updateClipNodeGraph("missing-clip", committedGraph, "stage3d saved")
        assertEquals(undoDepth, coordinator.undoStack.size)
    }

    @Test
    fun undoToEmptyGraphResolvesToNullLikeAppWiring() {
        // Mirrors the KinetixStudioApp onUndoRedo resolution: an empty restored
        // clip graph maps to null so upserted nodes are cleanly removed.
        val base = demoProjectState()
        val comp = base.activeComposition()
        val clipId = "Winter Olympics"
        val emptiedClip = comp.clips.getValue(clipId).copy(nodeGraph = NodeGraph())
        val emptiedState =
            base.copy(
                compositions =
                    base.compositions.putting(
                        comp.compositionId,
                        comp.copy(clips = comp.clips.putting(clipId, emptiedClip)),
                    ),
            )
        val coordinator = TimelineEditCoordinator(emptiedState)
        var resolved: NodeGraph? = NodeGraph.passthrough()
        coordinator.onUndoRedo = { restoredState ->
            val restoredClip = restoredState.activeComposition().clips[clipId]
            resolved = restoredClip?.nodeGraph?.takeIf { it.nodes.isNotEmpty() }
        }
        val committedGraph =
            Stage3DAndParticlesGraphBinding.upsertStage3DNode(NodeGraph.passthrough(), stageState(), isTier3 = false)
        coordinator.updateClipNodeGraph(clipId, committedGraph, "stage3d saved")
        assertEquals(
            committedGraph,
            resolved?.let {
                coordinator.demoState
                    .activeComposition()
                    .clips
                    .getValue(clipId)
                    .nodeGraph
            },
        )

        coordinator.undo()
        assertNull(resolved, "undo to an empty graph must resolve to null")
    }
}
