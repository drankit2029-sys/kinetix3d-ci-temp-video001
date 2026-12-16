package com.kinetix3d.ui

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.render.demoClipGraph
import com.kinetix3d.ui.inspector.AddFxBrowserSheetBody
import com.kinetix3d.ui.inspector.AddFxOperatorItem
import com.kinetix3d.ui.inspector.ColorWheelReadoutCell
import com.kinetix3d.ui.inspector.InspectorFxRootPanel
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.theme.StudioBottomSheet
import com.kinetix3d.ui.theme.computeEffectiveSheetFraction
import com.kinetix3d.ui.theme.isCompactLandscapeIme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** TASK-025 WS-2: sheet/IME policy, inspector scroll ownership and fontScale hardening. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task025SheetImeAndInspectorTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val fxItems =
        listOf(
            AddFxOperatorItem("blur", "Gaussian Blur", "Blur", "Gaussian", "Soft optical blur"),
            AddFxOperatorItem("glow", "Bloom Glow", "Color", "Screen", "Additive highlight bloom"),
        )

    @Test
    fun `compact landscape requires short screen and visible ime`() {
        for (height in listOf(360, 432, 640)) {
            assertFalse(isCompactLandscapeIme(height, 0))
            assertEquals(height < 480, isCompactLandscapeIme(height, 600))
        }
    }

    @Test
    fun `effective fraction clamps historically expands compact and falls back for nan`() {
        assertEquals(0.62f, computeEffectiveSheetFraction(0.62f, false))
        assertEquals(0.30f, computeEffectiveSheetFraction(0.10f, false))
        assertEquals(0.75f, computeEffectiveSheetFraction(0.95f, false))
        assertEquals(0.55f, computeEffectiveSheetFraction(Float.NaN, false))
        assertEquals(0.85f, computeEffectiveSheetFraction(Float.NaN, true))
        assertEquals(0.85f, computeEffectiveSheetFraction(0.62f, true))
        assertEquals(0.88f, computeEffectiveSheetFraction(0.95f, true))
    }

    @Test
    fun `add fx sheet body survives 180dp compact height`() {
        composeRule.setContent {
            KinetixTheme {
                Box(Modifier.height(180.dp)) {
                    AddFxBrowserSheetBody(
                        filtered = fxItems,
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
    fun `bottom sheet keeps drag handle and fraction without ime`() {
        assertEquals(0.62f, computeEffectiveSheetFraction(0.62f, false))
        composeRule.setContent {
            KinetixTheme {
                val current = LocalConfiguration.current
                CompositionLocalProvider(
                    LocalConfiguration provides
                        Configuration(current).apply {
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
    }

    @Test
    fun `inspector root without scroll clamps to non scrolling tabs`() {
        val holder = StudioStateHolder(initialProject = demoProjectState())
        var tab by mutableStateOf(1)
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    InspectorFxRootPanel(
                        holder = holder,
                        effectiveNodeGraph = demoClipGraph(),
                        activeClipProvider = { null },
                        layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                        minTouchTarget = 44.dp,
                        selectedTab = tab,
                        enableScroll = false,
                        reserveBottomNavInset = false,
                    )
                }
            }
        }
        composeRule.onNodeWithTag("inspector_pill_fx_stack_content").assertExists()
        composeRule.runOnIdle { tab = 3 }
        composeRule.onNodeWithTag("inspector_pill_fx_stack_content").assertExists()
    }

    @Composable
    private fun sidePanelFixture(
        holder: StudioStateHolder,
        reserveBottomNavInset: Boolean,
    ) {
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
            reserveBottomNavInset = reserveBottomNavInset,
        )
    }

    @Test
    fun `side panel owns single bottom nav inset across reserve toggle`() {
        val holder = StudioStateHolder(initialProject = demoProjectState())
        var reserve by mutableStateOf(true)
        composeRule.setContent {
            KinetixTheme { sidePanelFixture(holder, reserve) }
        }
        composeRule.onNodeWithTag("inspector_pill_fx_stack_content").assertExists()
        composeRule.runOnIdle { reserve = false }
        composeRule.onNodeWithTag("inspector_pill_fx_stack_content").assertExists()
    }

    @Test
    fun `clip fx stack header renders with retained start padding`() {
        val holder = StudioStateHolder(initialProject = demoProjectState())
        composeRule.setContent {
            KinetixTheme {
                ClipFxStackPanel(holder = holder, effectiveNodeGraph = demoClipGraph(), activeClipProvider = { null })
            }
        }
        composeRule.onNodeWithText("FX Stack", substring = true).assertExists()
        assertEquals(6.dp, ClipFxStackTitleStartPadding)
    }

    @Test
    fun `color wheel readout keeps numeric text at 15x font scale`() {
        composeRule.setContent {
            KinetixTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 1.5f)) {
                    Row(Modifier.fillMaxWidth()) {
                        ColorWheelReadoutCell("R", 0.12f, Modifier.weight(1f))
                        ColorWheelReadoutCell("G", 0.34f, Modifier.weight(1f))
                        ColorWheelReadoutCell("B", 0.56f, Modifier.weight(1f))
                    }
                }
            }
        }
        composeRule.onAllNodesWithText("0.12").assertCountEquals(1)
        composeRule.onAllNodesWithText("0.34").assertCountEquals(1)
        composeRule.onAllNodesWithText("0.56").assertCountEquals(1)
    }

    @Test
    fun `precision pill keeps numeric readout at 15x font scale and opens dialog`() {
        composeRule.setContent {
            KinetixTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 1.5f)) {
                    Column {
                        PrecisionValuePill(label = "Opacity", valueText = "0.500")
                        PrecisionValuePill(label = "Opacity", valueText = "0.500", compactStacked = true)
                        PrecisionValuePill(label = "Opacity", valueText = "0.500", showLabel = false)
                    }
                }
            }
        }
        composeRule.onAllNodesWithText("0.500").assertCountEquals(3)
        composeRule.onAllNodesWithText("0.500")[0].performClick()
        composeRule.onNodeWithText("OK").assertExists()
        composeRule.onNodeWithText("Cancel").assertExists()
    }

    @Test
    fun `curve graph canvas tag has non zero bounds`() {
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
