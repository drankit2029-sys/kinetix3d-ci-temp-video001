package com.kinetix3d.ui

import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.KinetixOperatorCatalog
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.ParamSpec
import com.kinetix3d.model.ProceduralPointSystem
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.UnitType
import com.kinetix3d.model.Vec2
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** TASK-059 WS-2: inspector, 3D/particles binding and node-studio math hardening. */
class Task059ProceduralBindingHardeningTest {
    // ---------------- OperatorInspectorModel ----------------

    @Test
    fun `formatParamValue normalizes negative zero across units and int`() {
        val units =
            listOf(
                null,
                UnitType.COMP_HEIGHT_NORM,
                UnitType.DEGREES,
                UnitType.SECONDS,
                UnitType.HERTZ,
                UnitType.STOPS,
            )
        for (unit in units) {
            val text = OperatorInspectorModel.formatParamValue(-0.0f, unit)
            assertFalse(text.startsWith("-"), "unit=$unit rendered a negative zero: $text")
        }
        assertEquals("0", OperatorInspectorModel.formatParamValue(-0.0f, null, isInt = true))
        assertEquals("0.00s", OperatorInspectorModel.formatParamValue(-0.0049f, UnitType.SECONDS))
        assertEquals("0.0°", OperatorInspectorModel.formatParamValue(-0.049f, UnitType.DEGREES))
        assertEquals("+0.00EV", OperatorInspectorModel.formatParamValue(-0.0049f, UnitType.STOPS))
    }

    @Test
    fun `formatParamValue comp height norm keeps small negative percentages`() {
        assertEquals("-2.0%", OperatorInspectorModel.formatParamValue(-0.02f, UnitType.COMP_HEIGHT_NORM))
        assertEquals("0.0%", OperatorInspectorModel.formatParamValue(-0.0004f, UnitType.COMP_HEIGHT_NORM))
        assertEquals("0.0%", OperatorInspectorModel.formatParamValue(-0.0f, UnitType.COMP_HEIGHT_NORM))
        assertEquals("12.5%", OperatorInspectorModel.formatParamValue(0.125f, UnitType.COMP_HEIGHT_NORM))
    }

    @Test
    fun `formatParamValue clamps huge finite floats for int display`() {
        assertEquals(
            "${Int.MAX_VALUE}",
            OperatorInspectorModel.formatParamValue(Float.MAX_VALUE, null, isInt = true),
        )
        assertEquals(
            "${Int.MIN_VALUE}",
            OperatorInspectorModel.formatParamValue(-Float.MAX_VALUE, null, isInt = true),
        )
        assertEquals("0", OperatorInspectorModel.formatParamValue(Float.NaN, null, isInt = true))
    }

    @Test
    fun `discreteValueLabelsFor maps the four v15 distribution modes`() {
        assertEquals(
            listOf("Poisson Disk", "Grid", "Path Samples", "Mesh Surface"),
            OperatorInspectorModel.discreteValueLabelsFor(ProceduralPointSystem.V15_DISTRIBUTE_POINTS_ID, "mode"),
        )
        assertNull(
            OperatorInspectorModel.discreteValueLabelsFor(ProceduralPointSystem.V15_DISTRIBUTE_POINTS_ID, "seed"),
        )
    }

    @Test
    fun `controlSpecFor handles the full int span without overflow`() {
        val schema = KinetixOperatorCatalog.byId("kinetix.blur")!!
        val fullSpan = ParamSpec.IntParam("span", "Span", default = 0, min = Int.MIN_VALUE, max = Int.MAX_VALUE)
        val control = OperatorInspectorModel.controlSpecFor(schema, fullSpan)
        assertTrue(control is InspectorControlSpec.IntSliderControl, "expected an int slider, got $control")
        val slider = control as InspectorControlSpec.IntSliderControl
        assertEquals(Int.MIN_VALUE, slider.min)
        assertEquals(Int.MAX_VALUE, slider.max)
    }

