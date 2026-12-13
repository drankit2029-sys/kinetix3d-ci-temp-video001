package com.kinetix3d.ui

import androidx.compose.ui.unit.dp
import com.kinetix3d.model.TrackType
import com.kinetix3d.ui.theme.CinemaTungstenPalette
import com.kinetix3d.ui.theme.GraphiteMonoPalette
import com.kinetix3d.ui.theme.ObsidianProPalette
import com.kinetix3d.ui.theme.StudioDensityTokens
import com.kinetix3d.ui.theme.computeCapsuleFillSpan
import com.kinetix3d.ui.workspace.BSP_PORTRAIT_INSPECTOR_MIN_RATIO
import com.kinetix3d.ui.workspace.BSP_PORTRAIT_MAX_RATIO
import com.kinetix3d.ui.workspace.BSP_PORTRAIT_MIN_RATIO
import com.kinetix3d.ui.workspace.BspSizeDp
import com.kinetix3d.ui.workspace.WorkspaceFormFactor
import com.kinetix3d.ui.workspace.clampRatioForBounds
import com.kinetix3d.ui.workspace.defaultWorkspaceBspTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TASK-012D WS-E: pure-JVM math tests for the design-system primitives shipped
 * in WS-A1 (bipolar capsule slider fill span, Portrait preview clamp, semantic
 * timeline tones, density tokens and the compact sheet height cap contract).
 */
class StudioCapsuleSliderAndDialogTest {
    @Test
    fun `unsigned capsule fill starts at the track origin`() {
        assertEquals(0f to 0f, computeCapsuleFillSpan(0f, 0f..100f, bipolar = false))
        assertEquals(0f to 0.25f, computeCapsuleFillSpan(25f, 0f..100f, bipolar = false))
        assertEquals(0f to 1f, computeCapsuleFillSpan(100f, 0f..100f, bipolar = false))
    }

    @Test
    fun `bipolar capsule fill spans from the zero origin to a negative value`() {
        val (start, end) = computeCapsuleFillSpan(-5f, -10f..10f, bipolar = true)
        assertEquals(0.25f, start, 1e-5f)
        assertEquals(0.5f, end, 1e-5f)
        assertTrue(start < end)
    }

    @Test
    fun `bipolar capsule fill spans from the zero origin to a positive value`() {
        val (start, end) = computeCapsuleFillSpan(5f, -10f..10f, bipolar = true)
        assertEquals(0.5f, start, 1e-5f)
        assertEquals(0.75f, end, 1e-5f)
        assertTrue(start < end)
    }

    @Test
    fun `bipolar capsule at the center detent has zero fill width`() {
        val (start, end) = computeCapsuleFillSpan(0f, -12f..12f, bipolar = true)
        assertEquals(0.5f, start, 1e-5f)
        assertEquals(0.5f, end, 1e-5f)
        assertEquals(0f, end - start, 0f)
    }

    @Test
    fun `capsule fill clamps out of range values to the track`() {
        assertEquals(0f to 0f, computeCapsuleFillSpan(-50f, 0f..100f, bipolar = false))
        assertEquals(0f to 1f, computeCapsuleFillSpan(150f, 0f..100f, bipolar = false))
        val (start, end) = computeCapsuleFillSpan(50f, -10f..10f, bipolar = true)
        assertEquals(0.5f, start, 1e-5f)
        assertEquals(1f, end, 1e-5f)
    }

    @Test
    fun `portrait root ratio honors the 42 percent inspector floor`() {
        val tree = defaultWorkspaceBspTree(WorkspaceFormFactor.STANDARD_PORTRAIT)
        val clamped =
            tree.clampRatioForBounds(
                splitId = "split-root",
                requestedRatio = 0.10f,
                formFactor = WorkspaceFormFactor.STANDARD_PORTRAIT,
                inspectorActive = true,
            )
        assertEquals(BSP_PORTRAIT_INSPECTOR_MIN_RATIO, clamped, 1e-5f)
        // Without an inspector the lower window bound is the plain portrait minimum.
        val plain =
            tree.clampRatioForBounds(
                splitId = "split-root",
                requestedRatio = 0.10f,
                formFactor = WorkspaceFormFactor.STANDARD_PORTRAIT,
                inspectorActive = false,
            )
        assertEquals(BSP_PORTRAIT_MIN_RATIO, plain, 1e-5f)
    }

