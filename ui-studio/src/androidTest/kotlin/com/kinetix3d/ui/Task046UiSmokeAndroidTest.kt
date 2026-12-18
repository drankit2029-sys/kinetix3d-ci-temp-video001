package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.TextClipHelper
import com.kinetix3d.model.TextClipPayload
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.round

@RunWith(AndroidJUnit4::class)
class Task046UiSmokeAndroidTest {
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
                val dir = context.filesDir.resolve("wave_046_out").apply { mkdirs() }
                dir.resolve("wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun text_inspector_panel_tags_present() {
        val (project, clipId) = TextClipHelper.createTextClip(demoProjectState(), 0L, "Title")
        val holder = StudioStateHolder(initialProject = project)
        rule.setContent {
            KinetixTheme {
                val clip =
                    holder.timeline.demoState
                        .activeComposition()
                        .clips
                        .getValue(clipId)
                TextInspectorPanel(holder, clipId, (clip.payload as TextClipPayload).textSource)
            }
        }
        listOf(
            "text_inspector_panel",
            "text_inspector_title_input",
            "text_font_chip_sans",
            "text_chip_bold",
            "text_chip_italic",
            "text_alignment_bar",
            "text_color_row_fill",
        ).forEach { tag -> rule.onNodeWithTag(tag).assertExists() }
        verifiedChecks += "text_inspector_panel_tags_present"
    }

    @Test
    fun text_inspector_bold_italic_toggle() {
        val (project, clipId) = TextClipHelper.createTextClip(demoProjectState(), 0L, "Title")
        val holder = StudioStateHolder(initialProject = project)
        rule.setContent {
            KinetixTheme {
                val clip =
                    holder.timeline.demoState
                        .activeComposition()
                        .clips
                        .getValue(clipId)
                TextInspectorPanel(holder, clipId, (clip.payload as TextClipPayload).textSource)
            }
        }
        rule.onNodeWithTag("text_chip_bold").performScrollTo().performClick()
        rule.onNodeWithTag("text_chip_italic").performScrollTo().performClick()
        rule.waitForIdle()
        val source =
            (
                holder.timeline.demoState
                    .activeComposition()
                    .clips
                    .getValue(clipId)
                    .payload as TextClipPayload
            ).textSource
        assertTrue(source.bold)
        assertTrue(source.italic)
        verifiedChecks += "text_inspector_bold_italic_toggle"
    }

    @Test
    fun debug_automation_config_defaults() {
        val cfg = DebugAutomationConfig()
        assertNull(cfg.addText2d)
        assertFalse(cfg.splitAtPlayhead)
        assertNull(cfg.trimEndUs)
        assertNull(cfg.importArchivePath)
        verifiedChecks += "debug_automation_config_defaults"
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
