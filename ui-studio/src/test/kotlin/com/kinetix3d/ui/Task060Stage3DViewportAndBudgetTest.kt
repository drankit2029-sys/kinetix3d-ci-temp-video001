package com.kinetix3d.ui

import androidx.compose.ui.geometry.Offset
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.ParamChannelSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** TASK-060 WS-2: particle budget alignment, viewport projection, state bounds and graph persistence. */
class Task060Stage3DViewportAndBudgetTest {
    // ---------------- helpers ----------------

    private fun assertAllFinite(values: FloatArray) {
        values.forEachIndexed { index, value ->
            assertTrue(value.isFinite(), "out[$index] = $value is not finite")
        }
    }

    private fun assertMatrixEquals(
        expected: FloatArray,
        actual: FloatArray,
    ) {
        assertEquals(expected.size, actual.size)
        expected.indices.forEach { index ->
            assertEquals(expected[index], actual[index], 1e-6f, "matrix index $index")
        }
    }

    private fun defaultViewProjection(aspect: Float = 16f / 9f): FloatArray =
        Stage3DViewportMath.buildViewProjectionMatrix(Stage3DCamera(), aspect)

    private fun stageState(): Stage3DInspectorState =
        Stage3DInspectorState(
            fovDeg = 55f,
            nearPlane = 0.25f,
            farPlane = 250f,
            aperture = 4f,
            keyLight = 1.25f,
            fillLight = 0.5f,
            rimLight = 0.75f,
            autoIbl = true,
            wboitEnabled = true,
            iblIntensity = 1.25f,
        )

    private fun particlesState(): Particles3DPhysicsState =
        Particles3DPhysicsState(
            emitterRate = 200f,
            velocity = 3f,
            lifetimeSec = 3.5f,
            gravity = -9.8f,
            turbulence = 0.5f,
            groundCollider = true,
            sphereCollider = true,
        )

    private fun stageWithProbeParam(value: Float): NodeGraph {
        val base =
            Stage3DAndParticlesGraphBinding.upsertStage3DNode(
                NodeGraph.passthrough(),
                Stage3DInspectorState(),
                isTier3 = false,
            )
        val node = base.nodes.getValue(DEFAULT_STAGE3D_NODE_ID)
        return base.copy(
            nodes =
                base.nodes.putting(
                    DEFAULT_STAGE3D_NODE_ID,
                    node.copy(params = node.params.putting("iblProbeMode", ParamChannel.constant(value))),
                ),
        )
    }

    // ---------------- 1. budget alignment ----------------

    @Test
    fun tier1ExportCapMatchesParticleBudgetPolicy() {
        assertEquals(50_000, TIER1_PARTICLE_EXPORT_CAP)
        assertEquals(50_000, particleExportCap(isTier3 = false))
    }

    @Test
    fun tier3ExportCapStaysAtEightThousand() {
        assertEquals(8_000, TIER3_PARTICLE_EXPORT_CAP)
        assertEquals(8_000, particleExportCap(isTier3 = true))
    }

    @Test
    fun tier1PreviewCapStaysAtTwentyThousand() {
        assertEquals(20_000, TIER1_PARTICLE_PREVIEW_CAP)
        assertEquals(20_000, particlePreviewCap(isTier3 = false))
    }

    @Test
    fun tier3PreviewCapStaysAtTwoThousand() {
        assertEquals(2_000, TIER3_PARTICLE_PREVIEW_CAP)
        assertEquals(2_000, particlePreviewCap(isTier3 = true))
    }

    // ---------------- 2. Stage3DViewportMath ----------------

    @Test
    fun buildViewProjectionProducesSixteenFiniteValuesForDefaultCamera() {
        val vp = defaultViewProjection()
        assertEquals(16, vp.size)
        assertAllFinite(vp)
    }

