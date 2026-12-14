package com.kinetix3d.ui.screenshots

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.kinetix3d.model.Quaternion
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.model.TransientMutationManager
import com.kinetix3d.ui.AxisLock
import com.kinetix3d.ui.SafeZoneOverlay
import com.kinetix3d.ui.SafeZonePreset
import com.kinetix3d.ui.StudioFormFactor
import com.kinetix3d.ui.StudioLayoutMode
import com.kinetix3d.ui.TimelineClipUi
import com.kinetix3d.ui.TimelinePanel
import com.kinetix3d.ui.TimelineProjectUi
import com.kinetix3d.ui.TimelineTrackTone
import com.kinetix3d.ui.TimelineTrackUi
import com.kinetix3d.ui.ViewerSplitOverlay
import com.kinetix3d.ui.ViewportTransformGizmoOverlay
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.StudioThemeId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.cos
import kotlin.math.sin

/**
 * TASK-013A WS-3 Tier-1 Roborazzi goldens for the Timeline & Viewport tab.
 *
 * 13 deterministic pure-Compose fixtures (zero SurfaceView / Filament /
 * MediaCodec) covering all 7 form-factor classes, 1.3x font scale, six-track
 * header scrolling, beat-marker z-order, the rotated gizmo with magnetic axis
 * lock, Reels safe zones without corner double-shade, and the A/B split strip.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task013aTimelineViewportRoborazziTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val options =
        RoborazziOptions(
            compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.01f),
        )

    private fun capture(name: String) {
        composeRule.onRoot().captureRoboImage("src/test/snapshots/images/$name.png", options)
    }

    private fun surface(
        themeId: StudioThemeId = StudioThemeId.OBSIDIAN_PRO,
        fontScale: Float = 1f,
        content: @Composable BoxScope.() -> Unit,
    ) {
        composeRule.setContent {
            ScreenshotSurface(themeId = themeId, fontScale = fontScale, content = content)
        }
    }

    // ------------------------------------------------------------------
    // Deterministic fixture data (pure Kotlin, no engine state)
    // ------------------------------------------------------------------

    private fun timelineProject(trackCount: Int): TimelineProjectUi {
        val second = 1_000_000L
        val tones = listOf(TimelineTrackTone.VIDEO, TimelineTrackTone.FX, TimelineTrackTone.AUDIO)
        val tracks =
            List(trackCount) { trackIndex ->
                val tone = tones[trackIndex % tones.size]
                val type =
                    when (tone) {
                        TimelineTrackTone.AUDIO -> "AUDIO"
                        TimelineTrackTone.FX -> "FOLDER"
                        else -> "VIDEO"
                    }
                val clipCount = if (trackIndex % 2 == 0) 2 else 1
                val clips =
                    List(clipCount) { clipIndex ->
                        TimelineClipUi(
                            id = "t${trackIndex}c$clipIndex",
                            label = "Clip ${trackIndex + 1}.${clipIndex + 1}",
                            startUs = (trackIndex * 2 + clipIndex * 5) * second,
                            durationUs = 3 * second,
                            color = Color(0xFF5E9EFF),
                            isVideo = tone != TimelineTrackTone.AUDIO,
                            tone = tone,
                        )
                    }
                TimelineTrackUi(
                    name = "${if (tone == TimelineTrackTone.AUDIO) "A" else "V"}${trackCount - trackIndex}",
                    type = type,
                    clips = clips,
                )
            }
        return TimelineProjectUi(name = "Task 013A Timeline", durationUs = 24 * second, tracks = tracks, fps = 60.0)
    }

    // ------------------------------------------------------------------
    // Reusable fixtures (real components only)
    // ------------------------------------------------------------------

    @Composable
    private fun TimelineFixture(
        trackCount: Int = 3,
        selectedClipId: String? = null,
        compactChrome: Boolean = false,
        formFactor: StudioFormFactor = StudioFormFactor.STANDARD_PORTRAIT,
        layoutMode: StudioLayoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
        showInlineSelectionBar: Boolean = true,
        beatMarkersUs: List<Long> = emptyList(),
        showBeatMarkers: Boolean = false,
        modifier: Modifier = Modifier,
    ) {
        val project = remember(trackCount) { timelineProject(trackCount) }
        TimelinePanel(
            project = project,
            playheadUsProvider = { 3_500_000L },
            onPlayheadChange = {},
            isPlaying = false,
            onPlayingChange = {},
            selectedClipId = selectedClipId,
            onSelectClip = {},
            compactChrome = compactChrome,
            formFactor = formFactor,
            layoutMode = layoutMode,
            showInlineSelectionBar = showInlineSelectionBar,
            beatMarkersUs = beatMarkersUs,
            showBeatMarkers = showBeatMarkers,
            modifier = modifier,
        )
    }

    @Composable
    private fun ViewportFixture(
        modifier: Modifier = Modifier,
        content: @Composable BoxScope.() -> Unit = {},
    ) {
        val colors = LocalKinetixColors.current
        Box(
            modifier =
                modifier
                    .background(
                        Brush.linearGradient(
                            listOf(colors.accentSoft, colors.surfaceControl, colors.canvas),
                        ),
                        RoundedCornerShape(StudioShapeTokens.radiusMd),
                    ),
        ) {
            Box(
                modifier =
                    Modifier
                        .align(Alignment.Center)
                        .fillMaxWidth(0.72f)
                        .fillMaxHeight(0.6f)
                        .background(colors.surfaceElevated.copy(alpha = 0.6f)),
            )
            content()
        }
    }

    @Composable
    private fun TimelineAndViewportFixture(
        trackCount: Int = 3,
        compactChrome: Boolean = false,
        formFactor: StudioFormFactor = StudioFormFactor.STANDARD_PORTRAIT,
        layoutMode: StudioLayoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
    ) {
        Column(Modifier.fillMaxSize()) {
            ViewportFixture(Modifier.fillMaxWidth().weight(0.42f))
            TimelineFixture(
                trackCount = trackCount,
                compactChrome = compactChrome,
                formFactor = formFactor,
                layoutMode = layoutMode,
                modifier = Modifier.fillMaxWidth().weight(0.58f),
            )
        }
    }

    @Composable
    private fun GizmoFixture(onAxisLockChanged: (AxisLock) -> Unit = {}) {
        val density = LocalDensity.current
        val halfRad = Math.toRadians(-15.0)
        val transform =
            TransformBlock(
                rotation =
                    Quaternion(
                        z = sin(halfRad).toFloat(),
                        w = cos(halfRad).toFloat(),
                    ),
            )
        BoxWithConstraints(Modifier.fillMaxSize().testTag("gizmo_fixture")) {
            val widthPx = with(density) { maxWidth.toPx() }
            val heightPx = with(density) { maxHeight.toPx() }
            ViewportTransformGizmoOverlay(
                compRect = Rect(widthPx * 0.18f, heightPx * 0.22f, widthPx * 0.82f, heightPx * 0.72f),
                viewportBounds = Rect(0f, 0f, widthPx, heightPx),
                clipTransform = transform,
                clipId = "golden-clip",
                transientMutationManager = remember { TransientMutationManager() },
                onAxisLockChanged = onAxisLockChanged,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }

    // ------------------------------------------------------------------
    // 1-8: Timeline across all 7 form factors + 1.3x font scale
    // ------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w411dp-h891dp-420dpi")
    fun phonePortrait411x891TimelineSelectedNoInlineBar() {
        surface {
            TimelineFixture(
                selectedClipId = "t0c0",
                showInlineSelectionBar = false,
                formFactor = StudioFormFactor.STANDARD_PORTRAIT,
            )
        }
        capture("task013a_phone_portrait_411x891_timeline_selected_no_inline_bar")
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-320dpi")
    fun compact320x640TimelineAndViewport() {
        surface {
            TimelineAndViewportFixture(
                compactChrome = false,
                formFactor = StudioFormFactor.COMPACT_PORTRAIT,
                layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
            )
        }
        capture("task013a_compact_320x640_timeline_and_viewport")
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-420dpi")
    fun phoneLandscape891x411TimelineViewport() {
        surface {
            TimelineAndViewportFixture(
                compactChrome = true,
                formFactor = StudioFormFactor.PHONE_LANDSCAPE,
                layoutMode = StudioLayoutMode.COMPACT_LANDSCAPE,
            )
        }
        capture("task013a_phone_landscape_891x411_timeline_viewport")
    }

    @Test
    @Config(qualifiers = "w673dp-h841dp-420dpi")
    fun foldable673x841TimelineViewport() {
        surface {
            TimelineAndViewportFixture(
                formFactor = StudioFormFactor.FOLDABLE_UNFOLDED,
                layoutMode = StudioLayoutMode.MEDIUM_FOLDABLE,
            )
        }
        capture("task013a_foldable_673x841_timeline_viewport")
    }

    @Test
    @Config(qualifiers = "w600dp-h960dp-420dpi")
    fun tablet7Inch600x960TimelineAndViewport() {
        surface {
            TimelineAndViewportFixture(
                formFactor = StudioFormFactor.FOLDABLE_UNFOLDED,
                layoutMode = StudioLayoutMode.MEDIUM_FOLDABLE,
            )
        }
        capture("task013a_tablet7_600x960_timeline_and_viewport")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-420dpi")
    fun tablet1280x800TimelineViewport() {
        surface {
            TimelineAndViewportFixture(
                trackCount = 4,
                formFactor = StudioFormFactor.TABLET_LANDSCAPE,
                layoutMode = StudioLayoutMode.EXPANDED_DESKTOP,
            )
        }
        capture("task013a_tablet_1280x800_timeline_viewport")
    }

    @Test
    @Config(qualifiers = "w1440dp-h900dp-land-420dpi")
    fun desktop1440x900TimelineViewport() {
        surface {
            TimelineAndViewportFixture(
                trackCount = 4,
                formFactor = StudioFormFactor.DESKTOP_EXPANDED,
                layoutMode = StudioLayoutMode.EXPANDED_DESKTOP,
            )
        }
        capture("task013a_desktop_1440x900_timeline_viewport")
    }

    @Test
    fun phonePortraitFontScale13xTimeline() {
        surface(fontScale = 1.3f) {
            TimelineFixture(
                selectedClipId = "t0c0",
                formFactor = StudioFormFactor.STANDARD_PORTRAIT,
            )
        }
        capture("task013a_phone_portrait_fontscale_1_3x_timeline")
    }

    // ------------------------------------------------------------------
    // 9-10: Multi-track header scroll sync + beat-marker z-order
    // ------------------------------------------------------------------

    @Test
    fun multitrack6TracksHeadersScrolled() {
        surface {
            Box(Modifier.fillMaxSize()) {
                TimelineFixture(
                    trackCount = 6,
                    modifier = Modifier.fillMaxWidth().height(380.dp),
                )
            }
        }
        // Scroll the header column and the tracks canvas in lockstep.
        composeRule.onNodeWithTag("timeline_tracks_row").performTouchInput {
            down(Offset(60f, height * 0.8f))
            repeat(5) { moveBy(Offset(0f, -20f), delayMillis = 300) }
            up()
        }
        composeRule.onNodeWithTag("timeline_tracks_row").performTouchInput {
            down(Offset(width * 0.8f, height * 0.8f))
            repeat(5) { moveBy(Offset(0f, -20f), delayMillis = 300) }
            up()
        }
        composeRule.waitForIdle()
        capture("task013a_multitrack_6tracks_headers_scrolled")
    }

    @Test
    fun beatMarkersVisibleAboveTracks() {
        surface {
            TimelineFixture(
                selectedClipId = "t0c0",
                beatMarkersUs = listOf(1_000_000L, 2_500_000L, 4_000_000L, 6_500_000L, 8_000_000L, 11_000_000L),
                showBeatMarkers = true,
            )
        }
        capture("task013a_beat_markers_visible_above_tracks")
    }

    // ------------------------------------------------------------------
    // 11-13: Viewport gizmo (rotated CCW + axis lock), safe zones, A/B split
    // ------------------------------------------------------------------

    @Test
    fun viewportGizmoRotatedCcwAndAxisLock() {
        val axisLocks = mutableListOf<AxisLock>()
        surface {
            ViewportFixture(Modifier.fillMaxSize()) {
                GizmoFixture(onAxisLockChanged = { axisLocks += it })
            }
        }
        composeRule.onNodeWithTag("gizmo_fixture").performTouchInput {
            down(Offset(width * 0.3f, height * 0.5f))
            moveBy(Offset(80f, 2f))
            up()
        }
        composeRule.waitForIdle()
        assertTrue(
            "expected a magnetic X axis lock during the body drag, got $axisLocks",
            AxisLock.LOCKED_X in axisLocks,
        )
        capture("task013a_viewport_gizmo_rotated_ccw_and_axis_lock")
    }

    @Test
    fun viewportSafeZoneReelsNoCornerDoubleShade() {
        surface {
            ViewportFixture(Modifier.fillMaxSize()) {
                SafeZoneOverlay(
                    preset = SafeZonePreset.REELS_TIKTOK_9_16,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        capture("task013a_viewport_safezone_reels_no_corner_doubleshade")
    }

    @Test
    fun viewportAbSplit25PctFullStrip() {
        surface {
            ViewportFixture(Modifier.fillMaxSize()) {
                ViewerSplitOverlay(
                    onSplitFractionChanged = {},
                    initialFraction = 0.25f,
                )
            }
        }
        capture("task013a_viewport_ab_split_25pct_fullstrip")
    }
}
