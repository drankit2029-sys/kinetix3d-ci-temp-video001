package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.Color4f
import com.kinetix3d.model.TextSource
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals

/** TASK-043 WS-2: mask/text inspector labels, 48.dp chips and NaN-safe color rows. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task043MaskAndTextInspectorA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun hasOnClickLabel(label: String): SemanticsMatcher =
        SemanticsMatcher("OnClick label == $label") { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.config[SemanticsActions.OnClick].label == label
        }

    @Test
    fun `clear mask action exposes its label`() {
        composeRule.setContent { KinetixTheme { MaskInspectorDeck() } }
        composeRule.onNodeWithText("Clear Mask").assert(hasOnClickLabel("Clear mask"))
    }

    @Test
    fun `mask preset pills expose apply labels including the pen tool`() {
        composeRule.setContent { KinetixTheme { MaskInspectorDeck() } }
        composeRule.onNodeWithText("Rect").assert(hasOnClickLabel("Apply Rect mask preset"))
        composeRule.onNodeWithText("Pen").assert(hasOnClickLabel("Open polygon pen tool"))
    }

    @Test
    fun `bold and italic text chips meet 48dp and track selection`() {
        val holder = StudioStateHolder(demoProjectState())
        val source = mutableStateOf(TextSource("Hello"))
        composeRule.setContent {
            KinetixTheme { TextInspectorPanel(holder = holder, clipId = "Title", source = source.value) }
        }
        composeRule
            .onNodeWithContentDescription("Bold")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(hasOnClickLabel("Toggle Bold"))
            .assertIsNotSelected()
        composeRule.onNodeWithContentDescription("Italic").assert(hasOnClickLabel("Toggle Italic"))
        composeRule.runOnIdle { source.value = source.value.copy(bold = true, italic = true) }
        composeRule.onNodeWithContentDescription("Bold").assertIsSelected()
        composeRule.onNodeWithContentDescription("Italic").assertIsSelected()
    }

    @Test
    fun `background chip exposes toggle label and selection`() {
        val holder = StudioStateHolder(demoProjectState())
        val source = mutableStateOf(TextSource("Hello"))
        composeRule.setContent {
            KinetixTheme {
                Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    TextInspectorPanel(holder = holder, clipId = "Title", source = source.value)
                }
            }
        }
        composeRule
            .onNodeWithContentDescription("Background")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .assert(hasOnClickLabel("Toggle Background"))
            .assertIsNotSelected()
        composeRule.runOnIdle { source.value = source.value.copy(backgroundColor = Color4f(0f, 0f, 0f, 0.75f)) }
        composeRule.onNodeWithContentDescription("Background").assertIsSelected()
    }

    @Test
    fun `color rows expose edit labels`() {
        val holder = StudioStateHolder(demoProjectState())
        composeRule.setContent {
            KinetixTheme { TextInspectorPanel(holder = holder, clipId = "Title", source = TextSource("Hello")) }
        }
        composeRule.onNodeWithText("Fill Color").assert(hasOnClickLabel("Edit Fill Color"))
        composeRule.onNodeWithText("Stroke Color").assert(hasOnClickLabel("Edit Stroke Color"))
        composeRule.onNodeWithText("Shadow Color").assert(hasOnClickLabel("Edit Shadow Color"))
    }

    @Test
    fun `safeChannel collapses non-finite channels and clamps finite ones`() {
        assertEquals(0f, safeChannel(Float.NaN))
        assertEquals(0f, safeChannel(Float.POSITIVE_INFINITY))
        assertEquals(0f, safeChannel(Float.NEGATIVE_INFINITY))
        assertEquals(1f, safeChannel(2f))
        assertEquals(0f, safeChannel(-1f))
        assertEquals(0.5f, safeChannel(0.5f))
    }

    @Test
    @Config(qualifiers = "w360dp-h360dp-420dpi")
    fun `text inspector stays scroll-reachable at 360dp square`() {
        val holder = StudioStateHolder(demoProjectState())
        composeRule.setContent {
            KinetixTheme {
                Box(Modifier.size(360.dp).verticalScroll(rememberScrollState())) {
                    TextInspectorPanel(holder = holder, clipId = "Title", source = TextSource("Hello"))
                }
            }
        }
        composeRule.onNodeWithText("Shadow Blur").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w360dp-h360dp-420dpi")
    fun `mask inspector clear action stays reachable at 360dp square`() {
        composeRule.setContent { KinetixTheme { MaskInspectorDeck() } }
        composeRule.onNodeWithText("Clear Mask").performScrollTo().assertIsDisplayed()
    }
}
