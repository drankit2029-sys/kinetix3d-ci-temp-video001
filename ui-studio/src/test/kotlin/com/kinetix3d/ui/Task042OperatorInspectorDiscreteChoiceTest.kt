package com.kinetix3d.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.KinetixOperatorCatalog
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.collections.immutable.persistentMapOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals

/** TASK-042 WS-2: discrete-choice finite/label guards in the operator inspector (S001-18). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task042OperatorInspectorDiscreteChoiceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val schema = KinetixOperatorCatalog.byId("kinetix.color-suite")!!

    @Composable
    private fun Control(
        node: GraphNode,
        spec: InspectorControlSpec,
        onCommit: (Map<String, ParamChannel>) -> Unit = {},
    ) {
        KinetixTheme {
            InspectorControl(
                node = node,
                schema = schema,
                control = spec,
                playheadUsProvider = { 0L },
                onSelectNode = {},
                onSplineAction = {},
                onPreviewOverrides = {},
                onCommitChannels = { _, params -> onCommit(params) },
                onToggleKeyframe = { _, _, _ -> },
                onColorPickRequest = { _, _, _ -> },
                onTextInputOrModalActiveChange = {},
            )
        }
    }

    @Test
    fun `empty labels render fallback badge without crash`() {
        val node = GraphNode("t042_empty", "kinetix.color-suite")
        composeRule.setContent {
            Control(
                node,
                InspectorControlSpec.DiscreteChoiceControl(
                    key = "mode",
                    label = "Blend mode",
                    labels = emptyList(),
                    min = 0,
                    max = 0,
                    default = 0,
                ),
            )
        }
        composeRule.onNodeWithText("Blend mode").assertExists()
        composeRule.onNodeWithText("0").assertExists()
    }

    @Test
    fun `non-finite param and inverted bounds render safely`() {
        var node by mutableStateOf(
            GraphNode(
                "t042_nan",
                "kinetix.color-suite",
                params = persistentMapOf("mode" to ParamChannel.constant(Float.NaN)),
            ),
        )
        composeRule.setContent {
            Control(
                node,
                InspectorControlSpec.DiscreteChoiceControl(
                    key = "mode",
                    label = "Blend mode",
                    labels = listOf("A", "B", "C"),
                    min = 2,
                    max = 0,
                    default = 1,
                ),
            )
        }
        composeRule.onNode(hasText("B") and hasClickAction()).assertIsSelected()
        composeRule.runOnIdle {
            node =
                node.copy(
                    params = persistentMapOf("mode" to ParamChannel.constant(Float.POSITIVE_INFINITY)),
                )
        }
        composeRule.onNode(hasText("B") and hasClickAction()).assertIsSelected()
    }

    @Test
    fun `normal discrete choice selects and commits index`() {
        var committed: Map<String, ParamChannel>? = null
        val node =
            GraphNode(
                "t042_choice",
                "kinetix.color-suite",
                params = persistentMapOf("mode" to ParamChannel.constant(0f)),
            )
        composeRule.setContent {
            Control(
                node,
                InspectorControlSpec.DiscreteChoiceControl(
                    key = "mode",
                    label = "Blend mode",
                    labels = listOf("A", "B", "C"),
                    min = 0,
                    max = 2,
                    default = 0,
                ),
            ) { committed = it }
        }
        composeRule.onNode(hasText("A") and hasClickAction()).assertIsSelected()
        composeRule.onNode(hasText("C") and hasClickAction()).performClick()
        composeRule.runOnIdle { assertEquals(2f, committed?.get("mode")?.value) }
    }
}
