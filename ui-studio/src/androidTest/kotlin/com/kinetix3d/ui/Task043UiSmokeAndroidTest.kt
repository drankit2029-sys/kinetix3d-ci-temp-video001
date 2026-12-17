package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.round

/**
 * TASK-043 consolidated AVD UI smoke (API <= 36): the 4 §4.1 checks
 * (low-RAM NaN progress, NaN particle emitter, viewer split overlay, preset
 * share-card tab switch) in one [createComposeRule] suite. Every composable is
 * wrapped in [KinetixTheme]; the failure-aware TestWatcher writes
 * files/wave_043_out/wave_ui_metrics.json.
 */
@RunWith(AndroidJUnit4::class)
class Task043UiSmokeAndroidTest {
    @get:Rule
    val composeRule = createComposeRule()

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
                val outDir = File(context.filesDir, OUT_DIR_NAME).apply { mkdirs() }
                val pass = !hasFailure && verifiedChecks.size >= EXPECTED_CHECKS && peakPssKb in 1 until PSS_LIMIT_KB
                val json =
                    JSONObject()
                        .put("status", if (pass) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun lowRamExportNanProgressSafe() {
        val flow = MutableStateFlow<ExportState>(ExportState.Running(progress = Float.NaN))
        composeRule.setContent {
            KinetixTheme {
                LowRamExportProgressScreen(exportStateFlow = flow, onCancel = {})
            }
        }
        composeRule.onNodeWithText("0%").assertExists()
        verifiedChecks += "low_ram_export_nan_progress_safe"
    }

    @Test
    fun particlesPanelNanEmitterSafe() {
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Particles3DPhysicsPanel(
                        initial =
                            Particles3DPhysicsState(
                                emitterRate = Float.NaN,
                                velocity = Float.POSITIVE_INFINITY,
                                lifetimeSec = Float.POSITIVE_INFINITY,
                                gravity = Float.NaN,
                                turbulence = Float.POSITIVE_INFINITY,
                            ),
                    )
                }
            }
        }
        composeRule.onNodeWithText("0 live").assertExists()
        composeRule.onNodeWithContentDescription("Rate: 120/s").assertExists()
        verifiedChecks += "particles_panel_nan_emitter_safe"
    }

    @Test
    fun viewerSplitOverlayRendersAndClamps() {
        composeRule.setContent {
            KinetixTheme {
                Box(Modifier.fillMaxSize()) {
                    ViewerSplitOverlay(
                        onSplitFractionChanged = {},
                        initialFraction = Float.NaN,
                    )
                }
            }
        }
        composeRule.onNodeWithText("A").assertExists()
        composeRule.onNodeWithText("B").assertExists()
        assertEquals(SPLIT_FRACTION_DEFAULT, clampSplitFraction(Float.NaN), 0f)
        assertEquals(SPLIT_FRACTION_MAX, clampSplitFraction(2f), 0f)
        assertEquals(SPLIT_FRACTION_MIN, clampSplitFraction(-2f), 0f)
        verifiedChecks += "viewer_split_overlay_renders_and_clamps"
    }

    @Test
    fun presetShareCardSheetTabSwitch() {
        composeRule.setContent {
            KinetixTheme {
                PresetShareCardSheet(
                    visible = true,
                    graph = NodeGraph(),
                    onDismiss = {},
                    onImportPayload = {},
                    qrEncoder = { null },
                )
            }
        }
        composeRule.onNodeWithText("Share Card").assertExists()
        composeRule.onNodeWithText("Import Link").performClick()
        composeRule.onNodeWithContentDescription("Preset link").assertExists()
        verifiedChecks += "preset_share_card_sheet_tab_switch"
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120 // 380 MB
        const val EXPECTED_CHECKS = 4
        const val OUT_DIR_NAME = "wave_043_out"
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
