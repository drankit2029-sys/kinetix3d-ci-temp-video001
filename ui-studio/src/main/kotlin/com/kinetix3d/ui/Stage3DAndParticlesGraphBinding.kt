/*
 * Kinetix3D Studio — :ui-studio
 * Pure-JVM binding between the 3D stage / particles inspectors and the real
 * NodeGraph: exact `kinetix.stage3d` / `kinetix.particles3d` upserts, reads
 * back into the hoisted inspector states, and live transient override maps
 * whose keys match what DagRenderExecutor reads via ctx.param(...).
 * Zero Compose/Android imports so this is unit-testable on the JVM.
 */

package com.kinetix3d.ui

import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.HardwareTier
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.KinetixOperatorSchema
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.ParamChannelSource
import com.kinetix3d.model.ProceduralPointSystem
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.render.demoClipGraph
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentMapOf

/** Default node id for the upserted `kinetix.stage3d` node. */
const val DEFAULT_STAGE3D_NODE_ID = "stage3d-main"

/** Default node id for the upserted `kinetix.particles3d` node. */
const val DEFAULT_PARTICLES3D_NODE_ID = "particles3d-main"

/** Canonical node id for the v1.5 procedural point-distribution node. */
const val DEFAULT_DISTRIBUTE_POINTS_NODE_ID = "v15-distribute-points-main"

/** Canonical node id for the v1.5 `Instance on Points` node (rendered in Step 6.2). */
const val DEFAULT_INSTANCE_ON_POINTS_NODE_ID = "v15-instance-on-points-main"

/** Canonical node id for the v1.5 `Simulation Zone` node (rendered in Step 6.2). */
const val DEFAULT_SIMULATION_ZONE_NODE_ID = "v15-simulation-zone-main"

object Stage3DAndParticlesGraphBinding {
    // ---------------- kinetix.stage3d ----------------

    /** Existing stage3d node id, or [DEFAULT_STAGE3D_NODE_ID] when absent. */
    fun findStage3DNodeId(graph: NodeGraph): String =
        graph.nodes.values
            .firstOrNull { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID }
            ?.nodeId ?: DEFAULT_STAGE3D_NODE_ID

    /** Reads the stage3d inspector state from the node's params (defaults when absent). */
    fun readStage3DState(graph: NodeGraph): Stage3DInspectorState {
        val defaults = Stage3DInspectorState()
        val node = graph.nodes.values.firstOrNull { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID } ?: return defaults
        val params = node.params
        // FIX-005: "keyLight" preserves the slider position when Auto-IBL is off;
        // fall back to the legacy "iblIntensity" param for graphs persisted pre-FIX-005.
        val storedKeyLight = params["keyLight"]
        val keyLight =
            if (storedKeyLight != null && storedKeyLight.value.isFinite()) {
                storedKeyLight.value
            } else {
                finiteParam(params, "iblIntensity", defaults.keyLight)
            }
        val storedIbl = params["iblIntensity"]
        val iblIntensity =
            if (storedIbl != null && storedIbl.value.isFinite()) {
                storedIbl.value.coerceIn(0f, 4f)
            } else {
                defaults.iblIntensity
            }
        // TASK-059: finite, ordered clip planes (near >= 0.01, far >= near + 0.1).
        val safeNear = finiteParam(params, "nearPlane", defaults.nearPlane).coerceIn(0.01f, 1_000_000f)
        val safeFar = finiteParam(params, "farPlane", defaults.farPlane).coerceAtLeast(safeNear + 0.1f)
        // TASK-060: Float-encoded probe mode (>= 0.5 => SH-L2 cubemap) + Bokeh focus distance.
        val iblProbeMode =
            if (finiteParam(params, "iblProbeMode", 0f) >= 0.5f) IBL_PROBE_SH_L2 else IBL_PROBE_SCALAR
        val focusDistance =
            finiteParam(params, "focusDistance", defaults.focusDistance).coerceIn(0.2f, 100f)
        return Stage3DInspectorState(
            iblIntensity = iblIntensity,
            fovDeg = finiteParam(params, "fov", defaults.fovDeg).coerceIn(1f, 179f),
            nearPlane = safeNear,
            farPlane = safeFar,
            aperture = finiteParam(params, "aperture", defaults.aperture),
            keyLight = keyLight,
            fillLight = finiteParam(params, "fillLight", defaults.fillLight),
            rimLight = finiteParam(params, "rimLight", defaults.rimLight),
            autoIbl = finiteParam(params, "autoIbl", if (defaults.autoIbl) 1f else 0f) != 0f,
            wboitEnabled =
                finiteParam(
                    params,
                    "transparencyMode",
                    if (defaults.wboitEnabled) 2f else 0f,
                ).toInt() == 2,
            iblProbeMode = iblProbeMode,
            focusDistance = focusDistance,
        )
    }

