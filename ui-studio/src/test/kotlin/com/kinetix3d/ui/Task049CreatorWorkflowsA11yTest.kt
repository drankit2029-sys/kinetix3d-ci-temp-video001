package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNode
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.BuiltInTransitions
import com.kinetix3d.model.KinetixPluginRegistry
import com.kinetix3d.model.OperatorSearchIndex
import com.kinetix3d.model.PresetBundle
import com.kinetix3d.model.PresetKind
import com.kinetix3d.model.StarterTemplateCatalog
import com.kinetix3d.render.demoKernelGraph
import com.kinetix3d.ui.theme.KinetixTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TASK-049 WS-2: creator search, preset manager and starter template browser polish/a11y. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task049CreatorWorkflowsA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val searchIndex = OperatorSearchIndex(KinetixPluginRegistry.default)

    private fun categoryChip(label: String) = composeRule.onNode(hasText(label) and hasClickAction())

    // ---- 1. OperatorDeepSearchSheet (6) -------------------------------------

    @Test
    fun `clear search button appears at 48dp with a query and clears it`() {
        composeRule.setContent {
            KinetixTheme {
                OperatorDeepSearchSheet(
                    searchIndex = searchIndex,
                    onInsertOperator = { _, _ -> },
                    onDismiss = {},
                    onTextInputOrModalActiveChange = {},
                    sheetHosted = false,
                )
            }
        }
        composeRule.onNodeWithContentDescription("Clear operator search").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Operator search field").performTextInput("blur")
        composeRule.onNodeWithContentDescription("Clear operator search").assertExists().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription("Clear operator search").performClick()
        composeRule.onNodeWithText("Search operators…").assertExists()
    }

    @Test
    fun `ime search action inserts the top hit`() {
        var inserted: Pair<String, String?>? = null
        composeRule.setContent {
            KinetixTheme {
                OperatorDeepSearchSheet(
                    searchIndex = searchIndex,
                    onInsertOperator = { id, mode -> inserted = id to mode },
                    onDismiss = {},
                    onTextInputOrModalActiveChange = {},
                    sheetHosted = false,
                )
            }
        }
        composeRule.onNodeWithContentDescription("Operator search field").performTextInput("blur")
        composeRule.onNodeWithContentDescription("Operator search field").performImeAction()
        val topHit = searchOperators(searchIndex, "blur", null).first()
        assertEquals(topHit.schema.id to topHit.matchedModeId, inserted)
    }

    @Test
    fun `result count is a polite live region and updates`() {
        composeRule.setContent {
            KinetixTheme {
                OperatorDeepSearchSheet(
                    searchIndex = searchIndex,
                    onInsertOperator = { _, _ -> },
                    onDismiss = {},
                    onTextInputOrModalActiveChange = {},
                    sheetHosted = false,
                )
            }
        }
        composeRule.onNodeWithText("0 operators").assertExists()
        composeRule.onNodeWithContentDescription("Operator search field").performTextInput("blur")
        val expected = searchOperators(searchIndex, "blur", null).size
        val label = if (expected == 1) "1 operator" else "$expected operators"
        val node = composeRule.onNodeWithText(label).assertExists().fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, node.config[SemanticsProperties.LiveRegion])
    }

    @Test
    fun `narrow 360dp at 2x font scale renders matched mode pill`() {
        val modeHit = searchOperators(searchIndex, "blur", null).first { it.matchedModeId != null }
        val modeLabel = requireNotNull(matchedModeLabel(modeHit))
        composeRule.setContent {
            KinetixTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f),
                ) {
                    Box(Modifier.width(360.dp)) {
                        OperatorDeepSearchSheet(
                            searchIndex = searchIndex,
                            onInsertOperator = { _, _ -> },
                            onDismiss = {},
                            onTextInputOrModalActiveChange = {},
                            sheetHosted = false,
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithContentDescription("Operator search field").performTextInput("blur")
        composeRule.onNodeWithText(modeHit.schema.displayName).assertExists()
        composeRule.onAllNodesWithText(modeLabel).assertCountEquals(1)
    }

    @Test
    fun `reopening the sheet resets query and category filter`() {
        var visible by mutableStateOf(true)
        composeRule.setContent {
            KinetixTheme {
                OperatorDeepSearchSheet(
                    searchIndex = searchIndex,
                    onInsertOperator = { _, _ -> },
                    onDismiss = {},
                    onTextInputOrModalActiveChange = {},
                    visible = visible,
                    sheetHosted = false,
                )
            }
        }
        composeRule.onNodeWithContentDescription("Operator search field").performTextInput("blur")
        categoryChip("Color").performClick()
        composeRule.runOnIdle { visible = false }
        composeRule.waitForIdle()
        composeRule.runOnIdle { visible = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Search operators…").assertExists()
        composeRule.onNode(hasText("All") and hasClickAction()).assertExists()
    }

    @Test
    fun `category filter narrows results and updates the live count`() {
        composeRule.setContent {
            KinetixTheme {
                OperatorDeepSearchSheet(
                    searchIndex = searchIndex,
                    onInsertOperator = { _, _ -> },
                    onDismiss = {},
                    onTextInputOrModalActiveChange = {},
                    sheetHosted = false,
                )
            }
        }
        composeRule.onNodeWithContentDescription("Operator search field").performTextInput("a")
        val allHits = searchOperators(searchIndex, "a", null)
        val category = allHits.first().schema.category
        val filtered = allHits.filter { it.schema.category == category }
        val label = category.name.lowercase().replaceFirstChar { it.uppercase() }
        categoryChip(label).performClick()
        val countLabel = if (filtered.size == 1) "1 operator" else "${filtered.size} operators"
        composeRule.onNodeWithText(countLabel).assertExists()
    }

    // ---- 2. PresetPackageManager (5) ----------------------------------------

    private val rackPreset =
        PresetBundle(kind = PresetKind.RACK, name = "Rack A", graph = demoKernelGraph(listOf("glitch")))
    private val nodePreset =
        PresetBundle(kind = PresetKind.NODE_GRAPH, name = "Node A", graph = demoKernelGraph(listOf("blur")))
    private val transitionPreset = BuiltInTransitions.all.first().copy(name = "Transition A")

    @Test
    fun `kind filter narrows rows and keeps 48dp targets`() {
        composeRule.setContent {
            KinetixTheme {
                PresetPackageManager(
                    onApplyPreset = {},
                    onExportPresetBytes = { _, _ -> },
                    onRequestImportBytes = {},
                    builtInPresets = listOf(rackPreset, nodePreset),
                    userPresets = listOf(transitionPreset),
                )
            }
        }
        composeRule.onNodeWithContentDescription("Apply preset Rack A").assertExists()
        composeRule.onNodeWithContentDescription("Apply preset Transition A").assertExists()
        categoryChip("Rack").assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNodeWithContentDescription("Apply preset Rack A").assertExists()
        composeRule.onNodeWithContentDescription("Apply preset Node A").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Apply preset Transition A").assertDoesNotExist()
        categoryChip("All").performClick()
        composeRule.onNodeWithContentDescription("Apply preset Node A").assertExists()
    }

    @Test
    fun `apply shows a polite applied banner that auto clears`() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            KinetixTheme {
                PresetPackageManager(
                    onApplyPreset = {},
                    onExportPresetBytes = { _, _ -> },
                    onRequestImportBytes = {},
                    builtInPresets = listOf(rackPreset),
                )
            }
        }
        composeRule.onNodeWithContentDescription("Apply preset Rack A").performScrollTo().performClick()
        composeRule.mainClock.advanceTimeByFrame()
        val banner = composeRule.onNodeWithText("Applied Rack A").assertExists().fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, banner.config[SemanticsProperties.LiveRegion])
        composeRule.mainClock.advanceTimeBy(2_100L)
        composeRule.onNodeWithText("Applied Rack A").assertDoesNotExist()
    }

    @Test
    fun `duplicate import is guarded with a polite notice`() {
        composeRule.mainClock.autoAdvance = false
        var pending by mutableStateOf<ByteArray?>(null)
        composeRule.setContent {
            KinetixTheme {
                PresetPackageManager(
                    onApplyPreset = {},
                    onExportPresetBytes = { _, _ -> },
                    onRequestImportBytes = {},
                    builtInPresets = emptyList(),
                    pendingImportBytes = pending,
                )
            }
        }
        val bytes = encodePresetBundle(rackPreset)
        composeRule.runOnIdle { pending = bytes }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Apply preset Rack A").assertExists()
        composeRule.runOnIdle { pending = bytes.copyOf() }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        val notice = composeRule.onNodeWithText("Preset Rack A already imported").assertExists().fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, notice.config[SemanticsProperties.LiveRegion])
        composeRule.onNodeWithContentDescription("Apply preset Rack A").assertExists()
    }

    @Test
    fun `narrow 360dp at 2x font scale stacks rows with 48dp buttons`() {
        composeRule.setContent {
            KinetixTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f),
                ) {
                    Box(Modifier.width(360.dp)) {
                        PresetPackageManager(
                            onApplyPreset = {},
                            onExportPresetBytes = { _, _ -> },
                            onRequestImportBytes = {},
                            builtInPresets = listOf(rackPreset),
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithContentDescription("Apply preset Rack A").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription("Export preset Rack A").performScrollTo().assertHeightIsAtLeast(48.dp)
        assertTrue(
            composeRule.onAllNodesWithText("node(s)", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun `corrupt import surfaces an error banner that dismisses`() {
        var pending by mutableStateOf<ByteArray?>(byteArrayOf(1, 2, 3, 4))
        composeRule.setContent {
            KinetixTheme {
                PresetPackageManager(
                    onApplyPreset = {},
                    onExportPresetBytes = { _, _ -> },
                    onRequestImportBytes = {},
                    builtInPresets = emptyList(),
                    pendingImportBytes = pending,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Dismiss error").assertExists().performClick()
        composeRule.onNodeWithContentDescription("Dismiss error").assertDoesNotExist()
        pending = byteArrayOf(5, 6)
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Dismiss error").assertExists()
    }

    // ---- 3. StarterTemplateGallerySheet (5) ---------------------------------

    private fun setGallery(visible: Boolean = true): () -> Boolean {
        var dismissed = false
        val visibleState = mutableStateOf(visible)
        composeRule.setContent {
            KinetixTheme {
                StarterTemplateGallerySheet(
                    visibleState = visibleState,
                    onSelectTemplate = {},
                    onDismiss = { dismissed = true },
                )
            }
        }
        return { dismissed }
    }

    @Test
    fun `aspect filter counts match the catalog`() {
        setGallery()
        composeRule.onAllNodesWithText("Use Template").assertCountEquals(StarterTemplateCatalog.ALL.size)
        val byAspect = StarterTemplateCatalog.ALL.groupingBy { it.aspectLabel }.eachCount()
        listOf("9:16", "16:9", "1:1").forEach { aspect ->
            categoryChip(aspect).performClick()
            composeRule.onAllNodesWithText("Use Template").assertCountEquals(byAspect.getValue(aspect))
        }
        categoryChip("All").performClick()
        composeRule.onAllNodesWithText("Use Template").assertCountEquals(StarterTemplateCatalog.ALL.size)
    }

    @Test
    fun `close button meets 48dp and dismisses`() {
        val dismissed = setGallery()
        composeRule.onNodeWithContentDescription("Close starter templates").assertHeightIsAtLeast(48.dp).performClick()
        assertTrue(dismissed())
    }

    @Test
    fun `narrow 360dp at 2x font scale keeps card metadata and cta`() {
        composeRule.setContent {
            KinetixTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f),
                ) {
                    Box(Modifier.width(360.dp)) {
                        StarterTemplateGallerySheet(
                            visibleState = mutableStateOf(true),
                            onSelectTemplate = {},
                            onDismiss = {},
                        )
                    }
                }
            }
        }
        assertTrue(composeRule.onAllNodesWithText("Use Template").fetchSemanticsNodes().isNotEmpty())
        val first = StarterTemplateCatalog.ALL.first()
        assertTrue(composeRule.onAllNodesWithText(first.aspectLabel).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    @Config(sdk = [35], qualifiers = "w840dp-h600dp-420dpi")
    fun `wide layout caps sheet width and uses two columns`() {
        setGallery()
        val sheet = composeRule.onNodeWithTag("sheet_starter_templates").fetchSemanticsNode()
        val widthDp = sheet.boundsInRoot.width / sheet.layoutInfo.density.density
        assertTrue("width $widthDp <= 640dp", widthDp <= 640f + 0.5f)
        val ctas = composeRule.onAllNodesWithText("Use Template")
        val first = ctas[0].fetchSemanticsNode().boundsInRoot
        val second = ctas[1].fetchSemanticsNode().boundsInRoot
        assertEquals(first.top, second.top)
        assertTrue("second column starts right of first", second.left > first.left)
    }

    @Test
    fun `hidden sheet excludes close and cta from semantics`() {
        composeRule.setContent {
            KinetixTheme {
                StarterTemplateGallerySheet(
                    visibleState = mutableStateOf(false),
                    onSelectTemplate = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.onNodeWithContentDescription("Close starter templates").assertDoesNotExist()
        composeRule.onAllNodesWithText("Use Template").assertCountEquals(0)
    }
}
