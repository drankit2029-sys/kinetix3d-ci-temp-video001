package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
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
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.platform.api.ThermalStatus
import com.kinetix3d.ui.inspector.ColorWheelDefaults
import com.kinetix3d.ui.inspector.ColorWheelRgb
import com.kinetix3d.ui.inspector.ColorWheelSpec
import com.kinetix3d.ui.inspector.ColorWheelsSection
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.timeline.TimelineTransportBar
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.round

/**
 * TASK-039 AVD UI smoke (API <= 36 only): 320.dp StudioTopBar keeps Undo / More actions / thermal
 * badge at >= 48.dp, NaN color-wheel channels keep the Lift/Gamma/Gain tabs at >= 48.dp, and
 * TimelineTransportBar exposes onClickLabel + selected semantics on Play/Mute/Snap/Loop/Ripple.
 */
@RunWith(AndroidJUnit4::class)
class Task039UiSmokeAndroidTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val testWatcher: TestWatcher =
        object : TestWatcher() {
            override fun failed(
                e: Throwable,
                description: Description,
            ) {
                hasFailure = true
            }

            override fun finished(description: Description) {
                val pssKb = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
                peakPssKb = maxOf(peakPssKb, pssKb).coerceAtLeast(1)
                if (pssKb !in 1 until PSS_LIMIT_KB) hasFailure = true
                val outDir = File(context.filesDir, "task039_out").apply { mkdirs() }
                val pass = !hasFailure && verifiedChecks.size >= EXPECTED_CHECKS && peakPssKb in 1 until PSS_LIMIT_KB
                val json =
                    JSONObject()
                        .put("status", if (pass) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task039_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun newHolder(): StudioStateHolder = StudioStateHolder(initialProject = demoProjectState())

    @Test
    fun studioTopBarAt320DpKeeps48DpTargets() {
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
        verifiedChecks += "studio_topbar_320dp_48dp"
    }

    @Test
    fun colorWheelsWithNanChannelsKeep48DpSegmentTabs() {
        val nan = Float.NaN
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
        verifiedChecks += "color_wheels_nan_safe_48dp"
    }

    @Test
    fun transportExposesA11yLabelsAndSelectedSemantics() {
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
        listOf("Unmute timeline playback", "Magnetic snap on", "Loop in/out on", "Ripple edit on").forEach { desc ->
            assertTrue("$desc must be selected", isSelected(desc))
            assertTrue("$desc must expose an onClickLabel", actionLabel(desc) != null)
        }
        assertEquals("Toggle magnetic snap", actionLabel("Magnetic snap on"))
        assertEquals("Toggle loop in/out", actionLabel("Loop in/out on"))
        assertEquals("Toggle Ripple edit", actionLabel("Ripple edit on"))
        verifiedChecks += "timeline_transport_a11y_semantics"
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120 // 380 MB
        const val EXPECTED_CHECKS = 3
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
