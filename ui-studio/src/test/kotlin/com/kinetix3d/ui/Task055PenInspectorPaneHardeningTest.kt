package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.inspector.InspectorLockedTrackBanner
import com.kinetix3d.ui.inspector.InspectorParamSlider
import com.kinetix3d.ui.inspector.VecComponentSlider
import com.kinetix3d.ui.inspector.contrastRatio
import com.kinetix3d.ui.inspector.wcagRelativeLuminance
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.workspace.WorkspaceBspNode
import com.kinetix3d.ui.workspace.WorkspacePaneType
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** TASK-055 WS-2: pen overlay, inspector param controls and workspace pane host hardening. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task055PenInspectorPaneHardeningTest {
    @get:Rule
    val rule = createComposeRule()

    private fun newHolder(): StudioStateHolder = StudioStateHolder(demoProjectState())

    // ---- 1. PolygonPenOverlay (8) -----------------------------------------

    @Test
    fun `isFiniteOffset and sanitizePenVertex reject non-finite values`() {
        assertTrue(isFiniteOffset(Offset(1f, 2f)))
        assertFalse(isFiniteOffset(Offset(Float.NaN, 2f)))
        assertFalse(isFiniteOffset(Offset(1f, Float.POSITIVE_INFINITY)))
        val rect = Rect(0f, 0f, 100f, 50f)
        val bad =
            PenVertex(
                Offset(Float.NaN, Float.NEGATIVE_INFINITY),
                inHandle = Offset(Float.NaN, 1f),
                outHandle = Offset(2f, Float.POSITIVE_INFINITY),
            )
        val safe = sanitizePenVertex(bad, rect)
        assertTrue(isFiniteOffset(safe.position))
        assertEquals(rect.center, safe.position)
        assertEquals(Offset.Zero, safe.inHandle)
        assertEquals(Offset.Zero, safe.outHandle)
        val finite = sanitizePenVertex(PenVertex(Offset(10f, 10f), Offset(1f, 2f), Offset(3f, 4f)), null)
        assertEquals(PenVertex(Offset(10f, 10f), Offset(1f, 2f), Offset(3f, 4f)), finite)
    }

    @Test
    fun `seed sanitizes non-finite initial vertices and emits finite contours`() {
        val emitted = mutableListOf<List<PenVertex>>()
        rule.setContent {
            KinetixTheme {
                PolygonPenOverlay(
                    modifier = Modifier.fillMaxSize(),
                    initialVertices =
                        listOf(
                            PenVertex(Offset(Float.NaN, 10f)),
                            PenVertex(Offset(20f, Float.POSITIVE_INFINITY), Offset(Float.NaN, 0f)),
                            PenVertex(Offset(30f, 30f), outHandle = Offset(1f, Float.NEGATIVE_INFINITY)),
                        ),
                    onContourChanged = { vertices, _ -> emitted += vertices },
                )
            }
        }
        rule.onNodeWithTag("pen_action_bar").assertExists()
        rule.onNodeWithTag("pen_pad_corner").performClick()
        rule.waitForIdle()
        val last = emitted.last()
        assertTrue(
            last.all { isFiniteOffset(it.position) && isFiniteOffset(it.inHandle) && isFiniteOffset(it.outHandle) },
        )
    }

    @Test
    fun `pen action pads expose tags and 48dp targets`() {
        rule.setContent {
            KinetixTheme {
                PolygonPenOverlay(
                    modifier = Modifier.fillMaxSize(),
                    initialVertices =
                        listOf(
                            PenVertex(Offset(10f, 10f)),
                            PenVertex(Offset(40f, 10f)),
                            PenVertex(Offset(40f, 40f)),
                        ),
                )
            }
        }
        listOf(
            "pen_action_bar",
            "pen_pad_corner",
            "pen_pad_bezier",
            "pen_pad_close",
            "pen_pad_undo",
            "pen_pad_done",
        ).forEach { tag ->
            rule.onNodeWithTag(tag).assertExists().assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    fun `bezier pad toggles state description`() {
        rule.setContent {
            KinetixTheme {
                PolygonPenOverlay(
                    modifier = Modifier.fillMaxSize(),
                    initialVertices = listOf(PenVertex(Offset(10f, 10f))),
                )
            }
        }
        val pad = rule.onNodeWithTag("pen_pad_bezier")
        pad.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Off"))
        pad.performClick()
        rule
            .onNodeWithTag(
                "pen_pad_bezier",
            ).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "On"))
    }

    @Test
    fun `close pad toggles state description with three vertices`() {
        rule.setContent {
            KinetixTheme {
                PolygonPenOverlay(
                    modifier = Modifier.fillMaxSize(),
                    initialVertices =
                        listOf(
                            PenVertex(Offset(10f, 10f)),
                            PenVertex(Offset(40f, 10f)),
                            PenVertex(Offset(40f, 40f)),
                        ),
                )
            }
        }
        val pad = rule.onNodeWithTag("pen_pad_close")
        pad.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Open"))
        pad.performClick()
        rule
            .onNodeWithTag(
                "pen_pad_close",
            ).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Closed"))
    }

    @Test
    fun `corner pad adds a finite vertex with a NaN composition rect`() {
        val emitted = mutableListOf<List<PenVertex>>()
        rule.setContent {
            KinetixTheme {
                PolygonPenOverlay(
                    modifier = Modifier.fillMaxSize(),
                    compositionRect = Rect(Float.NaN, Float.NaN, Float.NaN, Float.NaN),
                    initialVertices = listOf(PenVertex(Offset(10f, 10f))),
                    onContourChanged = { vertices, _ -> emitted += vertices },
                )
            }
        }
        rule.onNodeWithTag("pen_pad_corner").performClick()
        rule.waitForIdle()
        val added = emitted.last()
        assertEquals(2, added.size)
        assertTrue(added.all { isFiniteOffset(it.position) })
    }

    @Test
    fun `corner pad stops at the vertex cap`() {
        val emitted = mutableListOf<List<PenVertex>>()
        val seed = List(MAX_PEN_VERTICES - 1) { PenVertex(Offset(it * 2f, it * 2f)) }
        rule.setContent {
            KinetixTheme {
                PolygonPenOverlay(
                    modifier = Modifier.fillMaxSize(),
                    initialVertices = seed,
                    onContourChanged = { vertices, _ -> emitted += vertices },
                )
            }
        }
        rule.onNodeWithTag("pen_pad_corner").performClick()
        rule.waitForIdle()
        assertEquals(1, emitted.size)
        assertEquals(MAX_PEN_VERTICES, emitted[0].size)
        rule.onNodeWithTag("pen_pad_corner").performClick()
        rule.waitForIdle()
        assertEquals(1, emitted.size)
    }

    @Test
    fun `compact width with double font scale keeps done reachable`() {
        var committed = false
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                KinetixTheme {
                    Box(Modifier.width(320.dp).height(400.dp)) {
                        PolygonPenOverlay(
                            modifier = Modifier.fillMaxSize(),
                            initialVertices = listOf(PenVertex(Offset(10f, 10f)), PenVertex(Offset(40f, 10f))),
                            onContourCommit = { _, _ -> committed = true },
                        )
                    }
                }
            }
        }
        rule.onNodeWithTag("pen_pad_done").performScrollTo().performClick()
        assertTrue(committed)
    }

    // ---- 2. InspectorParamControls (8) ------------------------------------

    @Test
    fun `wcag helpers sanitize non-finite input`() {
        listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -5f, 5f).forEach { bad ->
            val luminance = wcagRelativeLuminance(bad, bad, bad)
            assertTrue(luminance.isFinite(), "luminance for $bad")
            assertTrue(luminance in 0f..1f, "luminance $luminance for $bad")
            val ratio = contrastRatio(bad, bad)
            assertTrue(ratio.isFinite(), "ratio for $bad")
            assertTrue(ratio in 1f..21f, "ratio $ratio for $bad")
        }
    }

    @Test
    fun `default large targets keep reset and keyframe at 44dp`() {
        rule.setContent {
            KinetixTheme {
                InspectorParamSlider(
                    pointerKey = "compact",
                    tagKey = "compact",
                    label = "Opacity",
                    valueText = "0.50",
                    min = 0f,
                    max = 1f,
                    currentValue = 0f,
                    isInt = false,
                    showKeyframe = true,
                    showReset = true,
                    defaultValue = 1f,
                )
            }
        }
        val reset = rule.onNodeWithTag("inspector_reset_compact")
        val keyframe = rule.onNodeWithTag("inspector_keyframe_compact")
        reset.assertHeightIsAtLeast(44.dp)
        keyframe.assertHeightIsAtLeast(44.dp)
        assertTrue(runCatching { reset.assertHeightIsAtLeast(48.dp) }.isFailure)
        assertTrue(runCatching { keyframe.assertHeightIsAtLeast(48.dp) }.isFailure)
    }

    @Test
    fun `opt-in large targets expand reset keyframe and locked banner to 48dp`() {
        rule.setContent {
            KinetixTheme(largeTouchTargets = true) {
                Column {
                    InspectorParamSlider(
                        pointerKey = "large",
                        tagKey = "large",
                        label = "Opacity",
                        valueText = "0.50",
                        min = 0f,
                        max = 1f,
                        currentValue = 0f,
                        isInt = false,
                        showKeyframe = true,
                        showReset = true,
                        defaultValue = 1f,
                    )
                    InspectorLockedTrackBanner()
                }
            }
        }
        rule.onNodeWithTag("inspector_reset_large").assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("inspector_keyframe_large").assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("inspector_locked_track_banner").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `keyframe tag exists and triggers callback`() {
        var toggles = 0
        rule.setContent {
            KinetixTheme {
                InspectorParamSlider(
                    pointerKey = "kf",
                    tagKey = "kf",
                    label = "Gain",
                    valueText = "0.00",
                    min = 0f,
                    max = 1f,
                    currentValue = 0.25f,
                    isInt = false,
                    showKeyframe = true,
                    onToggleKeyframe = { toggles++ },
                )
            }
        }
        rule.onNodeWithTag("inspector_keyframe_kf").performClick()
        assertEquals(1, toggles)
    }

    @Test
    fun `precision pill rejects overflowing numeric commits`() {
        val commits = mutableListOf<Float>()
        rule.setContent {
            KinetixTheme {
                InspectorParamSlider(
                    pointerKey = "pill",
                    tagKey = "pill",
                    label = "Precision",
                    valueText = "0.50",
                    min = 0f,
                    max = 1f,
                    currentValue = 0.5f,
                    isInt = false,
                    showPrecisionInput = true,
                    onCommit = { commits += it },
                )
            }
        }
        rule
            .onNode(
                hasContentDescription("Precision: 0.50") and
                    androidx.compose.ui.test
                        .hasClickAction(),
            ).performClick()
        rule.onNodeWithContentDescription("Precision value").performTextReplacement("9".repeat(40))
        rule.onNodeWithText("OK").performClick()
        rule.waitForIdle()
        assertTrue(commits.isEmpty(), "overflowing text must not commit: $commits")
    }

    @Test
    fun `precision pill commits clamped finite values`() {
        val commits = mutableListOf<Float>()
        rule.setContent {
            KinetixTheme {
                InspectorParamSlider(
                    pointerKey = "pill2",
                    tagKey = "pill2",
                    label = "Precision",
                    valueText = "0.50",
                    min = 0f,
                    max = 1f,
                    currentValue = 0.5f,
                    isInt = false,
                    showPrecisionInput = true,
                    onCommit = { commits += it },
                )
            }
        }
        rule
            .onNode(
                hasContentDescription("Precision: 0.50") and
                    androidx.compose.ui.test
                        .hasClickAction(),
            ).performClick()
        rule.onNodeWithContentDescription("Precision value").performTextReplacement("0.25")
        rule.onNodeWithText("OK").performClick()
        rule.waitForIdle()
        assertEquals(listOf(0.25f), commits)
    }

    @Test
    fun `locked banner exposes polite live region and tag`() {
        rule.setContent { KinetixTheme { InspectorLockedTrackBanner() } }
        rule
            .onNodeWithTag("inspector_locked_track_banner")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun `vec component slider renders under large targets`() {
        rule.setContent {
            KinetixTheme(largeTouchTargets = true) {
                VecComponentSlider(
                    pointerKey = "vec",
                    tagKey = "vec",
                    label = "Vector.x",
                    value = Float.NaN,
                    min = Float.NaN,
                    max = Float.POSITIVE_INFINITY,
                )
            }
        }
        rule.onNodeWithTag("inspector_slider_vec").assertExists()
    }

    // ---- 3. WorkspacePaneContentHost (7) ----------------------------------

    @Test
    fun `formatEqGainDb clamps and sanitizes`() {
        assertEquals("-12 dB", formatEqGainDb(-40f))
        assertEquals("12 dB", formatEqGainDb(99f))
        assertEquals("0 dB", formatEqGainDb(Float.NaN))
        assertEquals("0 dB", formatEqGainDb(Float.POSITIVE_INFINITY))
        assertEquals("0 dB", formatEqGainDb(Float.NEGATIVE_INFINITY))
        assertEquals("3 dB", formatEqGainDb(3.4f))
    }

    @Test
    fun `viewport focus card exposes tag label and focuses pane`() {
        val holder = newHolder()
        holder.bspController.activeViewportPaneIdState.value = null
        rule.setContent {
            KinetixTheme {
                WorkspacePaneContentHost(
                    leaf = WorkspaceBspNode.Leaf("pane-viewport", WorkspacePaneType.VIEWPORT),
                    holder = holder,
                )
            }
        }
        rule.onNodeWithTag("viewport_focus_card").assertExists()
        rule.onNode(hasContentDescription("Focus live viewport")).assertExists()
        rule.onNodeWithTag("viewport_focus_card").performClick()
        rule.waitForIdle()
        assertEquals("pane-viewport", holder.bspController.activeViewportPaneIdState.value)
    }

    @Test
    fun `audio eq strip exposes deterministic tags`() {
        val holder = newHolder()
        rule.setContent { KinetixTheme { AudioEqStrip(holder) } }
        listOf(
            "audio_eq_strip",
            "audio_eq_mute",
            "audio_eq_reset",
            "audio_eq_slider_low",
            "audio_eq_slider_mid",
            "audio_eq_slider_high",
        ).forEach { tag -> rule.onNodeWithTag(tag).assertExists() }
    }

    @Test
    fun `audio eq heading semantics`() {
        val holder = newHolder()
        rule.setContent { KinetixTheme { AudioEqStrip(holder) } }
        rule
            .onNode(
                hasText("EQ") and
                    androidx.compose.ui.test
                        .isHeading(),
            ).assertExists()
    }

    @Test
    fun `audio eq strip renders NaN and infinite states safely`() {
        val holder = newHolder()
        holder.eqLowDbState.value = Float.NaN
        holder.eqMidDbState.value = Float.POSITIVE_INFINITY
        holder.eqHighDbState.value = 99f
        rule.setContent { KinetixTheme { AudioEqStrip(holder) } }
        rule.onAllNodes(hasText("0 dB")).assertCountEquals(2)
        rule.onNodeWithText("12 dB").assertExists()
    }

    @Test
    fun `audio eq strip preserves clearAndSetSemantics`() {
        val holder = newHolder()
        rule.setContent { KinetixTheme { AudioEqStrip(holder) } }
        rule.onNodeWithText("Master").assertDoesNotExist()
        rule.onNodeWithText("Reset EQ").assertDoesNotExist()
        rule.onNodeWithContentDescription("Master audio mute").assertExists()
        rule.onNodeWithContentDescription("Reset EQ").assertExists()
    }

    @Test
    fun `audio eq reset zeroes all bands`() {
        val holder = newHolder()
        holder.eqLowDbState.value = 5f
        holder.eqMidDbState.value = -5f
        holder.eqHighDbState.value = 9f
        rule.setContent { KinetixTheme { AudioEqStrip(holder) } }
        rule.onNodeWithTag("audio_eq_reset").performClick()
        assertEquals(0f, holder.eqLowDbState.value)
        assertEquals(0f, holder.eqMidDbState.value)
        assertEquals(0f, holder.eqHighDbState.value)
    }
}
