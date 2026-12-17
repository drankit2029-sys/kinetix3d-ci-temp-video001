package com.kinetix3d.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.kinetix3d.render.demoKernelGraph
import com.kinetix3d.ui.theme.KinetixTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals

/** TASK-043 WS-2: preset share card inputs survive restoration and reset when the sheet is reopened. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task043PresetShareCardSheetTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun editableText(label: String): String =
        composeRule
            .onNodeWithContentDescription(label)
            .fetchSemanticsNode()
            .config[SemanticsProperties.EditableText]
            .text

    @Test
    fun `state restoration preserves share card fields`() {
        val restore = StateRestorationTester(composeRule)
        restore.setContent {
            KinetixTheme {
                PresetShareCardSheet(
                    visible = true,
                    graph = demoKernelGraph(listOf("glitch")),
                    onDismiss = {},
                    onImportPayload = {},
                    qrEncoder = { null },
                )
            }
        }
        composeRule.onNodeWithContentDescription("Title").performTextReplacement("Title A")
        composeRule.onNodeWithContentDescription("Creator handle").performTextReplacement("@creator")
        composeRule.onNodeWithContentDescription("Remixed from (optional)").performTextReplacement("@original")

        restore.emulateSavedInstanceStateRestore()

        assertEquals("Title A", editableText("Title"))
        assertEquals("@creator", editableText("Creator handle"))
        assertEquals("@original", editableText("Remixed from (optional)"))
    }

    @Test
    fun `state restoration preserves import tab and link input`() {
        val restore = StateRestorationTester(composeRule)
        restore.setContent {
            KinetixTheme {
                PresetShareCardSheet(
                    visible = true,
                    graph = demoKernelGraph(listOf("glitch")),
                    onDismiss = {},
                    onImportPayload = {},
                    qrEncoder = { null },
                )
            }
        }
        composeRule.onNodeWithText("Import Link").performClick()
        composeRule
            .onNodeWithContentDescription("Preset link")
            .performTextReplacement("https://kx3d.app/p/v1/abc")

        restore.emulateSavedInstanceStateRestore()

        composeRule.onNodeWithText("Import Link").assertIsSelected()
        assertEquals("https://kx3d.app/p/v1/abc", editableText("Preset link"))
    }

    @Test
    fun `toggling visible resets fields to defaults`() {
        var visible by mutableStateOf(true)
        composeRule.setContent {
            KinetixTheme {
                PresetShareCardSheet(
                    visible = visible,
                    graph = demoKernelGraph(listOf("glitch")),
                    onDismiss = {},
                    onImportPayload = {},
                    qrEncoder = { null },
                )
            }
        }
        composeRule.onNodeWithContentDescription("Title").performTextReplacement("Changed")
        composeRule.onNodeWithText("Import Link").performClick()

        composeRule.runOnIdle { visible = false }
        composeRule.waitForIdle()
        composeRule.runOnIdle { visible = true }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Share Card").assertIsSelected()
        assertEquals("Untitled preset", editableText("Title"))
    }
}
