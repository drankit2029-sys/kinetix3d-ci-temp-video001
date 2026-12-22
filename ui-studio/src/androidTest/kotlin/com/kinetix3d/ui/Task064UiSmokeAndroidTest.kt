package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.InterchangeFormat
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
import java.util.Locale
import kotlin.math.round

@RunWith(AndroidJUnit4::class)
class Task064UiSmokeAndroidTest {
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
                val dir = context.filesDir.resolve("wave_064_out").apply { mkdirs() }
                dir.resolve("wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun importReadyState(): ProInterchangeUiState =
        ProInterchangeUiState(
            selectedFormat = InterchangeFormat.OTIO,
            direction = InterchangeDirection.IMPORT,
            activeSequenceName = "Main Timeline",
            previewedImportFileName = "resolve_cut_export.otio",
            metrics = InterchangeSummaryMetrics(trackCount = 3, clipCount = 12, markerCount = 2, byteSize = 84_213),
        )

    @Test
    fun interchange_panel_mounts() {
        rule.setContent {
            KinetixTheme {
                ProInterchangePanel(
                    state = ProInterchangeUiState(activeSequenceName = "Main Timeline"),
                    onSelectFormat = {},
                    onSelectDirection = {},
                    onToggleIncludeMarkers = {},
                    onToggleIncludeTransitions = {},
                    onExportSequence = {},
                    onPickImportFile = {},
                    onRequestApplyImport = {},
                    onConfirmApplyImport = {},
                    onCancelApplyImport = {},
                    onCopySummary = {},
                    onDismissError = {},
                )
            }
        }
        rule.onNodeWithTag("pro_interchange_panel").assertIsDisplayed()
        rule.onNodeWithTag("interchange_offline_badge").assertIsDisplayed()
        InterchangeFormat.entries.forEach { format ->
            rule.onNodeWithTag("interchange_format_${format.name.lowercase(Locale.US)}").assertIsDisplayed()
        }
        verifiedChecks += "interchange_panel_mounts"
    }

    @Test
    fun interchange_touch_target_opt_in() {
        var largeTargets by mutableStateOf(false)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.0f)) {
                KinetixTheme(largeTouchTargets = largeTargets) {
                    ProInterchangePanel(
                        state = ProInterchangeUiState(activeSequenceName = "Main Timeline"),
                        onSelectFormat = {},
                        onSelectDirection = {},
                        onToggleIncludeMarkers = {},
                        onToggleIncludeTransitions = {},
                        onExportSequence = {},
                        onPickImportFile = {},
                        onRequestApplyImport = {},
                        onConfirmApplyImport = {},
                        onCancelApplyImport = {},
                        onCopySummary = {},
                        onDismissError = {},
                    )
                }
            }
        }
        val compactMax = with(rule.density) { 48.dp.toPx() }
        val compactTags =
            listOf("interchange_export_button") +
                InterchangeFormat.entries.map { "interchange_format_${it.name.lowercase(Locale.US)}" }
        compactTags.forEach { tag ->
            rule.onNodeWithTag(tag).performScrollTo().assertHeightIsAtLeast(32.dp)
            assertTrue(
                tag,
                rule
                    .onNodeWithTag(tag)
                    .fetchSemanticsNode()
                    .boundsInRoot.height < compactMax,
            )
        }
        rule.runOnIdle { largeTargets = true }
        compactTags.forEach { tag ->
            rule
                .onNodeWithTag(tag)
                .performScrollTo()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        }
        verifiedChecks += "interchange_touch_target_opt_in"
    }

    @Test
    fun interchange_two_tap_apply_flow() {
        var state by mutableStateOf(importReadyState())
        var confirmCalls = 0
        rule.setContent {
            KinetixTheme {
                ProInterchangePanel(
                    state = state,
                    onSelectFormat = {},
                    onSelectDirection = {},
                    onToggleIncludeMarkers = {},
                    onToggleIncludeTransitions = {},
                    onExportSequence = {},
                    onPickImportFile = {},
                    onRequestApplyImport = { state = onRequestApplyImport(state) },
                    onConfirmApplyImport = {
                        confirmCalls++
                        state = onConfirmApplyImport(state)
                    },
                    onCancelApplyImport = { state = onCancelApplyImport(state) },
                    onCopySummary = {},
                    onDismissError = {},
                )
            }
        }
        rule.onNodeWithTag("interchange_apply_import_button").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("interchange_confirm_apply_button").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("interchange_confirm_apply_button").performClick()
        rule.waitForIdle()
        assertEquals(1, confirmCalls)
        verifiedChecks += "interchange_two_tap_apply_flow"
    }

    @Test
    fun ui_smoke_pss_and_sdk_within_budget() {
        val pss = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
        assertTrue(Build.VERSION.SDK_INT >= 26)
        assertTrue("PSS $pss KB outside budget", pss in 1 until 389120)
        verifiedChecks += "ui_smoke_pss_and_sdk_within_budget"
    }

    private companion object {
        var pss = 1
        var hasFailure = false
        val verifiedChecks = mutableListOf<String>()
    }
}
