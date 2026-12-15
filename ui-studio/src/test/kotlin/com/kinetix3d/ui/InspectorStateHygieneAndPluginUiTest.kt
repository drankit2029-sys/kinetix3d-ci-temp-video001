package com.kinetix3d.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.KinetixOperatorSchema
import com.kinetix3d.model.KinetixPlugin
import com.kinetix3d.model.KinetixPluginProvider
import com.kinetix3d.model.KinetixPluginRegistry
import com.kinetix3d.model.ModeSpec
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.OperatorCategory
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.ParamSpec
import com.kinetix3d.model.PluginOperatorDescriptor
import com.kinetix3d.model.SocketDataType
import com.kinetix3d.model.SocketDirection
import com.kinetix3d.model.SocketSpec
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.TilingCapability
import com.kinetix3d.model.UnitType
import com.kinetix3d.render.demoClipGraph
import com.kinetix3d.ui.inspector.ColorWheelRgb
import com.kinetix3d.ui.inspector.InspectorParamSlider
import com.kinetix3d.ui.inspector.upsertColorWheel
import com.kinetix3d.ui.inspector.upsertGlslParamChannels
import com.kinetix3d.ui.state.NodeGraphCoordinator
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentMap
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private const val WS_PLUGIN_ID = "test.ws.ui.plugin"

private fun wsPluginSchema(): KinetixOperatorSchema =
    KinetixOperatorSchema(
        id = WS_PLUGIN_ID,
        displayName = "Ws Ui Plug",
        category = OperatorCategory.FILTER,
        sockets =
            listOf(
                SocketSpec("clipSource", SocketDirection.INPUT, SocketDataType.IMAGE),
                SocketSpec("wsOut", SocketDirection.OUTPUT, SocketDataType.IMAGE),
            ),
        modes =
            listOf(
                ModeSpec(
                    "default",
                    "Default",
                    visibleParams = listOf("amount", "count", "offset", "position", "tint", "rotation"),
                ),
            ),
        params =
            listOf(
                ParamSpec.FloatParam("amount", "Amount", default = 0.5f, min = 0f, max = 1f, step = 0.05f),
                ParamSpec.IntParam("count", "Count", default = 3, min = 1, max = 5),
                ParamSpec.Vec2Param("offset", "Offset", defaultX = 0.25f, defaultY = -0.5f),
                ParamSpec.Vec3Param("position", "Position", defaultX = 1f, defaultY = 2f, defaultZ = 3f),
                ParamSpec.Color4fParam(
                    "tint",
                    "Tint",
                    defaultR = 0.1f,
                    defaultG = 0.2f,
                    defaultB = 0.3f,
                    defaultA = 0.9f,
                ),
                ParamSpec.QuaternionParam("rotation", "Rotation"),
            ),
        tiling = TilingCapability.PointExact,
        searchSynonyms = listOf("wsui"),
    )

@KinetixPlugin(id = WS_PLUGIN_ID, version = 1)
class WsUiPluginProvider : KinetixPluginProvider {
    override fun provideDescriptor(): PluginOperatorDescriptor =
        PluginOperatorDescriptor(wsPluginSchema(), builtIn = false, tags = setOf("wsui-tag"))
}

private fun pluginRegistry(): KinetixPluginRegistry =
    KinetixPluginRegistry.fromCatalog().also { it.registerProvider(WsUiPluginProvider()) }

private fun graphOf(vararg nodes: GraphNode): NodeGraph =
    NodeGraph(nodes = nodes.associateBy { it.nodeId }.toPersistentMap())

