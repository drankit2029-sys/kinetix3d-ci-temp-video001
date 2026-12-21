package com.kinetix3d.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.KinetixOperatorSchema
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.ParamSpec
import com.kinetix3d.model.ProceduralPointSystem
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.collections.immutable.toPersistentMap
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TASK-059 WS-2: v15 distribution inspector controls, radio-group a11y and adaptive precision pills. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task059OperatorInspectorControlTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val distributeSchema: KinetixOperatorSchema =
        ProceduralPointSystem.v15Registry.byId(ProceduralPointSystem.V15_DISTRIBUTE_POINTS_ID)!!

    private val modeSpec: ParamSpec = distributeSchema.params.first { it.key == "mode" }

    private fun distributeNode(params: Map<String, ParamChannel> = emptyMap()): GraphNode =
        GraphNode(
            nodeId = "v15_distribute",
            schemaId = ProceduralPointSystem.V15_DISTRIBUTE_POINTS_ID,
            params = params.toPersistentMap(),
        )

    private fun controlFor(key: String): InspectorControlSpec =
        OperatorInspectorModel.controlSpecFor(distributeSchema, distributeSchema.params.first { it.key == key })

    private fun setControl(
        node: GraphNode,
        control: InspectorControlSpec,
        onCommit: (Map<String, ParamChannel>) -> Unit = {},
    ) {
        composeRule.setContent {
            KinetixTheme {
                InspectorControl(
                    node = node,
                    schema = distributeSchema,
                    control = control,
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
    }

    private fun setPanel(onCommit: (String, Map<String, ParamChannel>) -> Unit = { _, _ -> }) {
        composeRule.setContent {
            KinetixTheme {
                OperatorInspectorPanel(
                    node = distributeNode(),
                    pluginRegistry = ProceduralPointSystem.v15Registry,
                    onCommitChannels = onCommit,
                )
            }
        }
    }

    private fun assertModeChipsAndPills() {
        composeRule
            .onNode(SemanticsMatcher.expectValue(SemanticsProperties.SelectableGroup, Unit))
            .assertExists()
        val rootWidth = composeRule.onRoot().getBoundsInRoot().right
        for (index in 0..3) {
            val chip = composeRule.onNodeWithTag("operator_discrete_mode_$index")
            chip.assertIsDisplayed()
            assertEquals(Role.RadioButton, chip.fetchSemanticsNode().config[SemanticsProperties.Role])
            val bounds = chip.getBoundsInRoot()
            assertTrue(bounds.right <= rootWidth, "chip $index must not be clipped: $bounds > $rootWidth")
        }
        composeRule.onNode(hasTestTag("precision_pill") and hasContentDescription("Seed: 0")).assertIsDisplayed()
        composeRule
            .onNode(hasTestTag("precision_pill") and hasContentDescription("Max Points: 2000"))
            .assertIsDisplayed()
    }

    // ---------------- 1. DiscreteChoiceControl radio semantics ----------------

    @Test
    fun `four choice mode chips expose radio group semantics and 48dp targets`() {
        val nodeState = mutableStateOf(distributeNode())
        var committed: Map<String, ParamChannel>? = null
        composeRule.setContent {
            KinetixTheme {
                InspectorControl(
                    node = nodeState.value,
                    schema = distributeSchema,
                    control = controlFor("mode"),
                    playheadUsProvider = { 0L },
                    onSelectNode = {},
                    onSplineAction = {},
                    onPreviewOverrides = {},
                    onCommitChannels = { _, params ->
                        committed = params
                        nodeState.value = nodeState.value.copy(params = nodeState.value.params.putAll(params))
                    },
                    onToggleKeyframe = { _, _, _ -> },
                    onColorPickRequest = { _, _, _ -> },
                    onTextInputOrModalActiveChange = {},
                )
            }
        }
        composeRule
            .onNode(SemanticsMatcher.expectValue(SemanticsProperties.SelectableGroup, Unit))
            .assertExists()
        val labels = listOf("Poisson Disk", "Grid", "Path Samples", "Mesh Surface")
        labels.forEachIndexed { index, label ->
            val chip = composeRule.onNodeWithTag("operator_discrete_mode_$index")
            chip.assertExists()
            chip.assertWidthIsAtLeast(48.dp)
            chip.assertHeightIsAtLeast(48.dp)
            assertEquals(Role.RadioButton, chip.fetchSemanticsNode().config[SemanticsProperties.Role])
            chip.assert(hasContentDescription("${modeSpec.displayName}: $label"))
        }
        composeRule.onNodeWithTag("operator_discrete_mode_3").performClick()
        composeRule.runOnIdle { assertEquals(3f, committed?.get("mode")?.value) }
        composeRule.onNodeWithTag("operator_discrete_mode_3").assertIsSelected()
    }

    // ---------------- 2. fontScale 2.0 badge wrapping ----------------

    @Test
    @Config(qualifiers = "w320dp-h568dp")
    fun `four choice chips stay clickable at 320dp and font scale 2`() {
        val nodeState = mutableStateOf(distributeNode(mapOf("mode" to ParamChannel.constant(3f))))
        composeRule.setContent {
            KinetixTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                    InspectorControl(
                        node = nodeState.value,
                        schema = distributeSchema,
                        control = controlFor("mode"),
                        playheadUsProvider = { 0L },
                        onSelectNode = {},
                        onSplineAction = {},
                        onPreviewOverrides = {},
                        onCommitChannels = { _, params ->
                            nodeState.value = nodeState.value.copy(params = nodeState.value.params.putAll(params))
                        },
                        onToggleKeyframe = { _, _, _ -> },
                        onColorPickRequest = { _, _, _ -> },
                        onTextInputOrModalActiveChange = {},
                    )
                }
            }
        }
        composeRule.onNodeWithText("Poisson Disk").assertExists()
        composeRule.onAllNodesWithText("Mesh Surface")[0].assertExists()
        composeRule.onNodeWithTag("operator_discrete_mode_1").performScrollTo().performClick()
        composeRule.runOnIdle {
            assertEquals(
                1f,
                nodeState.value.params
                    .getValue("mode")
                    .value,
            )
        }
    }

    // ---------------- 3. IntSliderControl precision input ----------------

    @Test
    fun `wide span int slider renders a precision pill and commits exact typed values`() {
        val nodeState = mutableStateOf(distributeNode())
        var committed: Map<String, ParamChannel>? = null
        composeRule.setContent {
            KinetixTheme {
                InspectorControl(
                    node = nodeState.value,
                    schema = distributeSchema,
                    control = controlFor("seed"),
                    playheadUsProvider = { 0L },
                    onSelectNode = {},
                    onSplineAction = {},
                    onPreviewOverrides = {},
                    onCommitChannels = { _, params ->
                        committed = params
                        nodeState.value = nodeState.value.copy(params = nodeState.value.params.putAll(params))
                    },
                    onToggleKeyframe = { _, _, _ -> },
                    onColorPickRequest = { _, _, _ -> },
                    onTextInputOrModalActiveChange = {},
                )
            }
        }
        composeRule.onNode(hasTestTag("precision_pill") and hasContentDescription("Seed: 0")).assertExists()
        composeRule.onNode(hasTestTag("precision_pill") and hasContentDescription("Seed: 0")).performClick()
        composeRule.onNodeWithContentDescription("Seed value").assertExists()
        composeRule.onNodeWithTag("precision_dialog_input").performTextReplacement("42137")
        composeRule.onNodeWithTag("precision_dialog_ok").performClick()
        composeRule.runOnIdle { assertEquals(42137f, committed?.get("seed")?.value) }
        composeRule.onNode(hasTestTag("precision_pill") and hasContentDescription("Seed: 42137")).assertExists()
    }

    // ---------------- 4. narrow 320dp / fontScale 2.0 stacking ----------------

    @Test
    @Config(qualifiers = "w320dp-h568dp")
    fun `wide span int slider stacks the precision pill and keeps the slider wide enough`() {
        composeRule.setContent {
            KinetixTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                    InspectorControl(
                        node = distributeNode(mapOf("seed" to ParamChannel.constant(42137f))),
                        schema = distributeSchema,
                        control = controlFor("seed"),
                        playheadUsProvider = { 0L },
                        onSelectNode = {},
                        onSplineAction = {},
                        onPreviewOverrides = {},
                        onCommitChannels = { _, _ -> },
                        onToggleKeyframe = { _, _, _ -> },
                        onColorPickRequest = { _, _, _ -> },
                        onTextInputOrModalActiveChange = {},
                    )
                }
            }
        }
        composeRule.onNode(hasTestTag("precision_pill") and hasContentDescription("Seed: 42137")).assertExists()
        composeRule.onNodeWithTag("inspector_slider_seed").assertWidthIsAtLeast(140.dp)
        composeRule.onNodeWithTag("inspector_reset_seed").assertExists()
        composeRule.onNodeWithContentDescription("Toggle keyframe for Seed").assertExists()
    }

    // ---------------- 5. narrow-span slider omits the pill ----------------

    @Test
    fun `narrow span int slider omits the precision pill`() {
        setControl(distributeNode(), InspectorControlSpec.IntSliderControl("amount", "Amount", 0, 10, 5))
        composeRule.onNodeWithTag("inspector_slider_amount").assertExists()
        composeRule.onNodeWithTag("precision_pill").assertDoesNotExist()
    }

    // ---------------- 6. Vec2 extreme finite bounds ----------------

    @Test
    fun `vec2 control survives extreme finite bounds and commits finite values`() {
        var committed: Map<String, ParamChannel>? = null
        setControl(
            distributeNode(),
            InspectorControlSpec.Vec2Control("offset", "Offset", Float.MAX_VALUE, -Float.MAX_VALUE, null),
            onCommit = { committed = it },
        )
        val slider = composeRule.onNodeWithTag("inspector_slider_offset")
        slider.assertExists()
        slider.performTouchInput { down(center) }
        slider.performTouchInput { moveTo(Offset(width - 1f, center.y)) }
        composeRule.waitForIdle()
        slider.performTouchInput { up() }
        composeRule.waitForIdle()
        val value = committed?.get("offset")?.value
        assertTrue(value != null && value.isFinite(), "commit must stay finite: $value")
    }

    // ---------------- 7-10. panel layouts ----------------

    @Test
    @Config(qualifiers = "w673dp-h841dp")
    fun `foldable inspector shows every mode chip and inline precision pill`() {
        var committedMode: Float? = null
        setPanel(onCommit = { _, params -> params["mode"]?.let { committedMode = it.value } })
        assertModeChipsAndPills()
        composeRule.onNodeWithTag("operator_discrete_mode_1").performClick()
        composeRule.runOnIdle { assertEquals(1f, committedMode) }
    }

    @Test
    @Config(qualifiers = "w840dp-h600dp")
    fun `tablet inspector shows every mode chip and inline precision pill`() {
        setPanel()
        assertModeChipsAndPills()
        composeRule.onNode(hasTestTag("precision_pill") and hasContentDescription("Seed: 0")).performClick()
        composeRule.onNodeWithTag("precision_dialog_cancel").performClick()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun `desktop inspector shows every mode chip and inline precision pill`() {
        var committedMode: Float? = null
        setPanel(onCommit = { _, params -> params["mode"]?.let { committedMode = it.value } })
        assertModeChipsAndPills()
        composeRule.onNodeWithTag("operator_discrete_mode_2").performClick()
        composeRule.runOnIdle { assertEquals(2f, committedMode) }
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp")
    fun `compact landscape inspector scrolls and the keypad dialog stays reachable`() {
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    OperatorInspectorPanel(
                        node = distributeNode(),
                        pluginRegistry = ProceduralPointSystem.v15Registry,
                    )
                }
            }
        }
        composeRule.onNodeWithText("Mesh Surface").performScrollTo().performClick()
        composeRule.onAllNodesWithText("Min Distance")[0].performScrollTo().assertExists()
        composeRule.onAllNodesWithText("Max Points")[0].performScrollTo().assertExists()
        composeRule.onAllNodesWithText("Seed")[0].performScrollTo().assertExists()
        composeRule
            .onNode(hasTestTag("precision_pill") and hasContentDescription("Seed: 0"))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithText("OK").assertExists()
        composeRule.onNodeWithText("Cancel").assertExists()
        composeRule.onNodeWithTag("precision_key_7").performScrollTo().assertExists()
    }
}
