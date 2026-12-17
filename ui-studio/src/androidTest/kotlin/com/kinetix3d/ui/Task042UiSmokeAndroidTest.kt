package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.KinetixOperatorCatalog
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.round

/**
 * TASK-042 consolidated AVD UI smoke (API <= 36): the 4 §4.1 checks
 * (export-sheet FPS save/restore + NaN safety, discrete-choice empty labels and
 * NaN param) in one [createComposeRule] suite that uses only the Compose test
 * APIs. The failure-aware TestWatcher writes files/wave_042_out/wave_ui_metrics.json.
 */
@RunWith(AndroidJUnit4::class)
class Task042UiSmokeAndroidTest {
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

    private val schema = KinetixOperatorCatalog.byId("kinetix.color-suite")!!

    @Test
    fun exportSheetPreservesFpsAcrossRecreation() {
        val flow = MutableStateFlow<ExportState>(ExportState.Idle)
        val restoration = StateRestorationTester(composeRule)
        restoration.setContent {
            KinetixTheme {
                ExportStudioSheet(
                    exportStateFlow = flow,
                    onExport = {},
                    onCancel = {},
                    visible = true,
                    projectId = "p1",
                    sourcePath = "/tmp/task042.mp4",
                    width = 1280,
                    height = 720,
                    fps = 24.0,
                    bitRate = 12_000_000,
                )
            }
        }
        composeRule.onNodeWithText("24 fps").assertIsSelected()
        composeRule
            .onNodeWithText("60 fps")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick) { it() }
        composeRule.onNodeWithText("60 fps").assertIsSelected()
        restoration.emulateSavedInstanceStateRestore()
        composeRule.onNodeWithText("60 fps").assertIsSelected()
        verifiedChecks += "export_sheet_preserves_fps_across_recreation"
    }

    @Test
    fun exportSheetNanFpsSafe() {
        val flow = MutableStateFlow<ExportState>(ExportState.Idle)
        composeRule.setContent {
            KinetixTheme {
                ExportStudioSheet(
                    exportStateFlow = flow,
                    onExport = {},
                    onCancel = {},
                    fps = Double.NaN,
                    bitRate = 12_000_000,
                )
            }
        }
        composeRule.onNodeWithText("30 fps").assertIsSelected()
        verifiedChecks += "export_sheet_nan_fps_safe"
    }

    @Test
    fun operatorDiscreteChoiceEmptyLabelsSafe() {
        composeRule.setContent {
            KinetixTheme {
                InspectorControl(
                    node = GraphNode("t042_empty", "kinetix.color-suite"),
                    schema = schema,
                    control =
                        InspectorControlSpec.DiscreteChoiceControl(
                            key = "mode",
                            label = "Blend mode",
                            labels = emptyList(),
                            min = 0,
                            max = 0,
                            default = 0,
                        ),
                    playheadUsProvider = { 0L },
                    onSelectNode = {},
                    onSplineAction = {},
                    onPreviewOverrides = {},
                    onCommitChannels = { _, _ -> },
                    onToggleKeyframe = { _, _, _ -> },
                    onColorPickRequest = { _, _, _ -> },
                    onTextInputOrModalActiveChange = {},
                )
            }
        }
        composeRule.onNodeWithText("Blend mode").assertExists()
        composeRule.onNodeWithText("0").assertExists()
        verifiedChecks += "operator_discrete_choice_empty_labels_safe"
    }

    @Test
    fun operatorDiscreteChoiceNanValueSafe() {
        composeRule.setContent {
            KinetixTheme {
                InspectorControl(
                    node =
                        GraphNode(
                            "t042_nan",
                            "kinetix.color-suite",
                            params = persistentMapOf("mode" to ParamChannel.constant(Float.NaN)),
                        ),
                    schema = schema,
                    control =
                        InspectorControlSpec.DiscreteChoiceControl(
                            key = "mode",
                            label = "Blend mode",
                            labels = listOf("A", "B", "C"),
                            min = 2,
                            max = 0,
                            default = 1,
                        ),
                    playheadUsProvider = { 0L },
                    onSelectNode = {},
                    onSplineAction = {},
                    onPreviewOverrides = {},
                    onCommitChannels = { _, _ -> },
                    onToggleKeyframe = { _, _, _ -> },
                    onColorPickRequest = { _, _, _ -> },
                    onTextInputOrModalActiveChange = {},
                )
            }
        }
        composeRule.onNode(hasText("B") and hasClickAction()).assertIsSelected()
        verifiedChecks += "operator_discrete_choice_nan_value_safe"
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120 // 380 MB
        const val EXPECTED_CHECKS = 4
        const val OUT_DIR_NAME = "wave_042_out"
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
