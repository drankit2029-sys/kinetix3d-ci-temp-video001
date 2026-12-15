/*
 * Kinetix3D Studio — core-model
 * Pure-JVM node-graph topology surgery: full-graph cycle detection,
 * auto-splice insertion, upstream-preserving splice, rewiring delete and
 * linear-chain reordering. Zero Compose/Android imports.
 */

package com.kinetix3d.model

import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentMap
import kotlin.math.abs

object NodeGraphTopologyHelper {
    /** Matches NodeStudioCanvas pixel-scale world coordinates (220.dp * density). */
    const val DEFAULT_WORLD_DENSITY_PX: Float = 2.625f

    private fun primaryInSocket(schema: KinetixOperatorSchema?): String? =
        schema
            ?.sockets
            ?.firstOrNull { it.direction == SocketDirection.INPUT && it.dataType == SocketDataType.IMAGE }
            ?.name

    private fun primaryOutSocket(schema: KinetixOperatorSchema?): String =
        schema?.sockets?.firstOrNull { it.direction == SocketDirection.OUTPUT }?.name ?: "out"

    private fun depsOf(
        nodes: Map<String, GraphNode>,
        nodeId: String,
    ): List<String> =
        nodes[nodeId]
            ?.inputs
            ?.values
            ?.filterIsInstance<NodeInput.FromNode>()
            ?.map { it.nodeId }
            ?.filter { it in nodes }
            ?.distinct()
            .orEmpty()

    private class DfsFrame(
        val id: String,
        val deps: List<String>,
        var idx: Int,
    )

    /**
     * Iterative 3-color DFS (WHITE=0, GRAY=1, BLACK=2) over EVERY node, incl.
     * disconnected subgraphs. Explicit [ArrayDeque] stack => O(1) JVM call depth,
     * so 10,000-node chains cannot overflow.
     */
    fun hasAnyCycle(graph: NodeGraph): Boolean {
        val color = HashMap<String, Int>(graph.nodes.size)
        for (start in graph.nodes.keys) {
            if ((color[start] ?: 0) != 0) continue
            val stack = ArrayDeque<DfsFrame>()
            color[start] = 1
            stack.addLast(DfsFrame(start, depsOf(graph.nodes, start), 0))
            while (stack.isNotEmpty()) {
                val frame = stack.last()
                if (frame.idx < frame.deps.size) {
                    val dep = frame.deps[frame.idx]
                    frame.idx++
                    when (color[dep] ?: 0) {
                        1 -> {
                            return true
                        }

                        0 -> {
                            color[dep] = 1
                            stack.addLast(DfsFrame(dep, depsOf(graph.nodes, dep), 0))
                        }

                        else -> {}
                    }
                } else {
                    color[frame.id] = 2
                    stack.removeLast()
                }
            }
        }
        return false
    }

    /**
     * True when adding the edge `fromNodeId -> toNodeId` (to depends on from) would
     * introduce a cycle anywhere: self-loop, upstream reachability from `from` to
     * `to`, or any pre-existing cycle in the candidate graph.
     */
    fun wouldCreateCycle(
        graph: NodeGraph,
        fromNodeId: String,
        toNodeId: String,
    ): Boolean {
        if (fromNodeId == toNodeId) return true
        if (fromNodeId !in graph.nodes || toNodeId !in graph.nodes) return true
        // Walk upstream (dependencies) from `from`; reaching `to` closes a loop.
        val seen = HashSet<String>()
        val stack = ArrayDeque<String>()
        stack.addLast(fromNodeId)
        while (stack.isNotEmpty()) {
            val cur = stack.removeLast()
            if (!seen.add(cur)) continue
            for (dep in depsOf(graph.nodes, cur)) {
                if (dep == toNodeId) return true
                stack.addLast(dep)
            }
        }
        if (hasAnyCycle(graph)) return true
        val target = graph.nodes.getValue(toNodeId)
        val probeSocket =
            when {
                "clipSource" in target.inputs -> "clipSource"
                target.inputs.isNotEmpty() -> target.inputs.keys.first()
                else -> "__cycle_probe"
            }
        val candidate =
            graph.copy(
                nodes =
                    graph.nodes.putting(
                        toNodeId,
                        target.copy(inputs = target.inputs.putting(probeSocket, NodeInput.FromNode(fromNodeId))),
                    ),
            )
        return hasAnyCycle(candidate)
    }

