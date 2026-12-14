package com.kinetix3d.ui.screenshots

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.kinetix3d.model.Easing
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.TrackType
import com.kinetix3d.ui.CurveParamTarget
import com.kinetix3d.ui.CurveTargetKind
import com.kinetix3d.ui.CurveValueBounds
import com.kinetix3d.ui.DualModeGraphEditor
import com.kinetix3d.ui.StudioCurveEditorHost
import com.kinetix3d.ui.StudioFormFactor
import com.kinetix3d.ui.TimelineClipUi
import com.kinetix3d.ui.TimelinePanel
import com.kinetix3d.ui.TimelineProjectUi
import com.kinetix3d.ui.TimelineTrackUi
import com.kinetix3d.ui.demoProjectState
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.StudioThemeId
import com.kinetix3d.ui.timeline.TimelineTrackHeaderRail
import com.kinetix3d.ui.timeline.TimelineTransportBar
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentHashMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * TASK-013C WS-3 Tier-1 Roborazzi coverage: 11 real-composable task013c_*
 * goldens plus 5 non-golden Compose semantics/ultra-compact contract tests.
 * Every fixture is deterministic pure Compose (no SurfaceView / Filament /
 * MediaCodec), so the goldens render identically on a plain JVM.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task013cTimelineRoborazziTest {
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
        content: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit,
    ) {
        composeRule.setContent {
            ScreenshotSurface(themeId = themeId, fontScale = fontScale, content = content)
        }
    }

    private fun clip(
        id: String,
        label: String,
        startUs: Long,
        durationUs: Long,
        color: Color = Color(0xFF5E9EFF),
        isVideo: Boolean = true,
        keyframeOffsetsUs: List<Long> = emptyList(),
        isLinkedAudioVideo: Boolean = false,
        speedBadge: String? = null,
        isAudioMuted: Boolean = false,
    ): TimelineClipUi =
        TimelineClipUi(
            id = id,
            label = label,
            startUs = startUs,
            durationUs = durationUs,
            color = color,
            isVideo = isVideo,
            keyframeOffsetsUs = keyframeOffsetsUs,
            isLinkedAudioVideo = isLinkedAudioVideo,
            speedBadge = speedBadge,
            isAudioMuted = isAudioMuted,
        )

    private fun project(
        trackCount: Int = 3,
        emptyClips: Boolean = false,
        mutedTrack: Boolean = false,
        soloTrack: Boolean = false,
        lockedTrack: Boolean = false,
        shyTrack: Boolean = false,
    ): TimelineProjectUi {
        val second = 1_000_000L
        val tracks =
            List(trackCount) { index ->
                val isAudio = index == trackCount - 1 && trackCount > 1
                val clips =
                    if (emptyClips) {
                        emptyList()
                    } else {
                        listOf(
                            clip(
                                id = "t${index}c0",
                                label = if (isAudio) "Music Bed" else "Interview ${index + 1}",
                                startUs = index * second,
                                durationUs = 6 * second,
                                color = if (isAudio) Color(0xFF4F8F7A) else Color(0xFF5E9EFF),
                                isVideo = !isAudio,
                                keyframeOffsetsUs = listOf(1 * second, 3 * second),
                                isLinkedAudioVideo = index == 0,
                                speedBadge = if (index == 0) "2x" else null,
                                isAudioMuted = index == 0,
                            ),
                            clip(
                                id = "t${index}c1",
                                label = "B-Roll ${index + 1}",
                                startUs = 9 * second,
                                durationUs = 4 * second,
                                color = Color(0xFF7A6FA8),
                                isVideo = !isAudio,
                            ),
                        )
                    }
                TimelineTrackUi(
                    name = if (isAudio) "A1" else "V${trackCount - index}",
                    type = if (isAudio) "AUDIO" else "VIDEO",
                    clips = clips,
                    trackId = if (isAudio) "A1" else "V${trackCount - index}",
                    isMuted = mutedTrack && index == 0,
                    isSolo = soloTrack && index == 0,
                    isLocked = lockedTrack && index == 0,
                    isShy = shyTrack && index == 1,
                )
            }
        return TimelineProjectUi(name = "Task 013C Timeline", durationUs = 24 * second, tracks = tracks, fps = 60.0)
    }

    @Composable
    private fun TimelineFixture(
        timelineProject: TimelineProjectUi,
        selectedClipId: String? = null,
        compactChrome: Boolean = false,
        formFactor: StudioFormFactor = StudioFormFactor.STANDARD_PORTRAIT,
        playheadUs: Long = 3_500_000L,
        onAddTrack: ((TrackType) -> Unit)? = null,
        modifier: Modifier = Modifier,
    ) {
        TimelinePanel(
            project = timelineProject,
            playheadUsProvider = { playheadUs },
            onPlayheadChange = {},
            isPlaying = false,
            onPlayingChange = {},
            selectedClipId = selectedClipId,
            onSelectClip = {},
            compactChrome = compactChrome,
            formFactor = formFactor,
            onAddTrack = onAddTrack,
            modifier = modifier,
        )
    }

    // ------------------------------------------------------------------
    // 11 real-composable task013c_* goldens
    // ------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w393dp-h851dp-420dpi")
    fun task013cTimelineObsidianSelectedClip() {
        surface(StudioThemeId.OBSIDIAN_PRO) {
            TimelineFixture(project(), selectedClipId = "t0c0", modifier = Modifier.fillMaxSize())
        }
        capture("task013c_timeline_obsidian_selected_clip")
    }

    @Test
    @Config(qualifiers = "w393dp-h851dp-420dpi")
    fun task013cTimelineGraphiteMultitrackStates() {
        surface(StudioThemeId.GRAPHITE_MONO) {
            TimelineFixture(
                project(trackCount = 4, mutedTrack = true, soloTrack = true, lockedTrack = true, shyTrack = true),
                selectedClipId = "t0c0",
                modifier = Modifier.fillMaxSize(),
            )
        }
        capture("task013c_timeline_graphite_multitrack_states")
    }

    @Test
    @Config(qualifiers = "w393dp-h851dp-420dpi")
    fun task013cTimelineTungstenZoomedRuler() {
        surface(StudioThemeId.CINEMA_TUNGSTEN) {
            TimelineFixture(project(), selectedClipId = "t0c0", modifier = Modifier.fillMaxSize())
        }
        repeat(7) {
            composeRule.onNodeWithTag("timeline_zoom_in").performScrollTo().performClick()
            composeRule.waitForIdle()
        }
        capture("task013c_timeline_tungsten_zoomed_ruler")
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-420dpi")
    fun task013cTimelineCompact320Font15() {
        surface(StudioThemeId.OBSIDIAN_PRO, fontScale = 1.5f) {
            Box(Modifier.fillMaxWidth().height(220.dp)) {
                TimelineFixture(
                    project(trackCount = 3),
                    selectedClipId = "t0c0",
                    compactChrome = true,
                    formFactor = StudioFormFactor.COMPACT_PORTRAIT,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        capture("task013c_timeline_compact_320_font15")
    }

    @Test
    @Config(qualifiers = "w393dp-h851dp-420dpi")
    fun task013cTimelineEmptyCtaObsidian() {
        surface(StudioThemeId.OBSIDIAN_PRO) {
            TimelineFixture(project(trackCount = 2, emptyClips = true), modifier = Modifier.fillMaxSize())
        }
        capture("task013c_timeline_empty_cta_obsidian")
    }

    @Test
    @Config(qualifiers = "w851dp-h393dp-land-420dpi")
    fun task013cTimelineLandscapeCompactChrome() {
        surface(StudioThemeId.OBSIDIAN_PRO) {
            TimelineFixture(
                project(trackCount = 3),
                selectedClipId = "t0c0",
                compactChrome = true,
                formFactor = StudioFormFactor.PHONE_LANDSCAPE,
                modifier = Modifier.fillMaxSize(),
            )
        }
        capture("task013c_timeline_landscape_compact_chrome")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-420dpi")
    fun task013cTimelineTabletExpandedRail() {
        surface(StudioThemeId.GRAPHITE_MONO) {
            TimelineFixture(
                project(trackCount = 4),
                selectedClipId = "t0c0",
                formFactor = StudioFormFactor.TABLET_LANDSCAPE,
                modifier = Modifier.fillMaxSize(),
            )
        }
        capture("task013c_timeline_tablet_expanded_rail")
    }

    @Test
    @Config(qualifiers = "w393dp-h851dp-420dpi")
    fun task013cTimelineContextualMutedDisabledSplit() {
        surface(StudioThemeId.OBSIDIAN_PRO) {
            TimelineFixture(
                project(trackCount = 3),
                selectedClipId = "t0c0",
                playheadUs = 20_000_000L,
                modifier = Modifier.fillMaxSize(),
            )
        }
        capture("task013c_timeline_contextual_muted_disabled_split")
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-420dpi")
    fun task013cAddTrackPicker360Dp() {
        surface(StudioThemeId.OBSIDIAN_PRO) {
            TimelineFixture(
                project(trackCount = 3),
                compactChrome = true,
                formFactor = StudioFormFactor.STANDARD_PORTRAIT,
                onAddTrack = {},
                modifier = Modifier.fillMaxSize(),
            )
        }
        composeRule.onNodeWithTag("timeline_add_track").performScrollTo().performClick()
        composeRule.waitForIdle()
        capture("task013c_add_track_picker_360dp")
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-420dpi")
    fun task013cTrackOptionsDeletePopover360Dp() {
        surface(StudioThemeId.OBSIDIAN_PRO) {
            TimelineFixture(
                project(trackCount = 3, lockedTrack = true),
                compactChrome = true,
                formFactor = StudioFormFactor.STANDARD_PORTRAIT,
                modifier = Modifier.fillMaxSize(),
            )
        }
        composeRule.onNodeWithTag("track_header_V3").performScrollTo().performClick()
        composeRule.waitForIdle()
        capture("task013c_track_options_delete_popover_360dp")
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-420dpi")
    fun task013cCurveEditorAllKeyframes360Dp() {
        val targets =
            listOf(
                CurveParamTarget(
                    "blur", "radius", "Blur · radius", CurveTargetKind.NODE_PARAM, CurveValueBounds(0f, 0.5f), 3,
                ),
                CurveParamTarget(
                    "V1", "audio.volumeDb", "Audio · Volume", CurveTargetKind.AUDIO_CHANNEL,
                    CurveValueBounds(-96f, 12f), 2,
                ),
                CurveParamTarget(
                    "V1", "posX", "Position X", CurveTargetKind.TRANSFORM_CHANNEL, CurveValueBounds(-1f, 1f), 0,
                ),
            )
        surface(StudioThemeId.OBSIDIAN_PRO) {
            DualModeGraphEditor(
                modifier = Modifier.fillMaxSize(),
                paramOptions = targets,
                selectedParam = targets.first(),
                onSelectParam = {},
                keyframedOnly = true,
                onToggleKeyframedOnly = {},
                curve =
                    KeyframeCurve(
                        listOf(
                            Keyframe(0L, 0.1f, Easing.Linear),
                            Keyframe(500_000L, 0.4f, Easing.CubicBezier(0.42f, 0f, 0.58f, 1f)),
                            Keyframe(1_000_000L, 0.2f, Easing.Linear),
                        ),
                    ),
            )
        }
        capture("task013c_curve_editor_all_keyframes_360dp")
    }

    // ------------------------------------------------------------------
    // 5 non-golden Compose semantics / ultra-compact contract tests
    // ------------------------------------------------------------------

    @Test
    fun collapsedTrackRailExposesDynamicTalkBackState() {
        surface {
            TimelineTrackHeaderRail(
                tracks =
                    listOf(
                        TimelineTrackUi("V1", "VIDEO", emptyList(), trackId = "V1", isMuted = true),
                        TimelineTrackUi("V2", "VIDEO", emptyList(), trackId = "V2", isSolo = true),
                        TimelineTrackUi("A1", "AUDIO", emptyList(), trackId = "A1"),
                    ),
                trackHeight = 44.dp,
                headerWidth = 44.dp,
                verticalScrollState = rememberScrollState(),
                formFactor = StudioFormFactor.COMPACT_PORTRAIT,
                isTrackLockedProvider = { it == "V1" },
                isTrackShyProvider = { it == "A1" },
            )
        }
        composeRule.onNodeWithContentDescription("V1 track options, muted, locked").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("V2 track options, soloed").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("A1 track options, hidden").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("V1 track options").assertDoesNotExist()
    }

    @Test
    fun narrowWidthsKeepTransportAndContextBarUnclipped() {
        var containerWidth by mutableStateOf(320.dp)
        var fontScale by mutableStateOf(1.3f)
        composeRule.setContent {
            ScreenshotSurface(themeId = StudioThemeId.OBSIDIAN_PRO, fontScale = fontScale) {
                Box(Modifier.width(containerWidth).height(640.dp).testTag("bounds_container")) {
                    TimelinePanel(
                        project = project(trackCount = 2),
                        playheadUsProvider = { 3_500_000L },
                        onPlayheadChange = {},
                        isPlaying = false,
                        onPlayingChange = {},
                        selectedClipId = "t0c0",
                        onSelectClip = {},
                        formFactor = StudioFormFactor.COMPACT_PORTRAIT,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        val density = composeRule.density.density
        for ((width, scale) in listOf(320.dp to 1.3f, 320.dp to 1.5f, 360.dp to 1.5f)) {
            containerWidth = width
            fontScale = scale
            composeRule.waitForIdle()
            val containerRight = composeRule.onNodeWithTag("bounds_container").fetchSemanticsNode().boundsInRoot.right
            for (tag in listOf("timeline_zoom_out", "timeline_zoom_in", "timeline_zoom_fit")) {
                val node = composeRule.onNodeWithTag(tag)
                node.assertIsDisplayed()
                node.assertWidthIsAtLeast(44.dp)
                node.assertHeightIsAtLeast(44.dp)
                assertTrue(
                    "$tag clipped at ${width.value}dp/$scale",
                    node.fetchSemanticsNode().boundsInRoot.right <= containerRight + 1f,
                )
            }
            val badge = composeRule.onNodeWithTag("timeline_timecode_badge")
            badge.assertIsDisplayed()
            assertTrue(
                "timecode badge taller than 36.dp at ${width.value}dp/$scale",
                badge.fetchSemanticsNode().boundsInRoot.height <= 36f * density + 1f,
            )
            assertTrue(badge.fetchSemanticsNode().boundsInRoot.right <= containerRight + 1f)
            composeRule.onNodeWithTag("contextual_clip_bar").assertIsDisplayed()
            val dismiss = composeRule.onNodeWithContentDescription("Dismiss selection")
            dismiss.assertWidthIsAtLeast(44.dp)
            dismiss.assertHeightIsAtLeast(44.dp)
        }
    }

    @Test
    fun fortyClipsCapCustomAccessibilityActionsAt32() {
        val second = 1_000_000L
        val clips = List(40) { index -> clip("c$index", "Clip $index", index * second, 900_000L) }
        val timelineProject =
            TimelineProjectUi(
                name = "40 clips",
                durationUs = 60 * second,
                tracks = listOf(TimelineTrackUi("V1", "VIDEO", clips, trackId = "V1")),
            )
        surface {
            Box(Modifier.fillMaxSize()) {
                TimelinePanel(
                    project = timelineProject,
                    playheadUsProvider = { 0L },
                    onPlayheadChange = {},
                    isPlaying = false,
                    onPlayingChange = {},
                    selectedClipId = "c0",
                    onSelectClip = {},
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        val actions =
            composeRule
                .onNodeWithTag("timeline_tracks_canvas")
                .fetchSemanticsNode()
                .config[SemanticsActions.CustomActions]
        assertTrue("expected at least one clip action", actions.isNotEmpty())
        assertTrue("custom actions must be <= 32, was ${actions.size}", actions.size <= 32)
    }

    @Test
    fun addTrackPickerAndDeleteTrackCallbacksStayReachable() {
        val added = mutableListOf<TrackType>()
        val deleted = mutableListOf<String>()
        surface {
            Column {
                TimelineTransportBar(
                    isPlaying = false,
                    onPlayingChange = {},
                    playheadUsProvider = { 0L },
                    durationUs = 10_000_000L,
                    onPlayheadChange = {},
                    pxPerSecond = 72f,
                    onZoomTo = {},
                    onZoomFit = {},
                    onAddTrack = { added += it },
                )
                TimelineTrackHeaderRail(
                    tracks =
                        listOf(
                            TimelineTrackUi("V1", "VIDEO", emptyList(), trackId = "locked"),
                            TimelineTrackUi("V2", "VIDEO", emptyList(), trackId = "free"),
                        ),
                    trackHeight = 44.dp,
                    headerWidth = 56.dp,
                    verticalScrollState = rememberScrollState(),
                    formFactor = StudioFormFactor.COMPACT_PORTRAIT,
                    isTrackLockedProvider = { it == "locked" },
                    onDeleteTrack = { deleted += it },
                )
                TimelineTrackHeaderRail(
                    tracks = listOf(TimelineTrackUi("Only", "VIDEO", emptyList(), trackId = "last")),
                    trackHeight = 44.dp,
                    headerWidth = 56.dp,
                    verticalScrollState = rememberScrollState(),
                    formFactor = StudioFormFactor.COMPACT_PORTRAIT,
                    onDeleteTrack = { deleted += it },
                )
            }
        }
        composeRule.onNodeWithTag("timeline_add_track").performScrollTo().performClick()
        composeRule.onNodeWithTag("timeline_add_video_track").performClick()
        composeRule.onNodeWithTag("timeline_add_track").performScrollTo().performClick()
        composeRule.onNodeWithTag("timeline_add_audio_track").performClick()
        assertEquals(listOf(TrackType.VIDEO, TrackType.AUDIO), added)
        composeRule.onNodeWithTag("track_header_locked").performClick()
        composeRule.onNodeWithText("Delete Track (Locked)").assertExists()
        composeRule.onNodeWithTag("track_delete_locked").performClick()
        composeRule.onNodeWithTag("track_header_last").performClick()
        composeRule.onNodeWithText("Delete Track (Last)").assertExists()
        composeRule.onNodeWithTag("track_delete_last").performClick()
        assertEquals(listOf("locked", "last"), deleted)
    }

    @Test
    fun curveEditorPreservesZeroKeyframeSelectionAndFiltersEmptyState() {
        val holder = StudioStateHolder(initialProject = demoProjectState())
        holder.selectedClipIdState.value = "Winter Olympics"
        var graph by mutableStateOf(fxGraph(radiusKeyframes = 3))
        composeRule.setContent {
            ScreenshotSurface(themeId = StudioThemeId.OBSIDIAN_PRO) {
                StudioCurveEditorHost(
                    modifier = Modifier.fillMaxSize(),
                    holder = holder,
                    effectiveNodeGraph = graph,
                    activeClipProvider = { null },
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals("Blur · radius", holder.selectedCurveParamState.value?.label)
        composeRule.onNodeWithText("Position X").performClick()
        composeRule.waitForIdle()
        assertEquals("Position X", holder.selectedCurveParamState.value?.label)
        // Auto-selection must NOT snap the explicit 0-keyframe chip back to a keyframed channel.
        composeRule.waitForIdle()
        assertEquals("Position X", holder.selectedCurveParamState.value?.label)
        // Empty the graph, then toggle Keyframed Only -> filtered empty state.
        graph = emptyFxGraph()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("curve_keyframed_filter_chip").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText("No keyframes on this clip yet. Switch to All Keyframes", substring = true)
            .assertIsDisplayed()
        composeRule.onNodeWithTag("curve_key_toggle").assertIsNotEnabled()
    }

    private fun fxGraph(radiusKeyframes: Int): NodeGraph {
        val entries = linkedMapOf<String, GraphNode>()
        entries[NodeSchemaIds.GROUP_INPUT] = GraphNode(NodeSchemaIds.GROUP_INPUT, NodeSchemaIds.GROUP_INPUT)
        entries["blur"] =
            GraphNode(
                nodeId = "blur",
                schemaId = "kinetix.blur",
                params =
                    persistentMapOf(
                        "radius" to
                            ParamChannel.animated(
                                KeyframeCurve(
                                    (0 until radiusKeyframes).map { index ->
                                        Keyframe(index * 100_000L, index * 0.1f, Easing.Linear)
                                    },
                                ),
                            ),
                    ),
            )
        entries[NodeSchemaIds.GROUP_OUTPUT] = GraphNode(NodeSchemaIds.GROUP_OUTPUT, NodeSchemaIds.GROUP_OUTPUT)
        return NodeGraph(nodes = entries.toPersistentHashMap())
    }

    private fun emptyFxGraph(): NodeGraph {
        val entries = linkedMapOf<String, GraphNode>()
        entries[NodeSchemaIds.GROUP_INPUT] = GraphNode(NodeSchemaIds.GROUP_INPUT, NodeSchemaIds.GROUP_INPUT)
        entries[NodeSchemaIds.GROUP_OUTPUT] = GraphNode(NodeSchemaIds.GROUP_OUTPUT, NodeSchemaIds.GROUP_OUTPUT)
        return NodeGraph(nodes = entries.toPersistentHashMap())
    }
}
