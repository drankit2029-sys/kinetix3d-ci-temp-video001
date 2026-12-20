/*
 * Kinetix3D Studio — core-model
 * TASK-053 WS-1: pure-JVM Adobe .cube LUT 1.0 codec (1D/3D), validator,
 * trilinear/tetrahedral evaluator and identity generators.
 *
 * Strict purity invariant: zero android.* imports. Red-fastest 3D indexing:
 * entry (r, g, b) maps to float offset ((b * size + g) * size + r) * 3.
 */

package com.kinetix3d.model

import java.util.Locale
import kotlin.math.floor
import kotlin.math.min

/** LUT dimensionality. */
enum class LutType { LUT_1D, LUT_3D }

/** 3D interpolation strategy. */
enum class LutInterpolation { TRILINEAR, TETRAHEDRAL }

/** Machine-readable .cube diagnostic kinds; [isFatal] decides whether a LUT can be returned. */
enum class LutDiagnosticCode(
    val isFatal: Boolean,
) {
    // Non-fatal warnings (result.lut != null, result.isValid == true):
    UNKNOWN_KEYWORD(isFatal = false),
    DUPLICATE_TITLE(isFatal = false),

    // Fatal errors (result.lut == null, result.isValid == false):
    EMPTY_INPUT(isFatal = true),
    DUPLICATE_SIZE(isFatal = true),
    CONFLICTING_LUT_TYPES(isFatal = true),
    MISSING_SIZE(isFatal = true),
    SIZE_OUT_OF_RANGE(isFatal = true),
    INVALID_DOMAIN(isFatal = true),
    MALFORMED_TRIPLET(isFatal = true),
    NON_FINITE_VALUE(isFatal = true),
    WRONG_ENTRY_COUNT(isFatal = true),
    DATA_BEFORE_SIZE(isFatal = true),
}

/** One diagnostic anchored to a 1-based source line (0 when there is no source line). */
data class LutDiagnostic(
    val code: LutDiagnosticCode,
    val lineNumber: Int,
    val message: String,
) {
    fun isFatal(): Boolean = code.isFatal
}

/** Immutable LUT payload: type, size, domain and red-fastest float table. */
class LutCubeData(
    val type: LutType,
    val size: Int,
    domainMin: FloatArray = floatArrayOf(0f, 0f, 0f),
    domainMax: FloatArray = floatArrayOf(1f, 1f, 1f),
    table: FloatArray,
    val title: String? = null,
) {
    private val _domainMin: FloatArray = domainMin.copyOf()
    private val _domainMax: FloatArray = domainMax.copyOf()
    private val _table: FloatArray = table.copyOf()

    val domainMin: FloatArray get() = _domainMin.copyOf()
    val domainMax: FloatArray get() = _domainMax.copyOf()
    val table: FloatArray get() = _table.copyOf()

    internal val rawDomainMin: FloatArray get() = _domainMin
    internal val rawDomainMax: FloatArray get() = _domainMax
    internal val rawTable: FloatArray get() = _table

    val expectedEntryCount: Long
        get() =
            when (type) {
                LutType.LUT_1D -> size.toLong()
                LutType.LUT_3D -> size.toLong() * size.toLong() * size.toLong()
            }

    val expectedFloatCount: Long
        get() = expectedEntryCount * 3L

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LutCubeData) return false
        return type == other.type &&
            size == other.size &&
            title == other.title &&
            _domainMin.contentEquals(other._domainMin) &&
            _domainMax.contentEquals(other._domainMax) &&
            _table.contentEquals(other._table)
    }

    override fun hashCode(): Int {
        var result = type.hashCode()
        result = 31 * result + size
        result = 31 * result + (title?.hashCode() ?: 0)
        result = 31 * result + _domainMin.contentHashCode()
        result = 31 * result + _domainMax.contentHashCode()
        result = 31 * result + _table.contentHashCode()
        return result
    }

    override fun toString(): String =
        "LutCubeData(type=$type, size=$size, title=$title, expectedFloatCount=$expectedFloatCount)"
}

/** Parse output: the LUT (null on any fatal error) plus every diagnostic. */
data class LutParseResult(
    val lut: LutCubeData?,
    val diagnostics: List<LutDiagnostic>,
) {
    val isValid: Boolean get() = lut != null && diagnostics.none { it.isFatal() }
}