    /**
     * Live transient overrides for ALL 12 Stage3D keys DagRenderExecutor reads
     * (TASK-P0D §2.3, TASK-060). iblIntensity is decoupled from autoIbl: the manual
     * studio IBL multiplier is emitted verbatim so softbox IBL stays on when
     * autoIbl=false.
     */
    fun buildStage3DOverrides(
        nodeId: String,
        state: Stage3DInspectorState,
        isTier3: Boolean,
    ): Map<OverrideKey, Float> {
        val defaults = Stage3DInspectorState()
        // TASK-059: finite, ordered clip planes (near >= 0.01, far >= near + 0.1).
        val safeNear = sanitize(state.nearPlane, defaults.nearPlane).coerceIn(0.01f, 1_000_000f)
        val safeFar = sanitize(state.farPlane, defaults.farPlane).coerceAtLeast(safeNear + 0.1f)
        return mapOf(
            OverrideKey(nodeId, "fov") to sanitize(state.fovDeg, defaults.fovDeg).coerceIn(1f, 179f),
            OverrideKey(nodeId, "iblIntensity") to sanitize(state.iblIntensity, defaults.iblIntensity).coerceIn(0f, 4f),
            OverrideKey(nodeId, "transparencyMode") to if (state.wboitEnabled && !isTier3) 2f else 0f,
            OverrideKey(nodeId, "nearPlane") to safeNear,
            OverrideKey(nodeId, "farPlane") to safeFar,
            OverrideKey(nodeId, "aperture") to sanitize(state.aperture, defaults.aperture),
            OverrideKey(nodeId, "keyLight") to sanitize(state.keyLight, defaults.keyLight).coerceIn(0f, 4f),
            OverrideKey(nodeId, "fillLight") to sanitize(state.fillLight, defaults.fillLight).coerceIn(0f, 4f),
            OverrideKey(nodeId, "rimLight") to sanitize(state.rimLight, defaults.rimLight).coerceIn(0f, 4f),
            OverrideKey(nodeId, "autoIbl") to if (state.autoIbl) 1f else 0f,
            OverrideKey(nodeId, "iblProbeMode") to if (state.iblProbeMode == IBL_PROBE_SH_L2) 1f else 0f,
            OverrideKey(nodeId, "focusDistance") to
                sanitize(state.focusDistance, defaults.focusDistance).coerceIn(0.2f, 100f),
        )
    }

    /** Persisted GLB path from `inputs["modelUri"]`, or null for the procedural mesh. */
    fun readStage3DModelUri(graph: NodeGraph): String? {
        val node = graph.nodes.values.firstOrNull { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID } ?: return null
        return (node.inputs["modelUri"] as? NodeInput.Literal)?.value?.takeIf { it.isNotBlank() }
    }

    /**
     * Convenience helper: sets (or, when [modelUri] is null, clears) the
     * stage3d `modelUri` input, seeding [demoClipGraph] for an empty graph so
     * freshly imported V1 clips always produce a valid topo-sorted graph.
     * Existing camera params are preserved via [readStage3DState].
     */
    fun setStage3DModelUri(
        graph: NodeGraph,
        modelUri: String?,
        isTier3: Boolean = false,
    ): NodeGraph {
        val safeGraph = if (graph.nodes.containsKey(graph.outputNodeId)) graph else demoClipGraph()
        return upsertStage3DNode(
            safeGraph,
            readStage3DState(safeGraph),
            isTier3,
            modelUri = modelUri,
            clearModelUri = modelUri == null,
        )
    }

