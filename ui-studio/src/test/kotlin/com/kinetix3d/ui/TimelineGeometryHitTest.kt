package com.kinetix3d.ui

import androidx.compose.ui.graphics.Color
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TimelineGeometryHitTest {
    private fun projectWithClip(durationUs: Long): TimelineProjectUi =
        TimelineProjectUi(
            name = "Test",
            durationUs = 10_000_000L,
            tracks =
                listOf(
                    TimelineTrackUi(
                        "V1",
                        "VIDEO",
                        listOf(TimelineClipUi("clip", "Clip", 0L, durationUs, Color.Blue)),
                    ),
                ),
        )

    @Test
    fun trimEdgeHitTargetIs48dp() {
        assertEquals(48f, TRIM_EDGE_HIT_DP)
    }

    @Test
    fun wideClipEdgeHitsSucceedUpTo48Px() {
        // Clip spans 0..300px on a 1000px-wide 10s timeline (0..3s).
        val project = projectWithClip(3_000_000L)
        val start =
            hitTestClipEdge(
                x = 48f,
                y = 10f,
                project = project,
                widthPx = 1000f,
                rulerPx = 0f,
                trackPx = 44f,
                durationUs = 10_000_000L,
                edgeHitPx = 48f,
            )
        assertEquals(ClipEdge.START, start?.edge)
        val end =
            hitTestClipEdge(
                x = 252f,
                y = 10f,
                project = project,
                widthPx = 1000f,
                rulerPx = 0f,
                trackPx = 44f,
                durationUs = 10_000_000L,
                edgeHitPx = 48f,
            )
        assertEquals(ClipEdge.END, end?.edge)
    }

    @Test
    fun shortClipEdgeHitCapsAt35PercentPreservingBody() {
        // Clip spans 0..60px; effective hit caps at 60*0.35=21px.
        val project = projectWithClip(600_000L)
        assertNull(
            hitTestClipEdge(
                x = 30f,
                y = 10f,
                project = project,
                widthPx = 1000f,
                rulerPx = 0f,
                trackPx = 44f,
                durationUs = 10_000_000L,
                edgeHitPx = 48f,
            ),
        )
        assertEquals(
            ClipEdge.START,
            hitTestClipEdge(
                x = 10f,
                y = 10f,
                project = project,
                widthPx = 1000f,
                rulerPx = 0f,
                trackPx = 44f,
                durationUs = 10_000_000L,
                edgeHitPx = 48f,
            )?.edge,
        )
        assertEquals(
            ClipEdge.END,
            hitTestClipEdge(
                x = 50f,
                y = 10f,
                project = project,
                widthPx = 1000f,
                rulerPx = 0f,
                trackPx = 44f,
                durationUs = 10_000_000L,
                edgeHitPx = 48f,
            )?.edge,
        )
    }

    @Test
    fun frameDurationUsExactValues() {
        assertEquals(41_666L, frameDurationUs(24.0))
        assertEquals(33_333L, frameDurationUs(30.0))
        assertEquals(16_666L, frameDurationUs(60.0))
        assertEquals(1_000_000L, frameDurationUs(0.0))
        assertEquals(1_000_000L, frameDurationUs(Double.NaN))
    }

    @Test
    fun hitTestClipEdgeFallsThroughToUnselectedClipOnSameTrack() {
        val project =
            TimelineProjectUi(
                name = "Test",
                durationUs = 10_000_000L,
                tracks =
                    listOf(
                        TimelineTrackUi(
                            "V1",
                            "VIDEO",
                            listOf(
                                TimelineClipUi("a", "A", 0L, 4_000_000L, Color.Blue),
                                TimelineClipUi("b", "B", 6_000_000L, 3_000_000L, Color.Red),
                            ),
                        ),
                    ),
            )
        // Selected b spans 600..900px; x=395 sits in a's END window, outside b's.
        val hit =
            hitTestClipEdge(
                x = 395f,
                y = 10f,
                project = project,
                widthPx = 1000f,
                rulerPx = 0f,
                trackPx = 44f,
                durationUs = 10_000_000L,
                edgeHitPx = 24f,
                selectedClipId = "b",
                outerEdgeHitPx = 20f,
            )
        assertEquals("a", hit?.clip?.id)
        assertEquals(ClipEdge.END, hit?.edge)
    }

    @Test
    fun hitTestClipEdgeFallsThroughToUnselectedClipOnDifferentTrack() {
        val project =
            TimelineProjectUi(
                name = "Test",
                durationUs = 10_000_000L,
                tracks =
                    listOf(
                        TimelineTrackUi("V1", "VIDEO", listOf(TimelineClipUi("a", "A", 0L, 4_000_000L, Color.Blue))),
                        TimelineTrackUi("V2", "VIDEO", listOf(TimelineClipUi("b", "B", 0L, 4_000_000L, Color.Red))),
                    ),
            )
        // Selected a lives on V1; the touch lands on V2's clip end edge (y=50).
        val hit =
            hitTestClipEdge(
                x = 395f,
                y = 50f,
                project = project,
                widthPx = 1000f,
                rulerPx = 0f,
                trackPx = 44f,
                durationUs = 10_000_000L,
                edgeHitPx = 24f,
                selectedClipId = "a",
                outerEdgeHitPx = 20f,
            )
        assertEquals("b", hit?.clip?.id)
        assertEquals(ClipEdge.END, hit?.edge)
    }

    @Test
    fun usToXNonIntegerDurationAlignsSecondTicksAccurately() {
        val width = 1000f
        val duration = 10_500_000L
        assertEquals(500f, usToX(5_250_000L, width, duration), 1e-3f)
        assertEquals(1_000_000.0.toFloat() / 10_500.0f, usToX(1_000_000L, width, duration), 1e-3f)
        // The legacy integer-second formula (1/10 * width) drifts by ~5px here.
        assertTrue(abs(usToX(1_000_000L, width, duration) - 100f) > 4f)
    }

    @Test
    fun resolveTrackAtYReturnsCorrectTrackOrNull() {
        val project =
            TimelineProjectUi(
                name = "Test",
                durationUs = 10_000_000L,
                tracks =
                    listOf(
                        TimelineTrackUi("V1", "VIDEO", emptyList()),
                        TimelineTrackUi("V2", "VIDEO", emptyList()),
                        TimelineTrackUi("A1", "AUDIO", emptyList()),
                    ),
            )
        assertEquals("V1", resolveTrackAtY(10f, project, rulerPx = 0f, trackPx = 44f)?.trackId)
        assertEquals("V2", resolveTrackAtY(54f, project, rulerPx = 0f, trackPx = 44f)?.trackId)
        assertEquals("A1", resolveTrackAtY(100f, project, rulerPx = 0f, trackPx = 44f)?.trackId)
        assertNull(resolveTrackAtY(200f, project, rulerPx = 0f, trackPx = 44f))
        assertNull(resolveTrackAtY(-1f, project, rulerPx = 0f, trackPx = 44f))
        assertNull(resolveTrackAtY(10f, project, rulerPx = 20f, trackPx = 44f))
        assertNull(resolveTrackAtY(10f, project, rulerPx = 0f, trackPx = 0f))
    }

    @Test
    fun resolveTrimGripSpecDisablesBelow56Dp() {
        listOf(0f, 1f, 30f, 55.9f, Float.NaN, Float.POSITIVE_INFINITY).forEach { width ->
            val spec = resolveTrimGripSpec(width)
            assertEquals(false, spec.enabled, "width=$width")
            assertEquals(0f, spec.inwardDp, "width=$width")
            assertEquals(0f, spec.outwardDp, "width=$width")
        }
    }

    @Test
    fun resolveTrimGripSpecRampsBetween56And112Dp() {
        val minimum = resolveTrimGripSpec(56f)
        assertEquals(true, minimum.enabled)
        assertEquals(6f, minimum.inwardDp)
        assertEquals(42f, minimum.outwardDp)
        val mid = resolveTrimGripSpec(80f)
        assertEquals(18f, mid.inwardDp)
        assertEquals(30f, mid.outwardDp)
        val full = resolveTrimGripSpec(112f)
        assertEquals(24f, full.inwardDp)
        assertEquals(24f, full.outwardDp)
        assertEquals(full, resolveTrimGripSpec(400f))
    }

    @Test
    fun hitTestClipEdgeHonors56DpParity() {
        val narrow = projectWithClip(550_000L)
        listOf(0f, 1f, 54f, 55f).forEach { x ->
            assertNull(
                hitTestClipEdge(
                    x = x,
                    y = 10f,
                    project = narrow,
                    widthPx = 1000f,
                    rulerPx = 0f,
                    trackPx = 44f,
                    durationUs = 10_000_000L,
                    edgeHitPx = 48f,
                ),
                "x=$x must miss on a 55px clip",
            )
        }
        val valid = projectWithClip(600_000L)
        fun hitAt(x: Float) =
            hitTestClipEdge(
                x = x,
                y = 10f,
                project = valid,
                widthPx = 1000f,
                rulerPx = 0f,
                trackPx = 44f,
                durationUs = 10_000_000L,
                edgeHitPx = 48f,
            )?.edge
        assertEquals(ClipEdge.START, hitAt(2f))
        assertEquals(ClipEdge.END, hitAt(58f))
    }

    @Test
    fun hitTestClipEdgeDensityScalesSelectedClipFloorAndFallsThrough() {
        val project =
            TimelineProjectUi(
                name = "Test",
                durationUs = 10_000_000L,
                tracks =
                    listOf(
                        TimelineTrackUi(
                            "V1",
                            "VIDEO",
                            listOf(
                                TimelineClipUi("a", "A", 0L, 4_000_000L, Color.Blue),
                                TimelineClipUi("b", "B", 6_000_000L, 1_000_000L, Color.Red),
                            ),
                        ),
                    ),
            )
        fun hit(
            x: Float,
            density: Float,
        ) = hitTestClipEdge(
            x = x,
            y = 10f,
            project = project,
            widthPx = 1000f,
            rulerPx = 0f,
            trackPx = 44f,
            durationUs = 10_000_000L,
            edgeHitPx = 24f,
            selectedClipId = "b",
            outerEdgeHitPx = 20f,
            density = density,
        )
        // 395px sits on clip a's END edge: the narrow selected b never steals it.
        assertEquals("a", hit(395f, 1f)?.clip?.id)
        assertEquals("a", hit(395f, 3f)?.clip?.id)
        assertEquals(ClipEdge.END, hit(395f, 3f)?.edge)
        // At density 1f the 100px selected clip (100.dp) owns its expanded left
        // window; at density 3f it is ~33.dp, the grip is disabled, and the touch
        // falls through cleanly instead of resolving an invisible trim.
        assertEquals("b", hit(585f, 1f)?.clip?.id)
        assertNull(hit(585f, 3f))
    }

    @Test
    fun hitTestClipEdgeSanitizesInvalidDensity() {
        val project = projectWithClip(600_000L)
        listOf(0f, -1f, Float.NaN).forEach { density ->
            assertEquals(
                ClipEdge.START,
                hitTestClipEdge(
                    x = 2f,
                    y = 10f,
                    project = project,
                    widthPx = 1000f,
                    rulerPx = 0f,
                    trackPx = 44f,
                    durationUs = 10_000_000L,
                    edgeHitPx = 24f,
                    density = density,
                )?.edge,
                "density=$density must fall back to 1f",
            )
        }
    }

    @Test
    fun computeClipLabelLeftInsetPxIsGripAndDensityAware() {
        assertEquals(14f, computeClipLabelLeftInsetPx(selected = true, gripEnabled = true, density = 1f))
        assertEquals(28f, computeClipLabelLeftInsetPx(selected = true, gripEnabled = true, density = 2f))
        assertEquals(8f, computeClipLabelLeftInsetPx(selected = true, gripEnabled = false, density = 1f))
        assertEquals(8f, computeClipLabelLeftInsetPx(selected = false, gripEnabled = true, density = 1f))
        assertEquals(8f, computeClipLabelLeftInsetPx(selected = false, gripEnabled = false, density = 1f))
        // Invalid density falls back to 1f rather than NaN/negative insets.
        assertEquals(14f, computeClipLabelLeftInsetPx(selected = true, gripEnabled = true, density = Float.NaN))
        assertEquals(8f, computeClipLabelLeftInsetPx(selected = false, gripEnabled = false, density = 0f))
    }

    @Test
    fun hitTestClipEdgeZeroWidthAndDegenerateGuards() {
        val project = projectWithClip(3_000_000L)
        assertNull(
            hitTestClipEdge(
                x = 10f,
                y = 10f,
                project = project,
                widthPx = 0f,
                rulerPx = 0f,
                trackPx = 44f,
                durationUs = 10_000_000L,
                edgeHitPx = 48f,
            ),
        )
        assertNull(
            hitTestClipEdge(
                x = Float.NaN,
                y = 10f,
                project = project,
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
                project = project,
                widthPx = 1000f,
                rulerPx = 0f,
                trackPx = 44f,
                durationUs = 0L,
                edgeHitPx = 48f,
            ),
        )
    }
}
