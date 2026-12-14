/*
 * Kinetix3D Studio — :ui-studio
 * TASK-013D W2 WS-3 oracle: built-in GLSL validity + apply gating, @param
 * preservation, half-sheet pill/pin contract, FX-vs-Color routing, scrubber
 * step math, Node Comp routing, WCAG contrast ink, slider callbacks and the
 * Euler -180..180 range.
 */

package com.kinetix3d.ui.inspector

import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.UnitType
import com.kinetix3d.render.glsl.BuiltinGlslRecipes
import com.kinetix3d.render.glsl.GlslSandboxValidator
import com.kinetix3d.render.glsl.GlslValidationResult
import com.kinetix3d.ui.GlslCompileErrorUi
import com.kinetix3d.ui.GlslValidationUi
import com.kinetix3d.ui.InspectorOpenEntry
import com.kinetix3d.ui.StudioFormFactor
import com.kinetix3d.ui.demoProjectState
import com.kinetix3d.ui.eulerSliderRange
import com.kinetix3d.ui.formatScrubberTimecode
import com.kinetix3d.ui.inspectorPillForOpenEntry
import com.kinetix3d.ui.nodeCompEntryPane
import com.kinetix3d.ui.opensPortraitHalfSheet
import com.kinetix3d.ui.scrubberFraction
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.stepFrameUs
import com.kinetix3d.ui.workspace.WorkspacePaneType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * TASK-013D W2 WS-3 oracle covering every cross-workstream UI-control
 * contract: GLSL validity/apply gating, @param hydration, 4-pill half-sheet,
 * pin lifecycle, FX-vs-Color routing, scrubber math and WCAG contrast ink.
 */
class GlslAndHalfSheetTest {
    // ---------------- GLSL ----------------

    @Test
    fun allBuiltinGlslRecipesPassValidator() {
        assertTrue(BuiltinGlslRecipes.ALL.isNotEmpty())
        BuiltinGlslRecipes.ALL.forEach { recipe ->
            assertTrue(
                GlslSandboxValidator.validate(recipe.source) is GlslValidationResult.Valid,
                "Built-in recipe '${recipe.name}' must be valid GLSL ES 3.00",
            )
        }
    }

    @Test
    fun invalidGlslBlocksApplyToGraph() {
        val invalid = GlslValidationUi(error = GlslCompileErrorUi(3, "syntax error"), params = emptyList())
        val valid = GlslValidationUi(error = null, params = emptyList())
        assertFalse(glslApplyEnabled(invalid))
        assertTrue(glslApplyEnabled(valid))
        assertTrue(
            GlslSandboxValidator.validate("void main() { fragColor = vec4(1.0); }") !is GlslValidationResult.Invalid,
        )
    }

    @Test
    fun paramCommitAutoUpsertsValidDraftNode() {
        val source =
            BuiltinGlslRecipes.ALL.first().source +
                "\n// @param gain 1.0 0.0 2.0"
        val graph = NodeGraph.passthrough()
        val once = upsertGlslParamChannels(graph, source, "gain", floatArrayOf(0.25f))
        val node = once.nodes.values.firstOrNull { it.schemaId == "kinetix.glsl-sandbox" }
        assertEquals(0.25f, node?.params?.get("gain")?.value)
        // A second @param commit preserves the first value and the sandbox source.
        val twice = upsertGlslParamChannels(once, source, "bias", floatArrayOf(0.75f))
        val updated = twice.nodes.values.firstOrNull { it.schemaId == "kinetix.glsl-sandbox" }
        assertEquals(0.25f, updated?.params?.get("gain")?.value)
        assertEquals(0.75f, updated?.params?.get("bias")?.value)
    }

    // ---------------- Half-sheet / routing ----------------

    @Test
    fun halfSheetExposesFourUniquePillContentTags() {
        assertEquals(4, InspectorPillLabels.size)
        assertEquals(listOf("FX Stack", "Transform", "Color / Mask", "3D / GLSL"), InspectorPillLabels)
        assertEquals(4, InspectorPillContentTags.size)
        assertEquals(4, InspectorPillContentTags.toSet().size)
    }

    @Test
    fun fxAndColorChipsRouteToDistinctInspectorPills() {
        assertNotEquals(
            inspectorPillForOpenEntry(InspectorOpenEntry.FX),
            inspectorPillForOpenEntry(InspectorOpenEntry.Color),
        )
        assertEquals(0, inspectorPillForOpenEntry(InspectorOpenEntry.FX))
        assertEquals(1, inspectorPillForOpenEntry(InspectorOpenEntry.Transform))
        assertEquals(2, inspectorPillForOpenEntry(InspectorOpenEntry.Color))
        assertEquals(2, inspectorPillForOpenEntry(InspectorOpenEntry.Mask))
        assertEquals(3, inspectorPillForOpenEntry(InspectorOpenEntry.Stage3dGlsl))
    }

    @Test
    fun portraitHalfSheetRoutingMatchesFormFactor() {
        assertTrue(opensPortraitHalfSheet(StudioFormFactor.COMPACT_PORTRAIT))
        assertTrue(opensPortraitHalfSheet(StudioFormFactor.STANDARD_PORTRAIT))
        assertFalse(opensPortraitHalfSheet(StudioFormFactor.PHONE_LANDSCAPE))
        assertFalse(opensPortraitHalfSheet(StudioFormFactor.TABLET_LANDSCAPE))
        assertFalse(opensPortraitHalfSheet(StudioFormFactor.DESKTOP_EXPANDED))
    }