/** TASK-014B WS-C: inspector/coordinator state hygiene and registry threading. */
class InspectorStateHygieneAndPluginUiTest {
    @Test
    fun `mergeParamsPreservingAutomation keeps curve and upserts keyframe at playhead`() {
        val coordinator = NodeGraphCoordinator()
        val animated =
            ParamChannel(
                value = 0.1f,
                curve = KeyframeCurve(listOf(Keyframe(0L, 0.1f), Keyframe(1_000_000L, 0.2f))),
            )
        val graph = graphOf(GraphNode("blur1", "kinetix.blur", params = persistentMapOf("radius" to animated)))
        coordinator.nodeStudioGraphState.value = graph
        coordinator.updateNodeParamsPreservingAutomation(
            graph,
            "blur1",
            mapOf("radius" to ParamChannel.constant(0.5f)),
            playheadUs = 500_000L,
        )
        val channel =
            coordinator.nodeStudioGraphState.value!!
                .nodes
                .getValue("blur1")
                .params
                .getValue("radius")
        assertEquals(0.5f, channel.value)
        val curve = assertNotNull(channel.curve)
        assertEquals(3, curve.keyframes.size)
        assertEquals(0.5f, curve.keyframes.first { it.timeUs == 500_000L }.value)

        // The GLSL sandbox commit goes through the same merge path.
        val sandbox =
            GraphNode(
                "glsl1",
                Stage3DAndSimSchemas.GLSL_SANDBOX_ID,
                params =
                    persistentMapOf(
                        "glow" to
                            ParamChannel(
                                value = 0.1f,
                                curve = KeyframeCurve(listOf(Keyframe(0L, 0.1f), Keyframe(1_000_000L, 0.2f))),
                            ),
                        "tint" to ParamChannel(value = 0.3f, expression = "sin(time)"),
                    ),
            )
        val glslGraph = graphOf(sandbox)
        val withGlow =
            upsertGlslParamChannels(glslGraph, "void main() {}", "glow", floatArrayOf(0.7f), playheadUs = 500_000L)
        val glow =
            withGlow.nodes
                .getValue("glsl1")
                .params
                .getValue("glow")
        assertEquals(0.7f, glow.value)
        assertEquals(3, assertNotNull(glow.curve).keyframes.size)
        val withTint = upsertGlslParamChannels(withGlow, "void main() {}", "tint", floatArrayOf(0.9f))
        val tint =
            withTint.nodes
                .getValue("glsl1")
                .params
                .getValue("tint")
        assertEquals(0.9f, tint.value)
        assertEquals("sin(time)", tint.expression)
    }

    @Test
    fun `mergeParamsPreservingAutomation preserves expression verbatim`() {
        val merged =
            NodeGraphCoordinator.mergeParamsPreservingAutomation(
                currentParams = persistentMapOf("radius" to ParamChannel(value = 0.2f, expression = "clamp(x, 0, 1)")),
                params = mapOf("radius" to ParamChannel.constant(0.8f)),
            )
        val channel = merged.getValue("radius")
        assertEquals(0.8f, channel.value)
        assertEquals("clamp(x, 0, 1)", channel.expression)
        assertNull(channel.curve)
    }

    @Test
    fun `mergeParamsPreservingAutomation rejects non-finite channels`() {
        val base = persistentMapOf("radius" to ParamChannel.constant(0.1f, 0.2f))
        val nanMerged =
            NodeGraphCoordinator.mergeParamsPreservingAutomation(
                base,
                mapOf("radius" to ParamChannel(value = Float.NaN)),
            )
        assertEquals(0.1f, nanMerged.getValue("radius").value)
        assertEquals(0.2f, nanMerged.getValue("radius").valueY)
        val infMerged =
            NodeGraphCoordinator.mergeParamsPreservingAutomation(
                base,
                mapOf(
                    "radius" to ParamChannel(value = 1f, valueY = Float.POSITIVE_INFINITY),
                    "fresh" to ParamChannel.constant(Float.NEGATIVE_INFINITY),
                ),
            )
        assertEquals(base, infMerged)
        assertNull(infMerged["fresh"])
    }

    @Test
    fun `resetNodeParams prunes stale split companion channels`() {
        val coordinator = NodeGraphCoordinator(pluginRegistry = pluginRegistry())
        val node =
            GraphNode(
                "n1",
                WS_PLUGIN_ID,
                params =
                    persistentMapOf(
                        "offset" to ParamChannel.constant(0.9f, 0.8f),
                        "offset.y" to ParamChannel.constant(0.7f),
                        "position" to ParamChannel.constant(5f, 6f),
                        "position.z" to ParamChannel.constant(7f),
                        "amount.y" to ParamChannel.constant(0.4f),
                    ),
            )
        coordinator.resetNodeParams(graphOf(node), "n1")
        val params =
            coordinator.nodeStudioGraphState.value!!
                .nodes
                .getValue("n1")
                .params
        assertNull(params["offset.y"])
        assertNull(params["amount.y"])
        assertEquals(0.25f, params.getValue("offset").value)
        assertEquals(-0.5f, params.getValue("offset").valueY)
        assertEquals(3f, params.getValue("position.z").value)
    }