    /**
     * Verifies that [fromNodeId].[fromSocket] is a declared OUTPUT socket and
     * [toNodeId].[toSocket] is a declared INPUT socket with matching [SocketDataType].
     * Returns `false` if either node or socket does not exist in [graph] / [registry].
     */
    fun areSocketsCompatible(
        graph: NodeGraph,
        fromNodeId: String,
        fromSocket: String,
        toNodeId: String,
        toSocket: String,
        registry: KinetixPluginRegistry = KinetixPluginRegistry.default,
    ): Boolean {
        val fromNode = graph.nodes[fromNodeId] ?: return false
        val toNode = graph.nodes[toNodeId] ?: return false
        val fromSpec =
            resolveSocketSpec(fromNode, fromSocket, SocketDirection.OUTPUT, registry) ?: return false
        val toSpec =
            resolveSocketSpec(toNode, toSocket, SocketDirection.INPUT, registry) ?: return false
        return fromSpec.dataType == toSpec.dataType
    }

    /**
     * Declared socket spec for [socketName] on [node], resolving the built-in IO boundary
     * aliases ("out" on GROUP_INPUT, "clipSource" on GROUP_OUTPUT) in addition to the
     * registry-declared schema sockets.
     */
    private fun resolveSocketSpec(
        node: GraphNode,
        socketName: String,
        direction: SocketDirection,
        registry: KinetixPluginRegistry,
    ): SocketSpec? {
        val declared =
            registry
                .byId(node.schemaId)
                ?.sockets
                ?.firstOrNull { it.name == socketName && it.direction == direction }
        if (declared != null) return declared
        if (node.schemaId == NodeSchemaIds.GROUP_INPUT && direction == SocketDirection.OUTPUT) {
            if (socketName == "clipSource" || socketName == "out") {
                return SocketSpec(socketName, SocketDirection.OUTPUT, SocketDataType.IMAGE)
            }
        }
        if (node.schemaId == NodeSchemaIds.GROUP_OUTPUT && direction == SocketDirection.INPUT &&
            socketName == "clipSource"
        ) {
            return SocketSpec("clipSource", SocketDirection.INPUT, SocketDataType.IMAGE)
        }
        return null
    }

    fun insertOperatorAutoSplice(
        graph: NodeGraph,
        schemaId: String,
        modeId: String?,
        newNodeId: String,
        anchorNodeId: String? = null,
        densityPx: Float = DEFAULT_WORLD_DENSITY_PX,
        registry: KinetixPluginRegistry = KinetixPluginRegistry.default,
    ): NodeGraph {
        val schema = registry.byId(schemaId) ?: return graph
        if (newNodeId in graph.nodes) return graph
        val resolvedMode = modeId ?: schema.modes.firstOrNull()?.modeId
        val primaryIn = primaryInSocket(schema)
        val primaryOut = primaryOutSocket(schema)

        data class WireEnd(
            val nodeId: String,
            val socket: String,
        )

        var upstream: WireEnd? = null
        var downstream: WireEnd? = null

        if (anchorNodeId != null && anchorNodeId != NodeSchemaIds.GROUP_OUTPUT && anchorNodeId in graph.nodes) {
            // Case A: first downstream consumer of the anchor.
            var found: Pair<GraphNode, String>? = null
            for (socket in listOf("clipSource", "base")) {
                val d =
                    graph.nodes.values
                        .sortedBy { it.nodeId }
                        .firstOrNull { (it.inputs[socket] as? NodeInput.FromNode)?.nodeId == anchorNodeId }
                if (d != null) {
                    found = d to socket
                    break
                }
            }
            if (found != null) {
                val (d, socket) = found
                val link = d.inputs[socket] as NodeInput.FromNode
                upstream = WireEnd(anchorNodeId, link.outputSocket)
                downstream = WireEnd(d.nodeId, socket)
            } else if (NodeSchemaIds.GROUP_OUTPUT in graph.nodes) {
                val anchorOut =
                    primaryOutSocket(registry.byId(graph.nodes.getValue(anchorNodeId).schemaId))
                upstream = WireEnd(anchorNodeId, anchorOut)
                downstream = WireEnd(NodeSchemaIds.GROUP_OUTPUT, "clipSource")
            }
        }
        if (upstream == null || downstream == null) {
            // Case B: splice into the GROUP_OUTPUT.clipSource wire.
            upstream = null
            downstream = null
            val outNode = graph.nodes[NodeSchemaIds.GROUP_OUTPUT]
            val tail = outNode?.inputs?.get("clipSource") as? NodeInput.FromNode
            if (tail != null && tail.nodeId in graph.nodes) {
                upstream = WireEnd(tail.nodeId, tail.outputSocket)
                downstream = WireEnd(NodeSchemaIds.GROUP_OUTPUT, "clipSource")
            } else if (NodeSchemaIds.GROUP_INPUT in graph.nodes && outNode != null) {
                upstream = WireEnd(NodeSchemaIds.GROUP_INPUT, "clipSource")
                downstream = WireEnd(NodeSchemaIds.GROUP_OUTPUT, "clipSource")
            } else {
                return graph
            }
        }
        val up = upstream
        val down = downstream

        val hGap = 280f * densityPx
        val collideX = 240f * densityPx
        val collideY = 120f * densityPx
        val vStep = 140f * densityPx
        val upPos = graph.nodes[up.nodeId]?.canvasPosition ?: Vec2.ZERO
        val downPos = graph.nodes[down.nodeId]?.canvasPosition ?: Vec2.ZERO
        var newPos =
            if (abs(downPos.x - upPos.x) >= hGap) {
                Vec2((upPos.x + downPos.x) / 2f, (upPos.y + downPos.y) / 2f)
            } else {
                Vec2(upPos.x + hGap, upPos.y)
            }
        val basePos = newPos

        fun collides(pos: Vec2): Boolean =
            graph.nodes.values.any { other ->
                abs(other.canvasPosition.x - pos.x) < collideX && abs(other.canvasPosition.y - pos.y) < collideY
            }

        var k = 1
        while (collides(newPos)) {
            val offset =
                if (k % 2 == 1) {
                    ((k + 1) / 2) * vStep
                } else {
                    -((k / 2) * vStep)
                }
            newPos = Vec2(basePos.x, basePos.y + offset)
            k++
            if (k > 10_000) break
        }

        val newInputs =
            if (primaryIn != null) {
                persistentMapOf(primaryIn to NodeInput.FromNode(up.nodeId, up.socket))
            } else {
                persistentMapOf()
            }
        val newNode =
            GraphNode(
                nodeId = newNodeId,
                schemaId = schemaId,
                inputs = newInputs,
                modeId = resolvedMode,
                canvasPosition = newPos,
            )

        var nodes = graph.nodes.putting(newNodeId, newNode)
        val downNode = nodes.getValue(down.nodeId)
        nodes =
            nodes.putting(
                down.nodeId,
                downNode.copy(inputs = downNode.inputs.putting(down.socket, NodeInput.FromNode(newNodeId, primaryOut))),
            )
        val groupOut = nodes[NodeSchemaIds.GROUP_OUTPUT]
        if (groupOut != null && groupOut.canvasPosition.x <= newPos.x + collideX) {
            nodes =
                nodes.putting(
                    NodeSchemaIds.GROUP_OUTPUT,
                    groupOut.copy(canvasPosition = Vec2(newPos.x + hGap, groupOut.canvasPosition.y)),
                )
        }
        val candidate = graph.copy(nodes = nodes)
        if (hasAnyCycle(candidate)) return graph
        if (candidate.topoSort() !is TopoSortResult.Success) return graph
        return candidate
    }

