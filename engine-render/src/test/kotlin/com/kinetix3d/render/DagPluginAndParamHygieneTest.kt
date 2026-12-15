package com.kinetix3d.render

import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.KinetixOperatorCatalog
import com.kinetix3d.model.KinetixOperatorSchema
import com.kinetix3d.model.KinetixPluginRegistry
import com.kinetix3d.model.ModeSpec
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.model.OperatorCategory
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.ParamSpec
import com.kinetix3d.model.PluginOperatorDescriptor
import com.kinetix3d.model.SocketDataType
import com.kinetix3d.model.SocketDirection
import com.kinetix3d.model.SocketSpec
import com.kinetix3d.model.TilingCapability
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.render.plan.DagRenderPlanner
import com.kinetix3d.render.plan.DoDRect
import com.kinetix3d.render.plan.RenderPassPlan
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * WS-B coverage for TASK-014B: registry-backed parameter resolution, component
 * defaults, NaN/Infinity sanitization, schema clamping, planner apron guards,
 * plugin pass-handler dispatch and legacy datamosh reconciliation.
 */
class DagPluginAndParamHygieneTest {
    private val customId = "kinetix.test-plugin"
    private val comp = CompSettings(width = 1920, height = 1080, fps = 60.0)
    private val tier2 =
        DeviceCapabilityProfile.tier2Default().copy(
            supportsRgba16f = true,
            glesMajor = 3,
            glesMinor = 2,
            largeMemoryClassMb = 512,
        )

    private fun customSchema(): KinetixOperatorSchema =
        KinetixOperatorSchema(
            id = customId,
            displayName = "Test Plugin",
            category = OperatorCategory.FILTER,
            sockets =
                listOf(
                    SocketSpec("clipSource", SocketDirection.INPUT, SocketDataType.IMAGE),
                    SocketSpec("out", SocketDirection.OUTPUT, SocketDataType.IMAGE),
                ),
            modes =
                listOf(
                    ModeSpec(
                        "default",
                        "Default",
                        visibleParams = listOf("amount", "offset", "pos", "tint", "rot"),
                    ),
                ),
            params =
                listOf(
                    ParamSpec.FloatParam("amount", "Amount", default = 0.42f, min = 0f, max = 1f),
                    ParamSpec.Vec2Param("offset", "Offset", defaultX = 0.1f, defaultY = 0.2f),
                    ParamSpec.Vec3Param("pos", "Position", defaultX = 0.3f, defaultY = 0.4f, defaultZ = 0.5f),
                    ParamSpec.Color4fParam(
                        "tint",
                        "Tint",
                        defaultR = 0.6f,
                        defaultG = 0.7f,
                        defaultB = 0.8f,
                        defaultA = 0.9f,
                    ),
                    ParamSpec.QuaternionParam("rot", "Rotation"),
                ),
            tiling = TilingCapability.PointExact,
        )

    private fun registryWith(schema: KinetixOperatorSchema = customSchema()): KinetixPluginRegistry =
        KinetixPluginRegistry.fromCatalog().register(PluginOperatorDescriptor(schema, builtIn = false))

    private fun graphWith(vararg nodes: GraphNode): NodeGraph {
        val entries = linkedMapOf<String, GraphNode>()
        entries[NodeSchemaIds.GROUP_INPUT] = GraphNode(NodeSchemaIds.GROUP_INPUT, NodeSchemaIds.GROUP_INPUT)
        nodes.forEach { entries[it.nodeId] = it }
        val last = nodes.lastOrNull()?.nodeId ?: NodeSchemaIds.GROUP_INPUT
        entries[NodeSchemaIds.GROUP_OUTPUT] =
            GraphNode(
                nodeId = NodeSchemaIds.GROUP_OUTPUT,
                schemaId = NodeSchemaIds.GROUP_OUTPUT,
                inputs = persistentMapOf("clipSource" to NodeInput.FromNode(last)),
            )
        return NodeGraph(nodes = entries.toPersistentHashMap())
    }

    private fun contextFor(
        schemaId: String,
        nodeId: String = "n1",
    ): NodePassContext =
        NodePassContext().apply {
            pass =
                RenderPassPlan(
                    nodeId = nodeId,
                    schemaId = schemaId,
                    modeId = null,
                    tiling = TilingCapability.PointExact,
                    outputDoD = DoDRect(0f, 0f, 16f, 16f),
                    requiredRoI = DoDRect(0f, 0f, 16f, 16f),
                    isBarrier = false,
                    usesUnderlyingComposite = false,
                )
        }

