package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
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
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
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
import com.kinetix3d.ai.AiModelKind
import com.kinetix3d.ai.AiModelPackManifest
import com.kinetix3d.ai.InstalledModelPack
import com.kinetix3d.ai.ModelPackStatus
import com.kinetix3d.platform.api.PreferredNpuBackend
import com.kinetix3d.ui.inspector.ModelPackRowUi
import com.kinetix3d.ui.inspector.OfflineAiModelsPanel
import com.kinetix3d.ui.inspector.OfflineAiModelsUiState
import com.kinetix3d.ui.inspector.backendLabel
import com.kinetix3d.ui.inspector.formatPackSize
import com.kinetix3d.ui.inspector.modelPackStatusLabel
import com.kinetix3d.ui.inspector.onCancelRemove
import com.kinetix3d.ui.inspector.onConfirmRemove
import com.kinetix3d.ui.inspector.onDismissError
import com.kinetix3d.ui.inspector.onImportResult
import com.kinetix3d.ui.inspector.onImportStarted
import com.kinetix3d.ui.inspector.onRequestRemove
import com.kinetix3d.ui.inspector.onSelectKind
import com.kinetix3d.ui.inspector.summaryBannerText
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val LONG_MODEL_FILE_NAME = "sam2_hiera_large_fp16_quantized_v2_mobile.tflite"
private const val SAMPLE_SHA256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
private const val VERIFIED_AT_EPOCH_MS = 1_700_000_000_000L
private const val SAMPLE_PACK_BYTES = 84_934_656L

