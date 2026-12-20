package com.kinetix3d.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.render.demoKernelGraph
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
 * TASK-048 WS-2: dedicated Wave-048 UI smoke (Compose-rule only, no UI-test-framework deps).
 * Verifies Export Studio quick presets + touch targets, Stage3D lens/light presets,
 * preset share-card paste affordance, and the 380 MB PSS ceiling.
 */
@RunWith(AndroidJUnit4::class)
class Task048UiSmokeAndroidTest {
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
                val dir = context.filesDir.resolve("wave_048_out").apply { mkdirs() }
                dir.resolve("wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun export_quick_presets_respect_touch_targets() {
        var lg by mutableStateOf(false)
        rule.setContent {
            KinetixTheme(largeTouchTargets = lg) {
                ExportStudioSheet(
                    exportStateFlow = MutableStateFlow(ExportState.Idle),
                    onExport = {},
                    onCancel = {},
                    sheetHosted = false,
                    projectId = "task048",
                    sourcePath = "/tmp/task048.mp4",
                )
            }
        }
        rule.onNodeWithTag("export_preset_youtube_1080p60").performScrollTo().performClick()
        rule.onNodeWithTag("export_preset_youtube_1080p60").assertIsSelected()
        rule.onNodeWithTag("export_preset_youtube_1080p60").assertHeightIsAtLeast(44.dp)
        rule.runOnIdle { lg = true }
        rule.onNodeWithTag("export_preset_youtube_1080p60").assertHeightIsAtLeast(48.dp)
        verifiedChecks += "export_quick_presets_respect_touch_targets"
    }

    @Test
    fun stage3d_lens_and_light_presets_apply() {
        val commits = mutableListOf<Stage3DInspectorState>()
        val changes = mutableListOf<Stage3DInspectorState>()
        rule.setContent {
            KinetixTheme {
                Stage3DInspectorPanel(
                    onStateChange = { changes += it },
                    onStateCommit = { commits += it },
                )
            }
        }
        rule.onNodeWithText("CAMERA").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("stage3d_lens_preset_50mm").performClick()
        rule.waitForIdle()
        assertTrue(
            "lens preset did not commit: commits=${commits.size} fov=${commits.map { it.fovDeg }}",
            commits.size == 1 && commits[0].fovDeg == 27.0f,
        )
        rule.onNodeWithText("PBR LIGHT RIG").performClick()
        rule.waitForIdle()
        val rimNodes = rule.onAllNodesWithTag("stage3d_light_preset_rim_light").fetchSemanticsNodes()
        val rimAction = rimNodes.single().config[SemanticsActions.OnClick]
        var returned: Boolean? = null
        rule.runOnUiThread { returned = rimAction.action?.invoke() }
        rule.waitForIdle()
        val afterFirst = "nodes=${rimNodes.size} returned=$returned changes=${changes.size} commits=${commits.size}"
        rule.runOnUiThread { returned = rimAction.action?.invoke() }
        rule.waitForIdle()
        assertTrue(
            "light preset did not commit: $afterFirst | afterSecond returned=$returned " +
                "changes=${changes.size} commits=${commits.size} " +
                "rim=${commits.map { it.rimLight }} key=${commits.map { it.keyLight }}",
            commits.size == 2 && commits[1].rimLight == 1.45f && commits[1].keyLight == 0.85f,
        )
        verifiedChecks += "stage3d_lens_and_light_presets_apply"
    }

    @Test
    fun preset_share_paste_renders_preview() {
        val graph = demoKernelGraph(listOf("glitch"))
        val shareUrl =
            (
                PresetShareCardUiHelper.buildShareCard(
                    title = "Untitled preset",
                    creatorHandle = "@kinetix_creator",
                    graph = graph,
                    useAppScheme = true,
                ) as PresetEncodeState.Ready
            ).shareUrl
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            clipboard?.setPrimaryClip(ClipData.newPlainText("preset", shareUrl))
        }
        rule.setContent {
            KinetixTheme {
                PresetShareCardSheet(
                    visible = true,
                    graph = graph,
                    onDismiss = {},
                    onImportPayload = {},
                    qrEncoder = { null },
                )
            }
        }
        rule.onNodeWithText("Import Link").performClick()
        rule.onNodeWithText("Paste").performScrollTo().performClick()
        rule.onNodeWithText("Import Preset").performScrollTo().assertExists()
        verifiedChecks += "preset_share_paste_renders_preview"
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