    @Test
    fun `resetNodeParams resets quaternion channels and clears transient overrides`() {
        val coordinator = NodeGraphCoordinator(pluginRegistry = pluginRegistry())
        val node =
            GraphNode(
                "n1",
                WS_PLUGIN_ID,
                params =
                    persistentMapOf(
                        "rotation.x" to ParamChannel.constant(0.7f),
                        "rotation.y" to ParamChannel.constant(0.8f),
                        "rotation.z" to ParamChannel.constant(0.9f),
                    ),
            )
        coordinator.transientMutationManager.set(OverrideKey("n1", "rotation.x"), 1f)
        coordinator.transientMutationManager.set(OverrideKey("other", "k"), 2f)
        coordinator.resetNodeParams(graphOf(node), "n1")
        val params =
            coordinator.nodeStudioGraphState.value!!
                .nodes
                .getValue("n1")
                .params
        assertEquals(0f, params.getValue("rotation.x").value)
        assertEquals(0f, params.getValue("rotation.y").value)
        assertEquals(0f, params.getValue("rotation.z").value)
        assertNull(coordinator.transientMutationManager.valueOf(OverrideKey("n1", "rotation.x")))
        assertNotNull(coordinator.transientMutationManager.valueOf(OverrideKey("other", "k")))
    }

    @Test
    fun `resetNodeParams works for a registered plugin operator via coordinator registry`() {
        val graph =
            graphOf(
                GraphNode(
                    "plug1",
                    WS_PLUGIN_ID,
                    params =
                        persistentMapOf(
                            "amount" to ParamChannel.constant(0.9f),
                            "offset.y" to ParamChannel.constant(0.7f),
                        ),
                ),
            )
        val coordinator = NodeGraphCoordinator(pluginRegistry = pluginRegistry())
        coordinator.resetNodeParams(graph, "plug1")
        val params =
            coordinator.nodeStudioGraphState.value!!
                .nodes
                .getValue("plug1")
                .params
        assertEquals(0.5f, params.getValue("amount").value)
        assertEquals(0.25f, params.getValue("offset").value)
        assertEquals(-0.5f, params.getValue("offset").valueY)

        // A coordinator bound to the default catalog cannot resolve the plugin schema.
        val plain = NodeGraphCoordinator()
        plain.resetNodeParams(graph, "plug1")
        assertNull(plain.nodeStudioGraphState.value)
    }

    @Test
    fun `deleteNode and deleteNodeRewiring clear matching selection and transient overrides`() {
        val coordinator = NodeGraphCoordinator()
        val a = GraphNode("a", "kinetix.blur")
        val b =
            GraphNode(
                "b",
                "kinetix.blur",
                inputs =
                    persistentMapOf(
                        "clipSource" to
                            com.kinetix3d.model.NodeInput
                                .FromNode("a"),
                    ),
            )
        val graph = graphOf(a, b)
        coordinator.selectedNodeStudioIdState.value = "a"
        coordinator.transientMutationManager.set(OverrideKey("a", "radius"), 1f)
        coordinator.transientMutationManager.set(OverrideKey("b", "radius"), 2f)
        coordinator.deleteNode(graph, "a")
        assertNull(coordinator.selectedNodeStudioIdState.value)
        assertNull(coordinator.transientMutationManager.valueOf(OverrideKey("a", "radius")))
        assertNotNull(coordinator.transientMutationManager.valueOf(OverrideKey("b", "radius")))

        coordinator.selectedNodeStudioIdState.value = "a"
        coordinator.transientMutationManager.set(OverrideKey("a", "radius"), 3f)
        coordinator.deleteNodeRewiring(graph, "a")
        assertNull(coordinator.selectedNodeStudioIdState.value)
        assertNull(coordinator.transientMutationManager.valueOf(OverrideKey("a", "radius")))
    }

