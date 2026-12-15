package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.ClipAudioSpec
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.Easing
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.KinetixOperatorSchema
import com.kinetix3d.model.KinetixPlugin
import com.kinetix3d.model.KinetixPluginProvider
import com.kinetix3d.model.KinetixPluginRegistry
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.model.OperatorCategory
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.PluginOperatorDescriptor
import com.kinetix3d.model.SocketDataType
import com.kinetix3d.model.SocketDirection
import com.kinetix3d.model.SocketSpec
import com.kinetix3d.model.TilingCapability
import com.kinetix3d.model.TimeRemapSpec
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.model.Vec2
import com.kinetix3d.render.TransformCurveKeys
import com.kinetix3d.ui.state.NodeGraphCoordinator
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.state.TimelineEditCoordinator
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.collections.immutable.persistentMapOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

// ---------------------------------------------------------------------------
// Shared fixtures
// ---------------------------------------------------------------------------

private const val WS_B_PLUGIN_ID = "test.ws-b-plugin"

private fun nodeStudioGraph(): NodeGraph =
    NodeGraph(
        nodes =
            persistentMapOf(
                NodeSchemaIds.GROUP_INPUT to
                    GraphNode(
                        NodeSchemaIds.GROUP_INPUT,
                        NodeSchemaIds.GROUP_INPUT,
                        canvasPosition = Vec2(100f, 100f),
                    ),
                "blur" to
                    GraphNode(
                        "blur",
                        "kinetix.blur",
                        inputs = persistentMapOf("clipSource" to NodeInput.FromNode(NodeSchemaIds.GROUP_INPUT)),
                        canvasPosition = Vec2(500f, 100f),
                    ),
                NodeSchemaIds.GROUP_OUTPUT to
                    GraphNode(
                        NodeSchemaIds.GROUP_OUTPUT,
                        NodeSchemaIds.GROUP_OUTPUT,
                        inputs = persistentMapOf("clipSource" to NodeInput.FromNode("blur")),
                        canvasPosition = Vec2(900f, 100f),
                    ),
            ),
    )

// Mirrors NodeStudioCanvas's private layout constants (header 32dp, padding
// 8dp, 24dp socket rows, 220dp node width, 24dp control glyph).
private const val NODE_WIDTH_DP = 220f
private const val SOCKET_ROW0_CENTER_DP = 32f + 8f + 12f
private const val CONTROL_DRAW_DP = 24f

private fun socketCenterPx(
    nodeTopLeft: Vec2,
    isOutput: Boolean,
    index: Int,
    density: Float,
): Offset {
    val y = nodeTopLeft.y + (SOCKET_ROW0_CENTER_DP + index * 24f) * density
    val x = if (isOutput) nodeTopLeft.x + NODE_WIDTH_DP * density else nodeTopLeft.x
    return Offset(x, y)
}

private fun fxGlyphCenterPx(
    nodeTopLeft: Vec2,
    density: Float,
    zoom: Float,
): Offset {
    val controlDraw = CONTROL_DRAW_DP * density * zoom
    val deleteLeft = nodeTopLeft.x + NODE_WIDTH_DP * density * zoom - controlDraw - 4f * density * zoom
    val bypassLeft = deleteLeft - controlDraw - 4f * density * zoom
    return Offset(bypassLeft + controlDraw / 2f, nodeTopLeft.y + 4f * density * zoom + controlDraw / 2f)
}

private fun hostFxGraph(): NodeGraph =
    NodeGraph(
        nodes =
            persistentMapOf(
                NodeSchemaIds.GROUP_INPUT to GraphNode(NodeSchemaIds.GROUP_INPUT, NodeSchemaIds.GROUP_INPUT),
                "blur" to
                    GraphNode(
                        "blur",
                        "kinetix.blur",
                        inputs = persistentMapOf("clipSource" to NodeInput.FromNode(NodeSchemaIds.GROUP_INPUT)),
                        params =
                            persistentMapOf(
                                "radius" to
                                    ParamChannel.animated(
                                        KeyframeCurve(listOf(Keyframe(0L, 0.1f), Keyframe(500_000L, 0.6f))),
                                    ),
                            ),
                    ),
                NodeSchemaIds.GROUP_OUTPUT to GraphNode(NodeSchemaIds.GROUP_OUTPUT, NodeSchemaIds.GROUP_OUTPUT),
            ),
    )

