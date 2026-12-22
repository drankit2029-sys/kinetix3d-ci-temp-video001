package com.kinetix3d.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.theme.StudioThemeId
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * TASK-062B WS-2: PrivacyComplianceSheet local-LAN P2P copy across form factors, font scales,
 * layout directions and all three Studio themes, asserting real text-fit invariants.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task062bPrivacyAndA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val introCopy =
        "Kinetix3D Studio is offline-first. Your media, presets, and project files stay on " +
            "this device unless you explicitly share them or start a local Wi-Fi/LAN sync."

    private fun mount(
        fontScale: Float = 1f,
        rtl: State<Boolean> = mutableStateOf(false),
        themeId: State<StudioThemeId> = mutableStateOf(StudioThemeId.OBSIDIAN_PRO),
    ) {
        composeRule.setContent {
            KinetixTheme(themeId = themeId.value) {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = fontScale),
                    LocalLayoutDirection provides if (rtl.value) LayoutDirection.Rtl else LayoutDirection.Ltr,
                ) {
                    PrivacyComplianceSheet(visible = true, onDismiss = {}, onShareDiagnostics = {})
                }
            }
        }
    }

    private fun assertTextFits(text: String) {
        val interaction = composeRule.onNodeWithText(text, useUnmergedTree = true)
        val node = interaction.fetchSemanticsNode()
        val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
        val results = mutableListOf<TextLayoutResult>()
        action?.invoke(results)
        val layout = results.firstOrNull() ?: error("$text must expose GetTextLayoutResult")
        assertFalse(layout.didOverflowHeight, "$text overflowed its height")
        assertFalse(layout.multiParagraph.didExceedMaxLines, "$text exceeded its max lines")
        assertTrue(layout.size.width <= node.size.width, "$text ${layout.size.width} wider than ${node.size.width}")
    }

    private fun assertSheetInvariants() {
        composeRule.onNodeWithText("Local LAN P2P Only (Zero Cloud)").assertExists()
        assertTextFits("LAN P2P ONLY")
        assertTextFits(introCopy)
        composeRule.onNodeWithText("Share PII-Redacted Diagnostics").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Close").performScrollTo().assertHeightIsAtLeast(48.dp)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h640dp-420dpi")
    fun `compact portrait at 2x font fits in ltr and rtl`() {
        val rtl = mutableStateOf(false)
        mount(fontScale = 2f, rtl = rtl)
        assertSheetInvariants()
        composeRule.runOnIdle { rtl.value = true }
        assertSheetInvariants()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w640dp-h320dp-420dpi")
    fun `compact landscape at 2x font has no body overflow`() {
        mount(fontScale = 2f)
        assertSheetInvariants()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w673dp-h841dp-420dpi")
    fun `foldable unfolded at 1_5x font keeps controls reachable`() {
        mount(fontScale = 1.5f)
        assertSheetInvariants()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h800dp-160dpi")
    fun `tablet landscape drops the stale zero network copy`() {
        mount()
        assertSheetInvariants()
        composeRule.onNodeWithText("Zero Network Permissions").assertDoesNotExist()
        composeRule.onNodeWithText("NO NETWORK PERMISSIONS").assertDoesNotExist()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w1440dp-h900dp-160dpi")
    fun `desktop rtl renders the updated copy without overflow`() {
        mount(rtl = mutableStateOf(true))
        assertSheetInvariants()
    }

    @Test
    fun `all three studio themes render the updated copy cleanly`() {
        val themeId = mutableStateOf(StudioThemeId.OBSIDIAN_PRO)
        mount(themeId = themeId)
        StudioThemeId.entries.forEach { id ->
            composeRule.runOnIdle { themeId.value = id }
            assertSheetInvariants()
        }
    }
}