    /**
     * Updates the existing stage3d node's params (preserving orbit/dolly
     * channels and inputs) or inserts [DEFAULT_STAGE3D_NODE_ID] before
     * GROUP_OUTPUT on "clipSource".
     */
    fun upsertStage3DNode(
        graph: NodeGraph,
        state: Stage3DInspectorState,
        isTier3: Boolean,
        modelUri: String? = null,
        clearModelUri: Boolean = false,
    ): NodeGraph {
        val defaults = Stage3DInspectorState()
        val keyLight = sanitize(state.keyLight, defaults.keyLight).coerceIn(0f, 4f)
        val modeId = if (state.wboitEnabled && !isTier3) "wboit" else "opaque"
        // TASK-059: finite, ordered clip planes (near >= 0.01, far >= near + 0.1).
        val safeNear = sanitize(state.nearPlane, defaults.nearPlane).coerceIn(0.01f, 1_000_000f)
        val safeFar = sanitize(state.farPlane, defaults.farPlane).coerceAtLeast(safeNear + 0.1f)
        val managed =
            persistentMapOf(
                "fov" to ParamChannel.constant(sanitize(state.fovDeg, defaults.fovDeg).coerceIn(1f, 179f)),
                // Decoupled manual IBL (TASK-P0D §2.3): survives autoIbl == false.
                "iblIntensity" to
                    ParamChannel.constant(sanitize(state.iblIntensity, defaults.iblIntensity).coerceIn(0f, 4f)),
                "keyLight" to ParamChannel.constant(keyLight),
                "transparencyMode" to ParamChannel.constant(if (state.wboitEnabled && !isTier3) 2f else 0f),
                "nearPlane" to ParamChannel.constant(safeNear),
                "farPlane" to ParamChannel.constant(safeFar),
                "aperture" to ParamChannel.constant(sanitize(state.aperture, defaults.aperture)),
                "fillLight" to ParamChannel.constant(sanitize(state.fillLight, defaults.fillLight).coerceIn(0f, 4f)),
                "rimLight" to ParamChannel.constant(sanitize(state.rimLight, defaults.rimLight).coerceIn(0f, 4f)),
                "autoIbl" to ParamChannel.constant(if (state.autoIbl) 1f else 0f),
                "iblProbeMode" to ParamChannel.constant(if (state.iblProbeMode == IBL_PROBE_SH_L2) 1f else 0f),
                "focusDistance" to
                    ParamChannel.constant(
                        sanitize(state.focusDistance, defaults.focusDistance).coerceIn(0.2f, 100f),
                    ),
            )
        val managedInputs =
            when {
                clearModelUri -> persistentMapOf<String, NodeInput?>("modelUri" to null)
                modelUri != null -> persistentMapOf<String, NodeInput?>("modelUri" to NodeInput.Literal(modelUri))
                else -> null
            }
        return upsertNode(
            graph = graph,
            schemaId = Stage3DAndSimSchemas.STAGE3D_ID,
            defaultNodeId = DEFAULT_STAGE3D_NODE_ID,
            modeId = modeId,
            managedParams = managed,
            managedInputs = managedInputs,
        )
    }

    /**
     * TASK-012B WS-C 1-tap camera key: ensures a `kinetix.stage3d` node exists
     * (never touching its inputs, so `inputs["modelUri"]` survives), then
     * inserts or replaces a keyframe at [ptsUs] on the four camera channels,
     * keeping every curve strictly time-sorted.
     */
    fun addStage3DCameraKeyframe(
        graph: NodeGraph,
        ptsUs: Long,
        orbitYawDeg: Float,
        orbitPitchDeg: Float,
        dolly: Float,
        fovDeg: Float,
    ): NodeGraph {
        val withStage =
            if (graph.nodes.values.any { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID }) {
                graph
            } else {
                upsertStage3DNode(graph, readStage3DState(graph), isTier3 = false)
            }
        val stage =
            withStage.nodes.values.first { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID }
        val timeUs = ptsUs.coerceAtLeast(0L)
        var params = stage.params
        params = putCameraKeyframe(params, "orbitYaw", timeUs, sanitize(orbitYawDeg, 0f))
        params = putCameraKeyframe(params, "orbitPitch", timeUs, sanitize(orbitPitchDeg, 0f))
        params = putCameraKeyframe(params, "dolly", timeUs, sanitize(dolly, 1f))
        params =
            putCameraKeyframe(
                params,
                "fov",
                timeUs,
                sanitize(fovDeg, Stage3DInspectorState().fovDeg.coerceIn(1f, 179f)),
            )
        val updatedStage = stage.copy(params = params)
        return withStage.copy(nodes = withStage.nodes.putting(stage.nodeId, updatedStage))
    }

