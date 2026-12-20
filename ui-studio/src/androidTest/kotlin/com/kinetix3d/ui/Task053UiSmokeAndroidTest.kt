package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.Color4f
import com.kinetix3d.ui.inspector.AddFxBrowserSheetBody
import com.kinetix3d.ui.inspector.AddFxOperatorItem
import com.kinetix3d.ui.inspector.AiTrackingCutoutCard
import com.kinetix3d.ui.inspector.BeatDetectionCard
import com.kinetix3d.ui.inspector.filterAddFxItems
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.round

/**
 * TASK-053: dedicated Wave-053 UI smoke (Compose-rule only, no UI-test-framework deps).
 * Verifies the color picker swatch/apply flow, the Add FX search clear button, the
 * AI/beat cards under NaN state and the 380 MB PSS ceiling.
 */
@RunWith(AndroidJUnit4::class)
class Task053UiSmokeAndroidTest {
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
                peakPssKb =
                    maxOf(peakPssKb, Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss)
                        .coerceAtLeast(1)
                if (peakPssKb !in 1 until PSS_LIMIT_KB) hasFailure = true
                val json =
                    JSONObject().put(
                        "status",
                        if (hasFailure ||
                            verifiedChecks.size < EXPECTED_CHECKS
                        ) {
                            "FAIL"
                        } else {
                            "PASS"
                        },
                    )
                json.put("sdk_int", Build.VERSION.SDK_INT).put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                json.put("verified_checks", JSONArray(verifiedChecks.toList()))
                val dir = ctx.filesDir.resolve("wave_053_out").apply { mkdirs() }
                dir.resolve("wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun color_picker_swatch_and_apply() {
        var applied: Color4f? = null
        rule.setContent {
            KinetixTheme {
                ObsidianColorPickerSheet(
                    visible = true,
                    initialColor = Color4f(0.2f, 0.4f, 0.6f, 1f),
                    onDismiss = {},
                    onApply = { applied = it },
                )
            }
        }
        rule.onNodeWithTag("color_picker_swatch_amber").performScrollTo().performClick()
        rule.onNodeWithTag("color_picker_feedback").assertExists()
        rule.onNodeWithTag("color_picker_apply").performClick()
        rule.waitForIdle()
        assertNotNull(applied)
        verifiedChecks += "color_picker_swatch_and_apply"
    }

    @Test
    fun add_fx_browser_search_and_clear() {
        val items =
            listOf(
                AddFxOperatorItem("blur_gauss", "Gaussian Blur", "Blur", "Gaussian", "Soft focus"),
                AddFxOperatorItem("color_grade", "Color Grade", "Color", "CDL", "Primary wheels"),
            )
        var query by mutableStateOf("")
        rule.setContent {
            KinetixTheme {
                Box(Modifier.fillMaxWidth().height(500.dp)) {
                    AddFxBrowserSheetBody(
                        filtered = filterAddFxItems(items, query, "All"),
                        query = query,
                        onQueryChange = { query = it },
                        onFocusChange = {},
                        category = "All",
                        onCategorySelected = {},
                        isLocked = false,
                        onActivate = {},
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        rule.onNodeWithTag("add_fx_search_field").performTextInput("blur")
        rule.waitForIdle()
        rule.onNodeWithTag("add_fx_search_clear").performClick()
        rule.waitForIdle()
        assertEquals("", query)
        verifiedChecks += "add_fx_browser_search_and_clear"
    }

    @Test
    fun ai_and_beat_cards_nan_safe() {
        val holder = StudioStateHolder(demoProjectState())
        holder.isTrackingMotionState.value = true
        holder.trackingProgressState.floatValue = Float.NaN
        holder.detectedBpmState.value = Float.NaN
        holder.beatSensitivityState.floatValue = Float.NaN
        rule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    AiTrackingCutoutCard(holder = holder, fxClipId = "Winter Olympics")
                    BeatDetectionCard(holder = holder)
                }
            }
        }
        rule.onNodeWithTag("ai_tracking_progress").assertExists()
        rule.onNodeWithTag("btn_detect_beats").assertExists()
        rule.onNodeWithTag("slider_beat_sensitivity").assertExists()
        verifiedChecks += "ai_and_beat_cards_nan_safe"
    }

    @Test
    fun ui_smoke_pss_within_budget() {
        val pss = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
        assertTrue("pss $pss", pss in 1 until PSS_LIMIT_KB)
        verifiedChecks += "ui_smoke_pss_within_budget"
    }

    private companion object {
        private const val PSS_LIMIT_KB = 389120
        private const val EXPECTED_CHECKS = 4
        private var peakPssKb = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