private fun wsBPluginSchema(): KinetixOperatorSchema =
    KinetixOperatorSchema(
        id = WS_B_PLUGIN_ID,
        displayName = "WsB Plug",
        category = OperatorCategory.FILTER,
        sockets =
            listOf(
                SocketSpec("clipSource", SocketDirection.INPUT, SocketDataType.IMAGE),
                SocketSpec("wsbOut", SocketDirection.OUTPUT, SocketDataType.IMAGE),
            ),
        tiling = TilingCapability.PointExact,
    )

@KinetixPlugin(id = WS_B_PLUGIN_ID, version = 1)
class WsBPluginProvider : KinetixPluginProvider {
    override fun provideDescriptor(): PluginOperatorDescriptor =
        PluginOperatorDescriptor(wsBPluginSchema(), builtIn = false)
}

private fun wsBRegistry(): KinetixPluginRegistry =
    KinetixPluginRegistry.fromCatalog().also { it.registerProvider(WsBPluginProvider()) }

private fun assertStrictlyIncreasing(curve: KeyframeCurve<Float>) {
    curve.keyframes.zipWithNext().forEach { (a, b) ->
        assertTrue(b.timeUs > a.timeUs, "keyframe times must stay strictly increasing: ${a.timeUs} -> ${b.timeUs}")
    }
}

// ---------------------------------------------------------------------------
// Pure-JVM lane: header geometry, coordinator guards, curve math
// ---------------------------------------------------------------------------

class NodeStudioAndCurveHardeningTest {
    @Test
    fun `header hit rects stay disjoint and centered at every zoom`() {
        for (z in listOf(0.35f, 0.5f, 1f, 2f)) {
            val rects =
                NodeStudioMath.computeHeaderControlHitRects(
                    nodeTopLeftScreen = Vec2(40f, 30f),
                    nodeWidthWorld = 220f,
                    zoom = z,
                    densityPx = 2f,
                    controlDrawDp = 24f,
                    minTouchPx = 88f,
                )
            assertTrue(rects.bypassRight <= rects.deleteLeft, "zoomed rects must be disjoint at z=$z")
            assertTrue(rects.bypassLeft < rects.bypassRight, "bypass rect must stay non-empty at z=$z")
            assertTrue(rects.deleteLeft < rects.deleteRight, "delete rect must stay non-empty at z=$z")
            assertTrue(rects.bypassTop < rects.bypassBottom)
            assertTrue(rects.deleteTop < rects.deleteBottom)
        }
    }

    @Test
    fun `fx glyph center hits bypass and never delete`() {
        val density = 2f
        val topLeft = Vec2(60f, 20f)
        for (z in listOf(1f, 0.5f)) {
            val rects =
                NodeStudioMath.computeHeaderControlHitRects(
                    nodeTopLeftScreen = topLeft,
                    nodeWidthWorld = NODE_WIDTH_DP * density,
                    zoom = z,
                    densityPx = density,
                    controlDrawDp = 24f,
                    minTouchPx = 88f,
                )
            val fx = fxGlyphCenterPx(topLeft, density, z)
            assertTrue(fx.x in rects.bypassLeft..rects.bypassRight, "fx x must hit bypass at z=$z")
            assertTrue(fx.y in rects.bypassTop..rects.bypassBottom, "fx y must hit bypass at z=$z")
            val inDelete =
                fx.x in rects.deleteLeft..rects.deleteRight &&
                    fx.y in rects.deleteTop..rects.deleteBottom
            assertFalse(inDelete, "fx glyph center must never hit delete at z=$z")
        }
    }