    /** Inserts/replaces a keyframe, preserving the channel's curve metadata. */
    internal fun putCameraKeyframe(
        params: PersistentMap<String, ParamChannel>,
        key: String,
        timeUs: Long,
        value: Float,
        fallback: Float? = null,
        min: Float? = null,
        max: Float? = null,
    ): PersistentMap<String, ParamChannel> {
        val defaultFallback =
            when (key) {
                "fov" -> Stage3DInspectorState().fovDeg
                "dolly" -> 1f
                else -> 0f
            }
        val resolvedFallback = fallback ?: defaultFallback
        val resolvedMin = min ?: if (key == "fov") 1f else null
        val resolvedMax = max ?: if (key == "fov") 179f else null

        fun clamp(v: Float): Float {
            var clamped = sanitize(v, resolvedFallback)
            resolvedMin?.let { if (clamped < it) clamped = it }
            resolvedMax?.let { if (clamped > it) clamped = it }
            return clamped
        }
        val safeVal = clamp(value)
        val existing =
            params[key]?.let { it.copy(value = clamp(it.value)) }
                ?: ParamChannel.constant(safeVal)
        val baseCurve = existing.curve ?: KeyframeCurve()
        val keyframes =
            (baseCurve.keyframes.filterNot { it.timeUs == timeUs } + Keyframe(timeUs, safeVal))
                .sortedBy { it.timeUs }
        return params.putting(key, existing.copy(curve = baseCurve.copy(keyframes = keyframes)))
    }

    // ---------------- kinetix.particles3d ----------------

    /** Existing particles3d node id, or [DEFAULT_PARTICLES3D_NODE_ID] when absent. */
    fun findParticles3DNodeId(graph: NodeGraph): String =
        graph.nodes.values
            .firstOrNull { it.schemaId == Stage3DAndSimSchemas.PARTICLES3D_ID }
            ?.nodeId ?: DEFAULT_PARTICLES3D_NODE_ID

    /** Reads the particles inspector state (gravity sign-inverted per DagRenderExecutor). */
    fun readParticles3DState(graph: NodeGraph): Particles3DPhysicsState {
        val defaults = Particles3DPhysicsState()
        val node =
            graph.nodes.values.firstOrNull { it.schemaId == Stage3DAndSimSchemas.PARTICLES3D_ID } ?: return defaults
        val params = node.params
        val groundFromParam = params["groundCollider"]
        val groundCollider =
            if (groundFromParam != null && groundFromParam.value.isFinite()) {
                groundFromParam.value != 0f
            } else {
                finiteParam(params, "restitution", if (defaults.groundCollider) 0.5f else 0f) > 0f
            }
        return Particles3DPhysicsState(
            emitterRate = finiteParam(params, "emitterRate", defaults.emitterRate),
            velocity = finiteParam(params, "velocity", defaults.velocity),
            lifetimeSec = finiteParam(params, "lifetimeSec", defaults.lifetimeSec),
            // DagRenderExecutor negates the stored gravity param (line 1033).
            gravity = -finiteParam(params, "gravity", -defaults.gravity),
            turbulence = finiteParam(params, "turbulence", defaults.turbulence),
            groundCollider = groundCollider,
            sphereCollider = finiteParam(params, "sphereCollider", if (defaults.sphereCollider) 1f else 0f) != 0f,
            frustumCullEnabled =
                finiteParam(params, "frustumCullEnabled", if (defaults.frustumCullEnabled) 1f else 0f) != 0f,
            depthSortEnabled =
                finiteParam(params, "depthSortEnabled", if (defaults.depthSortEnabled) 1f else 0f) != 0f,
            bokehDofEnabled =
                finiteParam(params, "bokehDofEnabled", if (defaults.bokehDofEnabled) 1f else 0f) != 0f,
            bokehFocusDistance =
                finiteParam(params, "bokehFocusDistance", defaults.bokehFocusDistance)
                    .coerceIn(0.2f, 100f),
            bokehFStop = finiteParam(params, "bokehFStop", defaults.bokehFStop).coerceIn(1.4f, 16f),
        )
    }

