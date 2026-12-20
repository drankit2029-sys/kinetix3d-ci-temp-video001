package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.ui.inspector.InspectorParamSlider
import com.kinetix3d.ui.state.StudioStateHolder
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
import kotlin.math.round

@RunWith(AndroidJUnit4::class)
class Task055UiSmokeAndroidTest {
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
                val dir = context.filesDir.resolve("wave_055_out").apply { mkdirs() }
                dir.resolve("wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun pen_overlay_tags_and_bezier_toggle() {
        rule.setContent {
            KinetixTheme {
                PolygonPenOverlay(
                    modifier = Modifier.fillMaxSize(),
                    initialVertices =
                        listOf(
                            PenVertex(Offset(60f, 200f)),
                            PenVertex(Offset(200f, 200f)),
                            PenVertex(Offset(200f, 360f)),
                        ),
                )
            }
        }
        listOf("pen_action_bar", "pen_pad_corner", "pen_pad_bezier", "pen_pad_close", "pen_pad_undo", "pen_pad_done")
            .forEach { tag -> rule.onNodeWithTag(tag).assertExists() }
        val bezier = rule.onNodeWithTag("pen_pad_bezier")
        bezier.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Off"))
        rule.onNodeWithTag("pen_pad_bezier").performScrollTo().performClick()
        rule
            .onNodeWithTag("pen_pad_bezier")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "On"))
        verifiedChecks += "pen_overlay_tags_and_bezier_toggle"
    }

    @Test
    fun inspector_param_controls_large_target() {
        rule.setContent {
            KinetixTheme(largeTouchTargets = true) {
                Column(Modifier.fillMaxSize()) {
                    InspectorParamSlider(
                        pointerKey = "smoke",
                        tagKey = "smoke",
                        label = "Opacity",
                        valueText = "0.5",
                        min = 0f,
                        max = 1f,
                        currentValue = 0.5f,
                        isInt = false,
                        showKeyframe = true,
                        showReset = true,
                        defaultValue = 1f,
                    )
                }
            }
        }
        rule.onNodeWithTag("inspector_slider_smoke").assertExists()
        listOf("inspector_reset_smoke", "inspector_keyframe_smoke").forEach { tag ->
            val node = rule.onNodeWithTag(tag)
            node.assertExists()
            assertTrue(tag, node.fetchSemanticsNode().size.height >= with(rule.density) { 48.dp.roundToPx() })
        }
        verifiedChecks += "inspector_param_controls_large_target"
    }

    @Test
    fun audio_eq_strip_nan_safe_and_reset() {
        val holder = StudioStateHolder(demoProjectState())
        holder.eqLowDbState.value = Float.NaN
        rule.setContent {
            KinetixTheme { AudioEqStrip(holder) }
        }
        listOf(
            "audio_eq_strip",
            "audio_eq_mute",
            "audio_eq_reset",
            "audio_eq_slider_low",
            "audio_eq_slider_mid",
            "audio_eq_slider_high",
        ).forEach { tag -> rule.onNodeWithTag(tag).assertExists() }
        rule.onNodeWithTag("audio_eq_reset").performClick()
        rule.waitForIdle()
        assertEquals(0f, holder.eqLowDbState.value)
        assertEquals(0f, holder.eqMidDbState.value)
        assertEquals(0f, holder.eqHighDbState.value)
        verifiedChecks += "audio_eq_strip_nan_safe_and_reset"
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
