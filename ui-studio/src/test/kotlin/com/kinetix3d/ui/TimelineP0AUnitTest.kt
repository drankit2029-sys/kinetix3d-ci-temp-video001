package com.kinetix3d.ui

import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.MediaAssetDescriptor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TimelineP0AUnitTest {
    private fun clip(
        id: String,
        startUs: Long,
        durationUs: Long,
    ) = TimelineClipUi(id, id, startUs, durationUs, androidx.compose.ui.graphics.Color.Black)

    private fun project(clips: List<TimelineClipUi>) =
        TimelineProjectUi(
            name = "Test",
            durationUs = 10_000_000L,
            tracks = listOf(TimelineTrackUi("V1", "VIDEO", clips)),
        )

    private fun hit(
        x: Float,
        proj: TimelineProjectUi,
        selected: String? = null,
        outer: Float = 0f,
        inner: Float = 24f,
        y: Float = 10f,
    ) = hitTestClipEdge(
        x = x,
        y = y,
        project = proj,
        widthPx = 1000f,
        rulerPx = 0f,
        trackPx = 44f,
        durationUs = 10_000_000L,
        edgeHitPx = inner,
        selectedClipId = selected,
        outerEdgeHitPx = outer,
    )

    @Test
    fun dynamicOuterZoneHitsOutsideSelectedClip() {
        val proj = project(listOf(clip("a", 2_000_000L, 4_000_000L)))
        // left=200 right=600; 15px outside each edge is within 20px outer zone.
        assertEquals(ClipEdge.START, hit(185f, proj, "a", 20f)?.edge)
        assertEquals(ClipEdge.END, hit(615f, proj, "a", 20f)?.edge)
        assertNull(hit(150f, proj, "a", 20f))
        assertNull(hit(660f, proj, "a", 20f))
    }

    @Test
    fun flushCutExpandsInnerZoneTo44AndNeverStealsNeighbor() {
        val proj =
            project(
                listOf(
                    clip("a", 0L, 4_000_000L),
                    clip("b", 4_000_000L, 3_000_000L),
                ),
            )
        // b: left=400 right=700, left gap=0 so outer=0, inner expands to 44.
        assertEquals(ClipEdge.START, hit(410f, proj, "b", 20f)?.edge)
        assertEquals(ClipEdge.START, hit(443f, proj, "b", 20f)?.edge)
        // Inside neighbor a near the cut: b's windows miss, so the standard
        // fallthrough resolves a's END edge instead of stealing the touch.
        val neighborHit = hit(390f, proj, "b", 20f)
        assertEquals("a", neighborHit?.clip?.id)
        assertEquals(ClipEdge.END, neighborHit?.edge)
        // Right edge has no neighbor: full outer.
        assertEquals(ClipEdge.END, hit(715f, proj, "b", 20f)?.edge)
    }

    @Test
    fun atTimeZeroLeftInnerExpandsTo44() {
        val proj = project(listOf(clip("a", 0L, 4_000_000L)))
        assertEquals(ClipEdge.START, hit(40f, proj, "a", 20f)?.edge)
        assertEquals(ClipEdge.END, hit(415f, proj, "a", 20f)?.edge)
    }

    @Test
    fun shortClipZonesStayNonOverlappingVia40PercentCap() {
        // 60px at density = 1f is a valid >= 56.dp clip: inner caps at 24px each side.
        val proj = project(listOf(clip("a", 0L, 600_000L)))
        assertEquals(ClipEdge.START, hit(5f, proj, "a", 20f)?.edge)
        assertEquals(ClipEdge.END, hit(55f, proj, "a", 20f)?.edge)
        assertNull(hit(30f, proj, "a", 20f))
    }

    @Test
    fun clipsNarrowerThan56DpReturnNullEdgeHit() {
        // 30px < 56.dp: no visible trim grip, so no invisible accidental trim.
        val proj = project(listOf(clip("a", 0L, 300_000L)))
        listOf(0f, 5f, 15f, 25f, 30f).forEach { x ->
            assertNull(hit(x, proj, "a", 20f), "x=$x must not resolve an edge on a sub-56.dp clip")
        }
    }

    @Test
    fun legacyFallbackUnchangedWhenNoSelectionOrOuter() {
        val proj = project(listOf(clip("a", 2_000_000L, 4_000_000L)))
        assertEquals(ClipEdge.START, hit(210f, proj, null, 0f, inner = 48f)?.edge)
        assertEquals(ClipEdge.END, hit(590f, proj, null, 0f, inner = 48f)?.edge)
        assertNull(hit(300f, proj, null, 0f, inner = 48f))
        // Selected but zero outer also falls back.
        assertEquals(ClipEdge.START, hit(210f, proj, "a", 0f, inner = 48f)?.edge)
    }

    @Test
    fun selectedHitGuardsRulerBand() {
        val proj = project(listOf(clip("a", 0L, 4_000_000L)))
        val guarded =
            hitTestClipEdge(
                x = 10f,
                y = 90f,
                project = proj,
                widthPx = 1000f,
                rulerPx = 100f,
                trackPx = 44f,
                durationUs = 10_000_000L,
                edgeHitPx = 24f,
                selectedClipId = "a",
                outerEdgeHitPx = 20f,
            )
        assertNull(guarded)
    }

    @Test
    fun constantsAre44DpTotal() {
        assertEquals(24f, TRIM_EDGE_INNER_HIT_DP)
        assertEquals(20f, TRIM_EDGE_OUTER_HIT_DP)
        assertEquals(44f, TRIM_EDGE_MIN_TOTAL_HIT_DP)
        assertEquals(250L, CLIP_MOVE_HOLD_MS)
        assertEquals(48f, TRIM_EDGE_HIT_DP)
    }

    @Test
    fun deltaPxToUsIsInvariantViaPxPerSecond() {
        // 72 dp/s at density 2.625 = 189 px/s; 189px == 1s regardless of total width.
        assertEquals(1_000_000L, deltaPxToUs(189f, 72f, 2.625f))
        assertEquals(2_000_000L, deltaPxToUs(378f, 72f, 2.625f))
        assertEquals(-1_000_000L, deltaPxToUs(-189f, 72f, 2.625f))
        assertEquals(0L, deltaPxToUs(189f, 72f, 0f))
        assertEquals(0L, deltaPxToUs(189f, 0f, 2.625f))
        assertEquals(0L, deltaPxToUs(Float.NaN, 72f, 2.625f))
    }

    @Test
    fun pinchZoomScrollPreservesFocalPoint() {
        assertEquals(250, computePinchZoomScrollPx(72f, 144f, 100f, 50f))
        assertEquals(25, computePinchZoomScrollPx(72f, 36f, 100f, 50f))
        assertEquals(100, computePinchZoomScrollPx(0f, 144f, 100f, 50f))
        assertEquals(100, computePinchZoomScrollPx(72f, Float.NaN, 100f, 50f))
        assertEquals(0, computePinchZoomScrollPx(72f, 144f, 0f, 0f))
    }

    @Test
    fun formatTrimDeltaBadgeNegativeDeltaIncludesMinusSign() {
        assertEquals("-00:00.500", formatTrimDeltaBadge(-500L))
        assertEquals("-00:01.250", formatTrimDeltaBadge(-1_250L))
    }

    @Test
    fun formatTrimDeltaBadgePositiveDeltaIncludesPlusSign() {
        assertEquals("+00:00.500", formatTrimDeltaBadge(500L))
        assertEquals("+00:00.000", formatTrimDeltaBadge(0L))
    }

    @Test
    fun rippleTrimPreviewShiftsDownstreamPeersAndAllowsOutwardExtend() {
        val state = demoProjectState()
        val clipId = "Winter Olympics"
        // Non-ripple: B-Roll at 8s blocks the outward extend.
        val blocked = resolveTrimPreviewBounds(state, clipId, 0L, 10_000_000L, ripple = false)
        assertTrue(blocked != null && blocked.peerOverrides.isEmpty())
        assertEquals(8_000_000L, blocked?.endUs)
        // Ripple: the same extend succeeds and shifts downstream peers live.
        val rippled = resolveTrimPreviewBounds(state, clipId, 0L, 10_000_000L, ripple = true)
        assertEquals(10_000_000L, rippled?.endUs)
        assertEquals(10_000_000L to 16_000_000L, rippled?.peerOverrides?.get("B-Roll"))
    }

    private fun asset(
        id: String,
        kind: AssetKind,
        durationUs: Long,
    ) = MediaAssetDescriptor(
        assetId = id,
        uri = "/tmp/$id",
        mimeType = "video/mp4",
        sizeBytes = 1024,
        kind = kind,
        durationUs = durationUs,
    )

    @Test
    fun batchAppendIsNonOverlappingAndBoundsShortMedia() {
        var state = emptyProjectState()
        val videoShort = asset("v-short", AssetKind.VIDEO, 600_000L)
        val videoLong = asset("v-long", AssetKind.VIDEO, 4_000_000L)
        val audio = asset("a-1", AssetKind.AUDIO, 2_000_000L)
        val image = asset("img-1", AssetKind.IMAGE, 0L)
        state = appendClipNonOverlappingForAsset(state, videoShort).first
        state = appendClipNonOverlappingForAsset(state, videoLong).first
        state = appendClipNonOverlappingForAsset(state, audio).first
        state = appendClipNonOverlappingForAsset(state, image).first

        val clips = state.activeComposition().clips.values
        val v1 = clips.filter { it.trackId == "V1" }.sortedBy { it.timelineInUs }
        assertEquals(3, v1.size)
        assertEquals(0L, v1[0].timelineInUs)
        assertEquals(600_000L, v1[0].timelineOutUs)
        assertTrue(v1[0].sourceOutUs <= 600_000L, "short sourceOut ${v1[0].sourceOutUs}")
        assertEquals(600_000L, v1[1].timelineInUs)
        assertEquals(4_600_000L, v1[1].timelineOutUs)
        assertTrue(v1[1].timelineInUs >= v1[0].timelineOutUs)
        assertEquals(4_600_000L, v1[2].timelineInUs)
        for (i in 0 until v1.size - 1) {
            assertTrue(v1[i].timelineOutUs <= v1[i + 1].timelineInUs, "V1 overlap at $i")
        }
        val a1 = clips.filter { it.trackId == "A1" }
        assertEquals(1, a1.size)
        assertEquals(0L, a1.first().timelineInUs)
        assertEquals(2_000_000L, a1.first().sourceOutUs)
        assertTrue(state.mediaPool.containsKey("v-short"))
        assertTrue(state.mediaPool.containsKey("a-1"))
    }
}
