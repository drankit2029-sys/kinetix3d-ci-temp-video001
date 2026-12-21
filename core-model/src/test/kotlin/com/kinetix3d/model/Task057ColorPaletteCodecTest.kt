/*
 * Kinetix3D Studio - core-model
 * TASK-057 WS-1: pure-JVM tests for ColorPaletteCodec (JUnit5 + kotlin.test).
 */

package com.kinetix3d.model

import org.junit.jupiter.api.Test
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Task057ColorPaletteCodecTest {
    private fun codes(result: ColorPaletteParseResult): List<ColorPaletteDiagnosticCode> =
        result.diagnostics.map { it.code }

    private fun firstCode(result: ColorPaletteParseResult): ColorPaletteDiagnosticCode? =
        result.diagnostics.firstOrNull()?.code

    @Test
    fun `empty and whitespace-only input is fatal across all parsers`() {
        listOf("", "   ", "\t\n").forEach { input ->
            listOf(
                ColorPaletteCodec.parseGpl(input),
                ColorPaletteCodec.parseHexList(input),
                ColorPaletteCodec.parseJson(input),
            ).forEach { result ->
                assertEquals(ColorPaletteDiagnosticCode.EMPTY_INPUT, firstCode(result))
                assertFalse(result.isValid)
            }
        }
    }

    @Test
    fun `oversized ASCII input is rejected by all parsers`() {
        val oversized = "x".repeat(ColorPaletteCodec.MAX_INPUT_BYTES + 1)
        listOf(
            ColorPaletteCodec.parseGpl(oversized),
            ColorPaletteCodec.parseHexList(oversized),
            ColorPaletteCodec.parseJson(oversized),
        ).forEach { result ->
            assertEquals(ColorPaletteDiagnosticCode.INPUT_TOO_LARGE, firstCode(result))
            assertFalse(result.isValid)
        }
    }

    @Test
    fun `oversized multibyte input is rejected while char count stays under the limit`() {
        val accented = "é".repeat(ColorPaletteCodec.MAX_INPUT_BYTES / 2 + 1)
        assertTrue(accented.length < ColorPaletteCodec.MAX_INPUT_BYTES)
        listOf(
            ColorPaletteCodec.parseGpl(accented),
            ColorPaletteCodec.parseHexList(accented),
            ColorPaletteCodec.parseJson(accented),
        ).forEach { result ->
            assertEquals(ColorPaletteDiagnosticCode.INPUT_TOO_LARGE, firstCode(result))
        }
        val emoji = "😀".repeat(ColorPaletteCodec.MAX_INPUT_BYTES / 4 + 1)
        assertTrue(emoji.length < ColorPaletteCodec.MAX_INPUT_BYTES)
        assertEquals(ColorPaletteDiagnosticCode.INPUT_TOO_LARGE, firstCode(ColorPaletteCodec.parseJson(emoji)))
    }

    @Test
    fun `swatch limit boundary is enforced in gpl hex and json`() {
        val gplHeader = "GIMP Palette\n"
        val gplSwatches = (0 until ColorPaletteCodec.MAX_SWATCHES).joinToString("\n") { "1 2 3" }
        assertTrue(ColorPaletteCodec.parseGpl(gplHeader + gplSwatches).isValid)
        val gplOverflow = ColorPaletteCodec.parseGpl(gplHeader + gplSwatches + "\n1 2 3")
        assertEquals(ColorPaletteDiagnosticCode.SWATCH_LIMIT_EXCEEDED, firstCode(gplOverflow))

        val hexSwatches = (0 until ColorPaletteCodec.MAX_SWATCHES).joinToString("\n") { "#010203" }
        assertTrue(ColorPaletteCodec.parseHexList(hexSwatches).isValid)
        val hexOverflow = ColorPaletteCodec.parseHexList(hexSwatches + "\n#010203")
        assertEquals(ColorPaletteDiagnosticCode.SWATCH_LIMIT_EXCEEDED, firstCode(hexOverflow))

        val palette = ColorPalette(swatches = List(ColorPaletteCodec.MAX_SWATCHES) { ColorSwatch(0xFF010203.toInt()) })
        assertTrue(ColorPaletteCodec.parseJson(ColorPaletteCodec.exportJson(palette)).isValid)
        val larger = palette.copy(swatches = palette.swatches + ColorSwatch(0xFF010203.toInt()))
        val jsonOverflow = ColorPaletteCodec.parseJson(ColorPaletteCodec.exportJson(larger))
        assertEquals(ColorPaletteDiagnosticCode.SWATCH_LIMIT_EXCEEDED, firstCode(jsonOverflow))
    }

    @Test
    fun `valid GIMP gpl parses name columns comments and swatches`() {
        val gpl =
            """
            GIMP Palette
            Name: Sunset
            Columns: 4
            # a comment
            255 0 0 Red
            0 128 255
            """.trimIndent()
        val result = ColorPaletteCodec.parseGpl(gpl)
        assertTrue(result.isValid)
        assertTrue(result.diagnostics.isEmpty())
        assertEquals("Sunset", result.palette.name)
        assertEquals(4, result.palette.columns)
        assertEquals(
            listOf(ColorSwatch(0xFFFF0000.toInt(), "Red"), ColorSwatch(0xFF0080FF.toInt(), "")),
            result.palette.swatches,
        )
    }

    @Test
    fun `GIMP gpl without the magic header is invalid`() {
        listOf("Name: X\n255 0 0", "255 0 0\nGIMP Palette").forEach { input ->
            val result = ColorPaletteCodec.parseGpl(input)
            assertEquals(ColorPaletteDiagnosticCode.INVALID_HEADER, firstCode(result))
            assertFalse(result.isValid)
        }
    }

    @Test
    fun `GIMP gpl negative columns clamps to zero with a warning`() {
        val result = ColorPaletteCodec.parseGpl("GIMP Palette\nColumns: -3\n")
        assertTrue(result.isValid)
        assertEquals(0, result.palette.columns)
        assertTrue(codes(result).contains(ColorPaletteDiagnosticCode.NON_STANDARD_COLUMNS_CLAMPED))
        listOf("Columns: abc", "Columns: 999999999999", "Columns:").forEach { line ->
            val clamped = ColorPaletteCodec.parseGpl("GIMP Palette\n$line\n255 0 0")
            assertEquals(0, clamped.palette.columns)
            assertTrue(codes(clamped).contains(ColorPaletteDiagnosticCode.NON_STANDARD_COLUMNS_CLAMPED))
        }
    }

    @Test
    fun `GIMP gpl channel out of range is fatal`() {
        listOf("256 0 0", "-1 0 0", "999999999999 0 0").forEach { line ->
            val result = ColorPaletteCodec.parseGpl("GIMP Palette\n$line")
            assertEquals(ColorPaletteDiagnosticCode.CHANNEL_OUT_OF_RANGE, firstCode(result))
            assertFalse(result.isValid)
        }
    }

    @Test
    fun `GIMP gpl malformed color lines are fatal`() {
        listOf("10 20", "a b c", "+10 0 0", "12.5 0 0 Bad:Color").forEach { line ->
            val result = ColorPaletteCodec.parseGpl("GIMP Palette\n$line")
            assertEquals(ColorPaletteDiagnosticCode.MALFORMED_COLOR_LINE, firstCode(result))
            assertFalse(result.isValid)
        }
    }

    @Test
    fun `GIMP gpl export round-trips and sanitizes names`() {
        val palette =
            ColorPalette(
                name = "Round Trip",
                columns = 3,
                swatches =
                    listOf(
                        ColorSwatch(0xFFFF0000.toInt(), "Red"),
                        ColorSwatch(0xFF00FF00.toInt(), "Line\nBreak"),
                    ),
            )
        val exported = ColorPaletteCodec.exportGpl(palette)
        assertFalse(exported.contains("\r"))
        val reparsed = ColorPaletteCodec.parseGpl(exported)
        assertTrue(reparsed.isValid)
        assertEquals("Round Trip", reparsed.palette.name)
        assertEquals(3, reparsed.palette.columns)
        assertEquals(listOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt()), reparsed.palette.swatches.map { it.argb })
        assertEquals(listOf("Red", "Line Break"), reparsed.palette.swatches.map { it.name })
    }

    @Test
    fun `hex list parses all CSS lengths with names`() {
        val result = ColorPaletteCodec.parseHexList("#F0A\n#F0A8\n#FF0000\n#FF000080 Red")
        assertTrue(result.isValid)
        assertEquals(
            listOf(0xFFFF00AA.toInt(), 0x88FF00AA.toInt(), 0xFFFF0000.toInt(), 0x80FF0000.toInt()),
            result.palette.swatches.map { it.argb },
        )
        assertEquals(
            "Red",
            result.palette.swatches
                .last()
                .name,
        )
        assertEquals("Hex Palette", result.palette.name)
    }

    @Test
    fun `hex list accepts space tab and comma delimiters`() {
        val result = ColorPaletteCodec.parseHexList("#FF0000 Red\n#00FF00\tGreen\n#0000FF,Blue")
        assertEquals(listOf("Red", "Green", "Blue"), result.palette.swatches.map { it.name })
    }

    @Test
    fun `hex list rejects invalid tokens`() {
        listOf("#12", "#ZZZZZZ", "112233").forEach { token ->
            val result = ColorPaletteCodec.parseHexList(token)
            assertEquals(ColorPaletteDiagnosticCode.INVALID_HEX_COLOR, firstCode(result))
            assertFalse(result.isValid)
        }
    }

    @Test
    fun `hex list ignores blank lines and comments`() {
        val input = "// comment\n; another\n#\n# spaced comment\n\n#FF0000 Red\n"
        val result = ColorPaletteCodec.parseHexList(input)
        assertTrue(result.isValid)
        assertEquals(1, result.palette.swatches.size)
        assertEquals(
            "Red",
            result.palette.swatches
                .single()
                .name,
        )
        assertEquals(1, codes(result).count { it == ColorPaletteDiagnosticCode.EMPTY_LINE_SKIPPED })
    }

    @Test
    fun `hex list export round-trips ARGB values and names`() {
        val palette =
            ColorPalette(
                swatches =
                    listOf(
                        ColorSwatch(0xFFFF0000.toInt(), "Red"),
                        ColorSwatch(0x8000FF00.toInt(), "Green"),
                        ColorSwatch(0xFF0000FF.toInt(), ""),
                    ),
            )
        val reparsed = ColorPaletteCodec.parseHexList(ColorPaletteCodec.exportHexList(palette))
        assertTrue(reparsed.isValid)
        assertEquals(palette.swatches.map { it.argb }, reparsed.palette.swatches.map { it.argb })
        assertEquals(palette.swatches.map { it.name }, reparsed.palette.swatches.map { it.name })
    }

    @Test
    fun `strict JSON parses a valid palette and round-trips`() {
        val json =
            """{"name":"Studio","columns":4,"swatches":[{"argb":"#FF112233","name":"Bg"},{"argb":"#00FF0000"}]}"""
        val result = ColorPaletteCodec.parseJson(json)
        assertTrue(result.isValid)
        assertEquals("Studio", result.palette.name)
        assertEquals(4, result.palette.columns)
        assertEquals(0xFF112233.toInt(), result.palette.swatches[0].argb)
        assertEquals("Bg", result.palette.swatches[0].name)
        assertEquals(0x00FF0000, result.palette.swatches[1].argb)
        assertEquals("", result.palette.swatches[1].name)
        assertEquals(result.palette, ColorPaletteCodec.parseJson(ColorPaletteCodec.exportJson(result.palette)).palette)
        assertEquals(ColorPalette(), ColorPaletteCodec.parseJson("""{"swatches":[]}""").palette)
    }

    @Test
    fun `strict JSON escapes and unescapes names`() {
        val tricky = "He said \"hi\"\\path\tTab\nNew\u0001 é 😀"
        val palette = ColorPalette(name = tricky, swatches = listOf(ColorSwatch(0xFF102030.toInt(), tricky)))
        val reparsed = ColorPaletteCodec.parseJson(ColorPaletteCodec.exportJson(palette))
        assertTrue(reparsed.isValid)
        assertEquals(tricky, reparsed.palette.name)
        assertEquals(
            tricky,
            reparsed.palette.swatches
                .single()
                .name,
        )
        assertEquals("aAb", ColorPaletteCodec.parseJson("{\"name\":\"a\\u0041b\",\"swatches\":[]}").palette.name)
        val emojiJson = "{\"name\":\"\\uD83D\\uDE00\",\"swatches\":[]}"
        assertEquals("😀", ColorPaletteCodec.parseJson(emojiJson).palette.name)
    }

    @Test
    fun `strict JSON rejects trailing commas unquoted keys and trailing garbage`() {
        listOf(
            """{"swatches":[],}""",
            """{swatches:[]}""",
            """{"swatches":[]} garbage""",
            """{"swatches":[,]}""",
        ).forEach { input ->
            val result = ColorPaletteCodec.parseJson(input)
            assertEquals(ColorPaletteDiagnosticCode.MALFORMED_JSON, firstCode(result), input)
            assertFalse(result.isValid)
        }
    }

    @Test
    fun `strict JSON rejects missing swatches and wrong field types`() {
        listOf(
            "{}",
            """{"swatches":"nope"}""",
            """{"name":null,"swatches":[]}""",
            """{"columns":null,"swatches":[]}""",
            """{"swatches":[{"argb":123}]}""",
            """{"swatches":[{"name":"x"}]}""",
            """{"swatches":[],"extra":1}""",
            """{"swatches":[{"argb":"#FF112233","extra":1}]}""",
        ).forEach { input ->
            val result = ColorPaletteCodec.parseJson(input)
            assertEquals(ColorPaletteDiagnosticCode.INVALID_JSON_SCHEMA, firstCode(result), input)
            assertFalse(result.isValid)
        }
    }

    @Test
    fun `strict JSON rejects nesting deeper than the depth cap`() {
        val nestedArrays = "[".repeat(17) + "1" + "]".repeat(17)
        assertEquals(ColorPaletteDiagnosticCode.MALFORMED_JSON, firstCode(ColorPaletteCodec.parseJson(nestedArrays)))
        val nestedObjects = "{\"a\":".repeat(17) + "1" + "}".repeat(17)
        assertEquals(ColorPaletteDiagnosticCode.MALFORMED_JSON, firstCode(ColorPaletteCodec.parseJson(nestedObjects)))
    }

    @Test
    fun `deduplicate keeps the first or the last occurrence`() {
        val palette =
            ColorPalette(
                swatches =
                    listOf(
                        ColorSwatch(0xFFFF0000.toInt(), "first"),
                        ColorSwatch(0xFF00FF00.toInt(), "green"),
                        ColorSwatch(0xFFFF0000.toInt(), "second"),
                    ),
            )
        assertEquals(listOf("first", "green"), ColorPaletteCodec.deduplicate(palette).swatches.map { it.name })
        val lastKept = ColorPaletteCodec.deduplicate(palette, preserveFirst = false)
        assertEquals(listOf("green", "second"), lastKept.swatches.map { it.name })
    }

    @Test
    fun `sortByLuminance orders dark to light and reverses stably`() {
        val palette =
            ColorPalette(
                swatches =
                    listOf(
                        ColorSwatch(0xFFFFFFFF.toInt(), "white"),
                        ColorSwatch(0xFF404040.toInt(), "dark"),
                        ColorSwatch(0xFF000000.toInt(), "black"),
                        ColorSwatch(0xFFC0C0C0.toInt(), "light"),
                    ),
            )
        assertEquals(
            listOf("black", "dark", "light", "white"),
            ColorPaletteCodec.sortByLuminance(palette).swatches.map { it.name },
        )
        assertEquals(
            listOf("white", "light", "dark", "black"),
            ColorPaletteCodec.sortByLuminance(palette, ascending = false).swatches.map { it.name },
        )
        val ties =
            ColorPalette(
                swatches =
                    listOf(
                        ColorSwatch(0xFFFFFFFF.toInt(), "w1"),
                        ColorSwatch(0xFF000000.toInt(), "b"),
                        ColorSwatch(0xFFFFFFFF.toInt(), "w2"),
                    ),
            )
        assertEquals(listOf("b", "w1", "w2"), ColorPaletteCodec.sortByLuminance(ties).swatches.map { it.name })
    }

    @Test
    fun `relativeLuminance matches WCAG reference values`() {
        assertEquals(0.0, ColorPaletteCodec.relativeLuminance(0xFF000000.toInt()), 1e-12)
        assertEquals(1.0, ColorPaletteCodec.relativeLuminance(0xFFFFFFFF.toInt()), 1e-12)
        assertEquals(0.2126, ColorPaletteCodec.relativeLuminance(0xFFFF0000.toInt()), 1e-4)
        assertEquals(0.7152, ColorPaletteCodec.relativeLuminance(0xFF00FF00.toInt()), 1e-4)
        assertEquals(0.0722, ColorPaletteCodec.relativeLuminance(0xFF0000FF.toInt()), 1e-4)
        assertEquals(
            ColorPaletteCodec.relativeLuminance(0xFFFF0000.toInt()),
            ColorPaletteCodec.relativeLuminance(0x00FF0000),
        )
    }

    @Test
    fun `wcagContrastRatio is bounded and symmetric`() {
        val black = 0xFF000000.toInt()
        val white = 0xFFFFFFFF.toInt()
        assertEquals(21.0, ColorPaletteCodec.wcagContrastRatio(black, white), 1e-9)
        assertEquals(1.0, ColorPaletteCodec.wcagContrastRatio(black, black), 1e-12)
        val a = 0xFF336699.toInt()
        val b = 0xFFCC9933.toInt()
        assertEquals(ColorPaletteCodec.wcagContrastRatio(a, b), ColorPaletteCodec.wcagContrastRatio(b, a))
        assertTrue(ColorPaletteCodec.wcagContrastRatio(a, b) in 1.0..21.0)
    }

    @Test
    fun `WCAG AA and AAA thresholds match exact ratios`() {
        val white = 0xFFFFFFFF.toInt()
        val midGray = 0xFF767676.toInt()
        assertTrue(ColorPaletteCodec.wcagContrastRatio(midGray, white) >= 4.5)
        assertTrue(ColorPaletteCodec.meetsWcagAA(midGray, white))
        assertFalse(ColorPaletteCodec.meetsWcagAAA(midGray, white))
        assertTrue(ColorPaletteCodec.meetsWcagAAA(midGray, white, largeText = true))

        val lighter = 0xFF808080.toInt()
        assertFalse(ColorPaletteCodec.meetsWcagAA(lighter, white))
        assertTrue(ColorPaletteCodec.meetsWcagAA(lighter, white, largeText = true))
        assertFalse(ColorPaletteCodec.meetsWcagAAA(lighter, white, largeText = true))
    }

    @Test
    fun `toColor4f maps ARGB channels into the unit range and feeds Oklab`() {
        val color = ColorSwatch(0xFF804020.toInt()).toColor4f()
        assertEquals(128 / 255f, color.r)
        assertEquals(64 / 255f, color.g)
        assertEquals(32 / 255f, color.b)
        assertEquals(1f, color.a)
        assertEquals(128 / 255f, ColorSwatch(0x80102030.toInt()).toColor4f().a)
        val linear = OklabColor.srgbToLinearColor(color)
        assertTrue(linear.r.isFinite() && linear.g.isFinite() && linear.b.isFinite() && linear.a.isFinite())
        assertFalse(linear.r.isNaN() || linear.g.isNaN() || linear.b.isNaN())
    }

    @Test
    fun `GPL export is locale independent and empty palettes round-trip`() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.FRANCE)
            val swatch = ColorSwatch(0xFF010203.toInt(), "One")
            val palette = ColorPalette(name = "Named", columns = 2, swatches = listOf(swatch))
            val exported = ColorPaletteCodec.exportGpl(palette)
            assertTrue(exported.contains("  1   2   3"))
            assertFalse(exported.contains("\r"))
            assertTrue(exported.endsWith("One"))
        } finally {
            Locale.setDefault(original)
        }
        val emptyGpl = ColorPaletteCodec.parseGpl(ColorPaletteCodec.exportGpl(ColorPalette(name = "Empty")))
        assertEquals("Empty", emptyGpl.palette.name)
        assertEquals(0, emptyGpl.palette.swatches.size)
        assertTrue(emptyGpl.isValid)
        val emptyJson = ColorPaletteCodec.parseJson(ColorPaletteCodec.exportJson(ColorPalette(name = "Empty")))
        assertEquals("Empty", emptyJson.palette.name)
        assertEquals(0, emptyJson.palette.swatches.size)
        assertTrue(emptyJson.isValid)
        val emptyHex = ColorPaletteCodec.parseHexList(ColorPaletteCodec.exportHexList(ColorPalette()))
        assertEquals(ColorPaletteDiagnosticCode.EMPTY_INPUT, firstCode(emptyHex))
        assertFalse(emptyHex.isValid)
    }

    @Test
    fun `JSON columns grammar is strict`() {
        listOf("1.5", "1e2", "-1", "999999999999").forEach { raw ->
            val result = ColorPaletteCodec.parseJson("""{"columns":$raw,"swatches":[]}""")
            assertEquals(ColorPaletteDiagnosticCode.INVALID_JSON_SCHEMA, firstCode(result), raw)
        }
        assertEquals(0, ColorPaletteCodec.parseJson("""{"columns":0,"swatches":[]}""").palette.columns)
        assertEquals(12, ColorPaletteCodec.parseJson("""{"columns":12,"swatches":[]}""").palette.columns)
    }

    @Test
    fun `JSON rejects duplicate keys and unknown keys`() {
        listOf(
            """{"swatches":[],"swatches":[]}""",
            """{"swatches":[{"argb":"#FF112233","argb":"#FF445566"}]}""",
            """{"name":"a","name":"b","swatches":[]}""",
        ).forEach { input ->
            assertEquals(ColorPaletteDiagnosticCode.MALFORMED_JSON, firstCode(ColorPaletteCodec.parseJson(input)))
        }
        val unknown = ColorPaletteCodec.parseJson("""{"swatches":[],"extra":true}""")
        assertEquals(ColorPaletteDiagnosticCode.INVALID_JSON_SCHEMA, firstCode(unknown))
    }

    @Test
    fun `internal blank lines warn while leading and trailing ones stay silent`() {
        val gpl = "\nGIMP Palette\n\nName: X\n255 0 0\n\n0 0 0\n\n"
        val gplResult = ColorPaletteCodec.parseGpl(gpl)
        assertTrue(gplResult.isValid)
        assertEquals(2, gplResult.palette.swatches.size)
        assertEquals(2, codes(gplResult).count { it == ColorPaletteDiagnosticCode.EMPTY_LINE_SKIPPED })
        val hex = "\n#FF0000\n\n#00FF00\n\n"
        val hexResult = ColorPaletteCodec.parseHexList(hex)
        assertTrue(hexResult.isValid)
        assertEquals(2, hexResult.palette.swatches.size)
        assertEquals(1, codes(hexResult).count { it == ColorPaletteDiagnosticCode.EMPTY_LINE_SKIPPED })
    }

    @Test
    fun `GPL unknown metadata is skipped with a warning`() {
        val result = ColorPaletteCodec.parseGpl("GIMP Palette\nTabs: 4\n255 0 0")
        assertTrue(result.isValid)
        assertEquals(1, result.palette.swatches.size)
        assertTrue(codes(result).contains(ColorPaletteDiagnosticCode.UNKNOWN_METADATA_SKIPPED))
    }

    @Test
    fun `GPL color line with a colon in its name is not metadata`() {
        val result = ColorPaletteCodec.parseGpl("GIMP Palette\n255 0 0 Red:Primary")
        assertTrue(result.isValid)
        assertEquals(
            "Red:Primary",
            result.palette.swatches
                .single()
                .name,
        )
        val overflow = ColorPaletteCodec.parseGpl("GIMP Palette\n999999999999 0 0 Red:Overflow")
        assertEquals(ColorPaletteDiagnosticCode.CHANNEL_OUT_OF_RANGE, firstCode(overflow))
    }
}
