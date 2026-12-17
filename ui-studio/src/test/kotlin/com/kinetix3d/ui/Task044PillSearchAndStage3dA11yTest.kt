package com.kinetix3d.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.KinetixPluginRegistry
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.OperatorSearchIndex
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.render.glsl.BuiltinGlslRecipes
import com.kinetix3d.ui.inspector.Stage3dParticlesGlslSection
import com.kinetix3d.ui.inspector.keyStage3dCamera
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TASK-044 WS-2: precision pill, operator search, Stage3D GLSL targets + camera NaN guards. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task044PillSearchAndStage3dA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun hasOnClickLabel(label: String): SemanticsMatcher =
        SemanticsMatcher("OnClick label == $label") { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.config[SemanticsActions.OnClick].label == label
        }

    @Test
    fun `precision pill exposes edit label and labelled keypad`() {
        composeRule.setContent {
            KinetixTheme { PrecisionValuePill(label = "Opacity", valueText = "50") }
        }
        composeRule.onNodeWithText("Opacity").assert(hasOnClickLabel("Edit Opacity")).performClick()
        composeRule.onNodeWithText("OK").assertExists()
        composeRule.onNode(hasOnClickLabel("Clear value")).assertExists()
        composeRule.onNode(hasOnClickLabel("Toggle sign")).assertExists()
        composeRule.onNode(hasOnClickLabel("Enter 7")).assertExists()
    }

    @Test
    fun `operator result row exposes insert label`() {
        composeRule.setContent {
            KinetixTheme {
                OperatorDeepSearchSheet(
                    searchIndex = OperatorSearchIndex(KinetixPluginRegistry.default),
                    onInsertOperator = { _, _ -> },
                    onDismiss = {},
                    onTextInputOrModalActiveChange = {},
                    modifier = Modifier.fillMaxSize(),
                    visible = true,
                    sheetHosted = false,
                )
            }
        }
        composeRule.onNodeWithContentDescription("Operator search field").performTextInput("blur")
        composeRule.onNode(hasOnClickLabel("Insert Blur")).assertExists()
    }

    @Test
    fun `stage3d subtabs forward 48dp targets and switch labels`() {
        val holder = StudioStateHolder(demoProjectState())
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize()) {
                    Stage3dParticlesGlslSection(
                        holder = holder,
                        effectiveNodeGraph = NodeGraph.passthrough(),
                        layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                        isTier3 = true,
                        activeClipProvider = { null },
                        minTouchTarget = 48.dp,
                    )
                }
            }
        }
        composeRule
            .onNodeWithContentDescription("3D Stage")
            .assertHeightIsAtLeast(48.dp)
            .assert(hasOnClickLabel("Switch to 3D Stage"))
        composeRule
            .onNodeWithContentDescription("Particles")
            .assertHeightIsAtLeast(48.dp)
            .assert(hasOnClickLabel("Switch to Particles"))
        composeRule
            .onNodeWithContentDescription("GLSL")
            .assertHeightIsAtLeast(48.dp)
            .assert(hasOnClickLabel("Switch to GLSL"))
    }

    @Test
    fun `glsl recipe rows and apply actions meet 48dp with labels`() {
        val holder = StudioStateHolder(demoProjectState())
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize()) {
                    Stage3dParticlesGlslSection(
                        holder = holder,
                        effectiveNodeGraph = NodeGraph.passthrough(),
                        layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                        isTier3 = true,
                        activeClipProvider = { null },
                        minTouchTarget = 48.dp,
                    )
                }
            }
        }
        composeRule.onNodeWithContentDescription("GLSL").performClick()
        val first = BuiltinGlslRecipes.ALL.first()
        composeRule
            .onNodeWithContentDescription("GLSL recipe ${first.name}")
            .assertHeightIsAtLeast(48.dp)
            .assert(hasOnClickLabel("Select GLSL recipe ${first.name}"))
        composeRule
            .onNodeWithText("Apply to Graph")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .assert(hasOnClickLabel("Apply GLSL recipe"))
        composeRule
            .onNodeWithText("Open Live GLSL Editor")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .assert(hasOnClickLabel("Open live GLSL editor"))
    }

    @Test
    fun `camera keyframes never persist non-finite values`() {
        val holder = StudioStateHolder(demoProjectState())
        val clipId = "Title"
        val graph =
            holder.timeline.demoState
                .activeComposition()
                .clips
                .getValue(clipId)
                .nodeGraph
        val keyed =
            Stage3DAndParticlesGraphBinding.addStage3DCameraKeyframe(
                graph = graph,
                ptsUs = 0L,
                orbitYawDeg = Float.NaN,
                orbitPitchDeg = Float.POSITIVE_INFINITY,
                dolly = Float.NaN,
                fovDeg = Float.NEGATIVE_INFINITY,
            )
        val stage = keyed.nodes.values.first { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID }
        listOf("orbitYaw", "orbitPitch", "dolly", "fov").forEach { key ->
            val value =
                stage.params
                    .getValue(key)
                    .curve!!
                    .keyframes
                    .last()
                    .value
            assertTrue(value.isFinite(), "$key persisted $value")
        }

        holder.nodeGraph.transientMutationManager.set(OverrideKey("stage3d-preview", "dolly"), 2.5f)
        keyStage3dCamera(holder, graph, clipId)
        val committed =
            holder.timeline.demoState
                .activeComposition()
                .clips
                .getValue(clipId)
                .nodeGraph
        val dolly =
            committed.nodes.values
                .first { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID }
                .params
                .getValue("dolly")
                .curve!!
                .keyframes
                .last()
                .value
        assertEquals(2.5f, dolly)
    }
}
