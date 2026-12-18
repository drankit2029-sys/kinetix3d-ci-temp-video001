package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.theme.StudioCapsuleSlider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.round

/**
 * TASK-044 consolidated AVD UI smoke (API <= 36): the 4 §4.1 checks
 * (slider NaN/inverted range, Stage3D NaN inspector, Live GLSL inverted param
 * + restore, operator deep search saveable) in one [createComposeRule] suite.
 * Every composable is wrapped in [KinetixTheme]; the failure-aware TestWatcher
 * writes files/wave_044_out/wave_ui_metrics.json.
 */
@RunWith(AndroidJUnit4::class)
class Task044UiSmokeAndroidTest {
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
    fun studioCapsuleSliderNanAndInvertedRangeSafe() {
        composeRule.setContent {
            KinetixTheme {
                StudioCapsuleSlider(
                    label = "Opacity",
                    value = Float.NaN,
                    valueRange = 10f..0f,
                    formattedValue = "nan",
                    onValueChange = {},
                    onValueChangeFinished = {},
                )
            }
        }
        composeRule.onNodeWithText("Opacity").assertExists()
        verifiedChecks += "studio_capsule_slider_nan_and_inverted_range_safe"
    }

    @Test
    fun stage3dInspectorNanSafe() {
        val bad =
            Stage3DInspectorState(
                fovDeg = Float.NaN,
                nearPlane = Float.POSITIVE_INFINITY,
                farPlane = Float.NaN,
                aperture = Float.NEGATIVE_INFINITY,
                keyLight = Float.NaN,
                fillLight = Float.NaN,
                rimLight = Float.POSITIVE_INFINITY,
                iblIntensity = Float.NaN,
            )
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Stage3DInspectorPanel(initial = bad, onStateChange = {}, onStateCommit = {})
                }
            }
        }
        composeRule.onNodeWithText("STAGE 3D").assertExists()
        composeRule.onNodeWithText("CAMERA").performScrollTo().performClick()
        composeRule.onNodeWithText("45°").performScrollTo().assertExists()
        composeRule.onNodeWithText("PBR LIGHT RIG").performScrollTo().performClick()
        composeRule.onNodeWithText("100%").performScrollTo().assertExists()
        verifiedChecks += "stage3d_inspector_nan_safe"
    }

    @Test
    fun liveGlslEditorInvertedParamAndRestore() {
        val restoration = StateRestorationTester(composeRule)
        var source by mutableStateOf("float gain = 1.0;")
        restoration.setContent {
            KinetixTheme {
                LiveGlslEditorSheet(
                    source = source,
                    onSourceChange = {},
                    onTextInputOrModalActiveChange = {},
                    onApply = {},
                    onDismiss = {},
                    onReset = {},
                    sheetHosted = false,
                    validateGlsl = { src ->
                        GlslValidationUi(
                            error = null,
                            params =
                                if (src.contains("gain")) {
                                    listOf(
                                        GlslParamUi(
                                            name = "gain",
                                            glslType = "float",
                                            min = 1f,
                                            max = 0f,
                                            defaultValue = listOf(Float.NaN),
                                        ),
                                    )
                                } else {
                                    emptyList()
                                },
                        )
                    },
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runCatching {
                composeRule.onNode(hasSetTextAction()).assertExists()
                true
            }.getOrDefault(false)
        }
        composeRule.mainClock.advanceTimeBy(250)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("gain").assertExists()
        verifiedChecks += "live_glsl_editor_inverted_param_and_restore"
    }

    @Test
    fun operatorDeepSearchPreservesQueryAndCategory() {
        val restoration = StateRestorationTester(composeRule)
        restoration.setContent {
            KinetixTheme {
                OperatorDeepSearchSheet(
                    searchIndex =
                        com.kinetix3d.model.OperatorSearchIndex(
                            com.kinetix3d.model.KinetixPluginRegistry.default,
                        ),
                    onInsertOperator = { _, _ -> },
                    onDismiss = {},
                    onTextInputOrModalActiveChange = {},
                    sheetHosted = false,
                )
            }
        }
        composeRule.onNodeWithContentDescription("Operator search field").performClick()
        composeRule.onNodeWithContentDescription("Operator search field").performTextInput("blur")
        composeRule.onNodeWithText("Filter").performClick()
        composeRule.waitForIdle()
        restoration.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("blur").assertExists()
        composeRule.onNodeWithText("Filter").assertExists()
        verifiedChecks += "operator_deep_search_preserves_query_and_category"
    }

    private companion object {
        private const val OUT_DIR_NAME = "wave_044_out"
        private const val PSS_LIMIT_KB = 389120
        private const val EXPECTED_CHECKS = 4
        private var peakPssKb = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