    @Test
    fun buildViewProjectionHandlesExtremeCameraStates() {
        val extreme =
            Stage3DCamera(
                yawDeg = 1_080f,
                pitchDeg = -500f,
                dolly = Float.POSITIVE_INFINITY,
                fovDeg = Float.NaN,
                panOffset = Offset(1e30f, -1e30f),
            )
        assertAllFinite(
            Stage3DViewportMath.buildViewProjectionMatrix(
                extreme,
                aspectRatio = 1e30f,
                nearPlane = -5f,
                farPlane = Float.NaN,
            ),
        )
        assertAllFinite(
            Stage3DViewportMath.buildViewProjectionMatrix(
                Stage3DCamera(yawDeg = Float.NaN, pitchDeg = Float.NaN, dolly = Float.NaN),
                aspectRatio = Float.NaN,
            ),
        )
    }

    @Test
    fun buildViewProjectionGuardsNonPositiveAndNanAspect() {
        val unit = Stage3DViewportMath.buildViewProjectionMatrix(Stage3DCamera(), aspectRatio = 1f)
        assertMatrixEquals(
            unit,
            Stage3DViewportMath.buildViewProjectionMatrix(Stage3DCamera(), aspectRatio = Float.NaN),
        )
        assertMatrixEquals(unit, Stage3DViewportMath.buildViewProjectionMatrix(Stage3DCamera(), aspectRatio = -4f))
        assertMatrixEquals(unit, Stage3DViewportMath.buildViewProjectionMatrix(Stage3DCamera(), aspectRatio = 0f))
    }

    @Test
    fun buildViewProjectionOrdersInvertedNearFarPlanes() {
        val inverted =
            Stage3DViewportMath.buildViewProjectionMatrix(
                Stage3DCamera(),
                16f / 9f,
                nearPlane = 1_000f,
                farPlane = 1f,
            )
        assertAllFinite(inverted)
        assertMatrixEquals(
            inverted,
            Stage3DViewportMath.buildViewProjectionMatrix(
                Stage3DCamera(),
                16f / 9f,
                nearPlane = 1_000f,
                farPlane = 1_000.1f,
            ),
        )
    }

    @Test
    fun buildViewProjectionHandlesShortOutArray() {
        val short = FloatArray(5)
        val returned = Stage3DViewportMath.buildViewProjectionMatrix(Stage3DCamera(), 1f, out = short)
        assertTrue(returned === short, "must write into the caller array")
        assertEquals(1f, short[0])
        assertEquals(0f, short[1])
        val empty = FloatArray(0)
        assertTrue(Stage3DViewportMath.buildViewProjectionMatrix(Stage3DCamera(), 1f, out = empty) === empty)
    }

    @Test
    fun projectPointMapsOriginToViewportCenter() {
        val projected = Stage3DViewportMath.projectPointToViewport(0f, 0f, 0f, defaultViewProjection(), 1920f, 1080f)
        assertNotNull(projected)
        assertEquals(960f, projected.x, 0.01f)
        assertEquals(540f, projected.y, 0.01f)
    }

    @Test
    fun projectPointFlipsScreenY() {
        val center = Stage3DViewportMath.projectPointToViewport(0f, 0f, 0f, defaultViewProjection(), 1920f, 1080f)
        val above = Stage3DViewportMath.projectPointToViewport(0f, 1f, 0f, defaultViewProjection(), 1920f, 1080f)
        assertNotNull(center)
        assertNotNull(above)
        assertTrue(above.y < center.y, "world +Y must map to a smaller screen Y: $above vs $center")
        assertEquals(center.x, above.x, 0.01f)
    }

    @Test
    fun projectPointRejectsPointsBehindCamera() {
        val behind =
            Stage3DViewportMath.projectPointToViewport(
                0f,
                0f,
                Stage3DViewportMath.CAMERA_ORBIT_DISTANCE + 1f,
                defaultViewProjection(),
                1920f,
                1080f,
            )
        assertNull(behind)
    }