    @Test
    fun `connect rejects missing endpoints and incompatible socket types without mutation`() {
        val coordinator = NodeGraphCoordinator()
        val graph = nodeStudioGraph()
        assertFalse(coordinator.connect(graph, "missing", "out", "blur", "clipSource"))
        assertFalse(coordinator.connect(graph, NodeSchemaIds.GROUP_INPUT, "clipSource", "missing", "clipSource"))
        // GROUP_OUTPUT.out is IMAGE while blur.mask is MASK.
        assertFalse(coordinator.connect(graph, NodeSchemaIds.GROUP_OUTPUT, "out", "blur", "mask"))
        assertNull(coordinator.nodeStudioGraphState.value)
    }

    @Test
    fun `connect accepts compatible sockets on a registered plugin node`() {
        val coordinator = NodeGraphCoordinator(pluginRegistry = wsBRegistry())
        val graph =
            NodeGraph(
                nodes =
                    persistentMapOf(
                        NodeSchemaIds.GROUP_INPUT to
                            GraphNode(NodeSchemaIds.GROUP_INPUT, NodeSchemaIds.GROUP_INPUT),
                        "plug1" to GraphNode("plug1", WS_B_PLUGIN_ID),
                    ),
            )
        assertTrue(
            coordinator.connect(graph, NodeSchemaIds.GROUP_INPUT, "clipSource", "plug1", "clipSource"),
        )
        val updated = assertNotNull(coordinator.nodeStudioGraphState.value)
        assertEquals(
            NodeInput.FromNode(NodeSchemaIds.GROUP_INPUT, "clipSource"),
            updated.nodes
                .getValue("plug1")
                .inputs
                .getValue("clipSource"),
        )
    }

    @Test
    fun `toggle bypass ignores IO boundary nodes but still toggles effect nodes`() {
        val coordinator = NodeGraphCoordinator()
        val graph = nodeStudioGraph()
        coordinator.toggleBypass(graph, NodeSchemaIds.GROUP_INPUT)
        assertNull(coordinator.nodeStudioGraphState.value)
        coordinator.toggleBypass(graph, NodeSchemaIds.GROUP_OUTPUT)
        assertNull(coordinator.nodeStudioGraphState.value)
        coordinator.toggleBypass(graph, "blur")
        val updated = assertNotNull(coordinator.nodeStudioGraphState.value)
        assertFalse(updated.nodes.getValue("blur").enabled)
        assertTrue(updated.nodes.getValue(NodeSchemaIds.GROUP_INPUT).enabled)
    }

    @Test
    fun `retime keeps a key between tight neighbours without throwing`() {
        val curve = KeyframeCurve(listOf(Keyframe(0L, 0f), Keyframe(500L, 0.5f), Keyframe(1000L, 1f)))
        val retimed = GraphEditorMath.retimeAndSetKeyframe(curve, 1, 750L, 0.9f, 2_000L)
        assertStrictlyIncreasing(retimed)
        assertEquals(0.9f, retimed.keyframes[1].value)
    }

    @Test
    fun `retime across one microsecond neighbours preserves strict monotonicity`() {
        val curve = KeyframeCurve(listOf(Keyframe(100L, 0f), Keyframe(101L, 0.5f), Keyframe(102L, 1f)))
        val retimed = GraphEditorMath.retimeAndSetKeyframe(curve, 1, 500L, 0.8f, 10_000L)
        assertEquals(listOf(100L, 101L, 102L), retimed.keyframes.map { it.timeUs })
        assertEquals(0.8f, retimed.keyframes[1].value)
    }

