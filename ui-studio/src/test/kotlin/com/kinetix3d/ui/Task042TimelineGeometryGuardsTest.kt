package com.kinetix3d.ui

import androidx.compose.ui.graphics.Color
import com.kinetix3d.model.TimelineMarker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** TASK-042 WS-2: non-finite / degenerate timeline geometry guards (S001-17). */
class Task042TimelineGeometryGuardsTest {
    private fun project(): TimelineProjectUi =
        TimelineProjectUi(
            name = "Test",
            durationUs = 10_000_000L,
            tracks =
                listOf(
                    TimelineTrackUi(
                        "V1",
                        "VIDEO",
                        listOf(TimelineClipUi("clip", "Clip", 0L, 3_000_000L, Color.Blue)),
                    ),
                ),
        )

    @Test
    fun `xToUs rejects non-positive duration and width`() {
        assertEquals(0L, xToUs(10f, 100f, -1L))
        assertEquals(0L, xToUs(10f, 100f, 0L))
        assertEquals(0L, xToUs(10f, 0f, 1_000_000L))
        assertEquals(0L, xToUs(10f, -100f, 1_000_000L))
    }

    @Test
    fun `non-finite coordinates map to zero`() {
        for (v in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertEquals(0L, xToUs(v, 100f, 1_000_000L))
            assertEquals(0L, xToUs(10f, v, 1_000_000L))
            assertEquals(0f, usToX(500_000L, v, 1_000_000L))
            assertEquals(0, computePinchZoomScrollPx(10f, 20f, v, 5f))
            assertEquals(0, computePinchZoomScrollPx(10f, 20f, 5f, v))
        }
    }

    @Test
    fun `hit tests reject degenerate geometry`() {
        val p = project()
        assertNull(hitTestClip(10f, 10f, p, widthPx = 1000f, rulerPx = 0f, trackPx = 0f, durationUs = 10_000_000L))
        assertNull(hitTestClip(10f, 10f, p, widthPx = 0f, rulerPx = 0f, trackPx = 44f, durationUs = 10_000_000L))
        assertNull(hitTestClip(Float.NaN, 10f, p, 1000f, 0f, 44f, 10_000_000L))
        assertNull(hitTestClip(10f, Float.POSITIVE_INFINITY, p, 1000f, 0f, 44f, 10_000_000L))
        assertNull(hitTestClip(10f, 10f, p, Float.NaN, 0f, 44f, 10_000_000L))
        assertNull(hitTestClip(10f, 10f, p, 1000f, Float.NaN, 44f, 10_000_000L))
        assertNull(
            hitTestClipEdge(
                x = Float.NaN,
                y = 10f,
                project = p,
                widthPx = 1000f,
                rulerPx = 0f,
                trackPx = 44f,
                durationUs = 10_000_000L,
                edgeHitPx = 48f,
            ),
        )
        assertNull(
            hitTestClipEdge(
                x = 10f,
                y = 10f,
                project = p,
                widthPx = 1000f,
                rulerPx = 0f,
                trackPx = 0f,
                durationUs = 10_000_000L,
                edgeHitPx = 48f,
            ),
        )
        assertNull(
            hitTestClipEdge(
                x = 10f,
                y = 10f,
                project = p,
                widthPx = 1000f,
                rulerPx = 0f,
                trackPx = 44f,
                durationUs = 0L,
                edgeHitPx = 48f,
            ),
        )
        val marker = TimelineMarker("m1", 1_000_000L)
        assertNull(hitTestMarker(Float.NaN, 5f, listOf(marker), 1000f, 10f, 10_000_000L, 16f))
        assertNull(hitTestMarker(5f, Float.NaN, listOf(marker), 1000f, 10f, 10_000_000L, 16f))
        assertNull(hitTestMarker(5f, 5f, listOf(marker), Float.NaN, 10f, 10_000_000L, 16f))
        assertNull(hitTestMarker(5f, 5f, listOf(marker), 1000f, Float.NaN, 10_000_000L, 16f))
        assertNull(hitTestMarker(5f, 5f, listOf(marker), 1000f, 10f, 0L, 16f))
    }

    @Test
    fun `valid conversions and hit tests are unchanged`() {
        assertEquals(500_000L, xToUs(50f, 100f, 1_000_000L))
        assertEquals(50f, usToX(500_000L, 100f, 1_000_000L))
        assertEquals(0L, xToUs(-10f, 100f, 1_000_000L))
        assertEquals(100f, usToX(2_000_000L, 100f, 1_000_000L))
        val p = project()
        assertNotNull(hitTestClip(10f, 10f, p, 1000f, 0f, 44f, 10_000_000L))
        assertEquals(
            ClipEdge.START,
            hitTestClipEdge(5f, 10f, p, 1000f, 0f, 44f, 10_000_000L, edgeHitPx = 48f)?.edge,
        )
        assertEquals(
            "m1",
            hitTestMarker(100f, 5f, listOf(TimelineMarker("m1", 1_000_000L)), 1000f, 10f, 10_000_000L, 16f)?.markerId,
        )
    }
}