    @Test
    fun projectPointRejectsNonFiniteWorldCoordinates() {
        val vp = defaultViewProjection()
        assertNull(Stage3DViewportMath.projectPointToViewport(Float.NaN, 0f, 0f, vp, 100f, 100f))
        assertNull(Stage3DViewportMath.projectPointToViewport(0f, Float.POSITIVE_INFINITY, 0f, vp, 100f, 100f))
        assertNull(Stage3DViewportMath.projectPointToViewport(0f, 0f, Float.NEGATIVE_INFINITY, vp, 100f, 100f))
    }

    @Test
    fun projectPointRejectsInvalidViewportAndShortMatrix() {
        val vp = defaultViewProjection()
        assertNull(Stage3DViewportMath.projectPointToViewport(0f, 0f, 0f, vp, 0f, 100f))
        assertNull(Stage3DViewportMath.projectPointToViewport(0f, 0f, 0f, vp, 100f, -1f))
        assertNull(Stage3DViewportMath.projectPointToViewport(0f, 0f, 0f, vp, Float.NaN, 100f))
        assertNull(Stage3DViewportMath.projectPointToViewport(0f, 0f, 0f, FloatArray(15), 100f, 100f))
    }

    // ---------------- 3. state & DOF/IBL sanity ----------------

    @Test
    fun stage3DInspectorStateDefaultsPreserveBackwardCompatibility() {
        val defaults = Stage3DInspectorState()
        assertEquals(45f, defaults.fovDeg)
        assertEquals(0.1f, defaults.nearPlane)
        assertEquals(100f, defaults.farPlane)
        assertEquals(2.8f, defaults.aperture)
        assertEquals(1f, defaults.keyLight)
        assertEquals(0.45f, defaults.fillLight)
        assertEquals(0.7f, defaults.rimLight)
        assertTrue(defaults.autoIbl)
        assertTrue(defaults.wboitEnabled)
        assertEquals(1f, defaults.iblIntensity)
        assertEquals(IBL_PROBE_SCALAR, defaults.iblProbeMode)
        assertEquals(5f, defaults.focusDistance)
    }

    @Test
    fun particles3DPhysicsStateDefaultsBokehAndCullFlags() {
        val defaults = Particles3DPhysicsState()
        assertTrue(defaults.frustumCullEnabled)
        assertTrue(defaults.depthSortEnabled)
        assertTrue(!defaults.bokehDofEnabled)
        assertEquals(5f, defaults.bokehFocusDistance)
        assertEquals(2.8f, defaults.bokehFStop)
        val copy = defaults.copy(bokehDofEnabled = true, bokehFStop = 4f)
        assertEquals(4f, copy.bokehFStop)
        assertEquals(120f, copy.emitterRate)
    }

    @Test
    fun estimatedLiveParticlesIsNonFiniteSafe() {
        assertEquals(0, estimatedLiveParticles(Particles3DPhysicsState(emitterRate = Float.NaN)))
        assertEquals(0, estimatedLiveParticles(Particles3DPhysicsState(lifetimeSec = Float.POSITIVE_INFINITY)))
        assertEquals(
            0,
            estimatedLiveParticles(Particles3DPhysicsState(emitterRate = Float.MAX_VALUE, lifetimeSec = 2f)),
        )
        assertEquals(0, estimatedLiveParticles(Particles3DPhysicsState(emitterRate = -120f)))
        assertEquals(300, estimatedLiveParticles(Particles3DPhysicsState(emitterRate = 120f, lifetimeSec = 2.5f)))
    }

    @Test
    fun stage3DFocusDistanceClampsThroughGraphRoundTrip() {
        val high =
            Stage3DAndParticlesGraphBinding.upsertStage3DNode(
                NodeGraph.passthrough(),
                Stage3DInspectorState(focusDistance = 500f),
                isTier3 = false,
            )
        assertEquals(100f, Stage3DAndParticlesGraphBinding.readStage3DState(high).focusDistance)
        val low =
            Stage3DAndParticlesGraphBinding.upsertStage3DNode(
                NodeGraph.passthrough(),
                Stage3DInspectorState(focusDistance = -3f),
                isTier3 = false,
            )
        assertEquals(0.2f, Stage3DAndParticlesGraphBinding.readStage3DState(low).focusDistance)
    }