    @Test
    fun `insert handles tight gaps exact matches and the clip duration boundary`() {
        val tight = KeyframeCurve(listOf(Keyframe(500_000L, 0f), Keyframe(502_000L, 1f)))
        val inserted = GraphEditorMath.addOrUpdateKeyframe(tight, 501_000L, 0.5f, 1_000_000L)
        assertStrictlyIncreasing(inserted)
        val exact = GraphEditorMath.addOrUpdateKeyframe(tight, 502_000L, 0.9f, 1_000_000L)
        assertEquals(2, exact.keyframes.size)
        assertEquals(0.9f, exact.keyframes[1].value)
        val atDuration = GraphEditorMath.addOrUpdateKeyframe(tight, 1_000_000L, 0.25f, 1_000_000L)
        assertStrictlyIncreasing(atDuration)
        assertEquals(1_000_000L, atDuration.keyframes.last().timeUs)
        val oneMicrosecondApart = KeyframeCurve(listOf(Keyframe(500_000L, 0f), Keyframe(500_001L, 1f)))
        assertStrictlyIncreasing(
            GraphEditorMath.addOrUpdateKeyframe(oneMicrosecondApart, 500_000L, 0.3f, 1_000_000L),
        )
    }

    @Test
    fun `velocity y range keeps negative velocities visible`() {
        val curve = KeyframeCurve(listOf(Keyframe(0L, 1f), Keyframe(500_000L, 0f)))
        val (yMin, yMax) =
            GraphEditorMath.computeDynamicYRange(curve, CurveValueBounds(-1f, 1f), GraphEditorMode.VELOCITY)
        assertTrue(yMin < 0f, "negative velocity must not be flatlined at 0 (yMin=$yMin)")
        assertTrue(yMax >= 4f)
    }

    @Test
    fun `velocity easing commit prefers the speed draft over the value draft`() {
        val speed = KeyframeCurve(listOf(Keyframe(0L, 1f), Keyframe(1_000_000L, 2f)))
        val value = KeyframeCurve(listOf(Keyframe(0L, 0f), Keyframe(1_000_000L, 1f)))
        val resolvedSpeed = KeyframeCurve(listOf(Keyframe(0L, 1f), Keyframe(1_000_000L, 1f)))
        val resolvedValue = KeyframeCurve(listOf(Keyframe(0L, 0f), Keyframe(1_000_000L, 0f)))
        assertSame(
            speed,
            GraphEditorMath.segmentEasingBaseCurve(
                GraphEditorMode.VELOCITY,
                speed,
                resolvedSpeed,
                value,
                resolvedValue,
            ),
        )
        assertSame(
            value,
            GraphEditorMath.segmentEasingBaseCurve(
                GraphEditorMode.VALUE,
                speed,
                resolvedSpeed,
                value,
                resolvedValue,
            ),
        )
        // The eased speed draft persists through the real timeline commit path.
        val coordinator = TimelineEditCoordinator(demoProjectState())
        coordinator.updateClipSpeedCurve(
            "Winter Olympics",
            CurveGraphBinding.applyEasingToSegment(speed, 0, Easing.Hold),
        )
        val remap =
            coordinator.demoState
                .activeComposition()
                .clips
                .getValue("Winter Olympics")
                .timeRemap as TimeRemapSpec.VelocityBezierCurve
        assertEquals(Easing.Hold, remap.curve.keyframes[0].easing)
    }