    fun spliceNodePreservingUpstream(
        graph: NodeGraph,
        toNodeId: String,
        toSocket: String,
        nodeId: String,
        newPosition: Vec2? = null,
        registry: KinetixPluginRegistry = KinetixPluginRegistry.default,
    ): NodeGraph {
        val target = graph.nodes[toNodeId] ?: return graph
        val spliced = graph.nodes[nodeId] ?: return graph
        if (nodeId == toNodeId || nodeId == NodeSchemaIds.GROUP_INPUT || nodeId == NodeSchemaIds.GROUP_OUTPUT) {
            return graph
        }
        val schema = registry.byId(spliced.schemaId)
        val primaryIn = primaryInSocket(schema)
        val existingUpstream = target.inputs[toSocket]
        var splicedInputs = spliced.inputs
        if (existingUpstream is NodeInput.FromNode && existingUpstream.nodeId != nodeId && primaryIn != null) {
            splicedInputs = splicedInputs.putting(primaryIn, existingUpstream)
        }
        val updatedSpliced =
            spliced.copy(
                inputs = splicedInputs,
                canvasPosition = newPosition ?: spliced.canvasPosition,
            )
        val updatedTarget =
            target.copy(
                inputs = target.inputs.putting(toSocket, NodeInput.FromNode(nodeId, primaryOutSocket(schema))),
            )
        val nodes = graph.nodes.putting(nodeId, updatedSpliced).putting(toNodeId, updatedTarget)
        val candidate = graph.copy(nodes = nodes)
        if (hasAnyCycle(candidate)) return graph
        return candidate
    }

    fun deleteNodeWithRewire(
        graph: NodeGraph,
        nodeId: String,
    ): NodeGraph {
        if (nodeId == NodeSchemaIds.GROUP_INPUT || nodeId == NodeSchemaIds.GROUP_OUTPUT) return graph
        val victim = graph.nodes[nodeId] ?: return graph
        val upstream: NodeInput.FromNode? =
            (victim.inputs["clipSource"] as? NodeInput.FromNode)
                ?: (victim.inputs["base"] as? NodeInput.FromNode)
        val nodes =
            graph.nodes
                .filterKeys { it != nodeId }
                .mapValues { (_, node) ->
                    var inputs = node.inputs
                    for ((key, input) in node.inputs) {
                        if (input is NodeInput.FromNode && input.nodeId == nodeId) {
                            inputs =
                                if (upstream != null) {
                                    inputs.putting(key, upstream)
                                } else {
                                    inputs.remove(key)
                                }
                        }
                    }
                    node.copy(inputs = inputs)
                }.toPersistentMap()
        return graph.copy(nodes = nodes)
    }