    @Test
    fun `onSelectEffects and applyPreset clear stale transient glsl and dangling selection`() {
        val coordinator = NodeGraphCoordinator()
        coordinator.nodeStudioGraphState.value = graphOf(GraphNode("a", "kinetix.blur"))
        coordinator.selectedNodeStudioIdState.value = "a"
        coordinator.transientMutationManager.set(OverrideKey("a", "k"), 1f)
        coordinator.glslCompileErrorState.value = GlslCompileErrorUi(1, "bad")
        coordinator.onSelectEffects(listOf("fx"))
        assertNull(coordinator.nodeStudioGraphState.value)
        assertNull(coordinator.selectedNodeStudioIdState.value)
        assertEquals(0, coordinator.transientMutationManager.snapshot().size)
        assertNull(coordinator.glslCompileErrorState.value)

        coordinator.selectedNodeStudioIdState.value = "b"
        coordinator.transientMutationManager.set(OverrideKey("b", "k"), 1f)
        coordinator.glslCompileErrorState.value = GlslCompileErrorUi(1, "bad")
        coordinator.applyPreset(graphOf(GraphNode("b", "kinetix.blur")))
        assertEquals("b", coordinator.selectedNodeStudioIdState.value)
        assertEquals(0, coordinator.transientMutationManager.snapshot().size)
        assertNull(coordinator.glslCompileErrorState.value)

        coordinator.selectedNodeStudioIdState.value = "missing"
        coordinator.applyPreset(graphOf(GraphNode("b", "kinetix.blur")))
        assertNull(coordinator.selectedNodeStudioIdState.value)
    }

    @Test
    fun `resyncSelectionAndTransientState null clears every transient and selection`() {
        val holder = StudioStateHolder()
        holder.nodeGraph.selectedNodeStudioIdState.value = "a"
        holder.compareNodeIdState.value = "b"
        holder.selectedCurveParamState.value = CurveParamTarget("c", "k", "Label")
        holder.portraitInspectorNodeIdState.value = "d"
        holder.selectedPenVertexIndexState.value = 3
        holder.nodeGraph.glslCompileErrorState.value = GlslCompileErrorUi(1, "err")
        holder.nodeGraph.transientMutationManager.set(OverrideKey("a", "k"), 1f)
        holder.resyncSelectionAndTransientState(null)
        assertNull(holder.nodeGraph.selectedNodeStudioIdState.value)
        assertNull(holder.compareNodeIdState.value)
        assertNull(holder.selectedCurveParamState.value)
        assertNull(holder.portraitInspectorNodeIdState.value)
        assertNull(holder.selectedPenVertexIndexState.value)
        assertNull(holder.nodeGraph.glslCompileErrorState.value)
        assertEquals(
            0,
            holder.nodeGraph.transientMutationManager
                .snapshot()
                .size,
        )
    }

    @Test
    fun `resyncSelectionAndTransientState keeps graphB selections and prunes graphA`() {
        val holder = StudioStateHolder()
        val graphB = graphOf(GraphNode("keep", "kinetix.blur"), GraphNode("other", "kinetix.blur"))
        holder.nodeGraph.selectedNodeStudioIdState.value = "keep"
        holder.compareNodeIdState.value = "drop"
        holder.selectedCurveParamState.value = CurveParamTarget("keep", "k", "Keep")
        holder.portraitInspectorNodeIdState.value = "drop"
        holder.selectedPenVertexIndexState.value = 4
        holder.resyncSelectionAndTransientState(graphB)
        assertEquals("keep", holder.nodeGraph.selectedNodeStudioIdState.value)
        assertNull(holder.compareNodeIdState.value)
        assertEquals("keep", holder.selectedCurveParamState.value?.nodeId)
        assertNull(holder.portraitInspectorNodeIdState.value)
        assertNull(holder.selectedPenVertexIndexState.value)
    }

    @Test
    fun `syncNodeGraphFromClip null clears graph chips selection and transient`() {
        val coordinator = NodeGraphCoordinator()
        coordinator.nodeStudioGraphState.value = graphOf(GraphNode("a", "kinetix.blur"))
        coordinator.selectedNodeStudioIdState.value = "a"
        coordinator.transientMutationManager.set(OverrideKey("a", "k"), 1f)
        coordinator.compositeBlendModeState.intValue = 4
        syncNodeGraphFromClip(coordinator, null)
        assertNull(coordinator.nodeStudioGraphState.value)
        assertTrue(coordinator.selectedEffectsState.value.isEmpty())
        assertNull(coordinator.selectedNodeStudioIdState.value)
        assertEquals(0, coordinator.transientMutationManager.snapshot().size)
        assertEquals(0, coordinator.compositeBlendModeState.intValue)
    }

