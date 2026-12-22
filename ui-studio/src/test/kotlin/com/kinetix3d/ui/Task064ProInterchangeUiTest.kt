package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.InterchangeDiagnostic
import com.kinetix3d.model.InterchangeDiagnosticCode
import com.kinetix3d.model.InterchangeExportResult
import com.kinetix3d.model.InterchangeFormat
import com.kinetix3d.model.InterchangeImportResult
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.theme.StudioThemeId
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val LONG_SEQUENCE_NAME = "Resolve_Conform_Editorial_Sequence_v12_final_master"
private const val LONG_FILE_NAME = "kinetix_editorial_interchange_export_2026_12_23_final.otio"

/**
 * TASK-064 WS-2: interchange state reducers/formatters plus the Obsidian/Studio
 * interchange panel (format chips, direction toggle, option switches, two-tap
 * apply confirmation, banners, diagnostics cap, touch targets, focus, RTL,
 * per-viewport text-fit and fontScale stacking).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task064ProInterchangeUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    // ------------------------------------------------------------------
    // Fixtures & helpers
    // ------------------------------------------------------------------

    private fun sampleDiagnostic(
        code: InterchangeDiagnosticCode = InterchangeDiagnosticCode.UNSAFE_MEDIA_URI,
        message: String = "Media URI was rejected and cleared",
        location: String? = "clip-1",
    ): InterchangeDiagnostic = InterchangeDiagnostic(code = code, message = message, location = location)

    private fun exportResult(
        format: InterchangeFormat = InterchangeFormat.OTIO,
        byteSize: Int = 1536,
        diagnostics: List<InterchangeDiagnostic> = emptyList(),
    ): InterchangeExportResult =
        InterchangeExportResult(
            format = format,
            payload = "<payload>",
            byteSize = byteSize,
            trackCount = 2,
            clipCount = 12,
            transitionCount = 1,
            markerCount = 3,
            assetCount = 5,
            diagnostics = diagnostics,
        )

    private fun importResult(
        diagnostics: List<InterchangeDiagnostic> = emptyList(),
        detectedFormat: InterchangeFormat? = InterchangeFormat.OTIO,
    ): InterchangeImportResult =
        InterchangeImportResult(
            composition = null,
            mediaPool = emptyList(),
            markers = emptyList(),
            diagnostics = diagnostics,
            detectedFormat = detectedFormat,
        )

    private fun sampleState(
        selectedFormat: InterchangeFormat = InterchangeFormat.OTIO,
        direction: InterchangeDirection = InterchangeDirection.EXPORT,
        activeSequenceName: String = "Editorial Cut v12",
        lastExportedFileName: String? = null,
        previewedImportFileName: String? = null,
        metrics: InterchangeSummaryMetrics = InterchangeSummaryMetrics(),
        diagnostics: List<InterchangeDiagnostic> = emptyList(),
        pendingApplyImport: Boolean = false,
        isBusy: Boolean = false,
        statusMessage: String? = null,
        errorMessage: String? = null,
    ): ProInterchangeUiState =
        ProInterchangeUiState(
            selectedFormat = selectedFormat,
            direction = direction,
            activeSequenceName = activeSequenceName,
            lastExportedFileName = lastExportedFileName,
            previewedImportFileName = previewedImportFileName,
            metrics = metrics,
            diagnostics = diagnostics,
            pendingApplyImport = pendingApplyImport,
            isBusy = isBusy,
            statusMessage = statusMessage,
            errorMessage = errorMessage,
        )

    private fun viewportState(): ProInterchangeUiState =
        sampleState(
            activeSequenceName = LONG_SEQUENCE_NAME,
            lastExportedFileName = LONG_FILE_NAME,
            metrics =
                InterchangeSummaryMetrics(
                    trackCount = 4,
                    clipCount = 128,
                    transitionCount = 9,
                    markerCount = 21,
                    assetCount = 34,
                    warningCount = 2,
                    byteSize = 2_621_440,
                ),
        )

    private fun chipTag(format: InterchangeFormat): String = "interchange_format_${format.name.lowercase(Locale.US)}"

    private fun mountPanel(
        state: MutableState<ProInterchangeUiState> = mutableStateOf(sampleState()),
        onSelectFormat: (InterchangeFormat) -> Unit = {},
        onSelectDirection: (InterchangeDirection) -> Unit = {},
        onToggleIncludeMarkers: (Boolean) -> Unit = {},
        onToggleIncludeTransitions: (Boolean) -> Unit = {},
        onExportSequence: () -> Unit = {},
        onPickImportFile: () -> Unit = {},
        onRequestApplyImport: () -> Unit = {},
        onConfirmApplyImport: () -> Unit = {},
        onCancelApplyImport: () -> Unit = {},
        onCopySummary: () -> Unit = {},
        onDismissError: () -> Unit = {},
        onCancelOperation: () -> Unit = {},
        enableScroll: Boolean = true,
        sheetHosted: Boolean = true,
        largeTouchTargets: State<Boolean> = mutableStateOf(false),
        themeId: State<StudioThemeId> = mutableStateOf(StudioThemeId.OBSIDIAN_PRO),
        rtl: State<Boolean> = mutableStateOf(false),
        fontScale: Float = 1f,
        outerScroll: Boolean = false,
    ) {
        composeRule.setContent {
            KinetixTheme(themeId = themeId.value, largeTouchTargets = largeTouchTargets.value) {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = fontScale),
                    LocalLayoutDirection provides if (rtl.value) LayoutDirection.Rtl else LayoutDirection.Ltr,
                ) {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .then(
                                    if (outerScroll) {
                                        Modifier.verticalScroll(rememberScrollState())
                                    } else {
                                        Modifier
                                    },
                                ),
                    ) {
                        ProInterchangePanel(
                            state = state.value,
                            onSelectFormat = onSelectFormat,
                            onSelectDirection = onSelectDirection,
                            onToggleIncludeMarkers = onToggleIncludeMarkers,
                            onToggleIncludeTransitions = onToggleIncludeTransitions,
                            onExportSequence = onExportSequence,
                            onPickImportFile = onPickImportFile,
                            onRequestApplyImport = onRequestApplyImport,
                            onConfirmApplyImport = onConfirmApplyImport,
                            onCancelApplyImport = onCancelApplyImport,
                            onCopySummary = onCopySummary,
                            onDismissError = onDismissError,
                            onCancelOperation = onCancelOperation,
                            enableScroll = enableScroll,
                            sheetHosted = sheetHosted,
                        )
                    }
                }
            }
        }
    }

    private fun SemanticsNodeInteraction.textLayout(): TextLayoutResult {
        val action = fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
        val results = mutableListOf<TextLayoutResult>()
        action?.invoke(results)
        return results.firstOrNull() ?: error("expected a GetTextLayoutResult action")
    }

    // Robolectric/Compose reports TextLayoutResult.size as the content size while
    // MultiParagraph.width is the full constraint, so didOverflowWidth and
    // hasVisualOverflow are vacuous. Assert the authoritative fit invariants instead.
    private fun assertLayoutInvariants(
        label: String,
        layout: TextLayoutResult,
        nodeWidth: Int,
    ) {
        assertFalse(layout.didOverflowHeight, "$label overflowed its height")
        assertFalse(layout.multiParagraph.didExceedMaxLines, "$label exceeded its max lines")
        assertTrue(layout.size.width <= nodeWidth, "$label text ${layout.size.width} wider than node $nodeWidth")
        (0 until layout.lineCount).forEach { line ->
            assertFalse(layout.isLineEllipsized(line), "$label line $line is ellipsized")
        }
    }

    private fun assertNoTextOverflow(vararg tags: String) {
        tags.forEach { tag ->
            val interaction = composeRule.onNodeWithTag(tag, useUnmergedTree = true)
            assertLayoutInvariants(tag, interaction.textLayout(), interaction.fetchSemanticsNode().size.width)
        }
    }

    private fun assertTextFits(vararg texts: String) {
        texts.forEach { text ->
            val interaction = composeRule.onNodeWithText(text, useUnmergedTree = true)
            assertLayoutInvariants(text, interaction.textLayout(), interaction.fetchSemanticsNode().size.width)
        }
    }

    private fun assertCoreTextsFit() {
        assertNoTextOverflow(
            "interchange_offline_badge_text",
            "interchange_summary_name",
            "interchange_metrics_counts",
            "interchange_metrics_size",
        )
    }

    private fun assertViewportRendersWithoutTextOverflow() {
        mountPanel(state = mutableStateOf(viewportState()))
        composeRule.onNodeWithTag("pro_interchange_panel").assertExists()
        composeRule.onNodeWithTag("interchange_offline_badge").assertExists()
        assertCoreTextsFit()
        InterchangeFormat.entries.forEach { format ->
            assertTextFits(interchangeFormatLabel(format))
        }
        composeRule.onNodeWithTag("interchange_export_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("interchange_copy_summary_button").performScrollTo().assertIsDisplayed()
    }

    // ------------------------------------------------------------------
    // State / formatters / reducers (5)
    // ------------------------------------------------------------------

    @Test
    fun `formatInterchangeBytes_handles_zero_negative_bytes_kb_mb`() {
        assertEquals("0 B", formatInterchangeBytes(0))
        assertEquals("0 B", formatInterchangeBytes(-42))
        assertEquals("512 B", formatInterchangeBytes(512))
        assertEquals("1.0 KB", formatInterchangeBytes(1024))
        assertEquals("1.5 KB", formatInterchangeBytes(1536))
        assertEquals("1.0 MB", formatInterchangeBytes(1024 * 1024))
        assertEquals("8.0 MB", formatInterchangeBytes(8 * 1024 * 1024))
    }

    @Test
    fun `interchangeFormatLabel_and_diagnosticSummary_expose_zero_raw_enums`() {
        val expectedLabels =
            mapOf(
                InterchangeFormat.OTIO to "OpenTimelineIO (.otio)",
                InterchangeFormat.FCPXML_1_10 to "FCPXML 1.10",
                InterchangeFormat.FCPXML_1_11 to "FCPXML 1.11 (Resolve)",
            )
        assertEquals(InterchangeFormat.entries.size, expectedLabels.size)
        expectedLabels.forEach { (format, label) ->
            assertEquals(label, interchangeFormatLabel(format))
            assertNotEquals(format.name, label)
            assertFalse(label.contains("_"), "raw enum leaked: $label")
        }
        assertEquals("No diagnostics", interchangeDiagnosticSummary(emptyList()))
        val diagnostics =
            listOf(
                sampleDiagnostic(InterchangeDiagnosticCode.UNSAFE_MEDIA_URI, "Unsafe media URI", "clip-1"),
                sampleDiagnostic(InterchangeDiagnosticCode.DANGLING_ASSET_REF, "Dangling asset reference", null),
                sampleDiagnostic(InterchangeDiagnosticCode.MALFORMED_SYNTAX, "Malformed JSON", "timeline"),
            )
        val summary = interchangeDiagnosticSummary(diagnostics)
        assertEquals("1 error, 2 warnings", summary)
        InterchangeDiagnosticCode.entries.forEach { code ->
            assertFalse(summary.contains(code.name), "raw enum leaked: ${code.name}")
        }
    }

    @Test
    fun `reducers_handle_format_direction_and_toggle_updates`() {
        val initial = ProInterchangeUiState()
        assertEquals(InterchangeFormat.OTIO, initial.selectedFormat)
        assertEquals(InterchangeDirection.EXPORT, initial.direction)
        val armed = initial.copy(pendingApplyImport = true, errorMessage = "boom")
        val format = onSelectFormat(armed, InterchangeFormat.FCPXML_1_11)
        assertEquals(InterchangeFormat.FCPXML_1_11, format.selectedFormat)
        assertFalse(format.pendingApplyImport)
        val direction = onSelectDirection(armed, InterchangeDirection.IMPORT)
        assertEquals(InterchangeDirection.IMPORT, direction.direction)
        assertFalse(direction.pendingApplyImport)
        assertNull(direction.errorMessage)
        assertFalse(onToggleIncludeMarkers(initial, false).includeMarkers)
        assertTrue(onToggleIncludeMarkers(initial.copy(includeMarkers = false), true).includeMarkers)
        assertFalse(onToggleIncludeTransitions(initial, false).includeTransitions)
        assertTrue(onToggleIncludeTransitions(initial.copy(includeTransitions = false), true).includeTransitions)
    }

    @Test
    fun `reducers_handle_export_completed_and_import_previewed`() {
        val initial = ProInterchangeUiState(activeSequenceName = "Cut v3", isBusy = true)
        val export = onExportCompleted(initial, "export.otio", exportResult())
        assertEquals("export.otio", export.lastExportedFileName)
        assertFalse(export.isBusy)
        assertEquals(2, export.metrics.trackCount)
        assertEquals(12, export.metrics.clipCount)
        assertEquals(1, export.metrics.transitionCount)
        assertEquals(3, export.metrics.markerCount)
        assertEquals(5, export.metrics.assetCount)
        assertEquals(1536, export.metrics.byteSize)
        assertEquals(0, export.metrics.errorCount)
        assertNotNull(export.statusMessage)
        assertNull(export.errorMessage)
        val fatal =
            exportResult(
                diagnostics = listOf(sampleDiagnostic(InterchangeDiagnosticCode.MALFORMED_SYNTAX, "Bad OTIO")),
            )
        val failed = onExportCompleted(initial, "bad.otio", fatal)
        assertEquals(1, failed.metrics.errorCount)
        assertEquals("Bad OTIO", failed.errorMessage)
        val preview =
            onImportPreviewed(initial, "incoming.fcpxml", importResult(detectedFormat = InterchangeFormat.FCPXML_1_10))
        assertEquals("incoming.fcpxml", preview.previewedImportFileName)
        assertEquals(InterchangeFormat.FCPXML_1_10, preview.selectedFormat)
        assertFalse(preview.isBusy)
        assertEquals(0, preview.metrics.trackCount)
        assertNotNull(preview.statusMessage)
    }

    @Test
    fun `reducers_handle_two_tap_apply_confirm_cancel_and_dismiss_error`() {
        val previewed = ProInterchangeUiState(previewedImportFileName = "import.otio")
        val armed = onRequestApplyImport(previewed)
        assertTrue(armed.pendingApplyImport)
        assertFalse(onRequestApplyImport(ProInterchangeUiState()).pendingApplyImport)
        val withErrors = previewed.copy(metrics = InterchangeSummaryMetrics(errorCount = 2))
        assertFalse(onRequestApplyImport(withErrors).pendingApplyImport)
        val confirmed = onConfirmApplyImport(armed)
        assertFalse(confirmed.pendingApplyImport)
        assertTrue(confirmed.statusMessage?.contains("import.otio") == true)
        assertFalse(onCancelApplyImport(armed).pendingApplyImport)
        assertNull(onDismissError(armed.copy(errorMessage = "boom")).errorMessage)
        assertFalse(onSelectFormat(armed, InterchangeFormat.FCPXML_1_11).pendingApplyImport)
        assertFalse(onSelectDirection(armed, InterchangeDirection.IMPORT).pendingApplyImport)
    }

    // ------------------------------------------------------------------
    // Core UI interaction, two-tap confirmation & semantics (7)
    // ------------------------------------------------------------------

    @Test
    fun `panel_renders_offline_badge_and_format_chips`() {
        val state = mutableStateOf(sampleState(activeSequenceName = "Demo Sequence"))
        mountPanel(state = state)
        composeRule.onNodeWithTag("interchange_offline_badge").assertIsDisplayed()
        composeRule.onNodeWithText("100% Offline • Local .otio / .fcpxml").assertExists()
        InterchangeFormat.entries.forEach { format ->
            composeRule.onNodeWithTag(chipTag(format)).assertExists()
        }
        composeRule.onNodeWithTag("interchange_summary_name").assertTextEquals("Demo Sequence")
        composeRule.runOnIdle { state.value = state.value.copy(activeSequenceName = "") }
        composeRule.onNodeWithTag("interchange_summary_name").assertTextEquals("Untitled Sequence")
        composeRule.runOnIdle {
            state.value =
                state.value.copy(
                    direction = InterchangeDirection.IMPORT,
                    previewedImportFileName = "incoming_sequence.otio",
                    metrics = InterchangeSummaryMetrics(clipCount = 12, byteSize = 1536),
                )
        }
        composeRule.onNodeWithTag("interchange_summary_name").assertTextContains("incoming_sequence.otio")
        composeRule.onNodeWithTag("interchange_metrics_counts").assertTextContains("Clips 12", substring = true)
        composeRule.onNodeWithTag("interchange_metrics_size").assertTextContains("Size 1.5 KB", substring = true)
    }

    @Test
    fun `format_chips_expose_radio_role_and_selected_state`() {
        mountPanel()
        InterchangeFormat.entries.forEach { format ->
            val chip = composeRule.onNodeWithTag(chipTag(format))
            chip.assertExists()
            chip.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            if (format == InterchangeFormat.OTIO) {
                chip.assertIsSelected()
            } else {
                chip.assertIsNotSelected()
            }
        }
    }

    @Test
    fun `selecting_format_and_direction_invokes_callbacks`() {
        val state = mutableStateOf(ProInterchangeUiState())
        val formats = mutableListOf<InterchangeFormat>()
        val directions = mutableListOf<InterchangeDirection>()
        mountPanel(
            state = state,
            onSelectFormat = {
                formats += it
                state.value = onSelectFormat(state.value, it)
            },
            onSelectDirection = {
                directions += it
                state.value = onSelectDirection(state.value, it)
            },
        )
        composeRule.onNodeWithTag("interchange_format_fcpxml_1_10").performClick()
        assertEquals(listOf(InterchangeFormat.FCPXML_1_10), formats)
        composeRule.onNodeWithTag("interchange_format_fcpxml_1_10").assertIsSelected()
        composeRule.onNodeWithTag("interchange_format_otio").assertIsNotSelected()
        composeRule.onNodeWithTag("interchange_dir_import").performClick()
        assertEquals(listOf(InterchangeDirection.IMPORT), directions)
        composeRule.onNodeWithTag("interchange_dir_import").assertIsSelected()
        composeRule.onNodeWithTag("interchange_dir_export").assertIsNotSelected()
        listOf("interchange_dir_export", "interchange_dir_import").forEach { tag ->
            val node = composeRule.onNodeWithTag(tag)
            node.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            node.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        }
    }

    @Test
    fun `switches_toggle_include_markers_and_transitions`() {
        val state = mutableStateOf(sampleState())
        mountPanel(
            state = state,
            onToggleIncludeMarkers = { state.value = onToggleIncludeMarkers(state.value, it) },
            onToggleIncludeTransitions = { state.value = onToggleIncludeTransitions(state.value, it) },
        )
        val markers = composeRule.onNodeWithTag("interchange_toggle_markers")
        markers.assert(hasText("Include Markers"))
        markers.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        markers.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
        markers.assertIsOn()
        markers.performScrollTo().performClick()
        assertFalse(state.value.includeMarkers)
        markers.assertIsOff()
        composeRule.onNodeWithTag("interchange_toggle_transitions").performScrollTo().performClick()
        assertFalse(state.value.includeTransitions)
        composeRule.onNodeWithTag("interchange_toggle_transitions").assertIsOff()
        markers.performScrollTo().performClick()
        assertTrue(state.value.includeMarkers)
        markers.assertIsOn()
        listOf("interchange_toggle_markers", "interchange_toggle_transitions").forEach { tag ->
            composeRule
                .onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true)
                .assertCountEquals(0)
            composeRule.onNodeWithTag(tag).performScrollTo().requestFocus()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(tag).assertIsFocused()
        }
        composeRule.onAllNodesWithText("Include Markers", useUnmergedTree = true).assertCountEquals(1)
        composeRule.onAllNodesWithText("Include Transitions", useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun `two_tap_apply_import_reveals_polite_prompt_confirm_and_cancel`() {
        val state =
            mutableStateOf(
                sampleState(
                    direction = InterchangeDirection.IMPORT,
                    previewedImportFileName = "preview.otio",
                    errorMessage = "A recoverable issue",
                ),
            )
        var cancels = 0
        mountPanel(
            state = state,
            onRequestApplyImport = { state.value = onRequestApplyImport(state.value) },
            onConfirmApplyImport = { state.value = onConfirmApplyImport(state.value) },
            onCancelApplyImport = { state.value = onCancelApplyImport(state.value) },
            onCancelOperation = { cancels++ },
        )
        composeRule.onNodeWithTag("interchange_apply_import_button").assertIsEnabled()
        composeRule.onNodeWithTag("interchange_apply_prompt").assertDoesNotExist()
        composeRule.onNodeWithTag("interchange_apply_import_button").performScrollTo().performClick()
        composeRule
            .onNodeWithTag("interchange_apply_prompt")
            .assertExists()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag("interchange_confirm_apply_button").performScrollTo().assertIsEnabled()
        composeRule.onNodeWithTag("interchange_cancel_apply_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("interchange_apply_prompt").assertDoesNotExist()
        composeRule.runOnIdle {
            state.value = state.value.copy(previewedImportFileName = null)
        }
        composeRule.onNodeWithTag("interchange_apply_import_button").assertIsNotEnabled()
        composeRule.runOnIdle { state.value = state.value.copy(direction = InterchangeDirection.EXPORT) }
        composeRule.onNodeWithTag("interchange_copy_summary_button").assertIsNotEnabled()
        composeRule.runOnIdle { state.value = state.value.copy(direction = InterchangeDirection.IMPORT) }
        composeRule.runOnIdle {
            state.value =
                state.value.copy(
                    previewedImportFileName = "preview.otio",
                    metrics = InterchangeSummaryMetrics(errorCount = 1),
                )
        }
        composeRule.onNodeWithTag("interchange_apply_import_button").assertIsNotEnabled()
        composeRule.runOnIdle {
            state.value =
                state.value.copy(
                    metrics = InterchangeSummaryMetrics(),
                    isBusy = true,
                    pendingApplyImport = true,
                )
        }
        listOf(
            "interchange_format_otio",
            "interchange_format_fcpxml_1_10",
            "interchange_format_fcpxml_1_11",
            "interchange_dir_export",
            "interchange_dir_import",
            "interchange_pick_import_button",
            "interchange_apply_import_button",
            "interchange_confirm_apply_button",
            "interchange_cancel_apply_button",
            "interchange_dismiss_error_button",
        ).forEach { tag ->
            composeRule.onNodeWithTag(tag).assertIsNotEnabled()
        }
        composeRule.runOnIdle { state.value = state.value.copy(direction = InterchangeDirection.EXPORT) }
        composeRule.onNodeWithTag("interchange_export_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("interchange_copy_summary_button").assertIsNotEnabled()
        composeRule.runOnIdle { state.value = state.value.copy(direction = InterchangeDirection.IMPORT) }
        composeRule.onNodeWithTag("interchange_busy_row").assertExists()
        composeRule
            .onNodeWithTag("interchange_cancel_busy_button")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        assertEquals(1, cancels)
        composeRule.runOnIdle {
            state.value = state.value.copy(isBusy = false)
        }
        composeRule.onNodeWithTag("interchange_apply_import_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("interchange_confirm_apply_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("interchange_apply_prompt").assertDoesNotExist()
        composeRule.onNodeWithTag("interchange_status_banner").assertExists()
    }

    @Test
    fun `error_banner_assertive_live_region_and_dismiss_callback`() {
        val state = mutableStateOf(sampleState(errorMessage = "Import rejected: malformed XML"))
        mountPanel(
            state = state,
            onDismissError = { state.value = onDismissError(state.value) },
        )
        composeRule
            .onNodeWithTag("interchange_error_banner")
            .assertExists()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        composeRule.onNodeWithTag("interchange_error_text").assertTextEquals("Import rejected: malformed XML")
        composeRule.onNodeWithContentDescription("Dismiss error").assertExists()
        composeRule.onNodeWithTag("interchange_dismiss_error_button").performClick()
        composeRule.onNodeWithTag("interchange_error_banner").assertDoesNotExist()
    }

    @Test
    fun `diagnostics_list_caps_at_eight_rows_with_overflow_summary`() {
        val codes = InterchangeDiagnosticCode.entries
        val diagnostics =
            List(11) { index ->
                sampleDiagnostic(
                    code = codes[index % codes.size],
                    message = "Editorial diagnostic $index",
                    location = if (index % 2 == 0) "clip-$index" else null,
                )
            }
        val state = mutableStateOf(sampleState(diagnostics = diagnostics))
        mountPanel(state = state)
        composeRule.onNodeWithTag("interchange_diagnostics_section").assertExists()
        (0 until 8).forEach { index ->
            composeRule.onNodeWithTag("interchange_diagnostic_$index").assertExists()
        }
        composeRule.onNodeWithTag("interchange_diagnostic_8").assertDoesNotExist()
        composeRule.onNodeWithTag("interchange_diagnostics_more").assertTextEquals("+3 more diagnostics")
        InterchangeDiagnosticCode.entries.forEach { code ->
            composeRule.onAllNodesWithText(code.name, substring = true).assertCountEquals(0)
        }
        composeRule.runOnIdle { state.value = state.value.copy(diagnostics = emptyList()) }
        composeRule.onNodeWithTag("interchange_diagnostics_section").assertDoesNotExist()
    }

    // ------------------------------------------------------------------
    // Themes, touch targets, focus, RTL & embedded scroll (4)
    // ------------------------------------------------------------------

    @Test
    fun `renders_cleanly_across_all_three_studio_themes`() {
        val theme = mutableStateOf(StudioThemeId.OBSIDIAN_PRO)
        mountPanel(state = mutableStateOf(viewportState()), themeId = theme)
        StudioThemeId.entries.forEach { themeId ->
            composeRule.runOnIdle { theme.value = themeId }
            composeRule.onNodeWithTag("pro_interchange_panel").assertExists()
            composeRule.onNodeWithTag("interchange_offline_badge").assertExists()
        }
    }

    @Test
    fun `touch_targets_respect_32dp_compact_and_48dp_large_plus_focus`() {
        val large = mutableStateOf(false)
        mountPanel(
            state =
                mutableStateOf(
                    sampleState(
                        direction = InterchangeDirection.IMPORT,
                        previewedImportFileName = "preview.otio",
                        pendingApplyImport = true,
                        errorMessage = "Issue",
                    ),
                ),
            largeTouchTargets = large,
            fontScale = 1f,
        )
        val touchTags =
            listOf(
                "interchange_format_otio",
                "interchange_format_fcpxml_1_10",
                "interchange_format_fcpxml_1_11",
                "interchange_dir_export",
                "interchange_dir_import",
                "interchange_pick_import_button",
                "interchange_apply_import_button",
                "interchange_confirm_apply_button",
                "interchange_cancel_apply_button",
                "interchange_dismiss_error_button",
            )
        touchTags.forEach { tag ->
            composeRule.onNodeWithTag(tag).performScrollTo()
            composeRule.onNodeWithTag(tag).assertWidthIsAtLeast(32.dp)
            composeRule.onNodeWithTag(tag).assertHeightIsEqualTo(32.dp)
        }
        composeRule.runOnIdle { large.value = true }
        touchTags.forEach { tag ->
            composeRule.onNodeWithTag(tag).performScrollTo()
            composeRule.onNodeWithTag(tag).assertWidthIsAtLeast(48.dp)
            composeRule.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp)
        }
        listOf(
            "interchange_format_otio",
            "interchange_pick_import_button",
            "interchange_toggle_markers",
            "interchange_toggle_transitions",
        ).forEach { tag ->
            composeRule.onNodeWithTag(tag).performScrollTo().requestFocus()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(tag).assertIsFocused()
        }
        listOf("interchange_toggle_markers", "interchange_toggle_transitions").forEach { tag ->
            composeRule
                .onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true)
                .assertCountEquals(0)
        }
    }

    @Test
    fun `rtl_layout_mirrors_without_text_overflow`() {
        val rtl = mutableStateOf(false)
        mountPanel(state = mutableStateOf(viewportState()), rtl = rtl, fontScale = 1f)
        assertCoreTextsFit()
        assertTextFits("OpenTimelineIO (.otio)", "Export", "Export Sequence")
        composeRule.onNodeWithText("OpenTimelineIO (.otio)", useUnmergedTree = true).assertExists()
        val ltrExport = composeRule.onNodeWithTag("interchange_dir_export").getBoundsInRoot()
        val ltrImport = composeRule.onNodeWithTag("interchange_dir_import").getBoundsInRoot()
        assertTrue(ltrExport.left < ltrImport.left, "LTR direction pills should flow left to right")
        composeRule.runOnIdle { rtl.value = true }
        val rtlExport = composeRule.onNodeWithTag("interchange_dir_export").getBoundsInRoot()
        val rtlImport = composeRule.onNodeWithTag("interchange_dir_import").getBoundsInRoot()
        assertTrue(rtlExport.left > rtlImport.left, "RTL direction pills should mirror")
        assertCoreTextsFit()
    }

    @Test
    fun `embedded_enableScroll_false_avoids_nested_scroll_crash`() {
        mountPanel(state = mutableStateOf(viewportState()), enableScroll = false, outerScroll = true)
        composeRule.onNodeWithTag("pro_interchange_panel").assertExists()
        composeRule.onNodeWithTag("interchange_export_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("interchange_toggle_markers").performScrollTo().assertIsDisplayed()
    }

    // ------------------------------------------------------------------
    // Dedicated per-viewport renders (10)
    // ------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun `viewport_w320dp_h640dp_420dpi`() {
        assertViewportRendersWithoutTextOverflow()
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-420dpi")
    fun `viewport_w360dp_h800dp_420dpi`() {
        assertViewportRendersWithoutTextOverflow()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-420dpi")
    fun `viewport_w412dp_h915dp_420dpi`() {
        assertViewportRendersWithoutTextOverflow()
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-420dpi")
    fun `viewport_w640dp_h320dp_420dpi`() {
        assertViewportRendersWithoutTextOverflow()
    }

    @Test
    @Config(qualifiers = "w673dp-h841dp-420dpi")
    fun `viewport_w673dp_h841dp_420dpi`() {
        assertViewportRendersWithoutTextOverflow()
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-420dpi")
    fun `viewport_w800dp_h360dp_420dpi`() {
        assertViewportRendersWithoutTextOverflow()
    }

    @Test
    @Config(qualifiers = "w840dp-h720dp-420dpi")
    fun `viewport_w840dp_h720dp_420dpi`() {
        assertViewportRendersWithoutTextOverflow()
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-160dpi")
    fun `viewport_w1024dp_h768dp_160dpi`() {
        assertViewportRendersWithoutTextOverflow()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-160dpi")
    fun `viewport_w1280dp_h800dp_160dpi`() {
        assertViewportRendersWithoutTextOverflow()
    }

    @Test
    @Config(qualifiers = "w1440dp-h900dp-160dpi")
    fun `viewport_w1440dp_h900dp_160dpi`() {
        assertViewportRendersWithoutTextOverflow()
    }

    // ------------------------------------------------------------------
    // fontScale breakpoints & 2.0f reachability (3)
    // ------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w640dp-h915dp-420dpi")
    fun `fontScale_breakpoints_stack_and_side_by_side_geometry`() {
        val layout = mutableStateOf(320.dp to 1.0f)
        composeRule.setContent {
            val (width, fontScale) = layout.value
            KinetixTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = fontScale),
                ) {
                    Box(Modifier.width(width).fillMaxHeight()) {
                        ProInterchangePanel(
                            state = sampleState(),
                            onSelectFormat = {},
                            onSelectDirection = {},
                            onToggleIncludeMarkers = {},
                            onToggleIncludeTransitions = {},
                            onExportSequence = {},
                            onPickImportFile = {},
                            onRequestApplyImport = {},
                            onConfirmApplyImport = {},
                            onCancelApplyImport = {},
                            onCopySummary = {},
                            onDismissError = {},
                        )
                    }
                }
            }
        }

        fun actionBounds(): Pair<DpRect, DpRect> {
            composeRule.onNodeWithTag("interchange_copy_summary_button").performScrollTo()
            val export = composeRule.onNodeWithTag("interchange_export_button").getBoundsInRoot()
            val copy = composeRule.onNodeWithTag("interchange_copy_summary_button").getBoundsInRoot()
            return export to copy
        }

        fun assertStacked() {
            val (export, copy) = actionBounds()
            assertTrue(copy.top >= export.bottom, "expected stacked actions at ${layout.value}")
        }

        fun assertSideBySide() {
            val (export, copy) = actionBounds()
            assertTrue(abs((copy.top - export.top).value) <= 1f, "expected equal tops at ${layout.value}")
            assertTrue(copy.left >= export.right, "expected side-by-side actions at ${layout.value}")
        }
        assertStacked()
        composeRule.runOnIdle { layout.value = 412.dp to 1.15f }
        assertSideBySide()
        composeRule.runOnIdle { layout.value = 412.dp to 1.3f }
        assertStacked()
        composeRule.runOnIdle { layout.value = 559.dp to 1.5f }
        assertStacked()
        composeRule.runOnIdle { layout.value = 560.dp to 1.5f }
        assertSideBySide()
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun `fontScale_200_w320dp_no_overflow_and_reaches_confirm_button`() {
        mountPanel(
            state =
                mutableStateOf(
                    sampleState(
                        direction = InterchangeDirection.IMPORT,
                        activeSequenceName = LONG_SEQUENCE_NAME,
                        lastExportedFileName = LONG_FILE_NAME,
                        previewedImportFileName = LONG_FILE_NAME,
                        pendingApplyImport = true,
                        errorMessage = "Import needs attention before applying",
                        metrics =
                            InterchangeSummaryMetrics(
                                trackCount = 4,
                                clipCount = 128,
                                transitionCount = 9,
                                markerCount = 21,
                                assetCount = 34,
                                warningCount = 2,
                                byteSize = 2_621_440,
                            ),
                    ),
                ),
            fontScale = 2f,
        )
        assertCoreTextsFit()
        assertTextFits(
            "OpenTimelineIO (.otio)",
            "Export",
            "Import",
            "Choose Local File",
            "Apply Import",
            "Import needs attention before applying",
        )
        composeRule.onNodeWithTag("interchange_confirm_apply_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-420dpi")
    fun `fontScale_200_w640dp_h320dp_side_by_side_no_overflow_and_scrolls`() {
        mountPanel(state = mutableStateOf(viewportState()), fontScale = 2f)
        composeRule.onNodeWithTag("interchange_copy_summary_button").performScrollTo()
        val export = composeRule.onNodeWithTag("interchange_export_button").getUnclippedBoundsInRoot()
        val copy = composeRule.onNodeWithTag("interchange_copy_summary_button").getUnclippedBoundsInRoot()
        assertTrue(abs((copy.top - export.top).value) <= 1f, "expected side-by-side actions at fontScale 2")
        assertTrue(copy.left >= export.right, "expected side-by-side actions at fontScale 2")
        assertCoreTextsFit()
        assertTextFits("Export Sequence", "Copy Summary")
        composeRule.onNodeWithTag("interchange_export_button").performScrollTo().assertIsDisplayed()
    }
}