/** Adobe .cube codec, evaluator, identity generators and validator. */
object LutCubeCodec {
    const val MIN_1D_SIZE = 2
    const val MAX_1D_SIZE = 4096
    const val MIN_3D_SIZE = 2
    const val MAX_3D_SIZE = 65
    const val MAX_CUBE_BYTES: Int = 12 * 1024 * 1024
    const val MAX_CUBE_LINES: Int = 300_000

    private val WHITESPACE = Regex("""\s+""")

    fun parse(raw: String): LutParseResult {
        val diagnostics = mutableListOf<LutDiagnostic>()

        fun fail(
            code: LutDiagnosticCode,
            line: Int,
            message: String,
        ): LutParseResult {
            diagnostics += LutDiagnostic(code, line, message)
            return LutParseResult(null, diagnostics)
        }
        if (raw.length >
            MAX_CUBE_BYTES
        ) {
            return fail(LutDiagnosticCode.SIZE_OUT_OF_RANGE, 0, "Input exceeds $MAX_CUBE_BYTES chars")
        }
        val input = raw.removePrefix("\uFEFF")
        var type: LutType? = null
        var size = 0
        var domainMin = floatArrayOf(0f, 0f, 0f)
        var domainMax = floatArrayOf(1f, 1f, 1f)
        var title: String? = null
        var table: FloatArray? = null
        var filled = 0
        var extraData = false
        var sawContent = false
        var lineNumber = 0
        for (line in input.lineSequence()) {
            lineNumber++
            if (lineNumber > MAX_CUBE_LINES) {
                return fail(LutDiagnosticCode.SIZE_OUT_OF_RANGE, lineNumber, "Input exceeds $MAX_CUBE_LINES lines")
            }
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val keyword = trimmed.split(WHITESPACE).first().uppercase(Locale.US)
            if (keyword == "TITLE") {
                sawContent = true
                val parsed = parseTitle(trimmed.substring(5))
                if (title != null) {
                    diagnostics +=
                        LutDiagnostic(LutDiagnosticCode.DUPLICATE_TITLE, lineNumber, "Duplicate TITLE ignored")
                } else {
                    title = parsed
                }
                continue
            }
            val content = trimmed.substringBefore('#').trim()
            if (content.isEmpty()) continue
            val parts = content.split(WHITESPACE)
            when (keyword) {
                "LUT_3D_SIZE", "LUT_1D_SIZE" -> {
                    val requested = if (keyword == "LUT_3D_SIZE") LutType.LUT_3D else LutType.LUT_1D
                    if (type != null && type != requested) {
                        return fail(
                            LutDiagnosticCode.CONFLICTING_LUT_TYPES,
                            lineNumber,
                            "Both LUT_1D_SIZE and LUT_3D_SIZE",
                        )
                    }
                    if (type == requested) {
                        return fail(LutDiagnosticCode.DUPLICATE_SIZE, lineNumber, "Duplicate $keyword")
                    }
                    val n = parts.getOrNull(1)?.toIntOrNull()
                    val minSize = if (requested == LutType.LUT_3D) MIN_3D_SIZE else MIN_1D_SIZE
                    val maxSize = if (requested == LutType.LUT_3D) MAX_3D_SIZE else MAX_1D_SIZE
                    if (n == null || n !in minSize..maxSize) {
                        return fail(
                            LutDiagnosticCode.SIZE_OUT_OF_RANGE,
                            lineNumber,
                            "$keyword must be in $minSize..$maxSize",
                        )
                    }
                    type = requested
                    size = n
                    sawContent = true
                    table =
                        if (requested == LutType.LUT_3D) {
                            FloatArray(n * n * n * 3)
                        } else {
                            FloatArray(n * 3)
                        }
                }

                "DOMAIN_MIN", "DOMAIN_MAX" -> {
                    val values = parts.drop(1).map { it.toFloatOrNull() }
                    if (values.size != 3 || values.any { it == null || !it.isFinite() }) {
                        return fail(LutDiagnosticCode.INVALID_DOMAIN, lineNumber, "$keyword requires 3 finite floats")
                    }
                    val arr = values.map { it!! }.toFloatArray()
                    if (keyword == "DOMAIN_MIN") domainMin = arr else domainMax = arr
                    sawContent = true
                }

                else -> {
                    val numeric = parts[0].toFloatOrNull()
                    if (numeric == null) {
                        diagnostics +=
                            LutDiagnostic(LutDiagnosticCode.UNKNOWN_KEYWORD, lineNumber, "Unknown keyword ${parts[0]}")
                        continue
                    }
                    val target = table
                    if (type == null || size == 0 || target == null) {
                        return fail(LutDiagnosticCode.DATA_BEFORE_SIZE, lineNumber, "Data triplet before size keyword")
                    }
                    if (parts.size != 3) {
                        return fail(
                            LutDiagnosticCode.MALFORMED_TRIPLET,
                            lineNumber,
                            "Expected 3 values, got ${parts.size}",
                        )
                    }
                    val values = parts.map { it.toFloatOrNull() }
                    if (values.any { it == null }) {
                        return fail(LutDiagnosticCode.MALFORMED_TRIPLET, lineNumber, "Non-numeric triplet value")
                    }
                    val floats = values.map { it!! }
                    if (floats.any { !it.isFinite() }) {
                        return fail(LutDiagnosticCode.NON_FINITE_VALUE, lineNumber, "Non-finite triplet value")
                    }
                    if (filled + 3 <= target.size) {
                        target[filled] = floats[0]
                        target[filled + 1] = floats[1]
                        target[filled + 2] = floats[2]
                    } else {
                        extraData = true
                    }
                    filled += 3
                    sawContent = true
                }
            }
        }
        if (!sawContent && title == null) return fail(LutDiagnosticCode.EMPTY_INPUT, 0, "No LUT content")
        if (type == null || size == 0 ||
            table == null
        ) {
            return fail(LutDiagnosticCode.MISSING_SIZE, 0, "Missing LUT_3D_SIZE / LUT_1D_SIZE")
        }
        if ((0..2).any { domainMin[it] >= domainMax[it] }) {
            return fail(LutDiagnosticCode.INVALID_DOMAIN, 0, "DOMAIN_MIN must be < DOMAIN_MAX")
        }
        val expected = LutCubeData(type, size, table = table).expectedFloatCount
        if (extraData || filled.toLong() != expected) {
            return fail(
                LutDiagnosticCode.WRONG_ENTRY_COUNT,
                0,
                "Expected $expected floats, got ${if (extraData) "more" else filled}",
            )
        }
        return LutParseResult(LutCubeData(type, size, domainMin, domainMax, table, title), diagnostics)
    }

