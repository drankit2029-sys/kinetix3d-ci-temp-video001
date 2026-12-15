package com.kinetix3d.model

import kotlinx.collections.immutable.persistentMapOf
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

private const val CUSTOM_014C_OP_ID = "test.014c.custom"

private fun custom014cSchema(): KinetixOperatorSchema =
    KinetixOperatorSchema(
        id = CUSTOM_014C_OP_ID,
        displayName = "014C Custom",
        category = OperatorCategory.FILTER,
        sockets =
            listOf(
                SocketSpec("clipSource", SocketDirection.INPUT, SocketDataType.IMAGE),
                SocketSpec("pointsIn", SocketDirection.INPUT, SocketDataType.POINTS),
                SocketSpec("customOut", SocketDirection.OUTPUT, SocketDataType.IMAGE),
            ),
        tiling = TilingCapability.PointExact,
    )

@KinetixPlugin(id = CUSTOM_014C_OP_ID, version = 1)
private class Custom014cProvider : KinetixPluginProvider {
    override fun provideDescriptor(): PluginOperatorDescriptor =
        PluginOperatorDescriptor(custom014cSchema(), builtIn = false)
}

class NodeGraphTopologyHardeningTest {
    private val density = NodeGraphTopologyHelper.DEFAULT_WORLD_DENSITY_PX
    private val hGap = 280f * density
    private val vStep = 140f * density
    private val collideX = 240f * density
    private val collideY = 120f * density

    private fun node(
        id: String,
        schema: String,
        vararg inputs: Pair<String, String>,
        pos: Vec2 = Vec2.ZERO,
    ): GraphNode =
        GraphNode(
            nodeId = id,
            schemaId = schema,
            inputs =
                persistentMapOf(
                    *inputs.map { (socket, upstream) -> socket to NodeInput.FromNode(upstream) }.toTypedArray(),
                ),
            canvasPosition = pos,
        )

    private fun ioGraph(): NodeGraph =
        NodeGraph(
            nodes =
                persistentMapOf(
                    NodeSchemaIds.GROUP_INPUT to
                        node(NodeSchemaIds.GROUP_INPUT, NodeSchemaIds.GROUP_INPUT),
                    "blur" to
                        node(
                            "blur",
                            "kinetix.blur",
                            "clipSource" to NodeSchemaIds.GROUP_INPUT,
                        ),
                    "custom" to
                        node(
                            "custom",
                            CUSTOM_014C_OP_ID,
                            "clipSource" to "blur",
                        ),
                    NodeSchemaIds.GROUP_OUTPUT to
                        node(
                            NodeSchemaIds.GROUP_OUTPUT,
                            NodeSchemaIds.GROUP_OUTPUT,
                            "clipSource" to "custom",
                        ),
                ),
        )

    /**
     * Anchor at x=0 and downstream consumer at x=2*hGap, so the auto-splice seed is the
     * free midpoint (hGap, 0): half a gap away from both ends (> collideX).
     */
    private fun spliceGraph(blockers: List<Vec2>): NodeGraph {
        val base =
            persistentMapOf(
                NodeSchemaIds.GROUP_INPUT to
                    node(NodeSchemaIds.GROUP_INPUT, NodeSchemaIds.GROUP_INPUT, pos = Vec2(0f, 0f)),
                "anchor" to
                    node(
                        "anchor",
                        "kinetix.blur",
                        "clipSource" to NodeSchemaIds.GROUP_INPUT,
                        pos = Vec2(0f, 0f),
                    ),
                "down" to
                    node("down", "kinetix.glow", "clipSource" to "anchor", pos = Vec2(2f * hGap, 0f)),
                NodeSchemaIds.GROUP_OUTPUT to
                    node(
                        NodeSchemaIds.GROUP_OUTPUT,
                        NodeSchemaIds.GROUP_OUTPUT,
                        "clipSource" to "down",
                        pos = Vec2(3f * hGap, 0f),
                    ),
            )
        var nodes = base
        blockers.forEachIndexed { index, pos ->
            nodes = nodes.putting("b$index", node("b$index", "kinetix.blur", pos = pos))
        }
        return NodeGraph(nodes = nodes)
    }

    private fun collides(
        a: Vec2,
        b: Vec2,
    ): Boolean = abs(a.x - b.x) < collideX && abs(a.y - b.y) < collideY

    @Test
    fun `areSocketsCompatible accepts matching image sockets on io and blur`() {
        val graph = ioGraph()
        assertTrue(
            NodeGraphTopologyHelper.areSocketsCompatible(
                graph,
                NodeSchemaIds.GROUP_INPUT,
                "clipSource",
                "blur",
                "clipSource",
            ),
        )
        assertTrue(
            NodeGraphTopologyHelper.areSocketsCompatible(
                graph,
                "blur",
                "out",
                NodeSchemaIds.GROUP_OUTPUT,
                "clipSource",
            ),
        )
    }

    @Test
    fun `areSocketsCompatible rejects mismatched types and accepts group input out alias`() {
        val graph = ioGraph()
        assertTrue(
            NodeGraphTopologyHelper.areSocketsCompatible(
                graph,
                NodeSchemaIds.GROUP_INPUT,
                "out",
                "blur",
                "clipSource",
            ),
        )
        assertFalse(
            NodeGraphTopologyHelper.areSocketsCompatible(graph, "blur", "out", "blur", "mask"),
        )
        assertFalse(
            NodeGraphTopologyHelper.areSocketsCompatible(graph, "blur", "out", "custom", "pointsIn"),
        )
        assertFalse(
            NodeGraphTopologyHelper.areSocketsCompatible(
                graph,
                NodeSchemaIds.GROUP_INPUT,
                "clipSource",
                "blur",
                "mask",
            ),
        )
    }

