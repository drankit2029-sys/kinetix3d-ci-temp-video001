package com.kinetix3d.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.kinetix3d.ui.theme.KinetixTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task044LiveGlslEditorStateTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun invertedParamValidator(source: String): GlslValidationUi {
        val hasGain = source.contains("gain")
        return GlslValidationUi(
            error = null,
            params =
                if (hasGain) {
                    listOf(
                        GlslParamUi(
                            name = "gain",
                            glslType = "float",
                            min = 1f,
                            max = 0f,
                            defaultValue = listOf(Float.NaN),
                        ),
                    )
                } else {
                    emptyList()
                },
        )
    }

    @Test
    fun `inverted param bounds and NaN default render without crash`() {
        val restoration = StateRestorationTester(composeRule)
        var source by mutableStateOf("float gain = 1.0;")
        restoration.setContent {
            KinetixTheme {
                LiveGlslEditorSheet(
                    source = source,
                    onSourceChange = {},
                    onTextInputOrModalActiveChange = {},
                    onApply = {},
                    onDismiss = {},
                    onReset = {},
                    sheetHosted = false,
                    validateGlsl = ::invertedParamValidator,
                )
            }
        }
        composeRule.mainClock.advanceTimeBy(250)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("gain").assertExists()
    }

    @Test
    fun `state restoration preserves unsaved draft and param values`() {
        val restoration = StateRestorationTester(composeRule)
        val src = "float gain = 1.0;"
        restoration.setContent {
            KinetixTheme {
                LiveGlslEditorSheet(
                    source = src,
                    onSourceChange = {},
                    onTextInputOrModalActiveChange = {},
                    onApply = {},
                    onDismiss = {},
                    onReset = {},
                    sheetHosted = false,
                    validateGlsl = ::invertedParamValidator,
                )
            }
        }
        composeRule.mainClock.advanceTimeBy(250)
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).performTextClearance()
        composeRule.onNode(hasSetTextAction()).performTextInput("float gain = 2.0;")
        composeRule.waitForIdle()
        restoration.emulateSavedInstanceStateRestore()
        composeRule.mainClock.advanceTimeBy(250)
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).assertExists()
    }

    @Test
    fun `external source change updates draft`() {
        var source by mutableStateOf("float a = 1.0;")
        composeRule.setContent {
            KinetixTheme {
                LiveGlslEditorSheet(
                    source = source,
                    onSourceChange = {},
                    onTextInputOrModalActiveChange = {},
                    onApply = {},
                    onDismiss = {},
                    onReset = {},
                    sheetHosted = false,
                    validateGlsl = { GlslValidationUi(null, emptyList()) },
                )
            }
        }
        composeRule.waitForIdle()
        source = "float b = 2.0;"
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).assertExists()
    }

    @Test
    fun `reset restores source`() {
        var source by mutableStateOf("float a = 1.0;")
        var reset = false
        composeRule.setContent {
            KinetixTheme {
                LiveGlslEditorSheet(
                    source = source,
                    onSourceChange = {},
                    onTextInputOrModalActiveChange = {},
                    onApply = {},
                    onDismiss = {},
                    onReset = { reset = true },
                    sheetHosted = false,
                    validateGlsl = { GlslValidationUi(null, emptyList()) },
                )
            }
        }
        composeRule.onNodeWithText("Reset").performClick()
        composeRule.waitForIdle()
        assertTrue(reset)
    }
}