    fun toCubeString(
        lut: LutCubeData,
        precision: Int = 6,
    ): String {
        val errs = validate(lut)
        require(errs.isEmpty()) { "Cannot serialize invalid LUT: ${errs.first().message}" }
        val safePrecision = precision.coerceIn(1, 9)

        fun fmt(v: Float): String = String.format(Locale.US, "%.${safePrecision}f", sanitizeFinite(v))
        val sb = StringBuilder()
        val cleanTitle =
            lut.title
                ?.replace("\r\n", " ")
                ?.replace('\r', ' ')
                ?.replace('\n', ' ')
                ?.replace('"', '\'')
                ?.trim()
        if (!cleanTitle.isNullOrEmpty()) sb.append("TITLE \"").append(cleanTitle).append("\"\n")
        sb.append(if (lut.type == LutType.LUT_3D) "LUT_3D_SIZE " else "LUT_1D_SIZE ").append(lut.size).append('\n')
        sb
            .append("DOMAIN_MIN ")
            .append(fmt(lut.rawDomainMin[0]))
            .append(' ')
            .append(fmt(lut.rawDomainMin[1]))
            .append(' ')
            .append(fmt(lut.rawDomainMin[2]))
            .append('\n')
        sb
            .append("DOMAIN_MAX ")
            .append(fmt(lut.rawDomainMax[0]))
            .append(' ')
            .append(fmt(lut.rawDomainMax[1]))
            .append(' ')
            .append(fmt(lut.rawDomainMax[2]))
            .append('\n')
        val table = lut.rawTable
        var i = 0
        while (i + 2 < table.size) {
            sb
                .append(
                    fmt(table[i]),
                ).append(' ')
                .append(fmt(table[i + 1]))
                .append(' ')
                .append(fmt(table[i + 2]))
                .append('\n')
            i += 3
        }
        return sb.toString()
    }

