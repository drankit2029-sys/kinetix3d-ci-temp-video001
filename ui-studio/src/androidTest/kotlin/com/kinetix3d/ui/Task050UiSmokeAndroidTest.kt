package com.kinetix3d.ui

import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.AudioBusSpec
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.round

/**
 * TASK-050 WS-2: dedicated Wave-050 UI smoke (Compose-rule only, no UI-test-framework deps).
 * Verifies the audio mixer reset/toggles, the low-RAM export progress lifecycle and the
 * privacy sheet actions with the 380 MB PSS ceiling.
 */
@RunWith(AndroidJUnit4::class)
class Task050UiSmokeAndroidTest {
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
                if (pss !in 1 until PSS_LIMIT_KB) hasFailure = true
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
                json.put("sdk_int", Build.VERSION.SDK_INT).put("pss_mb", round(pss / 1024.0 * 10.0) / 10.0)
                json.put("verified_checks", JSONArray(verifiedChecks.toList()))
                val dir = context.filesDir.resolve("wave_050_out").apply { mkdirs() }
                dir.resolve("wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun unwrap(context: Context): ComponentActivity? =
        when (context) {
            is ComponentActivity -> context
            is ContextWrapper -> unwrap(context.baseContext)
            else -> null
        }

    @Test
    fun audio_mixer_sheet_reset_and_toggles() {
        var host: ComponentActivity? = null
        rule.setContent {
            KinetixTheme {
                host = unwrap(LocalContext.current)
                AudioMixerSheet(
                    visible = true,
                    onDismiss = {},
                    tracks = listOf(TrackNode(trackId = "t1", type = TrackType.AUDIO, name = "Dialogue")),
                    masterAudio = AudioBusSpec(),
                    selectedClip = null,
                    onTrackMutedChange = { _, _ -> },
                    onTrackSoloChange = { _, _ -> },
                    onTrackBusChange = { _, _ -> },
                    onClipAudioChange = { _, _ -> },
                    onMasterChange = {},
                    onReset = {},
                )
            }
        }
        rule.onNodeWithText("Reset").assertHeightIsAtLeast(48.dp).performClick()
        rule.onNodeWithText("Mixer reset to defaults").assertExists()
        rule.onNodeWithContentDescription("Mute Dialogue").assertHeightIsAtLeast(48.dp).performClick()
        rule.onNodeWithContentDescription("Solo Dialogue").assertHeightIsAtLeast(48.dp).performClick()
        rule.onNodeWithContentDescription("HPF 80 Hz").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Compressor").performScrollTo().performClick()
        assertTrue("mixer host missing", host != null)
        verifiedChecks += "audio_mixer_sheet_reset_and_toggles"
    }

    @Test
    fun low_ram_export_progress_lifecycle() {
        var host: ComponentActivity? = null
        val flow =
            MutableStateFlow<ExportState>(
                ExportState.Running(progress = 0.65f, completedFrames = 65, totalFrames = 100),
            )
        rule.setContent {
            KinetixTheme {
                host = unwrap(LocalContext.current)
                LowRamExportProgressScreen(exportStateFlow = flow, onCancel = {})
            }
        }
        rule.onNodeWithText("65%").assertExists()
        rule.runOnUiThread { requireNotNull(host).onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithText("Cancel this export?").assertExists()
        rule.onNodeWithText("Keep exporting").assertHeightIsAtLeast(48.dp).assertExists()
        rule.onNodeWithText("Cancel export").assertHeightIsAtLeast(48.dp).assertExists()
        rule.runOnIdle { flow.value = ExportState.Success(uri = "content://out.mp4", frames = 42) }
        rule.onNodeWithText("Export complete").assertExists()
        listOf("Open", "Share", "Done").forEach { rule.onNodeWithText(it).assertExists() }
        verifiedChecks += "low_ram_export_progress_lifecycle"
    }

    @Test
    fun privacy_compliance_sheet_actions() {
        var dismissed = false
        rule.setContent {
            KinetixTheme {
                PrivacyComplianceSheet(
                    visible = true,
                    onDismiss = { dismissed = true },
                    onShareDiagnostics = {},
                )
            }
        }
        rule.onNodeWithText("Share PII-Redacted Diagnostics").performScrollTo().performClick()
        rule.onNodeWithText("Preparing redacted diagnostics…").assertExists()
        rule
            .onNodeWithText("Close")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertTrue("close did not dismiss", dismissed)
        verifiedChecks += "privacy_compliance_sheet_actions"
    }

    @Test
    fun ui_smoke_pss_within_budget() {
        val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        assertTrue("PSS ${info.totalPss} KB outside (0, 380 MB)", info.totalPss in 1 until PSS_LIMIT_KB)
    }

    private companion object {
        private const val PSS_LIMIT_KB = 389120
        private const val EXPECTED_CHECKS = 3
        private var pss = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