    @Test
    fun `single keyframe curves survive resolution for every binding kind`() {
        val one = KeyframeCurve(listOf(Keyframe(250_000L, 0.7f)))
        val graph =
            NodeGraph(
                nodes =
                    persistentMapOf(
                        "blur" to
                            GraphNode(
                                "blur",
                                "kinetix.blur",
                                params = persistentMapOf("radius" to ParamChannel.animated(one)),
                            ),
                    ),
            )
        val target = CurveParamTarget("blur", "radius", "Blur · radius")
        assertEquals(one, CurveGraphBinding.resolveValueCurve(graph, target, 1_000_000L))
        val clip =
            ClipNode(
                clipId = "c",
                trackId = "V1",
                timelineInUs = 0L,
                timelineOutUs = 1_000_000L,
                timeRemap = TimeRemapSpec.VelocityBezierCurve(one),
            )
        assertEquals(one, CurveGraphBinding.resolveSpeedCurve(clip))
        val transform = TransformBlock(curves = mapOf(TransformCurveKeys.OPACITY to one))
        assertEquals(one, CurveGraphBinding.resolveTransformCurve(transform, TransformCurveKeys.OPACITY, 1_000_000L))
        val audio = ClipAudioSpec(volumeCurve = one)
        assertEquals(one, CurveGraphBinding.resolveAudioCurve(audio, AudioCurveKeys.VOLUME_DB, 1_000_000L))
    }

    @Test
    fun `short clips keep their real duration in the flat fallback curve`() {
        val graph = NodeGraph(nodes = persistentMapOf("blur" to GraphNode("blur", "kinetix.blur")))
        val target = CurveParamTarget("blur", "radius", "Blur · radius")
        val curve = CurveGraphBinding.resolveValueCurve(graph, target, 400_000L)
        assertEquals(400_000L, curve.keyframes.last().timeUs)
    }

    @Test
    fun `preview easing is read from the preview curve not the display curve`() {
        val display = KeyframeCurve(listOf(Keyframe(0L, 0f, Easing.Linear), Keyframe(1_000_000L, 1f, Easing.Linear)))
        val spring = Easing.Spring(stiffness = 170f, damping = 26f)
        val preview = CurveGraphBinding.applyEasingToSegment(display, 0, spring)
        assertEquals(Easing.Linear, GraphEditorMath.easingForEditor(display, 0))
        assertEquals(spring, GraphEditorMath.easingForEditor(preview, 0))
    }

    @Test
    fun `math helpers return finite values for NaN and infinite inputs`() {
        val (bezier, _) =
            GraphEditorMath.bezierFromHandleDrag(
                0f,
                0f,
                100f,
                100f,
                Float.NaN,
                Float.NaN,
                isOutHandle = true,
                current = Easing.CubicBezier(),
                canvasHeightPx = 100f,
            )
        assertTrue(bezier.x1.isFinite() && bezier.y1.isFinite())
        assertTrue(GraphEditorMath.clamp(Float.NaN, 0f, 1f).isFinite())
        assertTrue(GraphEditorMath.clamp(Float.POSITIVE_INFINITY, 0f, 1f).isFinite())
        assertTrue(GraphEditorMath.dampingRatioToDamping(Float.NaN, Float.NaN).isFinite())
        assertTrue(GraphEditorMath.dampingToDampingRatio(Float.NaN, Float.NaN).isFinite())
        val spring = GraphEditorMath.easingSpringFromXY(Float.NaN, Float.POSITIVE_INFINITY)
        assertTrue(spring.stiffness.isFinite() && spring.damping.isFinite())
    }
}

