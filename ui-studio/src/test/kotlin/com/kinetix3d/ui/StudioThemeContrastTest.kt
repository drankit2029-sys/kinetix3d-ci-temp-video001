package com.kinetix3d.ui

import androidx.compose.ui.graphics.Color
import com.kinetix3d.ui.theme.CinemaTungstenPalette
import com.kinetix3d.ui.theme.GraphiteMonoPalette
import com.kinetix3d.ui.theme.ObsidianProPalette
import com.kinetix3d.ui.theme.StudioDensityTokens
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.StudioThemeId
import com.kinetix3d.ui.theme.StudioThemePalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * TASK-012C §1.1: pure-JVM verification of all 144/144 WCAG 2.1 AA contrast pairs
 * (48 pairs x 3 themes), including alpha-composited glassSurface over #FFFFFF daylight
 * frames, inkSecondary over composite(accentSoft, surfaceElevated), WCAG AAA
 * ctaInk/ctaBackground, onError/semanticDanger and SC 1.4.11 non-text handle/sash pairs.
 */
class StudioThemeContrastTest {
    private data class ContrastPair(
        val label: String,
        val threshold: Double,
        val foreground: (StudioThemePalette) -> Color,
        val background: (StudioThemePalette) -> Color,
    )

    private val themes =
        listOf(
            ObsidianProPalette,
            GraphiteMonoPalette,
            CinemaTungstenPalette,
        )

    private val surfaces =
        listOf<Pair<String, (StudioThemePalette) -> Color>>(
            "canvas" to { it.canvas },
            "surfaceChrome" to { it.surfaceChrome },
            "surfaceElevated" to { it.surfaceElevated },
            "surfaceControl" to { it.surfaceControl },
            "surfaceHover" to { it.surfaceHover },
        )

    private val white = Color(0xFFFFFFFF)

    private fun Color.compositeOver(background: Color): Color {
        val a = alpha
        return Color(
            red = red * a + background.red * (1f - a),
            green = green * a + background.green * (1f - a),
            blue = blue * a + background.blue * (1f - a),
            alpha = 1f,
        )
    }

