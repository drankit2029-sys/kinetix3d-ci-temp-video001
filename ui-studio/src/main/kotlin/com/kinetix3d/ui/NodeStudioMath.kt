/*
 * Kinetix3D Studio — :ui-studio
 * Pure-Kotlin node-studio geometry. Zero Android / Compose dependencies.
 *
 * Viewport pan/zoom (zoom clamped 0.35f..2.5f), exact screenToWorld/worldToScreen
 * round-trip, cubic-Bezier wire evaluation, minimum point-to-wire distance,
 * drag-node-onto-wire auto-splicing, >= 28.dp socket hit-testing, deterministic
 * topological auto-layout, and full-graph DFS cycle guard (including disconnected
 * subgraphs NodeGraph.topoSort() skips).
 */

package com.kinetix3d.ui

import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.SocketDataType
import com.kinetix3d.model.Vec2
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Finite-or-[fallback] guard shared by the geometry helpers below. */
private fun safeFinite(
    v: Float,
    fallback: Float = 0f,
): Float = if (v.isFinite()) v else fallback

object NodeStudioMath {
    // ------------------------------------------------------------------
    // Touch-target contract (see StudioWindowLayout.kt)
    // ------------------------------------------------------------------

    /** Absolute touch-target floor. */
    const val MIN_TOUCH_TARGET_FLOOR_DP = 24f

    /** Primary touch target on COMPACT_PORTRAIT / MEDIUM_FOLDABLE / EXPANDED_DESKTOP. */
    const val PRIMARY_TOUCH_TARGET_DP = 44f

    /** Primary touch target in COMPACT_LANDSCAPE. */
    const val COMPACT_LANDSCAPE_TOUCH_TARGET_DP = 32f

    /** + Add Node FAB touch target. */
    const val ADD_NODE_FAB_TOUCH_TARGET_DP = 48f

    /** Primary port action touch target. */
    const val PRIMARY_PORT_TOUCH_TARGET_DP = 48f

    /** Socket hit radius (>= 28.dp hit area; drawn socket may be smaller). */
    const val SOCKET_HIT_RADIUS_DP = 28f

    // ------------------------------------------------------------------
    // Viewport pan/zoom
    // ------------------------------------------------------------------

    /** Zoom lower bound. */
    const val ZOOM_MIN = 0.35f

    /** Zoom upper bound. */
    const val ZOOM_MAX = 2.5f

    /** Zoom neutral. */
    const val ZOOM_DEFAULT = 1f

    /** Clamp zoom to [ZOOM_MIN]..[ZOOM_MAX]; non-finite -> [ZOOM_DEFAULT]. */
    fun clampZoom(zoomScale: Float): Float {
        if (!zoomScale.isFinite()) return ZOOM_DEFAULT
        return zoomScale.coerceIn(ZOOM_MIN, ZOOM_MAX)
    }

    /** Screen px -> world. `world = (screen - pan) / clampZoom(zoom)`. */
    fun screenToWorld(
        screenPx: Vec2,
        panOffsetXPx: Float,
        panOffsetYPx: Float,
        zoomScale: Float,
    ): Vec2 {
        val z = clampZoom(zoomScale)
        val x = (safeFinite(screenPx.x) - safeFinite(panOffsetXPx)) / z
        val y = (safeFinite(screenPx.y) - safeFinite(panOffsetYPx)) / z
        return if (x.isFinite() && y.isFinite()) Vec2(x, y) else Vec2.ZERO
    }

    /** World -> screen px. `screen = world * clampZoom(zoom) + pan`. */
    fun worldToScreen(
        world: Vec2,
        panOffsetXPx: Float,
        panOffsetYPx: Float,
        zoomScale: Float,
    ): Vec2 {
        val z = clampZoom(zoomScale)
        val x = safeFinite(world.x) * z + safeFinite(panOffsetXPx)
        val y = safeFinite(world.y) * z + safeFinite(panOffsetYPx)
        return if (x.isFinite() && y.isFinite()) Vec2(x, y) else Vec2.ZERO
    }

