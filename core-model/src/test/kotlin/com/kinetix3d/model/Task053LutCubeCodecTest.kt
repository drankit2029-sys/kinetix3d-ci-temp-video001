/*
 * Kinetix3D Studio — core-model
 * TASK-053 WS-1: pure-JVM tests for LutCubeCodec (JUnit5 + kotlin.test).
 */

package com.kinetix3d.model

import org.junit.jupiter.api.Test
import java.util.Locale
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Task053LutCubeCodecTest {
    private fun cube(
        header: String,
        entries: List<String>,
    ): String = (listOf(header) + entries).joinToString("\n") + "\n"

    private fun rgbCubeEntries(size: Int): List<String> {
        val out = mutableListOf<String>()
        for (b in 0 until size) {
            for (g in 0 until size) {
                for (r in 0 until size) {
                    out += "${r.toFloat() / (size - 1)} ${g.toFloat() / (size - 1)} ${b.toFloat() / (size - 1)}"
                }
            }
        }
        return out
    }

    @Test
    fun `parse handles a standard 2x2x2 3D LUT with red-fastest indexing`() {
        val raw = cube("LUT_3D_SIZE 2", (0 until 8).map { "$it 0 0" })
        val result = LutCubeCodec.parse(raw)
        assertTrue(result.isValid, "diagnostics ${result.diagnostics}")
        val lut = assertNotNull(result.lut)
        assertEquals(LutType.LUT_3D, lut.type)
        assertEquals(2, lut.size)
        assertEquals(24L, lut.expectedFloatCount)
        // File order is red-fastest: (r,g,b) -> ((b*2+g)*2+r)*3.
        assertEquals(0f, lut.rawTable[0])
        assertEquals(1f, lut.rawTable[((0 * 2 + 0) * 2 + 1) * 3])
        assertEquals(2f, lut.rawTable[((0 * 2 + 1) * 2 + 0) * 3])
        assertEquals(4f, lut.rawTable[((1 * 2 + 0) * 2 + 0) * 3])
    }

    @Test
    fun `parse handles a standard 1D LUT`() {
        val result = LutCubeCodec.parse(cube("LUT_1D_SIZE 4", listOf("0 0 0", "0.25 0.5 0.75", "0.5 0.5 0.5", "1 1 1")))
        assertTrue(result.isValid, "diagnostics ${result.diagnostics}")
        val lut = assertNotNull(result.lut)
        assertEquals(LutType.LUT_1D, lut.type)
        assertEquals(4, lut.size)
        assertEquals(12L, lut.expectedFloatCount)
        assertEquals(0.5f, lut.rawTable[4])
        assertEquals(0.75f, lut.rawTable[5])
    }

    @Test
    fun `parse strips BOM and handles mixed line endings`() {
        val raw = "\uFEFFLUT_3D_SIZE 2\r\n" + (0 until 7).joinToString("\r") { "0 0 0" } + "\n0 0 0\n"
        val result = LutCubeCodec.parse(raw)
        assertTrue(result.isValid, "diagnostics ${result.diagnostics}")
        assertEquals(2, assertNotNull(result.lut).size)
    }

    @Test
    fun `parse handles quoted and unquoted TITLE with comments`() {
        val entries = (0 until 8).map { "0 0 0" }
        val quoted = LutCubeCodec.parse(cube("TITLE \"My # Look\" # trailing", listOf("LUT_3D_SIZE 2") + entries))
        assertEquals("My # Look", assertNotNull(quoted.lut).title)
        val unquoted = LutCubeCodec.parse(cube("TITLE My Look # trailing", listOf("LUT_3D_SIZE 2") + entries))
        assertEquals("My Look", assertNotNull(unquoted.lut).title)
        val interleaved =
            LutCubeCodec.parse(
                "# full comment\nLUT_3D_SIZE 2 # grid\n" + entries.joinToString("\n") { "$it # entry" } + "\n",
            )
        assertTrue(interleaved.isValid, "diagnostics ${interleaved.diagnostics}")
    }

    @Test
    fun `parse keeps the first TITLE on duplicates with a non-fatal warning`() {
        val raw = cube("TITLE First\nTITLE Second\nLUT_3D_SIZE 2", (0 until 8).map { "0 0 0" })
        val result = LutCubeCodec.parse(raw)
        val lut = assertNotNull(result.lut)
        assertEquals("First", lut.title)
        assertTrue(result.isValid)
        val duplicate = result.diagnostics.single { it.code == LutDiagnosticCode.DUPLICATE_TITLE }
        assertFalse(duplicate.isFatal())
    }

    @Test
    fun `parse accepts valid custom DOMAIN_MIN and DOMAIN_MAX`() {
        val raw = cube("DOMAIN_MIN -0.1 -0.1 -0.1\nDOMAIN_MAX 1.2 1.2 1.2\nLUT_3D_SIZE 2", (0 until 8).map { "0 0 0" })
        val lut = assertNotNull(LutCubeCodec.parse(raw).lut)
        assertEquals(-0.1f, lut.domainMin[0])
        assertEquals(1.2f, lut.domainMax[2])
    }

    @Test
    fun `parse rejects DOMAIN_MIN greater or equal to DOMAIN_MAX`() {
        listOf("DOMAIN_MIN 1 0 0\nDOMAIN_MAX 0 1 1", "DOMAIN_MIN 0.5 0 0\nDOMAIN_MAX 0.5 1 1").forEach { domains ->
            val raw = cube(domains + "\nLUT_3D_SIZE 2", (0 until 8).map { "0 0 0" })
            val result = LutCubeCodec.parse(raw)
            assertNull(result.lut)
            assertTrue(
                result.diagnostics.any { it.code == LutDiagnosticCode.INVALID_DOMAIN },
                "diagnostics ${result.diagnostics}",
            )
        }
    }

    @Test
    fun `parse rejects non-finite DOMAIN values`() {
        listOf("NaN", "Infinity", "-Infinity").forEach { bad ->
            val raw = cube("DOMAIN_MIN $bad 0 0\nLUT_3D_SIZE 2", (0 until 8).map { "0 0 0" })
            val result = LutCubeCodec.parse(raw)
            assertNull(result.lut)
            assertTrue(result.diagnostics.any { it.code == LutDiagnosticCode.INVALID_DOMAIN })
        }
    }

    @Test
    fun `parse rejects out of range 3D sizes before allocation`() {
        listOf("1", "66", "512").forEach { size ->
            val result = LutCubeCodec.parse("LUT_3D_SIZE $size\n")
            assertNull(result.lut)
            assertEquals(LutDiagnosticCode.SIZE_OUT_OF_RANGE, result.diagnostics.first().code, "size $size")
        }
    }

    @Test
    fun `parse rejects out of range 1D sizes`() {
        listOf("1", "4097").forEach { size ->
            val result = LutCubeCodec.parse("LUT_1D_SIZE $size\n")
            assertNull(result.lut)
            assertEquals(LutDiagnosticCode.SIZE_OUT_OF_RANGE, result.diagnostics.first().code, "size $size")
        }
    }

    @Test
    fun `parse rejects conflicting 1D and 3D sizes`() {
        val result = LutCubeCodec.parse("LUT_1D_SIZE 4\nLUT_3D_SIZE 2\n")
        assertNull(result.lut)
        assertTrue(result.diagnostics.any { it.code == LutDiagnosticCode.CONFLICTING_LUT_TYPES })
        assertFalse(result.isValid)
    }

    @Test
    fun `parse rejects a duplicate size keyword`() {
        val result = LutCubeCodec.parse("LUT_3D_SIZE 2\nLUT_3D_SIZE 2\n")
        assertNull(result.lut)
        assertTrue(result.diagnostics.any { it.code == LutDiagnosticCode.DUPLICATE_SIZE })
        assertFalse(result.isValid)
    }

    @Test
    fun `parse rejects wrong entry counts`() {
        val tooFew = LutCubeCodec.parse(cube("LUT_3D_SIZE 2", (0 until 7).map { "0 0 0" }))
        assertNull(tooFew.lut)
        assertTrue(tooFew.diagnostics.any { it.code == LutDiagnosticCode.WRONG_ENTRY_COUNT })
        val tooMany = LutCubeCodec.parse(cube("LUT_3D_SIZE 2", (0 until 9).map { "0 0 0" }))
        assertNull(tooMany.lut)
        assertTrue(tooMany.diagnostics.any { it.code == LutDiagnosticCode.WRONG_ENTRY_COUNT })
    }

    @Test
    fun `parse rejects malformed triplets with accurate line numbers`() {
        val cases =
            listOf(
                "0 0" to 4,
                "0 0 0 0" to 4,
                "0 x 0" to 4,
            )
        cases.forEach { (bad, expectedLine) ->
            val raw = "LUT_3D_SIZE 2\n0 0 0\n0 0 0\n$bad\n"
            val result = LutCubeCodec.parse(raw)
            assertNull(result.lut)
            val diag = result.diagnostics.single { it.code == LutDiagnosticCode.MALFORMED_TRIPLET }
            assertEquals(expectedLine, diag.lineNumber, "for '$bad'")
        }
    }

    @Test
    fun `parse rejects non-finite triplet values`() {
        listOf("NaN 0 0", "0 Infinity 0", "0 0 -Infinity").forEach { bad ->
            val result = LutCubeCodec.parse("LUT_3D_SIZE 2\n$bad\n")
            assertNull(result.lut)
            assertTrue(result.diagnostics.any { it.code == LutDiagnosticCode.NON_FINITE_VALUE }, "for '$bad'")
        }
    }

    @Test
    fun `parse rejects empty input and missing size`() {
        listOf("", "   \n\t", "# only a comment\n# another\n").forEach { raw ->
            val result = LutCubeCodec.parse(raw)
            assertNull(result.lut)
            assertEquals(LutDiagnosticCode.EMPTY_INPUT, result.diagnostics.first().code, "for '$raw'")
        }
        val missing = LutCubeCodec.parse("TITLE \"No size\"\n")
        assertNull(missing.lut)
        assertTrue(missing.diagnostics.any { it.code == LutDiagnosticCode.MISSING_SIZE })
    }

    @Test
    fun `parse rejects data before the size keyword`() {
        val result = LutCubeCodec.parse("0 0 0\nLUT_3D_SIZE 2\n")
        assertNull(result.lut)
        assertTrue(result.diagnostics.any { it.code == LutDiagnosticCode.DATA_BEFORE_SIZE })
        assertFalse(result.isValid)
    }

    @Test
    fun `toCubeString formats with Locale US under a French default locale`() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.FRANCE)
            val text = LutCubeCodec.toCubeString(LutCubeCodec.identity3D(2), precision = 3)
            assertTrue(text.contains("0.000"), text)
            assertTrue(text.contains("1.000"), text)
            assertFalse(Regex("""\d,\d""").containsMatchIn(text), "comma decimals in $text")
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun `toCubeString round-trips type size title domain and table`() {
        val base = LutCubeCodec.identity3D(5, title = "Round Trip")
        val lut =
            LutCubeData(
                base.type,
                base.size,
                floatArrayOf(-0.1f, 0f, 0.05f),
                floatArrayOf(1.2f, 1f, 1.05f),
                base.table,
                base.title,
            )
        val text = LutCubeCodec.toCubeString(lut)
        val back = LutCubeCodec.parse(text)
        assertTrue(back.isValid, "diagnostics ${back.diagnostics}")
        val parsed = assertNotNull(back.lut)
        assertEquals(lut.type, parsed.type)
        assertEquals(lut.size, parsed.size)
        assertEquals(lut.title, parsed.title)
        lut.domainMin.zip(parsed.domainMin).forEach { (a, b) -> assertEquals(a, b, 1e-6f) }
        lut.domainMax.zip(parsed.domainMax).forEach { (a, b) -> assertEquals(a, b, 1e-6f) }
        lut.table.zip(parsed.table).forEach { (a, b) -> assertTrue(abs(a - b) <= 1e-5f, "$a vs $b") }
    }

    @Test
    fun `identity3D evaluates to exact input RGB for both interpolations`() {
        val lut = LutCubeCodec.identity3D(9)
        val samples =
            listOf(
                Triple(0f, 0f, 0f),
                Triple(1f, 1f, 1f),
                Triple(0.5f, 0.25f, 0.75f),
                Triple(0.125f, 0.875f, 0.375f),
                Triple(0.999f, 0.001f, 0.5f),
            )
        for (interpolation in LutInterpolation.values()) {
            for ((r, g, b) in samples) {
                val out = LutCubeCodec.evaluate(lut, r, g, b, interpolation = interpolation)
                assertEquals(r, out[0], 1e-5f, "$interpolation r")
                assertEquals(g, out[1], 1e-5f, "$interpolation g")
                assertEquals(b, out[2], 1e-5f, "$interpolation b")
            }
        }
    }

    @Test
    fun `identity1D evaluates to exact input across channel ramps`() {
        val lut = LutCubeCodec.identity1D(256)
        listOf(0f, 0.25f, 0.5f, 0.75f, 1f).forEach { v ->
            val out = LutCubeCodec.evaluate(lut, v, v, v)
            assertEquals(v, out[0], 1e-5f)
            assertEquals(v, out[1], 1e-5f)
            assertEquals(v, out[2], 1e-5f)
        }
    }

    @Test
    fun `tetrahedral interpolation matches all six simplex equations`() {
        // Non-linear 2x2x2 cube: channel 0 gets a distinct value per corner, others are zero.
        val cornerValues = floatArrayOf(0.10f, 0.35f, 0.62f, 0.80f, 0.21f, 0.44f, 0.73f, 0.95f)
        val table = FloatArray(8 * 3)
        for (i in 0 until 8) table[i * 3] = cornerValues[i]
        val lut = LutCubeData(LutType.LUT_3D, 2, table = table)

        fun c(
            r: Int,
            g: Int,
            b: Int,
        ): Float = cornerValues[(b * 2 + g) * 2 + r]
        val c000 = c(0, 0, 0)
        val c100 = c(1, 0, 0)
        val c010 = c(0, 1, 0)
        val c001 = c(0, 0, 1)
        val c110 = c(1, 1, 0)
        val c101 = c(1, 0, 1)
        val c011 = c(0, 1, 1)
        val c111 = c(1, 1, 1)

        fun reference(
            dr: Float,
            dg: Float,
            db: Float,
        ): Float =
            when {
                dr >= dg && dg >= db -> c000 + dr * (c100 - c000) + dg * (c110 - c100) + db * (c111 - c110)
                dr >= db && db >= dg -> c000 + dr * (c100 - c000) + db * (c101 - c100) + dg * (c111 - c101)
                db >= dr && dr >= dg -> c000 + db * (c001 - c000) + dr * (c101 - c001) + dg * (c111 - c101)
                dg >= dr && dr >= db -> c000 + dg * (c010 - c000) + dr * (c110 - c010) + db * (c111 - c110)
                dg >= db && db >= dr -> c000 + dg * (c010 - c000) + db * (c011 - c010) + dr * (c111 - c011)
                else -> c000 + db * (c001 - c000) + dg * (c011 - c001) + dr * (c111 - c011)
            }
        val samples =
            listOf(
                Triple(0.8f, 0.5f, 0.2f),
                Triple(0.8f, 0.2f, 0.5f),
                Triple(0.5f, 0.2f, 0.8f),
                Triple(0.5f, 0.8f, 0.2f),
                Triple(0.2f, 0.8f, 0.5f),
                Triple(0.2f, 0.5f, 0.8f),
            )
        for ((dr, dg, db) in samples) {
            val out = LutCubeCodec.evaluate(lut, dr, dg, db, interpolation = LutInterpolation.TETRAHEDRAL)
            assertEquals(reference(dr, dg, db), out[0], 1e-6f, "simplex at $dr/$dg/$db")
        }
    }

    @Test
    fun `evaluate clamps intensity and maps non-finite intensity to zero`() {
        val lut =
            LutCubeCodec.identity3D(2).let { id ->
                val doubled =
                    id.rawTable.copyOf().also { t ->
                        for (i in t.indices) t[i] = (t[i] * 2f).coerceIn(0f, 2f)
                    }
                LutCubeData(id.type, id.size, table = doubled)
            }
        val full = LutCubeCodec.evaluate(lut, 0.25f, 0.25f, 0.25f, intensity = 2f)
        val one = LutCubeCodec.evaluate(lut, 0.25f, 0.25f, 0.25f, intensity = 1f)
        full.zip(one).forEach { (a, b) -> assertEquals(b, a, 1e-6f) }
        val none = LutCubeCodec.evaluate(lut, 0.25f, 0.25f, 0.25f, intensity = -1f)
        assertEquals(0.25f, none[0], 1e-6f)
        val half = LutCubeCodec.evaluate(lut, 0.25f, 0.25f, 0.25f, intensity = 0.5f)
        assertEquals(0.25f + (one[0] - 0.25f) * 0.5f, half[0], 1e-6f)
        listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY).forEach { bad ->
            val out = LutCubeCodec.evaluate(lut, 0.25f, 0.25f, 0.25f, intensity = bad)
            assertEquals(0.25f, out[0], 1e-6f)
        }
    }

    @Test
    fun `evaluate sanitizes non-finite input deterministically`() {
        val lut = LutCubeCodec.identity3D(5)
        val out = LutCubeCodec.evaluate(lut, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        assertTrue(out.all { it.isFinite() })
        assertEquals(0f, out[0])
        assertEquals(0f, out[1])
        assertEquals(0f, out[2])
    }

    @Test
    fun `validate catches mismatched table size non-finite entries and bad domains`() {
        val bad =
            LutCubeData(
                LutType.LUT_3D,
                2,
                domainMin = floatArrayOf(1f, 0f, 0f),
                domainMax = floatArrayOf(0f, 1f, 1f),
                table = floatArrayOf(Float.NaN, 0f, 0f),
            )
        val codes = LutCubeCodec.validate(bad).map { it.code }
        assertTrue(LutDiagnosticCode.INVALID_DOMAIN in codes)
        assertTrue(LutDiagnosticCode.WRONG_ENTRY_COUNT in codes)
        assertTrue(LutDiagnosticCode.NON_FINITE_VALUE in codes)
        val thrown =
            runCatching { LutCubeCodec.toCubeString(bad) }
                .exceptionOrNull()
        assertTrue(thrown is IllegalArgumentException, "expected IllegalArgumentException, got $thrown")
    }

    @Test
    fun `identity generators reject out of range sizes`() {
        listOf(1, 66, 0).forEach { size ->
            assertTrue(
                runCatching { LutCubeCodec.identity3D(size) }.exceptionOrNull() is IllegalArgumentException,
                "3D $size",
            )
        }
        listOf(1, 4097, 0).forEach { size ->
            assertTrue(
                runCatching { LutCubeCodec.identity1D(size) }.exceptionOrNull() is IllegalArgumentException,
                "1D $size",
            )
        }
    }
}