    @Test
    fun particles3DBokehFieldsClampThroughGraphRoundTrip() {
        val high =
            Stage3DAndParticlesGraphBinding.readParticles3DState(
                Stage3DAndParticlesGraphBinding.upsertParticles3DNode(
                    NodeGraph.passthrough(),
                    Particles3DPhysicsState(bokehFocusDistance = 1_000f, bokehFStop = 100f),
                    isTier3 = false,
                ),
            )
        assertEquals(100f, high.bokehFocusDistance)
        assertEquals(16f, high.bokehFStop)
        val low =
            Stage3DAndParticlesGraphBinding.readParticles3DState(
                Stage3DAndParticlesGraphBinding.upsertParticles3DNode(
                    NodeGraph.passthrough(),
                    Particles3DPhysicsState(bokehFocusDistance = 0f, bokehFStop = 0f),
                    isTier3 = false,
                ),
            )
        assertEquals(0.2f, low.bokehFocusDistance)
        assertEquals(1.4f, low.bokehFStop)
    }

    @Test
    fun particleCapsAreMonotonicAcrossTiers() {
        assertTrue(particlePreviewCap(isTier3 = true) <= particlePreviewCap(isTier3 = false))
        assertTrue(particleExportCap(isTier3 = true) <= particleExportCap(isTier3 = false))
        assertEquals(50_000, particleExportCap(isTier3 = false))
    }

    @Test
    fun iblProbeModeEncodesAsFiniteFloat() {
        val sh =
            Stage3DAndParticlesGraphBinding.upsertStage3DNode(
                NodeGraph.passthrough(),
                Stage3DInspectorState(iblProbeMode = IBL_PROBE_SH_L2),
                isTier3 = false,
            )
        assertEquals(
            1f,
            sh.nodes
                .getValue(DEFAULT_STAGE3D_NODE_ID)
                .params
                .getValue("iblProbeMode")
                .value,
        )
        assertEquals(IBL_PROBE_SH_L2, Stage3DAndParticlesGraphBinding.readStage3DState(sh).iblProbeMode)
        val scalar =
            Stage3DAndParticlesGraphBinding.upsertStage3DNode(
                NodeGraph.passthrough(),
                Stage3DInspectorState(iblProbeMode = "UNKNOWN"),
                isTier3 = false,
            )
        assertEquals(
            0f,
            scalar.nodes
                .getValue(DEFAULT_STAGE3D_NODE_ID)
                .params
                .getValue("iblProbeMode")
                .value,
        )
        assertEquals(IBL_PROBE_SCALAR, Stage3DAndParticlesGraphBinding.readStage3DState(scalar).iblProbeMode)
        assertEquals(
            IBL_PROBE_SCALAR,
            Stage3DAndParticlesGraphBinding.readStage3DState(stageWithProbeParam(0.49f)).iblProbeMode,
        )
        assertEquals(
            IBL_PROBE_SH_L2,
            Stage3DAndParticlesGraphBinding.readStage3DState(stageWithProbeParam(0.5f)).iblProbeMode,
        )
        assertEquals(
            IBL_PROBE_SCALAR,
            Stage3DAndParticlesGraphBinding.readStage3DState(stageWithProbeParam(Float.NaN)).iblProbeMode,
        )
    }

    // ---------------- 4. graph binding persistence round-trips ----------------

