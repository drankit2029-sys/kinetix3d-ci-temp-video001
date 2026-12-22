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
import com.kinetix3d.ai.AiModelKind
import com.kinetix3d.ai.ModelPackStatus
import com.kinetix3d.platform.api.PreferredNpuBackend
import com.kinetix3d.ui.inspector.ModelPackRowUi
import com.kinetix3d.ui.inspector.OfflineAiModelsPanel
import com.kinetix3d.ui.inspector.OfflineAiModelsUiState
import com.kinetix3d.ui.inspector.onConfirmRemove
import com.kinetix3d.ui.inspector.onRequestRemove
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
class Task063UiSmokeAndroidTest {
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
                val dir = context.filesDir.resolve("wave_063_out").apply { mkdirs() }
                dir.resolve("wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun installedState(kind: AiModelKind = AiModelKind.SAM2): OfflineAiModelsUiState =
        OfflineAiModelsUiState(
            selectedKind = kind,
            rows =
                AiModelKind.entries.map {
                    if (it == kind) {
                        ModelPackRowUi(
                            kind = it,
                            status = ModelPackStatus.INSTALLED,
                            installedPackId = "sam2-hiera-large",
                            installedFileName = "sam2_hiera_large_fp16_quantized_v2_mobile.tflite",
                            sizeBytes = 42L * 1024L * 1024L,
                            activeBackend = PreferredNpuBackend.XNNPACK_CPU,
                            shortSha256 = "0123456789ab",
                        )
                    } else {
                        ModelPackRowUi(it, ModelPackStatus.NOT_INSTALLED)
                    }
                },
        )

    @Test
    fun offline_ai_models_panel_mounts() {
        rule.setContent {
            KinetixTheme {
                OfflineAiModelsPanel(
                    state = installedState(),
                    onSelectKind = {},
                    onLoadLocalPack = {},
                    onRequestRemove = {},
                    onConfirmRemove = {},
                    onCancelRemove = {},
                    onDismissError = {},
                )
            }
        }
        rule.onNodeWithTag("offline_ai_models_panel").assertIsDisplayed()
        rule.onNodeWithTag("ai_models_offline_badge").assertIsDisplayed()
        AiModelKind.entries.forEach { kind ->
            rule.onNodeWithTag("ai_model_chip_${kind.name.lowercase(Locale.ROOT)}").assertIsDisplayed()
        }
        verifiedChecks += "offline_ai_models_panel_mounts"
    }

    @Test
    fun offline_ai_models_touch_target_opt_in() {
        var largeTargets by mutableStateOf(false)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.0f)) {
                KinetixTheme(largeTouchTargets = largeTargets) {
                    OfflineAiModelsPanel(
                        state =
                            installedState().copy(
                                pendingRemoveKind = AiModelKind.SAM2,
                                errorMessage = "Unsafe pack",
                            ),
                        onSelectKind = {},
                        onLoadLocalPack = {},
                        onRequestRemove = {},
                        onConfirmRemove = {},
                        onCancelRemove = {},
                        onDismissError = {},
                    )
                }
            }
        }
        val compactMax = with(rule.density) { 48.dp.toPx() }
        rule.onNodeWithTag("ai_models_load_button").assertHeightIsAtLeast(32.dp)
        rule.onNodeWithTag("ai_models_remove_button").assertHeightIsAtLeast(32.dp)
        assertTrue(
            rule
                .onNodeWithTag("ai_models_load_button")
                .fetchSemanticsNode()
                .boundsInRoot.height < compactMax,
        )
        largeTargets = true
        rule.waitForIdle()
        listOf(
            "ai_models_load_button",
            "ai_models_remove_button",
            "ai_models_confirm_remove_button",
            "ai_models_cancel_remove_button",
            "ai_models_dismiss_error_button",
        ).forEach { tag ->
            rule.onNodeWithTag(tag).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
        AiModelKind.entries.forEach { kind ->
            rule
                .onNodeWithTag("ai_model_chip_${kind.name.lowercase(Locale.ROOT)}")
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        }
        verifiedChecks += "offline_ai_models_touch_target_opt_in"
    }

    @Test
    fun offline_ai_models_two_tap_remove_flow() {
        var state by mutableStateOf(installedState())
        var confirmCalls = 0
        rule.setContent {
            KinetixTheme {
                OfflineAiModelsPanel(
                    state = state,
                    onSelectKind = {},
                    onLoadLocalPack = {},
                    onRequestRemove = { state = onRequestRemove(state, it) },
                    onConfirmRemove = {
                        confirmCalls++
                        state = onConfirmRemove(state)
                    },
                    onCancelRemove = {},
                    onDismissError = {},
                )
            }
        }
        rule.onNodeWithTag("ai_models_remove_button").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("ai_models_confirm_remove_button").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("ai_models_confirm_remove_button").performClick()
        rule.waitForIdle()
        assertEquals(1, confirmCalls)
        rule.onNodeWithTag("ai_models_confirm_remove_button").assertDoesNotExist()
        verifiedChecks += "offline_ai_models_two_tap_remove_flow"
    }

    @Test
    fun ui_smoke_pss_within_budget() {
        val pss = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
        assertTrue("PSS $pss KB outside budget", pss in 1 until 389120)
        verifiedChecks += "ui_smoke_pss_within_budget"
    }

    private companion object {
        var pss = 1
        var hasFailure = false
        val verifiedChecks = mutableListOf<String>()
    }
}
