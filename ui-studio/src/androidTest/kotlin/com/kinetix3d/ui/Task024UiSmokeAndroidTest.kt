package com.kinetix3d.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kinetix3d.model.KinetixPluginRegistry
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.OperatorSearchIndex
import com.kinetix3d.model.ParametricPolygons
import com.kinetix3d.model.PolygonShape
import com.kinetix3d.render.KinetixRenderView
import com.kinetix3d.ui.inspector.ExportTabContent
import com.kinetix3d.ui.state.FilmstripLruCache
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Task024UiSmokeAndroidTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun filmstripTilesRenderThenRevisionInvalidatesToThumbnailFallback() {
        val cache = FilmstripLruCache()
        val sourcePath = "/tmp/task024-ui-smoke.mp4"
        val tile =
            Bitmap
                .createBitmap(FilmstripLruCache.TILE_WIDTH_PX, FilmstripLruCache.TILE_HEIGHT_PX, Bitmap.Config.RGB_565)
                .apply { eraseColor(android.graphics.Color.MAGENTA) }
        repeat(6) { cache.putBitmap(sourcePath, it, tile) }
        val revision = mutableIntStateOf(0)
        val project = demoProjectState().activeComposition().toTimelineProjectUi()
        composeRule.setContent {
            KinetixTheme {
                TimelinePanel(
                    project = project,
                    onPlayheadChange = {},
                    isPlaying = false,
                    onPlayingChange = {},
                    filmstripCache = cache,
                    filmstripRevisionProvider = { revision.intValue },
                    clipSourcePaths = mapOf("Winter Olympics" to sourcePath),
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        val drawn = magentaPixels(composeRule.onRoot().captureToImage())
        assertTrue("filmstrip tiles were not drawn ($drawn magenta px)", drawn > 50)
        composeRule.runOnIdle {
            cache.evictForLowRamExport()
            revision.intValue++
        }
        val afterEvict = magentaPixels(composeRule.onRoot().captureToImage())
        assertEquals("draw revision did not invalidate evicted filmstrip tiles", 0, afterEvict)
    }

    @Test
    fun penIgnoresSecondFingerPreviewsOnReleaseAndCommitsOnDone() {
        val previews = mutableListOf<List<PenVertex>>()
        val commits = mutableListOf<Pair<List<PenVertex>, Boolean>>()
        composeRule.setContent {
            KinetixTheme {
                PolygonPenOverlay(
                    modifier = Modifier.fillMaxSize(),
                    onContourChanged = { vertices, _ -> previews += vertices },
                    onContourCommit = { vertices, closed -> commits += vertices to closed },
                )
            }
        }
        composeRule.onRoot().performTouchInput {
            down(0, Offset(100f, 100f))
            down(1, Offset(400f, 400f))
            moveTo(0, Offset(140f, 120f))
            up(1)
            up(0)
        }
        val preview = previews.last()
        assertEquals("second finger must not add a vertex", 1, preview.size)
        assertEquals(Offset(140f, 120f), preview[0].position)
        assertTrue("release must preview without committing", commits.isEmpty())
        composeRule.onNodeWithContentDescription("Pen Done").performClick()
        assertEquals(preview, commits.single().first)
    }

    @Test
    fun exportInlineNoticeTracksBlankAndStillImageSources() {
        var path by mutableStateOf<String?>(null)
        var requests = 0
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize()) {
                    ExportTabContent(
                        holder = StudioStateHolder(demoProjectState()),
                        minTouchTarget = 48.dp,
                        exportStateFlow = MutableStateFlow<ExportState>(ExportState.Idle),
                        rangeStartUs = 0L,
                        rangeEndUs = 1_000_000L,
                        rangeDurationUs = 1_000_000L,
                        originalSourcePathProvider = { path },
                        activeSourcePathProvider = { null },
                        overlaySourcePathProvider = { null },
                        overlayClipProvider = { null },
                        onExportWithFlush = { requests++ },
                    )
                }
            }
        }
        composeRule.onNodeWithText("Export 1.0s").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("Import a video clip to export").assertExists()
        composeRule.runOnIdle { path = "/tmp/still.webp" }
        composeRule.onNodeWithText("Import a video clip to export").assertDoesNotExist()
        composeRule.onNodeWithText("Export 1.0s").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("Still images cannot be exported as video").assertExists()
        assertEquals(0, requests)
    }

    @Test
    fun maskFallbackPreviewsWithoutUndoThenClipSwitchClearsPolygons() {
        val holder = StudioStateHolder(demoProjectState())
        holder.selectedClipIdState.value = "Title"
        lateinit var view: KinetixRenderView
        composeRule.runOnIdle {
            view = KinetixRenderView(composeRule.activity).also { holder.renderViewState.value = it }
        }
        composeRule.setContent {
            KinetixTheme {
                MaskInspectorHost(Modifier, holder, NodeGraph.passthrough(), { null }, enableScroll = false)
            }
        }
        val feather = composeRule.onNodeWithContentDescription("Feather:", substring = true)
        feather.performTouchInput {
            down(center)
            moveBy(Offset(120f, 0f))
        }
        assertEquals("live scrub must not touch the Undo stack", 0, holder.timeline.undoStackDepth)
        feather.performTouchInput { up() }
        assertEquals(1, holder.timeline.undoStackDepth)
        val comp = holder.timeline.demoState.activeComposition()
        assertTrue(comp.polygons.containsKey("mask-Title"))
        composeRule.runOnIdle {
            view.setPolygons(mapOf("mask-Title" to ParametricPolygons.ellipse("mask-Title")))
            holder.selectedClipIdState.value = "Logo"
        }
        composeRule.runOnIdle {
            assertTrue("clip switch left preview polygons", readPolygons(view).isEmpty())
            view.release()
        }
    }

    @Test
    fun sheetsRemainScrollableAtCompactHeight() {
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize()) {
                    OperatorDeepSearchSheet(
                        searchIndex = OperatorSearchIndex(KinetixPluginRegistry.default),
                        onInsertOperator = { _, _ -> },
                        onDismiss = {},
                        onTextInputOrModalActiveChange = {},
                        modifier = Modifier.height(200.dp),
                        sheetHosted = false,
                    )
                    LiveGlslEditorSheet(
                        source = "void main() { }",
                        onSourceChange = {},
                        onApply = {},
                        onReset = {},
                        onDismiss = {},
                        onTextInputOrModalActiveChange = {},
                        modifier = Modifier.height(300.dp),
                        sheetHosted = false,
                    )
                }
            }
        }
        composeRule.onNodeWithContentDescription("Operator search field").assertExists()
        composeRule.onNodeWithText("Apply").assertExists()
        val heights = verticalScrollHeights()
        val boundedResults = with(composeRule.density) { 140.dp.roundToPx() }
        val glslHost = with(composeRule.density) { 300.dp.roundToPx() }
        assertTrue("no bounded results list in $heights", boundedResults in heights)
        assertTrue("glsl outer compact scroll missing in $heights", glslHost in heights)
    }

    private fun verticalScrollHeights(node: SemanticsNode = composeRule.onRoot().fetchSemanticsNode()): List<Int> {
        val scrollable = node.config.contains(SemanticsProperties.VerticalScrollAxisRange)
        val own = if (scrollable) listOf(node.size.height) else emptyList()
        return own + node.children.flatMap { verticalScrollHeights(it) }
    }

    private fun magentaPixels(image: ImageBitmap): Int {
        val bitmap = image.asAndroidBitmap()
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.count { (it shr 16 and 0xFF) > 200 && (it shr 8 and 0xFF) < 60 && (it and 0xFF) > 200 }
    }

    private fun readPolygons(view: KinetixRenderView): Map<String, PolygonShape> {
        val field = KinetixRenderView::class.java.getDeclaredField("polygons")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        return field.get(view) as Map<String, PolygonShape>
    }
}