    @Test
    fun `minValue and maxValue stay finite for extreme vector defaults`() {
        val vec2 =
            ParamSpec.Vec2Param(
                "v2",
                "V2",
                defaultX = Float.MAX_VALUE,
                defaultY = -Float.MAX_VALUE,
            )
        val min2 = OperatorInspectorModel.minValue(vec2)
        val max2 = OperatorInspectorModel.maxValue(vec2)
        assertTrue(min2.isFinite() && max2.isFinite(), "vec2 bounds must be finite: $min2..$max2")
        assertTrue(max2 > min2, "vec2 bounds must not collapse: $min2..$max2")
        val vec3 =
            ParamSpec.Vec3Param(
                "v3",
                "V3",
                defaultX = Float.MAX_VALUE,
                defaultY = Float.MAX_VALUE,
                defaultZ = -Float.MAX_VALUE,
            )
        val min3 = OperatorInspectorModel.minValue(vec3)
        val max3 = OperatorInspectorModel.maxValue(vec3)
        assertTrue(min3.isFinite() && max3.isFinite(), "vec3 bounds must be finite: $min3..$max3")
        assertTrue(max3 > min3, "vec3 bounds must not collapse: $min3..$max3")
    }

    @Test
    fun `channelValue ignores poisoned param channels`() {
        val spec = ParamSpec.FloatParam("gain", "Gain", default = 0.5f)
        assertEquals(0.5f, OperatorInspectorModel.channelValue(nodeWithParam("gain", Float.NaN), spec))
        assertEquals(0.5f, OperatorInspectorModel.channelValue(nodeWithParam("gain", Float.POSITIVE_INFINITY), spec))
        assertEquals(0.25f, OperatorInspectorModel.channelValue(nodeWithParam("gain", 0.25f), spec))
    }

    @Test
    fun `colorChannels and colorOverrideValues sanitize non-finite rgba`() {
        val channels =
            OperatorInspectorModel.colorChannels(
                "tint",
                Float.NaN,
                Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY,
                Float.NaN,
            )
        assertEquals(0f, channels.getValue("tint.r").value)
        assertEquals(0f, channels.getValue("tint.g").value)
        assertEquals(0f, channels.getValue("tint.b").value)
        assertEquals(1f, channels.getValue("tint.a").value)
        val overrides =
            OperatorInspectorModel.colorOverrideValues(
                "n1",
                "tint",
                Float.NaN,
                Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY,
                Float.NaN,
            )
        assertEquals(0f, overrides.getValue(OverrideKey("n1", "tint.r")))
        assertEquals(0f, overrides.getValue(OverrideKey("n1", "tint.g")))
        assertEquals(0f, overrides.getValue(OverrideKey("n1", "tint.b")))
        assertEquals(1f, overrides.getValue(OverrideKey("n1", "tint.a")))
        assertEquals(
            0.5f,
            OperatorInspectorModel.colorChannels("tint", 0.5f, 0.5f, 0.5f, 0.5f).getValue("tint.a").value,
        )
    }

    // ---------------- Stage3DAndParticlesGraphBinding ----------------

    @Test
    fun `readStage3DState enforces near floor and far ordering on degenerate params`() {
        val degenerate =
            stageGraph(
                mapOf(
                    "nearPlane" to ParamChannel.constant(Float.MAX_VALUE),
                    "farPlane" to ParamChannel.constant(-Float.MAX_VALUE),
                ),
            )
        val state = Stage3DAndParticlesGraphBinding.readStage3DState(degenerate)
        assertTrue(state.nearPlane >= 0.01f, "near must be >= 0.01: ${state.nearPlane}")
        assertTrue(
            state.farPlane >= state.nearPlane + 0.1f,
            "far must be ordered after near: ${state.farPlane} vs ${state.nearPlane}",
        )
        val negative =
            stageGraph(
                mapOf(
                    "nearPlane" to ParamChannel.constant(-5f),
                    "farPlane" to ParamChannel.constant(0f),
                ),
            )
        val negativeState = Stage3DAndParticlesGraphBinding.readStage3DState(negative)
        assertEquals(0.01f, negativeState.nearPlane)
        assertTrue(negativeState.farPlane >= negativeState.nearPlane + 0.1f)
    }