    private fun resolve(
        graph: NodeGraph,
        nodeId: String,
        key: String,
        fallback: Float = -1f,
        registry: KinetixPluginRegistry = KinetixPluginRegistry.default,
        clampToSchema: Boolean = false,
    ): Float =
        DagParamResolver.resolve(
            graph = graph,
            nodeId = nodeId,
            key = key,
            fallback = fallback,
            ptsUs = 0L,
            registry = registry,
            clampToSchema = clampToSchema,
        )

    @Test
    fun `resolve returns custom plugin schema defaults when registry is supplied`() {
        val registry = registryWith()
        val graph = graphWith(GraphNode("n1", customId))

        assertEquals(0.42f, resolve(graph, "n1", "amount", registry = registry))
        assertEquals(-1f, resolve(graph, "n1", "amount"), "default registry does not know the plugin")
    }

    @Test
    fun `resolveY returns custom plugin Vec2Param defaultY when registry is supplied`() {
        val registry = registryWith()
        val graph = graphWith(GraphNode("n1", customId))

        assertEquals(
            0.2f,
            DagParamResolver.resolveY(graph, "n1", "offset", fallback = -1f, ptsUs = 0L, registry = registry),
        )
    }

    @Test
    fun `component defaults resolve Color4fParam r g b a`() {
        val registry = registryWith()
        val graph = graphWith(GraphNode("n1", customId))

        assertEquals(0.6f, resolve(graph, "n1", "tint.r", registry = registry))
        assertEquals(0.7f, resolve(graph, "n1", "tint.g", registry = registry))
        assertEquals(0.8f, resolve(graph, "n1", "tint.b", registry = registry))
        assertEquals(0.9f, resolve(graph, "n1", "tint.a", registry = registry))
    }

    @Test
    fun `component defaults resolve Vec3 x y z and Vec2 x y`() {
        val registry = registryWith()
        val graph = graphWith(GraphNode("n1", customId))

        assertEquals(0.3f, resolve(graph, "n1", "pos.x", registry = registry))
        assertEquals(0.4f, resolve(graph, "n1", "pos.y", registry = registry))
        assertEquals(0.5f, resolve(graph, "n1", "pos.z", registry = registry))
        assertEquals(0.1f, resolve(graph, "n1", "offset.x", registry = registry))
        assertEquals(0.2f, resolve(graph, "n1", "offset.y", registry = registry))
    }

    @Test
    fun `component defaults resolve Quaternion x y z to zero and w to one`() {
        val registry = registryWith()
        val graph = graphWith(GraphNode("n1", customId))

        assertEquals(0f, resolve(graph, "n1", "rot.x", registry = registry))
        assertEquals(0f, resolve(graph, "n1", "rot.y", registry = registry))
        assertEquals(0f, resolve(graph, "n1", "rot.z", registry = registry))
        assertEquals(1f, resolve(graph, "n1", "rot.w", registry = registry))
    }

