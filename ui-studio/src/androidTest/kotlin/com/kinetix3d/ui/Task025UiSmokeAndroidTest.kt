package com.kinetix3d.ui

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.render.demoClipGraph
import com.kinetix3d.ui.inspector.AddFxBrowserSheetBody
import com.kinetix3d.ui.inspector.AddFxOperatorItem
import com.kinetix3d.ui.inspector.ColorWheelDefaults
import com.kinetix3d.ui.inspector.ColorWheelReadoutCell
import com.kinetix3d.ui.inspector.ColorWheelsSection
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.theme.StudioBottomSheet
import com.kinetix3d.ui.theme.computeEffectiveSheetFraction
import com.kinetix3d.ui.theme.isCompactLandscapeIme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** TASK-025 Tier-2 AVD Compose smoke: sheet/IME policies, inspector insets, fontScale and curve tag. */
@RunWith(AndroidJUnit4::class)
class Task025UiSmokeAndroidTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun policyHelpersAcrossHeightsImeAndNan() {
        for (height in listOf(360, 432, 640)) {
            assertFalse(isCompactLandscapeIme(height, 0))
            assertEquals(height < 480, isCompactLandscapeIme(height, 600))
        }
        assertEquals(0.62f, computeEffectiveSheetFraction(0.62f, false), 1e-4f)
        assertEquals(0.30f, computeEffectiveSheetFraction(0.10f, false), 1e-4f)
        assertEquals(0.75f, computeEffectiveSheetFraction(0.95f, false), 1e-4f)
        assertEquals(0.55f, computeEffectiveSheetFraction(Float.NaN, false), 1e-4f)
        assertEquals(0.85f, computeEffectiveSheetFraction(Float.NaN, true), 1e-4f)
        assertEquals(0.85f, computeEffectiveSheetFraction(0.62f, true), 1e-4f)
        assertEquals(0.88f, computeEffectiveSheetFraction(0.95f, true), 1e-4f)
    }

    @Test
    fun addFxSheetBodySurvivesCompactHeight() {
        val items =
            listOf(
                AddFxOperatorItem("blur", "Gaussian Blur", "Blur", "Gaussian", "Soft optical blur"),
                AddFxOperatorItem("glow", "Bloom Glow", "Color", "Screen", "Additive highlight bloom"),
            )
        composeRule.setContent {
            KinetixTheme {
                Box(Modifier.height(180.dp)) {
                    AddFxBrowserSheetBody(
                        filtered = items,
                        query = "",
                        onQueryChange = {},
                        onFocusChange = {},
                        category = "All",
                        onCategorySelected = {},
                        isLocked = false,
                        onActivate = {},
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        composeRule.onNodeWithTag("add_fx_search_field").assertExists()
        composeRule.onNodeWithTag("add_fx_browser_sheet").assertExists()
        composeRule.onNodeWithTag("add_fx_item_blur").assertExists()
    }

    @Test
    fun bottomSheetKeepsDragHandleAndFractionWithoutIme() {
        composeRule.setContent {
            KinetixTheme {
                CompositionLocalProvider(
                    LocalConfiguration provides
                        Configuration(LocalConfiguration.current).apply {
                            screenHeightDp = 360
                            screenWidthDp = 640
                        },
                ) {
                    StudioBottomSheet(show = true, onDismiss = {}, title = "Add FX", maxHeightFraction = 0.62f) {
                        Box(Modifier.height(24.dp))
                    }
                }
            }
        }
        composeRule.onNodeWithTag("studio_bottom_sheet_drag_handle").assertExists()
        assertEquals(0.62f, computeEffectiveSheetFraction(0.62f, false), 1e-4f)
    }

    @Test
    fun sidePanelAndClipFxStackStayStableAcrossReserveToggle() {
        val holder = StudioStateHolder(initialProject = demoProjectState())
        var reserve by mutableStateOf(true)
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f)) {
                        StudioSidePanel(
                            modifier = Modifier.fillMaxSize(),
                            showDeckTabs = false,
                            compactFxTabs = true,
                            holder = holder,
                            layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                            deviceProfile = null,
                            renderGuard = null,
                            exportStateFlow = MutableStateFlow<ExportState>(ExportState.Idle),
                            minTouchTarget = 44.dp,
                            activeClipProvider = { null },
                            rangeStartUs = 0L,
                            rangeEndUs = 0L,
                            rangeDurationUs = 0L,
                            originalSourcePathProvider = { null },
                            activeSourcePathProvider = { null },
                            overlaySourcePathProvider = { null },
                            overlayClipProvider = { null },
                            effectiveNodeGraph = demoClipGraph(),
                            reserveBottomNavInset = reserve,
                        )
                    }
                    Box(Modifier.weight(1f)) {
                        ClipFxStackPanel(
                            holder = holder,
                            effectiveNodeGraph = demoClipGraph(),
                            activeClipProvider = { null },
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithTag("inspector_pill_fx_stack_content").assertExists()
        // The smoke composition hosts two ClipFxStackPanel instances (side panel + standalone),
        // so assert the exact header count and that it stays stable across the reserve toggle.
        composeRule.onAllNodesWithText("FX Stack", substring = true).assertCountEquals(2)
        composeRule.runOnIdle { reserve = false }
        composeRule.onNodeWithTag("inspector_pill_fx_stack_content").assertExists()
        composeRule.onAllNodesWithText("FX Stack", substring = true).assertCountEquals(2)
    }

    @Test
    fun precisionPillDialogAndColorWheelsAtFontScale15() {
        composeRule.setContent {
            KinetixTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 1.5f)) {
                    Column {
                        PrecisionValuePill(label = "Opacity", valueText = "0.500")
                        PrecisionValuePill(label = "Opacity", valueText = "0.500", compactStacked = true)
                        PrecisionValuePill(label = "Opacity", valueText = "0.500", showLabel = false)
                        Row(Modifier.fillMaxWidth()) {
                            ColorWheelReadoutCell("R", 0.12f, Modifier.weight(1f))
                            ColorWheelReadoutCell("G", 0.34f, Modifier.weight(1f))
                            ColorWheelReadoutCell("B", 0.56f, Modifier.weight(1f))
                        }
                        ColorWheelsSection(
                            nodeId = "smoke",
                            wheels = listOf(ColorWheelDefaults.lift, ColorWheelDefaults.gamma, ColorWheelDefaults.gain),
                            modifier = Modifier.fillMaxWidth().height(320.dp),
                        )
                    }
                }
            }
        }
        composeRule.onAllNodesWithText("0.500").assertCountEquals(3)
        composeRule.onAllNodesWithText("0.12").assertCountEquals(1)
        composeRule.onAllNodesWithText("0.34").assertCountEquals(1)
        composeRule.onAllNodesWithText("0.56").assertCountEquals(1)
        composeRule.onNodeWithText("Lift").assertExists()
        composeRule.onAllNodesWithText("0.500")[0].performClick()
        composeRule.onNodeWithText("OK").assertExists()
        composeRule.onNodeWithText("Cancel").assertExists()
    }

    @Test
    fun curveGraphCanvasTagHasNonZeroBounds() {
        composeRule.setContent {
            KinetixTheme {
                DualModeGraphEditor(
                    modifier = Modifier.fillMaxSize(),
                    curve = KeyframeCurve(listOf(Keyframe(0L, 0f), Keyframe(1_000_000L, 1f))),
                    clipDurationUs = 2_000_000L,
                )
            }
        }
        val bounds = composeRule.onNodeWithTag("curve_graph_canvas").getBoundsInRoot()
        assertTrue(bounds.right > bounds.left && bounds.bottom > bounds.top)
    }
}