    fun evaluate(
        lut: LutCubeData,
        r: Float,
        g: Float,
        b: Float,
        intensity: Float = 1f,
        interpolation: LutInterpolation = LutInterpolation.TETRAHEDRAL,
    ): FloatArray {
        val orig = floatArrayOf(sanitizeFinite(r), sanitizeFinite(g), sanitizeFinite(b))
        val safeIntensity = if (intensity.isFinite()) intensity.coerceIn(0f, 1f) else 0f
        if (validate(lut).isNotEmpty()) return orig
        val u =
            FloatArray(3) { c ->
                ((orig[c] - lut.rawDomainMin[c]) / (lut.rawDomainMax[c] - lut.rawDomainMin[c])).coerceIn(0f, 1f)
            }
        val lutOut =
            when (lut.type) {
                LutType.LUT_1D -> {
                    eval1D(lut, u)
                }

                LutType.LUT_3D -> {
                    if (interpolation == LutInterpolation.TRILINEAR) evalTrilinear(lut, u) else evalTetrahedral(lut, u)
                }
            }
        return FloatArray(3) { c -> orig[c] + (lutOut[c] - orig[c]) * safeIntensity }
    }

    fun identity3D(
        size: Int = 17,
        title: String? = "Identity 3D",
    ): LutCubeData {
        require(size in MIN_3D_SIZE..MAX_3D_SIZE) { "3D LUT size must be in $MIN_3D_SIZE..$MAX_3D_SIZE: $size" }
        val table = FloatArray(size * size * size * 3)
        val denom = (size - 1).toFloat()
        var i = 0
        for (bi in 0 until size) {
            for (gi in 0 until size) {
                for (ri in 0 until size) {
                    table[i++] = ri / denom
                    table[i++] = gi / denom
                    table[i++] = bi / denom
                }
            }
        }
        return LutCubeData(LutType.LUT_3D, size, table = table, title = title)
    }

    fun identity1D(
        size: Int = 256,
        title: String? = "Identity 1D",
    ): LutCubeData {
        require(size in MIN_1D_SIZE..MAX_1D_SIZE) { "1D LUT size must be in $MIN_1D_SIZE..$MAX_1D_SIZE: $size" }
        val table = FloatArray(size * 3)
        val denom = (size - 1).toFloat()
        for (i in 0 until size) {
            table[i * 3] = i / denom
            table[i * 3 + 1] = i / denom
            table[i * 3 + 2] = i / denom
        }
        return LutCubeData(LutType.LUT_1D, size, table = table, title = title)
    }

    fun validate(lut: LutCubeData): List<LutDiagnostic> {
        val out = mutableListOf<LutDiagnostic>()
        val sizeRange =
            when (lut.type) {
                LutType.LUT_3D -> MIN_3D_SIZE..MAX_3D_SIZE
                LutType.LUT_1D -> MIN_1D_SIZE..MAX_1D_SIZE
            }
        if (lut.size !in sizeRange) {
            out += LutDiagnostic(LutDiagnosticCode.SIZE_OUT_OF_RANGE, 0, "size ${lut.size} not in $sizeRange")
        }
        if (lut.rawDomainMin.size != 3 || lut.rawDomainMax.size != 3) {
            out += LutDiagnostic(LutDiagnosticCode.INVALID_DOMAIN, 0, "domain must have 3 channels")
        } else if ((0..2).any { !lut.rawDomainMin[it].isFinite() || !lut.rawDomainMax[it].isFinite() }) {
            out += LutDiagnostic(LutDiagnosticCode.INVALID_DOMAIN, 0, "domain must be finite")
        } else if ((0..2).any { lut.rawDomainMin[it] >= lut.rawDomainMax[it] }) {
            out += LutDiagnostic(LutDiagnosticCode.INVALID_DOMAIN, 0, "DOMAIN_MIN must be < DOMAIN_MAX")
        }
        if (lut.rawTable.size.toLong() != lut.expectedFloatCount) {
            out +=
                LutDiagnostic(
                    LutDiagnosticCode.WRONG_ENTRY_COUNT,
                    0,
                    "table ${lut.rawTable.size} != ${lut.expectedFloatCount}",
                )
        }
        if (lut.rawTable.any { !it.isFinite() }) {
            out += LutDiagnostic(LutDiagnosticCode.NON_FINITE_VALUE, 0, "table contains non-finite values")
        }
        return out
    }

    // ---- Internals ---------------------------------------------------------

    private fun sanitizeFinite(v: Float): Float = if (v.isFinite()) v else 0f

    private fun parseTitle(rest: String): String {
        val t = rest.trim()
        if (!t.startsWith("\"")) return t.substringBefore('#').trim()
        val close = t.indexOf('"', 1)
        return if (close >= 0) t.substring(1, close).trim() else t.substring(1).substringBefore('#').trim()
    }