    @Test
    fun `operatorInspectorModel vector bounds stay finite and non-degenerate`() {
        val equal2 = ParamSpec.Vec2Param("o", "O", defaultX = 0.4f, defaultY = 0.4f)
        assertTrue(OperatorInspectorModel.minValue(equal2) < OperatorInspectorModel.maxValue(equal2))
        val inverted2 = ParamSpec.Vec2Param("o2", "O2", defaultX = 0.9f, defaultY = -0.4f)
        assertTrue(OperatorInspectorModel.minValue(inverted2) < OperatorInspectorModel.maxValue(inverted2))
        val mixed3 = ParamSpec.Vec3Param("p", "P", defaultX = 2f, defaultY = -3f, defaultZ = 2f)
        listOf(mixed3).forEach { spec ->
            val min = OperatorInspectorModel.minValue(spec)
            val max = OperatorInspectorModel.maxValue(spec)
            assertTrue(min.isFinite() && max.isFinite() && min < max)
        }
    }

    @Test
    fun `operatorInspectorModel formatParamValue survives non-finite floats`() {
        val bad = listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        bad.forEach { value ->
            assertEquals("0.00", OperatorInspectorModel.formatParamValue(value, null))
            assertEquals("0", OperatorInspectorModel.formatParamValue(value, null, isInt = true))
            assertEquals("0.0°", OperatorInspectorModel.formatParamValue(value, UnitType.DEGREES))
            assertEquals("0.0Hz", OperatorInspectorModel.formatParamValue(value, UnitType.HERTZ))
            assertEquals("+0.00EV", OperatorInspectorModel.formatParamValue(value, UnitType.STOPS))
        }
    }

    @Test
    fun `operatorInspectorModel controlSpecsFor builds controls for a registered plugin`() {
        val registry = pluginRegistry()
        val schema = assertNotNull(registry.byId(WS_PLUGIN_ID))
        val controls = OperatorInspectorModel.controlSpecsFor(schema.copy(modes = emptyList()), null)
        assertEquals(schema.params.size, controls.size)
        assertTrue(controls.any { it is InspectorControlSpec.SliderControl && it.key == "amount" })
        assertTrue(controls.any { it is InspectorControlSpec.IntSliderControl && it.key == "count" })
        assertTrue(controls.any { it is InspectorControlSpec.Vec2Control && it.key == "offset" })
        assertTrue(controls.any { it is InspectorControlSpec.Vec3Control && it.key == "position" })
        assertTrue(controls.any { it is InspectorControlSpec.ColorSwatchControl && it.key == "tint" })
        assertTrue(controls.any { it is InspectorControlSpec.EulerAnglesControl && it.key == "rotation" })
    }

    @Test
    fun `curveGraphBinding lists plugin float params with the registry`() {
        val registry = pluginRegistry()
        val graph = graphOf(GraphNode("plug1", WS_PLUGIN_ID))
        val targets = CurveGraphBinding.listEditableParams(graph, registry)
        assertTrue(targets.any { it.paramKey == "amount" })
        assertTrue(targets.any { it.paramKey == "offset.y" })
        assertTrue(targets.any { it.paramKey == "tint.a" })
        // The default catalog does not know the plugin, so only the node id fallback label is used.
        val withoutRegistry = CurveGraphBinding.listEditableParams(graph)
        assertTrue(withoutRegistry.isEmpty())
    }

    @Test
    fun `presetShareCard parseImportInput resolves plugin display names`() {
        val payload =
            com.kinetix3d.model.PresetShareCardPayload(
                title = "Plugin preset",
                creatorHandle = "@tester",
                nodes = listOf(com.kinetix3d.model.CompactNodeEntry(schemaId = WS_PLUGIN_ID)),
            )
        val url =
            com.kinetix3d.model.PresetShareCardCodec
                .encodeUrl(payload)
                .getOrThrow()
        val registry = pluginRegistry()
        val resolved = PresetShareCardUiHelper.parseImportInput(url, registry) as PresetDecodeState.Preview
        assertTrue(resolved.summaryLines.any { it.contains("Ws Ui Plug") })
        val plain = PresetShareCardUiHelper.parseImportInput(url) as PresetDecodeState.Preview
        assertTrue(plain.summaryLines.none { it.contains("Ws Ui Plug") })
    }

