package com.kinetix3d.render

import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.TimeRemapSpec
import com.kinetix3d.render.export.VideoSegment
import com.kinetix3d.render.export.resolveExportLayerStack
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** TASK-030 WS-1: pure-JVM multi-layer export compositing plan. */
class Task030MultiLayerExportPlanTest {
    @Test
    fun `single V1 clip has no second layer`() {
        val v1 = seg("v1", trackOrder = 1)
        val plan = resolveExportLayerStack(transitionPair = null, ordered = listOf(v1))
        assertEquals(v1, plan.baseSegment)
        assertNull(plan.transitionIncomingSegment)
        assertTrue(plan.overlaySegments.isEmpty())
        assertFalse(plan.needsSecondLayer)
    }

    @Test
    fun `two layers without transition put V2 above V1`() {
        val v1 = seg("v1", trackOrder = 1)
        val v2 = seg("v2", trackOrder = 2)
        val plan = resolveExportLayerStack(transitionPair = null, ordered = listOf(v1, v2))
        assertEquals(v1, plan.baseSegment)
        assertNull(plan.transitionIncomingSegment)
        assertEquals(listOf(v2), plan.overlaySegments)
        assertTrue(plan.needsSecondLayer)
    }

    @Test
    fun `three or more layers preserve Z-order without dropping tail`() {
        val v1 = seg("v1", trackOrder = 1)
        val v2 = seg("v2", trackOrder = 2)
        val v3 = seg("v3", trackOrder = 3)
        val v4 = seg("v4", trackOrder = 4)
        val plan = resolveExportLayerStack(transitionPair = null, ordered = listOf(v1, v2, v3, v4))
        assertEquals(v1, plan.baseSegment)
        assertEquals(listOf(v2, v3, v4), plan.overlaySegments)
        assertTrue(plan.needsSecondLayer)
    }

    @Test
    fun `transition preserves concurrent V2 and V3 overlays`() {
        val v1Out = seg("v1out", trackOrder = 1)
        val v1In = seg("v1in", trackOrder = 1)
        val v2 = seg("v2", trackOrder = 2)
        val v3 = seg("v3", trackOrder = 3)
        val plan =
            resolveExportLayerStack(
                transitionPair = v1Out to v1In,
                ordered = listOf(v1Out, v1In, v2, v3),
            )
        assertEquals(v1Out, plan.baseSegment)
        assertEquals(v1In, plan.transitionIncomingSegment)
        assertEquals(listOf(v2, v3), plan.overlaySegments)
        assertTrue(plan.needsSecondLayer)
    }

    @Test
    fun `transition with no extra overlays still needs a second layer`() {
        val v1Out = seg("v1out", trackOrder = 1)
        val v1In = seg("v1in", trackOrder = 1)
        val plan = resolveExportLayerStack(transitionPair = v1Out to v1In, ordered = listOf(v1Out, v1In))
        assertEquals(v1Out, plan.baseSegment)
        assertEquals(v1In, plan.transitionIncomingSegment)
        assertTrue(plan.overlaySegments.isEmpty())
        assertTrue(plan.needsSecondLayer)
    }

    @Test
    fun `empty input throws IllegalArgumentException`() {
        assertFailsWith<IllegalArgumentException> {
            resolveExportLayerStack(transitionPair = null, ordered = emptyList())
        }
    }

    private fun seg(
        clipId: String,
        trackOrder: Int,
    ): VideoSegment =
        VideoSegment(
            clipId = clipId,
            sourcePath = "/tmp/$clipId.mp4",
            timelineStartUs = 0L,
            timelineEndUs = 1_000_000L,
            outputStartUs = 0L,
            outputEndUs = 1_000_000L,
            sourceStartUs = 0L,
            sourceEndUs = 1_000_000L,
            sourceWidth = 1280,
            sourceHeight = 720,
            reversed = false,
            trackId = "t$trackOrder",
            trackOrder = trackOrder,
            clipTimelineInUs = 0L,
            clipTimelineOutUs = 1_000_000L,
            clipSourceInUs = 0L,
            clipSourceOutUs = 1_000_000L,
            timeRemap = TimeRemapSpec.ConstantRate(1f),
            nodeGraph = NodeGraph(),
        )
}
