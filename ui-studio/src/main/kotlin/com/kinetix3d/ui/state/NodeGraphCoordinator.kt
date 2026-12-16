/*
 * Kinetix3D Studio — :ui-studio
 * Node Studio owner: FX-sheet selection, Node Studio graph override, operator
 * search index, KPRS preset bytes, live-GLSL editor state, Stage3D camera
 * accumulator and transient trackpad overrides.
 */

package com.kinetix3d.ui.state

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.KinetixPluginRegistry
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeGraphTopologyHelper
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.model.OperatorSearchIndex
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.TransientMutationManager
import com.kinetix3d.model.Vec2
import com.kinetix3d.render.glsl.GlslSandboxValidator
import com.kinetix3d.render.glsl.GlslValidationResult
import com.kinetix3d.ui.GlslCompileErrorUi
import com.kinetix3d.ui.Stage3DCamera
import com.kinetix3d.ui.Stage3DViewportMath
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentMap
import kotlin.math.abs

@Stable
class NodeGraphCoordinator(
    glslDraft: String = DEFAULT_GLSL_SNIPPET,
    val pluginRegistry: KinetixPluginRegistry = KinetixPluginRegistry.default,
) {
    /** FX rack selection (drives the demo graph). */
    val selectedEffectsState = mutableStateOf<List<String>>(emptyList())

    /** Blend mode for the composite demo graph. */
    val compositeBlendModeState = mutableIntStateOf(0)

    /** Non-null Node Studio graph overrides the FX-sheet demo graph. */
    val nodeStudioGraphState = mutableStateOf<NodeGraph?>(null)

    val selectedNodeStudioIdState = mutableStateOf<String?>(null)

    private var cachedSearchRevision: Long = -1L
    private var cachedSearchIndex: OperatorSearchIndex? = null

    /**
     * Mode-aware operator index rebuilt lazily whenever [pluginRegistry]'s
     * monotonic [KinetixPluginRegistry.revision] changes, so late
     * `@KinetixPlugin` registrations surface in Deep Search without a restart.
     */
    val operatorSearchIndex: OperatorSearchIndex
        get() {
            val rev = pluginRegistry.revision
            val existing = cachedSearchIndex
            if (existing != null && cachedSearchRevision == rev) return existing
            val built = OperatorSearchIndex(pluginRegistry)
            cachedSearchRevision = rev
            cachedSearchIndex = built
            return built
        }

    // ---- Preset package (KPRS .kpreset) ----
    val showPresetManagerState = mutableStateOf(false)
    val pendingKpresetImportBytesState = mutableStateOf<ByteArray?>(null)
    val kpresetExportBytesState = mutableStateOf<ByteArray>(ByteArray(0))
    val kpresetExportNameState = mutableStateOf("preset.kpreset")

    // ---- Live GLSL editor ----
    val showGlslEditorState = mutableStateOf(false)
    val glslEditorActiveState = mutableStateOf(false)
    val glslDraftState = mutableStateOf(glslDraft)
    val glslCompileErrorState = mutableStateOf<GlslCompileErrorUi?>(null)

    // ---- 4C integration ----
    val transientMutationManager = TransientMutationManager()
    val stage3DCameraAccumulator = mutableStateOf(Stage3DCamera())

    /** Node Studio graph wins only while non-null; the FX sheet clears it. */
    fun resolveEffectiveGraph(demoGraph: NodeGraph): NodeGraph = nodeStudioGraphState.value ?: demoGraph

    /**
     * TASK-006F: picking an FX always exits the Node Studio override.
     * (Same policy as [com.kinetix3d.ui.applyFxSheetSelection].)
     */
    fun onSelectEffects(effects: List<String>) {
        nodeStudioGraphState.value = null
        selectedEffectsState.value = effects
        transientMutationManager.clearAll()
        glslCompileErrorState.value = null
        selectedNodeStudioIdState.value = null
    }

    fun clearEffects() = onSelectEffects(emptyList())

    /** Applies a KPRS preset bundle to the Node Studio graph. */
    fun applyPreset(graph: NodeGraph) {
        nodeStudioGraphState.value = graph
        transientMutationManager.clearAll()
        glslCompileErrorState.value = null
        val selected = selectedNodeStudioIdState.value
        if (selected != null && !graph.nodes.containsKey(selected)) selectedNodeStudioIdState.value = null
    }

    // ---- Node Studio graph mutations (operate on the effective graph) ----

    fun mutateGraph(
        effective: NodeGraph,
        block: (NodeGraph) -> NodeGraph,
    ) {
        nodeStudioGraphState.value = block(effective)
    }

    fun addNode(
        effective: NodeGraph,
        schemaId: String,
        modeId: String?,
        worldPosition: Vec2,
    ) {
        val id = "n-${System.nanoTime()}"
        mutateGraph(effective) { g ->
            g.copy(
                nodes =
                    g.nodes.put(
                        id,
                        GraphNode(
                            nodeId = id,
                            schemaId = schemaId,
                            modeId = modeId,
                            canvasPosition = worldPosition,
                        ),
                    ),
            )
        }
    }

    /**
     * Cycle- and type-guarded connect. Returns false without mutating state when
     * either endpoint is missing, the sockets are incompatible, or the edge would
     * create a cycle, so callers can skip persistence/undo for rejected wires.
     */
    fun connect(
        effective: NodeGraph,
        fromNodeId: String,
        fromSocket: String,
        toNodeId: String,
        toSocket: String,
    ): Boolean {
        if (effective.nodes[fromNodeId] == null) return false
        if (effective.nodes[toNodeId] == null) return false
        if (!NodeGraphTopologyHelper.areSocketsCompatible(
                effective,
                fromNodeId,
                fromSocket,
                toNodeId,
                toSocket,
                pluginRegistry,
            )
        ) {
            return false
        }
        if (NodeGraphTopologyHelper.wouldCreateCycle(effective, fromNodeId, toNodeId)) return false
        mutateGraph(effective) { g ->
            val target = g.nodes[toNodeId] ?: return@mutateGraph g
            g.copy(
                nodes =
                    g.nodes.put(
                        toNodeId,
                        target.copy(
                            inputs =
                                target.inputs.put(
                                    toSocket,
                                    NodeInput.FromNode(fromNodeId, fromSocket),
                                ),
                        ),
                    ),
            )
        }
        return true
    }

    fun disconnect(
        effective: NodeGraph,
        toNodeId: String,
        toSocket: String,
    ) {
        mutateGraph(effective) { g ->
            val target = g.nodes[toNodeId] ?: return@mutateGraph g
            g.copy(nodes = g.nodes.put(toNodeId, target.copy(inputs = target.inputs.remove(toSocket))))
        }
    }

    fun toggleBypass(
        effective: NodeGraph,
        nodeId: String,
    ) {
        val existing = effective.nodes[nodeId] ?: return
        // NS-04: IO boundary nodes are immutable - never toggle their bypass.
        if (nodeId == NodeSchemaIds.GROUP_INPUT || nodeId == NodeSchemaIds.GROUP_OUTPUT ||
            existing.schemaId == NodeSchemaIds.GROUP_INPUT || existing.schemaId == NodeSchemaIds.GROUP_OUTPUT
        ) {
            return
        }
        mutateGraph(effective) { g ->
            val node = g.nodes[nodeId] ?: return@mutateGraph g
            g.copy(nodes = g.nodes.put(nodeId, node.copy(enabled = !node.enabled)))
        }
    }

    fun deleteNode(
        effective: NodeGraph,
        nodeId: String,
    ) {
        val schemaId = effective.nodes[nodeId]?.schemaId
        // NS-04: IO boundary nodes are immutable - never delete them.
        if (nodeId == NodeSchemaIds.GROUP_INPUT || nodeId == NodeSchemaIds.GROUP_OUTPUT ||
            schemaId == NodeSchemaIds.GROUP_INPUT || schemaId == NodeSchemaIds.GROUP_OUTPUT
        ) {
            return
        }
        if (selectedNodeStudioIdState.value == nodeId) selectedNodeStudioIdState.value = null
        transientMutationManager.clearTarget(nodeId)
        mutateGraph(effective) { g ->
            val pruned =
                g.nodes
                    .filterKeys { it != nodeId }
                    .mapValues { (_, node) ->
                        node.copy(
                            inputs =
                                node.inputs
                                    .filterValues { input ->
                                        input !is NodeInput.FromNode || input.nodeId != nodeId
                                    }.toPersistentMap(),
                        )
                    }.toPersistentMap()
            g.copy(nodes = pruned)
        }
    }

    fun moveNode(
        effective: NodeGraph,
        nodeId: String,
        worldPosition: Vec2,
    ) {
        mutateGraph(effective) { g ->
            val node = g.nodes[nodeId] ?: return@mutateGraph g
            g.copy(nodes = g.nodes.put(nodeId, node.copy(canvasPosition = worldPosition)))
        }
    }

    /** Splice [nodeId] into an existing wire, preserving the wire's upstream. */
    fun spliceNode(
        effective: NodeGraph,
        toNodeId: String,
        toSocket: String,
        nodeId: String,
    ) {
        mutateGraph(effective) { graph ->
            NodeGraphTopologyHelper.spliceNodePreservingUpstream(
                graph,
                toNodeId,
                toSocket,
                nodeId,
                registry = pluginRegistry,
            )
        }
    }

    /** Atomic splice + move (single graph mutation = 1 Undo entry at callers). */
    fun spliceNodeAtPosition(
        effective: NodeGraph,
        toNodeId: String,
        toSocket: String,
        nodeId: String,
        worldPosition: Vec2,
    ) {
        mutateGraph(effective) { graph ->
            NodeGraphTopologyHelper.spliceNodePreservingUpstream(
                graph = graph,
                toNodeId = toNodeId,
                toSocket = toSocket,
                nodeId = nodeId,
                newPosition = worldPosition,
                registry = pluginRegistry,
            )
        }
    }

    /** Delete [nodeId], rewiring downstream inputs to its upstream (A -> B). */
    fun deleteNodeRewiring(
        effective: NodeGraph,
        nodeId: String,
    ) {
        if (selectedNodeStudioIdState.value == nodeId) selectedNodeStudioIdState.value = null
        transientMutationManager.clearTarget(nodeId)
        mutateGraph(effective) { graph -> NodeGraphTopologyHelper.deleteNodeWithRewire(graph, nodeId) }
    }

    fun updateNodeMode(
        effective: NodeGraph,
        nodeId: String,
        modeId: String?,
    ) {
        mutateGraph(effective) { g ->
            val node = g.nodes[nodeId] ?: return@mutateGraph g
            g.copy(nodes = g.nodes.put(nodeId, node.copy(modeId = modeId)))
        }
    }

    /** Merge [params] into [nodeId]'s ParamChannels (component keys verbatim). */
    fun updateNodeParams(
        effective: NodeGraph,
        nodeId: String,
        params: Map<String, ParamChannel>,
    ) {
        mutateGraph(effective) { g ->
            val node = g.nodes[nodeId] ?: return@mutateGraph g
            var merged = node.params
            params.forEach { (key, channel) -> merged = merged.put(key, channel) }
            g.copy(nodes = g.nodes.put(nodeId, node.copy(params = merged)))
        }
    }

    /**
     * Updates static/keyframed scalar values in [params] without wiping existing
     * [ParamChannel.curve] or [ParamChannel.expression] automation. When a channel
     * already has a non-empty curve and [playheadUs] >= 0, upserts a keyframe at
     * [playheadUs] (snapping within ±16_667 us).
     */
    fun updateNodeParamsPreservingAutomation(
        effective: NodeGraph,
        nodeId: String,
        params: Map<String, ParamChannel>,
        playheadUs: Long? = null,
        removeKeys: Set<String> = emptySet(),
    ) {
        mutateGraph(effective) { g ->
            val node = g.nodes[nodeId] ?: return@mutateGraph g
            val merged =
                mergeParamsPreservingAutomation(
                    currentParams = node.params,
                    params = params,
                    playheadUs = playheadUs,
                    removeKeys = removeKeys,
                )
            g.copy(nodes = g.nodes.put(nodeId, node.copy(params = merged)))
        }
    }

    /** Reset [nodeId]'s params to schema defaults (stale split companion keys pruned). */
    fun resetNodeParams(
        effective: NodeGraph,
        nodeId: String,
    ) {
        val node = effective.nodes[nodeId] ?: return
        val schema = pluginRegistry.byId(node.schemaId) ?: return
        val defaults = pluginRegistry.defaultParamsFor(node.schemaId)
        if (defaults.isEmpty()) return
        transientMutationManager.clearTarget(nodeId)
        val schemaKeys = schema.params.map { it.key }
        mutateGraph(effective) { g ->
            val current = g.nodes[nodeId] ?: return@mutateGraph g
            // Every schema-owned key (base or component suffix) is replaced by its
            // default; foreign keys (custom knobs) survive the reset untouched.
            val foreign =
                current.params.filterKeys { key ->
                    schemaKeys.none { base -> key == base || key.startsWith("$base.") }
                }
            g.copy(nodes = g.nodes.put(nodeId, current.copy(params = (foreign + defaults).toPersistentMap())))
        }
    }

    /**
     * Toggle a keyframe on [paramKey] at [timeUs]: removes the nearest keyframe
     * within ±16_667 us when present (falling back to a static constant channel
     * when the last keyframe goes), otherwise inserts one at [value].
     */
    fun toggleKeyframe(
        effective: NodeGraph,
        nodeId: String,
        paramKey: String,
        timeUs: Long,
        value: Float,
    ) {
        if (!value.isFinite()) return
        val safeTime = timeUs.coerceAtLeast(0L)
        mutateGraph(effective) { g ->
            val node = g.nodes[nodeId] ?: return@mutateGraph g
            val existing = node.params[paramKey] ?: ParamChannel.constant(value)
            val curve = existing.curve
            val keyframes = curve?.keyframes.orEmpty()
            val nearIndex = keyframes.indexOfFirst { abs(it.timeUs - safeTime) <= KEYFRAME_SNAP_TOLERANCE_US }
            val updatedChannel =
                if (nearIndex >= 0) {
                    val remaining = keyframes.filterIndexed { idx, _ -> idx != nearIndex }
                    if (remaining.isEmpty()) {
                        existing.copy(value = value, curve = null)
                    } else {
                        existing.copy(
                            curve =
                                KeyframeCurve(
                                    keyframes = remaining,
                                    extrapolation = curve?.extrapolation ?: KeyframeCurve<Float>().extrapolation,
                                ),
                        )
                    }
                } else {
                    val inserted =
                        (keyframes + Keyframe(safeTime, value)).sortedBy { it.timeUs }
                    existing.copy(
                        curve =
                            KeyframeCurve(
                                keyframes = inserted,
                                extrapolation = curve?.extrapolation ?: KeyframeCurve<Float>().extrapolation,
                            ),
                    )
                }
            g.copy(nodes = g.nodes.put(nodeId, node.copy(params = node.params.put(paramKey, updatedChannel))))
        }
    }

    /**
     * Slider commit that never destroys an existing keyframe curve: with a curve
     * present the nearest keyframe (±1 frame) is updated or a new one inserted in
     * time order; otherwise a constant channel is written. Scalar commits pass
     * [newValueY] = null and keep the channel's existing Y component; Vec2/Vec3
     * Y commits pass the new Y while X and the curve stay intact.
     */
    fun updateChannelPreservingCurve(
        existing: ParamChannel?,
        newValue: Float,
        clipLocalTimeUs: Long,
        newValueY: Float? = null,
    ): ParamChannel {
        val value = if (newValue.isFinite()) newValue else existing?.value ?: 0f
        val valueY =
            when {
                newValueY == null -> existing?.valueY ?: 0f
                newValueY.isFinite() -> newValueY
                else -> existing?.valueY ?: 0f
            }
        val base = existing ?: return ParamChannel(value = value, valueY = valueY)
        val curve =
            base.curve
                ?: return ParamChannel(value = value, valueY = valueY, expression = base.expression)
        val safeTime = clipLocalTimeUs.coerceAtLeast(0L)
        val nearIndex = curve.keyframes.indexOfFirst { abs(it.timeUs - safeTime) <= KEYFRAME_SNAP_TOLERANCE_US }
        val keyframes =
            if (nearIndex >= 0) {
                curve.keyframes.toMutableList().also { it[nearIndex] = it[nearIndex].copy(value = value) }
            } else {
                (curve.keyframes + Keyframe(safeTime, value)).sortedBy { it.timeUs }
            }
        return base.copy(value = value, valueY = valueY, curve = curve.copy(keyframes = keyframes))
    }

    /** Move [nodeId] one step in the linear effect chain (-1 up, +1 down). */
    fun reorderEffect(
        effective: NodeGraph,
        nodeId: String,
        delta: Int,
    ) {
        mutateGraph(effective) { graph ->
            NodeGraphTopologyHelper.reorderEffectInChain(graph, nodeId, delta, pluginRegistry)
        }
    }

    /**
     * Insert a new operator via topology auto-splice (pixel-scale layout,
     * upstream -> new -> downstream). Returns the new node id.
     */
    fun insertOperatorNode(
        effective: NodeGraph,
        schemaId: String,
        modeId: String?,
        anchorNodeId: String? = selectedNodeStudioIdState.value,
        densityPx: Float = NodeGraphTopologyHelper.DEFAULT_WORLD_DENSITY_PX,
    ): String {
        val id = "n-${System.nanoTime()}"
        nodeStudioGraphState.value =
            NodeGraphTopologyHelper.insertOperatorAutoSplice(
                graph = effective,
                schemaId = schemaId,
                modeId = modeId,
                newNodeId = id,
                anchorNodeId = anchorNodeId,
                densityPx = densityPx,
                registry = pluginRegistry,
            )
        return id
    }

    /**
     * Wire the live-GLSL editor draft into the graph. Editing an existing
     * sandbox node updates its source input in place (GROUP_OUTPUT wiring is
     * never touched, so downstream effects are not bypassed); a new sandbox is
     * inserted via topology auto-splice before the group output.
     */
    fun applyGlslSource(
        effective: NodeGraph,
        source: String,
    ) {
        glslDraftState.value = source
        val existing =
            effective.nodes.values.firstOrNull { it.schemaId == Stage3DAndSimSchemas.GLSL_SANDBOX_ID }
        if (existing != null) {
            val updated =
                existing.copy(
                    inputs =
                        existing.inputs.put(
                            Stage3DAndSimSchemas.GLSL_SOURCE_INPUT,
                            NodeInput.Literal(source),
                        ),
                )
            nodeStudioGraphState.value =
                effective.copy(nodes = effective.nodes.put(existing.nodeId, updated))
        } else {
            val nodeId = "glsl-sandbox-preview"
            val inserted =
                NodeGraphTopologyHelper.insertOperatorAutoSplice(
                    graph = effective,
                    schemaId = Stage3DAndSimSchemas.GLSL_SANDBOX_ID,
                    modeId = null,
                    newNodeId = nodeId,
                )
            val target = inserted.nodes[nodeId]
            nodeStudioGraphState.value =
                if (target != null) {
                    inserted.copy(
                        nodes =
                            inserted.nodes.put(
                                nodeId,
                                target.copy(
                                    inputs =
                                        target.inputs.put(
                                            Stage3DAndSimSchemas.GLSL_SOURCE_INPUT,
                                            NodeInput.Literal(source),
                                        ),
                                ),
                            ),
                    )
                } else {
                    // Topology insert declined (degenerate graph): fall back to a
                    // detached node carrying the source literal.
                    effective.copy(
                        nodes =
                            effective.nodes.put(
                                nodeId,
                                GraphNode(
                                    nodeId = nodeId,
                                    schemaId = Stage3DAndSimSchemas.GLSL_SANDBOX_ID,
                                    inputs =
                                        persistentMapOf(
                                            Stage3DAndSimSchemas.GLSL_SOURCE_INPUT to NodeInput.Literal(source),
                                        ),
                                ),
                            ),
                    )
                }
        }
        glslCompileErrorState.value = null
    }

    /**
     * Resets ONLY the Stage3D camera channels (orbitYaw / orbitPitch / dolly / fov)
     * to their canonical rest pose and clears their pending transient drag
     * overrides. PBR lights, IBL, WBOIT and every other node/param survive
     * untouched so callers can commit the returned graph as one Undo entry.
     */
    fun resetStage3dCameraOnly(effective: NodeGraph): NodeGraph {
        val stage =
            effective.nodes.values.firstOrNull { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID }
                ?: return effective
        CAMERA_CHANNEL_KEYS.forEach { transientMutationManager.clear(OverrideKey(stage.nodeId, it)) }
        val params =
            stage.params
                .put("orbitYaw", ParamChannel.constant(0f))
                .put("orbitPitch", ParamChannel.constant(0f))
                .put("dolly", ParamChannel.constant(1f))
                .put("fov", ParamChannel.constant(Stage3DViewportMath.DEFAULT_FOV_DEG))
        return effective.copy(nodes = effective.nodes.put(stage.nodeId, stage.copy(params = params)))
    }

    /** True when [src] passes the canonical GLSL sandbox validator. */
    fun isGlslValid(src: String): Boolean = GlslSandboxValidator.validate(src) is GlslValidationResult.Valid

    companion object {
        /** Keyframe toggle snap tolerance (±1 frame @ 60fps). */
        const val KEYFRAME_SNAP_TOLERANCE_US: Long = 16_667L

        /**
         * Pure merge used by [updateNodeParamsPreservingAutomation] and the GLSL
         * sandbox commit: static values update in place while existing curve and
         * expression automation survive. Non-finite incoming channels are dropped,
         * [removeKeys] are pruned first, and a non-empty curve upserts a keyframe at
         * [playheadUs] unless the commit is a Vec2 Y-only edit.
         */
        fun mergeParamsPreservingAutomation(
            currentParams: PersistentMap<String, ParamChannel>,
            params: Map<String, ParamChannel>,
            playheadUs: Long? = null,
            removeKeys: Set<String> = emptySet(),
        ): PersistentMap<String, ParamChannel> {
            var merged = currentParams
            removeKeys.forEach { merged = merged.remove(it) }
            for ((key, incoming) in params) {
                if (!incoming.value.isFinite() || !incoming.valueY.isFinite()) continue
                val existing = merged[key]
                val preservesAutomation =
                    existing != null &&
                        (existing.curve != null || existing.expression != null) &&
                        incoming.curve == null &&
                        incoming.expression == null
                if (!preservesAutomation) {
                    merged = merged.put(key, incoming)
                    continue
                }
                var curve = existing.curve
                if (curve != null && !curve.isEmpty) {
                    val yOnlyEdit =
                        incoming.valueY != existing.valueY &&
                            abs(incoming.value - existing.value) <= 1e-6f
                    if (!yOnlyEdit && playheadUs != null && playheadUs >= 0L) {
                        val nearIndex =
                            curve.keyframes.indexOfFirst {
                                abs(it.timeUs - playheadUs) <= KEYFRAME_SNAP_TOLERANCE_US
                            }
                        val keyframes =
                            if (nearIndex >= 0) {
                                curve.keyframes.toMutableList().also {
                                    it[nearIndex] = it[nearIndex].copy(value = incoming.value)
                                }
                            } else {
                                (curve.keyframes + Keyframe(playheadUs, incoming.value)).sortedBy { it.timeUs }
                            }
                        curve = curve.copy(keyframes = keyframes)
                    }
                }
                merged =
                    merged.put(
                        key,
                        existing.copy(value = incoming.value, valueY = incoming.valueY, curve = curve),
                    )
            }
            return merged
        }

        /** Stage3D camera channels owned by [resetStage3dCameraOnly]. */
        private val CAMERA_CHANNEL_KEYS: Set<String> = setOf("orbitYaw", "orbitPitch", "dolly", "fov")

        /** Default live-GLSL snippet (the validator wraps it in the ES 3.0 quad contract). */
        const val DEFAULT_GLSL_SNIPPET: String = """uniform sampler2D uTexture;
void main() {
    fragColor = texture(uTexture, vUv);
}
"""
    }
}