    /**
     * Zoom by [newZoomScale] around [pivotScreenPx] keeping the world point under
     * the pivot stationary. Returns adjusted pan.
     */
    fun panOffsetForZoomAround(
        panOffsetXPx: Float,
        panOffsetYPx: Float,
        zoomScale: Float,
        pivotScreenPx: Vec2,
        newZoomScale: Float,
    ): Vec2 {
        val zOld = clampZoom(zoomScale)
        val zNew = clampZoom(newZoomScale)
        val worldPivot = screenToWorld(pivotScreenPx, panOffsetXPx, panOffsetYPx, zOld)
        val x = safeFinite(pivotScreenPx.x) - worldPivot.x * zNew
        val y = safeFinite(pivotScreenPx.y) - worldPivot.y * zNew
        return if (x.isFinite() && y.isFinite()) Vec2(x, y) else Vec2.ZERO
    }

    // ------------------------------------------------------------------
    // Cubic-Bezier wires
    // ------------------------------------------------------------------

    /** Evaluate cubic Bezier B(t), t clamped to 0..1. */
    fun evalCubicBezier(
        p0: Vec2,
        p1: Vec2,
        p2: Vec2,
        p3: Vec2,
        t: Float,
    ): Vec2 {
        val u = if (t.isFinite()) t.coerceIn(0f, 1f) else 0f
        val mt = 1f - u
        val a = mt * mt * mt
        val b = 3f * mt * mt * u
        val c = 3f * mt * u * u
        val d = u * u * u
        val x = a * safeFinite(p0.x) + b * safeFinite(p1.x) + c * safeFinite(p2.x) + d * safeFinite(p3.x)
        val y = a * safeFinite(p0.y) + b * safeFinite(p1.y) + c * safeFinite(p2.y) + d * safeFinite(p3.y)
        return if (x.isFinite() && y.isFinite()) Vec2(x, y) else Vec2.ZERO
    }

    /** Minimum distance from [point] to cubic-Bezier [wire]. */
    fun minDistanceToWire(
        point: Vec2,
        wire: WireGeometry,
        samples: Int = DEFAULT_WIRE_DISTANCE_SAMPLES,
    ): Float {
        if (!point.x.isFinite() || !point.y.isFinite()) return Float.POSITIVE_INFINITY
        val n = max(MIN_WIRE_DISTANCE_SAMPLES, samples)
        // Dense polyline + point-to-segment minima, track best parameter...
        val points = ArrayList<Vec2>(n + 1)
        for (i in 0..n) {
            points.add(wire.pointAt(i.toFloat() / n))
        }
        var bestDist = Float.POSITIVE_INFINITY
        var bestT = 0f
        val step = 1f / n
        for (i in 0 until n) {
            val a = points[i]
            val b = points[i + 1]
            val d = pointToSegmentDistance(point, a, b)
            if (d < bestDist) {
                bestDist = d
                bestT = (i + 0.5f) * step
            }
        }
        // ...then local ternary refinement around the best sample interval.
        var lo = max(0f, bestT - step)
        var hi = min(1f, bestT + step)
        repeat(REFINE_ITERATIONS) {
            val m1 = lo + (hi - lo) / 3f
            val m2 = hi - (hi - lo) / 3f
            val d1 = distance(point, wire.pointAt(m1))
            val d2 = distance(point, wire.pointAt(m2))
            if (d1 <= d2) hi = m2 else lo = m1
        }
        val refined = distance(point, wire.pointAt((lo + hi) / 2f))
        return min(bestDist, refined)
    }

