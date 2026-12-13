package com.kinetix3d.ui

import com.kinetix3d.ui.workspace.WorkspacePaneType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TASK-012D WS-E: pure-JVM coverage for the 8-pane BSP content dispatcher
 * mapping helpers ([contentKindFor], [clampEqGainDb], [clampStage3dGlslTab]).
 */
class WorkspacePaneContentMappingTest {
    @Test
    fun `all eight pane types map exhaustively to a content kind`() {
        assertEquals(8, WorkspacePaneType.entries.size)
        val kinds =
            WorkspacePaneType.entries.map { type ->
                contentKindFor(type = type, portrait = false, isActiveViewport = true)
            }
        assertEquals(8, kinds.size)
        // Every canonical pane type resolves deterministically and re-resolves identically.
        WorkspacePaneType.entries.forEachIndexed { index, type ->
            assertEquals(
                kinds[index],
                contentKindFor(type = type, portrait = false, isActiveViewport = true),
            )
        }
    }

    @Test
    fun `viewport binding switches between live preview and focus card`() {
        assertEquals(
            WorkspacePaneContentKind.PREVIEW,
            contentKindFor(WorkspacePaneType.VIEWPORT, portrait = true, isActiveViewport = true),
        )
        assertEquals(
            WorkspacePaneContentKind.PREVIEW_FOCUS_CARD,
            contentKindFor(WorkspacePaneType.VIEWPORT, portrait = true, isActiveViewport = false),
        )
        // Portrait vs wide desktop shells keep the same viewport binding.
        assertEquals(
            WorkspacePaneContentKind.PREVIEW_FOCUS_CARD,
            contentKindFor(WorkspacePaneType.VIEWPORT, portrait = false, isActiveViewport = false),
        )
    }

    @Test
    fun `timeline maps to the portrait deck or the wide panel`() {
        assertEquals(
            WorkspacePaneContentKind.TIMELINE_PORTRAIT,
            contentKindFor(WorkspacePaneType.TIMELINE, portrait = true),
        )
        assertEquals(
            WorkspacePaneContentKind.TIMELINE_WIDE,
            contentKindFor(WorkspacePaneType.TIMELINE, portrait = false),
        )
    }

    @Test
    fun `inspector media node curve audio and stage panes map one to one`() {
        val expected =
            mapOf(
                WorkspacePaneType.INSPECTOR_FX to WorkspacePaneContentKind.INSPECTOR_FX,
                WorkspacePaneType.MEDIA_POOL to WorkspacePaneContentKind.MEDIA_POOL,
                WorkspacePaneType.NODE_STUDIO to WorkspacePaneContentKind.NODE_STUDIO,
                WorkspacePaneType.CURVE_EDITOR to WorkspacePaneContentKind.CURVE_EDITOR,
                WorkspacePaneType.AUDIO_MIXER to WorkspacePaneContentKind.AUDIO_MIXER,
                WorkspacePaneType.STAGE_3D_GLSL to WorkspacePaneContentKind.STAGE_3D_GLSL,
            )
        expected.forEach { (type, kind) ->
            assertEquals(kind, contentKindFor(type, portrait = true))
            assertEquals(kind, contentKindFor(type, portrait = false))
        }
        // The six non-viewport/timeline kinds stay mutually distinct.
        assertEquals(6, expected.values.toSet().size)
    }

    @Test
    fun `eq gains clamp to the twelve decibel window`() {
        assertEquals(-12f, clampEqGainDb(-40f), 0f)
        assertEquals(-12f, clampEqGainDb(-12f), 0f)
        assertEquals(0f, clampEqGainDb(0f), 0f)
        assertEquals(6.5f, clampEqGainDb(6.5f), 0f)
        assertEquals(12f, clampEqGainDb(12f), 0f)
        assertEquals(12f, clampEqGainDb(99f), 0f)
    }

    @Test
    fun `eq reset to neutral zero is inside the window and non finite gains are rejected`() {
        // "Reset EQ" sets all three bands to 0f: the neutral value must survive clamping.
        listOf(0f, 0f, 0f).forEach { reset ->
            assertEquals(0f, clampEqGainDb(reset), 0f)
        }
        assertEquals(0f, clampEqGainDb(Float.NaN), 0f)
        assertEquals(0f, clampEqGainDb(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, clampEqGainDb(Float.NEGATIVE_INFINITY), 0f)
    }

    @Test
    fun `stage 3d glsl tab index clamps to the three segment bar`() {
        assertEquals(0, clampStage3dGlslTab(-3))
        assertEquals(0, clampStage3dGlslTab(0))
        assertEquals(1, clampStage3dGlslTab(1))
        assertEquals(2, clampStage3dGlslTab(2))
        assertEquals(2, clampStage3dGlslTab(9))
    }

    @Test
    fun `pane types expose canonical short labels and display titles`() {
        val titles = WorkspacePaneType.entries.map { it.displayTitle }
        val labels = WorkspacePaneType.entries.map { it.shortLabel }
        assertEquals(8, titles.toSet().size)
        assertEquals(8, labels.toSet().size)
        assertTrue(titles.all { it.isNotBlank() })
        assertTrue(labels.all { it.isNotBlank() && ' ' !in it })
        assertEquals("Live Viewport", WorkspacePaneType.VIEWPORT.displayTitle)
        assertEquals("Inspector & FX", WorkspacePaneType.INSPECTOR_FX.displayTitle)
        assertEquals("Audio Mixer", WorkspacePaneType.AUDIO_MIXER.displayTitle)
        assertEquals("3D Stage & GLSL", WorkspacePaneType.STAGE_3D_GLSL.displayTitle)
        assertEquals("Viewport", WorkspacePaneType.VIEWPORT.shortLabel)
        assertEquals("3D/GLSL", WorkspacePaneType.STAGE_3D_GLSL.shortLabel)
        assertNotEquals(
            WorkspacePaneType.TIMELINE.displayTitle,
            WorkspacePaneType.CURVE_EDITOR.displayTitle,
        )
    }
}
