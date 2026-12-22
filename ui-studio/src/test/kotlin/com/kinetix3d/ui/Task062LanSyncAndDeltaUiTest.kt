package com.kinetix3d.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.sync.DeltaBundleSummary
import com.kinetix3d.ui.sync.LanSyncAndDeltaPanel
import com.kinetix3d.ui.sync.LanSyncUiPhase
import com.kinetix3d.ui.sync.LanSyncUiState
import com.kinetix3d.ui.sync.PeerSummary
import com.kinetix3d.ui.sync.deltaReductionPercent
import com.kinetix3d.ui.sync.formatByteSize
import com.kinetix3d.ui.sync.formatShortHash
import com.kinetix3d.ui.sync.sanitizePairingCodeInput
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.theme.StudioThemeId
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * TASK-062 WS-2: LAN Sync & Delta panel, pairing code field, transfer progress,
 * two-tap destructive confirmations and responsive stacking.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task062LanSyncAndDeltaUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    // ------------------------------------------------------------------
    // Fixtures & helpers
    // ------------------------------------------------------------------

    private fun sampleDelta(isNoOp: Boolean = false): DeltaBundleSummary =
        DeltaBundleSummary(
            projectId = "project-062",
            baseHashHex = "a".repeat(64),
            targetHashHex = "b".repeat(64),
            fullProjectBytes = 4096,
            deltaWireBytes = 1024,
            changedEntityCount = 7,
            isNoOp = isNoOp,
        )

    private fun sampleState(
        phase: LanSyncUiPhase = LanSyncUiPhase.IDLE,
        pairingCode: String = "",
        peers: List<PeerSummary> = listOf(PeerSummary("peer-a", "Peer A", paired = true)),
        activePeerId: String? = "peer-a",
        deltaSummary: DeltaBundleSummary? = sampleDelta(),
        chunksCompleted: Int = 0,
        totalChunks: Int = 0,
        statusMessage: String? = null,
        errorMessage: String? = null,
    ): LanSyncUiState =
        LanSyncUiState(
            phase = phase,
            pairingCode = pairingCode,
            peers = peers,
            activePeerId = activePeerId,
            deltaSummary = deltaSummary,
            chunksCompleted = chunksCompleted,
            totalChunks = totalChunks,
            statusMessage = statusMessage,
            errorMessage = errorMessage,
        )

    private fun mountPanel(
        state: MutableState<LanSyncUiState> = mutableStateOf(sampleState()),
        onPairingCodeChange: (String) -> Unit = {},
        onSelectPeer: (String) -> Unit = {},
        onStartPairing: () -> Unit = {},
        onSendDelta: () -> Unit = {},
        onGenerateDelta: () -> Unit = {},
        onDisconnectPeer: () -> Unit = {},
        onResetPairing: () -> Unit = {},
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
                        LanSyncAndDeltaPanel(
                            state = state.value,
                            onPairingCodeChange = onPairingCodeChange,
                            onSelectPeer = onSelectPeer,
                            onStartPairing = onStartPairing,
                            onSendDelta = onSendDelta,
                            onGenerateDelta = onGenerateDelta,
                            onDisconnectPeer = onDisconnectPeer,
                            onResetPairing = onResetPairing,
                            enableScroll = enableScroll,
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
    // MultiParagraph.width is the full constraint, so didOverflowWidth (and therefore
    // hasVisualOverflow) is vacuously true even for a plain short Text (verified with an
    // isolated probe). Assert the meaningful no-clipping invariants instead.
    private fun assertNoTextOverflow(vararg tags: String) {
        tags.forEach { tag ->
            val node = composeRule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
            val layout = composeRule.onNodeWithTag(tag, useUnmergedTree = true).textLayout()
            assertFalse(layout.didOverflowHeight, "$tag overflowed its height")
            assertFalse(layout.multiParagraph.didExceedMaxLines, "$tag exceeded its max lines")
            assertTrue(
                layout.size.width <= node.size.width,
                "$tag text ${layout.size.width} wider than node ${node.size.width}",
            )
        }
    }

    private fun assertPanelRenders() {
        composeRule.onNodeWithTag("lan_sync_panel").assertIsDisplayed()
        composeRule.onNodeWithTag("lan_sync_phase_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("lan_sync_transport_note").assertIsDisplayed()
        composeRule.onNodeWithTag("lan_sync_delta_summary").assertIsDisplayed()
        composeRule.onNodeWithTag("lan_sync_pairing_code_input").performScrollTo().assertIsDisplayed()
    }

    private fun widthOf(tag: String): Dp {
        val node = composeRule.onNodeWithTag(tag).fetchSemanticsNode()
        return with(composeRule.density) { node.boundsInRoot.width.toDp() }
    }

    private fun assertScaleLayoutFits() {
        assertNoTextOverflow("lan_sync_phase_badge")
        val noteNode =
            composeRule
                .onNodeWithText(
                    "Transport runs in offline loopback mode until LAN permissions are approved.",
                    useUnmergedTree = true,
                )
        val note = noteNode.textLayout()
        assertFalse(note.didOverflowHeight)
        assertFalse(note.multiParagraph.didExceedMaxLines)
        assertTrue(note.size.width <= noteNode.fetchSemanticsNode().size.width)
        composeRule.onNodeWithTag("lan_sync_reset_pairing_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("lan_sync_generate_delta_button").performScrollTo().assertIsDisplayed()
    }

    // ------------------------------------------------------------------
    // LanSyncUiState helpers (5)
    // ------------------------------------------------------------------

    @Test
    fun `format short hash keeps lowercase prefix and blank marker`() {
        assertEquals("—", formatShortHash(""))
        assertEquals("—", formatShortHash("   "))
        val hash = "0123456789ABCDEF".repeat(8)
        assertEquals("01234567", formatShortHash(hash))
        assertEquals("0123", formatShortHash(hash, prefixChars = 4))
        assertEquals("", formatShortHash(hash, prefixChars = 0))
    }

    @Test
    fun `format byte size renders deterministic units and clamps negatives`() {
        assertEquals("0 B", formatByteSize(0))
        assertEquals("512 B", formatByteSize(512))
        assertEquals("1.0 KB", formatByteSize(1024))
        assertEquals("1.5 KB", formatByteSize(1536))
        assertEquals("1.0 MB", formatByteSize(1024 * 1024))
        assertEquals("8.0 MB", formatByteSize(8 * 1024 * 1024))
        assertEquals("0 B", formatByteSize(-42))
    }

    @Test
    fun `delta reduction percent uses long math and clamps`() {
        assertEquals(0, deltaReductionPercent(0, 0))
        assertEquals(0, deltaReductionPercent(-5, 0))
        assertEquals(75, deltaReductionPercent(4096, 1024))
        assertEquals(0, deltaReductionPercent(1024, 1024))
        assertEquals(0, deltaReductionPercent(1024, 2048))
        assertEquals(100, deltaReductionPercent(1024, 0))
        // (21_474_837 - 21_474) * 100 overflows a signed Int32; Long math yields 99.
        assertEquals(99, deltaReductionPercent(21_474_837, 21_474))
    }

    @Test
    fun `sanitize pairing code keeps digits only and caps at six`() {
        assertEquals("", sanitizePairingCodeInput("abc-!?"))
        assertEquals("1234", sanitizePairingCodeInput("1a2b3c4d"))
        assertEquals("012345", sanitizePairingCodeInput("01 23-45 67"))
    }

    @Test
    fun `transfer fraction clamps and can send delta guards state`() {
        val idle = sampleState(peers = emptyList(), activePeerId = null, deltaSummary = null)
        assertEquals(0f, idle.transferFraction)
        assertEquals(0.5f, idle.copy(chunksCompleted = 4, totalChunks = 8).transferFraction)
        assertEquals(1f, idle.copy(chunksCompleted = 9, totalChunks = 8).transferFraction)
        assertEquals(0f, idle.copy(chunksCompleted = -2, totalChunks = 8).transferFraction)
        assertFalse(idle.canSendDelta)
        val paired = sampleState()
        assertTrue(paired.canSendDelta)
        assertEquals("Peer A", paired.activePeer?.displayName)
        assertFalse(paired.copy(deltaSummary = sampleDelta(isNoOp = true)).canSendDelta)
        assertFalse(paired.copy(phase = LanSyncUiPhase.TRANSFERRING).canSendDelta)
        assertFalse(paired.copy(activePeerId = "peer-b").canSendDelta)
    }

    // ------------------------------------------------------------------
    // Core UI interaction, confirmations & TalkBack semantics (7)
    // ------------------------------------------------------------------

    @Test
    fun `phase badge uses friendly label and transport note explains loopback`() {
        mountPanel(state = mutableStateOf(sampleState(phase = LanSyncUiPhase.OFFER_PENDING)))
        composeRule.onNodeWithTag("lan_sync_phase_badge").assertTextEquals("Offer pending")
        composeRule.onNodeWithText("OFFER_PENDING").assertDoesNotExist()
        composeRule.onNodeWithTag("lan_sync_transport_note").assertIsDisplayed()
        composeRule
            .onNodeWithText("Transport runs in offline loopback mode until LAN permissions are approved.")
            .assertIsDisplayed()
    }

    @Test
    fun `delta summary shows hashes sizes savings and entity count and no-op disables send`() {
        val state = mutableStateOf(sampleState())
        mountPanel(state = state)
        composeRule.onNodeWithTag("lan_sync_delta_summary").assertIsDisplayed()
        composeRule.onNodeWithText("aaaaaaaa").assertExists()
        composeRule.onNodeWithText("bbbbbbbb").assertExists()
        composeRule.onNodeWithText("1.0 KB vs 4.0 KB full").assertExists()
        composeRule.onNodeWithText("Saved 75%").assertExists()
        composeRule.onNodeWithText("7 entities changed").assertExists()
        composeRule.onNodeWithTag("lan_sync_send_delta_button").performScrollTo().assertIsEnabled()
        composeRule.runOnIdle { state.value = state.value.copy(deltaSummary = sampleDelta(isNoOp = true)) }
        composeRule.onNodeWithText("No changes").assertExists()
        composeRule.onNodeWithTag("lan_sync_send_delta_button").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `pairing input hides its label sanitizes digits and gates pair`() {
        val state = mutableStateOf(sampleState(activePeerId = null))
        mountPanel(
            state = state,
            onPairingCodeChange = { state.value = state.value.copy(pairingCode = it) },
        )
        composeRule
            .onNodeWithText("6-digit pairing code", useUnmergedTree = true)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility))
        composeRule.onAllNodesWithText("6-digit pairing code").assertCountEquals(1)
        composeRule
            .onNodeWithTag("lan_sync_pairing_code_input")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentDescription,
                    listOf("6-digit pairing code"),
                ),
            ).performScrollTo()
            .performTextInput("12ab34")
        assertEquals("1234", state.value.pairingCode)
        composeRule.onNodeWithTag("lan_sync_pair_button").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("lan_sync_pairing_code_input").performTextInput("567890")
        assertEquals("123456", state.value.pairingCode)
        composeRule.onNodeWithTag("lan_sync_pair_button").performScrollTo().assertIsNotEnabled()
        composeRule.runOnIdle { state.value = state.value.copy(activePeerId = "peer-a") }
        composeRule.onNodeWithTag("lan_sync_pair_button").performScrollTo().assertIsEnabled()
        composeRule.runOnIdle { state.value = state.value.copy(phase = LanSyncUiPhase.TRANSFERRING) }
        composeRule.onNodeWithTag("lan_sync_pair_button").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `peer chips are radio selectables with combined state descriptions`() {
        val selected = mutableListOf<String>()
        mountPanel(
            state =
                mutableStateOf(
                    sampleState(
                        peers = listOf(PeerSummary("peer-a", "A", true), PeerSummary("peer-b", "B", false)),
                        activePeerId = "peer-a",
                    ),
                ),
            onSelectPeer = { selected += it },
        )
        composeRule
            .onNodeWithTag("lan_sync_peer_peer-a")
            .performScrollTo()
            .assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Selected, Paired"))
        composeRule
            .onNodeWithTag("lan_sync_peer_peer-b")
            .performScrollTo()
            .assertIsNotSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Not selected, Unpaired"))
        composeRule.onNodeWithTag("lan_sync_peer_peer-b").performClick()
        assertEquals(listOf("peer-b"), selected)
    }

    @Test
    fun `transferring phase exposes progress range info and chunk caption`() {
        mountPanel(
            state =
                mutableStateOf(
                    sampleState(
                        phase = LanSyncUiPhase.TRANSFERRING,
                        chunksCompleted = 3,
                        totalChunks = 8,
                    ),
                ),
        )
        composeRule.onNodeWithTag("lan_sync_progress_bar").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("3 / 8 chunks").assertExists()
        val info =
            composeRule
                .onNodeWithTag("lan_sync_progress_bar")
                .fetchSemanticsNode()
                .config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(0.375f, info.current)
        assertEquals(0f, info.range.start)
        assertEquals(1f, info.range.endInclusive)
    }

    @Test
    fun `error banner keeps full message wrapped assertive and suppresses status`() {
        val message =
            "Pairing rejected: the challenge proof did not match the peer. " +
                "Verify the six-digit code, then retry the transfer."
        mountPanel(
            state =
                mutableStateOf(
                    sampleState(
                        phase = LanSyncUiPhase.ERROR,
                        errorMessage = message,
                        statusMessage = "stale status",
                    ),
                ),
        )
        composeRule
            .onNodeWithTag("lan_sync_error_banner")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        composeRule.onNodeWithTag("lan_sync_error_text").assertTextEquals(message)
        composeRule.onNodeWithTag("lan_sync_status_banner").assertDoesNotExist()
        assertNoTextOverflow("lan_sync_error_text")
    }

    @Test
    fun `two tap confirmations arm confirm cancel and rearm on peer change`() {
        val state =
            mutableStateOf(
                sampleState(
                    peers = listOf(PeerSummary("peer-a", "Peer A", true), PeerSummary("peer-b", "Peer B", false)),
                    activePeerId = "peer-a",
                ),
            )
        var disconnects = 0
        var resets = 0
        mountPanel(
            state = state,
            onDisconnectPeer = { disconnects++ },
            onResetPairing = { resets++ },
        )
        composeRule.onNodeWithContentDescription("Confirm disconnect?").assertDoesNotExist()
        composeRule.onNodeWithTag("lan_sync_disconnect_button").performScrollTo().performClick()
        composeRule
            .onNodeWithContentDescription("Confirm disconnect?")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag("lan_sync_disconnect_confirm_button").performScrollTo().performClick()
        assertEquals(1, disconnects)
        composeRule.onNodeWithContentDescription("Confirm disconnect?").assertDoesNotExist()
        composeRule.onNodeWithTag("lan_sync_disconnect_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("lan_sync_disconnect_cancel_button").performScrollTo().performClick()
        assertEquals(1, disconnects)
        composeRule.onNodeWithContentDescription("Confirm disconnect?").assertDoesNotExist()
        composeRule.onNodeWithTag("lan_sync_disconnect_button").performScrollTo().performClick()
        composeRule.onNodeWithContentDescription("Confirm disconnect?").assertExists()
        composeRule.runOnIdle { state.value = state.value.copy(activePeerId = "peer-b") }
        composeRule.onNodeWithContentDescription("Confirm disconnect?").assertDoesNotExist()
        composeRule.onNodeWithTag("lan_sync_reset_pairing_button").performScrollTo().performClick()
        composeRule
            .onNodeWithContentDescription("Confirm pairing reset?")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag("lan_sync_reset_confirm_button").performScrollTo().performClick()
        assertEquals(1, resets)
    }

    // ------------------------------------------------------------------
    // Themes, touch targets, RTL & nested scroll (4)
    // ------------------------------------------------------------------

    @Test
    fun `panel renders across all three studio themes`() {
        composeRule.setContent {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                StudioThemeId.entries.forEach { themeId ->
                    KinetixTheme(themeId = themeId) {
                        LanSyncAndDeltaPanel(
                            state = sampleState(),
                            onPairingCodeChange = {},
                            onSelectPeer = {},
                            onStartPairing = {},
                            onSendDelta = {},
                            onGenerateDelta = {},
                            onDisconnectPeer = {},
                            onResetPairing = {},
                            enableScroll = false,
                        )
                    }
                }
            }
        }
        composeRule.onAllNodesWithTag("lan_sync_panel").assertCountEquals(3)
        composeRule.onAllNodesWithTag("lan_sync_phase_badge").assertCountEquals(3)
    }

    @Test
    fun `touch targets expand from compact to large for actions and peer chips`() {
        val large = mutableStateOf(false)
        composeRule.setContent {
            KinetixTheme(largeTouchTargets = large.value) {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = 1f),
                ) {
                    LanSyncAndDeltaPanel(
                        state = sampleState(peers = listOf(PeerSummary("peer-a", "A", paired = true))),
                        onPairingCodeChange = {},
                        onSelectPeer = {},
                        onStartPairing = {},
                        onSendDelta = {},
                        onGenerateDelta = {},
                        onDisconnectPeer = {},
                        onResetPairing = {},
                    )
                }
            }
        }
        composeRule.onNodeWithTag("lan_sync_generate_delta_button").assertHeightIsEqualTo(32.dp)
        composeRule.onNodeWithTag("lan_sync_peer_peer-a").assertHeightIsEqualTo(32.dp)
        composeRule.runOnIdle { large.value = true }
        composeRule
            .onNodeWithTag("lan_sync_generate_delta_button")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("lan_sync_send_delta_button").assertWidthIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("lan_sync_peer_peer-a")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `panel mirrors under rtl layout without losing controls`() {
        mountPanel(rtl = true)
        composeRule.onNodeWithTag("lan_sync_panel").assertIsDisplayed()
        composeRule.onNodeWithTag("lan_sync_phase_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("lan_sync_generate_delta_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("lan_sync_pairing_code_input").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `panel composes inside an outer scroll when its own scroll is disabled`() {
        mountPanel(enableScroll = false, outerScroll = true)
        composeRule.onNodeWithTag("lan_sync_panel").assertExists()
        composeRule.onNodeWithTag("lan_sync_reset_pairing_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("lan_sync_disconnect_button").performScrollTo().assertIsDisplayed()
    }

    // ------------------------------------------------------------------
    // fontScale 1.15 stacking threshold (2)
    // ------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w360dp-h800dp-420dpi")
    fun `actions stack vertically at w360 with font scale 1_15`() {
        mountPanel(fontScale = 1.15f)
        composeRule.onNodeWithTag("lan_sync_generate_delta_button").performScrollTo().assertWidthIsAtLeast(300.dp)
        composeRule.onNodeWithTag("lan_sync_send_delta_button").assertWidthIsAtLeast(300.dp)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-420dpi")
    fun `actions stay side by side at w412 with font scale 1_15`() {
        mountPanel(fontScale = 1.15f)
        composeRule.onNodeWithTag("lan_sync_generate_delta_button").performScrollTo()
        assertTrue(widthOf("lan_sync_generate_delta_button") < 300.dp, "expected side-by-side slots")
        assertTrue(widthOf("lan_sync_send_delta_button") < 300.dp, "expected side-by-side slots")
    }

    // ------------------------------------------------------------------
    // Dedicated per-viewport renders (10)
    // ------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun `panel renders at w320`() {
        mountPanel()
        assertPanelRenders()
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-420dpi")
    fun `panel renders at w360`() {
        mountPanel()
        assertPanelRenders()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-420dpi")
    fun `panel renders at w412`() {
        mountPanel()
        assertPanelRenders()
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-420dpi")
    fun `panel renders at w640 landscape`() {
        mountPanel()
        assertPanelRenders()
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-420dpi")
    fun `panel renders at w800 landscape`() {
        mountPanel()
        assertPanelRenders()
    }

    @Test
    @Config(qualifiers = "w720dp-h840dp-420dpi")
    fun `panel renders at w720 foldable`() {
        mountPanel()
        assertPanelRenders()
    }

    @Test
    @Config(qualifiers = "w840dp-h720dp-420dpi")
    fun `panel renders at w840 tablet`() {
        mountPanel()
        assertPanelRenders()
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-160dpi")
    fun `panel renders at w1024`() {
        mountPanel()
        assertPanelRenders()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-160dpi")
    fun `panel renders at w1280`() {
        mountPanel()
        assertPanelRenders()
    }

    @Test
    @Config(qualifiers = "w1440dp-h900dp-160dpi")
    fun `panel renders at w1440`() {
        mountPanel()
        assertPanelRenders()
    }

    // ------------------------------------------------------------------
    // fontScale 1.5 / 2.0 overflow + scroll reachability (5)
    // ------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun `no overflow at w320 font scale 1_5`() {
        mountPanel(fontScale = 1.5f)
        assertScaleLayoutFits()
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun `no overflow at w320 font scale 2_0`() {
        mountPanel(fontScale = 2f)
        assertScaleLayoutFits()
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-420dpi")
    fun `no overflow at w360 font scale 2_0`() {
        mountPanel(fontScale = 2f)
        assertScaleLayoutFits()
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-420dpi")
    fun `no overflow at w640 landscape font scale 2_0`() {
        mountPanel(fontScale = 2f)
        assertScaleLayoutFits()
    }

    @Test
    @Config(qualifiers = "w840dp-h720dp-420dpi")
    fun `no overflow at w840 tablet font scale 2_0`() {
        mountPanel(fontScale = 2f)
        assertScaleLayoutFits()
    }
}
