package com.kinetix3d.ui

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.os.Process
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.render.demoClipGraph
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.workspace.WorkspaceFormFactor
import com.kinetix3d.ui.workspace.classifyWorkspaceFormFactor
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * TASK-020 WS-B on-device smoke: curve-editor nav inset gating, trackpad
 * channel disablement in CAMERA/PEN, form-factor parity and in-process PSS
 * metrics consumed by scripts/burst_task_020_sm_m366b.sh.
 */
@RunWith(AndroidJUnit4::class)
class Task020SmokeAndroidTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @After
    fun tearDown() {
        samplePss()
        writeMetrics()
    }

    @Test
    fun curveEditorHostMountsWithBottomNavInset() {
        mountCurveEditor(reserveBottomNavInset = true)
        composeRule.onNodeWithTag("studio_curve_editor_host").assertExists()
    }

    @Test
    fun curveEditorHostMountsWithoutBottomNavInset() {
        mountCurveEditor(reserveBottomNavInset = false)
        composeRule.onNodeWithTag("studio_curve_editor_host").assertExists()
    }

    @Test
    fun trackpadKeyframeStripIsEnabledForTransformModesOnly() {
        composeRule.setContent {
            KinetixTheme {
                OmniTrackpadDeck(
                    modifier = Modifier.fillMaxSize(),
                    targetId = "clip-a",
                    onToggleTransformKeyframe = { _, _, _ -> },
                )
            }
        }
        composeRule.onNodeWithText("MOVE").performClick()
        composeRule.onNodeWithTag("trackpad_strip_keyframe").assertIsEnabled()
        composeRule.onNodeWithText("ROT").performClick()
        composeRule.onNodeWithTag("trackpad_strip_keyframe").assertIsEnabled()

        composeRule.onNodeWithText("CAM").performClick()
        composeRule.onNodeWithTag("trackpad_strip_keyframe").assertIsNotEnabled()
        composeRule.onNodeWithText("PEN").performClick()
        composeRule.onNodeWithTag("trackpad_strip_keyframe").assertIsNotEnabled()
    }

    @Test
    fun studioWindowLayoutKeepsClassifierParityOnDevice() {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = targetContext.resources.configuration
        val widthDp = configuration.screenWidthDp
        val heightDp = configuration.screenHeightDp
        assertEquals(
            classifyStudioFormFactor(widthDp, heightDp).toLegacyLayoutMode(),
            classifyStudioLayout(widthDp, heightDp),
        )
        // AVD/TASK-020 matrix parity points.
        assertEquals(StudioFormFactor.TABLET_LANDSCAPE, classifyStudioFormFactor(900, 490))
        assertEquals(WorkspaceFormFactor.TABLET_LANDSCAPE, classifyWorkspaceFormFactor(900, 490))
        assertEquals(StudioFormFactor.PHONE_LANDSCAPE, classifyStudioFormFactor(540, 360))
        assertEquals(WorkspaceFormFactor.PHONE_LANDSCAPE, classifyWorkspaceFormFactor(540, 360))
    }

    private fun mountCurveEditor(reserveBottomNavInset: Boolean) {
        val holder = StudioStateHolder(initialProject = demoProjectState())
        holder.selectedClipIdState.value = "Winter Olympics"
        composeRule.setContent {
            KinetixTheme {
                StudioCurveEditorHost(
                    modifier = Modifier.fillMaxSize(),
                    holder = holder,
                    effectiveNodeGraph = demoClipGraph(),
                    activeClipProvider = { null },
                    reserveBottomNavInset = reserveBottomNavInset,
                )
            }
        }
        composeRule.waitForIdle()
    }

    /** Samples both [Debug.MemoryInfo] and ActivityManager PSS and keeps the peak. */
    private fun samplePss() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val processInfo =
            activityManager
                .getProcessMemoryInfo(intArrayOf(Process.myPid()))
                .firstOrNull()
        val debugInfo = Debug.MemoryInfo()
        Debug.getMemoryInfo(debugInfo)
        val sample = maxOf(processInfo?.totalPss?.toLong() ?: 0L, debugInfo.totalPss.toLong())
        peakPssKb = maxOf(peakPssKb, sample)
    }

    private fun writeMetrics() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = context.resources.configuration
        val widthDp = configuration.screenWidthDp
        val heightDp = configuration.screenHeightDp
        val formFactor = classifyStudioFormFactor(widthDp, heightDp)
        val outDir = File(context.filesDir, "task020_out").apply { mkdirs() }
        val json =
            JSONObject()
                .put("peak_pss_kb", peakPssKb)
                .put("window_width_dp", widthDp)
                .put("window_height_dp", heightDp)
                .put("form_factor", formFactor.name)
                .put("layout_mode", classifyStudioLayout(widthDp, heightDp).name)
                .put("workspace_form_factor", classifyWorkspaceFormFactor(widthDp, heightDp).name)
        File(outDir, "task020_metrics.json").writeText(json.toString())
    }

    private companion object {
        var peakPssKb = 0L
    }
}
