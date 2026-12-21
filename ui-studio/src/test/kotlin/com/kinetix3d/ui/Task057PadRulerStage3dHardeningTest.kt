package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.model.TransientMutationManager
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.timeline.TimelineRulerAndPlayhead
import com.kinetix3d.ui.timeline.effectiveRulerBandHeight
import com.kinetix3d.ui.timeline.filterNonOverlappingTickLabels
import com.kinetix3d.ui.timeline.scaledRulerTickStyle
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val STAGE_DESC = "3D stage viewport, drag to orbit, pinch to zoom"
private const val PAD_DESC = "Planar trackpad, drag to adjust, two fingers for fine control"

private fun timelineProject(): TimelineProjectUi =
    TimelineProjectUi(
        name = "Task057",
        durationUs = 12_000_000L,
        tracks =
            listOf(
                TimelineTrackUi(
                    name = "V1",
                    type = "VIDEO",
                    clips =
                        listOf(
                            TimelineClipUi(
                                id = "v1a",
                                label = "Interview",
                                startUs = 0L,
                                durationUs = 4_000_000L,
                                color = Color(0xFF5E9EFF),
                                isVideo = true,
                            ),
                        ),
                ),
            ),
    )

@Composable
private fun RulerFixture(
    durationUs: Long = 10_000_000L,
    widthPx: Float = 600f,
    playheadUs: Long = 5_000_000L,
    rulerHeight: Dp = 36.dp,
    rulerTouchHeight: Dp = 44.dp,
    fontScale: Float? = null,
    liveZoom: Float = 1f,
    livePivot: Float = 0f,
    beatSnapEnabled: Boolean = false,
    beatMarkersUs: List<Long> = emptyList(),
    onPlayheadChange: (Long) -> Unit = {},
    onScrubStart: () -> Unit = {},
    onScrubEnd: () -> Unit = {},
) {
    val ruler: @Composable () -> Unit = {
        TimelineRulerAndPlayhead(
            playheadUsProvider = { playheadUs },
            durationUs = durationUs,
            timelineWidthPx = widthPx,
            scrollPxProvider = { 0 },
            inPointUs = 0L,
            outPointUs = 0L,
            markers = emptyList(),
            rulerHeight = rulerHeight,
            rulerTouchHeight = rulerTouchHeight,
            onPlayheadChange = onPlayheadChange,
            pxPerSecond = 72f,
            onScrubStart = onScrubStart,
            onScrubEnd = onScrubEnd,
            beatSnapEnabled = beatSnapEnabled,
            beatMarkersUs = beatMarkersUs,
            liveZoomFactorProvider = { liveZoom },
            liveZoomPivotOffsetPxProvider = { livePivot },
            modifier = Modifier.fillMaxWidth(),
        )
    }
    KinetixTheme {
        val scale = fontScale
        if (scale != null) {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                ruler()
            }
        } else {
            ruler()
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task057PadRulerStage3dHardeningTest {
    @get:Rule
    val rule = createComposeRule()

    // ------------------------------------------------------------------
    // OmniPlanarPad
    // ------------------------------------------------------------------

    private fun padStateDescription(): String =
        rule.onNodeWithTag("omni_planar_pad").fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    @Test
    fun `pad exposes content description and free drag state description`() {
        rule.setContent {
            KinetixTheme {
                OmniPlanarPad(x = 0f, y = 0f, modifier = Modifier.fillMaxSize())
            }
        }
        rule
            .onNodeWithTag("omni_planar_pad")
            .assertContentDescriptionEquals(PAD_DESC)
            .assert(hasStateDescription("Free drag"))
    }

    @Test
    fun `pad non finite seed falls back without emitting non finite values`() {
        val readouts = mutableListOf<Pair<Float, Float>>()
        val deltas = mutableListOf<Pair<Float, Float>>()
        rule.setContent {
            KinetixTheme {
                OmniPlanarPad(
                    x = 0f,
                    y = 0f,
                    modifier = Modifier.fillMaxSize(),
                    seedProvider = { Float.NaN to Float.POSITIVE_INFINITY },
                    onDelta = { dx, dy, _ -> deltas += dx to dy },
                    onLiveReadout = { dx, dy -> readouts += dx to dy },
                )
            }
        }
        rule.onNodeWithTag("omni_planar_pad").performTouchInput {
            down(center)
            moveBy(Offset(40f, 30f))
            up()
        }
        rule.waitForIdle()
        assertTrue(readouts.isNotEmpty())
        assertTrue(readouts.all { it.first.isFinite() && it.second.isFinite() })
        assertTrue(deltas.all { it.first.isFinite() && it.second.isFinite() })
    }

    @Test
    fun `pad non finite canvas zoom and delta scale are sanitized`() {
        val readouts = mutableListOf<Pair<Float, Float>>()
        rule.setContent {
            KinetixTheme {
                OmniPlanarPad(
                    x = 0f,
                    y = 0f,
                    modifier = Modifier.fillMaxSize(),
                    canvasZoom = Float.NaN,
                    deltaScale = Float.POSITIVE_INFINITY,
                    onLiveReadout = { dx, dy -> readouts += dx to dy },
                )
            }
        }
        rule.onNodeWithTag("omni_planar_pad").performTouchInput {
            down(center)
            moveBy(Offset(40f, 30f))
            up()
        }
        rule.waitForIdle()
        assertTrue(readouts.isNotEmpty())
        assertTrue(readouts.all { it.first.isFinite() && it.second.isFinite() })
    }

    @Test
    fun `pad vernier and axis lock state descriptions transition while pointers are held`() {
        val locks = mutableListOf<AxisLock>()
        rule.setContent {
            KinetixTheme {
                OmniPlanarPad(
                    x = 0f,
                    y = 0f,
                    modifier = Modifier.fillMaxSize(),
                    onAxisLockChanged = { locks += it },
                )
            }
        }
        val pad = rule.onNodeWithTag("omni_planar_pad")
        pad.performTouchInput {
            down(center)
            moveBy(Offset(120f, 0f))
        }
        rule.waitForIdle()
        assertEquals("Locked X", padStateDescription())
        pad.performTouchInput {
            down(1, center + Offset(0f, 12f))
            updatePointerTo(0, center + Offset(160f, 0f))
            updatePointerTo(1, center + Offset(160f, 12f))
            move()
        }
        rule.waitForIdle()
        assertEquals("Vernier locked X", padStateDescription())
        pad.performTouchInput { up(1) }
        rule.waitForIdle()
        assertEquals("Locked X", padStateDescription())
        pad.performTouchInput { up(0) }
        rule.waitForIdle()
        assertEquals("Free drag", padStateDescription())
        assertEquals(AxisLock.NONE, locks.last())
    }

    @Test
    fun `pad tiny size renders without crash`() {
        rule.setContent {
            KinetixTheme {
                Box(Modifier.size(2.dp)) {
                    OmniPlanarPad(x = 0f, y = 0f, modifier = Modifier.fillMaxSize())
                }
            }
        }
        rule.onNodeWithTag("omni_planar_pad").assertExists()
    }

    @Test
    fun `pad non finite x y props never propagate non finite overrides`() {
        val manager = TransientMutationManager()
        val readouts = mutableListOf<Pair<Float, Float>>()
        rule.setContent {
            KinetixTheme {
                OmniPlanarPad(
                    x = Float.NaN,
                    y = Float.POSITIVE_INFINITY,
                    modifier = Modifier.fillMaxSize(),
                    targetId = "clip-a",
                    transientMutationManager = manager,
                    onLiveReadout = { dx, dy -> readouts += dx to dy },
                )
            }
        }
        rule.onNodeWithTag("omni_planar_pad").performTouchInput {
            down(center)
            moveBy(Offset(50f, 40f))
            up()
        }
        rule.waitForIdle()
        assertTrue(
            manager
                .snapshot()
                .asMap()
                .values
                .all { it.isFinite() },
        )
        assertTrue(readouts.all { it.first.isFinite() && it.second.isFinite() })
    }

    @Test
    fun `pad gesture end fires on single tap with empty target id`() {
        var ends = 0
        rule.setContent {
            KinetixTheme {
                OmniPlanarPad(
                    x = 0f,
                    y = 0f,
                    modifier = Modifier.fillMaxSize(),
                    onGestureEnd = { ends++ },
                )
            }
        }
        rule.onNodeWithTag("omni_planar_pad").performTouchInput {
            down(center)
            up()
        }
        rule.waitForIdle()
        assertEquals(1, ends)
    }

    // ------------------------------------------------------------------
    // TimelineRulerAndPlayhead
    // ------------------------------------------------------------------

    @Test
    fun `ruler zero and negative duration render and scrub safely`() {
        var duration by mutableStateOf(0L)
        var starts = 0
        var ends = 0
        val changes = mutableListOf<Long>()
        rule.setContent {
            RulerFixture(
                durationUs = duration,
                onPlayheadChange = { changes += it },
                onScrubStart = { starts++ },
                onScrubEnd = { ends++ },
            )
        }
        val node = rule.onNodeWithTag("timeline_ruler")
        node.performTouchInput {
            down(center)
            moveBy(Offset(40f, 0f))
            up()
        }
        rule.runOnIdle { duration = -500L }
        node.performTouchInput {
            down(center)
            moveBy(Offset(40f, 0f))
            up()
        }
        rule.waitForIdle()
        assertEquals(0, starts)
        assertEquals(0, ends)
        assertTrue(changes.isEmpty())
    }

    @Test
    fun `ruler zero and negative width render and scrub safely`() {
        var width by mutableStateOf(0f)
        var starts = 0
        rule.setContent {
            RulerFixture(widthPx = width, onScrubStart = { starts++ })
        }
        val node = rule.onNodeWithTag("timeline_ruler")
        node.performTouchInput {
            down(center)
            moveBy(Offset(40f, 0f))
            up()
        }
        rule.runOnIdle { width = -100f }
        node.performTouchInput {
            down(center)
            moveBy(Offset(40f, 0f))
            up()
        }
        rule.waitForIdle()
        assertEquals(0, starts)
    }

    @Test
    fun `ruler non finite zoom pivot and width never poison draw or cap`() {
        var zoom by mutableStateOf(Float.NaN)
        var pivot by mutableStateOf(Float.POSITIVE_INFINITY)
        var width by mutableStateOf(600f)
        rule.setContent {
            RulerFixture(widthPx = width, liveZoom = zoom, livePivot = pivot)
        }
        rule.onNodeWithTag("timeline_ruler").assertExists()
        rule.runOnIdle {
            zoom = 1f
            pivot = 0f
            width = Float.NaN
        }
        rule.waitForIdle()
        rule.onNodeWithTag("timeline_ruler").assertExists()
        rule.runOnIdle { width = Float.POSITIVE_INFINITY }
        rule.waitForIdle()
        rule.onNodeWithTag("timeline_ruler").assertExists()
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun `ruler renders at 320dp with font scale 2 and filters clipped edge labels`() {
        rule.setContent { RulerFixture(fontScale = 2f, widthPx = 300f) }
        rule.onNodeWithTag("timeline_ruler").assertExists()

        // Tick 0 is offset by zeroClearancePx: labels starting left of the viewport are dropped, not clipped.
        assertEquals(listOf(1), filterNonOverlappingTickLabels(listOf(-10f to 40f, 0f to 40f, 38f to 40f), 300f, 4f))
        assertTrue(filterNonOverlappingTickLabels(listOf(0f to 40f), Float.NaN, 4f).isEmpty())
        assertTrue(filterNonOverlappingTickLabels(listOf(0f to 40f), -1f, 4f).isEmpty())
        assertEquals(
            listOf(3),
            filterNonOverlappingTickLabels(
                listOf(Float.NaN to 40f, 0f to Float.NaN, 10f to -5f, 20f to 40f),
                300f,
                4f,
            ),
        )
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-420dpi")
    fun `ruler renders at 360dp with font scale 2 and style boundaries hold`() {
        rule.setContent { RulerFixture(fontScale = 2f, widthPx = 320f) }
        rule.onNodeWithTag("timeline_ruler").assertExists()
        val base = TextStyle(fontSize = 8.sp)
        assertEquals(base, scaledRulerTickStyle(base, 1.5f))
        assertEquals(base, scaledRulerTickStyle(base, 2.0f))
        assertEquals(5.33f, scaledRulerTickStyle(base, 3f).fontSize.value, 0.01f)
        assertEquals(base, scaledRulerTickStyle(base, Float.NaN))
        assertEquals(32.dp, effectiveRulerBandHeight(32.dp, 1.5f))
        assertEquals(32f * (2f / 1.5f), effectiveRulerBandHeight(32.dp, 2f).value, 0.01f)
        assertEquals(43.2f, effectiveRulerBandHeight(32.dp, 3f).value, 0.01f)
        assertEquals(32.dp, effectiveRulerBandHeight(32.dp, Float.NaN))
        assertEquals(24.dp, effectiveRulerBandHeight(16.dp, 2f))
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-420dpi")
    fun `ruler renders in landscape and skips colliding labels`() {
        rule.setContent { RulerFixture(fontScale = 2f, widthPx = 600f) }
        rule.onNodeWithTag("timeline_ruler").assertExists()
        assertEquals(
            listOf(0, 2),
            filterNonOverlappingTickLabels(listOf(0f to 100f, 50f to 100f, 105f to 100f), 640f, 4f),
        )
        assertEquals(listOf(0), filterNonOverlappingTickLabels(listOf(10f to 100f, 110f to 100f), 640f, 4f))
        assertEquals(listOf(0, 1), filterNonOverlappingTickLabels(listOf(0f to 100f, 104f to 100f), 640f, 4f))
    }

    @Test
    @Config(qualifiers = "w840dp-h600dp-420dpi")
    fun `ruler 2x tick style fits the effective band at production 32dp`() {
        var height20 = 0
        var height15 = 0
        var bandPx = 0f
        rule.setContent {
            KinetixTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                    val measurer20 = rememberTextMeasurer()
                    val style = TextStyle(fontSize = 8.sp)
                    height20 = measurer20.measure(AnnotatedString("00:00:00"), style).size.height
                    bandPx = with(LocalDensity.current) { effectiveRulerBandHeight(32.dp, 2f).toPx() }
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                        val measurer15 = rememberTextMeasurer()
                        height15 = measurer15.measure(AnnotatedString("00:00:00"), style).size.height
                    }
                    RulerFixture(fontScale = 2f, rulerHeight = 32.dp, widthPx = 800f)
                }
            }
        }
        rule.waitForIdle()
        assertTrue(height15 > 0)
        assertTrue(height20 > height15, "2.0x label ($height20) must grow past 1.5x ($height15)")
        assertTrue(height20 <= bandPx, "label $height20 must fit band $bandPx")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-160dpi")
    fun `ruler tight height at desktop width is crash safe`() {
        rule.setContent {
            RulerFixture(fontScale = 2f, rulerHeight = 16.dp, rulerTouchHeight = 16.dp, widthPx = 1200f)
        }
        rule.onNodeWithTag("timeline_ruler").assertExists()
        rule.onNodeWithTag("timeline_ruler").performTouchInput {
            down(center)
            moveBy(Offset(60f, 0f))
            up()
        }
        rule.waitForIdle()
    }

    @Test
    fun `ruler default compact targets preserve caller touch height`() {
        rule.setContent {
            KinetixTheme {
                TimelineRulerAndPlayhead(
                    playheadUsProvider = { 0L },
                    durationUs = 10_000_000L,
                    timelineWidthPx = 600f,
                    scrollPxProvider = { 0 },
                    inPointUs = 0L,
                    outPointUs = 0L,
                    markers = emptyList(),
                    rulerHeight = 24.dp,
                    rulerTouchHeight = 32.dp,
                    onPlayheadChange = {},
                    pxPerSecond = 72f,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        val height =
            rule
                .onNodeWithTag("timeline_ruler")
                .fetchSemanticsNode()
                .size.height
        assertEquals(with(rule.density) { 32.dp.roundToPx() }, height)
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-420dpi")
    fun `timeline panel opt in targets and 2x font keep tracks usable`() {
        rule.setContent {
            KinetixTheme(largeTouchTargets = true) {
                Box(Modifier.width(640.dp).height(200.dp)) {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                        TimelinePanel(
                            project = timelineProject(),
                            playheadUsProvider = { 1_000_000L },
                            onPlayheadChange = {},
                            isPlaying = false,
                            onPlayingChange = {},
                            selectedClipId = "v1a",
                            onSelectClip = {},
                            formFactor = StudioFormFactor.PHONE_LANDSCAPE,
                            layoutMode = StudioLayoutMode.COMPACT_LANDSCAPE,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
        rule.onNodeWithTag("timeline_ruler").assertHeightIsAtLeast(48.dp)
        val contextBarTop =
            rule
                .onNodeWithTag("contextual_clip_bar")
                .fetchSemanticsNode()
                .boundsInRoot.top
        val tracksTop =
            rule
                .onNodeWithTag("timeline_tracks_row")
                .fetchSemanticsNode()
                .boundsInRoot.top
        assertTrue(
            contextBarTop - tracksTop >= with(rule.density) { 44.dp.toPx() },
            "tracks visible height ${contextBarTop - tracksTop}px",
        )
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun `timeline panel compact 320dp at 2x with large targets mounts without collapse`() {
        rule.setContent {
            KinetixTheme(largeTouchTargets = true) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                    TimelinePanel(
                        project = timelineProject(),
                        playheadUsProvider = { 0L },
                        onPlayheadChange = {},
                        isPlaying = false,
                        onPlayingChange = {},
                        selectedClipId = null,
                        compactChrome = true,
                        formFactor = StudioFormFactor.COMPACT_PORTRAIT,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        rule.onNodeWithTag("timeline_ruler").assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("timeline_tracks_row").assertExists()
        rule.onNodeWithContentDescription("Collapse track rail").assertExists()
    }

    @Test
    fun `ruler exposes seek semantics and rejects non finite progress`() {
        val events = mutableListOf<String>()
        val seeks = mutableListOf<Long>()
        var duration by mutableStateOf(10_000_000L)
        rule.setContent {
            RulerFixture(
                durationUs = duration,
                playheadUs = 5_000_000L,
                beatSnapEnabled = true,
                beatMarkersUs = listOf(2_000_000L, 5_000_000L),
                onPlayheadChange = { seeks += it },
                onScrubStart = { events += "start" },
                onScrubEnd = { events += "end" },
            )
        }
        val node = rule.onNodeWithTag("timeline_ruler")
        val config = node.fetchSemanticsNode().config
        assertEquals("Timeline ruler", config[SemanticsProperties.ContentDescription].first())
        assertEquals("0:05.0 of 0:10.0", config[SemanticsProperties.StateDescription])
        val range = config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(0.5f, range.current, 0.001f)
        assertEquals(0f, range.range.start, 0f)
        assertEquals(1f, range.range.endInclusive, 0f)

        val setProgress = config[SemanticsActions.SetProgress].action ?: error("missing SetProgress")
        assertFalse(setProgress(Float.NaN))
        assertTrue(events.isEmpty())
        assertTrue(seeks.isEmpty())

        assertTrue(setProgress(0.205f))
        assertEquals(listOf("start", "end"), events)
        assertEquals(listOf(2_000_000L), seeks)

        rule.runOnIdle { duration = 0L }
        node.assertIsNotEnabled()
        val disabled = node.fetchSemanticsNode().config
        assertNull(disabled.getOrNull(SemanticsProperties.ProgressBarRangeInfo))
        assertNull(disabled.getOrNull(SemanticsActions.SetProgress))
        assertEquals("0:00.0", disabled[SemanticsProperties.StateDescription])
    }

    // ------------------------------------------------------------------
    // Stage3DViewportOverlay
    // ------------------------------------------------------------------

    private fun stageNode() = rule.onNodeWithContentDescription(STAGE_DESC)

    private fun stageStateDescription(): String =
        stageNode().fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    private fun stageAction(label: String): Boolean =
        stageNode()
            .fetchSemanticsNode()
            .config[SemanticsActions.CustomActions]
            .first { it.label == label }
            .action()

    @Test
    fun `stage3d custom actions orbit and zoom in dolly mode`() {
        val changed = mutableListOf<Stage3DCamera>()
        rule.setContent {
            KinetixTheme {
                Box(Modifier.size(200.dp)) {
                    Stage3DViewportOverlay(onCameraChanged = { changed += it })
                }
            }
        }
        stageNode().assertContentDescriptionEquals(STAGE_DESC)
        assertEquals("Yaw 0°, pitch 0°, zoom 1.00x", stageStateDescription())

        assertTrue(stageAction("Orbit left"))
        assertEquals(-15f, changed.last().yawDeg, 1e-4f)
        assertEquals("Yaw -15°, pitch 0°, zoom 1.00x", stageStateDescription())

        assertTrue(stageAction("Orbit up"))
        assertEquals(15f, changed.last().pitchDeg, 1e-4f)

        assertTrue(stageAction("Zoom in"))
        assertEquals(0.8f, changed.last().dolly, 1e-4f)
        assertTrue(stageStateDescription().endsWith(", zoom 1.25x"))

        assertTrue(stageAction("Zoom out"))
        assertEquals(1f, changed.last().dolly, 1e-4f)
        assertTrue(stageStateDescription().endsWith(", zoom 1.00x"))
        assertTrue(changed.all { it.yawDeg.isFinite() && it.pitchDeg.isFinite() && it.dolly.isFinite() })
    }

    @Test
    fun `stage3d custom actions adjust fov in fov mode`() {
        val changed = mutableListOf<Stage3DCamera>()
        rule.setContent {
            KinetixTheme {
                Box(Modifier.size(200.dp)) {
                    Stage3DViewportOverlay(fovAdjustmentMode = true, onCameraChanged = { changed += it })
                }
            }
        }
        assertTrue(stageAction("Zoom in"))
        assertEquals(39f, changed.last().fovDeg, 1e-4f)
        assertTrue(stageStateDescription().endsWith(", FOV 39°"))

        assertTrue(stageAction("Zoom out"))
        assertEquals(45f, changed.last().fovDeg, 1e-4f)
        assertTrue(stageStateDescription().endsWith(", FOV 45°"))
        assertTrue(changed.all { it.fovDeg.isFinite() })
    }

    @Test
    fun `stage3d custom action during active drag returns false without mutation`() {
        val changed = mutableListOf<Stage3DCamera>()
        rule.setContent {
            KinetixTheme {
                Box(Modifier.size(200.dp)) {
                    Stage3DViewportOverlay(onCameraChanged = { changed += it })
                }
            }
        }
        stageNode().performTouchInput { down(center) }
        rule.waitForIdle()
        val before = changed.size
        assertFalse(stageAction("Orbit left"))
        assertEquals(before, changed.size)
        stageNode().performTouchInput { up() }
        rule.waitForIdle()
    }

    @Test
    fun `stage3d non finite initial camera renders gizmo without crash`() {
        rule.setContent {
            KinetixTheme {
                Box(Modifier.size(200.dp)) {
                    Stage3DViewportOverlay(
                        initialCamera = Stage3DCamera(yawDeg = Float.NaN, pitchDeg = Float.POSITIVE_INFINITY),
                    )
                }
            }
        }
        stageNode().assertExists()
        assertEquals("Yaw 0°, pitch 0°, zoom 1.00x", stageStateDescription())
        stageNode().performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        rule.waitForIdle()
        assertFalse(stageStateDescription().contains("NaN"))
    }

    @Test
    fun `stage3d compact viewports clamp gizmo without crash`() {
        rule.setContent {
            KinetixTheme {
                Column {
                    Box(Modifier.size(320.dp, 160.dp)) { Stage3DViewportOverlay() }
                    Box(Modifier.size(40.dp)) { Stage3DViewportOverlay() }
                }
            }
        }
        rule.onAllNodesWithContentDescription(STAGE_DESC).assertCountEquals(2)
    }

    @Test
    fun `stage3d orbit drag updates camera and state description after release`() {
        val changed = mutableListOf<Stage3DCamera>()
        rule.setContent {
            KinetixTheme {
                Box(Modifier.size(200.dp)) {
                    Stage3DViewportOverlay(onCameraChanged = { changed += it })
                }
            }
        }
        stageNode().performTouchInput {
            down(center)
            moveTo(center + Offset(-100f, 0f))
        }
        rule.waitForIdle()
        assertTrue(changed.isNotEmpty())

        // Settled snapshot only refreshes on release, so TalkBack stays stable mid-drag.
        assertEquals("Yaw 0°, pitch 0°, zoom 1.00x", stageStateDescription())
        stageNode().performTouchInput { up() }
        rule.waitForIdle()
        assertEquals("Yaw -45°, pitch 0°, zoom 1.00x", stageStateDescription())
        assertTrue(changed.all { it.yawDeg.isFinite() && it.pitchDeg.isFinite() })
    }

    @Test
    fun `stage3d pinch with zero initial span never produces non finite camera`() {
        val changed = mutableListOf<Stage3DCamera>()
        rule.setContent {
            KinetixTheme {
                Box(Modifier.size(200.dp)) {
                    Stage3DViewportOverlay(onCameraChanged = { changed += it })
                }
            }
        }
        stageNode().performTouchInput {
            down(0, center)
            down(1, center)
            updatePointerTo(1, center + Offset(100f, 0f))
            move()
            updatePointerTo(1, center + Offset(200f, 0f))
            move()
            up(1)
            up(0)
        }
        rule.waitForIdle()
        assertTrue(changed.isNotEmpty())
        assertTrue(
            changed.all {
                it.dolly.isFinite() && it.fovDeg.isFinite() && it.panOffset.x.isFinite() && it.panOffset.y.isFinite()
            },
        )
        assertFalse(stageStateDescription().contains("NaN"))
    }

    @Test
    fun `stage3d single tap focuses cleanly`() {
        val taps = mutableListOf<Offset>()
        rule.setContent {
            KinetixTheme {
                Box(Modifier.size(200.dp)) {
                    Stage3DViewportOverlay(onSingleTapFocus = { taps += it })
                }
            }
        }
        stageNode().performTouchInput {
            down(center)
            up()
        }
        rule.waitForIdle()
        assertEquals(1, taps.size)
    }

    @Test
    fun `stage3d external camera update reapplies after drag`() {
        val changed = mutableListOf<Stage3DCamera>()
        var initial by mutableStateOf(Stage3DCamera(yawDeg = 10f))
        rule.setContent {
            KinetixTheme {
                Box(Modifier.size(200.dp)) {
                    Stage3DViewportOverlay(initialCamera = initial, onCameraChanged = { changed += it })
                }
            }
        }
        stageNode().performTouchInput {
            down(center)
            moveTo(center + Offset(-100f, 0f))
            up()
        }
        rule.waitForIdle()
        assertTrue(changed.isNotEmpty())
        changed.clear()
        rule.runOnIdle { initial = Stage3DCamera(yawDeg = 90f) }
        rule.waitForIdle()
        assertTrue(changed.isEmpty())
        assertEquals("Yaw 90°, pitch 0°, zoom 1.00x", stageStateDescription())
    }
}