    @Test
    fun `resolve sanitizes NaN and infinities from transient overrides`() {
        val graph = graphWith(GraphNode("n1", "kinetix.blur"))
        listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY).forEach { bad ->
            val overrides = TransientOverrideMap.of(mapOf(OverrideKey("n1", "radius") to bad))
            assertEquals(
                0.02f,
                DagParamResolver.resolve(
                    graph,
                    "n1",
                    "radius",
                    fallback = 0f,
                    ptsUs = 0L,
                    overrides = overrides,
                ),
                "override $bad must fall back to the schema default",
            )
        }
    }

    @Test
    fun `resolve sanitizes NaN and infinities from static channels and expressions`() {
        val graph =
            graphWith(
                GraphNode(
                    "static",
                    "kinetix.blur",
                    params = persistentMapOf("radius" to ParamChannel(value = Float.NaN)),
                ),
                GraphNode(
                    "nanExpr",
                    "kinetix.blur",
                    params = persistentMapOf("radius" to ParamChannel(value = Float.NaN, expression = "value")),
                ),
                GraphNode(
                    "infExpr",
                    "kinetix.blur",
                    params =
                        persistentMapOf(
                            "radius" to ParamChannel(value = Float.POSITIVE_INFINITY, expression = "value"),
                        ),
                ),
            )

        assertEquals(0.02f, resolve(graph, "static", "radius", fallback = 0f))
        // The expression runtime already maps non-finite results/base values to a finite
        // fallback; the resolver guarantee is that nothing non-finite ever escapes.
        assertTrue(resolve(graph, "nanExpr", "radius", fallback = 0f).isFinite())
        assertTrue(resolve(graph, "infExpr", "radius", fallback = 0f).isFinite())
    }

    @Test
    fun `clampToSchema clamps Float Int and Bool params while the default preserves them`() {
        val graph =
            graphWith(
                GraphNode(
                    "blur",
                    "kinetix.blur",
                    params = persistentMapOf("radius" to ParamChannel.constant(2f)),
                ),
                GraphNode(
                    "glitch",
                    "kinetix.glitch",
                    params = persistentMapOf("seed" to ParamChannel.constant(20_000f)),
                ),
                GraphNode(
                    "tiles",
                    "kinetix.tiles",
                    params = persistentMapOf("offsetVertically" to ParamChannel.constant(5f)),
                ),
            )

        assertEquals(2f, resolve(graph, "blur", "radius"))
        assertEquals(0.5f, resolve(graph, "blur", "radius", clampToSchema = true))
        assertEquals(9999f, resolve(graph, "glitch", "seed", clampToSchema = true))
        assertEquals(1f, resolve(graph, "tiles", "offsetVertically", clampToSchema = true))
    }

    @Test
    fun `resolveY sanitizes overrides split y channels and packed valueY`() {
        val graph =
            graphWith(
                GraphNode("plain", "kinetix.optics"),
                GraphNode(
                    "split",
                    "kinetix.optics",
                    params = persistentMapOf("lightOrigin.y" to ParamChannel(value = Float.NaN)),
                ),
                GraphNode(
                    "packed",
                    "kinetix.optics",
                    params = persistentMapOf("lightOrigin" to ParamChannel(value = 0f, valueY = Float.NaN)),
                ),
            )
        val overrides = TransientOverrideMap.of(mapOf(OverrideKey("plain", "lightOrigin.y") to Float.POSITIVE_INFINITY))

        assertEquals(
            0.5f,
            DagParamResolver.resolveY(graph, "plain", "lightOrigin", fallback = 0f, ptsUs = 0L, overrides = overrides),
        )
        assertEquals(0.5f, DagParamResolver.resolveY(graph, "split", "lightOrigin", fallback = 0f, ptsUs = 0L))
        assertEquals(0.5f, DagParamResolver.resolveY(graph, "packed", "lightOrigin", fallback = 0f, ptsUs = 0L))
    }

    @Test
    fun `planner with a registry plans a graph containing a registered plugin node`() {
        val registry = registryWith()
        val base = NodeGraph.passthrough()
        val input = base.nodes.getValue(NodeSchemaIds.GROUP_INPUT)
        val output = base.nodes.getValue(NodeSchemaIds.GROUP_OUTPUT)
        val pluginNode =
            GraphNode(
                nodeId = "plugin",
                schemaId = customId,
                inputs = persistentMapOf("clipSource" to NodeInput.FromNode(input.nodeId)),
            )
        val graph =
            base.copy(
                nodes =
                    base.nodes
                        .putting("plugin", pluginNode)
                        .putting(
                            output.nodeId,
                            output.copy(inputs = persistentMapOf("clipSource" to NodeInput.FromNode("plugin"))),
                        ),
            )

        val plan = DagRenderPlanner(registry).plan(graph, comp, previewScale = 0.5f, profile = tier2)

        assertTrue(plan.passes.any { it.schemaId == customId })
    }

    @Test
    fun `planner secondary catalog constructor remains backward compatible`() {
        val plan = DagRenderPlanner(KinetixOperatorCatalog).plan(NodeGraph.passthrough(), comp, 0.5f, tier2)

        assertEquals(1, plan.tiles.size)
        assertTrue(plan.passes.isNotEmpty())
    }

    @Test
    fun `planner ignores negative NaN and infinite apron params`() {
        val planner = DagRenderPlanner()
        val baseline = planner.plan(graphWith(GraphNode("blur", "kinetix.blur")), comp, 0.5f, tier2)

        listOf(Float.NaN, -5f, Float.POSITIVE_INFINITY).forEach { bad ->
            val graph =
                graphWith(
                    GraphNode(
                        "blur",
                        "kinetix.blur",
                        params = persistentMapOf("radius" to ParamChannel.constant(bad)),
                    ),
                )
            val plan = planner.plan(graph, comp, 0.5f, tier2)
            val tile = plan.tiles.single()
            assertEquals(baseline.tiles.single().apronPx, tile.apronPx, "apron for $bad")
            assertTrue(tile.requiredRoI.left.isFinite() && tile.requiredRoI.top.isFinite())
            assertTrue(tile.requiredRoI.right.isFinite() && tile.requiredRoI.bottom.isFinite())
            assertTrue(
                plan.passes
                    .first { it.schemaId == "kinetix.blur" }
                    .outputDoD.width
                    .isFinite(),
            )
        }
    }

    @Test
    fun `withHandlers merges handlers immutably`() {
        val original = NodePassRegistry(mapOf("a" to NodePassHandler { true }))
        val extraHandler = NodePassHandler { true }

        val merged = original.withHandlers(mapOf("b" to extraHandler))

        assertNotSame(original, merged)
        assertNull(original.handlerFor("b"))
        assertSame(extraHandler, merged.handlerFor("b"))
        assertTrue(merged.handlerFor("a") != null)
        assertSame(original, original.withHandlers(emptyMap()))
    }

    @Test
    fun `execute forwards the plugin registry and clamps through param and paramY`() {
        val registry = registryWith()
        var seenRegistry: KinetixPluginRegistry? = null
        var x = 0f
        var y = 0f
        val passRegistry =
            NodePassRegistry(
                mapOf(
                    customId to
                        NodePassHandler { ctx ->
                            seenRegistry = ctx.pluginRegistry
                            x = ctx.param("n1", "amount", 0f)
                            y = ctx.paramY("n1", "offset", 0f)
                            true
                        },
                ),
            )
        val graph =
            graphWith(
                GraphNode(
                    "n1",
                    customId,
                    params =
                        persistentMapOf(
                            "amount" to ParamChannel.constant(2f),
                            "offset" to ParamChannel(value = 0.1f, valueY = 0.9f),
                        ),
                ),
            )
        val ctx =
            contextFor(customId).apply {
                this.graph = graph
                pluginRegistry = registry
            }

        assertTrue(passRegistry.execute(ctx))
        assertSame(registry, seenRegistry)
        assertEquals(1f, x, "out-of-range FloatParam is clamped to max")
        assertEquals(0.9f, y)
    }

    @Test
    fun `executor with extra handlers exposes the plugin id alongside all built-ins`() {
        val pool = ReferenceCountedFboPool(budgetBytes = 8L * 1024 * 1024)
        val source =
            object : SourceTexture {
                override val textureId: Int = 1

                override fun initialize(): Boolean = true

                override fun release() = Unit
            }
        val executor =
            DagRenderExecutor(
                pool = pool,
                source = source,
                extraPassHandlers = mapOf(customId to NodePassHandler { true }),
            )

        val ids = executor.registeredSchemaIds()

        assertTrue(ids.containsAll(NodePassSchemaIds.ALL), "missing built-in ids: ${NodePassSchemaIds.ALL - ids}")
        assertTrue(customId in ids)
        assertFalse(customId in NodePassSchemaIds.ALL)
    }

    @Test
    fun `legacy datamosh params are clamped to bounded ranges`() {
        fun paramsFor(
            intensity: Float,
            seed: Float,
        ): Pair<Float, Float> {
            val ctx = contextFor("kinetix.time-fx")
            ctx.graph = NodeGraph.passthrough()
            ctx.overrides =
                TransientOverrideMap.of(
                    mapOf(
                        OverrideKey("n1", "intensity") to intensity,
                        OverrideKey("n1", "seed") to seed,
                    ),
                )
            return DagFxPassHandlers.resolveLegacyDatamoshParams(ctx)
        }

        assertEquals(1f to 9999f, paramsFor(5f, 50_000f))
        assertEquals(0f to 0f, paramsFor(-2f, -7f))
        assertEquals(0.5f to 0f, paramsFor(Float.NaN, Float.NEGATIVE_INFINITY))
    }
}
