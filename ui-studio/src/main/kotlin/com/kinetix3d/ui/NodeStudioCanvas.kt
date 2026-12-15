/*
 * Kinetix3D Studio — :ui-studio
 * Obsidian NLE **Node Studio** interactive infinite pan/zoom canvas.
 *
 * - Single Unified awaitEachGesture (NO rememberTransformableState conflict):
 *   2+ pointers pan/zoom around centroid; 1 pointer priority
 *   socket drag/snap (>= 28.dp) -> node drag + live wire-splice highlight ->
 *   empty canvas pan; desktop PointerEventType.Scroll zooms around cursor.
 * - 0-Recomp 120 Hz Canvas state: panOffsetState, zoomScaleState, dragState are
 *   non-delegated MutableState read ONLY inside draw / layout / graphicsLayer.
 * - NodeGraph nodes rendered LocalKinetixColors.current.surfaceElevated-styled with category accent header,
 *   color-coded cubic-Bezier wires, accessible single-letter socket badges
 *   (I blue, M orange, P green, G purple, T teal), LocalKinetixColors.current.accentPrimary selection
 *   highlight, bypass + delete controls.
 * - Toggleable 160.dp x 90.dp mini-PiP preview anchor slot at Alignment.TopEnd,
 *   clear of the 48.dp + Add Node FAB at Alignment.BottomEnd.
 * - Pure callbacks only; zero Android Activity coupling.
 *
 * Obsidian NLE only: KinetixTheme + Obsidian tokens + Obsidian* + StudioIcons.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.KinetixPluginRegistry
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeGraphTopologyHelper
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.model.OperatorCategory
import com.kinetix3d.model.SocketDataType
import com.kinetix3d.model.SocketDirection
import com.kinetix3d.model.SocketSpec
import com.kinetix3d.model.Vec2
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.StudioThemePalette
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Toggleable mini-PiP preview slot width. */
val NODE_STUDIO_PIP_WIDTH = 160.dp

/** Toggleable mini-PiP preview slot height. */
val NODE_STUDIO_PIP_HEIGHT = 90.dp

/** + Add Node FAB size (>= 48.dp FAB / primary-port contract). */
val NODE_STUDIO_ADD_FAB_SIZE = 48.dp

/** Socket hit radius (>= 28.dp). */
val NODE_STUDIO_SOCKET_HIT_RADIUS = 28.dp

private const val NODE_WIDTH_DP = 220f
private const val NODE_HEADER_DP = 32f
private const val NODE_PADDING_DP = 8f
private const val NODE_SOCKET_ROW_DP = 24f
private const val NODE_MIN_HEIGHT_DP = 72f
private const val NODE_CORNER_DP = 10f
private const val SOCKET_DRAW_RADIUS_DP = 6f
private const val WIRE_STROKE_DP = 2f
private const val SPLICE_THRESHOLD_DP = 32f
private const val CONTROL_DRAW_DP = 24f

/** Adaptive min touch target per [StudioLayoutMode]; absolute floor 24.dp; >= 32.dp compact landscape; 44.dp primary. */
fun nodeStudioMinTouchTargetDp(layoutMode: StudioLayoutMode): Float =
    when (layoutMode) {
        StudioLayoutMode.COMPACT_LANDSCAPE -> NodeStudioMath.COMPACT_LANDSCAPE_TOUCH_TARGET_DP
        else -> NodeStudioMath.PRIMARY_TOUCH_TARGET_DP
    }.coerceAtLeast(NodeStudioMath.MIN_TOUCH_TARGET_FLOOR_DP)

/** Category accent header color (Obsidian palette + canonical socket accents). */
fun categoryAccent(category: OperatorCategory): Color =
    when (category) {
        OperatorCategory.GROUP -> Color(0xFF94A3B8)
        OperatorCategory.FILTER -> Color(0xFF38BDF8)
        OperatorCategory.DISTORT -> Color(0xFFC084FC)
        OperatorCategory.LIGHT -> Color(0xFFF59E0B)
        OperatorCategory.TIME -> Color(0xFF2DD4BF)
        OperatorCategory.COLOR -> Color(0xFFF472B6)
        OperatorCategory.KEYING -> Color(0xFF4ADE80)
        OperatorCategory.GEOMETRY -> Color(0xFFA78BFA)
        OperatorCategory.UTILITY -> Color(0xFFF1F5F9)
    }

// ----------------------------------------------------------------------
// Drag state (non-delegated MutableState; read only in draw/layout/graphicsLayer)
// ----------------------------------------------------------------------

/** What the single active pointer is currently doing. */
enum class NodeDragMode { NONE, PAN, NODE, SOCKET, PAN_ZOOM, CONTROL }

/** One socket reference. */
data class SocketRef(
    val nodeId: String,
    val socketName: String,
    val isOutput: Boolean,
    val dataType: SocketDataType,
)

/** Live canvas drag state. */
data class NodeDragState(
    val mode: NodeDragMode = NodeDragMode.NONE,
    val nodeId: String? = null,
    val nodeDragDeltaWorld: Vec2 = Vec2.ZERO,
    val socket: SocketRef? = null,
    val socketCurrentScreenPx: Vec2 = Vec2.ZERO,
    val snapSocket: SocketRef? = null,
    val spliceCandidate: WireGeometry? = null,
    val controlHit: ControlHit? = null,
    val downScreenPx: Vec2 = Vec2.ZERO,
    val lastScreenPx: Vec2 = Vec2.ZERO,
)

/** Tappable in-canvas control. */
enum class NodeControl { BYPASS, DELETE }

/** Control hit record. */
data class ControlHit(
    val nodeId: String,
    val control: NodeControl,
)

private data class SocketHit(
    val ref: SocketRef,
    val centerScreenPx: Vec2,
)

private data class NodeGeom(
    val nodeId: String,
    val topLeftWorld: Vec2,
    val widthWorld: Float,
    val heightWorld: Float,
    val inputs: List<SocketSpec>,
    val outputs: List<SocketSpec>,
    val displayName: String,
    val accent: Color,
    val enabled: Boolean,
    val connectedInputs: Set<String>,
    val isIoBoundary: Boolean = false,
)

/**
 * Pre-measured text layouts for every string drawn inside the node Canvas, so
 * no text measurement ever happens on a draw frame (TASK-007I-B §1.5).
 */
private data class NodeStudioTextCache(
    val nodeTitles: Map<String, TextLayoutResult>,
    val fxEnabled: TextLayoutResult,
    val fxDisabled: TextLayoutResult,
    val socketBadges: Map<Pair<String, Long>, TextLayoutResult>,
    val socketNames: Map<String, TextLayoutResult>,
)

/**
 * Obsidian Node Studio canvas.
 *
 * @param graph node graph (nodes positioned by [com.kinetix3d.model.GraphNode.canvasPosition] world units)
 * @param selectedNodeId LocalKinetixColors.current.accentPrimary-highlighted node id
 * @param layoutMode adaptive form-factor for touch targets
 * @param pipPreview optional mini-PiP content in the 160x90 anchor slot
 * @param onRequestAddNode +Add Node FAB; world position at viewport center
 * @param onConnectNodes (fromNodeId, fromSocket, toNodeId, toSocket) output -> input; cycle-guarded
 * @param onDisconnectEdge (toNodeId, toSocket)
 * @param onSpliceNode drag-node-onto-wire auto-splice
 * @param onToggleBypass bypass/fx toggle
 * @param onDeleteNode delete
 * @param onNodeMoved optional persist node drag (world units)
 */
