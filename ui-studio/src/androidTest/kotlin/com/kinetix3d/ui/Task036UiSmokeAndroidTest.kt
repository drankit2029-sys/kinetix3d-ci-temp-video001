package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsToggleable
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.timeline.TimelineClipContextMenu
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
 * TASK-036 AVD UI smoke (API <= 36 only): low-RAM export actions, particle physics
 * toggleable targets, the clip context-menu row and the Stage 3D inspector controls
 * all meet the 48.dp touch-target floor. No Compose SDK 37 APIs are exercised.
 */
@RunWith(AndroidJUnit4::class)
class Task036UiSmokeAndroidTest {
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
                val outDir = File(context.filesDir, "task036_out").apply { mkdirs() }
                val pass = !hasFailure && verifiedChecks.size >= EXPECTED_CHECKS && peakPssKb in 1 until PSS_LIMIT_KB
                val json =
                    JSONObject()
                        .put("status", if (pass) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task036_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun lowRamExportActionsMeet48Dp() {
        val exportState =
            MutableStateFlow<ExportState>(
                ExportState.Running(progress = 0.4f, completedFrames = 10, totalFrames = 25, etaSeconds = 12),
            )
        composeRule.setContent {
            KinetixTheme {
                LowRamExportProgressScreen(exportStateFlow = exportState, onCancel = {}, projectLabel = "QA smoke")
            }
        }
        composeRule.onNodeWithTag("low_ram_export_root").assertExists()
        composeRule.onNodeWithText("Cancel").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeRule.runOnIdle { exportState.value = ExportState.Success(uri = "content://out.mp4", frames = 25) }
        listOf("Open", "Share", "Done").forEach { label ->
            composeRule.onNodeWithText(label).performScrollTo().assertHeightIsAtLeast(48.dp)
        }
        verifiedChecks += "low_ram_export_actions_48dp"
    }

    @Test
    fun particlesPhysicsGroundPlaneIsToggleableAt48Dp() {
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Particles3DPhysicsPanel(layoutMode = StudioLayoutMode.COMPACT_PORTRAIT)
                }
            }
        }
        composeRule
            .onNodeWithText("Ground plane")
            .performScrollTo()
            .assertIsToggleable()
            .assertHeightIsAtLeast(48.dp)
        verifiedChecks += "particles_ground_plane_toggleable_48dp"
    }

    @Test
    fun clipContextMenuRowMeets48Dp() {
        composeRule.setContent {
            KinetixTheme {
                Box(Modifier.fillMaxSize()) {
                    TimelineClipContextMenu(expanded = true, onDismissRequest = {}, onOpenNodeStudio = {})
                }
            }
        }
        composeRule.onNodeWithTag("clip_long_press_open_node_comp").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        verifiedChecks += "clip_context_menu_row_48dp"
    }

    @Test
    fun stage3dInspectorControlsMeet48Dp() {
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Stage3DInspectorPanel(
                        loadedModelName = "model.glb",
                        onRemoveGlb = {},
                        glbError = "bad header",
                    )
                }
            }
        }
        listOf("stage3d_replace_glb", "stage3d_clear_glb", "stage3d_reset_camera").forEach { tag ->
            composeRule
                .onNodeWithTag(tag)
                .performScrollTo()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
        }
        composeRule.onNodeWithText("CAMERA").performScrollTo().performClick()
        composeRule
            .onNodeWithContentDescription("Insert 3D camera keyframe")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
        composeRule.onNodeWithText("Key Camera").assertExists()
        composeRule.onNodeWithText("PBR LIGHT RIG").performScrollTo().performClick()
        composeRule
            .onNodeWithText("Auto-IBL probe")
            .performScrollTo()
            .assertIsToggleable()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("TRANSPARENCY").performScrollTo().performClick()
        composeRule
            .onNodeWithText("WBOIT (weighted blended OIT)")
            .performScrollTo()
            .assertIsToggleable()
            .assertHeightIsAtLeast(48.dp)
        verifiedChecks += "stage3d_inspector_controls_48dp"
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120 // 380 MB
        const val EXPECTED_CHECKS = 3
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