    @Test
    fun `buildStage3DOverrides sanitizes inverted and negative clip planes`() {
        val inverted =
            Stage3DAndParticlesGraphBinding.buildStage3DOverrides(
                "stage",
                Stage3DInspectorState(nearPlane = 10f, farPlane = 1f),
                isTier3 = false,
            )
        val near = inverted.getValue(OverrideKey("stage", "nearPlane"))
        val far = inverted.getValue(OverrideKey("stage", "farPlane"))
        assertTrue(near >= 0.01f, "near must be >= 0.01: $near")
        assertTrue(far >= near + 0.1f, "far must be ordered after near: $far vs $near")
        val extreme =
            Stage3DAndParticlesGraphBinding.buildStage3DOverrides(
                "stage",
                Stage3DInspectorState(nearPlane = Float.MAX_VALUE, farPlane = Float.MAX_VALUE),
                isTier3 = false,
            )
        val extremeNear = extreme.getValue(OverrideKey("stage", "nearPlane"))
        val extremeFar = extreme.getValue(OverrideKey("stage", "farPlane"))
        assertTrue(extremeNear.isFinite() && extremeFar.isFinite(), "extreme planes must stay finite")
        assertTrue(extremeFar > extremeNear, "far must not collapse onto near: $extremeFar vs $extremeNear")
        val defaults =
            Stage3DAndParticlesGraphBinding.buildStage3DOverrides(
                "stage",
                Stage3DInspectorState(),
                isTier3 = false,
            )
        assertEquals(0.1f, defaults.getValue(OverrideKey("stage", "nearPlane")))
        assertEquals(100f, defaults.getValue(OverrideKey("stage", "farPlane")))
    }

    @Test
    fun `upsertStage3DNode persists ordered clip planes without altering defaults`() {
        val updated =
            Stage3DAndParticlesGraphBinding.upsertStage3DNode(
                NodeGraph.passthrough(),
                Stage3DInspectorState(),
                isTier3 = false,
            )
        val node = updated.nodes.getValue(DEFAULT_STAGE3D_NODE_ID)
        assertEquals(0.1f, node.params.getValue("nearPlane").value)
        assertEquals(100f, node.params.getValue("farPlane").value)
        assertEquals(Stage3DInspectorState(), Stage3DAndParticlesGraphBinding.readStage3DState(updated))
        val degenerate =
            Stage3DAndParticlesGraphBinding.upsertStage3DNode(
                NodeGraph.passthrough(),
                Stage3DInspectorState(nearPlane = -3f, farPlane = 0f),
                isTier3 = false,
            )
        val restored = Stage3DAndParticlesGraphBinding.readStage3DState(degenerate)
        assertTrue(restored.nearPlane >= 0.01f)
        assertTrue(restored.farPlane >= restored.nearPlane + 0.1f)
    }

    @Test
    fun `resolveV15ProceduralSchema resolves all three v15 schemas`() {
        listOf(
            ProceduralPointSystem.V15_DISTRIBUTE_POINTS_ID,
            ProceduralPointSystem.V15_INSTANCE_ON_POINTS_ID,
            ProceduralPointSystem.V15_SIMULATION_ZONE_ID,
        ).forEach { id ->
            assertEquals(id, Stage3DAndParticlesGraphBinding.resolveV15ProceduralSchema(id)?.id)
        }
        assertNull(Stage3DAndParticlesGraphBinding.resolveV15ProceduralSchema("kinetix.v15.unknown"))
    }