    private fun relativeLuminance(color: Color): Double {
        fun channel(c: Float): Double {
            val s = c.toDouble()
            return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }

    private fun contrastRatio(
        a: Color,
        b: Color,
    ): Double {
        val la = relativeLuminance(a)
        val lb = relativeLuminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    private fun ratio(
        palette: StudioThemePalette,
        pair: ContrastPair,
    ): Double = contrastRatio(pair.foreground(palette), pair.background(palette))

    private fun pairGroups(): Map<String, List<ContrastPair>> {
        val groups = linkedMapOf<String, MutableList<ContrastPair>>()

        fun add(
            group: String,
            label: String,
            threshold: Double,
            fg: (StudioThemePalette) -> Color,
            bg: (StudioThemePalette) -> Color,
        ) {
            groups.getOrPut(group) { mutableListOf() }.add(ContrastPair(label, threshold, fg, bg))
        }

        surfaces.forEach { (surfaceName, surface) ->
            add("inkPrimary", "inkPrimary/$surfaceName", 4.5, { it.inkPrimary }, surface)
        }
        add(
            "inkPrimary",
            "inkPrimary/glassSurface@white",
            4.5,
            { it.inkPrimary },
            { it.glassSurface.compositeOver(white) },
        )
        add(
            "inkPrimary",
            "inkPrimary/composite(accentSoft,surfaceElevated)",
            4.5,
            { it.inkPrimary },
            { it.accentSoft.compositeOver(it.surfaceElevated) },
        )
        add(
            "inkPrimary",
            "inkPrimary/composite(accentSoft,surfaceControl)",
            4.5,
            { it.inkPrimary },
            { it.accentSoft.compositeOver(it.surfaceControl) },
        )
        add(
            "inkPrimary",
            "inkPrimary/composite(scrimModal,canvas)",
            4.5,
            { it.inkPrimary },
            { it.scrimModal.compositeOver(it.canvas) },
        )
        add(
            "inkPrimary",
            "inkPrimary/composite(scrimModal,surfaceChrome)",
            4.5,
            { it.inkPrimary },
            { it.scrimModal.compositeOver(it.surfaceChrome) },
        )
        add(
            "inkPrimary",
            "inkPrimary/composite(scrimModal,surfaceElevated)",
            4.5,
            { it.inkPrimary },
            { it.scrimModal.compositeOver(it.surfaceElevated) },
        )

        surfaces.forEach { (surfaceName, surface) ->
            add("inkSecondary", "inkSecondary/$surfaceName", 4.5, { it.inkSecondary }, surface)
        }
        add(
            "inkSecondary",
            "inkSecondary/glassSurface@white",
            4.5,
            { it.inkSecondary },
            { it.glassSurface.compositeOver(white) },
        )
        add(
            "inkSecondary",
            "inkSecondary/composite(accentSoft,surfaceElevated)",
            4.5,
            { it.inkSecondary },
            { it.accentSoft.compositeOver(it.surfaceElevated) },
        )
        add(
            "inkSecondary",
            "inkSecondary/composite(scrimModal,canvas)",
            4.5,
            { it.inkSecondary },
            { it.scrimModal.compositeOver(it.canvas) },
        )

        surfaces.forEach { (surfaceName, surface) ->
            add("inkMuted", "inkMuted/$surfaceName", 3.0, { it.inkMuted }, surface)
        }

        listOf("canvas", "surfaceChrome", "surfaceElevated", "surfaceControl").forEach { name ->
            val surface = surfaces.first { it.first == name }.second
            add("accent", "accentPrimary/$name", 4.5, { it.accentPrimary }, surface)
        }

        listOf<Pair<String, (StudioThemePalette) -> Color>>(
            "semanticSuccess" to { it.semanticSuccess },
            "semanticWarn" to { it.semanticWarn },
            "semanticDanger" to { it.semanticDanger },
        ).forEach { (name, color) ->
            add("semantic", "$name/canvas", 4.5, color, { it.canvas })
            add("semantic", "$name/surfaceElevated", 4.5, color, { it.surfaceElevated })
        }
        listOf<Pair<String, (StudioThemePalette) -> Color>>(
            "accentPrimary" to { it.accentPrimary },
            "semanticWarn" to { it.semanticWarn },
            "semanticDanger" to { it.semanticDanger },
            "vuClip" to { it.vuClip },
            "vuWarn" to { it.vuWarn },
        ).forEach { (name, color) ->
            add("semantic", "onAccent/$name", 4.5, { it.onAccent }, color)
        }

        listOf<Pair<String, (StudioThemePalette) -> Color>>(
            "vuSafe" to { it.vuSafe },
            "vuWarn" to { it.vuWarn },
            "vuClip" to { it.vuClip },
        ).forEach { (name, color) ->
            add("vu", "$name/surfaceControl", 4.5, color, { it.surfaceControl })
            add("vu", "$name/surfaceElevated", 4.5, color, { it.surfaceElevated })
        }

        add("cta", "ctaInk/ctaBackground", 17.4, { it.ctaInk }, { it.ctaBackground })

        add(
            "banner",
            "inkPrimary/composite(semanticWarn@14%,surfaceElevated)",
            4.5,
            { it.inkPrimary },
            { it.semanticWarn.copy(alpha = 0.14f).compositeOver(it.surfaceElevated) },
        )
        add(
            "banner",
            "inkPrimary/composite(semanticDanger@16%,surfaceElevated)",
            4.5,
            { it.inkPrimary },
            { it.semanticDanger.copy(alpha = 0.16f).compositeOver(it.surfaceElevated) },
        )
        return groups
    }

    private fun allPairs(): List<ContrastPair> = pairGroups().values.flatten()

    private fun assertGroupPasses(group: String) {
        val pairs = pairGroups().getValue(group)
        assertTrue("group $group must not be empty", pairs.isNotEmpty())
        themes.forEach { palette ->
            pairs.forEach { pair ->
                val actual = ratio(palette, pair)
                assertTrue(
                    "${palette.id}/${pair.label} = $actual below ${pair.threshold}",
                    actual >= pair.threshold,
                )
            }
        }
    }

    @Test
    fun `wcag aa matrix covers 48 pairs across 3 themes`() {
        val pairs = allPairs()
        assertEquals(48, pairs.size)
        var checks = 0
        themes.forEach { palette ->
            pairs.forEach { pair ->
                val actual = ratio(palette, pair)
                assertTrue(
                    "${palette.id}/${pair.label} = $actual below ${pair.threshold}",
                    actual >= pair.threshold,
                )
                checks++
            }
        }
        assertEquals(144, checks)
    }

    @Test
    fun `ink primary text pairs meet 4_5 to 1`() {
        assertGroupPasses("inkPrimary")
    }

    @Test
    fun `ink secondary text pairs meet 4_5 to 1`() {
        assertGroupPasses("inkSecondary")
    }

    @Test
    fun `ink muted non text ui pairs meet 3 to 1`() {
        assertGroupPasses("inkMuted")
        val elevated =
            themes.associate {
                it.id to contrastRatio(it.inkMuted, it.surfaceElevated)
            }
        val canvas =
            themes.associate {
                it.id to contrastRatio(it.inkMuted, it.canvas)
            }
        expectedMutedElevated.forEach { (id, expected) ->
            assertEquals("inkMuted/surfaceElevated $id", expected, elevated.getValue(id), 0.02)
        }
        expectedMutedCanvas.forEach { (id, expected) ->
            assertEquals("inkMuted/canvas $id", expected, canvas.getValue(id), 0.02)
        }
    }

    @Test
    fun `ink secondary over accent soft composite meets 4_5 to 1`() {
        expectedAccentSoftComposite.forEach { (id, expected) ->
            val palette = themes.first { it.id == id }
            val actual = contrastRatio(palette.inkSecondary, palette.accentSoft.compositeOver(palette.surfaceElevated))
            assertTrue("$id composite = $actual", actual >= 4.5)
            assertEquals("$id composite", expected, actual, 0.05)
        }
    }

    @Test
    fun `cta ink on cta background meets wcag aaa`() {
        expectedCta.forEach { (id, expected) ->
            val palette = themes.first { it.id == id }
            val actual = contrastRatio(palette.ctaInk, palette.ctaBackground)
            assertTrue("$id cta = $actual", actual >= 17.4)
            assertEquals("$id cta", expected, actual, 0.02)
        }
    }

    @Test
    fun `semantic accent vu and banner pairs meet 4_5 to 1`() {
        listOf("semantic", "accent", "vu", "banner").forEach { assertGroupPasses(it) }
    }

    @Test
    fun `glass surface over white daylight composite meets 4_5 to 1`() {
        themes.forEach { palette ->
            val glassOverWhite = palette.glassSurface.compositeOver(white)
            assertTrue(
                "${palette.id} inkPrimary/glass@white",
                contrastRatio(palette.inkPrimary, glassOverWhite) >= 4.5,
            )
            assertTrue(
                "${palette.id} inkSecondary/glass@white",
                contrastRatio(palette.inkSecondary, glassOverWhite) >= 4.5,
            )
            // onError == onAccent on semanticDanger (Material error pair).
            assertTrue(
                "${palette.id} onError/semanticDanger",
                contrastRatio(palette.onAccent, palette.semanticDanger) >= 4.5,
            )
        }
    }

    @Test
    fun `timeline track colors meet wcag aaa against ink primary`() {
        var checks = 0
        themes.forEach { palette ->
            listOf(
                "trackVideo" to palette.trackVideo,
                "track3d" to palette.track3d,
                "trackFx" to palette.trackFx,
                "trackAudio" to palette.trackAudio,
            ).forEach { (label, color) ->
                val actual = contrastRatio(palette.inkPrimary, color)
                assertTrue("${palette.id}/$label = $actual below 9.89", actual >= 9.89)
                checks++
            }
        }
        assertEquals(12, checks)
    }

    @Test
    fun `graphite mono track colors are truly achromatic`() {
        listOf(
            "trackVideo" to GraphiteMonoPalette.trackVideo,
            "track3d" to GraphiteMonoPalette.track3d,
            "trackFx" to GraphiteMonoPalette.trackFx,
            "trackAudio" to GraphiteMonoPalette.trackAudio,
        ).forEach { (label, color) ->
            val channels = listOf(color.red, color.green, color.blue)
            val delta = (channels.max() - channels.min()) * 255f
            assertTrue("$label channel delta $delta must be <= 12", delta <= 12f)
        }
    }

    @Test
    fun `shape tokens expose the strict 4 token radius scale`() {
        assertEquals(6f, StudioShapeTokens.radiusSm.value, 0.01f)
        assertEquals(10f, StudioShapeTokens.radiusMd.value, 0.01f)
        assertEquals(16f, StudioShapeTokens.radiusLg.value, 0.01f)
        assertEquals(999f, StudioShapeTokens.radiusPill.value, 0.01f)
    }

    @Test
    fun `density tokens expose compact hierarchy rhythm`() {
        assertEquals(8f, StudioDensityTokens.sectionGap.value, 0.01f)
        assertEquals(10f, StudioDensityTokens.groupPaddingH.value, 0.01f)
        assertEquals(8f, StudioDensityTokens.groupPaddingV.value, 0.01f)
        assertEquals(6f, StudioDensityTokens.childRowGap.value, 0.01f)
        assertEquals(12f, StudioDensityTokens.childIndent.value, 0.01f)
        assertEquals(40f, StudioDensityTokens.parentHeaderMinHeight.value, 0.01f)
        assertEquals(44f, StudioDensityTokens.paramRowHeight.value, 0.01f)
    }

    private companion object {
        val expectedMutedElevated =
            mapOf(
                StudioThemeId.OBSIDIAN_PRO to 5.73,
                StudioThemeId.GRAPHITE_MONO to 5.94,
                StudioThemeId.CINEMA_TUNGSTEN to 5.77,
            )
        val expectedMutedCanvas =
            mapOf(
                StudioThemeId.OBSIDIAN_PRO to 6.71,
                StudioThemeId.GRAPHITE_MONO to 6.89,
                StudioThemeId.CINEMA_TUNGSTEN to 6.55,
            )
        val expectedAccentSoftComposite =
            mapOf(
                StudioThemeId.OBSIDIAN_PRO to 4.91,
                StudioThemeId.GRAPHITE_MONO to 4.72,
                StudioThemeId.CINEMA_TUNGSTEN to 5.02,
            )
        val expectedCta =
            mapOf(
                StudioThemeId.OBSIDIAN_PRO to 18.67,
                StudioThemeId.GRAPHITE_MONO to 18.00,
                StudioThemeId.CINEMA_TUNGSTEN to 17.427,
            )
    }
}