    /**
     * Drag-node-onto-wire auto-splice: nearest wire whose minimum distance to
     * [dragCenter] is <= [hitThresholdPx]; null if none. Deterministic tie-break
     * on [WireGeometry.id]. Inputs in screen px.
     */
    fun findSpliceWire(
        dragCenter: Vec2,
        wires: List<WireGeometry>,
        hitThresholdPx: Float,
    ): WireGeometry? {
        if (!dragCenter.x.isFinite() || !dragCenter.y.isFinite()) return null
        if (!hitThresholdPx.isFinite() || hitThresholdPx < 0f) return null
        return wires
            .mapNotNull { wire ->
                val d = minDistanceToWire(dragCenter, wire)
                if (d <= hitThresholdPx) wire to d else null
            }.sortedWith(compareBy({ it.second }, { it.first.id }))
            .firstOrNull()
            ?.first
    }

    // ------------------------------------------------------------------
    // Port socket hit-testing (>= 28.dp)
    // ------------------------------------------------------------------

    /** Effective socket hit radius in px; never below [SOCKET_HIT_RADIUS_DP]. */
    fun socketHitRadiusPx(
        density: Float,
        hitRadiusDp: Float = SOCKET_HIT_RADIUS_DP,
    ): Float {
        val d = if (density.isFinite() && density > 0f) density else 1f
        val dp = if (hitRadiusDp.isFinite()) hitRadiusDp else SOCKET_HIT_RADIUS_DP
        return max(SOCKET_HIT_RADIUS_DP, dp) * d
    }

    /** Socket hit test; inclusive boundary; enforces >= 28.dp effective radius. */
    fun isSocketHit(
        touchPx: Vec2,
        socketCenterPx: Vec2,
        density: Float,
        hitRadiusDp: Float = SOCKET_HIT_RADIUS_DP,
    ): Boolean {
        if (!touchPx.x.isFinite() || !touchPx.y.isFinite()) return false
        if (!socketCenterPx.x.isFinite() || !socketCenterPx.y.isFinite()) return false
        return distance(touchPx, socketCenterPx) <= socketHitRadiusPx(density, hitRadiusDp)
    }

    // ------------------------------------------------------------------
    // Socket badges (accessible single-letter; color-coded)
    // ------------------------------------------------------------------

    /** Accessible single-letter socket badge + color. */
    data class SocketBadge(
        val letter: String,
        val argb: Long,
        val typeName: String,
    )

    /** Socket type -> badge. I blue, M orange, P green, G purple, T teal. */
    fun socketBadgeFor(type: SocketDataType): SocketBadge =
        when (type) {
            SocketDataType.IMAGE -> SocketBadge("I", 0xFF38BDF8L, "Image")
            SocketDataType.MASK -> SocketBadge("M", 0xFFFB923CL, "Mask")
            SocketDataType.POINTS -> SocketBadge("P", 0xFF4ADE80L, "Points")
            SocketDataType.GEOMETRY -> SocketBadge("G", 0xFFC084FCL, "Geometry")
            SocketDataType.TEXT -> SocketBadge("T", 0xFF2DD4BFL, "Text")
            SocketDataType.FLOAT -> SocketBadge("F", 0xFF94A3B8L, "Float")
            SocketDataType.VEC3 -> SocketBadge("V", 0xFFA78BFAL, "Vec3")
            SocketDataType.COLOR -> SocketBadge("C", 0xFFF472B6L, "Color")
        }

    // ------------------------------------------------------------------
    // Node header control hit rects (NS-01: hit-test == render parity)
    // ------------------------------------------------------------------

    /** Screen-space hit rects for the Bypass (fx) and Delete (X) header controls. */
    data class HeaderControlRects(
        val bypassLeft: Float,
        val bypassTop: Float,
        val bypassRight: Float,
        val bypassBottom: Float,
        val deleteLeft: Float,
        val deleteTop: Float,
        val deleteRight: Float,
        val deleteBottom: Float,
    )

