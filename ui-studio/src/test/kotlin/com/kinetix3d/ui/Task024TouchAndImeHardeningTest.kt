package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.KinetixPluginRegistry
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.OperatorSearchIndex
import com.kinetix3d.model.ParametricPolygons
import com.kinetix3d.ui.inspector.ExportTabContent
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** TASK-024 WS-2: export notice, mask scrub/commit and sheet scroll/IME contracts. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task024TouchAndImeHardeningTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun exportTab(
        holder: StudioStateHolder,
        originalPath: () -> String?,
        overlayPath: () -> String? = { null },
        overlayClip: () -> TimelineClipUi? = { null },
        onExport: (ExportRequest) -> Unit = {},
    ) {
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    ExportTabContent(
                        holder = holder,
                        minTouchTarget = 48.dp,
                        exportStateFlow = MutableStateFlow<ExportState>(ExportState.Idle),
                        rangeStartUs = 0L,
                        rangeEndUs = 1_000_000L,
                        rangeDurationUs = 1_000_000L,
                        originalSourcePathProvider = originalPath,
                        activeSourcePathProvider = { null },
                        overlaySourcePathProvider = overlayPath,
                        overlayClipProvider = overlayClip,
                        onExportWithFlush = onExport,
                    )
                }
            }
        }
    }

    @Test
    fun `export notices follow blank and still-image sources and reset on path change`() {
        var path by mutableStateOf<String?>(null)
        var requests = 0
        exportTab(StudioStateHolder(demoProjectState()), originalPath = { path }, onExport = { requests++ })
        composeRule.onNodeWithText("Export 1.0s").performClick()
        composeRule.onNodeWithText("Import a video clip to export").assertExists()
        composeRule.runOnIdle { path = "/tmp/still.webp" }
        composeRule.onNodeWithText("Import a video clip to export").assertDoesNotExist()
        composeRule.onNodeWithText("Export 1.0s").performClick()
        composeRule.onNodeWithText("Still images cannot be exported as video").assertExists()
        assertEquals(0, requests)
    }

    @Test
    fun `composite alongside other effects still fills overlay path and offset`() {
        val holder = StudioStateHolder(demoProjectState())
        holder.nodeGraph.selectedEffectsState.value = listOf("composite", "blur")
        var request: ExportRequest? = null
        exportTab(
            holder,
            originalPath = { "/tmp/clip.mp4" },
            overlayPath = { "/tmp/overlay.mov" },
            overlayClip = { TimelineClipUi("o", "o", 50_000L, 1_000_000L, Color.Red, sourceInUs = 200_000L) },
            onExport = { request = it },
        )
        composeRule.onNodeWithText("Export 1.0s").performClick()
        val req = assertNotNull(request)
        assertEquals("/tmp/overlay.mov", req.overlayPath)
        assertEquals(150_000L, req.overlayPtsOffsetUs)
        assertEquals(listOf("composite", "blur"), req.effects)
    }

    @Test
    fun `mask scrub previews without touching the undo stack and release commits`() {
        // Fallback previews stay keyed by the current polygon id.
        val fallback = maskFeatherPreview(null, "Title", 0.05f)
        assertEquals(setOf("mask-Title"), fallback.keys)
        assertEquals(0.05f, fallback.getValue("mask-Title").feather)
        val opacity = maskOpacityPreview(ParametricPolygons.ellipse("poly-9"), "Title", 2f)
        assertEquals(setOf("poly-9"), opacity.keys)
        assertEquals(1f, opacity.getValue("poly-9").opacity)
        assertEquals(setOf("mask-1"), maskOpacityPreview(null, "", 0.4f).keys)
        val holder = StudioStateHolder(demoProjectState())
        holder.selectedClipIdState.value = "Title"
        composeRule.setContent {
            KinetixTheme {
                MaskInspectorHost(
                    modifier = Modifier.fillMaxWidth(),
                    holder = holder,
                    effectiveNodeGraph = NodeGraph.passthrough(),
                    activeClipProvider = { null },
                    enableScroll = false,
                )
            }
        }
        val feather = composeRule.onNodeWithContentDescription("Feather:", substring = true)
        feather.performTouchInput {
            down(center)
            moveBy(Offset(120f, 0f))
        }
        assertEquals(0, holder.timeline.undoStackDepth)
        composeRule.onNodeWithContentDescription("Feather: 0.00").assertDoesNotExist()
        feather.performTouchInput { up() }
        assertEquals(1, holder.timeline.undoStackDepth)
        val comp = holder.timeline.demoState.activeComposition()
        assertNotNull(comp.polygons["mask-Title"])
    }

    @Test
    @Config(qualifiers = "w412dp-h200dp-420dpi")
    fun `operator search keeps header and a bounded result list at compact height`() {
        composeRule.setContent {
            KinetixTheme {
                OperatorDeepSearchSheet(
                    searchIndex = OperatorSearchIndex(KinetixPluginRegistry.default),
                    onInsertOperator = { _, _ -> },
                    onDismiss = {},
                    onTextInputOrModalActiveChange = {},
                    sheetHosted = false,
                )
            }
        }
        composeRule.onNodeWithContentDescription("Operator search field").performTextInput("blur")
        assertTrue(composeRule.onAllNodesWithText("Blur", substring = true).fetchSemanticsNodes().isNotEmpty())
        val heights =
            composeRule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
                .fetchSemanticsNodes()
                .map { it.size.height }
        assertTrue(with(composeRule.density) { 140.dp.roundToPx() } in heights, "no bounded results list in $heights")
    }

    @Test
    fun `both sheets render when hosted in the bottom sheet`() {
        composeRule.setContent {
            KinetixTheme {
                OperatorDeepSearchSheet(
                    searchIndex = OperatorSearchIndex(KinetixPluginRegistry.default),
                    onInsertOperator = { _, _ -> },
                    onDismiss = {},
                    onTextInputOrModalActiveChange = {},
                )
                LiveGlslEditorSheet(
                    source = "void main() { }",
                    onSourceChange = {},
                    onApply = {},
                    onReset = {},
                    onDismiss = {},
                    onTextInputOrModalActiveChange = {},
                )
            }
        }
        composeRule.onNodeWithContentDescription("Operator search field").assertExists()
        composeRule.onNodeWithText("Apply").assertExists()
    }

    @Composable
    private fun glslSidePanel() {
        LiveGlslEditorSheet(
            source = "void main() { }",
            onSourceChange = {},
            onApply = {},
            onReset = {},
            onDismiss = {},
            onTextInputOrModalActiveChange = {},
            sheetHosted = false,
        )
    }

    @Test
    fun `glsl side panel at compact height renders with a bounded outer scroll`() {
        composeRule.setContent {
            KinetixTheme {
                Box(Modifier.width(400.dp).height(300.dp)) { glslSidePanel() }
            }
        }
        composeRule.onNodeWithText("Apply").assertExists()
        val heights =
            composeRule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
                .fetchSemanticsNodes()
                .map { it.size.height }
        val hostHeightPx = with(composeRule.density) { 300.dp.roundToPx() }
        assertTrue(hostHeightPx in heights, "outer compact scroll missing in $heights")
    }

    @Test
    fun `glsl sheet inside an unbounded scroll host never nests vertical scroll`() {
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.width(400.dp).height(600.dp).verticalScroll(rememberScrollState())) {
                    glslSidePanel()
                }
            }
        }
        composeRule.onNodeWithText("Live GLSL").assertExists()
    }
}