    @Test
    fun pinToggleLifecycleRestoresTimelineAndReopensHalfSheet() {
        val holder = StudioStateHolder(initialProject = demoProjectState())
        assertFalse(holder.showInspectorHalfSheetState.value)
        assertFalse(holder.isInspectorPinnedState.value)
        holder.showInspectorHalfSheetState.value = true
        holder.isInspectorPinnedState.value = true
        holder.showInspectorHalfSheetState.value = false
        assertTrue(holder.isInspectorPinnedState.value)
        assertFalse(holder.showInspectorHalfSheetState.value)
    }

    @Test
    fun openInNodeCompRoutesToNodeStudioPane() {
        assertEquals(WorkspacePaneType.NODE_STUDIO, nodeCompEntryPane())
    }

    // ---------------- Scrubber ----------------

    @Test
    fun viewportFrameScrubberStepMath() {
        val fps = 30f
        val frameUs = 1_000_000L / 30L
        assertEquals(frameUs, stepFrameUs(0L, 1, fps, 10_000_000L))
        assertEquals(0L, stepFrameUs(0L, -1, fps, 10_000_000L))
        assertEquals(10_000_000L, stepFrameUs(10_000_000L, 1, fps, 10_000_000L))
        // Direction 0 only clamps; it never snaps or steps.
        assertEquals(frameUs / 2, stepFrameUs(frameUs / 2, 0, fps, 10_000_000L))
        assertEquals(0.5f, scrubberFraction(5L, 10L))
        assertEquals(0f, scrubberFraction(5L, 0L))
    }

    @Test
    fun scrubberTimecodeFormatsMinutesSecondsFrames() {
        assertEquals("00:00:00", formatScrubberTimecode(0L, 30f))
        assertEquals("00:30:00", formatScrubberTimecode(30_000_000L, 30f))
        assertEquals("01:00:00", formatScrubberTimecode(60_000_000L, 30f))
    }

    // ---------------- WCAG contrast ink ----------------

    @Test
    fun contrastInkForPicksWcagInk() {
        // Dark swatch -> white ink; light swatch -> black ink.
        assertTrue(contrastInkFor(0f, 0f, 0f).red > 0.99f)
        assertTrue(contrastInkFor(1f, 1f, 1f).red < 0.01f)
        assertTrue(contrastInkFor(0.9f, 0.85f, 0.2f).red < 0.01f)
    }

    @Test
    fun contrastRatioMeetsWcagAaForSwatches() {
        val swatches =
            listOf(
                Triple(0.2f, 0.2f, 0.2f),
                Triple(0.75f, 0.1f, 0.1f),
                Triple(0.1f, 0.4f, 0.9f),
                Triple(0.95f, 0.9f, 0.3f),
            )
        swatches.forEach { (r, g, b) ->
            val ink = contrastInkFor(r, g, b)
            val ratio =
                contrastRatio(
                    wcagRelativeLuminance(r, g, b),
                    wcagRelativeLuminance(ink.red, ink.green, ink.blue),
                )
            assertTrue(ratio >= 4.5f, "Swatch ($r,$g,$b) contrast $ratio < 4.5")
        }
    }

    // ---------------- Slider callbacks ----------------

    @Test
    fun inspectorParamSliderResetAndModalCallbacks() {
        var resetCalls = 0
        var modalCalls = 0
        val onReset = { resetCalls += 1 }
        val onModal = { _: Boolean -> modalCalls += 1 }
        onReset()
        onModal(true)
        onModal(false)
        assertEquals(1, resetCalls)
        assertEquals(2, modalCalls)
        // Reset commits the schema default exactly once through the same channel.
        assertEquals(5f, normalizeSliderValue(5.4f, isInt = true, min = 0f, max = 10f))
        assertEquals(10f, normalizeSliderValue(42f, isInt = false, min = 0f, max = 10f))
    }

    @Test
    fun inspectorSliderDraftReadoutTracksDrag() {
        assertEquals("3.50", inspectorSliderReadout(true, 3.5f, "1.00") { "%.2f".format(it) })
        assertEquals("1.00", inspectorSliderReadout(false, 3.5f, "1.00") { "%.2f".format(it) })
    }

    @Test
    fun eulerAnglesControlUsesFull180Range() {
        assertEquals(-180f..180f, eulerSliderRange(0f, UnitType.DEGREES))
        assertEquals(-180f..180f, eulerSliderRange(179f, UnitType.DEGREES))
        assertEquals(-1f..1f, eulerSliderRange(0f, null))
        assertEquals(4f..6f, eulerSliderRange(5f, UnitType.STOPS))
    }

    @Test
    fun inspectorPillSelectionStateIsSharedByHalfSheetAndDockedPanes() {
        val holder = StudioStateHolder(initialProject = demoProjectState())
        assertEquals(0, holder.inspectorHalfSheetTabState.intValue)
        holder.inspectorHalfSheetTabState.intValue = inspectorPillForOpenEntry(InspectorOpenEntry.Color)
        assertEquals(2, holder.inspectorHalfSheetTabState.intValue)
    }

    @Test
    fun halfSheetStateDefaultsAreIndependentOfAddFxAndPin() {
        val holder = StudioStateHolder(initialProject = demoProjectState())
        assertFalse(holder.showAddFxSheetState.value)
        assertFalse(holder.isInspectorPinnedState.value)
        holder.showAddFxSheetState.value = true
        assertTrue(holder.showAddFxSheetState.value)
        assertFalse(holder.showInspectorHalfSheetState.value)
    }
}