    /**
     * Exact header-control hit rects matching drawNode's zoom-scaled glyphs:
     * each rect is expanded symmetrically around its drawn center to
     * `max(controlDraw, minTouchPx)`, then Bypass/Delete are clamped at their
     * midpoint so the two touch targets are strictly disjoint at every zoom.
     */
    fun computeHeaderControlHitRects(
        nodeTopLeftScreen: Vec2,
        nodeWidthWorld: Float,
        zoom: Float,
        densityPx: Float,
        controlDrawDp: Float,
        minTouchPx: Float,
    ): HeaderControlRects {
        val z = clampZoom(zoom)
        val safeX = safeFinite(nodeTopLeftScreen.x)
        val safeY = safeFinite(nodeTopLeftScreen.y)
        val safeDensity = if (densityPx.isFinite() && densityPx > 0f) densityPx else 1f
        val safeControlDrawDp = if (controlDrawDp.isFinite() && controlDrawDp > 0f) controlDrawDp else 0f
        val safeMinTouch = if (minTouchPx.isFinite()) minTouchPx.coerceAtLeast(0f) else 0f
        val zero = HeaderControlRects(safeX, safeY, safeX, safeY, safeX, safeY, safeX, safeY)
        if (!nodeWidthWorld.isFinite() || nodeWidthWorld <= 0f) return zero
        // Double intermediates so extreme finite inputs never overflow before the final Float conversion.
        val widthPx = nodeWidthWorld.toDouble() * z.toDouble()
        val controlDraw = safeControlDrawDp.toDouble() * safeDensity.toDouble() * z.toDouble()
        val controlTop = safeY.toDouble() + 4.0 * safeDensity.toDouble() * z.toDouble()
        val deleteLeft = safeX.toDouble() + widthPx - controlDraw - 4.0 * safeDensity.toDouble() * z.toDouble()
        val bypassLeft = deleteLeft - controlDraw - 4.0 * safeDensity.toDouble() * z.toDouble()
        val bypassCenterX = bypassLeft + controlDraw / 2.0
        val deleteCenterX = deleteLeft + controlDraw / 2.0
        val centerY = controlTop + controlDraw / 2.0
        val midX = (bypassCenterX + deleteCenterX) * 0.5
        val half = max(controlDraw, safeMinTouch.toDouble()) / 2.0
        val rects =
            HeaderControlRects(
                bypassLeft = (bypassCenterX - half).toFloat(),
                bypassTop = (centerY - half).toFloat(),
                bypassRight = min(bypassCenterX + half, midX).toFloat(),
                bypassBottom = (centerY + half).toFloat(),
                deleteLeft = max(deleteCenterX - half, midX).toFloat(),
                deleteTop = (centerY - half).toFloat(),
                deleteRight = (deleteCenterX + half).toFloat(),
                deleteBottom = (centerY + half).toFloat(),
            )
        return if (rects.isFiniteRect()) rects else zero
    }

    /** True when every header-control coordinate survived the Float conversion. */
    private fun HeaderControlRects.isFiniteRect(): Boolean =
        bypassLeft.isFinite() &&
            bypassTop.isFinite() &&
            bypassRight.isFinite() &&
            bypassBottom.isFinite() &&
            deleteLeft.isFinite() &&
            deleteTop.isFinite() &&
            deleteRight.isFinite() &&
            deleteBottom.isFinite()

    // ------------------------------------------------------------------
    // Deterministic topological auto-layout
    // ------------------------------------------------------------------

    /** Horizontal spacing between layers. */
    const val AUTO_LAYOUT_COLUMN_SPACING = 280f

    /** Vertical spacing between rows within a layer. */
    const val AUTO_LAYOUT_ROW_SPACING = 150f

