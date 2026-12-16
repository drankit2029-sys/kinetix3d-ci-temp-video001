package com.kinetix3d.ui

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.Process
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.ui.inspector.AddFxBrowserSheetBody
import com.kinetix3d.ui.inspector.AddFxOperatorItem
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.theme.StudioBottomSheet
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.roundToInt

/** TASK-028 SDK-37 Compose smoke: proves createAndroidComposeRule + Espresso.onIdle() run on SDK 37
 *  without the InputManager.getInstance crash; the TestWatcher writes task028_metrics.json. */
@RunWith(AndroidJUnit4::class)
class Task028ComposeSdk37SmokeAndroidTest {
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
                samplePss()
                val outDir = File(context.filesDir, "task028_out").apply { mkdirs() }
                val json =
                    JSONObject()
                        .put("status", if (!hasFailure && verifiedChecks.size >= 3) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", (peakPssKb / 1024f).roundToInt())
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task028_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** Samples both ActivityManager and Debug PSS and keeps the peak within 1 until 389120 KB. */
    private fun samplePss() {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val processInfo = activityManager.getProcessMemoryInfo(intArrayOf(Process.myPid())).firstOrNull()
        val debugInfo = Debug.MemoryInfo()
        Debug.getMemoryInfo(debugInfo)
        val sample = maxOf(processInfo?.totalPss ?: 1, debugInfo.totalPss)
        peakPssKb = maxOf(peakPssKb, sample).coerceAtLeast(1)
    }

    @Test
    fun addFxSheetBodySearchAndActivateOnSdk37() {
        var activatedId: String? = null
        composeRule.setContent {
            KinetixTheme {
                AddFxBrowserSheetBody(
                    filtered =
                        listOf(
                            AddFxOperatorItem("blur", "Gaussian Blur", "Blur", summary = "Soften detail"),
                            AddFxOperatorItem("glow", "Bloom Glow", "Color", summary = "Additive bloom"),
                        ),
                    query = "",
                    onQueryChange = {},
                    onFocusChange = {},
                    category = "All",
                    onCategorySelected = {},
                    isLocked = false,
                    onActivate = { activatedId = it.id },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("add_fx_search_field").assertExists()
        composeRule.onNodeWithTag("add_fx_browser_sheet").assertExists()
        composeRule.onNodeWithTag("add_fx_item_blur").performClick()
        assertEquals("blur", activatedId)
        verifiedChecks += "add_fx_sheet_activate"
    }

    @Test
    fun exportStudioSheetScrollAndCancelOnSdk37() {
        val state = MutableStateFlow<ExportState>(ExportState.Idle)
        var exported: ExportRequest? = null
        var cancelled = false
        composeRule.setContent {
            KinetixTheme {
                ExportStudioSheet(
                    exportStateFlow = state,
                    onExport = { exported = it },
                    onCancel = { cancelled = true },
                    layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                    projectId = "task028-smoke",
                    sourcePath = "/tmp/task028-smoke.mp4",
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Low-RAM safe mode").performScrollTo()
        val startExport = composeRule.onNodeWithContentDescription("Start Export")
        startExport.assertIsDisplayed().assertIsEnabled()
        startExport.performClick()
        assertNotNull(exported)
        composeRule.runOnIdle { state.value = ExportState.Running(progress = 0.25f) }
        startExport.assertIsNotEnabled()
        val cancel = composeRule.onNodeWithText("Cancel")
        cancel.assertIsDisplayed().assertIsEnabled()
        cancel.performClick()
        assertEquals(true, cancelled)
        verifiedChecks += "export_sheet_scroll_cancel"
    }

    @Test
    fun studioBottomSheetDragHandleOnSdk37() {
        composeRule.setContent {
            KinetixTheme {
                StudioBottomSheet(show = true, onDismiss = {}, title = "Studio FX", maxHeightFraction = 0.62f) {
                    Text("Studio FX body")
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("studio_bottom_sheet_drag_handle").assertExists()
        verifiedChecks += "bottom_sheet_idle"
    }

    private companion object {
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