// ---------------------------------------------------------------------------
// Robolectric Compose lane: canvas gestures, editor rendering, spring pad
// ---------------------------------------------------------------------------

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-mdpi")
class NodeStudioAndCurveComposeHardeningTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `deferred rewire tap does not disconnect an occupied input socket`() {
        var connects = 0
        var disconnects = 0
        composeRule.setContent {
            KinetixTheme {
                NodeStudioCanvas(
                    graph = nodeStudioGraph(),
                    modifier = Modifier.fillMaxSize(),
                    onConnectNodes = { _, _, _, _ -> connects++ },
                    onDisconnectEdge = { _, _ -> disconnects++ },
                )
            }
        }
        val density = composeRule.density.density
        val input = socketCenterPx(Vec2(500f, 100f), isOutput = false, index = 0, density = density)
        composeRule.onNodeWithTag("node_studio_canvas").performTouchInput {
            down(input)
            up()
        }
        composeRule.waitForIdle()
        assertEquals(0, disconnects, "a tap on an occupied input must not disconnect")
        assertEquals(0, connects)
    }

    @Test
    fun `deferred rewire drag to a compatible output connects once without disconnecting`() {
        var connects = 0
        var disconnects = 0
        composeRule.setContent {
            KinetixTheme {
                NodeStudioCanvas(
                    graph = nodeStudioGraph(),
                    modifier = Modifier.fillMaxSize(),
                    onConnectNodes = { _, _, _, _ -> connects++ },
                    onDisconnectEdge = { _, _ -> disconnects++ },
                )
            }
        }
        val density = composeRule.density.density
        val input = socketCenterPx(Vec2(500f, 100f), isOutput = false, index = 0, density = density)
        val output = socketCenterPx(Vec2(100f, 100f), isOutput = true, index = 0, density = density)
        composeRule.onNodeWithTag("node_studio_canvas").performTouchInput {
            down(input)
            moveTo(output)
            up()
        }
        composeRule.waitForIdle()
        assertEquals(1, connects, "dropping on a compatible output must produce one atomic connect")
        assertEquals(0, disconnects, "the rewire must never emit a separate disconnect")
    }

    @Test
    fun `deferred rewire drag to empty space disconnects once`() {
        var connects = 0
        var disconnects = 0
        composeRule.setContent {
            KinetixTheme {
                NodeStudioCanvas(
                    graph = nodeStudioGraph(),
                    modifier = Modifier.fillMaxSize(),
                    onConnectNodes = { _, _, _, _ -> connects++ },
                    onDisconnectEdge = { _, _ -> disconnects++ },
                )
            }
        }
        val density = composeRule.density.density
        val input = socketCenterPx(Vec2(500f, 100f), isOutput = false, index = 0, density = density)
        composeRule.onNodeWithTag("node_studio_canvas").performTouchInput {
            down(input)
            moveTo(Offset(800f * density, 600f * density))
            up()
        }
        composeRule.waitForIdle()
        assertEquals(1, disconnects, "dragging past touch slop onto empty space disconnects once")
        assertEquals(0, connects)
    }

    @Test
    fun `IO boundary header controls ignore taps while effect nodes still respond`() {
        var bypass = 0
        var deleted = 0
        composeRule.setContent {
            KinetixTheme {
                NodeStudioCanvas(
                    graph = nodeStudioGraph(),
                    modifier = Modifier.fillMaxSize(),
                    onToggleBypass = { bypass++ },
                    onDeleteNode = { deleted++ },
                )
            }
        }
        val density = composeRule.density.density
        val canvas = composeRule.onNodeWithTag("node_studio_canvas")
        canvas.performTouchInput {
            down(fxGlyphCenterPx(Vec2(100f, 100f), density, zoom = 1f))
            up()
        }
        composeRule.waitForIdle()
        assertEquals(0, bypass, "GROUP_INPUT is immutable")
        assertEquals(0, deleted)
        canvas.performTouchInput {
            down(fxGlyphCenterPx(Vec2(500f, 100f), density, zoom = 1f))
            up()
        }
        composeRule.waitForIdle()
        assertEquals(1, bypass, "the same tap geometry must hit an effect node")
        assertEquals(0, deleted)
    }

    @Test
    fun `clip switch clears an in-flight node drag`() {
        var clipId by mutableStateOf("a")
        var moves = 0
        composeRule.setContent {
            KinetixTheme {
                NodeStudioCanvas(
                    graph = nodeStudioGraph(),
                    modifier = Modifier.fillMaxSize(),
                    clipId = clipId,
                    onNodeMoved = { _, _ -> moves++ },
                )
            }
        }
        val density = composeRule.density.density
        val canvas = composeRule.onNodeWithTag("node_studio_canvas")
        canvas.performTouchInput { down(Offset(610f, 100f + 48f * density)) }
        canvas.performTouchInput { moveBy(Offset(60f, 60f)) }
        composeRule.runOnIdle { clipId = "b" }
        composeRule.waitForIdle()
        canvas.performTouchInput { up() }
        composeRule.waitForIdle()
        assertEquals(0, moves, "a drag started on the previous clip must not commit after a clip switch")
    }

    @Test
    fun `canvas text renders safely at minimum default and maximum zoom`() {
        composeRule.setContent {
            KinetixTheme {
                NodeStudioCanvas(graph = nodeStudioGraph(), modifier = Modifier.fillMaxSize())
            }
        }
        val canvas = composeRule.onNodeWithTag("node_studio_canvas")
        // Scroll down to the 0.35f clamp, then up past the 2.5f clamp.
        repeat(6) { canvas.performMouseInput { scroll(200f) } }
        composeRule.waitForIdle()
        repeat(14) { canvas.performMouseInput { scroll(-200f) } }
        composeRule.waitForIdle()
        canvas.assertExists()
    }

    @Test
    fun `velocity diamond and handle drags stay in curve units`() {
        val bezier = Easing.CubicBezier(0.42f, 0f, 0.58f, 1f)
        val curve =
            KeyframeCurve(
                listOf(
                    Keyframe(0L, 0f, bezier),
                    Keyframe(1_000_000L, 1f, Easing.Linear),
                ),
            )
        val changed = mutableListOf<KeyframeCurve<Float>>()
        composeRule.setContent {
            KinetixTheme {
                Box(Modifier.size(412.dp, 600.dp)) {
                    DualModeGraphEditor(
                        modifier = Modifier.fillMaxSize(),
                        mode = GraphEditorMode.VELOCITY,
                        curve = curve,
                        onCurveChanged = { changed += it },
                    )
                }
            }
        }
        val graph = composeRule.onNodeWithContentDescription("curve_graph_canvas")
        val canvasSize = graph.fetchSemanticsNode().size
        val w = canvasSize.width.toFloat()
        val h = canvasSize.height.toFloat()
        val (yMin, yMax) =
            GraphEditorMath.computeDynamicYRange(curve, CurveValueBounds(-1f, 1f), GraphEditorMode.VELOCITY)

        fun yFor(v: Float): Float = h * (1f - ((v - yMin) / (yMax - yMin).coerceAtLeast(1e-4f)).coerceIn(0f, 1f))
        val y0 = yFor(GraphEditorMath.sampleVelocityCurve(curve, 0L))
        val y1 = yFor(GraphEditorMath.sampleVelocityCurve(curve, 1_000_000L))
        // 1) diamond drag: horizontal retime must preserve the authored value.
        graph.performTouchInput {
            down(Offset(2f, y0))
            moveTo(Offset(w / 2f, y0))
            up()
        }
        composeRule.waitForIdle()
        val retimed = assertNotNull(changed.lastOrNull())
        assertTrue(retimed.keyframes.first().timeUs > 0L)
        assertEquals(0f, retimed.keyframes.first().value, 1e-3f)
        // 2) out-handle drag: anchors use velocity plot Y, not raw Keyframe.value.
        val handles = GraphEditorMath.computeBezierHandles(0f, y0, w, y1, bezier, h)
        val before = changed.size
        graph.performTouchInput {
            down(Offset(handles.outX, handles.outY))
            moveTo(Offset(handles.outX, handles.outY + 40f))
            up()
        }
        composeRule.waitForIdle()
        val eased = assertNotNull(changed.getOrNull(before))
        val updated = eased.segmentEasing(0) as Easing.CubicBezier
        assertTrue(abs(updated.y1 - bezier.y1) > 1e-3f, "vertical handle drag must update y1")
    }

    @Test
    fun `single keyframe curve renders a diamond and playhead without throwing`() {
        composeRule.setContent {
            KinetixTheme {
                DualModeGraphEditor(
                    modifier = Modifier.fillMaxSize(),
                    mode = GraphEditorMode.VALUE,
                    curve = KeyframeCurve(listOf(Keyframe(500_000L, 0.5f))),
                )
            }
        }
        composeRule.onNodeWithContentDescription("curve_graph_canvas").assertExists()
    }

    @Test
    fun `switching the selected parameter disposes transient overrides`() {
        val holder = StudioStateHolder(initialProject = demoProjectState())
        holder.selectedClipIdState.value = "Winter Olympics"
        composeRule.setContent {
            KinetixTheme {
                StudioCurveEditorHost(
                    modifier = Modifier.fillMaxSize(),
                    holder = holder,
                    effectiveNodeGraph = hostFxGraph(),
                    activeClipProvider = { null },
                )
            }
        }
        composeRule.waitForIdle()
        val key = OverrideKey("blur", "radius")
        holder.nodeGraph.transientMutationManager.set(key, 3f)
        assertNotNull(holder.nodeGraph.transientMutationManager.valueOf(key))
        composeRule.onNodeWithText("Position X").performClick()
        composeRule.waitForIdle()
        assertNull(
            holder.nodeGraph.transientMutationManager.valueOf(key),
            "param switch must clear leaked transient overrides",
        )
    }

    @Test
    fun `locked spring pad never emits changes or commits`() {
        val changed = mutableListOf<Easing.Spring>()
        val commits = mutableListOf<Easing.Spring>()
        composeRule.setContent {
            KinetixTheme {
                SpringXyPad(
                    easing = Easing.Spring(stiffness = 170f, damping = 26f),
                    onSpringChanged = { changed += it },
                    onSpringCommit = { commits += it },
                    haptics = NoopHapticsAndInputApiManager,
                    enabled = false,
                )
            }
        }
        composeRule.onNodeWithTag("spring_xy_pad").performTouchInput {
            down(center)
            moveTo(Offset(center.x + 40f, center.y + 40f))
            up()
        }
        composeRule.waitForIdle()
        assertTrue(changed.isEmpty(), "a locked pad must ignore drags")
        assertTrue(commits.isEmpty())
    }

    @Test
    fun `hover move on the spring pad never mutates spring state`() {
        val changed = mutableListOf<Easing.Spring>()
        composeRule.setContent {
            KinetixTheme {
                SpringXyPad(
                    easing = Easing.Spring(stiffness = 170f, damping = 26f),
                    onSpringChanged = { changed += it },
                    haptics = NoopHapticsAndInputApiManager,
                )
            }
        }
        composeRule.onNodeWithTag("spring_xy_pad").performMouseInput { moveTo(center) }
        composeRule.waitForIdle()
        assertTrue(changed.isEmpty(), "an unpressed hover must not change the spring")
    }

    @Test
    fun `empty graph canvas presses are never consumed`() {
        var canMutate by mutableStateOf(true)
        val consumed = mutableListOf<Boolean>()
        val curve = KeyframeCurve(listOf(Keyframe(0L, 0f, Easing.Linear), Keyframe(1_000_000L, 1f, Easing.Linear)))
        composeRule.setContent {
            KinetixTheme {
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Final)
                                    event.changes.filter { it.changedToDown() }.forEach { consumed += it.isConsumed }
                                }
                            }
                        },
                ) {
                    DualModeGraphEditor(
                        modifier = Modifier.fillMaxSize(),
                        mode = GraphEditorMode.VALUE,
                        curve = curve,
                        canMutateKeyframes = canMutate,
                    )
                }
            }
        }
        val graph = composeRule.onNodeWithContentDescription("curve_graph_canvas")
        graph.performTouchInput {
            down(center)
            up()
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle { canMutate = false }
        graph.performTouchInput {
            down(center)
            up()
        }
        composeRule.waitForIdle()
        assertEquals(2, consumed.size)
        assertTrue(consumed.none { it }, "empty-space presses (and locked tracks) must not be consumed")
    }
}
