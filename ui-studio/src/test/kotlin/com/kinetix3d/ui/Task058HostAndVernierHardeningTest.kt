package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.PolygonShape
import com.kinetix3d.model.PolygonVertex
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.model.Vec3
import com.kinetix3d.platform.api.HapticsAndInputApiManager
import com.kinetix3d.render.glsl.GlslParam
import com.kinetix3d.render.glsl.GlslParamType
import com.kinetix3d.ui.inspector.GlslEditorHost
import com.kinetix3d.ui.inspector.glslParamChannels
import com.kinetix3d.ui.inspector.glslParamOverrides
import com.kinetix3d.ui.inspector.glslValidationUiFor
import com.kinetix3d.ui.inspector.sanitizeGlslParam
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.collections.immutable.persistentMapOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * TASK-058 WS-2: finite-guard, haptic-IPC-cap, duration-clamp, opt-in touch-target,
 * readout-ellipsis, keyboard-stepping and bounded-value-range hardening for
 * GlslEditorHost, OmniTrackpadDeckHost and VernierDrumRoller.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
@OptIn(ExperimentalTestApi::class)
class Task058HostAndVernierHardeningTest {
    @get:Rule
    val composeRule = createComposeRule()

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun SemanticsNodeInteraction.stateDescription(): String =
        fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    private fun textLayoutOf(node: SemanticsNodeInteraction): TextLayoutResult? {
        val action =
            node
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.GetTextLayoutResult)
                ?.action
                ?: return null
        val results = mutableListOf<TextLayoutResult>()
        action(results)
        return results.firstOrNull()
    }

    private fun readoutLayout(): TextLayoutResult? =
        textLayoutOf(composeRule.onNodeWithTag("vernier_drum_readout", useUnmergedTree = true))

    private fun assertReadoutSingleLine() {
        composeRule.waitForIdle()
        val layout = readoutLayout() ?: error("readout must expose GetTextLayoutResult")
        assertTrue(layout.lineCount <= 1, "lineCount=${layout.lineCount}")
    }

    private fun readoutText(): String =
        composeRule
            .onNodeWithTag("vernier_drum_readout", useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsProperties.Text]
            .joinToString("") { it.text }

    private fun mountDrum(
        value: Float,
        onValueChange: (Float) -> Unit = {},
        modifier: Modifier = Modifier.size(240.dp, 120.dp),
        label: String = "",
        step: Float = 1f,
        orientation: VernierDrumOrientation = VernierDrumOrientation.VERTICAL,
        minTouchTarget: Dp = VERNIER_DRUM_MIN_TOUCH_TARGET,
        valueRange: ClosedFloatingPointRange<Float>? = null,
        valueProvider: (() -> Float)? = null,
        haptics: HapticsAndInputApiManager = NoopHapticsAndInputApiManager,
        fontScale: Float? = null,
        densityOverride: Float? = null,
        largeTouchTargets: Boolean = false,
        onCommit: (Float) -> Unit = {},
    ) {
        composeRule.setContent {
            val density = LocalDensity.current
            val overrideDensity = densityOverride
            val requestedFontScale = fontScale
            val provided =
                when {
                    overrideDensity != null -> Density(overrideDensity, requestedFontScale ?: density.fontScale)
                    requestedFontScale != null -> Density(density.density, requestedFontScale)
                    else -> density
                }
            CompositionLocalProvider(LocalDensity provides provided) {
                KinetixTheme(largeTouchTargets = largeTouchTargets) {
                    VernierDrumRoller(
                        value = value,
                        onValueChange = onValueChange,
                        modifier = modifier,
                        label = label,
                        step = step,
                        orientation = orientation,
                        minTouchTarget = minTouchTarget,
                        hapticsAndInput = haptics,
                        onCommit = onCommit,
                        valueProvider = valueProvider,
                        valueRange = valueRange,
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // GlslEditorHost
    // ------------------------------------------------------------------

    @Test
    fun `glslParamChannels returns emptyMap for an empty FloatArray`() {
        assertEquals(emptyMap<String, ParamChannel>(), glslParamChannels("gain", FloatArray(0)))
    }

    @Test
    fun `glslParamChannels replaces non finite components with 0f across 1 to 4 components`() {
        val nonFinite = listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        nonFinite.forEach { bad ->
            val one = glslParamChannels("p", floatArrayOf(bad))
            assertEquals(0f, one.getValue("p").value)

            val two = glslParamChannels("p", floatArrayOf(2f, bad))
            assertEquals(2f, two.getValue("p").value)
            assertEquals(0f, two.getValue("p").valueY)

            val three = glslParamChannels("p", floatArrayOf(bad, 3f, 4f))
            assertEquals(0f, three.getValue("p").value)
            assertEquals(3f, three.getValue("p").valueY)
            assertEquals(4f, three.getValue("p.z").value)

            val four = glslParamChannels("p", floatArrayOf(1f, 2f, 3f, bad))
            assertEquals(3, four.size)
            assertEquals(1f, four.getValue("p").value)
            assertEquals(2f, four.getValue("p").valueY)
            assertEquals(3f, four.getValue("p.z").value)
            assertEquals(0f, four.getValue("p.w").value)
        }
    }

    @Test
    fun `glslParamOverrides returns emptyMap for an empty FloatArray`() {
        assertEquals(emptyMap<OverrideKey, Float>(), glslParamOverrides("node", "p", FloatArray(0)))
    }

    @Test
    fun `glslParamOverrides sanitizes non finite components while preserving finite ones`() {
        val out =
            glslParamOverrides(
                "node",
                "p",
                floatArrayOf(1f, Float.NaN, Float.NEGATIVE_INFINITY, 4f),
            )
        assertEquals(4, out.size)
        assertEquals(1f, out.getValue(OverrideKey("node", "p")))
        assertEquals(0f, out.getValue(OverrideKey("node", "p.y")))
        assertEquals(0f, out.getValue(OverrideKey("node", "p.z")))
        assertEquals(4f, out.getValue(OverrideKey("node", "p.w")))
    }

    @Test
    fun `sanitizeGlslParam clamps non finite bounds and normalizes default components`() {
        val out =
            sanitizeGlslParam(
                GlslParam(
                    name = "gain",
                    type = GlslParamType.FLOAT,
                    glslType = "float",
                    defaultValue = listOf(Float.NaN, Float.POSITIVE_INFINITY, -0.0f, 5f),
                    min = Float.NEGATIVE_INFINITY,
                    max = Float.NaN,
                ),
            )
        assertEquals("gain", out.name)
        assertEquals("float", out.glslType)
        assertEquals(0f, out.min)
        assertEquals(1f, out.max)
        assertEquals(listOf(0f, 0f, 0f, 1f), out.defaultValue)
        assertEquals(0f.toRawBits(), out.defaultValue[2].toRawBits())

        val inverted =
            sanitizeGlslParam(
                GlslParam(
                    name = "k",
                    type = GlslParamType.FLOAT,
                    glslType = "float",
                    defaultValue = listOf(7f),
                    min = 5f,
                    max = 2f,
                ),
            )
        assertEquals(2f, inverted.min)
        assertEquals(5f, inverted.max)
        assertEquals(listOf(5f), inverted.defaultValue)
    }

    @Test
    fun `validation sanitizes inverted bounds and out of range defaults on valid and invalid sources`() {
        val valid =
            glslValidationUiFor(
                "// @param float gain 5.0 2.0 0.0\nvoid main() { fragColor = vec4(gain); }",
            )
        assertNull(valid.error)
        val validParam = valid.params.single { it.name == "gain" }
        assertEquals(0f, validParam.min)
        assertEquals(2f, validParam.max)
        assertEquals(listOf(2f), validParam.defaultValue)

        val invalid =
            glslValidationUiFor(
                "// @param float gain 5.0 2.0 0.0\nvoid main() { while (true) {} }",
            )
        assertNotNull(invalid.error)
        val invalidParam = invalid.params.single { it.name == "gain" }
        assertEquals(0f, invalidParam.min)
        assertEquals(2f, invalidParam.max)
        assertEquals(listOf(2f), invalidParam.defaultValue)
    }

    @Test
    fun `glsl editor host composes under compact and large touch targets`() {
        val holder = StudioStateHolder(initialProject = demoProjectState())
        var largeTargets by mutableStateOf(false)
        composeRule.setContent {
            KinetixTheme(largeTouchTargets = largeTargets) {
                GlslEditorHost(
                    holder = holder,
                    effectiveNodeGraph = NodeGraph.passthrough(),
                    layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                    activeClipProvider = { null },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle { largeTargets = true }
        composeRule.waitForIdle()
        composeRule.runOnIdle { largeTargets = false }
        composeRule.waitForIdle()
    }

    // ------------------------------------------------------------------
    // OmniTrackpadDeckHost
    // ------------------------------------------------------------------

    /** Bypasses TransientOverrideMap.of's finite filter to exercise the host's own guards. */
    private fun overrideMapRaw(vararg entries: Pair<OverrideKey, Float>): TransientOverrideMap {
        val ctor = TransientOverrideMap::class.java.declaredConstructors.first { it.parameterCount == 1 }
        ctor.isAccessible = true
        return ctor.newInstance(entries.toMap()) as TransientOverrideMap
    }

    private fun projectWithStageGraph(): Pair<StudioStateHolder, String> {
        val base = demoProjectState()
        val comp = base.activeComposition()
        val clipId = "Winter Olympics"
        val stage = GraphNode(nodeId = "stage-a", schemaId = Stage3DAndSimSchemas.STAGE3D_ID)
        val graph = NodeGraph(nodes = persistentMapOf(stage.nodeId to stage))
        val clip = comp.clips.getValue(clipId).copy(nodeGraph = graph)
        val project =
            base.copy(
                compositions =
                    base.compositions.putting(
                        comp.compositionId,
                        comp.copy(clips = comp.clips.putting(clipId, clip)),
                    ),
            )
        return StudioStateHolder(project) to clipId
    }

    private fun stageParams(
        holder: StudioStateHolder,
        clipId: String,
    ): Map<String, ParamChannel> =
        holder.timeline.demoState
            .activeComposition()
            .clips
            .getValue(clipId)
            .nodeGraph
            .nodes
            .getValue("stage-a")
            .params

    @Test
    fun `handleOmniTrackpadCommit skips non finite camera overrides`() {
        val (holder, clipId) = projectWithStageGraph()
        holder.selectedClipIdState.value = clipId
        val committed =
            overrideMapRaw(
                OverrideKey("stage-a", "fov") to Float.NaN,
                OverrideKey("stage-a", "orbitYaw") to Float.POSITIVE_INFINITY,
                OverrideKey("stage-a", "orbitPitch") to Float.NEGATIVE_INFINITY,
            )
        handleOmniTrackpadCommit(holder, committed, NodeGraph()) { null }
        assertTrue(stageParams(holder, clipId).isEmpty())
        assertTrue(holder.timeline.undoStack.isEmpty(), "non-finite-only commit must not create Undo entries")
    }

    @Test
    fun `handleOmniTrackpadCommit clamps finite fov into the supported range`() {
        val (holder, clipId) = projectWithStageGraph()
        holder.selectedClipIdState.value = clipId
        handleOmniTrackpadCommit(
            holder,
            TransientOverrideMap.of(mapOf(OverrideKey("stage-a", "fov") to 500f)),
            NodeGraph(),
        ) { null }
        assertEquals(120f, stageParams(holder, clipId).getValue("fov").value)

        handleOmniTrackpadCommit(
            holder,
            TransientOverrideMap.of(
                mapOf(OverrideKey("stage-a", "fov") to -50f, OverrideKey("stage-a", "orbitYaw") to 12f),
            ),
            NodeGraph(),
        ) { null }
        assertEquals(15f, stageParams(holder, clipId).getValue("fov").value)
        assertEquals(12f, stageParams(holder, clipId).getValue("orbitYaw").value)
    }

    @Test
    fun `handleOmniTrackpadCommit strips non finite transform overrides before committing`() {
        val base = demoProjectState()
        val comp = base.activeComposition()
        val clipId = "Title"
        val clip =
            comp.clips.getValue(clipId).copy(
                transform = TransformBlock(position = Vec3(0.5f, 0f, 0f)),
            )
        val project =
            base.copy(
                compositions =
                    base.compositions.putting(
                        comp.compositionId,
                        comp.copy(clips = comp.clips.putting(clipId, clip)),
                    ),
            )
        val holder = StudioStateHolder(project)
        holder.selectedClipIdState.value = clipId
        handleOmniTrackpadCommit(
            holder,
            overrideMapRaw(OverrideKey(clipId, "transform.pos.x") to Float.NaN),
            NodeGraph(),
        ) { null }
        // The non-finite override is dropped, so the unchanged graph/transform creates no commit.
        assertEquals(
            0.5f,
            holder.timeline.demoState
                .activeComposition()
                .clips
                .getValue(clipId)
                .transform.position.x,
        )
        assertTrue(holder.timeline.undoStack.isEmpty(), "non-finite-only commit must not create Undo entries")
    }

    @Test
    fun `clampClipPlayheadUs clamps to non negative duration and host mounts without an active clip`() {
        assertEquals(0L, clampClipPlayheadUs(100L, 0L))
        assertEquals(0L, clampClipPlayheadUs(100L, -500L))
        assertEquals(0L, clampClipPlayheadUs(-100L, 1_000L))
        assertEquals(500L, clampClipPlayheadUs(500L, 1_000L))
        assertEquals(1_000L, clampClipPlayheadUs(2_000L, 1_000L))

        val holder = StudioStateHolder(initialProject = demoProjectState())
        composeRule.setContent {
            KinetixTheme {
                OmniTrackpadDeckHost(
                    modifier = Modifier.fillMaxSize(),
                    holder = holder,
                    effectiveNodeGraph = NodeGraph(),
                    activeClipProvider = { null },
                )
            }
        }
        composeRule.onNodeWithTag("vernier_drum").assertExists()
    }

    @Test
    fun `nudgePenVertexShape guards non finite delta vertex and feather`() {
        val polygon =
            PolygonShape(
                polygonId = "p1",
                vertices = listOf(PolygonVertex(0.5f, 0.5f)),
                feather = 0.05f,
            )
        val unchanged =
            assertNotNull(nudgePenVertexShape(polygon, 0, Float.NaN, Float.POSITIVE_INFINITY, Float.NaN))
        assertEquals(0.5f, unchanged.vertices.single().x)
        assertEquals(0.5f, unchanged.vertices.single().y)
        assertEquals(0.05f, unchanged.feather)

        val nanVertex =
            PolygonShape(
                polygonId = "p2",
                vertices = listOf(PolygonVertex(Float.NaN, Float.NEGATIVE_INFINITY)),
                feather = Float.NaN,
            )
        val guarded = assertNotNull(nudgePenVertexShape(nanVertex, 0, 0.25f, -0.25f, 0.2f))
        assertEquals(0.25f, guarded.vertices.single().x)
        assertEquals(0f, guarded.vertices.single().y)
        assertEquals(0.12f, guarded.feather)

        assertNull(nudgePenVertexShape(polygon, 5, 1f, 1f, 0f))
    }

    @Test
    fun `host clamps fill scale for extreme aspect ratios and rotated media`() {
        val base = demoProjectState()
        val comp = base.activeComposition()
        val extreme =
            MediaAssetDescriptor(
                assetId = "extreme",
                uri = "content://extreme.mp4",
                mimeType = "video/mp4",
                sizeBytes = 1L,
                kind = AssetKind.VIDEO,
                width = 16,
                height = 1000,
            )
        val rotated = extreme.copy(assetId = "rotated", width = 4000, height = 2000, rotationDegrees = 90)
        val clips =
            comp.clips
                .putting(
                    "extreme-clip",
                    comp.clips.getValue("Winter Olympics").copy(clipId = "extreme-clip", assetId = "extreme"),
                ).putting(
                    "rotated-clip",
                    comp.clips.getValue("Interview").copy(clipId = "rotated-clip", assetId = "rotated"),
                )
        val project =
            base.copy(
                mediaPool = persistentMapOf("extreme" to extreme, "rotated" to rotated),
                compositions = base.compositions.putting(comp.compositionId, comp.copy(clips = clips)),
            )
        val holder = StudioStateHolder(project)
        holder.selectedClipIdState.value = "extreme-clip"
        composeRule.setContent {
            KinetixTheme {
                OmniTrackpadDeckHost(
                    modifier = Modifier.fillMaxSize(),
                    holder = holder,
                    effectiveNodeGraph = NodeGraph(),
                    activeClipProvider = { null },
                )
            }
        }
        composeRule.onNodeWithText("Fill").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(
            4f,
            holder.timeline.demoState
                .activeComposition()
                .clips
                .getValue("extreme-clip")
                .transform.scale.x,
            1e-3f,
        )

        composeRule.runOnIdle { holder.selectedClipIdState.value = "rotated-clip" }
        composeRule.onNodeWithText("Fill").performScrollTo().performClick()
        composeRule.waitForIdle()
        val rotatedScale =
            holder.timeline.demoState
                .activeComposition()
                .clips
                .getValue("rotated-clip")
                .transform.scale.x
        assertEquals(3.5556f, rotatedScale, 1e-2f)
        assertTrue(rotatedScale in 1f..4f)
    }

    @Test
    fun `host preserves the pen prompt behavior for clips with and without a polygon`() {
        val base = demoProjectState()
        val comp = base.activeComposition()
        val polygonGraph = polygonGraphFor(targetPolygonId = "poly-a")
        val project =
            base.copy(
                compositions =
                    base.compositions.putting(
                        comp.compositionId,
                        comp.copy(
                            clips =
                                comp.clips
                                    .putting(
                                        "Winter Olympics",
                                        comp.clips.getValue("Winter Olympics").copy(nodeGraph = polygonGraph),
                                    ).putting(
                                        "Title",
                                        comp.clips.getValue("Title").copy(nodeGraph = NodeGraph.passthrough()),
                                    ),
                            polygons = persistentMapOf("poly-a" to trianglePolygon()),
                        ),
                    ),
            )
        val holder = StudioStateHolder(project)
        composeRule.setContent {
            KinetixTheme {
                OmniTrackpadDeckHost(
                    modifier = Modifier.fillMaxSize(),
                    holder = holder,
                    effectiveNodeGraph = NodeGraph(),
                    activeClipProvider = { null },
                )
            }
        }
        composeRule.runOnIdle { holder.selectedClipIdState.value = "Title" }
        composeRule.onNodeWithText("PEN").performClick()
        composeRule.onNodeWithText("Open Mask to nudge pen vertices").assertExists()

        composeRule.runOnIdle { holder.selectedClipIdState.value = "Winter Olympics" }
        composeRule.onNodeWithText("Open Mask to nudge pen vertices").assertDoesNotExist()
    }

    // ------------------------------------------------------------------
    // VernierDrumRoller: pure guards
    // ------------------------------------------------------------------

    private class CountingHaptics : HapticsAndInputApiManager {
        var ticks = 0

        override fun tickVernierDetent(intensity: Float) {
            ticks++
        }

        override fun clickKeyframeSnap() {}
    }

    @Test
    fun `onMoveDelta ignores non finite deltas without poisoning state`() {
        val state = VernierDragState()
        assertEquals(0, state.onMoveDelta(Float.NaN))
        assertEquals(0, state.onMoveDelta(Float.POSITIVE_INFINITY))
        assertEquals(0, state.onMoveDelta(Float.NEGATIVE_INFINITY))
        assertEquals(0f, state.scrollDp)
        assertEquals(0f, state.travelDp)
        assertEquals(0f, state.remainderDp)

        assertEquals(2, state.onMoveDelta(10f))
        assertEquals(10f, state.scrollDp)
        assertEquals(10f, state.travelDp)
        assertEquals(2f, state.remainderDp)

        state.scrollDp = Float.MAX_VALUE
        state.travelDp = Float.MAX_VALUE
        state.onMoveDelta(Float.MAX_VALUE)
        assertEquals(Float.MAX_VALUE, state.scrollDp)
        assertEquals(Float.MAX_VALUE, state.travelDp)

        val overflow = VernierDragState()
        overflow.remainderDp = Float.MAX_VALUE
        assertEquals(0, overflow.onMoveDelta(Float.MAX_VALUE))
        assertEquals(0f, overflow.remainderDp)
    }

    @Test
    fun `tickScrollOffset returns 0 for non finite or non positive inputs`() {
        val nonFinite = listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        nonFinite.forEach { v -> assertEquals(0f, tickScrollOffset(v, 2.625f, 10.5f), "scrollDp=$v") }
        val bad = listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f, -1f)
        bad.forEach { v ->
            assertEquals(0f, tickScrollOffset(10f, v, 10.5f), "density=$v")
            assertEquals(0f, tickScrollOffset(10f, 2.625f, v), "spacing=$v")
        }
    }

    @Test
    fun `single huge move caps haptic ipc calls at MAX_DETENTS_PER_EVENT`() {
        val haptics = CountingHaptics()
        mountDrum(value = 0f, haptics = haptics)
        composeRule.onNodeWithTag("vernier_drum").performTouchInput {
            down(center)
            moveBy(Offset(0f, 400f))
            up()
        }
        composeRule.waitForIdle()
        assertTrue(haptics.ticks in 1..MAX_DETENTS_PER_EVENT, "ticks=${haptics.ticks}")
    }

    @Test
    fun `renders safely under tiny positive density`() {
        mountDrum(value = 0f, modifier = Modifier.size(200.dp, 80.dp), densityOverride = 0.1f)
        composeRule.onNodeWithTag("vernier_drum").assertExists()
        assertEquals(0f, tickScrollOffset(10f, 0f, 4f))
        assertEquals(0f, tickScrollOffset(10f, -1f, 4f))
        assertEquals(0f, tickScrollOffset(10f, Float.NaN, 4f))
        val state = VernierDragState()
        state.onMoveDelta(Float.NaN)
        assertEquals(0f, state.scrollDp)
    }

    // ------------------------------------------------------------------
    // VernierDrumRoller: touch targets
    // ------------------------------------------------------------------

    @Test
    fun `default drum preserves the 48dp minimum touch target`() {
        mountDrum(value = 0f, modifier = Modifier)
        composeRule.onNodeWithTag("vernier_drum").assertHeightIsEqualTo(48.dp).assertWidthIsAtLeast(48.dp)
    }

    @Test
    fun `compact 32dp caller override is preserved under the default theme`() {
        mountDrum(value = 0f, modifier = Modifier, minTouchTarget = 32.dp, largeTouchTargets = false)
        val node = composeRule.onNodeWithTag("vernier_drum")
        node.assertHeightIsEqualTo(32.dp).assertWidthIsAtLeast(32.dp)
        val widthDp =
            with(composeRule.density) {
                node
                    .fetchSemanticsNode()
                    .boundsInRoot.width
                    .toDp()
            }
        assertTrue(widthDp <= 40.dp, "width=$widthDp")
    }

    @Test
    fun `fixed width 48 64 and 96 vertical drums stay bounded under large touch targets`() {
        composeRule.setContent {
            KinetixTheme(largeTouchTargets = true) {
                Column {
                    VernierDrumRoller(value = 0f, onValueChange = {}, modifier = Modifier.size(48.dp, 48.dp))
                    VernierDrumRoller(value = 0f, onValueChange = {}, modifier = Modifier.size(64.dp, 64.dp))
                    VernierDrumRoller(value = 0f, onValueChange = {}, modifier = Modifier.size(96.dp, 96.dp))
                }
            }
        }
        val nodes = composeRule.onAllNodesWithTag("vernier_drum")
        nodes[0].assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        nodes[1].assertWidthIsAtLeast(64.dp).assertHeightIsAtLeast(64.dp)
        nodes[2].assertWidthIsAtLeast(96.dp).assertHeightIsAtLeast(96.dp)
    }

    @Test
    fun `32dp min touch target scales up to 48dp under large touch targets`() {
        mountDrum(value = 0f, modifier = Modifier, minTouchTarget = 32.dp, largeTouchTargets = true)
        composeRule.onNodeWithTag("vernier_drum").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
    }

    // ------------------------------------------------------------------
    // VernierDrumRoller: readout + semantics
    // ------------------------------------------------------------------

    @Test
    fun `readout ellipsizes on one line at fontScale 2 and stays hidden from accessibility`() {
        mountDrum(
            value = 60f,
            label = "Very Long Camera FOV Label",
            modifier = Modifier.size(48.dp, 48.dp),
            fontScale = 2f,
        )
        composeRule.waitForIdle()
        val layout = readoutLayout() ?: error("readout must expose GetTextLayoutResult")
        assertTrue(layout.lineCount <= 1, "lineCount=${layout.lineCount}")
        assertTrue(layout.hasVisualOverflow || layout.isLineEllipsized(0))

        val readoutConfig =
            composeRule.onNodeWithTag("vernier_drum_readout", useUnmergedTree = true).fetchSemanticsNode().config
        assertTrue(readoutConfig.contains(SemanticsProperties.HideFromAccessibility))
        val parentConfig = composeRule.onNodeWithTag("vernier_drum").fetchSemanticsNode().config
        assertFalse(parentConfig.contains(SemanticsProperties.HideFromAccessibility))
        assertTrue(parentConfig.contains(SemanticsProperties.ContentDescription))
        assertEquals("60.00", parentConfig[SemanticsProperties.StateDescription])
    }

    @Test
    fun `bounded drum clamps an out of range initial value and keeps the upper boundary`() {
        mountDrum(value = 200f, valueRange = 15f..120f, step = 0.25f)
        val node = composeRule.onNodeWithTag("vernier_drum")
        assertEquals("120.00", node.stateDescription())
        assertEquals("120.00", readoutText())
        val range = node.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(120f, range.current)
        assertEquals(15f, range.range.start)
        assertEquals(120f, range.range.endInclusive)

        node.performCustomAccessibilityActionWithLabel("Increment")
        composeRule.waitForIdle()
        assertEquals("120.00", node.stateDescription())
    }

    @Test
    fun `bounded drum clamps a NaN initial value to the range minimum`() {
        mountDrum(value = Float.NaN, valueRange = 15f..120f)
        assertEquals("15.00", composeRule.onNodeWithTag("vernier_drum").stateDescription())
    }

    @Test
    fun `nan initial value and step keep actions and drags finite`() {
        val changes = mutableListOf<Float>()
        mountDrum(value = Float.NaN, step = Float.NaN, onValueChange = { changes += it })
        val node = composeRule.onNodeWithTag("vernier_drum")
        assertEquals("0.00", node.stateDescription())
        node.performCustomAccessibilityActionWithLabel("Increment")
        composeRule.waitForIdle()
        node.performTouchInput {
            down(center)
            moveBy(Offset(0f, 40f))
            up()
        }
        composeRule.waitForIdle()
        assertTrue(changes.isNotEmpty())
        assertTrue(changes.all { it.isFinite() })
    }

    @Test
    fun `bounded drum exposes progress semantics and clamps drags at both boundaries`() {
        mountDrum(value = 100f, valueRange = 15f..120f)
        val node = composeRule.onNodeWithTag("vernier_drum")
        assertTrue(node.fetchSemanticsNode().config.contains(SemanticsActions.SetProgress))

        node.performSemanticsAction(SemanticsActions.SetProgress) { it(75f) }
        composeRule.waitForIdle()
        assertEquals("75.00", node.stateDescription())

        node.performTouchInput {
            down(center)
            repeat(5) { moveBy(Offset(0f, -400f)) }
            up()
        }
        composeRule.waitForIdle()
        assertEquals("120.00", node.stateDescription())

        node.performTouchInput {
            down(center)
            repeat(5) { moveBy(Offset(0f, 400f)) }
            up()
        }
        composeRule.waitForIdle()
        assertEquals("15.00", node.stateDescription())
    }

    @Test
    fun `degenerate zero span range does not crash and clamps exactly`() {
        mountDrum(value = 50f, valueRange = 50f..50f)
        val node = composeRule.onNodeWithTag("vernier_drum")
        assertEquals("50.00", node.stateDescription())
        val range = node.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(50f, range.current)
        assertEquals(50f, range.range.start)
        assertTrue(range.range.endInclusive > 50f)

        node.performCustomAccessibilityActionWithLabel("Increment")
        composeRule.waitForIdle()
        assertEquals("50.00", node.stateDescription())

        node.performSemanticsAction(SemanticsActions.SetProgress) { it(80f) }
        composeRule.waitForIdle()
        assertEquals("50.00", node.stateDescription())
    }

    @Test
    fun `unbounded drum omits progress semantics`() {
        mountDrum(value = 0f)
        val config = composeRule.onNodeWithTag("vernier_drum").fetchSemanticsNode().config
        assertFalse(config.contains(SemanticsActions.SetProgress))
        assertFalse(config.contains(SemanticsProperties.ProgressBarRangeInfo))
    }

    @Test
    fun `synchronous clamping value provider is reflected immediately`() {
        var held = 119.9f
        mountDrum(
            value = 119.9f,
            valueRange = 15f..120f,
            step = 0.25f,
            valueProvider = { held },
            onValueChange = { held = it.coerceAtMost(120f) },
        )
        val node = composeRule.onNodeWithTag("vernier_drum")
        node.performCustomAccessibilityActionWithLabel("Increment")
        composeRule.waitForIdle()
        assertEquals("120.00", node.stateDescription())
    }

    @Test
    fun `async value provider does not revert current to a stale base`() {
        mountDrum(value = 60f, step = 0.25f, valueProvider = { 60f })
        val node = composeRule.onNodeWithTag("vernier_drum")
        node.performCustomAccessibilityActionWithLabel("Increment")
        composeRule.waitForIdle()
        assertEquals("60.25", node.stateDescription())
    }

    // ------------------------------------------------------------------
    // VernierDrumRoller: layout matrix
    // ------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun `horizontal drum at fontScale 2 lays out single line on 320dp portrait`() {
        mountDrum(
            value = 60f,
            label = "FOV",
            orientation = VernierDrumOrientation.HORIZONTAL,
            modifier = Modifier.size(280.dp, 48.dp),
            fontScale = 2f,
        )
        assertReadoutSingleLine()
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-420dpi")
    fun `horizontal drum at fontScale 2 lays out single line on 640x320 landscape`() {
        mountDrum(
            value = 60f,
            label = "FOV",
            orientation = VernierDrumOrientation.HORIZONTAL,
            modifier = Modifier.size(280.dp, 48.dp),
            fontScale = 2f,
        )
        assertReadoutSingleLine()
    }

    @Test
    fun `horizontal drum at fontScale 1_1 boundary keeps single line`() {
        mountDrum(
            value = 60f,
            label = "FOV",
            orientation = VernierDrumOrientation.HORIZONTAL,
            modifier = Modifier.size(280.dp, 48.dp),
            fontScale = 1.1f,
        )
        assertReadoutSingleLine()
    }

    @Test
    fun `compact 120 by 32 horizontal drum at fontScale 2 keeps single line`() {
        mountDrum(
            value = 60f,
            label = "FOV",
            orientation = VernierDrumOrientation.HORIZONTAL,
            modifier = Modifier.size(120.dp, 32.dp),
            fontScale = 2f,
        )
        assertReadoutSingleLine()
    }

    @Test
    fun `unconstrained 32dp drum at fontScale 2 expands min height to 36dp`() {
        mountDrum(value = 0f, modifier = Modifier, minTouchTarget = 32.dp, fontScale = 2f)
        composeRule.onNodeWithTag("vernier_drum").assertHeightIsAtLeast(36.dp)
    }

    @Test
    fun `vertical drums at fontScale 2 keep full state description while ellipsizing`() {
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                KinetixTheme {
                    Column {
                        listOf(48, 64, 96).forEach { side ->
                            VernierDrumRoller(
                                value = 123.45f,
                                onValueChange = {},
                                label = "FOV",
                                modifier = Modifier.size(side.dp, side.dp),
                                hapticsAndInput = NoopHapticsAndInputApiManager,
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals("123.45", composeRule.onAllNodesWithTag("vernier_drum")[0].stateDescription())
        val readouts = composeRule.onAllNodesWithTag("vernier_drum_readout", useUnmergedTree = true)
        for (i in 0 until 3) {
            val layout = textLayoutOf(readouts[i]) ?: error("readout $i must expose GetTextLayoutResult")
            assertTrue(layout.lineCount <= 1, "lineCount=${layout.lineCount} at index $i")
        }
    }

    @Test
    fun `96dp vertical drum at fontScale 1_1 boundary keeps single line`() {
        mountDrum(
            value = 60f,
            label = "FOV",
            modifier = Modifier.size(96.dp, 96.dp),
            fontScale = 1.1f,
        )
        assertReadoutSingleLine()
    }

    // ------------------------------------------------------------------
    // OmniTrackpadDeckHost: responsive layout matrix
    // ------------------------------------------------------------------

    private fun mountHost(
        modifier: Modifier = Modifier.fillMaxSize(),
        fontScale: Float? = null,
        largeTouchTargets: Boolean = false,
    ) {
        val holder = StudioStateHolder(initialProject = demoProjectState())
        holder.selectedClipIdState.value = "Winter Olympics"
        composeRule.setContent {
            val density = LocalDensity.current
            val provided = if (fontScale != null) Density(density.density, fontScale) else density
            CompositionLocalProvider(LocalDensity provides provided) {
                KinetixTheme(largeTouchTargets = largeTouchTargets) {
                    OmniTrackpadDeckHost(
                        modifier = modifier,
                        holder = holder,
                        effectiveNodeGraph = NodeGraph(),
                        activeClipProvider = { null },
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun `host lays out at 320dp portrait fontScale 2`() {
        mountHost(fontScale = 2f)
        composeRule.onNodeWithTag("vernier_drum").assertExists()
        assertReadoutSingleLine()
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-420dpi")
    fun `host lays out at 360dp portrait fontScale 2`() {
        mountHost(fontScale = 2f)
        composeRule.onNodeWithTag("vernier_drum").assertExists()
        assertReadoutSingleLine()
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-420dpi")
    fun `host lays out at 640x320 landscape fontScale 2`() {
        mountHost(fontScale = 2f)
        composeRule.onNodeWithTag("vernier_drum").assertExists()
        assertReadoutSingleLine()
    }

    @Test
    fun `host lays out at fontScale 1_5`() {
        mountHost(fontScale = 1.5f)
        composeRule.onNodeWithTag("vernier_drum").assertExists()
        assertReadoutSingleLine()
    }

    @Test
    fun `host lays out under large touch targets`() {
        mountHost(largeTouchTargets = true)
        composeRule.onNodeWithTag("vernier_drum").assertExists()
    }

    @Test
    @Config(qualifiers = "w840dp-h600dp-420dpi")
    fun `host lays out in a 210dp tablet pane at fontScale 1_5`() {
        mountHost(modifier = Modifier.width(210.dp), fontScale = 1.5f)
        composeRule.onNodeWithTag("vernier_drum").assertExists()
        assertReadoutSingleLine()
    }

    @Test
    @Config(qualifiers = "w840dp-h600dp-420dpi")
    fun `host lays out in a 210dp tablet pane at fontScale 2`() {
        mountHost(modifier = Modifier.width(210.dp), fontScale = 2f)
        composeRule.onNodeWithTag("vernier_drum").assertExists()
        assertReadoutSingleLine()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-160dpi")
    fun `host mounts at desktop viewport dimensions`() {
        mountHost()
        composeRule.onNodeWithTag("vernier_drum").assertExists()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-160dpi")
    fun `horizontal drum focus and arrow keys step with shift fine stepping while vertical arrows pass through`() {
        val changes = mutableListOf<Float>()
        var verticalKeysPassedThrough = 0
        composeRule.setContent {
            KinetixTheme {
                Box(
                    modifier =
                        Modifier.onKeyEvent {
                            val vertical = it.key == Key.DirectionUp || it.key == Key.DirectionDown
                            if (vertical && it.type == KeyEventType.KeyDown) {
                                verticalKeysPassedThrough++
                            }
                            false
                        },
                ) {
                    VernierDrumRoller(
                        value = 10f,
                        onValueChange = { changes += it },
                        orientation = VernierDrumOrientation.HORIZONTAL,
                        step = 2f,
                        modifier = Modifier.size(240.dp, 48.dp),
                        hapticsAndInput = NoopHapticsAndInputApiManager,
                    )
                }
            }
        }
        val node = composeRule.onNodeWithTag("vernier_drum")
        node.requestFocus()
        node.assertIsFocused()

        node.performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        assertEquals(listOf(12f), changes)

        node.performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.DirectionRight) } }
        composeRule.waitForIdle()
        assertEquals(12.2f, changes.last(), 1e-3f)

        node.performKeyInput { pressKey(Key.DirectionUp) }
        node.performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        assertEquals(2, verticalKeysPassedThrough)
        assertEquals(2, changes.size)
    }
}

private fun polygonGraphFor(targetPolygonId: String): NodeGraph {
    val polygon =
        GraphNode(
            nodeId = "mask-p1",
            schemaId = "kinetix.polygon",
            inputs =
                persistentMapOf(
                    "clipSource" to NodeInput.FromNode(NodeSchemaIds.GROUP_INPUT),
                    "targetPolygonId" to NodeInput.Literal(targetPolygonId),
                ),
        )
    val nodes =
        persistentMapOf(
            NodeSchemaIds.GROUP_INPUT to GraphNode(NodeSchemaIds.GROUP_INPUT, NodeSchemaIds.GROUP_INPUT),
            NodeSchemaIds.GROUP_OUTPUT to GraphNode(NodeSchemaIds.GROUP_OUTPUT, NodeSchemaIds.GROUP_OUTPUT),
            polygon.nodeId to polygon,
        )
    return NodeGraph(nodes = nodes)
}

private fun trianglePolygon(): PolygonShape =
    PolygonShape(
        polygonId = "poly-a",
        vertices =
            listOf(
                PolygonVertex(0.2f, 0.2f),
                PolygonVertex(0.6f, 0.2f),
                PolygonVertex(0.6f, 0.6f),
            ),
    )