    private fun eval1D(
        lut: LutCubeData,
        u: FloatArray,
    ): FloatArray {
        val table = lut.rawTable
        val out = FloatArray(3)
        val last = lut.size - 1
        for (c in 0..2) {
            val pos = u[c] * last
            val i0 = floor(pos).toInt().coerceIn(0, last)
            val i1 = min(i0 + 1, last)
            val frac = pos - i0
            out[c] = table[i0 * 3 + c] * (1f - frac) + table[i1 * 3 + c] * frac
        }
        return out
    }

    private fun corners(
        lut: LutCubeData,
        u: FloatArray,
    ): FloatArray {
        val s = lut.size
        val x = u[0] * (s - 1)
        val y = u[1] * (s - 1)
        val z = u[2] * (s - 1)
        val r0 = floor(x).toInt().coerceIn(0, s - 2)
        val g0 = floor(y).toInt().coerceIn(0, s - 2)
        val b0 = floor(z).toInt().coerceIn(0, s - 2)
        return floatArrayOf(r0.toFloat(), g0.toFloat(), b0.toFloat(), x - r0, y - g0, z - b0)
    }

    private fun evalTrilinear(
        lut: LutCubeData,
        u: FloatArray,
    ): FloatArray {
        val c = corners(lut, u)
        val r0 = c[0].toInt()
        val g0 = c[1].toInt()
        val b0 = c[2].toInt()
        val dr = c[3]
        val dg = c[4]
        val db = c[5]
        val r1 = r0 + 1
        val g1 = g0 + 1
        val b1 = b0 + 1
        val s = lut.size
        val t = lut.rawTable

        fun at(
            r: Int,
            g: Int,
            b: Int,
            ch: Int,
        ): Float = t[((b * s + g) * s + r) * 3 + ch]
        val out = FloatArray(3)
        for (ch in 0..2) {
            val c00 = at(r0, g0, b0, ch) * (1f - dr) + at(r1, g0, b0, ch) * dr
            val c10 = at(r0, g1, b0, ch) * (1f - dr) + at(r1, g1, b0, ch) * dr
            val c01 = at(r0, g0, b1, ch) * (1f - dr) + at(r1, g0, b1, ch) * dr
            val c11 = at(r0, g1, b1, ch) * (1f - dr) + at(r1, g1, b1, ch) * dr
            val c0 = c00 * (1f - dg) + c10 * dg
            val c1 = c01 * (1f - dg) + c11 * dg
            out[ch] = c0 * (1f - db) + c1 * db
        }
        return out
    }

    private fun evalTetrahedral(
        lut: LutCubeData,
        u: FloatArray,
    ): FloatArray {
        val c = corners(lut, u)
        val r0 = c[0].toInt()
        val g0 = c[1].toInt()
        val b0 = c[2].toInt()
        val dr = c[3]
        val dg = c[4]
        val db = c[5]
        val r1 = r0 + 1
        val g1 = g0 + 1
        val b1 = b0 + 1
        val s = lut.size
        val t = lut.rawTable

        fun at(
            r: Int,
            g: Int,
            b: Int,
            ch: Int,
        ): Float = t[((b * s + g) * s + r) * 3 + ch]
        val out = FloatArray(3)
        for (ch in 0..2) {
            val c000 = at(r0, g0, b0, ch)
            val c100 = at(r1, g0, b0, ch)
            val c010 = at(r0, g1, b0, ch)
            val c001 = at(r0, g0, b1, ch)
            val c110 = at(r1, g1, b0, ch)
            val c101 = at(r1, g0, b1, ch)
            val c011 = at(r0, g1, b1, ch)
            val c111 = at(r1, g1, b1, ch)
            out[ch] =
                when {
                    dr >= dg && dg >= db -> c000 + dr * (c100 - c000) + dg * (c110 - c100) + db * (c111 - c110)
                    dr >= db && db >= dg -> c000 + dr * (c100 - c000) + db * (c101 - c100) + dg * (c111 - c101)
                    db >= dr && dr >= dg -> c000 + db * (c001 - c000) + dr * (c101 - c001) + dg * (c111 - c101)
                    dg >= dr && dr >= db -> c000 + dg * (c010 - c000) + dr * (c110 - c010) + db * (c111 - c110)
                    dg >= db && db >= dr -> c000 + dg * (c010 - c000) + db * (c011 - c010) + dr * (c111 - c011)
                    else -> c000 + db * (c001 - c000) + dg * (c011 - c001) + dr * (c111 - c011)
                }
        }
        return out
    }
}
