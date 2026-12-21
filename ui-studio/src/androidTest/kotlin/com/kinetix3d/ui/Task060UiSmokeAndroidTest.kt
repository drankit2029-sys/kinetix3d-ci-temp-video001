package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
import kotlin.math.abs
import kotlin.math.round

@RunWith(AndroidJUnit4::class)
class Task060UiSmokeAndroidTest {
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
                val dir = context.filesDir.resolve("wave_060_out").apply { mkdirs() }
                dir.resolve("wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun stage3d_ibl_mode_and_bokeh_controls() {
        var committed: Stage3DInspectorState? = null
        rule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Stage3DInspectorPanel(
                        initial = Stage3DInspectorState(),
                        onStateCommit = { committed = it },
                    )
                }
            }
        }
        rule.onNodeWithText("PBR LIGHT RIG").performScrollTo().performClick()
        rule
            .onNodeWithTag("stage3d_ibl_mode_sh_l2")
            .performScrollTo()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        rule.waitForIdle()
        assertEquals(IBL_PROBE_SH_L2, committed?.iblProbeMode)
        rule.onNodeWithText("CAMERA").performScrollTo().performClick()
        rule.onNodeWithTag("stage3d_focus_distance").performScrollTo().assertExists()
        rule.onNodeWithTag("stage3d_aperture_bokeh").performScrollTo().assertExists()
        verifiedChecks += "stage3d_ibl_mode_and_bokeh_controls"
    }

    @Test
    fun particles3d_tier1_50k_cap_and_bokeh_section() {
        rule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Particles3DPhysicsPanel(isTier3 = false)
                }
            }
        }
        rule.onNodeWithText("50k exp", substring = true).performScrollTo().assertExists()
        val header = rule.onNodeWithTag("particles3d_culling_bokeh_header")
        header.performScrollTo().assertHeightIsAtLeast(48.dp)
        header.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        header.performClick()
        rule.waitForIdle()
        header.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        rule.onNodeWithTag("particles3d_toggle_bokeh_dof").performScrollTo().performClick()
        verifiedChecks += "particles3d_tier1_50k_cap_and_bokeh_section"
    }

    @Test
    fun stage3d_viewport_projection_roundtrip() {
        val vp = Stage3DViewportMath.buildViewProjectionMatrix(Stage3DCamera(), aspectRatio = 16f / 9f)
        assertEquals(16, vp.size)
        assertTrue(vp.all { it.isFinite() })
        val center = Stage3DViewportMath.projectPointToViewport(0f, 0f, 0f, vp, 1280f, 720f)
        assertTrue(center != null)
        val c = center!!
        assertTrue("x ${c.x}", abs(c.x - 640f) <= 2f)
        assertTrue("y ${c.y}", abs(c.y - 360f) <= 2f)
        val behind = Stage3DViewportMath.projectPointToViewport(0f, 0f, 1_000_000f, vp, 1280f, 720f)
        assertTrue(behind == null)
        verifiedChecks += "stage3d_viewport_projection_roundtrip"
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