    @Test
    fun `areSocketsCompatible rejects missing nodes sockets and inverted directions`() {
        val graph = ioGraph()
        assertFalse(NodeGraphTopologyHelper.areSocketsCompatible(graph, "missing", "out", "blur", "clipSource"))
        assertFalse(NodeGraphTopologyHelper.areSocketsCompatible(graph, "blur", "out", "missing", "clipSource"))
        assertFalse(
            NodeGraphTopologyHelper.areSocketsCompatible(
                graph,
                NodeSchemaIds.GROUP_INPUT,
                "nope",
                "blur",
                "clipSource",
            ),
        )
        assertFalse(NodeGraphTopologyHelper.areSocketsCompatible(graph, "blur", "out", "blur", "nope"))
        // blur.clipSource is an INPUT, but requested as an OUTPUT source.
        assertFalse(
            NodeGraphTopologyHelper.areSocketsCompatible(graph, "blur", "clipSource", NodeSchemaIds.GROUP_INPUT, "out"),
        )
        // GROUP_OUTPUT.out is an OUTPUT, but requested as an INPUT target.
        assertFalse(
            NodeGraphTopologyHelper.areSocketsCompatible(graph, "blur", "out", NodeSchemaIds.GROUP_OUTPUT, "out"),
        )
    }

    @Test
    fun `areSocketsCompatible resolves custom plugin schemas via supplied registry`() {
        val graph = ioGraph()
        val registry = KinetixPluginRegistry.fromCatalog().registerProvider(Custom014cProvider())
        assertTrue(
            NodeGraphTopologyHelper.areSocketsCompatible(
                graph,
                "custom",
                "customOut",
                "blur",
                "clipSource",
                registry,
            ),
        )
        assertFalse(
            NodeGraphTopologyHelper.areSocketsCompatible(graph, "custom", "customOut", "blur", "clipSource"),
        )
        assertFalse(
            NodeGraphTopologyHelper.areSocketsCompatible(
                graph,
                "custom",
                "customOut",
                "blur",
                "clipSource",
                KinetixPluginRegistry.empty(),
            ),
        )
    }

    @Test
    fun `insertOperatorAutoSplice stacks five operators without overlap or oscillation`() {
        val base = Vec2(hGap, 0f)
        var graph =
            spliceGraph(
                listOf(
                    base,
                    Vec2(base.x, base.y + vStep),
                    Vec2(base.x, base.y - vStep),
                    Vec2(base.x, base.y + 2f * vStep),
                    Vec2(base.x, base.y - 2f * vStep),
                ),
            )
        for (i in 1..5) {
            graph =
                NodeGraphTopologyHelper.insertOperatorAutoSplice(
                    graph,
                    "kinetix.blur",
                    null,
                    "n$i",
                    anchorNodeId = "anchor",
                    densityPx = density,
                )
        }
        val inserted = (1..5).map { graph.nodes.getValue("n$it").canvasPosition }
        assertEquals(inserted.toSet().size, inserted.size, "oscillating insert produced duplicate slots: $inserted")
        inserted.forEachIndexed { i, pos ->
            graph.nodes
                .filterKeys { !it.startsWith("n") }
                .forEach { (id, other) ->
                    assertFalse(collides(pos, other.canvasPosition), "inserted n${i + 1} collides with $id")
                }
            inserted.forEachIndexed { j, other ->
                if (i != j) assertFalse(collides(pos, other), "inserted n${i + 1} collides with n${j + 1}")
            }
        }
        assertFalse(NodeGraphTopologyHelper.hasAnyCycle(graph))
        assertIs<TopoSortResult.Success>(graph.topoSort())
    }

    @Test
    fun `insertOperatorAutoSplice probes symmetric offsets around the seed position`() {
        val base = Vec2(hGap, 0f)
        val graph =
            spliceGraph(
                listOf(
                    base,
                    Vec2(base.x, base.y + vStep),
                ),
            )
        val result =
            NodeGraphTopologyHelper.insertOperatorAutoSplice(
                graph,
                "kinetix.blur",
                null,
                "probe",
                anchorNodeId = "anchor",
                densityPx = density,
            )
        val pos = result.nodes.getValue("probe").canvasPosition
        assertTrue(abs(pos.x - base.x) < 1e-3f, "x should stay on the seed column, was $pos")
        // +vStep is occupied, so the next probe must be -vStep (not back to the seed y).
        assertTrue(abs(pos.y - (base.y - vStep)) < 1e-3f, "expected symmetric -vStep probe, was $pos")
    }

    @Test
    fun `insertOperatorAutoSplice terminates in a dense twelve node column`() {
        val base = Vec2(hGap, 0f)
        val blockers = (-6..5).map { Vec2(base.x, base.y + it * vStep) }
        val graph = spliceGraph(blockers)
        val result =
            NodeGraphTopologyHelper.insertOperatorAutoSplice(
                graph,
                "kinetix.blur",
                null,
                "dense",
                anchorNodeId = "anchor",
                densityPx = density,
            )
        val pos = result.nodes.getValue("dense").canvasPosition
        assertFalse(
            graph.nodes.values.any { collides(pos, it.canvasPosition) },
            "dense insert still collides at $pos",
        )
        assertTrue(abs(pos.y - base.y) <= 6f * vStep + 1e-3f, "dense insert wandered too far: $pos")
        assertIs<TopoSortResult.Success>(result.topoSort())
    }
}