    @Test
    fun stage3DGraphRoundTripsProbeModeAndFocusDistance() {
        val custom = stageState().copy(iblProbeMode = IBL_PROBE_SH_L2, focusDistance = 12.5f)
        val graph =
            Stage3DAndParticlesGraphBinding.upsertStage3DNode(NodeGraph.passthrough(), custom, isTier3 = false)
        val node = graph.nodes.getValue(DEFAULT_STAGE3D_NODE_ID)
        assertEquals(1f, node.params.getValue("iblProbeMode").value)
        assertEquals(12.5f, node.params.getValue("focusDistance").value)
        assertEquals(custom, Stage3DAndParticlesGraphBinding.readStage3DState(graph))
        val overrides =
            Stage3DAndParticlesGraphBinding.buildStage3DOverrides(DEFAULT_STAGE3D_NODE_ID, custom, isTier3 = false)
        assertEquals(1f, overrides.getValue(OverrideKey(DEFAULT_STAGE3D_NODE_ID, "iblProbeMode")))
        assertEquals(12.5f, overrides.getValue(OverrideKey(DEFAULT_STAGE3D_NODE_ID, "focusDistance")))
        val nan =
            Stage3DAndParticlesGraphBinding.upsertStage3DNode(
                NodeGraph.passthrough(),
                Stage3DInspectorState(focusDistance = Float.NaN),
                isTier3 = false,
            )
        val nanNode = nan.nodes.getValue(DEFAULT_STAGE3D_NODE_ID)
        assertTrue(
            nanNode.params
                .getValue("focusDistance")
                .value
                .isFinite(),
        )
        assertEquals(5f, nanNode.params.getValue("focusDistance").value)
        assertTrue(
            nanNode.params
                .getValue("iblProbeMode")
                .value
                .isFinite(),
        )
    }

    @Test
    fun particles3DGraphRoundTripsCullSortAndBokehFields() {
        val custom =
            particlesState().copy(
                frustumCullEnabled = false,
                depthSortEnabled = false,
                bokehDofEnabled = true,
                bokehFocusDistance = 8f,
                bokehFStop = 4f,
            )
        val graph =
            Stage3DAndParticlesGraphBinding.upsertParticles3DNode(NodeGraph.passthrough(), custom, isTier3 = false)
        val node = graph.nodes.getValue(DEFAULT_PARTICLES3D_NODE_ID)
        assertEquals(0f, node.params.getValue("frustumCullEnabled").value)
        assertEquals(0f, node.params.getValue("depthSortEnabled").value)
        assertEquals(1f, node.params.getValue("bokehDofEnabled").value)
        assertEquals(8f, node.params.getValue("bokehFocusDistance").value)
        assertEquals(4f, node.params.getValue("bokehFStop").value)
        assertEquals(custom, Stage3DAndParticlesGraphBinding.readParticles3DState(graph))
        val overrides =
            Stage3DAndParticlesGraphBinding.buildParticles3DOverrides(
                DEFAULT_PARTICLES3D_NODE_ID,
                custom,
                isTier3 = false,
            )
        assertEquals(0f, overrides.getValue(OverrideKey(DEFAULT_PARTICLES3D_NODE_ID, "frustumCullEnabled")))
        assertEquals(0f, overrides.getValue(OverrideKey(DEFAULT_PARTICLES3D_NODE_ID, "depthSortEnabled")))
        assertEquals(1f, overrides.getValue(OverrideKey(DEFAULT_PARTICLES3D_NODE_ID, "bokehDofEnabled")))
        assertEquals(8f, overrides.getValue(OverrideKey(DEFAULT_PARTICLES3D_NODE_ID, "bokehFocusDistance")))
        assertEquals(4f, overrides.getValue(OverrideKey(DEFAULT_PARTICLES3D_NODE_ID, "bokehFStop")))
        assertTrue(overrides.values.all { it.isFinite() }, "overrides must be finite: $overrides")
        val nan =
            Stage3DAndParticlesGraphBinding.buildParticles3DOverrides(
                DEFAULT_PARTICLES3D_NODE_ID,
                particlesState().copy(bokehFocusDistance = Float.NaN, bokehFStop = Float.NEGATIVE_INFINITY),
                isTier3 = false,
            )
        assertEquals(5f, nan.getValue(OverrideKey(DEFAULT_PARTICLES3D_NODE_ID, "bokehFocusDistance")))
        assertEquals(2.8f, nan.getValue(OverrideKey(DEFAULT_PARTICLES3D_NODE_ID, "bokehFStop")))
    }