    /**
     * Live transient overrides for the keys DagRenderExecutor.execParticles3D
     * reads, with the live count clamped to [particlePreviewCap]. NaN-safe.
     */
    fun buildParticles3DOverrides(
        nodeId: String,
        state: Particles3DPhysicsState,
        isTier3: Boolean,
    ): Map<OverrideKey, Float> {
        val defaults = Particles3DPhysicsState()
        val safeState =
            state.copy(
                emitterRate = sanitize(state.emitterRate, defaults.emitterRate),
                velocity = sanitize(state.velocity, defaults.velocity),
                lifetimeSec = sanitize(state.lifetimeSec, defaults.lifetimeSec),
                gravity = sanitize(state.gravity, defaults.gravity),
                turbulence = sanitize(state.turbulence, defaults.turbulence),
            )
        val liveCount = estimatedLiveParticles(safeState).coerceIn(1, particlePreviewCap(isTier3))
        return mapOf(
            OverrideKey(nodeId, "count") to liveCount.toFloat(),
            OverrideKey(nodeId, "gravity") to (-safeState.gravity).coerceIn(-100f, 100f),
            OverrideKey(nodeId, "turbulence") to safeState.turbulence.coerceIn(0f, 10f),
            OverrideKey(nodeId, "restitution") to if (state.groundCollider) 0.5f else 0f,
            OverrideKey(nodeId, "floorY") to if (state.groundCollider) 0.85f else 1.0f,
            OverrideKey(nodeId, "velocity") to safeState.velocity,
            OverrideKey(nodeId, "sphereCollider") to if (state.sphereCollider) 1f else 0f,
            OverrideKey(nodeId, "frustumCullEnabled") to if (state.frustumCullEnabled) 1f else 0f,
            OverrideKey(nodeId, "depthSortEnabled") to if (state.depthSortEnabled) 1f else 0f,
            OverrideKey(nodeId, "bokehDofEnabled") to if (state.bokehDofEnabled) 1f else 0f,
            OverrideKey(nodeId, "bokehFocusDistance") to
                sanitize(state.bokehFocusDistance, defaults.bokehFocusDistance).coerceIn(0.2f, 100f),
            OverrideKey(nodeId, "bokehFStop") to
                sanitize(state.bokehFStop, defaults.bokehFStop).coerceIn(1.4f, 16f),
        )
    }

    /**
     * Updates the existing particles3d node's params (core engine params with
     * "count" capped at [particlePreviewCap] and "exportCount" capped at
     * [particleExportCap] plus preserved UI fields) or inserts
     * [DEFAULT_PARTICLES3D_NODE_ID] before GROUP_OUTPUT on "clipSource".
     */
    fun upsertParticles3DNode(
        graph: NodeGraph,
        state: Particles3DPhysicsState,
        isTier3: Boolean,
    ): NodeGraph {
        val defaults = Particles3DPhysicsState()
        val safeState =
            state.copy(
                emitterRate = sanitize(state.emitterRate, defaults.emitterRate),
                velocity = sanitize(state.velocity, defaults.velocity),
                lifetimeSec = sanitize(state.lifetimeSec, defaults.lifetimeSec),
                gravity = sanitize(state.gravity, defaults.gravity),
                turbulence = sanitize(state.turbulence, defaults.turbulence),
            )
        val estimated = estimatedLiveParticles(safeState)
        val previewCount = estimated.coerceIn(1, particlePreviewCap(isTier3))
        val exportCount = estimated.coerceIn(1, particleExportCap(isTier3))
        val managed =
            persistentMapOf(
                "count" to ParamChannel.constant(previewCount.toFloat()),
                "exportCount" to ParamChannel.constant(exportCount.toFloat()),
                "gravity" to ParamChannel.constant((-safeState.gravity).coerceIn(-100f, 100f)),
                "turbulence" to ParamChannel.constant(safeState.turbulence.coerceIn(0f, 10f)),
                "restitution" to ParamChannel.constant(if (state.groundCollider) 0.5f else 0f),
                "floorY" to ParamChannel.constant(if (state.groundCollider) 0.85f else 1.0f),
                "emitterRate" to ParamChannel.constant(safeState.emitterRate),
                "velocity" to ParamChannel.constant(safeState.velocity),
                "lifetimeSec" to ParamChannel.constant(safeState.lifetimeSec),
                "groundCollider" to ParamChannel.constant(if (state.groundCollider) 1f else 0f),
                "sphereCollider" to ParamChannel.constant(if (state.sphereCollider) 1f else 0f),
                "frustumCullEnabled" to ParamChannel.constant(if (state.frustumCullEnabled) 1f else 0f),
                "depthSortEnabled" to ParamChannel.constant(if (state.depthSortEnabled) 1f else 0f),
                "bokehDofEnabled" to ParamChannel.constant(if (state.bokehDofEnabled) 1f else 0f),
                "bokehFocusDistance" to
                    ParamChannel.constant(
                        sanitize(state.bokehFocusDistance, defaults.bokehFocusDistance).coerceIn(0.2f, 100f),
                    ),
                "bokehFStop" to
                    ParamChannel.constant(sanitize(state.bokehFStop, defaults.bokehFStop).coerceIn(1.4f, 16f)),
            )
        return upsertNode(
            graph = graph,
            schemaId = Stage3DAndSimSchemas.PARTICLES3D_ID,
            defaultNodeId = DEFAULT_PARTICLES3D_NODE_ID,
            modeId = null,
            managedParams = managed,
        )
    }