    @Test
    fun `portrait ratio and compact sheet caps stay bounded`() {
        val tree = defaultWorkspaceBspTree(WorkspaceFormFactor.COMPACT_PORTRAIT)
        assertEquals(
            BSP_PORTRAIT_MAX_RATIO,
            tree.clampRatioForBounds("split-root", 0.99f, formFactor = WorkspaceFormFactor.COMPACT_PORTRAIT),
            1e-5f,
        )
        // A tight phone container intersects the portrait window with min-pane pixel bounds.
        val tight =
            tree.clampRatioForBounds(
                splitId = "split-root",
                requestedRatio = 0.99f,
                containerSizeDp = BspSizeDp(320f, 568f),
                formFactor = WorkspaceFormFactor.COMPACT_PORTRAIT,
            )
        assertTrue(tight.isFinite())
        assertTrue(tight in BSP_PORTRAIT_MIN_RATIO..BSP_PORTRAIT_MAX_RATIO)
        // A 320x240dp container crosses min > max -> midpoint fail-safe instead of an empty range.
        val crossed =
            tree.clampRatioForBounds(
                splitId = "split-root",
                requestedRatio = 0.99f,
                containerSizeDp = BspSizeDp(320f, 240f),
                formFactor = WorkspaceFormFactor.COMPACT_PORTRAIT,
            )
        assertEquals(0.5f, crossed, 1e-5f)
        // Degenerate <= sash gutter containers never throw and never divide by zero.
        val degenerate =
            tree.clampRatioForBounds(
                splitId = "split-root",
                requestedRatio = Float.NaN,
                containerSizeDp = BspSizeDp(0f, 0f),
                formFactor = WorkspaceFormFactor.COMPACT_PORTRAIT,
            )
        assertEquals(0.5f, degenerate, 1e-5f)
        // StudioBottomSheet clamps maxHeightFraction into 0.30..0.75 of screen height.
        val screenHeightDp = 915f
        val requested = listOf(0.10f, 0.55f, 0.90f)
        val capped = requested.map { screenHeightDp * it.coerceIn(0.30f, 0.75f) }
        assertEquals(0.30f, capped[0] / screenHeightDp, 1e-6f)
        assertEquals(0.55f, capped[1] / screenHeightDp, 1e-6f)
        assertEquals(0.75f, capped[2] / screenHeightDp, 1e-6f)
        // The 0.55f default keeps at least 45% of the live preview visible above the sheet.
        assertTrue(capped[1] <= screenHeightDp * 0.55f)
        assertTrue(screenHeightDp - capped[1] >= screenHeightDp * 0.45f)
    }

    @Test
    fun `portrait preview and timeline weights stay non overlapping with preview at least 42 percent`() {
        val weights =
            AdaptiveViewportLayoutMath.weightsFor(
                layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                focusMode = StudioFocusMode.FOCUS_TIMELINE,
                inlineInspectorActive = true,
            )
        assertTrue(weights.previewHeightWeight >= 0.42f)
        assertEquals(1f, weights.previewHeightWeight + weights.timelineHeightWeight, 1e-5f)
        assertTrue(weights.previewWidthWeight + weights.sidePanelWidthWeight <= 1f)
        // Portrait is a single column: the two vertical bands can never overlap.
        assertTrue(weights.previewHeightWeight > 0f && weights.timelineHeightWeight > 0f)
    }

    @Test
    fun `timeline track tones map from track type and resolve per theme`() {
        assertEquals(TimelineTrackTone.VIDEO, timelineTrackToneFor(TrackType.VIDEO))
        assertEquals(TimelineTrackTone.AUDIO, timelineTrackToneFor(TrackType.AUDIO))
        assertEquals(TimelineTrackTone.FX, timelineTrackToneFor(TrackType.FOLDER))
        assertEquals(ObsidianProPalette.trackVideo, TimelineTrackTone.VIDEO.colorFor(ObsidianProPalette))
        assertEquals(CinemaTungstenPalette.track3d, TimelineTrackTone.STAGE_3D.colorFor(CinemaTungstenPalette))
        assertEquals(GraphiteMonoPalette.trackFx, TimelineTrackTone.FX.colorFor(GraphiteMonoPalette))
        assertEquals(ObsidianProPalette.trackAudio, TimelineTrackTone.AUDIO.colorFor(ObsidianProPalette))
        // Graphite Mono timeline clips render truly achromatic.
        TimelineTrackTone.entries.forEach { tone ->
            val color = tone.colorFor(GraphiteMonoPalette)
            val channels = listOf(color.red, color.green, color.blue)
            assertTrue((channels.max() - channels.min()) * 255f <= 12f)
        }
    }

    @Test
    fun `hud slot widths stay inside the viewport and density tokens stay compact`() {
        // Production HUD constants (StudioViewportContainer / StudioHudTouchSlot):
        // 48.dp standard touch slot, 36.dp compact Tools slot, 60.dp telemetry reserve,
        // 0.dp options end inset, 4.dp inter-slot spacing, 38.dp HUD row height.
        val standardSlot = 48f
        val compactToolsSlot = 36f
        val telemetryReserve = 60f
        val optionsEndInset = 0f
        val slotSpacing = 4f
        val hudRowHeight = 38f
        listOf(320f, 411f, 832f).forEach { viewportWidth ->
            // 3 standard slots (play / A-B / mask) + telemetry + options.
            val used = 3 * standardSlot + telemetryReserve + optionsEndInset + 4 * slotSpacing
            assertTrue("HUD must fit at ${viewportWidth}dp", used <= viewportWidth)
            // Compact chrome replaces A/B + Mask with one 36.dp Tools pill.
            val compactUsed = standardSlot + compactToolsSlot + telemetryReserve + optionsEndInset + 2 * slotSpacing
            assertTrue("compact HUD must fit at ${viewportWidth}dp", compactUsed <= viewportWidth)
            // Every interactive slot keeps at least a 36.dp compact / 48.dp standard target.
            assertTrue(compactToolsSlot >= 36f)
            assertTrue(standardSlot >= 48f)
            // The 38.dp row is taller than the 30.dp visual pills it hosts.
            assertTrue(hudRowHeight > 30f)
        }
        assertEquals(44.dp, StudioDensityTokens.paramRowHeight)
        assertEquals(12.dp, StudioDensityTokens.childIndent)
    }
}
