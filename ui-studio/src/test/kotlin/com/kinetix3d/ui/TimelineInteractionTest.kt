package com.kinetix3d.ui

import androidx.compose.ui.graphics.Color
import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.TimelineMarker
import com.kinetix3d.ui.state.TimelineEditCoordinator
import com.kinetix3d.ui.state.resolvePlaybackStartUs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TimelineInteractionTest {
    private val clip = TimelineClipUi("clip", "Clip", 1_000_000L, 4_000_000L, Color.Blue)
    private val project =
        TimelineProjectUi(
            name = "Test",
            durationUs = 10_000_000L,
            tracks = listOf(TimelineTrackUi("V1", "VIDEO", listOf(clip))),
        )
    private val widthPx = 1000f
    private val rulerPx = 28f
    private val trackPx = 44f
    private val durationUs = 10_000_000L
    private val edgeHitPx = 24f

    @Test
    fun `snapUs picks the nearest target within the threshold`() {
        assertEquals(1_000_000L, snapUs(1_050_000L, listOf(0L, 1_000_000L, 2_000_000L), 100_000L))
        assertEquals(1_050_000L, snapUs(1_050_000L, listOf(0L, 1_000_000L), 10_000L))
        assertEquals(1_050_000L, snapUs(1_050_000L, emptyList(), 100_000L))
    }

    @Test
    fun `snapTargets include clip edges, playhead and markers`() {
        val markers = listOf(TimelineMarker("m1", 3_000_000L))
        val withClip = snapTargetsUs(project, 500_000L, markers, null)
        assertTrue(1_000_000L in withClip)
        assertTrue(5_000_000L in withClip)
        assertTrue(500_000L in withClip)
        assertTrue(3_000_000L in withClip)
        val withoutClip = snapTargetsUs(project, 500_000L, markers, "clip")
        assertTrue(1_000_000L !in withoutClip)
        assertTrue(5_000_000L !in withoutClip)
        assertTrue(500_000L in withoutClip)
        assertTrue(3_000_000L in withoutClip)
    }

    @Test
    fun `marker ticks have a coarse hit target`() {
        val markers = listOf(TimelineMarker("m1", 2_000_000L), TimelineMarker("m2", 8_000_000L))
        assertEquals(
            "m1",
            hitTestMarker(210f, 10f, markers, widthPx, rulerPx, durationUs, 12f)?.markerId,
        )
        assertNull(hitTestMarker(230f, 10f, markers, widthPx, rulerPx, durationUs, 12f))
        assertNull(hitTestMarker(200f, rulerPx + 10f, markers, widthPx, rulerPx, durationUs, 12f))
    }

    @Test
    fun `clip edges have generous hit targets`() {
        val left =
            hitTestClipEdge(
                x = 101f,
                y = rulerPx + 10f,
                project = project,
                widthPx = widthPx,
                rulerPx = rulerPx,
                trackPx = trackPx,
                durationUs = durationUs,
                edgeHitPx = edgeHitPx,
            )
        assertEquals(ClipEdge.START, left?.edge)

        val right =
            hitTestClipEdge(
                x = 499f,
                y = rulerPx + 10f,
                project = project,
                widthPx = widthPx,
                rulerPx = rulerPx,
                trackPx = trackPx,
                durationUs = durationUs,
                edgeHitPx = edgeHitPx,
            )
        assertEquals(ClipEdge.END, right?.edge)

        assertNull(
            hitTestClipEdge(
                x = 300f,
                y = rulerPx + 10f,
                project = project,
                widthPx = widthPx,
                rulerPx = rulerPx,
                trackPx = trackPx,
                durationUs = durationUs,
                edgeHitPx = edgeHitPx,
            ),
        )
    }

    @Test
    fun `trim range clamps to zero and minimum duration`() {
        val (start, end) = trimRange(1_000_000L, 5_000_000L, -2_000_000L, ClipEdge.START)
        assertEquals(0L, start)
        assertEquals(5_000_000L, end)

        val (start2, end2) = trimRange(1_000_000L, 5_000_000L, 10_000_000L, ClipEdge.END)
        assertEquals(1_000_000L, start2)
        assertEquals(15_000_000L, end2)

        val (start3, end3) = trimRange(1_000_000L, 1_050_000L, 1_000_000L, ClipEdge.START)
        assertEquals(950_000L, start3)
        assertEquals(1_050_000L, end3)
    }

    @Test
    fun `x to us clamps to the timeline`() {
        assertEquals(0L, xToUs(-10f, widthPx, durationUs))
        assertEquals(5_000_000L, xToUs(500f, widthPx, durationUs))
        assertEquals(10_000_000L, xToUs(1100f, widthPx, durationUs))
    }

    @Test
    fun `hit test works with rulerPx 0 for split tracks pane`() {
        val multi =
            TimelineProjectUi(
                name = "Multi",
                durationUs = 10_000_000L,
                tracks =
                    listOf(
                        TimelineTrackUi("V1", "VIDEO", listOf(TimelineClipUi("a", "A", 0L, 2_000_000L, Color.Blue))),
                        TimelineTrackUi(
                            "V2",
                            "VIDEO",
                            listOf(TimelineClipUi("b", "B", 1_000_000L, 2_000_000L, Color.Red)),
                        ),
                    ),
            )
        // y=10 is inside first track when rulerPx=0 and trackPx=44
        val hitA = hitTestClip(100f, 10f, multi, 1000f, 0f, 44f, 10_000_000L)
        assertEquals("a", hitA?.id)
        // y=50 is inside second track
        val hitB = hitTestClip(150f, 50f, multi, 1000f, 0f, 44f, 10_000_000L)
        assertEquals("b", hitB?.id)
        // negative y is rejected cleanly
        assertNull(hitTestClip(100f, -1f, multi, 1000f, 0f, 44f, 10_000_000L))
        // edge hit works with rulerPx=0
        val edge = hitTestClipEdge(100f, 50f, multi, 1000f, 0f, 44f, 10_000_000L, 24f)
        assertEquals(ClipEdge.START, edge?.edge)
        assertEquals("b", edge?.clip?.id)
    }

    @Test
    fun `marker hit uses 16dp threshold`() {
        val markers = listOf(TimelineMarker("m1", 2_000_000L))
        // 15px away should hit with 16dp threshold
        assertEquals("m1", hitTestMarker(215f, 10f, markers, widthPx, 28f, durationUs, MARKER_HIT_DP)?.markerId)
        // 20px away should miss
        assertNull(hitTestMarker(220f, 10f, markers, widthPx, 28f, durationUs, MARKER_HIT_DP))
    }

    @Test
    fun `xToUs uses measured viewport width`() {
        // measured viewport width = 800px representing 10s => 500px is 6.25s
        assertEquals(6_250_000L, xToUs(500f, 800f, 10_000_000L))
    }

    @Test
    fun `auto scroll target follows playhead with margin`() {
        val viewportWidthPx = 1000f
        val timelineWidthPx = 5000f
        val durationUs = 10_000_000L
        val playheadUs = 6_000_000L
        val playheadPx = (playheadUs.toFloat() / durationUs) * timelineWidthPx
        val margin = viewportWidthPx * 0.2f
        val curScroll = 0
        val shouldScroll = playheadPx < curScroll + margin || playheadPx > curScroll + viewportWidthPx - margin
        assertTrue(shouldScroll)
        val target = (playheadPx - viewportWidthPx / 2f).toInt().coerceAtLeast(0)
        assertEquals(2500, target)
    }

    @Test
    fun overlapCountDetectsPartialOverlap() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        val comp = coordinator.demoState.activeComposition()
        val title = comp.clips.getValue("Title")
        // Title spans 2..6s; this clip starts inside it and ends past it. The
        // legacy sorted[i].out > sorted[j].out guard missed exactly this case.
        val partial =
            title.copy(
                clipId = "PartialTitle",
                timelineInUs = 4_000_000L,
                timelineOutUs = 10_000_000L,
            )
        coordinator.demoState =
            coordinator.demoState.copy(
                compositions =
                    coordinator.demoState.compositions.putting(
                        comp.compositionId,
                        comp.copy(clips = comp.clips.putting(partial.clipId, partial)),
                    ),
            )
        assertEquals(1, coordinator.overlapCount())
    }

    @Test
    fun overlapCountZeroForAdjacentTouchingClips() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        val comp = coordinator.demoState.activeComposition()
        val title = comp.clips.getValue("Title")
        val adjacent =
            title.copy(
                clipId = "AdjacentTitle",
                timelineInUs = title.timelineOutUs,
                timelineOutUs = title.timelineOutUs + 4_000_000L,
            )
        coordinator.demoState =
            coordinator.demoState.copy(
                compositions =
                    coordinator.demoState.compositions.putting(
                        comp.compositionId,
                        comp.copy(clips = comp.clips.putting(adjacent.clipId, adjacent)),
                    ),
            )
        assertEquals(0, coordinator.overlapCount())
    }

    @Test
    fun undoRedoPreservesSelectedClipWhenStillPresent() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        val clip2Id = "Winter Olympics"
        coordinator.selectedClipIdState.value = clip2Id
        coordinator.applyEdit(coordinator.demoState.copy(projectId = "edited"))
        coordinator.undo()
        assertEquals(clip2Id, coordinator.selectedClipIdState.value)
        coordinator.redo()
        assertEquals(clip2Id, coordinator.selectedClipIdState.value)
    }

    @Test
    fun undoRedoClearsSelectedClipWhenClipRemovedByUndo() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        val asset =
            MediaAssetDescriptor(
                assetId = "fresh-video",
                uri = "/tmp/fresh.mp4",
                mimeType = "video/mp4",
                sizeBytes = 1024,
                kind = AssetKind.VIDEO,
                durationUs = 2_000_000L,
            )
        coordinator.addAssetToTimeline(asset, playheadUs = 30_000_000L)
        val addedId =
            coordinator.demoState
                .activeComposition()
                .clips
                .values
                .first { it.assetId == asset.assetId }
                .clipId
        coordinator.selectedClipIdState.value = addedId
        coordinator.undo()
        assertNull(coordinator.selectedClipIdState.value)
    }

    @Test
    fun resolvePlaybackStartUsRewindsAtOrPastEof() {
        assertEquals(0L, resolvePlaybackStartUs(currentPlayheadUs = 10_000_000L, durationUs = 10_000_000L))
        assertEquals(0L, resolvePlaybackStartUs(currentPlayheadUs = 12_500_000L, durationUs = 10_000_000L))
        assertEquals(4_000_000L, resolvePlaybackStartUs(currentPlayheadUs = 4_000_000L, durationUs = 10_000_000L))
        assertEquals(0L, resolvePlaybackStartUs(currentPlayheadUs = -20L, durationUs = 10_000_000L))
        // Unknown/zero duration keeps a clamped position (never rewinds blindly).
        assertEquals(7L, resolvePlaybackStartUs(currentPlayheadUs = 7L, durationUs = 0L))
    }

    @Test
    fun previewMoveToTrackBoundsReturnsSourceTrackWhenDestOccupiedAndDestWhenFree() {
        val state = demoProjectState()
        val sourceTrackId =
            state
                .activeComposition()
                .clips
                .getValue("Winter Olympics")
                .trackId
        // V2 is occupied by Title (2..6s): a 0..8s clip cannot land there at 2s.
        val occupied = resolveMoveToTrackBounds(state, "Winter Olympics", "V2", 2_000_000L)
        assertEquals(sourceTrackId, occupied?.targetTrackId)
        // A free V2 slot resolves the destination track.
        val free = resolveMoveToTrackBounds(state, "Winter Olympics", "V2", 20_000_000L)
        assertEquals("V2", free?.targetTrackId)
        assertEquals(20_000_000L, free?.startUs)
        assertEquals(28_000_000L, free?.endUs)
    }
}