    @Test
    fun subTabSwitchPreservesBothInspectorEdits() {
        val stageCustom = stageState().copy(iblProbeMode = IBL_PROBE_SH_L2, focusDistance = 9f)
        val particlesCustom =
            particlesState().copy(bokehDofEnabled = true, bokehFocusDistance = 7f, bokehFStop = 3.5f)
        var graph =
            Stage3DAndParticlesGraphBinding.upsertStage3DNode(NodeGraph.passthrough(), stageCustom, isTier3 = false)
        graph = Stage3DAndParticlesGraphBinding.upsertParticles3DNode(graph, particlesCustom, isTier3 = false)
        assertEquals(stageCustom, Stage3DAndParticlesGraphBinding.readStage3DState(graph))
        assertEquals(particlesCustom, Stage3DAndParticlesGraphBinding.readParticles3DState(graph))
        graph =
            Stage3DAndParticlesGraphBinding.upsertStage3DNode(
                graph,
                stageCustom.copy(focusDistance = 30f),
                isTier3 = false,
            )
        assertEquals(30f, Stage3DAndParticlesGraphBinding.readStage3DState(graph).focusDistance)
        assertEquals(particlesCustom, Stage3DAndParticlesGraphBinding.readParticles3DState(graph))
    }

    @Test
    fun hostDrivenResetOverwritesAllSevenKeysAndPreservesCurveWrappers() {
        val stageCustom = stageState().copy(iblProbeMode = IBL_PROBE_SH_L2, focusDistance = 12.5f)
        val particlesCustom =
            particlesState().copy(
                frustumCullEnabled = false,
                depthSortEnabled = false,
                bokehDofEnabled = true,
                bokehFocusDistance = 8f,
                bokehFStop = 4f,
            )
        var graph =
            Stage3DAndParticlesGraphBinding.upsertStage3DNode(NodeGraph.passthrough(), stageCustom, isTier3 = false)
        graph = Stage3DAndParticlesGraphBinding.upsertParticles3DNode(graph, particlesCustom, isTier3 = false)
        val stageId = Stage3DAndParticlesGraphBinding.findStage3DNodeId(graph)
        val particlesId = Stage3DAndParticlesGraphBinding.findParticles3DNodeId(graph)
        // Seed a CURVE wrapper that a host reset must preserve (value only replaced).
        val stageNode = graph.nodes.getValue(stageId)
        graph =
            graph.copy(
                nodes =
                    graph.nodes.putting(
                        stageId,
                        stageNode.copy(
                            params =
                                stageNode.params.putting(
                                    "focusDistance",
                                    ParamChannel(
                                        value = 12.5f,
                                        curve = KeyframeCurve(keyframes = listOf(Keyframe(0L, 2f))),
                                    ),
                                ),
                        ),
                    ),
            )
        graph = Stage3DAndParticlesGraphBinding.upsertStage3DNode(graph, Stage3DInspectorState(), isTier3 = false)
        graph = Stage3DAndParticlesGraphBinding.upsertParticles3DNode(graph, Particles3DPhysicsState(), isTier3 = false)
        val stageParams = graph.nodes.getValue(stageId).params
        assertEquals(0f, stageParams.getValue("iblProbeMode").value)
        assertEquals(5f, stageParams.getValue("focusDistance").value)
        assertEquals(ParamChannelSource.CURVE, stageParams.getValue("focusDistance").source())
        val particlesParams = graph.nodes.getValue(particlesId).params
        assertEquals(1f, particlesParams.getValue("frustumCullEnabled").value)
        assertEquals(1f, particlesParams.getValue("depthSortEnabled").value)
        assertEquals(0f, particlesParams.getValue("bokehDofEnabled").value)
        assertEquals(5f, particlesParams.getValue("bokehFocusDistance").value)
        assertEquals(2.8f, particlesParams.getValue("bokehFStop").value)
    }
}
