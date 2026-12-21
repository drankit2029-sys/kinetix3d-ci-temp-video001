package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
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
class Task058UiSmokeAndroidTest {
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
                val dir = context.filesDir.resolve("wave_058_out").apply { mkdirs() }
                dir.resolve("wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun vernier_drum_increment_and_ellipsis() {
        rule.setContent {
            KinetixTheme {
                VernierDrumRoller(
                    value = 60f,
                    onValueChange = {},
                    modifier = Modifier.size(120.dp, 48.dp),
                    label = "Very Long Camera FOV Label",
                    step = 0.25f,
                    orientation = VernierDrumOrientation.HORIZONTAL,
                    hapticsAndInput = NoopHapticsAndInputApiManager,
                    valueRange = 15f..120f,
                )
            }
        }
        val drum = rule.onNodeWithTag("vernier_drum")
        drum.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
        drum.assert(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        val increment =
            drum.fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == "Increment" }
        assertTrue(increment.action())
        rule.waitForIdle()
        assertEquals("60.25", drum.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        rule.onNodeWithTag("vernier_drum").performSemanticsAction(SemanticsActions.SetProgress) { it(75f) }
        rule.waitForIdle()
        assertEquals("75.00", drum.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        val readout = rule.onNodeWithTag("vernier_drum_readout", useUnmergedTree = true)
        readout.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility))
        drum.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.HideFromAccessibility))
        val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        val layoutAction =
            readout.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
        layoutAction?.invoke(results)
        assertTrue(results.isNotEmpty())
        assertTrue(results.first().lineCount <= 1)
        assertTrue(results.first().hasVisualOverflow || results.first().isLineEllipsized(0))
        verifiedChecks += "vernier_drum_increment_and_ellipsis"
    }

    @Test
    fun vernier_drum_large_touch_target_opt_in() {
        var largeTargets by mutableStateOf(false)
        rule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.0f),
            ) {
                KinetixTheme(largeTouchTargets = largeTargets) {
                    VernierDrumRoller(
                        value = 0f,
                        onValueChange = {},
                        label = "",
                        orientation = VernierDrumOrientation.VERTICAL,
                        minTouchTarget = 32.dp,
                    )
                }
            }
        }
        rule.onNodeWithTag("vernier_drum").assertHeightIsEqualTo(32.dp)
        rule.runOnIdle { largeTargets = true }
        rule.onNodeWithTag("vernier_drum").assertWidthIsAtLeast(48.dp)
        rule.onNodeWithTag("vernier_drum").assertHeightIsAtLeast(48.dp)
        verifiedChecks += "vernier_drum_large_touch_target_opt_in"
    }

    @Test
    fun omni_trackpad_host_mounts_and_pen_prompt() {
        val holder = StudioStateHolder(initialProject = demoProjectState())
        holder.selectedClipIdState.value = "Title"
        rule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.0f),
            ) {
                KinetixTheme {
                    OmniTrackpadDeckHost(
                        modifier = Modifier.fillMaxSize(),
                        holder = holder,
                        effectiveNodeGraph = NodeGraph(),
                        activeClipProvider = { null },
                    )
                }
            }
        }
        rule.onNodeWithText("PEN").performScrollTo().performClick()
        rule.onNodeWithText("Open Mask to nudge pen vertices").performScrollTo().assertIsDisplayed()
        verifiedChecks += "omni_trackpad_host_mounts_and_pen_prompt"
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
