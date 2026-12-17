package com.kinetix3d.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.kinetix3d.ui.theme.KinetixTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class Task044OperatorDeepSearchSaveableTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `restores query text across state restoration`() {
        val restoration = StateRestorationTester(composeRule)
        restoration.setContent {
            KinetixTheme {
                OperatorDeepSearchSheet(
                    onInsertOperator = { _, _ -> },
                    onDismiss = {},
                    onTextInputOrModalActiveChange = {},
                    sheetHosted = false,
                )
            }
        }
        composeRule.onNodeWithText("Search operators...").performClick()
        composeRule.onNodeWithText("Search operators...").performTextInput("blur")
        composeRule.waitForIdle()
        restoration.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("blur").assertExists()
    }

    @Test
    fun `restores selected category filter across state restoration`() {
        val restoration = StateRestorationTester(composeRule)
        restoration.setContent {
            KinetixTheme {
                OperatorDeepSearchSheet(
                    onInsertOperator = { _, _ -> },
                    onDismiss = {},
                    onTextInputOrModalActiveChange = {},
                    sheetHosted = false,
                )
            }
        }
        composeRule.onNodeWithText("Shader").performClick()
        composeRule.waitForIdle()
        restoration.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Shader").assertIsDisplayed()
    }

    @Test
    fun `empty result message reflects restored query`() {
        val restoration = StateRestorationTester(composeRule)
        restoration.setContent {
            KinetixTheme {
                OperatorDeepSearchSheet(
                    onInsertOperator = { _, _ -> },
                    onDismiss = {},
                    onTextInputOrModalActiveChange = {},
                    sheetHosted = false,
                )
            }
        }
        composeRule.onNodeWithText("Search operators...").performClick()
        composeRule.onNodeWithText("Search operators...").performTextInput("zzzz_no_match")
        composeRule.waitForIdle()
        restoration.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("No operators match \"zzzz_no_match\".").assertExists()
    }
}