    // ---------------- v1.5 procedural nodes ----------------

    /** TASK-059: resolves a v1.5 procedural operator from the isolated plugin registry. */
    fun resolveV15ProceduralSchema(schemaId: String): KinetixOperatorSchema? =
        ProceduralPointSystem.v15Registry.byId(schemaId)

    /**
     * TASK-059: inserts/updates the v1.5 distribute-points node with finite/positive
     * guards and [ProceduralPointSystem.maxPointsForTier] clamping. Never rewires
     * GROUP_OUTPUT's `clipSource` (IMAGE) input.
     */
    fun upsertDistributePointsNode(
        graph: NodeGraph,
        modeIndex: Int,
        minDistance: Float,
        maxPoints: Int,
        seed: Int,
        isTier3: Boolean,
    ): NodeGraph {
        val tier = if (isTier3) HardwareTier.TIER_3 else HardwareTier.TIER_1
        val pointCap = ProceduralPointSystem.maxPointsForTier(tier, export = false).coerceAtLeast(1)
        val safeMinDistance = if (minDistance.isFinite()) minDistance.coerceIn(0.01f, 100f) else 0.25f
        val managed =
            persistentMapOf(
                "mode" to ParamChannel.constant(modeIndex.coerceIn(0, 3).toFloat()),
                "minDistance" to ParamChannel.constant(safeMinDistance),
                "maxPoints" to ParamChannel.constant(maxPoints.coerceIn(1, pointCap).toFloat()),
                "seed" to ParamChannel.constant(seed.coerceIn(0, 999_999).toFloat()),
            )
        return upsertStandaloneNode(
            graph = graph,
            schemaId = ProceduralPointSystem.V15_DISTRIBUTE_POINTS_ID,
            defaultNodeId = DEFAULT_DISTRIBUTE_POINTS_NODE_ID,
            managedParams = managed,
        )
    }

    // ---------------- shared upsert ----------------

