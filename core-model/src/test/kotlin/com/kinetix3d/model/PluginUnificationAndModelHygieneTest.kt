package com.kinetix3d.model

import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private const val ECHO_ID = "test.plugin.echo"
private const val ANNOTATED_ECHO_ID = "test.plugin.annotated"

private fun customSchema(
    id: String = ECHO_ID,
    displayName: String = "Echo Plug",
): KinetixOperatorSchema =
    KinetixOperatorSchema(
        id = id,
        displayName = displayName,
        category = OperatorCategory.FILTER,
        sockets =
            listOf(
                SocketSpec("clipSource", SocketDirection.INPUT, SocketDataType.IMAGE),
                SocketSpec("echoOut", SocketDirection.OUTPUT, SocketDataType.IMAGE),
            ),
        modes = listOf(ModeSpec("default", "Default", visibleParams = listOf("amount"))),
        params =
            listOf(
                ParamSpec.FloatParam("amount", "Amount", default = 0.5f, min = 0f, max = 1f, step = 0.05f),
                ParamSpec.IntParam("count", "Count", default = 3, min = 1, max = 5),
                ParamSpec.BoolParam("enabled", "Enabled", default = true),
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
        searchSynonyms = listOf("echo", "plugin"),
    )

@KinetixPlugin(id = ECHO_ID, version = 2)
class EchoPluginProvider : KinetixPluginProvider {
    override fun provideDescriptor(): PluginOperatorDescriptor =
        PluginOperatorDescriptor(customSchema(), builtIn = true, tags = setOf("echo"))
}

@KinetixPlugin(id = ANNOTATED_ECHO_ID, version = 1)
class AnnotatedEchoPluginProvider : KinetixPluginProvider {
    override fun provideDescriptor(): PluginOperatorDescriptor =
        PluginOperatorDescriptor(customSchema(ANNOTATED_ECHO_ID, "Annotated Echo"), builtIn = true)
}

class NotAnnotatedProvider : KinetixPluginProvider {
    override fun provideDescriptor(): PluginOperatorDescriptor =
        PluginOperatorDescriptor(customSchema("test.plugin.plain"))
}

@KinetixPlugin(id = "test.plugin.mismatch", version = 1)
class MismatchedPluginProvider : KinetixPluginProvider {
    override fun provideDescriptor(): PluginOperatorDescriptor = PluginOperatorDescriptor(customSchema(ECHO_ID))
}

@KinetixPlugin(id = "test.plugin.zero", version = 0)
class ZeroVersionPluginProvider : KinetixPluginProvider {
    override fun provideDescriptor(): PluginOperatorDescriptor =
        PluginOperatorDescriptor(customSchema("test.plugin.zero"))
}

private fun pluginGraph(): NodeGraph =
    NodeGraph(
        nodes =
            persistentMapOf(
                NodeSchemaIds.GROUP_INPUT to GraphNode(NodeSchemaIds.GROUP_INPUT, NodeSchemaIds.GROUP_INPUT),
                "echo1" to
                    GraphNode(
                        nodeId = "echo1",
                        schemaId = ECHO_ID,
                        inputs = persistentMapOf("clipSource" to NodeInput.FromNode(NodeSchemaIds.GROUP_INPUT)),
                        params = persistentMapOf("amount" to ParamChannel.constant(0.5f)),
                    ),
                NodeSchemaIds.GROUP_OUTPUT to
                    GraphNode(
                        nodeId = NodeSchemaIds.GROUP_OUTPUT,
                        schemaId = NodeSchemaIds.GROUP_OUTPUT,
                        inputs = persistentMapOf("clipSource" to NodeInput.FromNode("echo1", "echoOut")),
                    ),
            ),
    )

private fun stateWithParamNode(): ProjectState {
    val settings = CompSettings(width = 1920, height = 1080, fps = 30.0)
    val node =
        GraphNode(
            nodeId = "blur",
            schemaId = "kinetix.blur",
            params = persistentMapOf("radius" to ParamChannel.constant(0.02f)),
        )
    val clip =
        ClipNode(
            clipId = "clip-1",
            trackId = "V1",
            timelineInUs = 0L,
            timelineOutUs = 2_000_000L,
            nodeGraph = NodeGraph(nodes = persistentMapOf("blur" to node)),
        )
    val composition =
        CompositionGraph(
            compositionId = "main",
            name = "Main",
            settings = settings,
            clips = persistentMapOf(clip.clipId to clip),
            tracks = persistentListOf(TrackNode("V1", TrackType.VIDEO)),
        )
    return ProjectState(
        projectId = "demo",
        settings = settings,
        compositions = persistentMapOf("main" to composition),
        activeCompId = "main",
    )
}

class PluginUnificationAndModelHygieneTest {
    @Test
    fun `registry default is a shared singleton retaining registered plugins`() {
        val registry = KinetixPluginRegistry.default
        assertSame(registry, KinetixPluginRegistry.default)
        try {
            registry.registerProvider(EchoPluginProvider())
            assertSame(registry, KinetixPluginRegistry.default)
            assertNotNull(KinetixPluginRegistry.default.byId(ECHO_ID))
        } finally {
            assertTrue(registry.unregister(ECHO_ID))
        }
        assertNull(KinetixPluginRegistry.default.byId(ECHO_ID))
    }

    @Test
    fun `registerProvider marks plugin non-builtin and bumps revision`() {
        val registry = KinetixPluginRegistry.fromCatalog()
        val before = registry.revision
        registry.registerProvider(EchoPluginProvider())
        val descriptor = registry.requireDescriptor(ECHO_ID)
        assertFalse(descriptor.builtIn)
        assertEquals(setOf("echo"), descriptor.tags)
        assertTrue(registry.revision > before)
    }

    @Test
    fun `registerAnnotated instantiates and registers annotated provider`() {
        val registry = KinetixPluginRegistry.fromCatalog()
        registry.registerAnnotated(AnnotatedEchoPluginProvider::class.java)
        assertEquals("Annotated Echo", registry.requireById(ANNOTATED_ECHO_ID).displayName)
        assertFalse(registry.requireDescriptor(ANNOTATED_ECHO_ID).builtIn)
    }

    @Test
    fun `registerProvider rejects unannotated provider`() {
        val registry = KinetixPluginRegistry.fromCatalog()
        val error =
            assertFailsWith<IllegalArgumentException> {
                registry.registerProvider(NotAnnotatedProvider())
            }
        assertTrue(error.message.orEmpty().contains("@KinetixPlugin"))
    }

    @Test
    fun `registerProvider rejects annotation id mismatch`() {
        val registry = KinetixPluginRegistry.fromCatalog()
        assertFailsWith<IllegalArgumentException> {
            registry.registerProvider(MismatchedPluginProvider())
        }
        assertNull(registry.byId(ECHO_ID))
    }

    @Test
    fun `registerProvider rejects invalid version and duplicate ids`() {
        val registry = KinetixPluginRegistry.fromCatalog()
        assertFailsWith<IllegalArgumentException> {
            registry.registerProvider(ZeroVersionPluginProvider())
        }
        registry.registerProvider(EchoPluginProvider())
        assertFailsWith<IllegalArgumentException> {
            registry.registerProvider(EchoPluginProvider())
        }
    }

    @Test
    fun `unregister removes custom plugins but never builtins`() {
        val registry = KinetixPluginRegistry.fromCatalog()
        registry.registerProvider(EchoPluginProvider())
        val afterRegister = registry.revision
        assertTrue(registry.unregister(ECHO_ID))
        assertTrue(registry.revision > afterRegister)
        assertNull(registry.byId(ECHO_ID))
        val builtInRevision = registry.revision
        assertFalse(registry.unregister("kinetix.blur"))
        assertEquals(builtInRevision, registry.revision)
        registry.registerProvider(EchoPluginProvider())
        registry.registerProvider(AnnotatedEchoPluginProvider())
        registry.clearCustomPlugins()
        assertNull(registry.byId(ECHO_ID))
        assertNull(registry.byId(ANNOTATED_ECHO_ID))
        assertNotNull(registry.byId("kinetix.blur"))
    }

    @Test
    fun `defaultParamsFor populates every param type`() {
        val registry = KinetixPluginRegistry.fromCatalog()
        registry.registerProvider(EchoPluginProvider())
        val defaults = registry.defaultParamsFor(ECHO_ID)
        assertEquals(0.5f, defaults.getValue("amount").value)
        assertEquals(3f, defaults.getValue("count").value)
        assertEquals(1f, defaults.getValue("enabled").value)
        assertEquals(0.25f, defaults.getValue("offset").value)
        assertEquals(-0.5f, defaults.getValue("offset").valueY)
        assertEquals(1f, defaults.getValue("position").value)
        assertEquals(2f, defaults.getValue("position").valueY)
        assertEquals(3f, defaults.getValue("position.z").value)
        assertEquals(0.1f, defaults.getValue("tint.r").value)
        assertEquals(0.2f, defaults.getValue("tint.g").value)
        assertEquals(0.3f, defaults.getValue("tint.b").value)
        assertEquals(0.9f, defaults.getValue("tint.a").value)
        assertEquals(0.1f, defaults.getValue("tint").value)
        assertEquals(0f, defaults.getValue("rotation.x").value)
        assertEquals(0f, defaults.getValue("rotation.y").value)
        assertEquals(0f, defaults.getValue("rotation.z").value)
        assertTrue(registry.defaultParamsFor("kinetix.missing").isEmpty())
    }

    @Test
    fun `clampParam sanitizes non-finite and clamps ranges`() {
        val registry = KinetixPluginRegistry.fromCatalog()
        registry.registerProvider(EchoPluginProvider())
        assertEquals(0.5f, registry.clampParam(ECHO_ID, "amount", Float.NaN))
        assertEquals(0.5f, registry.clampParam(ECHO_ID, "amount", Float.POSITIVE_INFINITY))
        assertEquals(0.5f, registry.clampParam(ECHO_ID, "amount", Float.NEGATIVE_INFINITY))
        assertEquals(1f, registry.clampParam(ECHO_ID, "amount", 4f))
        assertEquals(0f, registry.clampParam(ECHO_ID, "amount", -4f))
        assertEquals(0.25f, registry.clampParam(ECHO_ID, "amount", 0.25f))
        assertEquals(5f, registry.clampParam(ECHO_ID, "count", 99f))
        assertEquals(1f, registry.clampParam(ECHO_ID, "count", -99f))
        assertEquals(3f, registry.clampParam(ECHO_ID, "count", 3f))
        assertEquals(7f, registry.clampParam("kinetix.missing", "nope", 7f))
    }

    @Test
    fun `FloatParam rejects invalid bounds defaults and steps`() {
        assertFailsWith<IllegalArgumentException> {
            ParamSpec.FloatParam("a", "A", default = 0.5f, min = 2f, max = 1f)
        }
        assertFailsWith<IllegalArgumentException> {
            ParamSpec.FloatParam("a", "A", default = 2f, min = 0f, max = 1f)
        }
        assertFailsWith<IllegalArgumentException> {
            ParamSpec.FloatParam("a", "A", default = Float.NaN)
        }
        assertFailsWith<IllegalArgumentException> {
            ParamSpec.FloatParam("a", "A", default = 0.5f, max = Float.POSITIVE_INFINITY)
        }
        assertFailsWith<IllegalArgumentException> {
            ParamSpec.FloatParam("a", "A", default = 0.5f, step = 0f)
        }
        assertFailsWith<IllegalArgumentException> {
            ParamSpec.FloatParam("a", "A", default = 0.5f, step = -1f)
        }
    }

    @Test
    fun `IntParam and vector color params reject invalid defaults`() {
        assertFailsWith<IllegalArgumentException> {
            ParamSpec.IntParam("a", "A", default = 0, min = 2, max = 1)
        }
        assertFailsWith<IllegalArgumentException> {
            ParamSpec.IntParam("a", "A", default = 5, min = 0, max = 1)
        }
        assertFailsWith<IllegalArgumentException> {
            ParamSpec.Vec2Param("v", "V", defaultX = Float.NaN)
        }
        assertFailsWith<IllegalArgumentException> {
            ParamSpec.Vec3Param("v", "V", defaultZ = Float.POSITIVE_INFINITY)
        }
        assertFailsWith<IllegalArgumentException> {
            ParamSpec.Color4fParam("c", "C", defaultA = Float.NEGATIVE_INFINITY)
        }
    }

    @Test
    fun `transient mutation manager ignores non-finite values`() {
        val manager = TransientMutationManager()
        val key = OverrideKey("clip/1", "opacity")
        manager.set(key, Float.NaN)
        manager.set(key, Float.POSITIVE_INFINITY)
        manager.set(key, Float.NEGATIVE_INFINITY)
        assertTrue(manager.snapshot().isEmpty)
        manager.set(key, 0.5f)
        assertEquals(0.5f, manager.valueOf(key))
        manager.setBatch(
            mapOf(
                OverrideKey("clip/1", "a") to Float.NaN,
                OverrideKey("clip/1", "b") to 2f,
                OverrideKey("clip/1", "c") to Float.NEGATIVE_INFINITY,
            ),
        )
        assertEquals(2, manager.snapshot().size)
        assertEquals(2f, manager.valueOf(OverrideKey("clip/1", "b")))
        manager.setBatch(mapOf(OverrideKey("clip/1", "d") to Float.NaN))
        assertEquals(2, manager.snapshot().size)
    }

    @Test
    fun `clearTarget removes only the matching target`() {
        val manager = TransientMutationManager()
        manager.set("clip/1", "x", 1f)
        manager.set("clip/1", "y", 2f)
        manager.set("clip/2", "x", 3f)
        manager.clearTarget("clip/1")
        assertNull(manager.valueOf(OverrideKey("clip/1", "x")))
        assertNull(manager.valueOf(OverrideKey("clip/1", "y")))
        assertEquals(3f, manager.valueOf(OverrideKey("clip/2", "x")))
        manager.clearTarget("missing")
        assertEquals(1, manager.snapshot().size)
    }

    @Test
    fun `topology helpers resolve registered plugin schemas`() {
        val registry = KinetixPluginRegistry.fromCatalog()
        registry.registerProvider(EchoPluginProvider())
        var graph = NodeGraph.passthrough()
        graph = NodeGraphTopologyHelper.insertOperatorAutoSplice(graph, ECHO_ID, null, "echo1", registry = registry)
        graph = NodeGraphTopologyHelper.insertOperatorAutoSplice(graph, "kinetix.blur", null, "b1", registry = registry)
        assertEquals(ECHO_ID, graph.nodes.getValue("echo1").schemaId)
        assertEquals(
            "echoOut",
            (graph.nodes.getValue("b1").inputs["clipSource"] as NodeInput.FromNode).outputSocket,
        )
        // Reordering b1 ahead of the plugin must rewire the output to the plugin's declared output socket.
        val reordered = NodeGraphTopologyHelper.reorderEffectInChain(graph, "b1", -1, registry = registry)
        assertEquals(
            "echoOut",
            (
                reordered.nodes
                    .getValue(
                        NodeSchemaIds.GROUP_OUTPUT,
                    ).inputs["clipSource"] as NodeInput.FromNode
            ).outputSocket,
        )

        // Splicing a parallel (not upstream) plugin node into the output wire preserves its upstream.
        val parallel =
            NodeGraph.passthrough().let { base ->
                val withBlur =
                    NodeGraphTopologyHelper.insertOperatorAutoSplice(
                        base,
                        "kinetix.blur",
                        null,
                        "b1",
                        registry = registry,
                    )
                withBlur.copy(
                    nodes =
                        withBlur.nodes.putting(
                            "echo1",
                            GraphNode(
                                nodeId = "echo1",
                                schemaId = ECHO_ID,
                                inputs = persistentMapOf("clipSource" to NodeInput.FromNode(NodeSchemaIds.GROUP_INPUT)),
                            ),
                        ),
                )
            }
        val spliced =
            NodeGraphTopologyHelper.spliceNodePreservingUpstream(
                parallel,
                NodeSchemaIds.GROUP_OUTPUT,
                "clipSource",
                "echo1",
                registry = registry,
            )
        assertFalse(NodeGraphTopologyHelper.hasAnyCycle(spliced))
        assertEquals(
            "echoOut",
            (
                spliced.nodes
                    .getValue(
                        NodeSchemaIds.GROUP_OUTPUT,
                    ).inputs["clipSource"] as NodeInput.FromNode
            ).outputSocket,
        )
        assertEquals("b1", (spliced.nodes.getValue("echo1").inputs["clipSource"] as NodeInput.FromNode).nodeId)
    }

    @Test
    fun `preset bundle round-trips plugin nodes only with a registry`() {
        val registry = KinetixPluginRegistry.fromCatalog()
        registry.registerProvider(EchoPluginProvider())
        val graph = pluginGraph()
        val bundle = PresetBundle(kind = PresetKind.NODE_GRAPH, name = "Plugin", graph = graph)
        val bytes = PresetBundleCodec.encode(bundle)
        val decoded = PresetBundleCodec.decode(bytes, registry)
        assertTrue(decoded.isSuccess, "err=${decoded.exceptionOrNull()?.message}")
        assertEquals(graph, decoded.getOrThrow().graph)
        val withoutRegistry = PresetBundleCodec.decode(bytes)
        assertTrue(withoutRegistry.isFailure)
        assertTrue(withoutRegistry.exceptionOrNull()?.message?.contains(ECHO_ID) == true)
    }

    @Test
    fun `share card breakdown prints plugin display name from registry`() {
        val registry = KinetixPluginRegistry.fromCatalog()
        registry.registerProvider(EchoPluginProvider())
        val withRegistry = NodeBreakdownFormatter.format(pluginGraph(), registry = registry)
        assertTrue(withRegistry.contains("Echo Plug"))
        val withoutRegistry = NodeBreakdownFormatter.format(pluginGraph())
        assertTrue(withoutRegistry.contains(ECHO_ID))
        assertFalse(withoutRegistry.contains("Echo Plug"))
    }

    @Test
    fun `upsertParamKeyframe rejects non-finite values and negative times`() {
        val state = stateWithParamNode()
        assertSame(state, ProjectEditor.upsertParamKeyframe(state, "clip-1", "blur", "radius", Keyframe(0L, Float.NaN)))
        assertSame(
            state,
            ProjectEditor.upsertParamKeyframe(state, "clip-1", "blur", "radius", Keyframe(0L, Float.POSITIVE_INFINITY)),
        )
        assertSame(state, ProjectEditor.upsertParamKeyframe(state, "clip-1", "blur", "radius", Keyframe(-1L, 0.5f)))
        val updated = ProjectEditor.upsertParamKeyframe(state, "clip-1", "blur", "radius", Keyframe(100L, 0.5f))
        val curve =
            updated
                .activeComposition()
                .clips
                .getValue("clip-1")
                .nodeGraph
                .nodes
                .getValue("blur")
                .params
                .getValue("radius")
                .curve
        assertEquals(listOf(Keyframe(100L, 0.5f)), curve?.keyframes)
    }

    @Test
    fun `updateClipTransform rejects invalid transforms and accepts valid ones`() {
        val state = stateWithParamNode()
        assertSame(state, ProjectEditor.updateClipTransform(state, "clip-1") { it.copy(opacity = Float.NaN) })
        assertSame(
            state,
            ProjectEditor.updateClipTransform(state, "clip-1") {
                it.copy(position = Vec3(Float.POSITIVE_INFINITY, 0f, 0f))
            },
        )
        assertSame(
            state,
            ProjectEditor.updateClipTransform(state, "clip-1") { it.copy(skewDegrees = Vec2(y = Float.NaN)) },
        )
        val updated =
            ProjectEditor.updateClipTransform(state, "clip-1") {
                it.copy(opacity = 0.25f, position = Vec3(1f, 2f, 3f))
            }
        val transform =
            updated
                .activeComposition()
                .clips
                .getValue("clip-1")
                .transform
        assertEquals(0.25f, transform.opacity)
        assertEquals(Vec3(1f, 2f, 3f), transform.position)
    }
}
