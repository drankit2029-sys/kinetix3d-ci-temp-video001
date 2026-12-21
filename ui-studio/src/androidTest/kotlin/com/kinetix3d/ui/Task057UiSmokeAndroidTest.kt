package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.timeline.TimelineRulerAndPlayhead
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.round

@RunWith(AndroidJUnit4::class)
class Task057UiSmokeAndroidTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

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
                pss = maxOf(pss, Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss).coerceAtLeast(1)
                if (pss !in 1 until 389120) hasFailure = true
                val json = JSONObject().put("status", if (hasFailure || verifiedChecks.size < 4) "FAIL" else "PASS")
                json.put("sdk_int", Build.VERSION.SDK_INT).put("pss_mb", round(pss / 1024.0 * 10.0) / 10.0)
                json.put("verified_checks", JSONArray(verifiedChecks.toList()))
                val dir = context.filesDir.resolve("wave_057_out").apply { mkdirs() }
                dir.resolve("wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun omni_planar_pad_nan_safe_and_a11y() {
        var ends = 0
        rule.setContent {
            KinetixTheme {
                Box(Modifier.fillMaxSize()) {
                    OmniPlanarPad(
                        x = Float.NaN,
                        y = Float.POSITIVE_INFINITY,
                        modifier = Modifier.fillMaxSize(),
                        onGestureEnd = { ends++ },
                    )
                }
            }
        }
        val pad = rule.onNodeWithTag("omni_planar_pad")
        pad.assert(
            hasContentDescription("Planar trackpad, drag to adjust, two fingers for fine control"),
        )
        pad.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Free drag"))
        pad.performTouchInput {
            down(center)
            up()
        }
        rule.waitForIdle()
        assertTrue("onGestureEnd fired $ends times", ends >= 1)
        verifiedChecks += "omni_planar_pad_nan_safe_and_a11y"
    }

    @Test
    fun timeline_ruler_zero_duration_and_large_target() {
        var interactive by mutableStateOf(false)
        var seekedUs = 0L
        rule.setContent {
            KinetixTheme(largeTouchTargets = true) {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxWidth().height(60.dp)) {
                        TimelineRulerAndPlayhead(
                            playheadUsProvider = { seekedUs },
                            durationUs = if (interactive) 10_000_000L else 0L,
                            timelineWidthPx = if (interactive) 600f else 0f,
                            scrollPxProvider = { 0 },
                            inPointUs = 0L,
                            outPointUs = if (interactive) 10_000_000L else 0L,
                            markers = emptyList(),
                            rulerHeight = 32.dp,
                            rulerTouchHeight = 44.dp,
                            onPlayheadChange = { seekedUs = it },
                            pxPerSecond = 60f,
                        )
                    }
                }
            }
        }
        val ruler = rule.onNodeWithTag("timeline_ruler")
        ruler.assertHeightIsAtLeast(48.dp)
        ruler.assertIsNotEnabled()
        val idleConfig = ruler.fetchSemanticsNode().config
        assertTrue(idleConfig.getOrNull(SemanticsProperties.ProgressBarRangeInfo) == null)
        assertEquals("0:00.0", idleConfig.getOrNull(SemanticsProperties.StateDescription))

        rule.runOnIdle { interactive = true }
        rule.waitForIdle()
        val liveConfig = rule.onNodeWithTag("timeline_ruler").fetchSemanticsNode().config
        val rangeInfo = liveConfig[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(0f..1f, rangeInfo.range)
        assertEquals(0f, rangeInfo.current, 1e-6f)
        rule.onNodeWithTag("timeline_ruler").performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        rule.waitForIdle()
        assertEquals(5_000_000L, seekedUs)
        verifiedChecks += "timeline_ruler_zero_duration_and_large_target"
    }

    @Test
    fun stage3d_overlay_compact_gizmo_and_a11y() {
        val changed = mutableListOf<Stage3DCamera>()
        rule.setContent {
            KinetixTheme {
                Box(Modifier.size(40.dp)) {
                    Stage3DViewportOverlay(
                        initialCamera = Stage3DCamera(),
                        onCameraChanged = { changed += it },
                    )
                }
            }
        }
        rule.onNodeWithContentDescription("3D stage viewport, drag to orbit, pinch to zoom").assertExists()
        rule.onNodeWithTag("stage_3d_viewport_overlay").performTouchInput {
            down(center)
            moveBy(Offset(-width * 0.3f, 0f))
            up()
        }
        rule.waitForIdle()
        assertTrue("camera callback did not fire", changed.isNotEmpty())
        assertTrue(
            "non-finite camera",
            changed.all {
                it.yawDeg.isFinite() && it.pitchDeg.isFinite() && it.dolly.isFinite() && it.fovDeg.isFinite()
            },
        )
        val stateDescription =
            rule
                .onNodeWithTag("stage_3d_viewport_overlay")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.StateDescription)
        assertTrue("stateDescription: $stateDescription", stateDescription != null)
        assertTrue(stateDescription!!.contains("Yaw ") && stateDescription.contains(", pitch "))
        assertTrue(stateDescription.contains("zoom ") || stateDescription.contains("FOV "))
        verifiedChecks += "stage3d_overlay_compact_gizmo_and_a11y"
    }

    @Test
    fun ui_smoke_pss_within_budget() {
        val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        assertTrue(info.totalPss in 1 until 389120)
        verifiedChecks += "ui_smoke_pss_within_budget"
    }

    private companion object {
        private var pss = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