    /**
     * Deterministic layered topological auto-layout over EVERY node (connected
     * or disconnected). Layer = longest upstream chain; within-layer order by
     * node id. Returns a sorted map keyed by node id. Cyclic leftovers are
     * appended deterministically after acyclic nodes.
     */
    fun computeAutoLayout(graph: NodeGraph): Map<String, Vec2> {
        val ids = graph.nodes.keys.sorted()
        if (ids.isEmpty()) return emptyMap()

        val upstream = upstreamAdjacency(graph)
        val downstream = downstreamAdjacency(graph, ids)
        val order = topoOrderAll(ids, upstream, downstream)

        // Longest-path layering in topological order.
        val layer = HashMap<String, Int>(ids.size)
        for (id in order) {
            val ups = upstream[id].orEmpty().filter { it != id && it in graph.nodes }
            val l = if (ups.isEmpty()) 0 else ups.maxOf { (layer[it] ?: -1) + 1 }
            layer[id] = max(0, l)
        }

        val byLayer = ids.groupBy { layer[it] ?: 0 }
        val result = LinkedHashMap<String, Vec2>(ids.size)
        for ((layerIndex, layerIds) in byLayer.entries.sortedBy { it.key }) {
            layerIds.sorted().forEachIndexed { row, id ->
                result[id] =
                    Vec2(
                        layerIndex * AUTO_LAYOUT_COLUMN_SPACING,
                        row * AUTO_LAYOUT_ROW_SPACING,
                    )
            }
        }
        return result.toSortedMap()
    }

    // ------------------------------------------------------------------
    // Full-graph DFS cycle guard
    // ------------------------------------------------------------------

    /** True iff the full graph (every node, connected or not) contains a cycle. */
    fun hasCycleFullGraph(graph: NodeGraph): Boolean {
        val ids = graph.nodes.keys.sorted()
        val outputs = outputsAdjacency(graph)
        return hasCycle(ids, outputs)
    }

    /**
     * Full-graph DFS cycle guard: would adding edge [fromNodeId] -> [toNodeId]
     * (toNodeId's input now reads fromNodeId's output) create a cycle —
     * including in disconnected subgraphs NodeGraph.topoSort() skips?
     */
    fun wouldCreateCycle(
        graph: NodeGraph,
        fromNodeId: String,
        toNodeId: String,
    ): Boolean {
        if (fromNodeId.isBlank() || toNodeId.isBlank()) return false
        if (fromNodeId == toNodeId) return true
        val ids = (graph.nodes.keys + fromNodeId + toNodeId).toSortedSet()
        val outputs = outputsAdjacency(graph).toMutableMap()
        outputs.getOrPut(fromNodeId) { mutableListOf() }.add(toNodeId)
        return hasCycle(ids.toList(), outputs)
    }

    // ------------------------------------------------------------------
    // Graph wire extraction
    // ------------------------------------------------------------------

    /** All node-to-node wires in [graph], deterministic order. */
    fun wiresOf(graph: NodeGraph): List<NodeWire> =
        graph.nodes.values
            .flatMap { node ->
                node.inputs.entries.mapNotNull { (toSocket, input) ->
                    if (input is NodeInput.FromNode) {
                        NodeWire(
                            fromNodeId = input.nodeId,
                            fromSocket = input.outputSocket,
                            toNodeId = node.nodeId,
                            toSocket = toSocket,
                        )
                    } else {
                        null
                    }
                }
            }.sortedWith(compareBy({ it.fromNodeId }, { it.fromSocket }, { it.toNodeId }, { it.toSocket }))

    // ------------------------------------------------------------------
    // internals
    // ------------------------------------------------------------------

    const val DEFAULT_WIRE_DISTANCE_SAMPLES = 32
    const val MIN_WIRE_DISTANCE_SAMPLES = 4
    const val REFINE_ITERATIONS = 24