    @Test
    fun `resolveV15ProceduralSchema leaves the core catalog untouched`() {
        assertEquals(14, KinetixOperatorCatalog.coreV100.size)
        assertNull(KinetixOperatorCatalog.byId(ProceduralPointSystem.V15_DISTRIBUTE_POINTS_ID))
        Stage3DAndParticlesGraphBinding.resolveV15ProceduralSchema(ProceduralPointSystem.V15_DISTRIBUTE_POINTS_ID)
        assertEquals(14, KinetixOperatorCatalog.coreV100.size)
        assertNull(KinetixOperatorCatalog.byId(ProceduralPointSystem.V15_DISTRIBUTE_POINTS_ID))
    }

    @Test
    fun `upsertDistributePointsNode clamps tier3 maxPoints and sanitizes minDistance`() {
        val base = NodeGraph.passthrough()
        val updated =
            Stage3DAndParticlesGraphBinding.upsertDistributePointsNode(
                graph = base,
                modeIndex = 9,
                minDistance = Float.NaN,
                maxPoints = 999_999,
                seed = 123,
                isTier3 = true,
            )
        val node = updated.nodes.getValue(DEFAULT_DISTRIBUTE_POINTS_NODE_ID)
        assertEquals(ProceduralPointSystem.V15_DISTRIBUTE_POINTS_ID, node.schemaId)
        assertEquals(3f, node.params.getValue("mode").value)
        assertEquals(0.25f, node.params.getValue("minDistance").value)
        assertEquals(2_000f, node.params.getValue("maxPoints").value)
        assertEquals(123f, node.params.getValue("seed").value)
        assertEquals(
            NodeInput.FromNode(NodeSchemaIds.GROUP_INPUT),
            updated.nodes
                .getValue(NodeSchemaIds.GROUP_OUTPUT)
                .inputs
                .getValue("clipSource"),
            "distribute-points must never rewire clipSource",
        )
        val second =
            Stage3DAndParticlesGraphBinding.upsertDistributePointsNode(updated, 1, 0.5f, 500, 7, isTier3 = false)
        assertEquals(1, second.nodes.values.count { it.schemaId == ProceduralPointSystem.V15_DISTRIBUTE_POINTS_ID })
        assertEquals(
            500f,
            second.nodes
                .getValue(DEFAULT_DISTRIBUTE_POINTS_NODE_ID)
                .params
                .getValue("maxPoints")
                .value,
        )
    }

    // ---------------- NodeStudioMath ----------------

    @Test
    fun `viewport transforms survive non-finite inputs`() {
        val bad = listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        for (value in bad) {
            val point = Vec2(value, value)
            val world = NodeStudioMath.screenToWorld(point, value, value, value)
            assertTrue(world.x.isFinite() && world.y.isFinite(), "screenToWorld($value) -> $world")
            val screen = NodeStudioMath.worldToScreen(point, value, value, value)
            assertTrue(screen.x.isFinite() && screen.y.isFinite(), "worldToScreen($value) -> $screen")
            val pan = NodeStudioMath.panOffsetForZoomAround(value, value, value, point, value)
            assertTrue(pan.x.isFinite() && pan.y.isFinite(), "panOffsetForZoomAround($value) -> $pan")
        }
        val overflow =
            NodeStudioMath.worldToScreen(
                Vec2(Float.MAX_VALUE, -Float.MAX_VALUE),
                Float.MAX_VALUE,
                -Float.MAX_VALUE,
                2.5f,
            )
        assertTrue(overflow.x.isFinite() && overflow.y.isFinite(), "overflow must fall back to zero: $overflow")
    }

    @Test
    fun `evalCubicBezier returns finite points for non-finite control points`() {
        val bad = Vec2(Float.NaN, Float.POSITIVE_INFINITY)
        for (t in listOf(0f, 0.25f, 0.5f, 1f)) {
            val result = NodeStudioMath.evalCubicBezier(bad, bad, bad, bad, t)
            assertTrue(result.x.isFinite() && result.y.isFinite(), "t=$t -> $result")
        }
        val extreme = Vec2(Float.MAX_VALUE, -Float.MAX_VALUE)
        val result = NodeStudioMath.evalCubicBezier(extreme, extreme, extreme, extreme, 0.5f)
        assertTrue(result.x.isFinite() && result.y.isFinite(), "extreme controls -> $result")
    }