    private fun upsertNode(
        graph: NodeGraph,
        schemaId: String,
        defaultNodeId: String,
        modeId: String?,
        managedParams: kotlinx.collections.immutable.PersistentMap<String, ParamChannel>,
        managedInputs: kotlinx.collections.immutable.PersistentMap<String, NodeInput?>? = null,
    ): NodeGraph {
        val existing = graph.nodes.values.firstOrNull { it.schemaId == schemaId }
        if (existing != null) {
            // Merge managed keys over the authored params: orbit/dolly/seed and
            // any curve/expression channels for unmanaged keys survive untouched.
            // TASK-012B WS-C: a managed key that is CURVE/EXPRESSION-driven keeps
            // its curve + expression and only receives the new static value.
            val params = mergeManagedParams(existing, managedParams)
            var inputs = existing.inputs
            managedInputs?.forEach { (key, input) ->
                inputs = if (input != null) inputs.putting(key, input) else inputs.removing(key)
            }
            val updated = existing.copy(params = params, inputs = inputs, modeId = modeId ?: existing.modeId)
            return graph.copy(nodes = graph.nodes.putting(existing.nodeId, updated))
        }

        val outputId =
            graph.outputNodeId.takeIf { graph.nodes.containsKey(it) }
                ?: graph.nodes.values
                    .firstOrNull { it.schemaId == NodeSchemaIds.GROUP_OUTPUT }
                    ?.nodeId
        val inputId =
            graph.nodes.values
                .firstOrNull { it.schemaId == NodeSchemaIds.GROUP_INPUT }
                ?.nodeId
        val nodeId = freeNodeId(graph, defaultNodeId)
        val previousUpstream: NodeInput? =
            outputId?.let { graph.nodes[it]?.inputs?.get("clipSource") }
                ?: inputId?.let { NodeInput.FromNode(it) }
        var newInputs =
            if (previousUpstream != null) {
                persistentMapOf("clipSource" to previousUpstream)
            } else {
                persistentMapOf()
            }
        managedInputs?.forEach { (key, input) ->
            newInputs = if (input != null) newInputs.putting(key, input) else newInputs.removing(key)
        }
        val newNode =
            GraphNode(
                nodeId = nodeId,
                schemaId = schemaId,
                inputs = newInputs,
                modeId = modeId,
                params = managedParams,
            )
        var nodes = graph.nodes.putting(nodeId, newNode)
        if (outputId != null) {
            val outNode = nodes.getValue(outputId)
            nodes =
                nodes.putting(
                    outputId,
                    outNode.copy(inputs = outNode.inputs.putting("clipSource", NodeInput.FromNode(nodeId))),
                )
        }
        return graph.copy(nodes = nodes)
    }

    private fun freeNodeId(
        graph: NodeGraph,
        defaultNodeId: String,
    ): String {
        val base = defaultNodeId.ifBlank { "node" }
        if (!graph.nodes.containsKey(base)) return base
        var suffix = 2
        while (graph.nodes.containsKey("$base-$suffix")) suffix++
        return "$base-$suffix"
    }

    /**
     * TASK-059: inserts/updates a standalone node (no GROUP_OUTPUT rewiring),
     * preserving curve/expression channels for managed keys exactly like
     * [upsertNode].
     */
    private fun upsertStandaloneNode(
        graph: NodeGraph,
        schemaId: String,
        defaultNodeId: String,
        managedParams: kotlinx.collections.immutable.PersistentMap<String, ParamChannel>,
    ): NodeGraph {
        val existing = graph.nodes.values.firstOrNull { it.schemaId == schemaId }
        if (existing != null) {
            val updated = existing.copy(params = mergeManagedParams(existing, managedParams))
            return graph.copy(nodes = graph.nodes.putting(existing.nodeId, updated))
        }
        val nodeId = freeNodeId(graph, defaultNodeId)
        val newNode = GraphNode(nodeId = nodeId, schemaId = schemaId, params = managedParams)
        return graph.copy(nodes = graph.nodes.putting(nodeId, newNode))
    }

    /** Merges managed channels, keeping CURVE/EXPRESSION sources and only replacing their value. */
    private fun mergeManagedParams(
        existing: GraphNode,
        managedParams: kotlinx.collections.immutable.PersistentMap<String, ParamChannel>,
    ): kotlinx.collections.immutable.PersistentMap<String, ParamChannel> {
        var params = existing.params
        managedParams.forEach { (key, channel) ->
            val existingChannel = params[key]
            params =
                if (existingChannel != null && existingChannel.source() != ParamChannelSource.STATIC) {
                    params.putting(key, existingChannel.copy(value = channel.value))
                } else {
                    params.putting(key, channel)
                }
        }
        return params
    }

    private fun sanitize(
        value: Float,
        fallback: Float,
    ): Float = if (value.isFinite()) value else fallback

    private fun finiteParam(
        params: kotlinx.collections.immutable.PersistentMap<String, ParamChannel>,
        key: String,
        fallback: Float,
    ): Float {
        val channel = params[key] ?: return fallback
        return if (channel.value.isFinite()) channel.value else fallback
    }
}