    private fun distance(
        a: Vec2,
        b: Vec2,
    ): Float = hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()).toFloat()

    private fun pointToSegmentDistance(
        p: Vec2,
        a: Vec2,
        b: Vec2,
    ): Float {
        // Double intermediates: extreme finite endpoints must never overflow lenSq to Infinity.
        val ax = a.x.toDouble()
        val ay = a.y.toDouble()
        val dx = b.x.toDouble() - ax
        val dy = b.y.toDouble() - ay
        val lenSq = dx * dx + dy * dy
        if (!lenSq.isFinite() || lenSq <= 1e-12) return distance(p, a)
        val px = p.x.toDouble() - ax
        val py = p.y.toDouble() - ay
        val t = ((px * dx + py * dy) / lenSq).coerceIn(0.0, 1.0)
        val projX = ax + t * dx
        val projY = ay + t * dy
        val dist = hypot(p.x.toDouble() - projX, p.y.toDouble() - projY).toFloat()
        return if (dist.isFinite()) dist else distance(p, a)
    }

    private fun upstreamAdjacency(graph: NodeGraph): Map<String, List<String>> =
        graph.nodes.keys.associateWith { id ->
            graph.nodes
                .getValue(id)
                .inputs
                .values
                .filterIsInstance<NodeInput.FromNode>()
                .map { it.nodeId }
                .filter { it in graph.nodes }
                .distinct()
                .sorted()
        }

    private fun downstreamAdjacency(
        graph: NodeGraph,
        ids: List<String>,
    ): Map<String, List<String>> {
        val downstream = HashMap<String, MutableList<String>>()
        for (id in ids) downstream[id] = mutableListOf()
        for (id in ids) {
            for (up in graph.nodes
                .getValue(id)
                .inputs.values
                .filterIsInstance<NodeInput.FromNode>()) {
                if (up.nodeId in downstream && up.nodeId != id) downstream.getValue(up.nodeId).add(id)
            }
        }
        downstream.values.forEach { it.sort() }
        return downstream
    }

    private fun outputsAdjacency(graph: NodeGraph): Map<String, MutableList<String>> {
        val outputs = HashMap<String, MutableList<String>>()
        for (id in graph.nodes.keys) outputs[id] = mutableListOf()
        for ((id, node) in graph.nodes) {
            for (input in node.inputs.values.filterIsInstance<NodeInput.FromNode>()) {
                outputs.getOrPut(input.nodeId) { mutableListOf() }.add(id)
            }
        }
        outputs.values.forEach { it.sort() }
        return outputs
    }

    /** Deterministic Kahn topo order over ALL nodes; cycle leftovers appended sorted. */
    private fun topoOrderAll(
        ids: List<String>,
        upstream: Map<String, List<String>>,
        downstream: Map<String, List<String>>,
    ): List<String> {
        val indegree = ids.associateWith { upstream[it].orEmpty().size }.toMutableMap()
        val remaining = ids.toMutableSet()
        val result = ArrayList<String>(ids.size)
        while (remaining.isNotEmpty()) {
            val ready = remaining.filter { indegree[it] == 0 }.sorted()
            if (ready.isEmpty()) {
                // Cyclic leftovers: append deterministically.
                result.addAll(remaining.sorted())
                break
            }
            for (id in ready) {
                result.add(id)
                remaining.remove(id)
                for (child in downstream[id].orEmpty()) {
                    indegree.merge(child, -1, Int::plus)
                }
            }
        }
        return result
    }

    /** Iterative three-color DFS over [ids]; [outputs] edges node -> dependent. */
    private fun hasCycle(
        ids: List<String>,
        outputs: Map<String, List<String>>,
    ): Boolean {
        val state = HashMap<String, Int>(ids.size) // 1 = in-stack, 2 = done
        for (start in ids.sorted()) {
            if (state[start] != null) continue
            val stack = ArrayDeque<Frame>()
            state[start] = 1
            stack.addLast(Frame(start, outputs[start].orEmpty(), 0))
            while (stack.isNotEmpty()) {
                val frame = stack.removeLast()
                if (frame.nextIndex < frame.children.size) {
                    val child = frame.children[frame.nextIndex]
                    frame.nextIndex++
                    stack.addLast(frame)
                    when (state[child]) {
                        1 -> {
                            return true
                        }

                        null -> {
                            state[child] = 1
                            stack.addLast(Frame(child, outputs[child].orEmpty(), 0))
                        }

                        else -> {
                            Unit
                        }
                    }
                } else {
                    state[frame.nodeId] = 2
                }
            }
        }
        return false
    }

    private class Frame(
        val nodeId: String,
        val children: List<String>,
        var nextIndex: Int,
    )
}

