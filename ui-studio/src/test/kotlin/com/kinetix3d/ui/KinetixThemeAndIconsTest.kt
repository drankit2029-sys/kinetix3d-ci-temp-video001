package com.kinetix3d.ui

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.theme.CinemaTungstenPalette
import com.kinetix3d.ui.theme.GraphiteMonoPalette
import com.kinetix3d.ui.theme.ObsidianProPalette
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.sanitizeTelemetryDisplayName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KinetixThemeAndIconsTest {
    @Test
    fun `all 23 custom studio icons instantiate with 24dp viewport`() {
        val icons: List<ImageVector> =
            listOf(
                StudioIcons.Pause,
                StudioIcons.VolumeUp,
                StudioIcons.VolumeOff,
                StudioIcons.Fullscreen,
                StudioIcons.FullscreenExit,
                StudioIcons.ZoomIn,
                StudioIcons.ZoomOut,
                StudioIcons.FitScreen,
                StudioIcons.Scissors,
                StudioIcons.DetachAudio,
                StudioIcons.MarkerFlag,
                StudioIcons.Undo,
                StudioIcons.Redo,
                StudioIcons.TrimIn,
                StudioIcons.TrimOut,
                StudioIcons.Layers,
                StudioIcons.Sliders,
                StudioIcons.Filmstrip,
                StudioIcons.ExportShare,
                StudioIcons.CpuChip,
                StudioIcons.SkipPrevious,
                StudioIcons.SkipNext,
                StudioIcons.ChevronDown,
            )
        assertEquals(23, icons.size)
        icons.forEach { icon ->
            assertEquals(24f, icon.viewportWidth, 0.01f)
            assertEquals(24f, icon.viewportHeight, 0.01f)
            assertEquals(24.dp, icon.defaultWidth)
            assertEquals(24.dp, icon.defaultHeight)
            assertTrue("icon ${icon.name} should have a name", icon.name.isNotBlank())
        }
    }

    @Test
    fun `all 3 curated theme palettes expose non transparent tokens`() {
        val palettes = listOf(ObsidianProPalette, GraphiteMonoPalette, CinemaTungstenPalette)
        palettes.forEach { palette ->
            val colors =
                listOf(
                    palette.canvas,
                    palette.surfaceChrome,
                    palette.surfaceElevated,
                    palette.surfaceControl,
                    palette.dividerHairline,
                    palette.accentPrimary,
                    palette.onAccent,
                    palette.semanticWarn,
                    palette.semanticDanger,
                    palette.inkPrimary,
                    palette.inkSecondary,
                    palette.inkMuted,
                )
            colors.forEach { c ->
                assertTrue("${palette.id} alpha must be non-zero", c.alpha > 0f)
            }
            // basic contrast sanity: canvas is dark, ink is light
            assertTrue("${palette.id} ink must be lighter than canvas", palette.inkPrimary.red > palette.canvas.red)
            assertTrue("${palette.id} accent must be opaque", palette.accentPrimary.alpha == 1f)
        }
    }

    @Test
    fun `studio window layout touch target floors pass across all 4 modes`() {
        val cases =
            listOf(
                Triple(StudioLayoutMode.COMPACT_LANDSCAPE, 360, 32f),
                Triple(StudioLayoutMode.COMPACT_PORTRAIT, 800, 44f),
                Triple(StudioLayoutMode.MEDIUM_FOLDABLE, 841, 44f),
                Triple(StudioLayoutMode.EXPANDED_DESKTOP, 800, 44f),
            )
        cases.forEach { (mode, heightDp, expectedMin) ->
            val metrics = studioLayoutMetrics(mode, heightDp)
            assertTrue("min touch target >= 24dp for $mode", metrics.minTouchTarget.value >= 24f)
            assertEquals("expected min touch for $mode", expectedMin, metrics.minTouchTarget.value, 0.01f)
        }
        // compact landscape is the only 32dp mode
        val compact = studioLayoutMetrics(StudioLayoutMode.COMPACT_LANDSCAPE, 360)
        assertTrue(compact.minTouchTarget.value >= 32f)
    }

    @Test
    fun `sanitizeTelemetryDisplayName strips raw sha256 hash and preserves human names`() {
        assertEquals(
            "Clip",
            sanitizeTelemetryDisplayName("b600de9382b873f506abcdef1234567890abcd_720p_30fps.mp4"),
        )
        assertEquals("4k30_cfr", sanitizeTelemetryDisplayName("4k30_cfr.mp4"))
        assertEquals("Procedural", sanitizeTelemetryDisplayName("Procedural"))
        assertEquals("Clip", sanitizeTelemetryDisplayName("   .mp4  "))
    }

    @Test
    fun `compact portrait bottom dock has 5 actions and 44dp touch target floor`() {
        assertEquals(5, COMPACT_PORTRAIT_DOCK_ACTION_COUNT)
        val portrait = studioLayoutMetrics(StudioLayoutMode.COMPACT_PORTRAIT, 800)
        assertTrue(portrait.minTouchTarget.value >= 44f)
    }
}
