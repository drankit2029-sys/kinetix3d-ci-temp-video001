package com.kinetix3d.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.KinetixPluginRegistry
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.OperatorSearchIndex
import com.kinetix3d.ui.inspector.Stage3dParticlesGlslSection
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.assertTrue

/** TASK-030 WS-3: secondary sheets keep 48.dp targets and use the compact-landscape budget. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task030SecondarySheetA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `preset manager error banner and actions meet 48dp`() {
        composeRule.setContent {
            KinetixTheme {
                PresetPackageManager(
                    onApplyPreset = {},
                    onExportPresetBytes = { _, _ -> },
                    onRequestImportBytes = {},
                    pendingImportBytes = byteArrayOf(1, 2, 3),
                )
            }
        }
        composeRule.onNodeWithContentDescription("Import preset").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription("Dismiss error").assertHeightIsAtLeast(48.dp)
        composeRule.onAllNodes(hasContentDescription("Apply preset", substring = true))[0].assertHeightIsAtLeast(48.dp)
        composeRule.onAllNodes(hasContentDescription("Export preset", substring = true))[0].assertHeightIsAtLeast(48.dp)
    }

    @Test
    @Config(qualifiers = "w480dp-h320dp-420dpi")
    fun `privacy sheet body uses the compact-landscape budget and share is 48dp`() {
        composeRule.setContent {
            KinetixTheme {
                PrivacyComplianceSheet(visible = true, onDismiss = {}, onShareDiagnostics = {})
            }
        }
        composeRule.onNodeWithText("Share PII-Redacted Diagnostics").performScrollTo().assertHeightIsAtLeast(48.dp)
        val heights =
            composeRule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
                .fetchSemanticsNodes()
                .map { it.size.height }
        // Old 0.48f budget at h320 capped the body at ~154dp; the compact-landscape 0.65f budget allows ~208dp.
        val oldCapPx = with(composeRule.density) { 154.dp.roundToPx() }
        val newCapPx = with(composeRule.density) { 209.dp.roundToPx() }
        assertTrue(heights.any { it in oldCapPx..newCapPx }, "body not in the expanded budget: $heights")
    }

    @Test
    @Config(qualifiers = "w480dp-h320dp-420dpi")
    fun `operator search keeps the 140dp list and the 48dp fields`() {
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
        composeRule.onAllNodesWithText("Blur", substring = true)[0].assertHeightIsAtLeast(48.dp)
        val source = File("src/main/kotlin/com/kinetix3d/ui/OperatorDeepSearchSheet.kt").readText()
        assertTrue(source.contains("screenHeightDp < 480) 0.75f"), "compact-landscape 0.75f fraction missing")
        assertTrue(source.contains("height(140.dp)"), "140dp results list changed")
    }

    @Test
    fun `stage3d glsl branch targets meet 48dp`() {
        val holder = StudioStateHolder(demoProjectState())
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize()) {
                    Stage3dParticlesGlslSection(
                        holder = holder,
                        effectiveNodeGraph = NodeGraph.passthrough(),
                        layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                        isTier3 = true,
                        activeClipProvider = { null },
                    )
                }
            }
        }
        composeRule.onNodeWithTag("stage3d_subtab_glsl").performClick()
        composeRule.onAllNodes(hasContentDescription("GLSL recipe", substring = true))[0].assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("glsl_recipe_apply_button").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Open Live GLSL Editor").performScrollTo().assertHeightIsAtLeast(48.dp)
    }
}
