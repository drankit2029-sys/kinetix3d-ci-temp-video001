/*
 * Kinetix3D Studio — :ui-studio
 * Single-transaction color-suite wheel commit extracted from
 * InspectorFxRootPanel.kt.
 */

package com.kinetix3d.ui.inspector

import com.kinetix3d.model.KinetixPluginRegistry
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeGraphTopologyHelper
import com.kinetix3d.model.ParamChannel

/** Upserts the color-suite node and writes a wheel's RGB channels (1 transaction). */
internal fun upsertColorWheel(
    graph: NodeGraph,
    wheelKey: String,
    rgb: ColorWheelRgb,
    registry: KinetixPluginRegistry = KinetixPluginRegistry.default,
): NodeGraph {
    val channels =
        mapOf(
            wheelKey to ParamChannel.constant(rgb.r),
            "$wheelKey.y" to ParamChannel.constant(rgb.g),
            "$wheelKey.z" to ParamChannel.constant(rgb.b),
            "$wheelKey.w" to ParamChannel.constant(1f),
        )
    val existing = graph.nodes.values.firstOrNull { it.schemaId == "kinetix.color-suite" }
    if (existing != null) {
        var merged = existing.params
        channels.forEach { (key, channel) -> merged = merged.putting(key, channel) }
        return graph.copy(nodes = graph.nodes.putting(existing.nodeId, existing.copy(params = merged)))
    }
    val newNodeId = "color_suite_inspector"
    val spliced =
        NodeGraphTopologyHelper.insertOperatorAutoSplice(
            graph = graph,
            schemaId = "kinetix.color-suite",
            modeId = "cdl",
            newNodeId = newNodeId,
            registry = registry,
        )
    val created = spliced.nodes[newNodeId] ?: return graph
    var merged = created.params
    channels.forEach { (key, channel) -> merged = merged.putting(key, channel) }
    return spliced.copy(nodes = spliced.nodes.putting(newNodeId, created.copy(params = merged)))
}