/** Cubic-Bezier wire geometry in screen px. */
data class WireGeometry(
    val id: String,
    val p0: Vec2,
    val p1: Vec2,
    val p2: Vec2,
    val p3: Vec2,
) {
    fun pointAt(t: Float): Vec2 = NodeStudioMath.evalCubicBezier(p0, p1, p2, p3, t)

    /** Minimum distance from [point]. */
    fun distanceTo(point: Vec2): Float = NodeStudioMath.minDistanceToWire(point, this)

    companion object {
        const val DEFAULT_HORIZONTAL_OFFSET_PX = 48f

        /** Output-right -> input-left wire with horizontal control tangents. */
        fun between(
            id: String,
            from: Vec2,
            to: Vec2,
            horizontalOffsetPx: Float = DEFAULT_HORIZONTAL_OFFSET_PX,
        ): WireGeometry {
            val safeFrom = Vec2(safeFinite(from.x), safeFinite(from.y))
            val safeTo = Vec2(safeFinite(to.x), safeFinite(to.y))
            val baseOffset = if (horizontalOffsetPx.isFinite()) horizontalOffsetPx else DEFAULT_HORIZONTAL_OFFSET_PX
            val spanOffset = abs(safeTo.x - safeFrom.x) / 2f
            val offset = max(baseOffset, if (spanOffset.isFinite()) spanOffset else baseOffset)
            return WireGeometry(
                id = id,
                p0 = safeFrom,
                p1 = Vec2(safeFrom.x + offset, safeFrom.y),
                p2 = Vec2(safeTo.x - offset, safeTo.y),
                p3 = safeTo,
            )
        }
    }
}

/** One node-to-node connection (toSocket's input reads fromNodeId.fromSocket). */
data class NodeWire(
    val fromNodeId: String,
    val fromSocket: String,
    val toNodeId: String,
    val toSocket: String,
) {
    /** Stable wire id. */
    val wireId: String get() = "$fromNodeId.$fromSocket->$toNodeId.$toSocket"
}

/** Immutable viewport; pan in screen px, zoom clamped [NodeStudioMath.ZOOM_MIN]..[NodeStudioMath.ZOOM_MAX]. */
data class NodeViewport(
    val panOffsetXPx: Float = 0f,
    val panOffsetYPx: Float = 0f,
    val zoomScale: Float = NodeStudioMath.ZOOM_DEFAULT,
) {
    fun worldToScreen(world: Vec2): Vec2 = NodeStudioMath.worldToScreen(world, panOffsetXPx, panOffsetYPx, zoomScale)

    fun screenToWorld(screenPx: Vec2): Vec2 =
        NodeStudioMath.screenToWorld(screenPx, panOffsetXPx, panOffsetYPx, zoomScale)

    fun withZoomAround(
        pivotScreenPx: Vec2,
        newZoomScale: Float,
    ): NodeViewport {
        val pan =
            NodeStudioMath.panOffsetForZoomAround(
                panOffsetXPx,
                panOffsetYPx,
                zoomScale,
                pivotScreenPx,
                newZoomScale,
            )
        return copy(panOffsetXPx = pan.x, panOffsetYPx = pan.y, zoomScale = NodeStudioMath.clampZoom(newZoomScale))
    }

    fun pannedBy(deltaPx: Vec2): NodeViewport {
        val panX = panOffsetXPx + deltaPx.x
        val panY = panOffsetYPx + deltaPx.y
        return copy(
            panOffsetXPx = if (deltaPx.x.isFinite() && panX.isFinite()) panX else panOffsetXPx,
            panOffsetYPx = if (deltaPx.y.isFinite() && panY.isFinite()) panY else panOffsetYPx,
        )
    }
}
