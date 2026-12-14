/*
 * Kinetix3D Studio — :ui-studio
 * Pure-JVM audio-reactive preset mutators plus the shared corner-pin / keyer
 * upserts used by AI tracking and Auto Cutout (extracted from StudioSidePanelHost).
 */

package com.kinetix3d.ui

import com.kinetix3d.ai.CornerPinCurves
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeGraphTopologyHelper
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.render.demoClipGraph

/**
 * TASK-012A: pure-JVM audio-reactive preset mutators plus the shared
 * corner-pin / keyer upserts used by AI tracking and Auto Cutout. Every
 * mutator upserts only its own schemaId node (idempotent multi-mutator
 * composition) and seeds [demoClipGraph] for empty graphs.
 */
object AudioReactivePresets {
    const val BASS_PULSE: String = "bass_pulse"
    const val BEAT_SHAKE: String = "beat_shake"
    const val HIGHS_GLOW: String = "highs_glow"

    val presetIds: List<String> = listOf(BASS_PULSE, BEAT_SHAKE, HIGHS_GLOW)

    fun expressionFor(presetId: String): String? =
        when (presetId) {
            BASS_PULSE -> "0.1 + audioBand(\"bass\") * 0.45"
            BEAT_SHAKE -> "wiggle(6, 0.04) * audioBand(\"bass\")"
            HIGHS_GLOW -> "0.2 + audioBand(\"high\") * 1.4"
            else -> null
        }

    fun applyPreset(
        graph: NodeGraph,
        presetId: String,
    ): NodeGraph =
        when (presetId) {
            BASS_PULSE -> {
                upsertOperator(
                    graph = graph,
                    schemaId = "kinetix.optics",
                    modeId = "barrel",
                    nodeId = "audio_preset_optics",
                    params = mapOf("strength" to ParamChannel.driven(expressionFor(BASS_PULSE).orEmpty())),
                )
            }

            BEAT_SHAKE -> {
                upsertOperator(
                    graph = graph,
                    schemaId = "kinetix.oscillate",
                    modeId = "oscillate",
                    nodeId = "audio_preset_oscillate",
                    params =
                        mapOf("amplitude" to ParamChannel.driven(expressionFor(BEAT_SHAKE).orEmpty())),
                )
            }

            HIGHS_GLOW -> {
                upsertOperator(
                    graph = graph,
                    schemaId = "kinetix.glow",
                    modeId = null,
                    nodeId = "audio_preset_glow",
                    params =
                        mapOf("intensity" to ParamChannel.driven(expressionFor(HIGHS_GLOW).orEmpty())),
                )
            }

            else -> {
                graph
            }
        }

    /** Point track: uniform dx/dy animated curves on every corner-pin channel. */
    fun upsertCornerPinTranslation(
        graph: NodeGraph,
        dxCurve: KeyframeCurve<Float>,
        dyCurve: KeyframeCurve<Float>,
    ): NodeGraph {
        val params = mutableMapOf<String, ParamChannel>()
        for (key in listOf("topLeft", "topRight", "bottomRight", "bottomLeft")) {
            params[key] = ParamChannel.animated(dxCurve)
            params["$key.y"] = ParamChannel.animated(dyCurve)
        }
        return upsertOperator(
            graph = graph,
            schemaId = "kinetix.corner-pin",
            modeId = "corner_pin",
            nodeId = "ai-corner-pin",
            params = params,
        )
    }

    /** Planar track: eight baked corner-pin curves onto their GL channels. */
    fun upsertCornerPinPlanar(
        graph: NodeGraph,
        curves: CornerPinCurves,
    ): NodeGraph =
        upsertOperator(
            graph = graph,
            schemaId = "kinetix.corner-pin",
            modeId = "corner_pin",
            nodeId = "ai-corner-pin",
            params =
                mapOf(
                    "topLeft" to ParamChannel.animated(curves.tlX),
                    "topLeft.y" to ParamChannel.animated(curves.tlY),
                    "topRight" to ParamChannel.animated(curves.trX),
                    "topRight.y" to ParamChannel.animated(curves.trY),
                    "bottomRight" to ParamChannel.animated(curves.brX),
                    "bottomRight.y" to ParamChannel.animated(curves.brY),
                    "bottomLeft" to ParamChannel.animated(curves.blX),
                    "bottomLeft.y" to ParamChannel.animated(curves.blY),
                ),
        )

    /** Auto Cutout: keyer with matte sidecar input and zero tolerance/despill. */
    fun upsertKeyerMatte(
        graph: NodeGraph,
        mattePath: String,
    ): NodeGraph =
        upsertOperator(
            graph = graph,
            schemaId = "kinetix.keyer",
            modeId = null,
            nodeId = "ai-keyer-matte",
            params =
                mapOf(
                    "tolerance" to ParamChannel.constant(0f),
                    "despill" to ParamChannel.constant(0f),
                ),
            inputs = mapOf("mattePath" to NodeInput.Literal(mattePath)),
        )

    /**
     * Generic schema upsert: updates the existing node for [schemaId] in
     * place, or auto-splices a new one before GROUP_OUTPUT. Unrelated nodes,
     * params and inputs are never clobbered.
     */
    fun upsertOperator(
        graph: NodeGraph,
        schemaId: String,
        modeId: String?,
        nodeId: String,
        params: Map<String, ParamChannel>,
        inputs: Map<String, NodeInput> = emptyMap(),
    ): NodeGraph {
        val safeGraph = if (graph.nodes.containsKey(graph.outputNodeId)) graph else demoClipGraph()
        val existing = safeGraph.nodes.values.firstOrNull { it.schemaId == schemaId }
        if (existing != null) {
            var mergedParams = existing.params
            params.forEach { (key, channel) -> mergedParams = mergedParams.putting(key, channel) }
            var mergedInputs = existing.inputs
            inputs.forEach { (key, input) -> mergedInputs = mergedInputs.putting(key, input) }
            val updated =
                existing.copy(
                    params = mergedParams,
                    inputs = mergedInputs,
                    modeId = modeId ?: existing.modeId,
                )
            return safeGraph.copy(nodes = safeGraph.nodes.putting(existing.nodeId, updated))
        }
        val spliced =
            NodeGraphTopologyHelper.insertOperatorAutoSplice(
                graph = safeGraph,
                schemaId = schemaId,
                modeId = modeId,
                newNodeId = nodeId,
            )
        val created = spliced.nodes[nodeId] ?: return safeGraph
        var mergedParams = created.params
        params.forEach { (key, channel) -> mergedParams = mergedParams.putting(key, channel) }
        var mergedInputs = created.inputs
        inputs.forEach { (key, input) -> mergedInputs = mergedInputs.putting(key, input) }
        val updated =
            created.copy(
                params = mergedParams,
                inputs = mergedInputs,
                modeId = modeId ?: created.modeId,
            )
        return spliced.copy(nodes = spliced.nodes.putting(nodeId, updated))
    }
}
