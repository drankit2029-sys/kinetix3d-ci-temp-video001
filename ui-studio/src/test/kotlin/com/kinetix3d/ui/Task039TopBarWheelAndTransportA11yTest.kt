package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.kinetix3d.platform.api.ThermalStatus
import com.kinetix3d.ui.inspector.ColorWheelDefaults
import com.kinetix3d.ui.inspector.ColorWheelRgb
import com.kinetix3d.ui.inspector.ColorWheelSpec
import com.kinetix3d.ui.inspector.ColorWheelsSection
import com.kinetix3d.ui.inspector.colorWheelPuckFor
import com.kinetix3d.ui.inspector.colorWheelRgbFor
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.timeline.TimelineTransportBar
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** TASK-039 WS-2: top bar 48.dp floors, color wheel NaN safety and transport a11y semantics. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task039TopBarWheelAndTransportA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun newHolder(): StudioStateHolder = StudioStateHolder(initialProject = demoProjectState())

    @Test
    fun `studio top bar at 320dp ultra compact keeps 48dp undo overflow and thermal targets`() {
        val holder = newHolder()
        val thermal = MutableStateFlow(ThermalStatus.SEVERE)
        composeRule.setContent {
            KinetixTheme {
                Box(Modifier.width(320.dp).height(56.dp)) {
                    StudioTopBar(
                        modifier = Modifier.fillMaxWidth(),
                        holder = holder,
                        layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                        minTouchTarget = 36.dp,
                        thermalStatusFlow = thermal,
                    )
                }
            }
        }
        listOf("Undo", "More actions").forEach { description ->
            composeRule
                .onNodeWithContentDescription(description)
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .assertIsDisplayed()
        }
        composeRule
            .onNodeWithTag("studio_top_bar_thermal_badge")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assertIsDisplayed()
    }

    @Test
    fun `overflow custom preset delete exposes 48dp target`() {
        val holder = newHolder()
        holder.bspController.saveCustomPreset("Alpha")
        composeRule.setContent {
            KinetixTheme {
                Box(Modifier.width(320.dp).height(56.dp)) {
                    StudioTopBar(
                        modifier = Modifier.fillMaxWidth(),
                        holder = holder,
                        layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                        minTouchTarget = 36.dp,
                    )
                }
            }
        }
        composeRule.onNodeWithContentDescription("More actions").performClick()
        composeRule
            .onNodeWithContentDescription("Delete workspace preset Alpha")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `color wheel helpers stay finite and section renders with nan channels`() {
        val nan = Float.NaN
        val rgb = colorWheelRgbFor(nan, Float.POSITIVE_INFINITY, ColorWheelRgb(nan, nan, nan, nan), nan)
        listOf(rgb.r, rgb.g, rgb.b).forEach { channel ->
            assertTrue("rgb $channel", channel.isFinite() && channel in 0f..2f)
        }
        assertTrue("alpha ${rgb.a}", rgb.a.isFinite() && rgb.a in 0f..1f)
        val puck = colorWheelPuckFor(ColorWheelRgb(nan, nan, nan, nan), ColorWheelRgb(nan, nan, nan, nan), nan)
        listOf(puck.first, puck.second).forEach { axis ->
            assertTrue("puck $axis", axis.isFinite() && axis in 0f..1f)
        }
        composeRule.setContent {
            KinetixTheme {
                ColorWheelsSection(
                    nodeId = "node-nan",
                    wheels =
                        listOf(
                            ColorWheelSpec(
                                key = "lift",
                                label = "Lift",
                                value = ColorWheelRgb(nan, nan, nan, nan),
                                default = ColorWheelRgb(nan, nan, nan, nan),
                                range = nan,
                            ),
                            ColorWheelDefaults.gamma,
                            ColorWheelDefaults.gain,
                        ),
                    minTouchTarget = 48.dp,
                    initialWheelIndex = 0,
                )
            }
        }
        listOf("Lift", "Gamma", "Gain").forEach { label ->
            composeRule.onNodeWithText(label).assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        }
        val slider =
            composeRule
                .onNodeWithTag("inspector_slider_lift.master")
                .assertWidthIsAtLeast(48.dp)
                .fetchSemanticsNode()
        val rangeInfo = slider.config[SemanticsProperties.ProgressBarRangeInfo]
        assertTrue("slider current ${rangeInfo.current}", rangeInfo.current.isFinite())
        assertTrue("slider range", rangeInfo.range.start.isFinite() && rangeInfo.range.endInclusive.isFinite())
        val canvasState =
            composeRule
                .onNodeWithTag("color_wheel_lift")
                .fetchSemanticsNode()
                .config[SemanticsProperties.StateDescription]
        assertEquals("X 50%, Y 50%", canvasState)
    }

    @Test
    fun `transport exposes playback labels and selected toggle semantics`() {
        var playing by mutableStateOf(false)
        composeRule.setContent {
            KinetixTheme {
                TimelineTransportBar(
                    isPlaying = playing,
                    onPlayingChange = { playing = it },
                    playheadUsProvider = { 0L },
                    durationUs = 10_000_000L,
                    onPlayheadChange = {},
                    pxPerSecond = 72f,
                    onZoomTo = {},
                    onZoomFit = {},
                    muted = true,
                    rippleMode = true,
                    onToggleRippleMode = {},
                    syncLock = true,
                    onToggleSyncLock = {},
                    snapEnabled = true,
                    onToggleSnap = {},
                    loopEnabled = true,
                    onToggleLoop = {},
                )
            }
        }

        fun actionLabel(description: String): String? {
            val node = composeRule.onNodeWithContentDescription(description).fetchSemanticsNode()
            return node.config[SemanticsActions.OnClick].label
        }

        fun isSelected(description: String): Boolean {
            val node = composeRule.onNodeWithContentDescription(description).fetchSemanticsNode()
            return node.config[SemanticsProperties.Selected]
        }

        assertEquals("Start playback", actionLabel("Play"))
        composeRule.onNodeWithContentDescription("Play").performClick()
        assertEquals("Pause playback", actionLabel("Pause"))
        assertTrue(isSelected("Unmute timeline playback"))
        assertEquals("Unmute timeline playback", actionLabel("Unmute timeline playback"))
        assertTrue(isSelected("Magnetic snap on"))
        assertEquals("Toggle magnetic snap", actionLabel("Magnetic snap on"))
        assertTrue(isSelected("Loop in/out on"))
        assertEquals("Toggle loop in/out", actionLabel("Loop in/out on"))
        assertTrue(isSelected("Ripple edit on"))
        assertEquals("Toggle Ripple edit", actionLabel("Ripple edit on"))
        assertTrue(isSelected("Sync lock on"))
        assertEquals("Toggle Sync lock", actionLabel("Sync lock on"))
    }

    @Test
    fun `compact 320dp transport keeps play timecode and strip reachable`() {
        composeRule.setContent {
            KinetixTheme {
                Box(Modifier.width(320.dp)) {
                    TimelineTransportBar(
                        isPlaying = false,
                        onPlayingChange = {},
                        playheadUsProvider = { 0L },
                        durationUs = 10_000_000L,
                        onPlayheadChange = {},
                        pxPerSecond = 72f,
                        onZoomTo = {},
                        onZoomFit = {},
                        onToggleRippleMode = {},
                    )
                }
            }
        }
        composeRule.onNodeWithContentDescription("Play").assertIsDisplayed()
        composeRule.onNodeWithTag("timeline_timecode_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("timeline_transport_strip").assertExists()
    }
}