    @Test
    fun `minDistanceToWire returns POSITIVE_INFINITY for non-finite query points`() {
        val wire = WireGeometry.between("w", Vec2(0f, 0f), Vec2(100f, 0f))
        listOf(
            Vec2(Float.NaN, 0f),
            Vec2(0f, Float.POSITIVE_INFINITY),
            Vec2(Float.NEGATIVE_INFINITY, Float.NaN),
        ).forEach { point ->
            assertEquals(Float.POSITIVE_INFINITY, NodeStudioMath.minDistanceToWire(point, wire))
        }
        assertTrue(NodeStudioMath.minDistanceToWire(Vec2(50f, 10f), wire).isFinite())
    }

    @Test
    fun `findSpliceWire returns null for non-finite drag centers`() {
        val wire = WireGeometry.between("w", Vec2(0f, 0f), Vec2(100f, 0f))
        assertNull(NodeStudioMath.findSpliceWire(Vec2(Float.NaN, 0f), listOf(wire), 32f))
        assertNull(NodeStudioMath.findSpliceWire(Vec2(0f, Float.POSITIVE_INFINITY), listOf(wire), 32f))
        assertEquals("w", NodeStudioMath.findSpliceWire(Vec2(50f, 0f), listOf(wire), 32f)?.id)
    }

    @Test
    fun `isSocketHit rejects non-finite touch or socket coordinates`() {
        assertFalse(NodeStudioMath.isSocketHit(Vec2(Float.NaN, 0f), Vec2(0f, 0f), 1f))
        assertFalse(NodeStudioMath.isSocketHit(Vec2(0f, 0f), Vec2(0f, Float.POSITIVE_INFINITY), 1f))
        assertFalse(NodeStudioMath.isSocketHit(Vec2(0f, Float.NEGATIVE_INFINITY), Vec2(Float.NaN, 0f), 1f))
        assertTrue(NodeStudioMath.isSocketHit(Vec2(0f, 0f), Vec2(0f, 0f), 1f))
    }

    @Test
    fun `computeHeaderControlHitRects stays finite and disjoint on degenerate inputs`() {
        val anchor = Vec2(12f, 34f)
        val zeroWidth =
            NodeStudioMath.computeHeaderControlHitRects(
                nodeTopLeftScreen = anchor,
                nodeWidthWorld = 0f,
                zoom = 1f,
                densityPx = 2f,
                controlDrawDp = 24f,
                minTouchPx = 88f,
            )
        assertEquals(anchor.x, zeroWidth.bypassLeft)
        assertEquals(anchor.x, zeroWidth.bypassRight)
        assertEquals(anchor.x, zeroWidth.deleteLeft)
        assertEquals(anchor.x, zeroWidth.deleteRight)
        assertEquals(anchor.y, zeroWidth.bypassTop)
        assertEquals(anchor.y, zeroWidth.bypassBottom)
        assertEquals(anchor.y, zeroWidth.deleteTop)
        assertEquals(anchor.y, zeroWidth.deleteBottom)
        val nonFinite =
            NodeStudioMath.computeHeaderControlHitRects(
                nodeTopLeftScreen = Vec2(Float.NaN, Float.POSITIVE_INFINITY),
                nodeWidthWorld = Float.NaN,
                zoom = Float.NaN,
                densityPx = Float.NaN,
                controlDrawDp = Float.NaN,
                minTouchPx = Float.NaN,
            )
        assertEquals(0f, nonFinite.bypassLeft)
        assertEquals(0f, nonFinite.bypassTop)
        assertEquals(0f, nonFinite.deleteRight)
        assertEquals(0f, nonFinite.deleteBottom)
        val zeroDensity =
            NodeStudioMath.computeHeaderControlHitRects(anchor, 220f, 1f, 0f, 24f, Float.NaN)
        assertTrue(zeroDensity.bypassLeft.isFinite() && zeroDensity.bypassTop.isFinite())
        assertTrue(zeroDensity.bypassRight <= zeroDensity.deleteLeft, "rects must stay disjoint: $zeroDensity")
        val normal =
            NodeStudioMath.computeHeaderControlHitRects(anchor, 220f, 1f, 2f, 24f, 88f)
        assertTrue(normal.bypassRight <= normal.deleteLeft, "rects must stay disjoint: $normal")
        assertTrue(normal.bypassLeft < normal.bypassRight)
        assertTrue(normal.deleteLeft < normal.deleteRight)
        assertTrue(normal.bypassTop < normal.bypassBottom)
        val extreme =
            NodeStudioMath.computeHeaderControlHitRects(anchor, Float.MAX_VALUE, 2.5f, 2f, 24f, 88f)
        assertTrue(
            extreme.bypassLeft.isFinite() && extreme.deleteRight.isFinite(),
            "extreme width must fall back to finite rects: $extreme",
        )
    }

