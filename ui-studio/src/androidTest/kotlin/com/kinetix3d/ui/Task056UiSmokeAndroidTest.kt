package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.timeline.TimelineContextualBar
import com.kinetix3d.ui.workspace.BspMergeAbsorptionScrim
import com.kinetix3d.ui.workspace.BspSizeDp
import com.kinetix3d.ui.workspace.BspSplitModeOverlay
import com.kinetix3d.ui.workspace.WorkspaceBspController
import com.kinetix3d.ui.workspace.WorkspaceFormFactor
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.round

@RunWith(AndroidJUnit4::class)
class Task056UiSmokeAndroidTest {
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
                val dir = context.filesDir.resolve("wave_056_out").apply { mkdirs() }
                dir.resolve("wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun precision_pill_tag_and_large_target() {
        rule.setContent {
            KinetixTheme(largeTouchTargets = true) {
                Column(Modifier.fillMaxSize()) {
                    PrecisionValuePill(label = "Opacity", valueText = "0.500", minTouchTarget = 44.dp)
                }
            }
        }
        rule.onNodeWithTag("precision_pill").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        verifiedChecks += "precision_pill_tag_and_large_target"
    }

    @Test
    fun bsp_split_mode_cancel_and_scrim() {
        val controller = WorkspaceBspController(WorkspaceFormFactor.COMPACT_PORTRAIT)
        assertTrue(controller.enterSplitMode())
        rule.setContent {
            KinetixTheme {
                Box(Modifier.fillMaxSize()) {
                    BspMergeAbsorptionScrim(visible = true)
                    BspSplitModeOverlay(controller.rootState.value, controller, BspSizeDp(412f, 915f))
                }
            }
        }
        rule.onNodeWithTag("bsp_split_mode_cancel").assertExists()
        rule.onNodeWithTag("bsp_merge_absorption_scrim").assertExists()
        rule.onNodeWithTag("bsp_split_mode_cancel").performClick()
        rule.waitForIdle()
        assertFalse(controller.splitModeActiveState.value)
        verifiedChecks += "bsp_split_mode_cancel_and_scrim"
    }

    @Test
    fun contextual_bar_tags_and_large_target() {
        rule.setContent {
            KinetixTheme(largeTouchTargets = true) {
                Column(Modifier.fillMaxSize()) {
                    TimelineContextualBar(
                        clipStartUs = 0L,
                        clipEndUs = 5_000_000L,
                        playheadUsProvider = { 2_500_000L },
                        minTouchTarget = 44.dp,
                    )
                }
            }
        }
        rule.onNodeWithTag("contextual_clip_bar").assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("contextual_chip_split").assertExists()
        rule.onNodeWithTag("contextual_bar_dismiss").assertHeightIsAtLeast(48.dp)
        verifiedChecks += "contextual_bar_tags_and_large_target"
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