    @Test
    fun `operatorSearchIndex discovers a registered plugin by name and tag`() {
        val registry = KinetixPluginRegistry.fromCatalog()
        val coordinator = NodeGraphCoordinator(pluginRegistry = registry)
        assertTrue(coordinator.operatorSearchIndex.search("Ws Ui Plug").isEmpty())
        registry.registerProvider(WsUiPluginProvider())
        // The revision-cached getter rebuilds after the late registration.
        assertTrue(coordinator.operatorSearchIndex.search("Ws Ui Plug").any { it.schema.id == WS_PLUGIN_ID })
        assertTrue(coordinator.operatorSearchIndex.search("wsui").any { it.schema.id == WS_PLUGIN_ID })
        assertSame(coordinator.operatorSearchIndex, coordinator.operatorSearchIndex)
    }

    @Test
    fun `mergeParamsPreservingAutomation skips the X keyframe on a vec y-only edit`() {
        val curve = KeyframeCurve(listOf(Keyframe(0L, 0.1f), Keyframe(1_000_000L, 0.2f)))
        val existing = ParamChannel(value = 0.1f, valueY = 0.2f, curve = curve)
        val merged =
            NodeGraphCoordinator.mergeParamsPreservingAutomation(
                persistentMapOf("offset" to existing),
                mapOf("offset" to ParamChannel(value = 0.1f, valueY = 0.9f)),
                playheadUs = 500_000L,
            )
        val channel = merged.getValue("offset")
        assertEquals(0.9f, channel.valueY)
        assertEquals(curve.keyframes, assertNotNull(channel.curve).keyframes)
    }

    @Test
    fun `mergeParamsPreservingAutomation keeps hold keyframes when the value is unchanged`() {
        val curve = KeyframeCurve(listOf(Keyframe(0L, 0.4f), Keyframe(1_000_000L, 0.4f)))
        val merged =
            NodeGraphCoordinator.mergeParamsPreservingAutomation(
                persistentMapOf("radius" to ParamChannel(value = 0.4f, curve = curve)),
                mapOf("radius" to ParamChannel.constant(0.4f)),
                playheadUs = 250_000L,
            )
        val channel = merged.getValue("radius")
        assertEquals(0.4f, channel.value)
        val keyframes = assertNotNull(channel.curve).keyframes
        assertEquals(3, keyframes.size)
        assertTrue(keyframes.any { it.timeUs == 250_000L && it.value == 0.4f })
    }

    @Test
    fun `eulerSliderRange keeps the default value inside the window`() {
        assertEquals(-180f..180f, eulerSliderRange(90f, UnitType.DEGREES, 0f))
        val local = eulerSliderRange(0.5f, null, -0.25f)
        assertTrue(-0.25f in local)
        assertTrue(0.5f in local)
        assertEquals(-1.25f, local.start)
        assertEquals(1.5f, local.endInclusive)
        assertTrue(0.5f in eulerSliderRange(0.5f, null))
    }

    @Test
    fun `addFxOperatorItems lists a registered plugin`() {
        val items = addFxOperatorItems(pluginRegistry())
        assertTrue(items.any { it.id == WS_PLUGIN_ID && it.displayName == "Ws Ui Plug" })
        assertTrue(addFxOperatorItems().none { it.id == WS_PLUGIN_ID })
    }

    @Test
    fun `upsertColorWheel threads the registry into topology insertion`() {
        val graph = demoClipGraph()
        assertSame(
            graph,
            upsertColorWheel(graph, "lift", ColorWheelRgb(0.1f, 0.2f, 0.3f), registry = KinetixPluginRegistry.empty()),
        )
        val inserted = upsertColorWheel(graph, "lift", ColorWheelRgb(0.1f, 0.2f, 0.3f))
        val suite = assertNotNull(inserted.nodes.values.firstOrNull { it.schemaId == "kinetix.color-suite" })
        assertEquals(0.1f, suite.params.getValue("lift").value)
        assertEquals(0.2f, suite.params.getValue("lift.y").value)
        assertEquals(0.3f, suite.params.getValue("lift.z").value)
    }
}