    @Test
    fun `wire geometry segment math and viewport panning handle overflow`() {
        val guarded =
            WireGeometry.between(
                "w",
                Vec2(Float.NaN, Float.POSITIVE_INFINITY),
                Vec2(Float.NEGATIVE_INFINITY, 10f),
                Float.NaN,
            )
        listOf(guarded.p0, guarded.p1, guarded.p2, guarded.p3).forEach {
            assertTrue(it.x.isFinite() && it.y.isFinite(), "control point must be finite: $it")
        }
        val huge =
            WireGeometry(
                id = "huge",
                p0 = Vec2(-Float.MAX_VALUE, 0f),
                p1 = Vec2(-Float.MAX_VALUE, 0f),
                p2 = Vec2(Float.MAX_VALUE, 0f),
                p3 = Vec2(Float.MAX_VALUE, 0f),
            )
        val distance = NodeStudioMath.minDistanceToWire(Vec2(0f, 10f), huge)
        assertTrue(distance.isFinite(), "extreme segment span must not overflow to NaN/Infinity: $distance")
        assertTrue(distance >= 0f)
        val viewport = NodeViewport(panOffsetXPx = 5f, panOffsetYPx = 7f)
        assertEquals(viewport, viewport.pannedBy(Vec2(Float.NaN, Float.POSITIVE_INFINITY)))
        val overflow =
            NodeViewport(panOffsetXPx = Float.MAX_VALUE, panOffsetYPx = -Float.MAX_VALUE)
                .pannedBy(Vec2(Float.MAX_VALUE, -Float.MAX_VALUE))
        assertTrue(overflow.panOffsetXPx.isFinite() && overflow.panOffsetYPx.isFinite(), "pan overflow: $overflow")
        assertEquals(Float.MAX_VALUE, overflow.panOffsetXPx)
        assertEquals(-Float.MAX_VALUE, overflow.panOffsetYPx)
    }

    // ---------------- helpers ----------------

    private fun nodeWithParam(
        key: String,
        value: Float,
    ): GraphNode =
        GraphNode(
            nodeId = "n",
            schemaId = "kinetix.blur",
            params = persistentMapOf(key to ParamChannel.constant(value)),
        )

    private fun stageGraph(params: Map<String, ParamChannel>): NodeGraph =
        NodeGraph(
            nodes =
                persistentMapOf(
                    NodeSchemaIds.GROUP_INPUT to
                        GraphNode(NodeSchemaIds.GROUP_INPUT, NodeSchemaIds.GROUP_INPUT),
                    "stage" to
                        GraphNode(
                            nodeId = "stage",
                            schemaId = Stage3DAndSimSchemas.STAGE3D_ID,
                            params = params.toPersistentMap(),
                        ),
                    NodeSchemaIds.GROUP_OUTPUT to
                        GraphNode(NodeSchemaIds.GROUP_OUTPUT, NodeSchemaIds.GROUP_OUTPUT),
                ),
        )
}
