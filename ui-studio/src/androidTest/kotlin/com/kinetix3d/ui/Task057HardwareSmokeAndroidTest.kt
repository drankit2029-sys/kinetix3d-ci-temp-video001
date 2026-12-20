package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.ColorPalette
import com.kinetix3d.model.ColorPaletteCodec
import com.kinetix3d.model.ColorPaletteDiagnosticCode
import com.kinetix3d.model.ColorSwatch
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.round

@RunWith(AndroidJUnit4::class)
class Task057HardwareSmokeAndroidTest {
    @get:Rule
    val testWatcher: TestWatcher =
        object : TestWatcher() {
            override fun failed(
                e: Throwable,
                description: Description,
            ) {
                hasFailure = true
            }

            override fun finished(description: Description) {
                pss = maxOf(pss, Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss).coerceAtLeast(1)
                if (pss !in 1 until 389120) hasFailure = true
                val j = JSONObject().put("status", if (hasFailure || verifiedChecks.size < 4) "FAIL" else "PASS")
                j.put("sdk_int", Build.VERSION.SDK_INT).put("pss_mb", round(pss / 1024.0 * 10.0) / 10.0)
                j.put("verified_checks", JSONArray(verifiedChecks.toList()))
                val dir = ctx.filesDir.resolve("wave_057_out").apply { mkdirs() }
                dir.resolve("wave_metrics.json").writeText(j.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun palette_gpl_and_hex_roundtrip() {
        val gpl = "GIMP Palette\nName: Studio\nColumns: 2\n#\n255 0 0\tRed\n0 255 0\tGreen\n"
        val parsedGpl = ColorPaletteCodec.parseGpl(gpl)
        assertTrue(parsedGpl.diagnostics.toString(), parsedGpl.isValid)
        assertEquals(2, parsedGpl.palette.swatches.size)
        assertEquals("Studio", parsedGpl.palette.name)
        assertEquals(0xFFFF0000.toInt(), parsedGpl.palette.swatches[0].argb)
        val reparsedGpl = ColorPaletteCodec.parseGpl(ColorPaletteCodec.exportGpl(parsedGpl.palette))
        assertTrue(reparsedGpl.isValid)
        assertEquals(
            parsedGpl.palette.swatches.map { it.argb to it.name },
            reparsedGpl.palette.swatches.map { it.argb to it.name },
        )

        val hex = "#F00 Red\n#0F08 Semi\n#112233 Blue\n#11223344 Alpha\n"
        val parsedHex = ColorPaletteCodec.parseHexList(hex)
        assertTrue(parsedHex.diagnostics.toString(), parsedHex.isValid)
        assertEquals(4, parsedHex.palette.swatches.size)
        val reparsedHex =
            ColorPaletteCodec.parseHexList(ColorPaletteCodec.exportHexList(parsedHex.palette, includeAlpha = true))
        assertTrue(reparsedHex.isValid)
        assertEquals(
            parsedHex.palette.swatches.map { it.argb to it.name },
            reparsedHex.palette.swatches.map { it.argb to it.name },
        )
        verifiedChecks += "palette_gpl_and_hex_roundtrip"
    }

    @Test
    fun palette_json_strict_and_size_bound() {
        val palette =
            ColorPalette(
                name = "Studio \"A\"\nLine",
                columns = 4,
                swatches =
                    listOf(
                        ColorSwatch(0xFF112233.toInt(), "Bg"),
                        ColorSwatch(0x80112233.toInt(), "Half"),
                    ),
            )
        val json = ColorPaletteCodec.exportJson(palette)
        val parsed = ColorPaletteCodec.parseJson(json)
        assertTrue(parsed.diagnostics.toString(), parsed.isValid)
        assertEquals(palette.name, parsed.palette.name)
        assertEquals(palette.columns, parsed.palette.columns)
        assertEquals(
            palette.swatches.map { it.argb to it.name },
            parsed.palette.swatches.map { it.argb to it.name },
        )
        val oversized = "{\"swatches\":[]}" + " ".repeat(ColorPaletteCodec.MAX_INPUT_BYTES)
        val tooLarge = ColorPaletteCodec.parseJson(oversized)
        assertFalse(tooLarge.isValid)
        assertEquals(ColorPaletteDiagnosticCode.INPUT_TOO_LARGE, tooLarge.diagnostics.first().code)
        verifiedChecks += "palette_json_strict_and_size_bound"
    }

    @Test
    fun palette_wcag_and_luminance_sort() {
        val black = 0xFF000000.toInt()
        val white = 0xFFFFFFFF.toInt()
        assertEquals(21.0, ColorPaletteCodec.wcagContrastRatio(black, white), 1e-6)
        assertTrue(ColorPaletteCodec.meetsWcagAA(black, white))
        assertTrue(ColorPaletteCodec.meetsWcagAAA(black, white))
        val duplicates =
            ColorPalette(
                swatches =
                    listOf(
                        ColorSwatch(0xFF0000FF.toInt(), "first"),
                        ColorSwatch(0xFF00FF00.toInt(), "middle"),
                        ColorSwatch(0xFF0000FF.toInt(), "last"),
                    ),
            )
        assertEquals(
            listOf("first", "middle"),
            ColorPaletteCodec.deduplicate(duplicates).swatches.map { it.name },
        )
        val sorted =
            ColorPaletteCodec.sortByLuminance(
                ColorPalette(swatches = listOf(ColorSwatch(white), ColorSwatch(black))),
            )
        assertEquals(black, sorted.swatches.first().argb)
        verifiedChecks += "palette_wcag_and_luminance_sort"
    }

    @Test
    fun hw_smoke_pss_within_budget() {
        val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        assertTrue(info.totalPss in 1 until 389120)
        assertTrue(Build.VERSION.SDK_INT >= 26)
        verifiedChecks += "hw_smoke_pss_within_budget"
    }

    private companion object {
        private var pss = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
