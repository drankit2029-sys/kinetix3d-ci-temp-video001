package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.KinetixOperatorCatalog
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.TextClipHelper
import com.kinetix3d.model.TextClipPayload
import com.kinetix3d.ui.inspector.Stage3dParticlesGlslSection
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.collections.immutable.toPersistentMap
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.round

@RunWith(AndroidJUnit4::class)
class Task054UiSmokeAndroidTest {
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
                val dir = context.filesDir.resolve("wave_054_out").apply { mkdirs() }
                dir.resolve("wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val schema = KinetixOperatorCatalog.byId("kinetix.color-suite")!!

    @Composable
    private fun control(
        node: GraphNode,
        spec: InspectorControlSpec,
    ) = InspectorControl(
        node = node,
        schema = schema,
        control = spec,
        playheadUsProvider = { 0L },
        onSelectNode = {},
        onSplineAction = {},
        onPreviewOverrides = {},
        onCommitChannels = { _, _ -> },
        onToggleKeyframe = { _, _, _ -> },
        onColorPickRequest = { _, _, _ -> },
        onTextInputOrModalActiveChange = {},
    )

    @Test
    fun operator_inspector_controls_nan_safe() {
        val node =
            GraphNode(
                "ui_nan",
                "kinetix.color-suite",
                params =
                    mapOf(
                        "enabled" to ParamChannel.constant(Float.NaN),
                        "color" to ParamChannel.constant(Float.NaN),
                        "gain" to ParamChannel.constant(Float.NaN),
                    ).toPersistentMap(),
            )
        rule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize()) {
                    control(node, InspectorControlSpec.ToggleControl("enabled", "Enabled", default = false))
                    control(
                        node,
                        InspectorControlSpec.ColorSwatchControl(
                            "color",
                            "Color",
                            Float.NaN,
                            Float.POSITIVE_INFINITY,
                            Float.NEGATIVE_INFINITY,
                            Float.NaN,
                        ),
                    )
                    control(
                        node,
                        InspectorControlSpec.SliderControl(
                            "gain",
                            "Gain",
                            Float.NaN,
                            Float.POSITIVE_INFINITY,
                            Float.NaN,
                            null,
                            0.01f,
                        ),
                    )
                }
            }
        }
        rule.onNodeWithTag("operator_toggle_enabled").assertExists()
        rule.onNodeWithTag("operator_color_color").assertExists()
        rule.onNodeWithTag("inspector_slider_gain").assertExists()
        rule.onAllNodesWithText("NaN", substring = true).assertCountEquals(0)
        rule.onAllNodesWithText("Infinity", substring = true).assertCountEquals(0)
        verifiedChecks += "operator_inspector_controls_nan_safe"
    }

    @Test
    fun stage3d_glsl_tab_and_tags() {
        val holder = StudioStateHolder(demoProjectState())
        rule.setContent {
            KinetixTheme(largeTouchTargets = true) {
                Column(Modifier.fillMaxSize()) {
                    Stage3dParticlesGlslSection(
                        holder = holder,
                        effectiveNodeGraph = NodeGraph.passthrough(),
                        layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                        isTier3 = true,
                        activeClipProvider = { null },
                    )
                }
            }
        }
        rule.onNodeWithTag("stage3d_subtab_glsl").assertHeightIsAtLeast(48.dp).performClick()
        rule.onNodeWithTag("glsl_recipe_apply_button").assertExists()
        rule.onNodeWithTag("glsl_recipe_open_editor_button").assertExists()
        rule.onNodeWithTag("glsl_recipe_item_crt_scanlines").assertExists()
        verifiedChecks += "stage3d_glsl_tab_and_tags"
    }

    @Test
    fun text_inspector_range_and_tags() {
        val (project, clipId) = TextClipHelper.createTextClip(demoProjectState(), 0L, "Title")
        val holder = StudioStateHolder(initialProject = project)
        rule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    val clip =
                        holder.timeline.demoState
                            .activeComposition()
                            .clips
                            .getValue(clipId)
                    TextInspectorPanel(holder, clipId, (clip.payload as TextClipPayload).textSource)
                }
            }
        }
        rule.onNodeWithTag("text_inspector_panel").assertExists()
        rule.onNodeWithTag("inspector_slider_text_range_start").performScrollTo().assertExists()
        rule.onNodeWithTag("inspector_slider_text_range_end").performScrollTo().assertExists()
        val before =
            holder.nodeGraph.transientMutationManager
                .snapshot()
                .asMap()
        previewTextOverride(holder, clipId, "fontSizeSp", Float.NaN)
        assertTrue(
            before ==
                holder.nodeGraph.transientMutationManager
                    .snapshot()
                    .asMap(),
        )
        verifiedChecks += "text_inspector_range_and_tags"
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