    fun orderedEffectChain(graph: NodeGraph): List<GraphNode> {
        val ordered =
            when (val result = graph.topoSort()) {
                is TopoSortResult.Success -> result.order.mapNotNull { graph.nodes[it] }
                else -> graph.nodes.values.toList()
            }
        val main =
            ordered.filter {
                it.nodeId != NodeSchemaIds.GROUP_INPUT && it.nodeId != NodeSchemaIds.GROUP_OUTPUT
            }
        val connectedIds = main.map { it.nodeId }.toSet()
        val disconnected =
            graph.nodes.values.filter {
                it.nodeId != NodeSchemaIds.GROUP_INPUT &&
                    it.nodeId != NodeSchemaIds.GROUP_OUTPUT &&
                    it.nodeId !in connectedIds
            }
        return main + disconnected
    }

    fun reorderEffectInChain(
        graph: NodeGraph,
        nodeId: String,
        delta: Int,
        registry: KinetixPluginRegistry = KinetixPluginRegistry.default,
    ): NodeGraph {
        if (delta != 1 && delta != -1) return graph
        val chain = orderedEffectChain(graph)
        val idx = chain.indexOfFirst { it.nodeId == nodeId }
        if (idx < 0) return graph
        val otherIdx = idx + delta
        if (otherIdx !in chain.indices) return graph
        val i1 = minOf(idx, otherIdx)
        val first = chain[i1]
        val second = chain[i1 + 1]
        // Both must sit on the primary linear clipSource chain: second consumes first.
        val link = second.inputs["clipSource"] as? NodeInput.FromNode ?: return graph
        if (link.nodeId != first.nodeId) return graph
        // Fan-out safety: swapping is only well-defined when first feeds nothing but
        // second. Any side consumer means first is a hub, not a linear chain segment.
        val firstHasSideConsumer =
            graph.nodes.values.any { node ->
                node.nodeId != second.nodeId &&
                    node.inputs.values.any { it is NodeInput.FromNode && it.nodeId == first.nodeId }
            }
        if (firstHasSideConsumer) return graph
        val firstSchema = registry.byId(first.schemaId)
        val secondSchema = registry.byId(second.schemaId)
        val firstOut = primaryOutSocket(firstSchema)
        val secondOut = primaryOutSocket(secondSchema)
        val prevInput = first.inputs["clipSource"]
        var nodes = graph.nodes
        // second takes first's old upstream (or loses the wire)
        val newSecond =
            second.copy(
                inputs =
                    if (prevInput is NodeInput.FromNode) {
                        second.inputs.putting("clipSource", prevInput)
                    } else {
                        second.inputs.remove("clipSource")
                    },
            )
        // first now consumes second, on SECOND's declared output socket
        val newFirst =
            first.copy(
                inputs = first.inputs.putting("clipSource", NodeInput.FromNode(second.nodeId, secondOut)),
            )
        nodes = nodes.putting(first.nodeId, newFirst).putting(second.nodeId, newSecond)
        // every downstream consumer of second (all sockets, no early break) now consumes first
        for ((id, node) in nodes) {
            if (id == first.nodeId || id == second.nodeId) continue
            var inputs = node.inputs
            var changed = false
            for ((socketKey, input) in node.inputs) {
                if (input is NodeInput.FromNode && input.nodeId == second.nodeId) {
                    inputs = inputs.putting(socketKey, NodeInput.FromNode(first.nodeId, firstOut))
                    changed = true
                }
            }
            if (changed) nodes = nodes.putting(id, node.copy(inputs = inputs))
        }
        // swap canvasPosition.x atomically (y preserved per node)
        val f = nodes.getValue(first.nodeId)
        val s = nodes.getValue(second.nodeId)
        nodes =
            nodes
                .putting(first.nodeId, f.copy(canvasPosition = Vec2(s.canvasPosition.x, f.canvasPosition.y)))
                .putting(second.nodeId, s.copy(canvasPosition = Vec2(f.canvasPosition.x, s.canvasPosition.y)))
        val candidate = graph.copy(nodes = nodes)
        if (hasAnyCycle(candidate)) return graph
        return candidate
    }

    /** Builds the canonical passthrough graph used by text-clip creation. */
    internal fun graphOf(nodes: List<GraphNode>): NodeGraph =
        NodeGraph(nodes = nodes.associateBy { it.nodeId }.toPersistentMap())
}