@Suppress("LongParameterList")
@Composable
fun NodeStudioCanvas(
    graph: NodeGraph,
    modifier: Modifier = Modifier,
    selectedNodeId: String? = null,
    layoutMode: StudioLayoutMode = StudioLayoutMode.EXPANDED_DESKTOP,
    pipPreview: (@Composable BoxScope.() -> Unit)? = null,
    onRequestAddNode: (worldPosition: Vec2) -> Unit = {},
    onSelectNode: (nodeId: String?) -> Unit = {},
    onConnectNodes: (
        fromNodeId: String,
        fromSocket: String,
        toNodeId: String,
        toSocket: String,
    ) -> Unit = { _, _, _, _ -> },
    onDisconnectEdge: (toNodeId: String, toSocket: String) -> Unit = { _, _ -> },
    onSpliceNode: (wire: NodeWire, nodeId: String) -> Unit = { _, _ -> },
    onToggleBypass: (nodeId: String) -> Unit = {},
    onDeleteNode: (nodeId: String) -> Unit = {},
    onNodeMoved: (nodeId: String, worldPosition: Vec2) -> Unit = { _, _ -> },
    onSpliceAndMoveNode: (nodeId: String, wire: NodeWire, worldPosition: Vec2) -> Unit = { nodeId, wire, pos ->
        onSpliceNode(wire, nodeId)
        onNodeMoved(nodeId, pos)
    },
    onInspectNode: (String) -> Unit = {},
    onOpenLiveGlsl: () -> Unit = {},
    hasSelectedClip: Boolean = true,
    onOpenAddFx: () -> Unit = {},
    pluginRegistry: KinetixPluginRegistry = KinetixPluginRegistry.default,
    clipId: String? = null,
) {
    val density = LocalDensity.current
    val densityPx = density.density
    val touchSlopPx = LocalViewConfiguration.current.touchSlop
    val textMeasurer = rememberTextMeasurer()

    // Non-delegated MutableState — read ONLY inside draw / layout / graphicsLayer (+ event handlers).
    val panOffsetState = remember { mutableStateOf(Offset.Zero) }
    val zoomScaleState = remember { mutableFloatStateOf(NodeStudioMath.ZOOM_DEFAULT) }
    val dragState = remember { mutableStateOf(NodeDragState()) }
    val canvasSizeState = remember { mutableStateOf(IntSize.Zero) }

    var pipVisible by remember { mutableStateOf(true) }

    // NS-05: a clip switch must never leave a stale drag (node delta / socket wire) on screen.
    LaunchedEffect(clipId) { dragState.value = NodeDragState() }

    val graphState = rememberUpdatedState(graph)
    val selectedNodeIdState = rememberUpdatedState(selectedNodeId)
    val onRequestAddNodeState = rememberUpdatedState(onRequestAddNode)
    val onSelectNodeState = rememberUpdatedState(onSelectNode)
    val onConnectNodesState = rememberUpdatedState(onConnectNodes)
    val onDisconnectEdgeState = rememberUpdatedState(onDisconnectEdge)
    val onSpliceNodeState = rememberUpdatedState(onSpliceNode)
    val onToggleBypassState = rememberUpdatedState(onToggleBypass)
    val onDeleteNodeState = rememberUpdatedState(onDeleteNode)
    val onNodeMovedState = rememberUpdatedState(onNodeMoved)
    val onSpliceAndMoveNodeState = rememberUpdatedState(onSpliceAndMoveNode)
    val onInspectNodeState = rememberUpdatedState(onInspectNode)
    val onOpenLiveGlslState = rememberUpdatedState(onOpenLiveGlsl)
    val pluginRegistryState = rememberUpdatedState(pluginRegistry)

    val minTouchDp = nodeStudioMinTouchTargetDp(layoutMode)
    val spliceThresholdPx = with(density) { SPLICE_THRESHOLD_DP.dp.toPx() }
    val controlPx = with(density) { max(minTouchDp, CONTROL_DRAW_DP).dp.toPx() }
    val nodeWidthWorld = NODE_WIDTH_DP * densityPx
    // NS-05: pointerInput(Unit) captures these once; read the latest values via state.
    val densityPxState = rememberUpdatedState(densityPx)
    val touchSlopPxState = rememberUpdatedState(touchSlopPx)
    val spliceThresholdPxState = rememberUpdatedState(spliceThresholdPx)
    val controlPxState = rememberUpdatedState(controlPx)
    val nodeWidthWorldState = rememberUpdatedState(nodeWidthWorld)

    // Pre-measure every Canvas text layout outside the draw phase (TASK-007I-B
    // §1.5): the drag-free geometries supply display names + socket specs, so
    // pan/zoom/drag frames never call measure again.
    val nodeColors = LocalKinetixColors.current
    // TASK-020 §3.7: cache base geometry once per graph/palette/density change so
    // steady-state pan/zoom draw frames allocate zero NodeGeom/List/Set/sorted().
    val nodeGeoms =
        remember(graph, densityPx, nodeWidthWorld, nodeColors, pluginRegistry, pluginRegistry.revision) {
            graph.nodes.keys
                .mapNotNull { nodeId ->
                    drawNodeGeom(graph, nodeId, NodeDragState(), densityPx, nodeWidthWorld, nodeColors, pluginRegistry)
                }.associateBy { it.nodeId }
        }
    val textCache =
        remember(nodeGeoms, textMeasurer, nodeColors) {
            val titleStyle =
                TextStyle(color = nodeColors.onAccent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            val fxEnabledStyle =
                TextStyle(color = nodeColors.accentPrimary, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            val fxDisabledStyle =
                TextStyle(color = nodeColors.inkMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            val socketNameStyle = TextStyle(color = nodeColors.inkSecondary, fontSize = 8.sp)
            val titles = LinkedHashMap<String, TextLayoutResult>()
            val badges = LinkedHashMap<Pair<String, Long>, TextLayoutResult>()
            val names = LinkedHashMap<String, TextLayoutResult>()
            nodeGeoms.values.forEach { geom ->
                if (geom.displayName !in titles) {
                    titles[geom.displayName] =
                        textMeasurer.measure(
                            text = geom.displayName,
                            style = titleStyle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                }
                (geom.inputs + geom.outputs).forEach { spec ->
                    val badge = NodeStudioMath.socketBadgeFor(spec.dataType)
                    val badgeKey = badge.letter to badge.argb
                    if (badgeKey !in badges) {
                        badges[badgeKey] =
                            textMeasurer.measure(
                                text = badge.letter,
                                style =
                                    TextStyle(
                                        color = Color(badge.argb),
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                    ),
                            )
                    }
                    if (spec.name !in names) {
                        names[spec.name] =
                            textMeasurer.measure(text = spec.name, style = socketNameStyle)
                    }
                }
            }
            NodeStudioTextCache(
                nodeTitles = titles,
                fxEnabled = textMeasurer.measure(text = "fx", style = fxEnabledStyle),
                fxDisabled = textMeasurer.measure(text = "fx", style = fxDisabledStyle),
                socketBadges = badges,
                socketNames = names,
            )
        }

    BoxWithConstraints(modifier = modifier.testTag("node_studio_canvas")) {
        val canvasWidthDp = maxWidth
        val nodeGeomColors = LocalKinetixColors.current
        val nodeGeomColorsState = rememberUpdatedState(nodeGeomColors)
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(LocalKinetixColors.current.canvas)
                    .semantics { contentDescription = "Node Studio canvas" }
                    .onSizeChanged { canvasSizeState.value = it }
                    .pointerInput(Unit) {
                        fun pan(): Offset = panOffsetState.value

                        fun zoom(): Float = NodeStudioMath.clampZoom(zoomScaleState.value)

                        fun worldToScreenPx(world: Vec2): Vec2 =
                            NodeStudioMath.worldToScreen(world, pan().x, pan().y, zoom())

                        fun nodePosWorld(nodeId: String): Vec2 {
                            val node = graphState.value.nodes[nodeId] ?: return Vec2.ZERO
                            val base = node.canvasPosition
                            val drag = dragState.value
                            return if (drag.mode == NodeDragMode.NODE && drag.nodeId == nodeId) {
                                Vec2(base.x + drag.nodeDragDeltaWorld.x, base.y + drag.nodeDragDeltaWorld.y)
                            } else {
                                base
                            }
                        }

                        fun nodeGeom(nodeId: String): NodeGeom? {
                            val node = graphState.value.nodes[nodeId] ?: return null
                            val schema = pluginRegistryState.value.byId(node.schemaId)
                            val inputs = schema?.sockets.orEmpty().filter { it.direction == SocketDirection.INPUT }
                            val outputs = schema?.sockets.orEmpty().filter { it.direction == SocketDirection.OUTPUT }
                            val rows = max(inputs.size, outputs.size)
                            val heightWorld =
                                max(
                                    NODE_MIN_HEIGHT_DP,
                                    NODE_HEADER_DP + 2f * NODE_PADDING_DP + rows * NODE_SOCKET_ROW_DP,
                                ) *
                                    densityPxState.value
                            return NodeGeom(
                                nodeId = nodeId,
                                topLeftWorld = nodePosWorld(nodeId),
                                widthWorld = nodeWidthWorldState.value,
                                heightWorld = heightWorld,
                                inputs = inputs,
                                outputs = outputs,
                                displayName = schema?.displayName ?: node.schemaId,
                                accent =
                                    schema?.let { categoryAccent(it.category) }
                                        ?: nodeGeomColorsState.value.inkSecondary,
                                enabled = node.enabled,
                                connectedInputs =
                                    node.inputs.entries
                                        .filter { it.value is NodeInput.FromNode }
                                        .map { it.key }
                                        .toSet(),
                                isIoBoundary = isIoBoundaryNode(node),
                            )
                        }

                        fun socketWorld(
                            geom: NodeGeom,
                            isOutput: Boolean,
                            index: Int,
                        ): Vec2 {
                            val y =
                                geom.topLeftWorld.y +
                                    (NODE_HEADER_DP + NODE_PADDING_DP + (index + 0.5f) * NODE_SOCKET_ROW_DP) *
                                    densityPxState.value
                            val x = if (isOutput) geom.topLeftWorld.x + geom.widthWorld else geom.topLeftWorld.x
                            return Vec2(x, y)
                        }

                        fun allSockets(): List<SocketHit> {
                            val hits = ArrayList<SocketHit>()
                            for (nodeId in graphState.value.nodes.keys
                                .sorted()) {
                                val geom = nodeGeom(nodeId) ?: continue
                                geom.inputs.forEachIndexed { index, spec ->
                                    hits.add(
                                        SocketHit(
                                            SocketRef(nodeId, spec.name, isOutput = false, spec.dataType),
                                            worldToScreenPx(socketWorld(geom, false, index)),
                                        ),
                                    )
                                }
                                geom.outputs.forEachIndexed { index, spec ->
                                    hits.add(
                                        SocketHit(
                                            SocketRef(nodeId, spec.name, isOutput = true, spec.dataType),
                                            worldToScreenPx(socketWorld(geom, true, index)),
                                        ),
                                    )
                                }
                            }
                            return hits
                        }

                        fun hitSocket(screen: Vec2): SocketHit? =
                            allSockets()
                                .filter { NodeStudioMath.isSocketHit(screen, it.centerScreenPx, densityPxState.value) }
                                .minByOrNull { distance(screen, it.centerScreenPx) }

                        fun controlRects(geom: NodeGeom): Pair<Rect, Rect> {
                            val topLeft = worldToScreenPx(geom.topLeftWorld)
                            val rects =
                                NodeStudioMath.computeHeaderControlHitRects(
                                    nodeTopLeftScreen = topLeft,
                                    nodeWidthWorld = geom.widthWorld,
                                    zoom = zoom(),
                                    densityPx = densityPxState.value,
                                    controlDrawDp = CONTROL_DRAW_DP,
                                    minTouchPx = controlPxState.value,
                                )
                            return Rect(
                                rects.bypassLeft,
                                rects.bypassTop,
                                rects.bypassRight,
                                rects.bypassBottom,
                            ) to Rect(rects.deleteLeft, rects.deleteTop, rects.deleteRight, rects.deleteBottom)
                        }

                        fun hitControl(screen: Vec2): ControlHit? {
                            for (nodeId in graphState.value.nodes.keys
                                .sorted()
                                .reversed()) {
                                val geom = nodeGeom(nodeId) ?: continue
                                if (geom.isIoBoundary) continue
                                val (bypass, delete) = controlRects(geom)
                                if (delete.contains(
                                        Offset(screen.x, screen.y),
                                    )
                                ) {
                                    return ControlHit(nodeId, NodeControl.DELETE)
                                }
                                if (bypass.contains(
                                        Offset(screen.x, screen.y),
                                    )
                                ) {
                                    return ControlHit(nodeId, NodeControl.BYPASS)
                                }
                            }
                            return null
                        }

                        fun isCompatibleSnap(
                            cand: SocketRef,
                            start: SocketRef,
                        ): Boolean {
                            if (cand == start || cand.isOutput == start.isOutput) return false
                            val from = if (start.isOutput) start else cand
                            val to = if (start.isOutput) cand else start
                            if (!NodeGraphTopologyHelper.areSocketsCompatible(
                                    graphState.value,
                                    from.nodeId,
                                    from.socketName,
                                    to.nodeId,
                                    to.socketName,
                                    pluginRegistryState.value,
                                )
                            ) {
                                return false
                            }
                            return !NodeStudioMath.wouldCreateCycle(graphState.value, from.nodeId, to.nodeId)
                        }

                        fun nodeScreenRect(geom: NodeGeom): Rect {
                            val topLeft = worldToScreenPx(geom.topLeftWorld)
                            val z = zoom()
                            return Rect(
                                topLeft.x,
                                topLeft.y,
                                topLeft.x + geom.widthWorld * z,
                                topLeft.y + geom.heightWorld * z,
                            )
                        }

                        fun hitNode(screen: Vec2): String? {
                            for (nodeId in graphState.value.nodes.keys
                                .sorted()
                                .reversed()) {
                                val geom = nodeGeom(nodeId) ?: continue
                                if (nodeScreenRect(geom).contains(Offset(screen.x, screen.y))) return nodeId
                            }
                            return null
                        }

                        fun screenWires(excludeNodeId: String? = null): List<WireGeometry> {
                            val wires = NodeStudioMath.wiresOf(graphState.value)
                            return wires.mapNotNull { wire ->
                                if (excludeNodeId != null &&
                                    (wire.fromNodeId == excludeNodeId || wire.toNodeId == excludeNodeId)
                                ) {
                                    return@mapNotNull null
                                }
                                val fromGeom = nodeGeom(wire.fromNodeId) ?: return@mapNotNull null
                                val toGeom = nodeGeom(wire.toNodeId) ?: return@mapNotNull null
                                val fromIndex =
                                    fromGeom.outputs.indexOfFirst { it.name == wire.fromSocket }.coerceAtLeast(
                                        0,
                                    )
                                val toIndex = toGeom.inputs.indexOfFirst { it.name == wire.toSocket }.coerceAtLeast(0)
                                WireGeometry.between(
                                    wire.wireId,
                                    worldToScreenPx(socketWorld(fromGeom, true, fromIndex)),
                                    worldToScreenPx(socketWorld(toGeom, false, toIndex)),
                                )
                            }
                        }

                        fun applyZoomAround(
                            pivotScreen: Vec2,
                            newZoom: Float,
                        ) {
                            val currentPan = pan()
                            val panOffset =
                                NodeStudioMath.panOffsetForZoomAround(
                                    currentPan.x,
                                    currentPan.y,
                                    zoom(),
                                    pivotScreen,
                                    newZoom,
                                )
                            panOffsetState.value = Offset(panOffset.x, panOffset.y)
                            zoomScaleState.value = NodeStudioMath.clampZoom(newZoom)
                        }

                        fun onScroll(event: PointerEvent) {
                            val change = event.changes.firstOrNull() ?: return
                            val scrollY = event.changes.sumOf { it.scrollDelta.y.toDouble() }.toFloat()
                            if (scrollY == 0f) return
                            val cursor = Vec2(change.position.x, change.position.y)
                            val factor = 1f + (-scrollY * 0.0015f)
                            applyZoomAround(cursor, zoom() * factor)
                            change.consume()
                        }

                        // ------------------------------ single unified awaitEachGesture ------------------------------

                        awaitEachGesture {
                            // Observe everything; scroll passes through; await a pressed pointer.
                            var event = awaitPointerEvent()
                            while (event.changes.none { it.pressed }) {
                                if (event.type == PointerEventType.Scroll) onScroll(event)
                                event = awaitPointerEvent()
                            }

                            val down = event.changes.firstOrNull { it.pressed } ?: return@awaitEachGesture
                            val downScreen = Vec2(down.position.x, down.position.y)
                            down.consume()

                            var mode = NodeDragMode.PAN
                            var socketStart: SocketHit? = null
                            var nodeStart: NodeGeom? = null
                            var controlStart: ControlHit? = null
                            // NS-02: an occupied input is only disconnected on release after a
                            // real drag to empty space - never on the initial press.
                            var rewireFromOccupiedInput = false

                            // 1-pointer priority: socket drag/snap -> node drag + splice -> empty canvas pan.
                            val socketHit = hitSocket(downScreen)
                            val controlHit = hitControl(downScreen)
                            when {
                                socketHit != null -> {
                                    mode = NodeDragMode.SOCKET
                                    socketStart = socketHit
                                    if (!socketHit.ref.isOutput) {
                                        val node = graphState.value.nodes[socketHit.ref.nodeId]
                                        rewireFromOccupiedInput =
                                            node?.inputs?.get(socketHit.ref.socketName) is NodeInput.FromNode
                                    }
                                }

                                controlHit != null -> {
                                    mode = NodeDragMode.CONTROL
                                    controlStart = controlHit
                                }

                                else -> {
                                    val nodeId = hitNode(downScreen)
                                    if (nodeId != null) {
                                        mode = NodeDragMode.NODE
                                        nodeStart = nodeGeom(nodeId)
                                        onSelectNodeState.value(nodeId)
                                    } else {
                                        onSelectNodeState.value(null)
                                    }
                                }
                            }

                            dragState.value =
                                NodeDragState(
                                    mode = mode,
                                    nodeId = nodeStart?.nodeId ?: socketStart?.ref?.nodeId,
                                    socket = socketStart?.ref,
                                    socketCurrentScreenPx = downScreen,
                                    controlHit = controlStart,
                                    downScreenPx = downScreen,
                                    lastScreenPx = downScreen,
                                )

                            var lastScreen = downScreen
                            var lastCentroid = downScreen
                            var lastSpread = 0f
                            var multi = false
                            var moved = false

                            while (true) {
                                val ev = awaitPointerEvent()
                                if (ev.type == PointerEventType.Scroll) {
                                    onScroll(ev)
                                    continue
                                }
                                val pressed = ev.changes.filter { it.pressed }

                                if (pressed.size >= 2) {
                                    // multi-pointer pan/zoom around centroid
                                    if (!multi) {
                                        multi = true
                                        mode = NodeDragMode.PAN_ZOOM
                                        dragState.value =
                                            dragState.value.copy(mode = NodeDragMode.PAN_ZOOM, spliceCandidate = null)
                                    }
                                    val centroid =
                                        Vec2(
                                            pressed.map { it.position.x }.average().toFloat(),
                                            pressed.map { it.position.y }.average().toFloat(),
                                        )
                                    val spread = spreadOf(pressed)
                                    if (lastSpread > 0f &&
                                        spread > 0f
                                    ) {
                                        applyZoomAround(centroid, zoom() * (spread / lastSpread))
                                    }
                                    val delta = Offset(centroid.x - lastCentroid.x, centroid.y - lastCentroid.y)
                                    if (delta != Offset.Zero) panOffsetState.value = panOffsetState.value + delta
                                    lastCentroid = centroid
                                    lastSpread = spread
                                    ev.changes.forEach { it.consume() }
                                } else if (pressed.size == 1) {
                                    val change = pressed.first()
                                    val screen = Vec2(change.position.x, change.position.y)
                                    val prev = Vec2(change.previousPosition.x, change.previousPosition.y)
                                    if (multi) {
                                        multi = false
                                        lastSpread = 0f
                                        lastScreen = screen
                                        lastCentroid = screen
                                        dragState.value = dragState.value.copy(mode = mode, spliceCandidate = null)
                                        change.consume()
                                        continue
                                    }
                                    val deltaScreen = Vec2(screen.x - prev.x, screen.y - prev.y)
                                    if (distance(downScreen, screen) >= touchSlopPxState.value) moved = true

                                    when (mode) {
                                        NodeDragMode.SOCKET -> {
                                            val snap = hitSocket(screen)
                                            val startRef = socketStart?.ref
                                            val compatibleSnap =
                                                snap?.ref?.takeIf { cand ->
                                                    startRef != null && isCompatibleSnap(cand, startRef)
                                                }
                                            dragState.value =
                                                dragState.value.copy(
                                                    socketCurrentScreenPx = screen,
                                                    snapSocket = compatibleSnap,
                                                    lastScreenPx = screen,
                                                )
                                        }

                                        NodeDragMode.NODE -> {
                                            if (moved) {
                                                val z = zoom()
                                                val current = dragState.value
                                                val acc = current.nodeDragDeltaWorld
                                                val next = Vec2(acc.x + deltaScreen.x / z, acc.y + deltaScreen.y / z)
                                                val nodeId = current.nodeId
                                                val centerScreen =
                                                    nodeStart?.let { geom ->
                                                        val topLeft = worldToScreenPx(geom.topLeftWorld)
                                                        Vec2(
                                                            topLeft.x + geom.widthWorld * z / 2f + next.x * z,
                                                            topLeft.y + geom.heightWorld * z / 2f + next.y * z,
                                                        )
                                                    } ?: screen
                                                val splice =
                                                    nodeId?.let { id ->
                                                        NodeStudioMath.findSpliceWire(
                                                            centerScreen,
                                                            screenWires(excludeNodeId = id),
                                                            spliceThresholdPxState.value,
                                                        )
                                                    }
                                                dragState.value =
                                                    dragState.value.copy(
                                                        nodeDragDeltaWorld = next,
                                                        spliceCandidate = splice,
                                                        lastScreenPx = screen,
                                                    )
                                            } else {
                                                dragState.value =
                                                    dragState.value.copy(lastScreenPx = screen)
                                            }
                                        }

                                        NodeDragMode.PAN -> {
                                            panOffsetState.value =
                                                panOffsetState.value + Offset(deltaScreen.x, deltaScreen.y)
                                        }

                                        else -> {
                                            Unit
                                        }
                                    }
                                    lastScreen = screen
                                    change.consume()
                                }

                                if (pressed.isEmpty()) {
                                    when (mode) {
                                        NodeDragMode.SOCKET -> {
                                            val start = socketStart
                                            val snap =
                                                hitSocket(lastScreen)
                                                    ?: dragState.value.snapSocket?.let { ref ->
                                                        allSockets().firstOrNull {
                                                            it.ref ==
                                                                ref
                                                        }
                                                    }
                                            when {
                                                !multi && start != null && snap != null &&
                                                    isCompatibleSnap(snap.ref, start.ref) -> {
                                                    val (fromRef, toRef) =
                                                        if (start.ref.isOutput) {
                                                            start.ref to snap.ref
                                                        } else {
                                                            snap.ref to
                                                                start.ref
                                                        }
                                                    onConnectNodesState.value(
                                                        fromRef.nodeId,
                                                        fromRef.socketName,
                                                        toRef.nodeId,
                                                        toRef.socketName,
                                                    )
                                                }

                                                rewireFromOccupiedInput && moved && !multi && start != null &&
                                                    snap == null -> {
                                                    onDisconnectEdgeState.value(
                                                        start.ref.nodeId,
                                                        start.ref.socketName,
                                                    )
                                                }
                                            }
                                        }

                                        NodeDragMode.NODE -> {
                                            val drag = dragState.value
                                            val nodeId = drag.nodeId
                                            if (nodeId != null) {
                                                val finalPos =
                                                    nodeStart?.let { geom ->
                                                        Vec2(
                                                            geom.topLeftWorld.x + drag.nodeDragDeltaWorld.x,
                                                            geom.topLeftWorld.y + drag.nodeDragDeltaWorld.y,
                                                        )
                                                    }
                                                val spliceWire =
                                                    if (moved && drag.spliceCandidate != null) {
                                                        NodeStudioMath
                                                            .wiresOf(graphState.value)
                                                            .firstOrNull { it.wireId == drag.spliceCandidate?.id }
                                                    } else {
                                                        null
                                                    }
                                                val nodeSchemaId = graphState.value.nodes[nodeId]?.schemaId
                                                val isGroupNode =
                                                    nodeId == NodeSchemaIds.GROUP_INPUT ||
                                                        nodeId == NodeSchemaIds.GROUP_OUTPUT ||
                                                        nodeSchemaId == NodeSchemaIds.GROUP_INPUT ||
                                                        nodeSchemaId == NodeSchemaIds.GROUP_OUTPUT
                                                when {
                                                    !multi && spliceWire != null && finalPos != null -> {
                                                        onSpliceAndMoveNodeState.value(nodeId, spliceWire, finalPos)
                                                    }

                                                    !multi && !moved && !isGroupNode -> {
                                                        onInspectNodeState.value(nodeId)
                                                    }

                                                    moved && finalPos != null -> {
                                                        onNodeMovedState.value(nodeId, finalPos)
                                                    }

                                                    else -> {
                                                        Unit
                                                    }
                                                }
                                            }
                                        }

                                        NodeDragMode.CONTROL -> {
                                            val hit = controlStart
                                            if (hit != null && !multi && !moved) {
                                                when (hit.control) {
                                                    NodeControl.BYPASS -> onToggleBypassState.value(hit.nodeId)
                                                    NodeControl.DELETE -> onDeleteNodeState.value(hit.nodeId)
                                                }
                                            }
                                        }

                                        else -> {
                                            Unit
                                        }
                                    }
                                    ev.changes.forEach { it.consume() }
                                    break
                                }
                            }

                            dragState.value = NodeDragState()
                        }
                    },
        ) {
            // ------------------------------ wires + nodes (0-recomp: reads inside draw) ------------------------------
            val canvasColors = LocalKinetixColors.current
            val wirePath = remember { Path() }
            val sortedNodeIds = remember(graph) { graph.nodes.keys.sorted() }
            val wires = remember(graph) { NodeStudioMath.wiresOf(graph) }
            Canvas(modifier = Modifier.fillMaxSize()) {
                val pan = panOffsetState.value
                val z = NodeStudioMath.clampZoom(zoomScaleState.value)
                val drag = dragState.value
                val socketRadiusWorld = SOCKET_DRAW_RADIUS_DP * densityPx
                val draggedNodeId = if (drag.mode == NodeDragMode.NODE) drag.nodeId else null
                val draggedGeom =
                    draggedNodeId?.let { id ->
                        nodeGeoms[id]?.let { base ->
                            base.copy(
                                topLeftWorld =
                                    Vec2(
                                        base.topLeftWorld.x + drag.nodeDragDeltaWorld.x,
                                        base.topLeftWorld.y + drag.nodeDragDeltaWorld.y,
                                    ),
                            )
                        }
                    }

                fun w2s(world: Vec2): Offset = Offset(world.x * z + pan.x, world.y * z + pan.y)

                fun geomOf(nodeId: String): NodeGeom? = if (nodeId == draggedNodeId) draggedGeom else nodeGeoms[nodeId]

                // color-coded cubic-Bezier wires
                for (wire in wires) {
                    val fromGeom = geomOf(wire.fromNodeId) ?: continue
                    val toGeom = geomOf(wire.toNodeId) ?: continue
                    val fromIndex = fromGeom.outputs.indexOfFirst { it.name == wire.fromSocket }.coerceAtLeast(0)
                    val toIndex = toGeom.inputs.indexOfFirst { it.name == wire.toSocket }.coerceAtLeast(0)
                    val color = socketColor(fromGeom.outputs.getOrNull(fromIndex)?.dataType ?: SocketDataType.IMAGE)
                    val fromScreen = w2s(drawSocketWorld(fromGeom, isOutput = true, fromIndex, densityPx))
                    val toScreen = w2s(drawSocketWorld(toGeom, isOutput = false, toIndex, densityPx))
                    drawWire(wirePath, fromScreen, toScreen, color, z, densityPx)
                }

                // live wire-splice highlight
                drag.spliceCandidate?.let {
                    drawWire(
                        wirePath,
                        Offset(it.p0.x, it.p0.y),
                        Offset(it.p3.x, it.p3.y),
                        canvasColors.accentPrimary,
                        z,
                        densityPx,
                        highlight = true,
                    )
                }

                // socket-drag temp wire + snap
                if (drag.mode == NodeDragMode.SOCKET && drag.socket != null) {
                    val socketRef = drag.socket
                    val fromGeom = geomOf(socketRef.nodeId)
                    if (fromGeom != null) {
                        val indexList = if (socketRef.isOutput) fromGeom.outputs else fromGeom.inputs
                        val index = indexList.indexOfFirst { it.name == socketRef.socketName }.coerceAtLeast(0)
                        val anchor = w2s(drawSocketWorld(fromGeom, socketRef.isOutput, index, densityPx))
                        val cursor = Offset(drag.socketCurrentScreenPx.x, drag.socketCurrentScreenPx.y)
                        val color = socketColor(socketRef.dataType)
                        if (socketRef.isOutput) {
                            drawWire(wirePath, anchor, cursor, color, z, densityPx, highlight = true)
                        } else {
                            drawWire(wirePath, cursor, anchor, color, z, densityPx, highlight = true)
                        }
                        drag.snapSocket?.let { snap ->
                            val snapGeom = geomOf(snap.nodeId)
                            if (snapGeom != null) {
                                val list = if (snap.isOutput) snapGeom.outputs else snapGeom.inputs
                                val snapIndex = list.indexOfFirst { it.name == snap.socketName }.coerceAtLeast(0)
                                drawCircle(
                                    color = canvasColors.accentPrimary,
                                    radius = SOCKET_DRAW_RADIUS_DP * densityPx * z + 4f * densityPx,
                                    center = w2s(drawSocketWorld(snapGeom, snap.isOutput, snapIndex, densityPx)),
                                    style = Stroke(width = 2f * densityPx),
                                )
                            }
                        }
                    }
                }

                // LocalKinetixColors.current.surfaceElevated-styled nodes
                for (nodeId in sortedNodeIds) {
                    val geom = geomOf(nodeId) ?: continue
                    drawNode(
                        geom = geom,
                        selected = nodeId == selectedNodeIdState.value,
                        topLeft = w2s(geom.topLeftWorld),
                        z = z,
                        densityPx = densityPx,
                        socketRadiusWorld = socketRadiusWorld,
                        textCache = textCache,
                        colors = canvasColors,
                    )
                }
            }

            // ------------------------------ toggleable 160x90 mini-PiP anchor slot (TopEnd) ------------------------------
            Box(modifier = Modifier.align(Alignment.TopEnd).padding(12.dp)) {
                Box(modifier = Modifier.size(NODE_STUDIO_PIP_WIDTH, NODE_STUDIO_PIP_HEIGHT)) {
                    if (pipVisible) {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                                    .background(LocalKinetixColors.current.surfaceChrome),
                        ) {
                            if (pipPreview != null) {
                                pipPreview()
                            } else {
                                Text(
                                    text = "PiP",
                                    color = LocalKinetixColors.current.inkMuted,
                                    fontSize = 11.sp,
                                    modifier = Modifier.align(Alignment.Center),
                                )
                            }
                        }
                    }
                }
                ObsidianIconButton(
                    icon = if (pipVisible) StudioIcons.FullscreenExit else StudioIcons.Fullscreen,
                    contentDescription = if (pipVisible) "Hide mini preview" else "Show mini preview",
                    onClick = { pipVisible = !pipVisible },
                    minTouchTarget = minTouchDp.dp,
                    modifier = Modifier.align(Alignment.TopEnd).offset(x = 4.dp, y = (-4).dp),
                )
            }

            // ------------------------------ TopStart action chips (clear of TopEnd mini-PiP) ------------------------------
            val startPad = if (canvasWidthDp < 360.dp) 8.dp else 12.dp
            val maxChipWidth = if (canvasWidthDp < 360.dp) 128.dp else 136.dp
            val stackVertically =
                layoutMode == StudioLayoutMode.COMPACT_PORTRAIT || canvasWidthDp < 440.dp
            val selectedSchemaId = selectedNodeId?.let { graph.nodes[it]?.schemaId }
            val selectedIsGroup =
                selectedNodeId == null ||
                    selectedNodeId == NodeSchemaIds.GROUP_INPUT ||
                    selectedNodeId == NodeSchemaIds.GROUP_OUTPUT ||
                    selectedSchemaId == NodeSchemaIds.GROUP_INPUT ||
                    selectedSchemaId == NodeSchemaIds.GROUP_OUTPUT
            if (stackVertically) {
                Column(
                    modifier =
                        Modifier
                            .align(Alignment.TopStart)
                            .padding(start = startPad, top = 12.dp)
                            .widthIn(max = maxChipWidth),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    NodeStudioActionChip(
                        label = "Live GLSL",
                        icon = StudioIcons.Code,
                        onClick = { onOpenLiveGlslState.value() },
                    )
                    if (layoutMode == StudioLayoutMode.COMPACT_PORTRAIT && !selectedIsGroup && selectedNodeId != null) {
                        NodeStudioActionChip(
                            label = "Inspect",
                            icon = StudioIcons.Search,
                            onClick = { onInspectNodeState.value(selectedNodeId) },
                        )
                    }
                }
            } else {
                Row(
                    modifier =
                        Modifier
                            .align(Alignment.TopStart)
                            .padding(start = startPad, top = 12.dp)
                            .widthIn(max = maxChipWidth),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NodeStudioActionChip(
                        label = "Live GLSL",
                        icon = StudioIcons.Code,
                        onClick = { onOpenLiveGlslState.value() },
                    )
                }
            }
            // ------------------------------ Empty-state CTA (centered) ------------------------------
            val effectNodeCount = graph.nodes.count { it.key != graph.outputNodeId }
            if (effectNodeCount == 0) {
                Box(modifier = Modifier.align(Alignment.Center), contentAlignment = Alignment.Center) {
                    if (hasSelectedClip) {
                        Row(
                            modifier =
                                Modifier
                                    .defaultMinSize(minHeight = 44.dp)
                                    .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                                    .background(LocalKinetixColors.current.surfaceControl)
                                    .clickable(role = Role.Button) { onOpenAddFx() }
                                    .padding(horizontal = 14.dp, vertical = 10.dp)
                                    .testTag("node_studio_add_effect_cta"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = StudioIcons.Add,
                                contentDescription = null,
                                tint = LocalKinetixColors.current.accentPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "Add Effect",
                                color = LocalKinetixColors.current.accentPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    } else {
                        Text(
                            text = "Select Clip",
                            color = LocalKinetixColors.current.inkSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
            // ------------------------------ 48.dp + Add Node FAB (BottomEnd) ------------------------------
            val navBarBottomPx = WindowInsets.navigationBars.getBottom(density)
            val fabNavPadding = if (navBarBottomPx > 0) with(density) { navBarBottomPx.toDp() } else 0.dp
            ObsidianIconButton(
                icon = StudioIcons.Add,
                contentDescription = "Add Node",
                onClick = {
                    val panNow = panOffsetState.value
                    val zNow = NodeStudioMath.clampZoom(zoomScaleState.value)
                    val size = canvasSizeState.value
                    val world =
                        NodeStudioMath.screenToWorld(
                            Vec2(size.width / 2f, size.height / 2f),
                            panNow.x,
                            panNow.y,
                            zNow,
                        )
                    onRequestAddNodeState.value(world)
                },
                minTouchTarget = NODE_STUDIO_ADD_FAB_SIZE,
                tint = LocalKinetixColors.current.onAccent,
                modifier =
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 16.dp + fabNavPadding)
                        .size(NODE_STUDIO_ADD_FAB_SIZE)
                        .background(
                            LocalKinetixColors.current.accentPrimary,
                            RoundedCornerShape(StudioShapeTokens.radiusLg),
                        ),
            )
        }
    }
}

@Composable
private fun NodeStudioActionChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 44.dp)
                .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                .background(LocalKinetixColors.current.surfaceControl, RoundedCornerShape(StudioShapeTokens.radiusMd))
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = LocalKinetixColors.current.accentPrimary,
                modifier = Modifier.size(17.dp),
            )
            Text(
                text = label,
                color = LocalKinetixColors.current.inkPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ----------------------------------------------------------------------
// helpers
// ----------------------------------------------------------------------

private fun spreadOf(pressed: List<PointerInputChange>): Float {
    if (pressed.size < 2) return 0f
    val a = pressed[0].position
    val b = pressed[1].position
    val dx = a.x - b.x
    val dy = a.y - b.y
    return sqrt(dx * dx + dy * dy)
}

private fun distance(
    a: Vec2,
    b: Vec2,
): Float = hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()).toFloat()

private fun socketColor(type: SocketDataType): Color = Color(NodeStudioMath.socketBadgeFor(type).argb)

// ----------------------------------------------------------------------
// drawing
// ----------------------------------------------------------------------

private fun drawNodeGeom(
    graph: NodeGraph,
    nodeId: String,
    drag: NodeDragState,
    densityPx: Float,
    nodeWidthWorld: Float,
    colors: StudioThemePalette,
    pluginRegistry: KinetixPluginRegistry = KinetixPluginRegistry.default,
): NodeGeom? {
    val node = graph.nodes[nodeId] ?: return null
    val schema = pluginRegistry.byId(node.schemaId)
    val inputs = schema?.sockets.orEmpty().filter { it.direction == SocketDirection.INPUT }
    val outputs = schema?.sockets.orEmpty().filter { it.direction == SocketDirection.OUTPUT }
    val rows = max(inputs.size, outputs.size)
    val heightWorld =
        max(NODE_MIN_HEIGHT_DP, NODE_HEADER_DP + 2f * NODE_PADDING_DP + rows * NODE_SOCKET_ROW_DP) * densityPx
    val base = node.canvasPosition
    val pos =
        if (drag.mode == NodeDragMode.NODE && drag.nodeId == nodeId) {
            Vec2(base.x + drag.nodeDragDeltaWorld.x, base.y + drag.nodeDragDeltaWorld.y)
        } else {
            base
        }
    return NodeGeom(
        nodeId = nodeId,
        topLeftWorld = pos,
        widthWorld = nodeWidthWorld,
        heightWorld = heightWorld,
        inputs = inputs,
        outputs = outputs,
        displayName = schema?.displayName ?: node.schemaId,
        accent = schema?.let { categoryAccent(it.category) } ?: colors.inkSecondary,
        enabled = node.enabled,
        connectedInputs =
            node.inputs.entries
                .filter { it.value is NodeInput.FromNode }
                .map { it.key }
                .toSet(),
        isIoBoundary = isIoBoundaryNode(node),
    )
}

private fun isIoBoundaryNode(node: GraphNode): Boolean =
    node.nodeId == NodeSchemaIds.GROUP_INPUT ||
        node.nodeId == NodeSchemaIds.GROUP_OUTPUT ||
        node.schemaId == NodeSchemaIds.GROUP_INPUT ||
        node.schemaId == NodeSchemaIds.GROUP_OUTPUT

private fun drawSocketWorld(
    geom: NodeGeom,
    isOutput: Boolean,
    index: Int,
    densityPx: Float,
): Vec2 {
    val y = geom.topLeftWorld.y + (NODE_HEADER_DP + NODE_PADDING_DP + (index + 0.5f) * NODE_SOCKET_ROW_DP) * densityPx
    val x = if (isOutput) geom.topLeftWorld.x + geom.widthWorld else geom.topLeftWorld.x
    return Vec2(x, y)
}

private fun DrawScope.drawWire(
    path: Path,
    from: Offset,
    to: Offset,
    color: Color,
    z: Float,
    densityPx: Float,
    highlight: Boolean = false,
) {
    // Same control-point formula as WireGeometry.between, but computed from
    // primitives so no WireGeometry or Path is allocated per wire per frame.
    val offset = max(WireGeometry.DEFAULT_HORIZONTAL_OFFSET_PX, abs(to.x - from.x) / 2f)
    path.reset()
    path.moveTo(from.x, from.y)
    path.cubicTo(from.x + offset, from.y, to.x - offset, to.y, to.x, to.y)
    drawPath(
        path = path,
        color = color.copy(alpha = if (highlight) 1f else 0.85f),
        style =
            Stroke(
                width =
                    (if (highlight) WIRE_STROKE_DP * 1.75f else WIRE_STROKE_DP) * densityPx * min(1.5f, max(0.5f, z)),
            ),
    )
}

@Suppress("LongParameterList")
private fun DrawScope.drawNode(
    geom: NodeGeom,
    selected: Boolean,
    topLeft: Offset,
    z: Float,
    densityPx: Float,
    socketRadiusWorld: Float,
    textCache: NodeStudioTextCache,
    colors: StudioThemePalette,
) {
    val w = geom.widthWorld * z
    val h = geom.heightWorld * z
    val corner = CornerRadius(NODE_CORNER_DP * densityPx * z, NODE_CORNER_DP * densityPx * z)
    val headerH = NODE_HEADER_DP * densityPx * z
    val alpha = if (geom.enabled) 1f else 0.45f

    // colors.surfaceElevated-styled node body
    drawRoundRect(
        color = colors.surfaceElevated.copy(alpha = alpha),
        topLeft = topLeft,
        size = Size(w, h),
        cornerRadius = corner,
    )
    drawRoundRect(
        color = colors.dividerHairline,
        topLeft = topLeft,
        size = Size(w, h),
        cornerRadius = corner,
        style = Stroke(width = densityPx),
    )
    // category accent header
    drawRoundRect(
        color = geom.accent.copy(alpha = alpha),
        topLeft = topLeft,
        size = Size(w, headerH),
        cornerRadius = corner,
    )
    drawRect(
        color = geom.accent.copy(alpha = alpha),
        topLeft = Offset(topLeft.x, topLeft.y + headerH / 2f),
        size =
            Size(
                w,
                headerH / 2f,
            ),
    )
    drawLine(
        color = colors.dividerHairline,
        start = Offset(topLeft.x, topLeft.y + headerH),
        end =
            Offset(
                topLeft.x + w,
                topLeft.y + headerH,
            ),
        strokeWidth = densityPx,
    )
    // colors.accentPrimary selection highlight
    if (selected) {
        drawRoundRect(
            color = colors.accentPrimary,
            topLeft = Offset(topLeft.x - 2f, topLeft.y - 2f),
            size = Size(w + 4f, h + 4f),
            cornerRadius = corner,
            style = Stroke(width = 2f * densityPx),
        )
    }
    // title (pre-measured; clip to the zoom-scaled header width, never re-measure)
    textCache.nodeTitles[geom.displayName]?.let { titleLayout ->
        val titleLeft = topLeft.x + 8f * densityPx * z
        val titleTop = topLeft.y + 8f * densityPx * z
        clipRect(
            left = titleLeft,
            top = titleTop,
            right = titleLeft + max(0f, w - 96f * densityPx * z),
            bottom = titleTop + headerH,
        ) {
            drawZoomScaledText(titleLayout, Offset(titleLeft, titleTop), z)
        }
    }
    // bypass + delete controls (Obsidian-drawn; >=24.dp floor hit targets in gesture layer)
    val controlDraw = CONTROL_DRAW_DP * densityPx * z
    val controlTop = topLeft.y + 4f * densityPx * z
    val deleteLeft = topLeft.x + w - controlDraw - 4f * densityPx * z
    val bypassLeft = deleteLeft - controlDraw - 4f * densityPx * z
    if (!geom.isIoBoundary) {
        drawDeleteGlyph(deleteLeft, controlTop, controlDraw, densityPx, colors.semanticDanger, colors)
        drawBypassGlyph(
            bypassLeft,
            controlTop,
            controlDraw,
            densityPx,
            if (geom.enabled) colors.accentPrimary else colors.inkMuted,
            if (geom.enabled) textCache.fxEnabled else textCache.fxDisabled,
            colors,
            z,
        )
    }
    // sockets + accessible single-letter badges
    geom.inputs.forEachIndexed {
        index,
        spec,
        ->
        drawSocket(geom, false, index, spec, topLeft, z, densityPx, socketRadiusWorld, textCache, colors)
    }
    geom.outputs.forEachIndexed {
        index,
        spec,
        ->
        drawSocket(geom, true, index, spec, topLeft, z, densityPx, socketRadiusWorld, textCache, colors)
    }
}

private fun DrawScope.drawDeleteGlyph(
    left: Float,
    top: Float,
    size: Float,
    densityPx: Float,
    color: Color,
    colors: StudioThemePalette,
) {
    drawRoundRect(
        color = colors.surfaceChrome,
        topLeft = Offset(left, top),
        size = Size(size, size),
        cornerRadius =
            CornerRadius(6f * densityPx, 6f * densityPx),
    )
    drawRoundRect(
        color = color.copy(alpha = 0.9f),
        topLeft = Offset(left, top),
        size = Size(size, size),
        cornerRadius =
            CornerRadius(6f * densityPx, 6f * densityPx),
        style = Stroke(width = 1.5f * densityPx),
    )
    val pad = size * 0.28f
    drawLine(
        color,
        Offset(left + pad, top + pad),
        Offset(left + size - pad, top + size - pad),
        strokeWidth =
            1.5f * densityPx,
    )
    drawLine(
        color,
        Offset(left + size - pad, top + pad),
        Offset(left + pad, top + size - pad),
        strokeWidth =
            1.5f * densityPx,
    )
}

private fun DrawScope.drawBypassGlyph(
    left: Float,
    top: Float,
    size: Float,
    densityPx: Float,
    color: Color,
    textLayoutResult: TextLayoutResult,
    colors: StudioThemePalette,
    z: Float,
) {
    drawRoundRect(
        color = colors.surfaceChrome,
        topLeft = Offset(left, top),
        size = Size(size, size),
        cornerRadius =
            CornerRadius(6f * densityPx, 6f * densityPx),
    )
    drawRoundRect(
        color = color.copy(alpha = 0.9f),
        topLeft = Offset(left, top),
        size = Size(size, size),
        cornerRadius =
            CornerRadius(6f * densityPx, 6f * densityPx),
        style = Stroke(width = 1.5f * densityPx),
    )
    drawZoomScaledText(
        textLayoutResult,
        Offset(left + size * 0.14f, top + size * 0.12f),
        z,
    )
}

/** Draws pre-measured text scaled around its own top-left; exact identity at z == 1.0f. */
private fun DrawScope.drawZoomScaledText(
    textLayoutResult: TextLayoutResult,
    topLeft: Offset,
    z: Float,
) {
    val textScale = z.coerceIn(0.45f, 1.5f)
    if (abs(textScale - 1f) < 1e-3f) {
        drawText(textLayoutResult = textLayoutResult, topLeft = topLeft)
    } else {
        withTransform({ scale(textScale, textScale, pivot = topLeft) }) {
            drawText(textLayoutResult = textLayoutResult, topLeft = topLeft)
        }
    }
}

@Suppress("LongParameterList")
private fun DrawScope.drawSocket(
    geom: NodeGeom,
    isOutput: Boolean,
    index: Int,
    spec: SocketSpec,
    topLeft: Offset,
    z: Float,
    densityPx: Float,
    socketRadiusWorld: Float,
    textCache: NodeStudioTextCache,
    colors: StudioThemePalette,
) {
    val socketWorld = drawSocketWorld(geom, isOutput, index, densityPx)
    val rel = Offset(socketWorld.x - geom.topLeftWorld.x, socketWorld.y - geom.topLeftWorld.y)
    val screenCenter = Offset(topLeft.x + rel.x * z, topLeft.y + rel.y * z)
    val badge = NodeStudioMath.socketBadgeFor(spec.dataType)
    val color = Color(badge.argb)
    val radius = socketRadiusWorld * z
    drawCircle(color = colors.canvas, radius = radius + 1.5f * densityPx, center = screenCenter)
    drawCircle(color = color, radius = radius, center = screenCenter)
    // accessible single-letter badge
    val badgeSize = 12f * densityPx * z
    val badgeOffset =
        if (isOutput) {
            Offset(screenCenter.x + radius + 2f, screenCenter.y - badgeSize / 2f)
        } else {
            Offset(screenCenter.x - radius - badgeSize - 2f, screenCenter.y - badgeSize / 2f)
        }
    drawRoundRect(
        color = colors.canvas,
        topLeft = badgeOffset,
        size = Size(badgeSize, badgeSize),
        cornerRadius = CornerRadius(3f * densityPx, 3f * densityPx),
    )
    textCache.socketBadges[badge.letter to badge.argb]?.let { badgeLayout ->
        drawZoomScaledText(
            badgeLayout,
            Offset(badgeOffset.x + badgeSize * 0.18f, badgeOffset.y + badgeSize * 0.05f),
            z,
        )
    }
    // socket name (accessibility + clarity)
    val textScale = z.coerceIn(0.45f, 1.5f)
    val nameOffset =
        if (isOutput) {
            Offset(screenCenter.x + radius + badgeSize + 4f, screenCenter.y - 5f * densityPx * textScale)
        } else {
            Offset(screenCenter.x + radius + 4f, screenCenter.y - 5f * densityPx * textScale)
        }
    textCache.socketNames[spec.name]?.let { nameLayout ->
        drawZoomScaledText(nameLayout, nameOffset, z)
    }
    if (!isOutput && geom.connectedInputs.contains(spec.name)) {
        drawCircle(
            color = colors.dividerHairline,
            radius = radius + 2f * densityPx,
            center = screenCenter,
            style = Stroke(width = densityPx),
        )
    }
}
