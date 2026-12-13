package com.kinetix3d.ui

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.ProjectEditor
import com.kinetix3d.model.ProjectState
import com.kinetix3d.ui.state.TimelineEditCoordinator
import kotlinx.collections.immutable.persistentMapOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class TimelineGestureAndPortraitUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun asset() =
        MediaAssetDescriptor(
            assetId = "asset-1",
            uri = "/tmp/clip.mp4",
            mimeType = "video/mp4",
            sizeBytes = 1024,
            kind = AssetKind.VIDEO,
            durationUs = 8_000_000L,
        )

    private fun stateWithClips(vararg specs: Triple<Long, Long, Long>): ProjectState {
        var state = emptyProjectState().copy(mediaPool = persistentMapOf("asset-1" to asset()))
        for ((start, dur, sourceIn) in specs) {
            state =
                ProjectEditor.addClip(
                    state = state,
                    trackId = "V1",
                    startUs = start,
                    durationUs = dur,
                    sourceInUs = sourceIn,
                    assetId = "asset-1",
                )
        }
        return state
    }

    private fun boundsOf(tag: String) = composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    /** Actual device px-per-dp (activity display density); never assume a fixed device density. */
    private fun devicePxPerDp(): Float = composeRule.activity.resources.displayMetrics.density

    /**
     * Canvas height is exactly [trackCount] rows of the form-factor track height
     * (TimelinePanel passes rulerHeight=0.dp to the static tracks layer), so px-per-dp
     * derives from the laid-out canvas bounds themselves: heightPx / (trackHeightDp *
     * trackCount). Cross-checked against the device density so a wrong track height
     * fails loudly here instead of silently injecting touches at a wrong offset.
     */
    private fun canvasPxPerDp(
        canvasBounds: Rect,
        trackCount: Int,
        expectedTrackHeightDp: Float = 48f,
    ): Float {
        val pxPerDp = canvasBounds.height / (expectedTrackHeightDp * trackCount)
        assertTrue("canvas height must be laid out before touch injection: $canvasBounds", pxPerDp > 0f)
        assertTrue(
            "canvas-derived pxPerDp $pxPerDp != device density ${devicePxPerDp()} " +
                "(expectedTrackHeightDp=$expectedTrackHeightDp bounds=$canvasBounds)",
            kotlin.math.abs(pxPerDp - devicePxPerDp()) < 0.05f,
        )
        return pxPerDp
    }

    private fun trackHeightDpFor(formFactor: StudioFormFactor): Float =
        if (formFactor == StudioFormFactor.COMPACT_PORTRAIT) 44f else 48f

    /** Waits for idle + a non-empty canvas layout, then returns bounds fetched after that wait. */
    private fun awaitCanvasBounds(): Rect {
        composeRule.waitForIdle()
        var bounds = boundsOf("timeline_tracks_canvas")
        composeRule.waitUntil(timeoutMillis = 5_000) {
            bounds = boundsOf("timeline_tracks_canvas")
            bounds.width > 0f && bounds.height > 0f
        }
        composeRule.waitForIdle()
        bounds = boundsOf("timeline_tracks_canvas")
        return bounds
    }

    @Composable
    private fun PanelHarness(
        project: TimelineProjectUi,
        widthDp: Int,
        heightDp: Int,
        fontScale: Float,
        selectedClipId: String?,
        onSelectClip: (String?) -> Unit,
        coordinator: TimelineEditCoordinator? = null,
        metrics: MutableList<Triple<String, Int, Int>>? = null,
        formFactor: StudioFormFactor = classifyStudioFormFactor(widthDp, heightDp),
    ) {
        val config =
            Configuration().apply {
                screenWidthDp = widthDp
                screenHeightDp = heightDp
                this.fontScale = fontScale
            }
        // Keep the ambient (device) density: forcing a fixed density makes a
        // 384.dp panel request more px than a compact window offers (e.g.
        // 384dp * 2.625 = 1008px on a 768px-wide compact-api36 AVD), pushing
        // the timeline canvas' right edge outside the window so injected
        // touches there never land. Only fontScale is overridden.
        val ambientDensity = LocalDensity.current
        CompositionLocalProvider(
            LocalConfiguration provides config,
            LocalDensity provides Density(ambientDensity.density, fontScale),
        ) {
            Box(
                modifier =
                    Modifier
                        .width(widthDp.dp)
                        .height(heightDp.dp),
            ) {
                // Ripple+Sync active in portrait cases.
                TimelinePanel(
                    project = project,
                    playheadUsProvider = { 0L },
                    onPlayheadChange = {},
                    isPlaying = false,
                    onPlayingChange = {},
                    selectedClipId = selectedClipId,
                    onSelectClip = onSelectClip,
                    rippleMode = true,
                    onToggleRippleMode = {},
                    syncLock = true,
                    onToggleSyncLock = {},
                    onAddTrack = {},
                    onTrimCommit = { id, newIn, newOut ->
                        coordinator?.commitTrim(id, newIn, newOut)
                    },
                    onMoveCommit = { id, newStart ->
                        coordinator?.commitMove(id, newStart)
                    },
                    previewTrimBounds = { clipId, newIn, newOut ->
                        val before = coordinator?.demoState
                        if (before == null) {
                            null
                        } else {
                            val updated = ProjectEditor.trimClip(before, clipId, newIn, newOut)
                            val target = updated.activeComposition().clips[clipId]
                            target?.let {
                                TimelineDragBounds(it.timelineInUs, it.timelineOutUs, emptyMap())
                            }
                        }
                    },
                    previewMoveBounds = { clipId, newStart ->
                        val before = coordinator?.demoState
                        if (before == null) {
                            null
                        } else {
                            val updated = ProjectEditor.moveClip(before, clipId, newStart)
                            val target = updated.activeComposition().clips[clipId]
                            target?.let {
                                TimelineDragBounds(it.timelineInUs, it.timelineOutUs, emptyMap())
                            }
                        }
                    },
                    overlapCountProvider = { coordinator?.overlapCount() ?: 0 },
                    undoStackDepthProvider = { coordinator?.undoStackDepth ?: 0 },
                    onDragMetric = { action, recomp, undoDelta ->
                        metrics?.add(Triple(action, recomp, undoDelta))
                    },
                    formFactor = formFactor,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    private fun runPortraitCase(
        widthDp: Int,
        heightDp: Int,
        fontScale: Float,
        minTracksDp: Int,
        formFactor: StudioFormFactor = classifyStudioFormFactor(widthDp, heightDp),
    ) {
        val state = stateWithClips(Triple(0L, 4_000_000L, 1_000_000L))
        val project = state.activeComposition().toTimelineProjectUi()
        composeRule.setContent {
            var selected by remember { mutableStateOf<String?>("clip-1") }
            PanelHarness(project, widthDp, heightDp, fontScale, selected, { selected = it }, formFactor = formFactor)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("timeline_timecode_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("timeline_timecode_badge").assertHeightIsAtMost(36.dp, devicePxPerDp())
        val badgeNode = composeRule.onNodeWithTag("timeline_timecode_badge").fetchSemanticsNode()
        val containerRightPx = widthDp * devicePxPerDp()
        assertTrue(
            "badge right ${badgeNode.boundsInRoot.right} > container $containerRightPx",
            badgeNode.boundsInRoot.right <= containerRightPx + 1f,
        )
        val textAction = badgeNode.config[SemanticsActions.GetTextLayoutResult]
        assertTrue("badge missing GetTextLayoutResult", textAction.action != null)
        val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        textAction.action?.invoke(results)
        assertTrue("badge layout missing", results.isNotEmpty())
        assertEquals(1, results.first().lineCount)

        for (tag in listOf("timeline_zoom_out", "timeline_zoom_fit", "timeline_zoom_in")) {
            composeRule.onNodeWithTag(tag).assertIsDisplayed()
            composeRule.onNodeWithTag(tag).assertWidthIsAtLeast(44.dp)
            composeRule.onNodeWithTag(tag).assertHeightIsAtLeast(44.dp)
        }
        composeRule.onNodeWithTag("timeline_tracks_row").assertIsDisplayed()
        composeRule.onNodeWithTag("timeline_tracks_row").assertHeightIsAtLeast(minTracksDp.dp)
        // Track height contract: 44.dp on COMPACT_PORTRAIT, 48.dp on the other form factors.
        canvasPxPerDp(
            awaitCanvasBounds(),
            project.tracks.size,
            expectedTrackHeightDp = trackHeightDpFor(formFactor),
        )
    }

    // Parameterized cases: one @Test per (widthDp, heightDp, fontScale) tuple.
    @Test
    fun portraitTimecodeBadgeSingleLineAndPinnedZoomAt320And384Dp() = runPortraitCase(320, 186, 1.0f, 60)

    @Test
    fun portrait320x186Font13() = runPortraitCase(320, 186, 1.3f, 60)

    @Test
    fun portrait320x225Font10() = runPortraitCase(320, 225, 1.0f, 100)

    @Test
    fun portrait384x324Font10() = runPortraitCase(384, 324, 1.0f, 44, formFactor = StudioFormFactor.STANDARD_PORTRAIT)

    @Test
    fun portrait384x324Font13() = runPortraitCase(384, 324, 1.3f, 44, formFactor = StudioFormFactor.STANDARD_PORTRAIT)

    @Test
    fun landscapeTwoPaneUses48DpTracks() =
        runPortraitCase(800, 360, 1.0f, 44, formFactor = StudioFormFactor.PHONE_LANDSCAPE)

    @Test
    fun dragLeftAndRightClipEdgesContinuouslyWithoutCancellationSingleUndo() {
        val coordinator = TimelineEditCoordinator(stateWithClips(Triple(0L, 4_000_000L, 1_000_000L)))
        val metrics = mutableListOf<Triple<String, Int, Int>>()
        val selectedState = mutableStateOf<String?>(null)
        composeRule.setContent {
            val project = coordinator.demoState.activeComposition().toTimelineProjectUi()
            PanelHarness(
                project = project,
                widthDp = 384,
                heightDp = 324,
                fontScale = 1.0f,
                selectedClipId = selectedState.value,
                onSelectClip = { selectedState.value = it },
                coordinator = coordinator,
                metrics = metrics,
                formFactor = StudioFormFactor.STANDARD_PORTRAIT,
            )
        }
        val canvas = composeRule.onNodeWithTag("timeline_tracks_canvas")
        canvas.assertIsDisplayed()
        // Derive px-per-dp from the laid-out canvas (48.dp rows), not a
        // hardcoded density: on compact-api36 the device density is 2.0, so a
        // hardcoded 2.625 put the right-edge touch ~977px from the window's
        // left edge on a 768px-wide window and the drag never reached the canvas.
        var canvasBounds = awaitCanvasBounds()
        // emptyProjectState() fixture has V1+A1, so the canvas is 2 track rows tall.
        val trackCount =
            coordinator.demoState
                .activeComposition()
                .tracks.size
        var pxPerDp = canvasPxPerDp(canvasBounds, trackCount, expectedTrackHeightDp = 48f)
        var centerY = 24f * pxPerDp
        // Tap clip center to select.
        canvas.performTouchInput {
            click(Offset(100f * pxPerDp, centerY))
        }
        composeRule.waitUntil(timeoutMillis = 5_000) { selectedState.value == "clip-1" }

        // Selection recomposes the panel; re-fetch bounds after idle so the
        // drag origin uses the final layout. Clip right edge is at the full
        // 4s timeline width (4s * 72dp/s = 288dp from the canvas' left edge).
        composeRule.waitForIdle()
        canvasBounds = awaitCanvasBounds()
        pxPerDp = canvasPxPerDp(canvasBounds, trackCount, expectedTrackHeightDp = 48f)
        centerY = 24f * pxPerDp
        val clipRightLocalX = 288f * pxPerDp

        // Right-edge drag: start 8dp outside the right edge, 20 steps left, 6dp each.
        canvas.performTouchInput {
            down(Offset(clipRightLocalX + 8f * pxPerDp, centerY))
            repeat(20) {
                moveBy(Offset(-6f * pxPerDp, 0f))
                advanceEventTime(16L)
            }
            up()
        }
        composeRule.waitUntil(timeoutMillis = 5_000) { metrics.any { it.first == "clip_trim" } }
        var clip =
            coordinator.demoState
                .activeComposition()
                .clips
                .getValue("clip-1")
        assertTrue("right trim did not shrink: ${clip.durationUs}", clip.durationUs < 3_200_000L)
        assertEquals(1, coordinator.undoStack.size)
        val firstMetric = metrics.first { it.first == "clip_trim" }
        assertEquals(0, firstMetric.second)
        assertEquals(1, firstMetric.third)

        // Right trim recomposes with a shorter timeline; re-fetch bounds after idle.
        composeRule.waitForIdle()
        canvasBounds = awaitCanvasBounds()
        pxPerDp = canvasPxPerDp(canvasBounds, trackCount, expectedTrackHeightDp = 48f)
        centerY = 24f * pxPerDp

        // Left-edge drag: start 8dp inside left edge, 20 steps right, 6dp each.
        canvas.performTouchInput {
            down(Offset(8f * pxPerDp, centerY))
            repeat(20) {
                moveBy(Offset(6f * pxPerDp, 0f))
                advanceEventTime(16L)
            }
            up()
        }
        composeRule.waitUntil(timeoutMillis = 5_000) { metrics.count { it.first == "clip_trim" } >= 2 }
        clip =
            coordinator.demoState
                .activeComposition()
                .clips
                .getValue("clip-1")
        assertTrue("left trim start ${clip.timelineInUs}", clip.timelineInUs > 500_000L)
        assertTrue("left trim sourceIn ${clip.sourceInUs}", clip.sourceInUs > 1_500_000L)
        assertEquals(2, coordinator.undoStack.size)
        val secondMetric = metrics.filter { it.first == "clip_trim" }[1]
        assertEquals(0, secondMetric.second)
        assertEquals(1, secondMetric.third)
    }

    @Test
    fun dragMoveClip1IntoClip2ClampsWithZeroOverlap() {
        val coordinator =
            TimelineEditCoordinator(
                stateWithClips(
                    Triple(0L, 3_000_000L, 0L),
                    Triple(4_000_000L, 3_000_000L, 0L),
                ),
            )
        val metrics = mutableListOf<Triple<String, Int, Int>>()
        val selectedState = mutableStateOf<String?>(null)
        composeRule.setContent {
            val project = coordinator.demoState.activeComposition().toTimelineProjectUi()
            PanelHarness(
                project = project,
                widthDp = 384,
                heightDp = 324,
                fontScale = 1.0f,
                selectedClipId = selectedState.value,
                onSelectClip = { selectedState.value = it },
                coordinator = coordinator,
                metrics = metrics,
                formFactor = StudioFormFactor.STANDARD_PORTRAIT,
            )
        }
        val canvas = composeRule.onNodeWithTag("timeline_tracks_canvas")
        canvas.assertIsDisplayed()
        // Same bounds-derived px-per-dp as the trim test (48.dp rows x track count).
        val pxPerDp =
            canvasPxPerDp(
                awaitCanvasBounds(),
                coordinator.demoState
                    .activeComposition()
                    .tracks.size,
                expectedTrackHeightDp = 48f,
            )
        val centerY = 24f * pxPerDp
        // Clip1 center: clip spans 0..216dp (3s * 72dp/s); center 108dp.
        canvas.performTouchInput {
            down(Offset(108f * pxPerDp, centerY))
            advanceEventTime(300L)
            repeat(20) {
                moveBy(Offset(6f * pxPerDp, 0f))
                advanceEventTime(16L)
            }
            up()
        }
        composeRule.waitUntil(timeoutMillis = 5_000) { metrics.any { it.first == "clip_move" } }
        val clips = coordinator.demoState.activeComposition().clips
        val c1 = clips.getValue("clip-1")
        val c2 = clips.getValue("clip-2")
        assertTrue("move start ${c1.timelineInUs}", c1.timelineInUs >= 900_000L)
        assertTrue("overlap c1.out=${c1.timelineOutUs} c2.in=${c2.timelineInUs}", c1.timelineOutUs <= c2.timelineInUs)
        assertEquals(1, coordinator.undoStack.size)
        val metric = metrics.first { it.first == "clip_move" }
        assertEquals(0, metric.second)
        assertEquals(1, metric.third)

        coordinator.undo()
        val restored =
            coordinator.demoState
                .activeComposition()
                .clips
                .getValue("clip-1")
        assertEquals(0L, restored.timelineInUs)
        assertEquals(3_000_000L, restored.timelineOutUs)
        assertTrue(coordinator.undoStack.isEmpty())
    }
}

private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertHeightIsAtMost(
    max: androidx.compose.ui.unit.Dp,
    pxPerDp: Float,
) {
    val node = fetchSemanticsNode()
    val maxPx = max.value * pxPerDp
    assertTrue(
        "height ${node.boundsInRoot.height} > $maxPx",
        node.boundsInRoot.height <= maxPx + 1f,
    )
}
