package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNode
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.BuiltInTransitions
import com.kinetix3d.model.KinetixPluginRegistry
import com.kinetix3d.model.OperatorSearchIndex
import com.kinetix3d.model.PresetBundle
import com.kinetix3d.model.PresetKind
import com.kinetix3d.model.StarterTemplateCatalog
import com.kinetix3d.render.demoKernelGraph
import com.kinetix3d.ui.theme.KinetixTheme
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
 * TASK-049 WS-2: dedicated Wave-049 UI smoke (Compose-rule only, no UI-test-framework deps).
 * Verifies operator deep search, preset manager kind filter, starter template aspect
 * filter, and the 380 MB PSS ceiling.
 */
@RunWith(AndroidJUnit4::class)
class Task049UiSmokeAndroidTest {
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
                val dir = context.filesDir.resolve("wave_049_out").apply { mkdirs() }
                dir.resolve("wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun clickableWithText(label: String) = rule.onNode(hasText(label) and hasClickAction())

    @Test
    fun operator_deep_search_input_category_and_clear() {
        rule.setContent {
            KinetixTheme {
                OperatorDeepSearchSheet(
                    searchIndex = OperatorSearchIndex(KinetixPluginRegistry.default),
                    onInsertOperator = { _, _ -> },
                    onDismiss = {},
                    onTextInputOrModalActiveChange = {},
                    visible = true,
                    sheetHosted = false,
                )
            }
        }
        rule.onNodeWithContentDescription("Operator search field").performTextInput("blur")
        rule.onNodeWithContentDescription("Clear operator search").assertHeightIsAtLeast(48.dp)
        clickableWithText("Color").performScrollTo().performClick()
        clickableWithText("All").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Clear operator search").performClick()
        rule.onAllNodesWithText("Search operators…").assertCountEquals(1)
        verifiedChecks += "operator_deep_search_input_category_and_clear"
    }

    @Test
    fun preset_manager_kind_filter_touch_targets() {
        val rack = PresetBundle(kind = PresetKind.RACK, name = "Rack A", graph = demoKernelGraph(listOf("glitch")))
        val node = PresetBundle(kind = PresetKind.NODE_GRAPH, name = "Node A", graph = demoKernelGraph(listOf("blur")))
        val transition = BuiltInTransitions.all.first().copy(name = "Transition A")
        rule.setContent {
            KinetixTheme {
                PresetPackageManager(
                    onApplyPreset = {},
                    onExportPresetBytes = { _, _ -> },
                    onRequestImportBytes = {},
                    builtInPresets = listOf(rack, node),
                    userPresets = listOf(transition),
                )
            }
        }
        rule.onNodeWithContentDescription("Import preset").assertHeightIsAtLeast(48.dp)
        listOf("All", "Rack", "Node Graph", "Transition").forEach { label ->
            clickableWithText(label).assertHeightIsAtLeast(48.dp)
        }
        clickableWithText("Transition").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Apply preset Transition A").assertExists()
        rule.onAllNodesWithText("Apply preset Rack A", substring = true).assertCountEquals(0)
        clickableWithText("All").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Apply preset Rack A").assertExists()
        verifiedChecks += "preset_manager_kind_filter_touch_targets"
    }

    @Test
    fun starter_template_aspect_filter_and_cta() {
        var selectedId: String? = null
        rule.setContent {
            KinetixTheme {
                StarterTemplateGallerySheet(
                    visible = true,
                    templates = StarterTemplateCatalog.ALL,
                    onSelectTemplate = { selectedId = it.id },
                    onDismiss = {},
                )
            }
        }
        clickableWithText("9:16").performScrollTo().performClick()
        rule.onAllNodesWithText("Use Template").assertCountEquals(4)
        clickableWithText("All").performScrollTo().performClick()
        rule.onAllNodesWithText("Use Template").assertCountEquals(StarterTemplateCatalog.ALL.size)
        rule.onAllNodesWithText("Use Template")[0].performScrollTo().performClick()
        assertTrue("cta did not select a template", selectedId != null)
        verifiedChecks += "starter_template_aspect_filter_and_cta"
    }

    @Test
    fun ui_smoke_pss_within_budget() {
        val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        assertTrue("PSS ${info.totalPss} KB outside (0, 380 MB)", info.totalPss in 1 until 389120)
        verifiedChecks += "ui_smoke_pss_within_budget"
    }

    private companion object {
        private var pss = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
