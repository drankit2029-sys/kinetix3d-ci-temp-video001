package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.KinetixOperatorCatalog
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.TextClipHelper
import com.kinetix3d.model.TextClipPayload
import com.kinetix3d.model.TextSource
import com.kinetix3d.render.glsl.BuiltinGlslRecipes
import com.kinetix3d.ui.inspector.Stage3dParticlesGlslSection
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.collections.immutable.toPersistentMap
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TASK-054 WS-2: operator controls, 3D/GLSL section and text inspector hardening. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task054InspectorControlsHardeningTest {
    @get:Rule
    val rule = createComposeRule()

    private val schema = KinetixOperatorCatalog.byId("kinetix.color-suite")!!

    @Composable
    private fun ControlContent(
        node: GraphNode,
        spec: InspectorControlSpec,
        onCommit: (Map<String, ParamChannel>) -> Unit = {},
        onSelectNode: (String) -> Unit = {},
        onSplineAction: () -> Unit = {},
    ) {
        InspectorControl(
            node = node,
            schema = schema,
            control = spec,
            playheadUsProvider = { 0L },
            onSelectNode = onSelectNode,
            onSplineAction = onSplineAction,
            onPreviewOverrides = {},
            onCommitChannels = { _, params -> onCommit(params) },
            onToggleKeyframe = { _, _, _ -> },
            onColorPickRequest = { _, _, _ -> },
            onTextInputOrModalActiveChange = {},
        )
    }

    private fun setControl(
        node: GraphNode,
        spec: InspectorControlSpec,
        onCommit: (Map<String, ParamChannel>) -> Unit = {},
        onSelectNode: (String) -> Unit = {},
        onSplineAction: () -> Unit = {},
    ) {
        rule.setContent {
            KinetixTheme {
                ControlContent(node, spec, onCommit, onSelectNode, onSplineAction)
            }
        }
    }

    private fun node(
        params: Map<String, ParamChannel> = emptyMap(),
        id: String = "t054",
    ): GraphNode = GraphNode(id, "kinetix.color-suite", params = params.toPersistentMap())

    // ---- 1. OperatorInspectorControl (7) -----------------------------------

    @Test
    fun `slider with NaN and infinite bounds renders`() {
        setControl(
            node(),
            InspectorControlSpec.SliderControl(
                "gain",
                "Gain",
                Float.NaN,
                Float.POSITIVE_INFINITY,
                Float.NaN,
                null,
                0.01f,
            ),
        )
        rule.onNodeWithTag("inspector_slider_gain").assertExists()
        rule.onNode(hasText("Gain")).assertExists()
    }

    @Test
    fun `int slider with NaN param and inverted bounds commits a finite clamped integer`() {
        var committed: Map<String, ParamChannel>? = null
        setControl(
            node(mapOf("amount" to ParamChannel.constant(Float.NaN))),
            InspectorControlSpec.IntSliderControl("amount", "Amount", min = 10, max = 0, default = 5),
            onCommit = { committed = it },
        )
        val slider = rule.onNodeWithTag("inspector_slider_amount")
        slider.assertExists()
        slider.performTouchInput { down(center) }
        slider.performTouchInput { moveTo(Offset(width - 1f, center.y)) }
        rule.waitForIdle()
        slider.performTouchInput { up() }
        rule.waitForIdle()
        val value = committed?.get("amount")?.value
        assertTrue(value != null && value.isFinite(), "no finite commit: $value")
        assertEquals(value, value!!.toInt().toFloat(), "must be an integer")
        assertTrue(value in 0f..10f, "must be clamped to [0, 10] but was $value")
    }

    @Test
    fun `discrete choice with four labels exposes tags and descriptions`() {
        var committed: Map<String, ParamChannel>? = null
        setControl(
            node(mapOf("mode" to ParamChannel.constant(0f))),
            InspectorControlSpec.DiscreteChoiceControl("mode", "Mode", listOf("A", "B", "C", "D"), 0, 3, 0),
            onCommit = { committed = it },
        )
        rule.onNodeWithTag("operator_discrete_mode").assertExists()
        listOf(0, 1, 2, 3).forEach { idx -> rule.onNodeWithTag("operator_discrete_mode_$idx").assertExists() }
        rule.onNode(hasContentDescription("Mode: C") and hasClickAction()).performClick()
        assertEquals(2f, committed?.get("mode")?.value)
    }

    @Test
    fun `toggle exposes tag state description and toggles a NaN param safely`() {
        val current =
            mutableStateOf(
                node(mapOf("enabled" to ParamChannel.constant(Float.NaN))),
            )
        rule.setContent {
            KinetixTheme {
                ControlContent(
                    current.value,
                    InspectorControlSpec.ToggleControl("enabled", "Enabled", default = false),
                    onCommit = { map ->
                        map["enabled"]?.let { channel ->
                            current.value =
                                current.value.copy(
                                    params = mapOf("enabled" to ParamChannel.constant(channel.value)).toPersistentMap(),
                                )
                        }
                    },
                )
            }
        }
        val toggle = rule.onNodeWithTag("operator_toggle_enabled")
        toggle.assertExists()
        assertEquals("Off", toggle.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        toggle.performClick()
        assertEquals(
            "On",
            rule
                .onNodeWithTag(
                    "operator_toggle_enabled",
                ).fetchSemanticsNode()
                .config[SemanticsProperties.StateDescription],
        )
    }

    @Test
    fun `color swatch exposes tag label and one merged hex readout`() {
        setControl(
            node(mapOf("color" to ParamChannel.constant(Float.NaN))),
            InspectorControlSpec.ColorSwatchControl(
                "color",
                "Color",
                Float.NaN,
                Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY,
                Float.NaN,
            ),
        )
        rule.onNodeWithTag("operator_color_color").assertExists()
        rule.onNode(hasContentDescription("Color") and hasText("#000000")).assertExists()
        val hexNodes = rule.onAllNodes(hasText("#", substring = true)).fetchSemanticsNodes()
        assertEquals(1, hexNodes.size, "hex readout must be announced once")
    }

    @Test
    fun `vec2 and vec3 with NaN defaults render`() {
        rule.setContent {
            KinetixTheme {
                Column {
                    ControlContent(
                        node(id = "v2"),
                        InspectorControlSpec.Vec2Control("p2", "Position 2D", Float.NaN, Float.NaN, null),
                    )
                    ControlContent(
                        node(id = "v3"),
                        InspectorControlSpec.Vec3Control("p3", "Position 3D", Float.NaN, Float.NaN, Float.NaN, null),
                    )
                }
            }
        }
        rule.onNodeWithText("Position 2D").assertExists()
        rule.onNodeWithText("Position 3D").assertExists()
    }

    @Test
    fun `spline action exposes tag and fires both callbacks`() {
        var selects = 0
        var splines = 0
        setControl(
            node(),
            InspectorControlSpec.SplineActionControl("spline", "Spline", maxVertices = 4, closed = false),
            onSelectNode = { selects++ },
            onSplineAction = { splines++ },
        )
        rule.onNodeWithTag("operator_spline_spline").performClick()
        assertEquals(1, selects)
        assertEquals(1, splines)
    }

    // ---- 2. Stage3dParticlesGlslSection (6) --------------------------------

    private fun newHolder(): StudioStateHolder = StudioStateHolder(demoProjectState())

    private fun setStage3d(
        holder: StudioStateHolder = newHolder(),
        large: Boolean = false,
        fontScale: Float = 1f,
    ) {
        rule.setContent {
            KinetixTheme(largeTouchTargets = large) {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = fontScale),
                ) {
                    Column(Modifier.fillMaxSize()) {
                        Stage3dParticlesGlslSection(
                            holder = holder,
                            effectiveNodeGraph = NodeGraph.passthrough(),
                            layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                            isTier3 = true,
                            activeClipProvider = { null },
                            minTouchTarget = 44.dp,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `default touch targets keep the 3d subtab at 44dp`() {
        setStage3d()
        val tab = rule.onNodeWithTag("stage3d_subtab_3d")
        tab.assertHeightIsAtLeast(44.dp)
        assertTrue(runCatching { tab.assertHeightIsAtLeast(48.dp) }.isFailure, "default must stay below 48dp")
    }

    @Test
    fun `opt-in large targets expand all three subtabs to 48dp`() {
        setStage3d(large = true)
        listOf("stage3d_subtab_3d", "stage3d_subtab_particles", "stage3d_subtab_glsl").forEach { tag ->
            rule.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    fun `glsl tab exposes the recipe heading buttons and tags`() {
        setStage3d()
        rule.onNodeWithTag("stage3d_subtab_glsl").performClick()
        rule.onNode(hasText("GLSL RECIPES") and isHeading()).assertExists()
        rule.onNodeWithTag("glsl_recipe_apply_button").assertExists()
        rule.onNodeWithTag("glsl_recipe_open_editor_button").assertExists()
        rule.onNodeWithTag("glsl_recipe_item_crt_scanlines").assertExists()
    }

    @Test
    fun `clicking a recipe row updates the glsl draft`() {
        val holder = newHolder()
        setStage3d(holder)
        rule.onNodeWithTag("stage3d_subtab_glsl").performClick()
        rule.onNodeWithTag("glsl_recipe_item_crt_scanlines").performScrollTo().performClick()
        val expected = BuiltinGlslRecipes.ALL.first { it.id == "crt_scanlines" }.source
        assertEquals(expected, holder.nodeGraph.glslDraftState.value)
    }

    @Test
    fun `clicking open editor shows the glsl editor`() {
        val holder = newHolder()
        setStage3d(holder)
        rule.onNodeWithTag("stage3d_subtab_glsl").performClick()
        rule.onNodeWithTag("glsl_recipe_open_editor_button").performScrollTo().performClick()
        assertTrue(holder.nodeGraph.showGlslEditorState.value)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w640dp-h320dp-320dpi")
    fun `two x font in compact landscape renders the recipe list`() {
        setStage3d(fontScale = 2f)
        rule.onNodeWithTag("stage3d_subtab_glsl").performClick()
        rule.onNodeWithTag("glsl_recipe_item_crt_scanlines").assertExists()
        rule.onNodeWithTag("glsl_recipe_apply_button").assertExists()
        rule.onNodeWithTag("glsl_recipe_open_editor_button").assertExists()
    }

    // ---- 3. TextInspectorPanel (7) -----------------------------------------

    private fun setTextPanel(
        holder: StudioStateHolder,
        clipId: String,
    ) {
        rule.setContent {
            KinetixTheme {
                Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Column {
                        val clip =
                            holder.timeline.demoState
                                .activeComposition()
                                .clips
                                .getValue(clipId)
                        TextInspectorPanel(holder, clipId, (clip.payload as TextClipPayload).textSource)
                    }
                }
            }
        }
    }

    private fun textHolder(): Pair<StudioStateHolder, String> {
        val (project, clipId) = TextClipHelper.createTextClip(demoProjectState(), 0L, "Title")
        return StudioStateHolder(initialProject = project) to clipId
    }

    @Test
    fun `range sanitizers always satisfy the TextSource invariant`() {
        val cases =
            listOf(
                Float.NaN to 0.5f,
                Float.POSITIVE_INFINITY to 0.5f,
                Float.NEGATIVE_INFINITY to -0.5f,
                0.7f to -0.5f,
                0.2f to 1.5f,
                1f to 1f,
                -3f to Float.NaN,
            )
        for ((value, bound) in cases) {
            val start = sanitizeTextRangeStart(value, bound)
            val end = sanitizeTextRangeEnd(value, bound)
            assertTrue(start in 0f..1f, "start $start")
            assertTrue(end in 0f..1f, "end $end")
            TextSource(text = "x", rangeStart = start, rangeEnd = end)
            val pairedEnd = sanitizeTextRangeEnd(start, sanitizeTextRangeStart(value, bound))
            TextSource(text = "x", rangeStart = start, rangeEnd = pairedEnd)
        }
    }

    @Test
    fun `preview text override ignores non-finite values`() {
        val (holder, clipId) = textHolder()
        val before = holder.nodeGraph.transientMutationManager.snapshot()
        previewTextOverride(holder, clipId, "fontSizeSp", Float.NaN)
        previewTextOverride(holder, clipId, "fontSizeSp", Float.POSITIVE_INFINITY)
        previewTextOverride(holder, clipId, "fontSizeSp", Float.NEGATIVE_INFINITY)
        assertEquals(
            before.asMap(),
            holder.nodeGraph.transientMutationManager
                .snapshot()
                .asMap(),
        )
    }

    @Test
    fun `preview text override writes finite values`() {
        val (holder, clipId) = textHolder()
        previewTextOverride(holder, clipId, "fontSizeSp", 72f)
        assertTrue(
            holder.nodeGraph.transientMutationManager
                .snapshot()
                .asMap()
                .isNotEmpty(),
        )
    }

    @Test
    fun `infinite stagger mode renders without crashing`() {
        val (project, clipId) = TextClipHelper.createTextClip(demoProjectState(), 0L, "Title")
        val holder = StudioStateHolder(initialProject = project)
        val clip =
            holder.timeline.demoState
                .activeComposition()
                .clips
                .getValue(clipId)
        val textNode =
            clip.nodeGraph.nodes.values
                .firstOrNull { it.schemaId == "kinetix.text2d" }
        if (textNode != null) {
            val params = textNode.params.toMutableMap()
            params["staggerMode"] = ParamChannel.constant(Float.POSITIVE_INFINITY)
            val nodes = clip.nodeGraph.nodes.toMutableMap()
            nodes[textNode.nodeId] = textNode.copy(params = params.toPersistentMap())
            holder.timeline.updateClipNodeGraph(clipId, clip.nodeGraph.copy(nodes = nodes.toPersistentMap()), "stagger")
        }
        setTextPanel(holder, clipId)
        rule.onNodeWithTag("text_inspector_panel").assertExists()
    }

    @Test
    fun `precision pill fires the modal active callback`() {
        var active = false
        rule.setContent {
            KinetixTheme {
                TextSlider(
                    tagKey = "precision_demo",
                    label = "Demo",
                    value = 0.5f,
                    min = 0f,
                    max = 1f,
                    valueText = "0.50",
                    onCommit = {},
                    showPrecisionInput = true,
                    onTextInputOrModalActiveChange = { active = it },
                )
            }
        }
        rule.onNode(hasContentDescription("Demo", substring = true) and hasClickAction()).performClick()
        assertTrue(active)
    }

    @Test
    fun `text title exposes heading semantics`() {
        val (holder, clipId) = textHolder()
        setTextPanel(holder, clipId)
        rule.onNode(hasText("Text") and isHeading()).assertExists()
    }

    @Test
    fun `panel preserves the Task046 tags and range slider tags`() {
        val (holder, clipId) = textHolder()
        setTextPanel(holder, clipId)
        listOf(
            "text_inspector_panel",
            "text_inspector_title_input",
            "text_font_chip_sans",
            "text_chip_bold",
            "text_chip_italic",
            "text_alignment_bar",
            "text_color_row_fill",
            "text_chip_background",
        ).forEach { tag -> rule.onNodeWithTag(tag).assertExists() }
        rule.onNodeWithTag("text_chip_background").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("text_color_row_background").assertExists()
        rule.onNodeWithTag("inspector_slider_text_range_start").performScrollTo().assertExists()
        rule.onNodeWithTag("inspector_slider_text_range_end").performScrollTo().assertExists()
    }
}
