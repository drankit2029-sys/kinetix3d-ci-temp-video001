package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.theme.LocalLargeTouchTargets
import com.kinetix3d.ui.timeline.TimelineContextualBar
import com.kinetix3d.ui.timeline.canSplitClipAt
import com.kinetix3d.ui.timeline.safeHasMinDuration
import com.kinetix3d.ui.timeline.safeTrimInTarget
import com.kinetix3d.ui.timeline.safeTrimOutTarget
import com.kinetix3d.ui.workspace.BspMergeAbsorptionScrim
import com.kinetix3d.ui.workspace.BspSizeDp
import com.kinetix3d.ui.workspace.BspSplitModeOverlay
import com.kinetix3d.ui.workspace.WorkspaceBspController
import com.kinetix3d.ui.workspace.WorkspaceBspNode
import com.kinetix3d.ui.workspace.WorkspaceFormFactor
import com.kinetix3d.ui.workspace.WorkspacePaneType
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** TASK-056 WS-2: precision pill, BSP split overlay and timeline contextual bar hardening. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task056PillSplitContextualHardeningTest {
    @get:Rule
    val rule = createComposeRule()

    private fun singleLine(): SemanticsMatcher =
        SemanticsMatcher("single line") { node ->
            val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
            if (action == null) return@SemanticsMatcher false
            val results = mutableListOf<TextLayoutResult>()
            action(results)
            (results.firstOrNull()?.lineCount ?: return@SemanticsMatcher false) <= 1
        }

    private fun singleLineNoEllipsis(): SemanticsMatcher =
        SemanticsMatcher("single line without ellipsis") { node ->
            val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
            if (action == null) return@SemanticsMatcher false
            val results = mutableListOf<TextLayoutResult>()
            action(results)
            val layout = results.firstOrNull() ?: return@SemanticsMatcher false
            layout.lineCount <= 1 && !layout.isLineEllipsized(0)
        }

    private fun hasOnClickLabel(label: String): SemanticsMatcher =
        SemanticsMatcher("OnClick label == $label") { node ->
            node.config.contains(SemanticsActions.OnClick) && node.config[SemanticsActions.OnClick].label == label
        }

    private fun editableText(): String =
        rule
            .onNodeWithTag("precision_dialog_input")
            .fetchSemanticsNode()
            .config[SemanticsProperties.EditableText]
            .text

    private fun setPill(
        valueText: String = "0.500",
        onCommit: (String) -> Unit = {},
    ) {
        rule.setContent {
            KinetixTheme {
                PrecisionValuePill(label = "Opacity", valueText = valueText, onCommit = onCommit)
            }
        }
    }

    // ---- 1. PrecisionValuePill (8) ----------------------------------------

    @Test
    fun `isCommittableNumericDraft rejects incomplete and non-finite drafts`() {
        listOf("", "-", ".", "-.", "NaN", "Infinity").forEach { assertFalse(isCommittableNumericDraft(it), it) }
        listOf("0", "-12.5", "0.500").forEach { assertTrue(isCommittableNumericDraft(it), it) }
    }

    @Test
    fun `filterNumeric enforces the cap and ascii rules`() {
        assertEquals("9".repeat(40), filterNumeric("9".repeat(40)))
        assertEquals(MAX_PRECISION_INPUT_CHARS, filterNumeric("1".repeat(60)).length)
        assertEquals("-5", filterNumeric(" -5"))
        assertEquals("5", filterNumeric("a-5"))
        assertEquals("", filterNumeric("١٢٣"))
        assertEquals("1.23", filterNumeric("1.2.3"))
    }

    @Test
    fun `single char insertion at the cap is rejected while pastes truncate`() {
        setPill(valueText = "1".repeat(48))
        rule.onNodeWithTag("precision_pill").performClick()
        assertEquals(48, editableText().length)
        rule.onNodeWithTag("precision_dialog_input").performTextReplacement("1".repeat(48) + "2")
        assertEquals(48, editableText().length)
        rule.onNodeWithTag("precision_key_neg").performClick()
        assertEquals(48, editableText().length)
        rule.onNodeWithTag("precision_dialog_input").performTextReplacement("9".repeat(60))
        assertEquals(48, editableText().length)
    }

    @Test
    fun `incomplete draft disables ok and exposes the error`() {
        var commits = 0
        setPill(onCommit = { commits++ })
        rule.onNodeWithTag("precision_pill").performClick()
        rule.onNodeWithTag("precision_dialog_input").performTextReplacement("-")
        rule.onNodeWithTag("precision_dialog_ok").assertIsNotEnabled()
        rule
            .onNodeWithTag("precision_dialog_ok")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Enter a number"))
        rule
            .onNodeWithTag("precision_dialog_error")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Text))
        rule
            .onNodeWithTag("precision_dialog_input")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, "Enter a number"))
        rule.onNodeWithTag("precision_dialog_input").performImeAction()
        rule.waitForIdle()
        assertEquals(0, commits)
    }

    @Test
    fun `finite overflow draft shows the finite error`() {
        setPill()
        rule.onNodeWithTag("precision_pill").performClick()
        rule.onNodeWithTag("precision_dialog_input").performTextReplacement("9".repeat(40))
        rule.onNodeWithTag("precision_dialog_ok").assertIsNotEnabled()
        rule
            .onNodeWithTag("precision_dialog_error")
            .assertIsDisplayed()
        rule
            .onNodeWithTag("precision_dialog_ok")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Enter a finite number"))
    }

    @Test
    fun `valid draft commits and dismisses`() {
        val committed = mutableListOf<String>()
        setPill(onCommit = { committed += it })
        rule.onNodeWithTag("precision_pill").performClick()
        rule.onNodeWithTag("precision_dialog_input").performTextReplacement("0.25")
        rule.onNodeWithTag("precision_dialog_ok").performClick()
        rule.waitForIdle()
        assertEquals(listOf("0.25"), committed)
        rule.onNodeWithTag("precision_dialog_ok").assertDoesNotExist()
    }

    @Test
    fun `all deterministic tags exist`() {
        setPill()
        rule.onNodeWithTag("precision_pill").assertExists()
        rule.onNodeWithTag("precision_pill").performClick()
        listOf(
            "precision_dialog_input",
            "precision_dialog_ok",
            "precision_dialog_cancel",
            "precision_key_dot",
            "precision_key_neg",
            "precision_key_clr",
            "precision_key_backspace",
        ).forEach { rule.onNodeWithTag(it).assertExists() }
        (0..9).forEach { rule.onNodeWithTag("precision_key_$it").assertExists() }
        rule.onNodeWithTag("precision_key_backspace").assertContentDescriptionEquals("Backspace")
    }

    @Test
    fun `large touch targets scale the pill`() {
        rule.setContent {
            KinetixTheme(largeTouchTargets = true) {
                PrecisionValuePill(label = "Opacity", valueText = "0.500", minTouchTarget = 44.dp)
            }
        }
        rule.onNodeWithTag("precision_pill").assertHeightIsAtLeast(48.dp)
    }

    // ---- 2. BspSplitModeOverlay (7) ---------------------------------------

    @Test
    fun `merge absorption scrim exposes tag and single line text at two x`() {
        rule.setContent {
            KinetixTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    Box(Modifier.width(144.dp)) {
                        BspMergeAbsorptionScrim(visible = true)
                    }
                }
            }
        }
        rule.onNodeWithTag("bsp_merge_absorption_scrim").assertExists()
        val text = rule.onNodeWithText("Release to Merge", useUnmergedTree = true)
        text.assert(singleLine())
        val textHeight = text.fetchSemanticsNode().size.height
        val maxHeight = with(rule.density) { 28.dp.roundToPx() }
        assertTrue(textHeight <= maxHeight, "text height $textHeight > $maxHeight")
    }

    @Test
    fun `hidden merge scrim does not exist`() {
        rule.setContent { KinetixTheme { BspMergeAbsorptionScrim(visible = false) } }
        rule.onNodeWithTag("bsp_merge_absorption_scrim").assertDoesNotExist()
    }

    @Test
    fun `cancel exits split mode`() {
        val controller = WorkspaceBspController(WorkspaceFormFactor.COMPACT_PORTRAIT)
        assertTrue(controller.enterSplitMode())
        rule.setContent {
            KinetixTheme {
                BspSplitModeOverlay(controller.rootState.value, controller, BspSizeDp(412f, 915f))
            }
        }
        val cancel = rule.onNodeWithTag("bsp_split_mode_cancel")
        cancel.assertExists()
        cancel.assert(hasClickAction())
        cancel.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        cancel.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Text))
        rule.onNodeWithContentDescription("Cancel split mode").performClick()
        rule.waitForIdle()
        assertFalse(controller.splitModeActiveState.value)
    }

    @Test
    fun `large targets scale cancel`() {
        val controller = WorkspaceBspController(WorkspaceFormFactor.COMPACT_PORTRAIT)
        rule.setContent {
            KinetixTheme {
                CompositionLocalProvider(LocalLargeTouchTargets provides true) {
                    BspSplitModeOverlay(controller.rootState.value, controller, BspSizeDp(412f, 915f))
                }
            }
        }
        rule.onNodeWithTag("bsp_split_mode_cancel").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `degenerate containers render and ignore drags safely`() {
        val controller = WorkspaceBspController(WorkspaceFormFactor.COMPACT_PORTRAIT)
        rule.setContent {
            KinetixTheme {
                Column {
                    listOf(BspSizeDp(0f, 0f), BspSizeDp(-10f, -20f), BspSizeDp(Float.NaN, Float.NaN)).forEach { size ->
                        Box(Modifier.width(200.dp).height(150.dp)) {
                            BspSplitModeOverlay(controller.rootState.value, controller, size)
                        }
                    }
                }
            }
        }
        rule.onAllNodesWithTag("bsp_split_mode_overlay").assertCountEquals(3)
        rule.onAllNodesWithTag("bsp_split_mode_overlay")[0].performTouchInput {
            down(center)
            moveBy(Offset(50f, 0f))
            up()
        }
        rule.waitForIdle()
        rule.onAllNodesWithTag("bsp_split_mode_ratio_badge").assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun `two x font keeps status single line and badge in bounds`() {
        val controller = WorkspaceBspController(WorkspaceFormFactor.COMPACT_PORTRAIT)
        rule.setContent {
            KinetixTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    BspSplitModeOverlay(controller.rootState.value, controller, BspSizeDp(320f, 640f))
                }
            }
        }
        val status = rule.onNode(hasContentDescription("Split Mode — Drag any pane"))
        status.assertExists()
        status.assert(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))
        rule.onNodeWithTag("bsp_split_mode_overlay").performTouchInput {
            down(Offset(width * 0.15f, height * 0.5f))
            moveTo(Offset(width * 0.85f, height * 0.5f))
        }
        rule.waitForIdle()
        val badge = rule.onNodeWithTag("bsp_split_mode_ratio_badge").fetchSemanticsNode().boundsInRoot
        assertTrue(badge.left >= 0f, "left ${badge.left}")
        assertTrue(badge.right <= rule.density.run { 320.dp.toPx() } + 0.5f, "right ${badge.right}")
        rule
            .onNode(
                hasAnyAncestor(hasTestTag("bsp_split_mode_ratio_badge")) and hasText("%", substring = true),
                useUnmergedTree = true,
            ).assert(singleLineNoEllipsis())
        rule
            .onNodeWithTag("bsp_split_mode_overlay")
            .performTouchInput { up() }
    }

    @Test
    fun `tablet landscape keeps cancel at 48 and badge clamped`() {
        val controller = WorkspaceBspController(WorkspaceFormFactor.TABLET_LANDSCAPE)
        val root = WorkspaceBspNode.Leaf("viewport", WorkspacePaneType.VIEWPORT)
        rule.setContent {
            KinetixTheme { BspSplitModeOverlay(root, controller, BspSizeDp(840f, 600f)) }
        }
        rule.onNodeWithTag("bsp_split_mode_cancel").assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("bsp_split_mode_overlay").performTouchInput {
            down(Offset(210.dp.toPx(), 300.dp.toPx()))
            moveTo(Offset(390.dp.toPx(), 300.dp.toPx()))
        }
        rule.waitForIdle()
        val badge = rule.onNodeWithTag("bsp_split_mode_ratio_badge").fetchSemanticsNode().boundsInRoot
        assertTrue(badge.left >= 0f, "left ${badge.left}")
        assertTrue(badge.right <= rule.density.run { 840.dp.toPx() } + 0.5f, "right ${badge.right}")
        rule.onNodeWithTag("bsp_split_mode_overlay").performTouchInput { up() }
    }

    // ---- 3. TimelineContextualBar (8) -------------------------------------

    @Test
    fun `split and trim helpers are overflow safe`() {
        assertTrue(canSplitClipAt(Long.MIN_VALUE, Long.MAX_VALUE, 0L, 0L))
        assertFalse(canSplitClipAt(0L, 100L, 50L, 50L))
        assertTrue(canSplitClipAt(0L, 100L, 50L, 40L))
        assertFalse(canSplitClipAt(100L, 0L, 50L, 10L))
        assertFalse(canSplitClipAt(Long.MAX_VALUE - 5, Long.MAX_VALUE, Long.MAX_VALUE - 1, 10L))
        assertFalse(canSplitClipAt(Long.MIN_VALUE, Long.MIN_VALUE + 5, Long.MIN_VALUE + 1, 10L))
        assertFalse(safeHasMinDuration(0L, 100L, 100L))
        assertTrue(safeHasMinDuration(0L, 101L, 100L))
        assertTrue(safeHasMinDuration(Long.MIN_VALUE, Long.MAX_VALUE, 0L))
        assertEquals(90L, safeTrimInTarget(0L, 100L, 10L, 500L))
        assertEquals(500L, safeTrimInTarget(0L, Long.MAX_VALUE, 0L, 500L))
        assertEquals(10L, safeTrimOutTarget(0L, 100L, 10L, 500L))
        assertEquals(100L, safeTrimOutTarget(0L, 100L, 10L, 0L))
        assertEquals(Long.MAX_VALUE - 500L, safeTrimOutTarget(Long.MIN_VALUE, Long.MAX_VALUE, 0L, 500L))
    }

    @Test
    fun `inverted clip bounds disable split`() {
        rule.setContent {
            KinetixTheme { TimelineContextualBar(clipStartUs = 100L, clipEndUs = 0L, playheadUsProvider = { 50L }) }
        }
        rule.onNodeWithTag("contextual_chip_split").assertIsNotEnabled()
        rule.onNodeWithTag("contextual_clip_bar").assertExists()
    }

    @Test
    fun `default targets keep the 44dp baseline`() {
        rule.setContent {
            KinetixTheme {
                TimelineContextualBar(
                    clipStartUs = 0L,
                    clipEndUs = 5_000_000L,
                    playheadUsProvider = { 2_500_000L },
                    minTouchTarget = 44.dp,
                )
            }
        }
        rule.onNodeWithTag("contextual_bar_dismiss").assertHeightIsAtLeast(44.dp)
    }

    @Test
    fun `opt-in large targets scale bar and dismiss`() {
        rule.setContent {
            KinetixTheme {
                CompositionLocalProvider(LocalLargeTouchTargets provides true) {
                    TimelineContextualBar(
                        clipStartUs = 0L,
                        clipEndUs = 5_000_000L,
                        playheadUsProvider = { 2_500_000L },
                        minTouchTarget = 44.dp,
                    )
                }
            }
        }
        rule.onNodeWithTag("contextual_clip_bar").assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("contextual_bar_dismiss").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `all deterministic tags exist and more chip dedupes`() {
        rule.setContent {
            KinetixTheme {
                TimelineContextualBar(clipStartUs = 0L, clipEndUs = 5_000_000L, playheadUsProvider = { 2_500_000L })
            }
        }
        listOf(
            "contextual_clip_bar",
            "contextual_chip_split",
            "contextual_chip_fx",
            "contextual_chip_curve",
            "contextual_chip_mute",
            "contextual_chip_speed",
            "contextual_chip_delete",
            "contextual_chip_more",
            "contextual_bar_dismiss",
        ).forEach { tag -> rule.onNodeWithTag(tag).assertExists() }
        rule.onNodeWithTag("contextual_chip_split").assert(hasOnClickLabel("Split clip"))
        rule.onNodeWithTag("contextual_chip_fx").assert(hasOnClickLabel("Edit effects"))
        rule.onNodeWithTag("contextual_chip_curve").assert(hasOnClickLabel("Edit curve"))
        rule.onNodeWithTag("contextual_chip_speed").assert(hasOnClickLabel("Cycle clip speed"))
        rule.onNodeWithTag("contextual_chip_delete").assert(hasOnClickLabel("Delete clip"))
        val more = rule.onNodeWithTag("contextual_chip_more")
        more.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Text))
        more.assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("More clip actions")))
    }

    @Test
    fun `dismiss exposes description role and closes`() {
        var closed = 0
        rule.setContent {
            KinetixTheme {
                TimelineContextualBar(
                    clipStartUs = 0L,
                    clipEndUs = 5_000_000L,
                    playheadUsProvider = { 2_500_000L },
                    onClose = { closed++ },
                )
            }
        }
        val dismiss = rule.onNodeWithTag("contextual_bar_dismiss")
        val roleMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        dismiss.assert(roleMatcher)
        dismiss.assertContentDescriptionEquals("Dismiss selection")
        dismiss.performClick()
        assertEquals(1, closed)
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun `two x font keeps chips single line`() {
        rule.setContent {
            KinetixTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    TimelineContextualBar(clipStartUs = 0L, clipEndUs = 5_000_000L, playheadUsProvider = { 2_500_000L })
                }
            }
        }
        listOf("Split", "FX", "Curve", "Mute", "Speed", "Delete").forEach { label ->
            rule.onNodeWithText(label, useUnmergedTree = true).assert(singleLineNoEllipsis())
        }
        rule.onNodeWithTag("contextual_bar_dismiss").assertExists()
    }

    @Test
    fun `short clip disables trim rows under large targets`() {
        rule.setContent {
            KinetixTheme {
                CompositionLocalProvider(LocalLargeTouchTargets provides true) {
                    TimelineContextualBar(
                        clipStartUs = 0L,
                        clipEndUs = 100_000L,
                        playheadUsProvider = { 50_000L },
                        clipId = "c1",
                        minClipDurationUs = 500_000L,
                        onTrimCommit = { _, _, _ -> },
                    )
                }
            }
        }
        rule.onNodeWithTag("contextual_chip_more").performClick()
        rule.waitForIdle()
        listOf("contextual_menu_trim_in", "contextual_menu_trim_out").forEach { tag ->
            rule.onNodeWithTag(tag).assertIsNotEnabled()
            rule.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp)
        }
    }
}