/**
 * TASK-063 WS-2: offline AI model pack state reducers/formatters plus the
 * Obsidian/Studio panel (chips, two-tap removal, banners, touch targets, RTL,
 * per-viewport overflow checks and fontScale stacking thresholds).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task063OfflineAiModelsUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    // ------------------------------------------------------------------
    // Fixtures & helpers
    // ------------------------------------------------------------------

    private fun installedRow(kind: AiModelKind): ModelPackRowUi =
        ModelPackRowUi(
            kind = kind,
            status = ModelPackStatus.INSTALLED,
            installedPackId = packIdFor(kind),
            installedFileName = LONG_MODEL_FILE_NAME,
            sizeBytes = SAMPLE_PACK_BYTES,
            activeBackend = PreferredNpuBackend.QNN_HTP,
            shortSha256 = SAMPLE_SHA256.take(8),
        )

    private fun packIdFor(kind: AiModelKind): String = "${kind.name.lowercase(Locale.ROOT)}-pack-v2"

    private fun installedPack(kind: AiModelKind = AiModelKind.SAM2): InstalledModelPack =
        InstalledModelPack(
            manifest =
                AiModelPackManifest(
                    packId = packIdFor(kind),
                    kind = kind,
                    fileName = LONG_MODEL_FILE_NAME,
                    sha256Hex = SAMPLE_SHA256,
                    sizeBytes = SAMPLE_PACK_BYTES,
                    preferredBackend = PreferredNpuBackend.QNN_HTP,
                ),
            localPath = "/data/user/0/com.kinetix3d/files/models/$LONG_MODEL_FILE_NAME",
            verifiedAtEpochMs = VERIFIED_AT_EPOCH_MS,
            activeBackend = PreferredNpuBackend.QNN_HTP,
        )

    private fun sampleState(
        selectedKind: AiModelKind = AiModelKind.SAM2,
        rows: List<ModelPackRowUi> = AiModelKind.entries.map { ModelPackRowUi(it, ModelPackStatus.NOT_INSTALLED) },
        pendingRemoveKind: AiModelKind? = null,
        errorMessage: String? = null,
        statusMessage: String? = null,
        isBusy: Boolean = false,
    ): OfflineAiModelsUiState =
        OfflineAiModelsUiState(
            selectedKind = selectedKind,
            rows = rows,
            pendingRemoveKind = pendingRemoveKind,
            errorMessage = errorMessage,
            statusMessage = statusMessage,
            isBusy = isBusy,
        )

    private fun installedState(): OfflineAiModelsUiState =
        sampleState(
            rows =
                AiModelKind.entries.map { kind ->
                    if (kind == AiModelKind.SAM2) {
                        installedRow(kind)
                    } else {
                        ModelPackRowUi(kind, ModelPackStatus.NOT_INSTALLED)
                    }
                },
        )

    private fun chipTag(kind: AiModelKind): String = "ai_model_chip_${kind.name.lowercase(Locale.ROOT)}"

    private fun chipLabelTag(kind: AiModelKind): String = "ai_model_chip_label_${kind.name.lowercase(Locale.ROOT)}"

    private fun mountPanel(
        state: MutableState<OfflineAiModelsUiState> = mutableStateOf(sampleState()),
        onSelectKind: (AiModelKind) -> Unit = {},
        onLoadLocalPack: (AiModelKind) -> Unit = {},
        onRequestRemove: (AiModelKind) -> Unit = {},
        onConfirmRemove: () -> Unit = {},
        onCancelRemove: () -> Unit = {},
        onDismissError: () -> Unit = {},
        enableScroll: Boolean = true,
        largeTouchTargets: Boolean = false,
        fontScale: Float = 1f,
        themeId: StudioThemeId = StudioThemeId.OBSIDIAN_PRO,
        rtl: Boolean = false,
        outerScroll: Boolean = false,
    ) {
        composeRule.setContent {
            KinetixTheme(themeId = themeId, largeTouchTargets = largeTouchTargets) {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = fontScale),
                    LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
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
                        OfflineAiModelsPanel(
                            state = state.value,
                            onSelectKind = onSelectKind,
                            onLoadLocalPack = onLoadLocalPack,
                            onRequestRemove = onRequestRemove,
                            onConfirmRemove = onConfirmRemove,
                            onCancelRemove = onCancelRemove,
                            onDismissError = onDismissError,
                            enableScroll = enableScroll,
                        )
                    }
                }
            }
        }
    }

    private fun textLayout(tag: String): TextLayoutResult {
        val node = composeRule.onNodeWithTag(tag, useUnmergedTree = true)
        val action =
            node
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.GetTextLayoutResult)
                ?.action
        val results = mutableListOf<TextLayoutResult>()
        action?.invoke(results)
        return results.firstOrNull() ?: error("expected a GetTextLayoutResult action on $tag")
    }

    /**
     * Asserts no horizontal/vertical text clipping via TextLayoutResult. Chip labels live
     * inside mergeDescendants chips, so every lookup walks the unmerged tree.
     *
     * didOverflowWidth is `size.width < multiParagraph.width` in Compose 1.13.1, i.e. it is
     * true for any text narrower than its constraint. Full-row texts fill their width so the
     * flag is meaningful there; content-sized chip labels instead check every laid-out line
     * against the constraint width.
     */
    private fun assertNoTextOverflow(vararg tags: String) {
        tags.forEach { tag ->
            val layout = textLayout(tag)
            assertFalse(layout.didOverflowHeight, "$tag overflowed its height")
            assertFalse(layout.multiParagraph.didExceedMaxLines, "$tag exceeded its max lines")
            if (tag.startsWith("ai_model_chip_label_")) {
                val paragraph = layout.multiParagraph
                (0 until paragraph.lineCount).forEach { line ->
                    assertTrue(
                        paragraph.getLineWidth(line) <= paragraph.width + 0.5f,
                        "$tag line $line wider than its constraint",
                    )
                }
            } else {
                assertFalse(layout.didOverflowWidth, "$tag overflowed its width")
            }
        }
    }

    private fun textTagsToCheck(): List<String> =
        listOf(
            "ai_models_summary",
            "ai_models_detail_kind",
            "ai_models_detail_status",
            "ai_models_detail_pack_id",
            "ai_models_detail_file_name",
            "ai_models_detail_size",
            "ai_models_detail_backend",
            "ai_models_detail_sha",
        ) + AiModelKind.entries.map { chipLabelTag(it) }

    private fun assertViewportRendersWithoutTextOverflow() {
        mountPanel(state = mutableStateOf(installedState()))
        composeRule.onNodeWithTag("offline_ai_models_panel").assertExists()
        composeRule.onNodeWithTag("ai_models_offline_badge").assertExists()
        assertNoTextOverflow(*textTagsToCheck().toTypedArray())
        composeRule.onNodeWithTag("ai_models_load_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("ai_models_remove_button").performScrollTo().assertIsDisplayed()
    }

    // ------------------------------------------------------------------
    // State / formatter / reducer tests (5)
    // ------------------------------------------------------------------

    @Test
    fun `format pack size handles zero negative bytes kb mb`() {
        assertEquals("0 B", formatPackSize(0L))
        assertEquals("0 B", formatPackSize(-42L))
        assertEquals("512 B", formatPackSize(512L))
        assertEquals("1.0 KB", formatPackSize(1024L))
        assertEquals("1.5 KB", formatPackSize(1536L))
        assertEquals("1.0 MB", formatPackSize(1024L * 1024L))
        assertEquals("5.0 MB", formatPackSize(5L * 1024L * 1024L))
    }

    @Test
    fun `model pack status and backend labels expose zero raw enum names`() {
        val statusLabels =
            mapOf(
                ModelPackStatus.NOT_INSTALLED to "Not installed",
                ModelPackStatus.VALIDATING to "Validating",
                ModelPackStatus.INSTALLED to "Installed",
                ModelPackStatus.INVALID to "Invalid pack",
            )
        statusLabels.forEach { (status, expected) ->
            val label = modelPackStatusLabel(status)
            assertEquals(expected, label)
            assertNotEquals(status.name, label)
            assertFalse(label.contains("_"), "raw enum leaked: $label")
        }
        val backendLabels =
            mapOf(
                PreferredNpuBackend.QNN_HTP to "Qualcomm HTP",
                PreferredNpuBackend.NEUROPILOT to "MediaTek APU",
                PreferredNpuBackend.TENSOR_TPU to "Tensor TPU",
                PreferredNpuBackend.OPENCL_GPU to "OpenCL GPU",
                PreferredNpuBackend.XNNPACK_CPU to "XNNPACK CPU",
            )
        backendLabels.forEach { (backend, expected) ->
            val label = backendLabel(backend)
            assertEquals(expected, label)
            assertNotEquals(backend.name, label)
            assertFalse(label.contains("_"), "raw enum leaked: $label")
        }
        assertEquals(ModelPackStatus.entries.size, statusLabels.size)
        assertEquals(PreferredNpuBackend.entries.size, backendLabels.size)
    }

    @Test
    fun `summary banner text counts installed packs`() {
        val empty = OfflineAiModelsUiState()
        assertEquals("0 of 4 model packs installed offline", summaryBannerText(empty))
        val twoInstalled =
            empty.copy(
                rows =
                    empty.rows.map { row ->
                        if (row.kind == AiModelKind.SAM2 || row.kind == AiModelKind.WHISPER) {
                            row.copy(status = ModelPackStatus.INSTALLED)
                        } else {
                            row
                        }
                    },
            )
        assertEquals(2, twoInstalled.installedCount)
        assertEquals("2 of 4 model packs installed offline", summaryBannerText(twoInstalled))
    }

    @Test
    fun `reducers handle select import valid and invalid`() {
        val initial = OfflineAiModelsUiState()
        val selected = onSelectKind(initial, AiModelKind.WHISPER)
        assertEquals(AiModelKind.WHISPER, selected.selectedKind)
        val started = onImportStarted(selected, AiModelKind.WHISPER)
        assertTrue(started.isBusy)
        assertEquals(ModelPackStatus.VALIDATING, started.rows.first { it.kind == AiModelKind.WHISPER }.status)
        assertNull(started.errorMessage)
        val installed = onImportResult(started, AiModelKind.WHISPER, installedPack(AiModelKind.WHISPER), null)
        assertFalse(installed.isBusy)
        val installedRow = installed.rows.first { it.kind == AiModelKind.WHISPER }
        assertEquals(ModelPackStatus.INSTALLED, installedRow.status)
        assertEquals(packIdFor(AiModelKind.WHISPER), installedRow.installedPackId)
        assertEquals(LONG_MODEL_FILE_NAME, installedRow.installedFileName)
        assertEquals(SAMPLE_PACK_BYTES, installedRow.sizeBytes)
        assertEquals(PreferredNpuBackend.QNN_HTP, installedRow.activeBackend)
        assertEquals(SAMPLE_SHA256.take(8), installedRow.shortSha256)
        assertEquals(1, installed.installedCount)
        val failed = onImportResult(started, AiModelKind.DEPTH_ANYTHING_V2, null, "SHA-256 mismatch")
        assertFalse(failed.isBusy)
        assertEquals("SHA-256 mismatch", failed.errorMessage)
        assertEquals(ModelPackStatus.INVALID, failed.rows.first { it.kind == AiModelKind.DEPTH_ANYTHING_V2 }.status)
        assertEquals(ModelPackStatus.NOT_INSTALLED, failed.rows.first { it.kind == AiModelKind.SAM2 }.status)
    }

    @Test
    fun `reducers handle two tap remove confirm cancel and dismiss error`() {
        val installed = installedState().copy(errorMessage = "Pack rejected")
        assertNull(onRequestRemove(installed, AiModelKind.WHISPER).pendingRemoveKind)
        val armed = onRequestRemove(installed, AiModelKind.SAM2)
        assertEquals(AiModelKind.SAM2, armed.pendingRemoveKind)
        assertNull(onCancelRemove(armed).pendingRemoveKind)
        assertEquals(armed, onSelectKind(armed, AiModelKind.SAM2))
        assertNull(onSelectKind(armed, AiModelKind.RIFE).pendingRemoveKind)
        val confirmed = onConfirmRemove(onRequestRemove(onCancelRemove(armed), AiModelKind.SAM2))
        assertNull(confirmed.pendingRemoveKind)
        val removedRow = confirmed.rows.first { it.kind == AiModelKind.SAM2 }
        assertEquals(ModelPackStatus.NOT_INSTALLED, removedRow.status)
        assertNull(removedRow.installedPackId)
        assertTrue(confirmed.statusMessage?.contains("Removed") == true)
        assertNull(onDismissError(confirmed.copy(errorMessage = "boom")).errorMessage)
    }

    // ------------------------------------------------------------------
    // Core UI interaction, two-tap confirmation & semantics (7)
    // ------------------------------------------------------------------

    @Test
    fun `panel renders offline badge and summary`() {
        mountPanel()
        composeRule.onNodeWithTag("offline_ai_models_panel").assertIsDisplayed()
        composeRule.onNodeWithTag("ai_models_offline_badge").assertIsDisplayed()
        composeRule.onNodeWithText("100% Offline • Local .kmodel/.tflite").assertExists()
        composeRule.onNodeWithTag("ai_models_summary").assertTextEquals("0 of 4 model packs installed offline")
    }

    @Test
    fun `model kind chips expose radio role and status state description`() {
        val state = mutableStateOf(sampleState())
        mountPanel(state = state)
        AiModelKind.entries.forEach { kind ->
            val selected = kind == AiModelKind.SAM2
            val chip = composeRule.onNodeWithTag(chipTag(kind))
            chip.assertExists()
            if (selected) {
                chip.assertIsSelected()
            } else {
                chip.assertIsNotSelected()
            }
            chip.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            chip.assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    "${if (selected) "Selected" else "Not selected"}, Not installed",
                ),
            )
        }
        composeRule.runOnIdle {
            state.value =
                state.value.copy(
                    rows =
                        state.value.rows.map {
                            if (it.kind == AiModelKind.DEPTH_ANYTHING_V2) {
                                it.copy(status = ModelPackStatus.VALIDATING)
                            } else {
                                it
                            }
                        },
                )
        }
        composeRule
            .onNodeWithTag(chipTag(AiModelKind.DEPTH_ANYTHING_V2))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Not selected, Validating"))
    }

    @Test
    fun `selecting chip invokes onSelectKind and updates detail card`() {
        val state = mutableStateOf(sampleState())
        val selections = mutableListOf<AiModelKind>()
        mountPanel(
            state = state,
            onSelectKind = {
                selections += it
                state.value = onSelectKind(state.value, it)
            },
        )
        composeRule.onNodeWithTag("ai_models_detail_kind").assertTextEquals(AiModelKind.SAM2.displayName)
        composeRule.onNodeWithTag(chipTag(AiModelKind.WHISPER)).performClick()
        assertEquals(listOf(AiModelKind.WHISPER), selections)
        composeRule.onNodeWithTag("ai_models_detail_kind").assertTextEquals(AiModelKind.WHISPER.displayName)
        composeRule.onNodeWithTag(chipTag(AiModelKind.WHISPER)).assertIsSelected()
        composeRule.onNodeWithTag(chipTag(AiModelKind.SAM2)).assertIsNotSelected()
    }

    @Test
    fun `load local pack button invokes callback with selected kind`() {
        val state = mutableStateOf(sampleState())
        val loads = mutableListOf<AiModelKind>()
        mountPanel(
            state = state,
            onSelectKind = { state.value = onSelectKind(state.value, it) },
            onLoadLocalPack = { loads += it },
        )
        composeRule.onNodeWithTag("ai_models_load_button").performClick()
        composeRule.onNodeWithTag(chipTag(AiModelKind.RIFE)).performClick()
        composeRule.onNodeWithTag("ai_models_load_button").performClick()
        assertEquals(listOf(AiModelKind.SAM2, AiModelKind.RIFE), loads)
    }

    @Test
    fun `two tap remove reveals confirm and cancel with polite live region`() {
        val state = mutableStateOf(installedState())
        var confirmations = 0
        mountPanel(
            state = state,
            onRequestRemove = { state.value = onRequestRemove(state.value, it) },
            onConfirmRemove = {
                confirmations++
                state.value = onConfirmRemove(state.value)
            },
            onCancelRemove = { state.value = onCancelRemove(state.value) },
        )
        composeRule.onNodeWithTag("ai_models_confirm_remove_button").assertDoesNotExist()
        composeRule.onNodeWithTag("ai_models_remove_button").performClick()
        composeRule
            .onNodeWithTag("ai_models_confirm_prompt")
            .assertExists()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithText("Confirm pack removal?").assertExists()
        composeRule.onNodeWithTag("ai_models_cancel_remove_button").performClick()
        composeRule.onNodeWithTag("ai_models_confirm_remove_button").assertDoesNotExist()
        composeRule.onNodeWithTag("ai_models_remove_button").performClick()
        composeRule.onNodeWithTag("ai_models_confirm_remove_button").performClick()
        assertEquals(1, confirmations)
        composeRule.onNodeWithTag("ai_models_confirm_remove_button").assertDoesNotExist()
        composeRule.onNodeWithTag("ai_models_remove_button").assertIsNotEnabled()
    }

    @Test
    fun `error banner renders assertive live region and dismisses`() {
        val state = mutableStateOf(sampleState(errorMessage = "Pack rejected: SHA-256 mismatch"))
        mountPanel(
            state = state,
            onDismissError = { state.value = onDismissError(state.value) },
        )
        composeRule
            .onNodeWithTag("ai_models_error_banner")
            .assertExists()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        composeRule.onNodeWithTag("ai_models_error_text").assertTextEquals("Pack rejected: SHA-256 mismatch")
        composeRule.onNodeWithContentDescription("Dismiss error").assertExists()
        composeRule.onNodeWithTag("ai_models_dismiss_error_button").performClick()
        composeRule.onNodeWithTag("ai_models_error_banner").assertDoesNotExist()
    }

    @Test
    fun `status banner renders polite live region without raw enums`() {
        val message = "Installed $LONG_MODEL_FILE_NAME"
        mountPanel(state = mutableStateOf(sampleState(statusMessage = message)))
        composeRule
            .onNodeWithTag("ai_models_status_banner")
            .assertExists()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag("ai_models_status_text").assertTextEquals(message)
        ModelPackStatus.entries.forEach { status ->
            composeRule.onNodeWithText(status.name).assertDoesNotExist()
        }
        PreferredNpuBackend.entries.forEach { backend ->
            composeRule.onNodeWithText(backend.name).assertDoesNotExist()
        }
    }

    // ------------------------------------------------------------------
    // Theme, touch target, RTL & nested scroll (4)
    // ------------------------------------------------------------------

    @Test
    fun `renders cleanly across all three studio themes`() {
        composeRule.setContent {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                StudioThemeId.entries.forEach { themeId ->
                    KinetixTheme(themeId = themeId) {
                        OfflineAiModelsPanel(
                            state = installedState(),
                            onSelectKind = {},
                            onLoadLocalPack = {},
                            onRequestRemove = {},
                            onConfirmRemove = {},
                            onCancelRemove = {},
                            onDismissError = {},
                            enableScroll = false,
                        )
                    }
                }
            }
        }
        composeRule.onAllNodesWithTag("offline_ai_models_panel").assertCountEquals(3)
        composeRule.onAllNodesWithTag("ai_models_offline_badge").assertCountEquals(3)
    }

    @Test
    fun `touch targets respect compact 32dp and large 48dp opt in`() {
        val large = mutableStateOf(false)
        val state =
            mutableStateOf(
                sampleState(
                    rows =
                        AiModelKind.entries.map { kind ->
                            if (kind == AiModelKind.SAM2) {
                                installedRow(kind)
                            } else {
                                ModelPackRowUi(kind, ModelPackStatus.NOT_INSTALLED)
                            }
                        },
                    pendingRemoveKind = AiModelKind.SAM2,
                    errorMessage = "Pack rejected",
                ),
            )
        composeRule.setContent {
            KinetixTheme(largeTouchTargets = large.value) {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = 1f),
                ) {
                    OfflineAiModelsPanel(
                        state = state.value,
                        onSelectKind = {},
                        onLoadLocalPack = {},
                        onRequestRemove = {},
                        onConfirmRemove = {},
                        onCancelRemove = {},
                        onDismissError = {},
                    )
                }
            }
        }
        val touchTags =
            listOf(
                "ai_models_load_button",
                "ai_models_remove_button",
                "ai_models_dismiss_error_button",
                "ai_models_confirm_remove_button",
                "ai_models_cancel_remove_button",
            ) + AiModelKind.entries.map { chipTag(it) }
        touchTags.forEach { tag ->
            composeRule.onNodeWithTag(tag).assertWidthIsAtLeast(32.dp)
            composeRule.onNodeWithTag(tag).assertHeightIsEqualTo(32.dp)
        }
        composeRule.runOnIdle { large.value = true }
        touchTags.forEach { tag ->
            composeRule.onNodeWithTag(tag).assertWidthIsAtLeast(48.dp)
            composeRule.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp)
        }
        composeRule.onNodeWithTag("ai_models_load_button").performScrollTo().requestFocus()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ai_models_load_button").assertIsFocused()
        composeRule.onNodeWithTag(chipTag(AiModelKind.SAM2)).performScrollTo().requestFocus()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(chipTag(AiModelKind.SAM2)).assertIsFocused()
    }

    @Test
    fun `rtl layout mirrors without text overflow`() {
        mountPanel(state = mutableStateOf(installedState()), rtl = true, fontScale = 1f)
        assertNoTextOverflow(*textTagsToCheck().toTypedArray())
        val loadBounds = composeRule.onNodeWithTag("ai_models_load_button").getBoundsInRoot()
        val removeBounds = composeRule.onNodeWithTag("ai_models_remove_button").getBoundsInRoot()
        assertTrue(loadBounds.left >= removeBounds.right, "expected RTL mirroring for the action row")
        val firstChip = composeRule.onNodeWithTag(chipTag(AiModelKind.SAM2)).getBoundsInRoot()
        val secondChip = composeRule.onNodeWithTag(chipTag(AiModelKind.DEPTH_ANYTHING_V2)).getBoundsInRoot()
        assertTrue(abs((firstChip.top - secondChip.top).value) <= 1f, "expected the first two chips on one row")
        assertTrue(firstChip.left >= secondChip.right, "expected RTL mirroring for the chip row")
    }

    @Test
    fun `embedded enable scroll false avoids nested scroll crash`() {
        mountPanel(state = mutableStateOf(installedState()), enableScroll = false, outerScroll = true)
        composeRule.onNodeWithTag("offline_ai_models_panel").assertExists()
        composeRule.onNodeWithTag("ai_models_load_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("ai_models_remove_button").performScrollTo().assertIsDisplayed()
    }

    // ------------------------------------------------------------------
    // Dedicated per-viewport renders (9)
    // ------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun `viewport w320dp h640dp 420dpi`() {
        assertViewportRendersWithoutTextOverflow()
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-420dpi")
    fun `viewport w360dp h800dp 420dpi`() {
        assertViewportRendersWithoutTextOverflow()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-420dpi")
    fun `viewport w412dp h915dp 420dpi`() {
        assertViewportRendersWithoutTextOverflow()
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-420dpi")
    fun `viewport w640dp h320dp 420dpi`() {
        assertViewportRendersWithoutTextOverflow()
    }

    @Test
    @Config(qualifiers = "w673dp-h841dp-420dpi")
    fun `viewport w673dp h841dp 420dpi`() {
        assertViewportRendersWithoutTextOverflow()
    }

    @Test
    @Config(qualifiers = "w840dp-h720dp-420dpi")
    fun `viewport w840dp h720dp 420dpi`() {
        assertViewportRendersWithoutTextOverflow()
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-160dpi")
    fun `viewport w1024dp h768dp 160dpi`() {
        assertViewportRendersWithoutTextOverflow()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-160dpi")
    fun `viewport w1280dp h800dp 160dpi`() {
        assertViewportRendersWithoutTextOverflow()
    }

    @Test
    @Config(qualifiers = "w1440dp-h900dp-160dpi")
    fun `viewport w1440dp h900dp 160dpi`() {
        assertViewportRendersWithoutTextOverflow()
    }

    // ------------------------------------------------------------------
    // fontScale threshold & scroll reachability (3)
    // ------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w640dp-h915dp-420dpi")
    fun `font scale breakpoints stack and side by side geometry`() {
        val layout = mutableStateOf(360.dp to 1.15f)
        composeRule.setContent {
            val (width, fontScale) = layout.value
            KinetixTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = fontScale),
                ) {
                    Box(Modifier.requiredWidth(width).fillMaxHeight()) {
                        OfflineAiModelsPanel(
                            state = installedState(),
                            onSelectKind = {},
                            onLoadLocalPack = {},
                            onRequestRemove = {},
                            onConfirmRemove = {},
                            onCancelRemove = {},
                            onDismissError = {},
                        )
                    }
                }
            }
        }

        fun actionBounds(): Pair<DpRect, DpRect> {
            composeRule.onNodeWithTag("ai_models_load_button").performScrollTo()
            val load = composeRule.onNodeWithTag("ai_models_load_button").getBoundsInRoot()
            val remove = composeRule.onNodeWithTag("ai_models_remove_button").getBoundsInRoot()
            return load to remove
        }

        fun assertStacked() {
            val (load, remove) = actionBounds()
            assertTrue(remove.top >= load.bottom, "expected stacked actions at ${layout.value}")
        }

        fun assertSideBySide() {
            val (load, remove) = actionBounds()
            assertTrue(abs((remove.top - load.top).value) <= 1f, "expected equal tops at ${layout.value}")
            assertTrue(remove.left >= load.right, "expected side-by-side actions at ${layout.value}")
        }
        assertStacked()
        composeRule.runOnIdle { layout.value = 412.dp to 1.15f }
        assertSideBySide()
        composeRule.runOnIdle { layout.value = 412.dp to 1.3f }
        assertStacked()
        composeRule.runOnIdle { layout.value = 560.dp to 1.5f }
        assertStacked()
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun `font scale 200 w320 no overflow and reaches remove button`() {
        mountPanel(state = mutableStateOf(installedState()), fontScale = 2f)
        assertNoTextOverflow(*textTagsToCheck().toTypedArray())
        composeRule.onNodeWithTag("ai_models_remove_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-420dpi")
    fun `font scale 200 w640 h320 stacks no overflow and scrolls`() {
        mountPanel(state = mutableStateOf(installedState()), fontScale = 2f)
        val load = composeRule.onNodeWithTag("ai_models_load_button").getUnclippedBoundsInRoot()
        val remove = composeRule.onNodeWithTag("ai_models_remove_button").getUnclippedBoundsInRoot()
        assertTrue(remove.top >= load.bottom, "expected stacked actions at w640 fontScale 2")
        assertNoTextOverflow(*textTagsToCheck().toTypedArray())
        composeRule.onNodeWithTag("ai_models_remove_button").performScrollTo().assertIsDisplayed()
    }
}