/** TASK-014B WS-C Compose semantics: slider reset gating, drag width invariance, vec split-Y. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class InspectorComposeStateHygieneTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `vec2 split y reads the split channel and reset commits both channels`() {
        val schema = wsPluginSchema()
        val spec = schema.params.first { it.key == "offset" }
        val node =
            GraphNode(
                "n1",
                WS_PLUGIN_ID,
                params =
                    persistentMapOf(
                        "offset" to ParamChannel.constant(0.1f, 0.2f),
                        "offset.y" to ParamChannel.constant(0.9f),
                    ),
            )
        var committed: Map<String, ParamChannel>? = null
        composeRule.setContent {
            KinetixTheme {
                InspectorControl(
                    node = node,
                    schema = schema,
                    control = OperatorInspectorModel.controlSpecFor(schema, spec),
                    playheadUsProvider = { 0L },
                    onSelectNode = {},
                    onSplineAction = {},
                    onPreviewOverrides = {},
                    onCommitChannels = { _, channels -> committed = channels },
                    onToggleKeyframe = { _, _, _ -> },
                    onColorPickRequest = { _, _, _ -> },
                    onTextInputOrModalActiveChange = {},
                )
            }
        }
        val descriptions =
            composeRule
                .onNodeWithTag("inspector_slider_offset.y")
                .fetchSemanticsNode()
                .config[SemanticsProperties.ContentDescription]
        assertTrue(descriptions.any { it == "Offset.y: 0.90" })
        composeRule.onNodeWithTag("inspector_reset_offset.y").performClick()
        val channels = assertNotNull(committed)
        assertEquals(0.1f, channels.getValue("offset").value)
        assertEquals(-0.5f, channels.getValue("offset").valueY)
        assertEquals(-0.5f, channels.getValue("offset.y").value)
    }

    @Test
    fun `inspectorParamSlider gates the reset affordance on the committed delta`() {
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.width(400.dp)) {
                    InspectorParamSlider(
                        pointerKey = "d",
                        tagKey = "defaulted",
                        label = "Defaulted",
                        valueText = "0.50",
                        min = 0f,
                        max = 1f,
                        currentValue = 0.5f,
                        isInt = false,
                        defaultValue = 0.5f,
                    )
                    InspectorParamSlider(
                        pointerKey = "m",
                        tagKey = "moved",
                        label = "Moved",
                        valueText = "0.80",
                        min = 0f,
                        max = 1f,
                        currentValue = 0.8f,
                        isInt = false,
                        defaultValue = 0.5f,
                    )
                    InspectorParamSlider(
                        pointerKey = "s",
                        tagKey = "forced",
                        label = "Forced",
                        valueText = "0.50",
                        min = 0f,
                        max = 1f,
                        currentValue = 0.5f,
                        isInt = false,
                        defaultValue = 0.5f,
                        showReset = true,
                    )
                }
            }
        }
        composeRule.onNodeWithTag("inspector_reset_defaulted").assertDoesNotExist()
        composeRule.onNodeWithTag("inspector_reset_moved").assertExists()
        composeRule.onNodeWithTag("inspector_reset_forced").assertExists()
    }

    @Test
    fun `inspectorParamSlider keeps width invariant and shows the live draft during drag`() {
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.width(400.dp)) {
                    InspectorParamSlider(
                        pointerKey = "a",
                        tagKey = "fromDefault",
                        label = "From default",
                        valueText = "0.50",
                        min = 0f,
                        max = 1f,
                        currentValue = 0.5f,
                        isInt = false,
                        defaultValue = 0.5f,
                    )
                    InspectorParamSlider(
                        pointerKey = "b",
                        tagKey = "fromCustom",
                        label = "From custom",
                        valueText = "0.90",
                        min = 0f,
                        max = 1f,
                        currentValue = 0.9f,
                        isInt = false,
                        defaultValue = 0.2f,
                    )
                }
            }
        }
        listOf("fromDefault" to 0.5f, "fromCustom" to 0.9f).forEach { (tag, start) ->
            val node = composeRule.onNodeWithTag("inspector_slider_$tag")
            val widthBefore = node.fetchSemanticsNode().boundsInRoot.width
            node.performTouchInput { down(center) }
            val widthDuringDown = node.fetchSemanticsNode().boundsInRoot.width
            node.performTouchInput { moveTo(Offset(width - 1f, center.y)) }
            composeRule.waitForIdle()
            val range = node.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
            assertTrue(range.current > start, "draft must follow the finger ($tag)")
            val widthDuringDrag = node.fetchSemanticsNode().boundsInRoot.width
            assertEquals(widthBefore, widthDuringDown, 0.01f)
            assertEquals(widthBefore, widthDuringDrag, 0.01f)
            node.performTouchInput { up() }
        }
    }
}
