package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsToggleable
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.KinetixOperatorCatalog
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.ui.theme.KinetixTheme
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

/** TASK-037 AVD UI smoke (API <= 36 only): ToggleControl toggleable at >= 48.dp, choice chips selected + 48.dp, swatch 48.dp. */
@RunWith(AndroidJUnit4::class)
class Task037UiSmokeAndroidTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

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
                val outDir = File(context.filesDir, "task037_out").apply { mkdirs() }
                val pass = !hasFailure && verifiedChecks.size >= EXPECTED_CHECKS && peakPssKb in 1 until PSS_LIMIT_KB
                val json =
                    JSONObject()
                        .put("status", if (pass) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task037_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val schema = KinetixOperatorCatalog.byId("kinetix.color-suite")!!

    @Composable
    private fun control(
        node: GraphNode,
        spec: InspectorControlSpec,
        onCommit: (Map<String, ParamChannel>) -> Unit,
    ) {
        InspectorControl(
            node = node,
            schema = schema,
            control = spec,
            playheadUsProvider = { 0L },
            onSelectNode = {},
            onSplineAction = {},
            onPreviewOverrides = {},
            onCommitChannels = { _, params -> onCommit(params) },
            onToggleKeyframe = { _, _, _ -> },
            onColorPickRequest = { _, _, _ -> },
            onTextInputOrModalActiveChange = {},
        )
    }

    @Test
    fun toggleControlIsToggleableAt48Dp() {
        var node by mutableStateOf(GraphNode("task037_toggle", "kinetix.color-suite"))
        var committed: Map<String, ParamChannel>? = null
        composeRule.setContent {
            KinetixTheme {
                control(node, InspectorControlSpec.ToggleControl("loop", "Loop", default = false)) { params ->
                    committed = params
                    node = node.copy(params = node.params.putAll(params))
                }
            }
        }
        val toggle = composeRule.onNode(hasText("Loop") and isToggleable())
        toggle.assertIsToggleable().assertIsOff().assertHeightIsAtLeast(48.dp)
        toggle.performClick()
        composeRule.runOnIdle { assertEquals(1f, committed?.get("loop")?.value) }
        verifiedChecks += "ToggleControl_toggleable_48dp"
    }

    @Test
    fun discreteChoiceAndColorSwatchMeet48Dp() {
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize()) {
                    control(
                        GraphNode("task037_choice", "kinetix.color-suite"),
                        InspectorControlSpec.DiscreteChoiceControl(
                            key = "mode",
                            label = "Blend mode",
                            labels = listOf("Normal", "Multiply", "Screen", "Overlay", "Soft light"),
                            min = 0,
                            max = 4,
                            default = 0,
                        ),
                    ) {}
                    control(
                        GraphNode("task037_swatch", "kinetix.color-suite"),
                        InspectorControlSpec.ColorSwatchControl(
                            key = "tint",
                            label = "Tint",
                            defaultR = 0.2f,
                            defaultG = 0.4f,
                            defaultB = 0.6f,
                            defaultA = 1f,
                        ),
                    ) {}
                }
            }
        }
        listOf("Normal", "Multiply", "Screen", "Overlay", "Soft light").forEach { label ->
            composeRule
                .onNode(hasText(label) and hasClickAction())
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        }
        composeRule.onNode(hasText("Normal") and hasClickAction()).assertIsSelected()
        composeRule
            .onNode(hasText("#336699") and hasClickAction())
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        verifiedChecks += "DiscreteChoiceControl_chips_48dp"
        verifiedChecks += "ColorSwatchControl_48dp"
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120 // 380 MB
        const val EXPECTED_CHECKS = 3
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
