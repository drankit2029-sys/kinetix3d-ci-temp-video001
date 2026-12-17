package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.KinetixOperatorCatalog
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.coroutines.flow.MutableStateFlow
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

/** TASK-032 AVD UI smoke (API <= 36): shell 48.dp chrome, ToggleControl and unpinned side panel. */
@RunWith(AndroidJUnit4::class)
class Task032UiSmokeAndroidTest {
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
                val outDir = File(context.filesDir, "task032_out").apply { mkdirs() }
                val pass = !hasFailure && verifiedChecks.size >= EXPECTED_CHECKS && peakPssKb in 1 until PSS_LIMIT_KB
                val json =
                    JSONObject()
                        .put("status", if (pass) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task032_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun assert48(label: String) =
        composeRule.onAllNodesWithText(label)[0].assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)

    @Test
    fun shellInspectorAndSidePanelTargetsMeet48dp() {
        var landscape by mutableStateOf(true)
        var showPanel by mutableStateOf(false)
        var layout by mutableStateOf(StudioLayoutMode.MEDIUM_FOLDABLE)
        var committed: Map<String, ParamChannel>? = null
        val holder = StudioStateHolder(demoProjectState())
        val exportFlow = MutableStateFlow<ExportState>(ExportState.Running(progress = 0.4f))
        val fraction = mutableFloatStateOf(0.56f)
        composeRule.setContent {
            KinetixTheme {
                Column {
                    Box(Modifier.height(320.dp)) {
                        if (landscape) {
                            PhoneLandscapeSplitLayout(
                                splitFractionState = fraction,
                                onSplitFractionChange = { fraction.floatValue = it },
                                onResetSplitFraction = {},
                                activeSegment = LandscapeRightSegment.TIMELINE,
                                onSelectSegment = {},
                                previewSlot = { _ -> },
                                timelineSlot = { _ -> },
                                fxInspectorSlot = { _ -> },
                                audioMixerSlot = { _ -> },
                                topBarSlot = { mod -> Box(mod.testTag("smoke_topbar")) },
                            )
                        } else {
                            CompactPortraitShell(
                                compactChrome = true,
                                focusMode = StudioFocusMode.BALANCED,
                                previewSlot = { _ -> },
                                timelineSlot = { _ -> },
                                topBarSlot = { mod -> Box(mod.testTag("smoke_topbar")) },
                            )
                        }
                    }
                    InspectorControl(
                        node = GraphNode("task032_toggle", "kinetix.follow-path"),
                        schema = KinetixOperatorCatalog.byId("kinetix.follow-path")!!,
                        control = InspectorControlSpec.ToggleControl("loop", "Loop", default = false),
                        playheadUsProvider = { 0L },
                        onSelectNode = {},
                        onSplineAction = {},
                        onPreviewOverrides = {},
                        onCommitChannels = { _, params -> committed = params },
                        onToggleKeyframe = { _, _, _ -> },
                        onColorPickRequest = { _, _, _ -> },
                        onTextInputOrModalActiveChange = {},
                    )
                    if (showPanel) {
                        StudioSidePanel(
                            modifier = Modifier.width(240.dp).fillMaxHeight(),
                            showDeckTabs = false,
                            holder = holder,
                            layoutMode = layout,
                            deviceProfile = null,
                            renderGuard = null,
                            exportStateFlow = exportFlow,
                            minTouchTarget = 44.dp,
                            activeClipProvider = { null },
                            rangeStartUs = 0L,
                            rangeEndUs = 0L,
                            rangeDurationUs = 0L,
                            originalSourcePathProvider = { null },
                            activeSourcePathProvider = { null },
                            overlaySourcePathProvider = { null },
                            overlayClipProvider = { null },
                        )
                    } else {
                        ExportActionLeaf(exportFlow, 48.dp, "Export", {}, {}, {}, {})
                        ColorLookRow(activeLook = null, onSelect = {}, onUndo = {}, minTouchTarget = 48.dp)
                    }
                }
            }
        }
        composeRule.onNodeWithTag("smoke_topbar").assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithContentDescription("Active pane: ${LandscapeRightSegment.TIMELINE.fullLabel}")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithContentDescription("Pane menu")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule.runOnIdle { landscape = false }
        composeRule.onNodeWithTag("smoke_topbar").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Loop").assertHeightIsAtLeast(48.dp).performClick()
        composeRule.runOnIdle { assertEquals(1f, committed?.get("loop")?.value) }
        composeRule.runOnIdle { showPanel = true }
        listOf(StudioLayoutMode.MEDIUM_FOLDABLE, StudioLayoutMode.EXPANDED_DESKTOP).forEach { mode ->
            composeRule.runOnIdle { layout = mode }
            listOf("FX", "Media", "Export", "Device", "Audio").forEach { assert48(it) }
        }
        composeRule.runOnIdle { showPanel = false }
        composeRule.onNodeWithText("Cancel").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        composeRule.runOnIdle { exportFlow.value = ExportState.Success("content://task032", 12) }
        composeRule.onNodeWithText("Open").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        listOf("Cine Dusk", "Noir 35", "Undo").forEach { assert48(it) }
        verifiedChecks += listOf("shell_48dp", "toggle_48dp", "side_panel_export_color_48dp")
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120
        const val EXPECTED_CHECKS = 3
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
