// TASK-057 WS-1: color-palette codec (.gpl, hex lists, strict JSON) plus WCAG helpers.

package com.kinetix3d.model

import java.util.Locale
import kotlin.math.pow

data class ColorSwatch(
    val argb: Int,
    val name: String = "",
) {
    val alpha: Int get() = (argb ushr 24) and 0xFF
    val red: Int get() = (argb ushr 16) and 0xFF
    val green: Int get() = (argb ushr 8) and 0xFF
    val blue: Int get() = argb and 0xFF

    fun toColor4f(): Color4f = Color4f(red / 255f, green / 255f, blue / 255f, alpha / 255f)

    fun toHex(includeAlpha: Boolean = false): String {
        val digits = "0123456789ABCDEF"
        val bytes = if (includeAlpha) intArrayOf(red, green, blue, alpha) else intArrayOf(red, green, blue)
        return buildString(if (includeAlpha) 9 else 7) {
            append('#')
            for (value in bytes) append(digits[(value ushr 4) and 0xF]).append(digits[value and 0xF])
        }
    }
}

data class ColorPalette(
    val name: String = "Untitled",
    val columns: Int = 0,
    val swatches: List<ColorSwatch> = emptyList(),
)

enum class ColorPaletteDiagnosticCode(
    val isFatal: Boolean,
) {
    NON_STANDARD_COLUMNS_CLAMPED(isFatal = false),
    EMPTY_LINE_SKIPPED(isFatal = false),
    UNKNOWN_METADATA_SKIPPED(isFatal = false),
    EMPTY_INPUT(isFatal = true),
    INPUT_TOO_LARGE(isFatal = true),
    SWATCH_LIMIT_EXCEEDED(isFatal = true),
    INVALID_HEADER(isFatal = true),
    MALFORMED_COLOR_LINE(isFatal = true),
    CHANNEL_OUT_OF_RANGE(isFatal = true),
    INVALID_HEX_COLOR(isFatal = true),
    MALFORMED_JSON(isFatal = true),
    INVALID_JSON_SCHEMA(isFatal = true),
}

data class ColorPaletteDiagnostic(
    val code: ColorPaletteDiagnosticCode,
    val line: Int,
    val message: String,
) {
    fun isFatal(): Boolean = code.isFatal
}

data class ColorPaletteParseResult(
    val palette: ColorPalette,
    val diagnostics: List<ColorPaletteDiagnostic>,
) {
    val isValid: Boolean get() = diagnostics.none { it.isFatal() }
}

private typealias Code = ColorPaletteDiagnosticCode

/** Strict palette codec: GIMP .gpl, CSS hex lists, hand-rolled JSON, dedup/sort and WCAG helpers. */
object ColorPaletteCodec {
    const val MAX_INPUT_BYTES = 262_144
    const val MAX_SWATCHES = 4_096
    private val WHITESPACE = Regex("\\s+")
    private val INTEGER_TOKEN = Regex("-?[0-9]+")
    private val METADATA_LINE = Regex("[A-Za-z][A-Za-z0-9_-]*:.*")
    private val COLUMN_COUNT = Regex("0|[1-9][0-9]*")
    private val OPAQUE_ALPHA: Int = 0xFF shl 24

    fun parseGpl(input: String): ColorPaletteParseResult {
        precheckInput(input)?.let { return it }
        val diagnostics = mutableListOf<ColorPaletteDiagnostic>()
        val swatches = mutableListOf<ColorSwatch>()
        var name = "Untitled"
        var columns = 0
        var inHeader = true
        val blanks = mutableListOf<Int>()

        fun fail(
            code: ColorPaletteDiagnosticCode,
            line: Int,
        ): ColorPaletteParseResult {
            diagnostics += ColorPaletteDiagnostic(code, line, code.name)
            return ColorPaletteParseResult(ColorPalette(name, columns, swatches.toList()), diagnostics.toList())
        }

        val lines = input.lines()
        val headerIndex = lines.indexOfFirst { it.isNotBlank() }
        if (lines[headerIndex].trim() != "GIMP Palette") return fail(Code.INVALID_HEADER, headerIndex + 1)
        for ((offset, raw) in lines.drop(headerIndex + 1).withIndex()) {
            val lineNo = offset + headerIndex + 2
            val line = raw.trim()
            if (line.isEmpty()) {
                blanks += lineNo
                continue
            }
            blanks.forEach { diagnostics += ColorPaletteDiagnostic(Code.EMPTY_LINE_SKIPPED, it, "Blank") }
            blanks.clear()
            if (inHeader) {
                if (line.startsWith("#")) continue
                if (looksLikeColorLine(line)) {
                    inHeader = false
                } else if (line.startsWith("Name:")) {
                    name = line.substring(5).trim()
                    continue
                } else if (line.startsWith("Columns:")) {
                    val parsed = line.substring(8).trim().toIntOrNull()
                    if (parsed == null || parsed < 0) {
                        columns = 0
                        diagnostics += ColorPaletteDiagnostic(Code.NON_STANDARD_COLUMNS_CLAMPED, lineNo, "Clamped")
                    } else {
                        columns = parsed
                    }
                    continue
                } else if (METADATA_LINE.matches(line)) {
                    diagnostics += ColorPaletteDiagnostic(Code.UNKNOWN_METADATA_SKIPPED, lineNo, "Skipped")
                    continue
                } else {
                    inHeader = false
                }
            }
            if (line.startsWith("#")) continue
            val tokens = line.split(WHITESPACE)
            if (tokens.size < 3) return fail(Code.MALFORMED_COLOR_LINE, lineNo)
            val channels = IntArray(3)
            for (channel in 0..2) {
                val token = tokens[channel]
                if (!INTEGER_TOKEN.matches(token)) return fail(Code.MALFORMED_COLOR_LINE, lineNo)
                val value = token.toLongOrNull()
                if (value == null || value !in 0L..255L) return fail(Code.CHANNEL_OUT_OF_RANGE, lineNo)
                channels[channel] = value.toInt()
            }
            if (swatches.size >= MAX_SWATCHES) return fail(Code.SWATCH_LIMIT_EXCEEDED, lineNo)
            val packed = OPAQUE_ALPHA or (channels[0] shl 16) or (channels[1] shl 8) or channels[2]
            swatches += ColorSwatch(packed, tokens.drop(3).joinToString(" "))
        }
        return ColorPaletteParseResult(ColorPalette(name, columns, swatches.toList()), diagnostics.toList())
    }

    fun exportGpl(palette: ColorPalette): String {
        val out = StringBuilder("GIMP Palette\nName: ").append(sanitizeGplText(palette.name))
        out.append("\nColumns: ").append(maxOf(0, palette.columns)).append("\n#")
        palette.swatches.forEach { swatch ->
            out.append('\n').append(String.format(Locale.US, "%3d %3d %3d", swatch.red, swatch.green, swatch.blue))
            val name = sanitizeGplText(swatch.name)
            if (name.isNotEmpty()) out.append('\t').append(name)
        }
        return out.toString()
    }

    fun parseHexList(
        input: String,
        defaultName: String = "Hex Palette",
    ): ColorPaletteParseResult {
        precheckInput(input)?.let { return it }
        val diagnostics = mutableListOf<ColorPaletteDiagnostic>()
        val swatches = mutableListOf<ColorSwatch>()
        val blanks = mutableListOf<Int>()

        fun fail(
            code: ColorPaletteDiagnosticCode,
            line: Int,
        ): ColorPaletteParseResult =
            ColorPaletteParseResult(
                ColorPalette(defaultName, swatches = swatches.toList()),
                diagnostics + ColorPaletteDiagnostic(code, line, code.name),
            )

        for ((index, raw) in input.trim().lines().withIndex()) {
            val lineNo = index + 1
            val line = raw.trim()
            if (line.isEmpty()) {
                blanks += lineNo
                continue
            }
            blanks.forEach { diagnostics += ColorPaletteDiagnostic(Code.EMPTY_LINE_SKIPPED, it, "Blank") }
            blanks.clear()
            if (isHexCommentLine(line)) continue
            val found = line.indexOfFirst { it == ',' || it.isWhitespace() }
            val boundary = if (found < 0) line.length else found
            val argb = parseCssHex(line.substring(0, boundary)) ?: return fail(Code.INVALID_HEX_COLOR, lineNo)
            if (swatches.size >= MAX_SWATCHES) return fail(Code.SWATCH_LIMIT_EXCEEDED, lineNo)
            val name = line.substring(boundary).trimStart { it == ',' || it.isWhitespace() }.trimEnd()
            swatches += ColorSwatch(argb, name)
        }
        return ColorPaletteParseResult(ColorPalette(defaultName, swatches = swatches.toList()), diagnostics.toList())
    }

    fun exportHexList(
        palette: ColorPalette,
        includeAlpha: Boolean = false,
        includeNames: Boolean = true,
    ): String =
        palette.swatches.joinToString("\n") { swatch ->
            val hex = swatch.toHex(includeAlpha || swatch.alpha < 255)
            val name = if (includeNames) sanitizeHexName(swatch.name) else ""
            if (name.isEmpty()) hex else "$hex $name"
        }

    fun parseJson(input: String): ColorPaletteParseResult {
        precheckInput(input)?.let { return it }
        val root =
            try {
                JsonParser(input).parse()
            } catch (error: JsonSyntaxError) {
                val line = input.take(error.position.coerceIn(0, input.length)).count { it == '\n' } + 1
                val code = Code.MALFORMED_JSON
                val diagnostic = ColorPaletteDiagnostic(code, line, "Malformed JSON")
                return ColorPaletteParseResult(ColorPalette(), listOf(diagnostic))
            }
        return decodePaletteJson(root)
    }

    fun exportJson(palette: ColorPalette): String {
        val out = StringBuilder("{\"name\":\"").append(escapeJson(palette.name)).append('"')
        out.append(",\"columns\":").append(maxOf(0, palette.columns)).append(",\"swatches\":[")
        palette.swatches.forEachIndexed { index, swatch ->
            if (index > 0) out.append(',')
            out.append("{\"argb\":\"").append(formatArgbHex(swatch.argb)).append('"')
            out.append(",\"name\":\"").append(escapeJson(swatch.name)).append("\"}")
        }
        return out.append("]}").toString()
    }

    fun deduplicate(
        palette: ColorPalette,
        preserveFirst: Boolean = true,
    ): ColorPalette {
        val byArgb = LinkedHashMap<Int, ColorSwatch>()
        for (swatch in palette.swatches) {
            if (!preserveFirst) byArgb.remove(swatch.argb)
            byArgb.getOrPut(swatch.argb) { swatch }
        }
        return palette.copy(swatches = byArgb.values.toList())
    }

    fun sortByLuminance(
        palette: ColorPalette,
        ascending: Boolean = true,
    ): ColorPalette {
        val comparator = compareBy<ColorSwatch> { relativeLuminance(it.argb) }
        val ordered = if (ascending) comparator else comparator.reversed()
        return palette.copy(swatches = palette.swatches.sortedWith(ordered))
    }

    fun relativeLuminance(argb: Int): Double {
        val r = linearChannel((argb ushr 16) and 0xFF)
        val g = linearChannel((argb ushr 8) and 0xFF)
        val b = linearChannel(argb and 0xFF)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    fun wcagContrastRatio(
        argbA: Int,
        argbB: Int,
    ): Double {
        val (hi, lo) = listOf(relativeLuminance(argbA), relativeLuminance(argbB)).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    fun meetsWcagAA(
        argbA: Int,
        argbB: Int,
        largeText: Boolean = false,
    ): Boolean = wcagContrastRatio(argbA, argbB) >= if (largeText) 3.0 else 4.5

    fun meetsWcagAAA(
        argbA: Int,
        argbB: Int,
        largeText: Boolean = false,
    ): Boolean = wcagContrastRatio(argbA, argbB) >= if (largeText) 4.5 else 7.0

    private fun precheckInput(input: String): ColorPaletteParseResult? {
        if (input.exceedsMaxUtf8Bytes()) return earlyFailure(Code.INPUT_TOO_LARGE)
        return if (input.isBlank()) earlyFailure(Code.EMPTY_INPUT) else null
    }

    private fun earlyFailure(code: ColorPaletteDiagnosticCode): ColorPaletteParseResult =
        ColorPaletteParseResult(ColorPalette(), listOf(ColorPaletteDiagnostic(code, 0, code.name)))

    private fun looksLikeColorLine(line: String): Boolean {
        val tokens = line.split(WHITESPACE)
        return tokens.size >= 3 && (0..2).all { INTEGER_TOKEN.matches(tokens[it]) }
    }

    private fun isHexCommentLine(line: String): Boolean {
        if (line.startsWith("//") || line.startsWith(";") || line == "#") return true
        return line.startsWith("#") && line.length > 1 && line[1].isWhitespace()
    }

    private fun parseCssHex(token: String): Int? {
        if (!token.startsWith("#")) return null
        val hex = token.substring(1)
        if (hex.length != 3 && hex.length != 4 && hex.length != 6 && hex.length != 8) return null
        if (hex.any { hexDigit(it) < 0 }) return null

        fun digit(index: Int): Int = hexDigit(hex[index])

        fun pair(index: Int): Int = (digit(index) shl 4) or digit(index + 1)

        fun expand(index: Int): Int = digit(index) * 0x11
        return when (hex.length) {
            3 -> OPAQUE_ALPHA or (expand(0) shl 16) or (expand(1) shl 8) or expand(2)
            4 -> (expand(3) shl 24) or (expand(0) shl 16) or (expand(1) shl 8) or expand(2)
            6 -> OPAQUE_ALPHA or (pair(0) shl 16) or (pair(2) shl 8) or pair(4)
            else -> (pair(6) shl 24) or (pair(0) shl 16) or (pair(2) shl 8) or pair(4)
        }
    }

    private fun sanitizeGplText(text: String): String =
        text
            .replace('\r', ' ')
            .replace('\n', ' ')
            .replace('\t', ' ')
            .trim()

    private fun sanitizeHexName(name: String): String {
        val flat = name.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ')
        return flat.trimStart { it == ',' || it.isWhitespace() }.trimEnd()
    }

    private fun linearChannel(channel: Int): Double {
        val c = channel / 255.0
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun parseColumnCount(raw: String): Int? =
        if (COLUMN_COUNT.matches(raw)) raw.toIntOrNull()?.takeIf { it >= 0 } else null

    private fun parseArgbHex(value: String): Int? {
        if (!value.startsWith("#")) return null
        val hex = value.substring(1)
        if ((hex.length != 6 && hex.length != 8) || hex.any { hexDigit(it) < 0 }) return null
        val packed = hex.fold(0) { acc, c -> (acc shl 4) or hexDigit(c) }
        return if (hex.length == 6) packed or OPAQUE_ALPHA else packed
    }

    private fun formatArgbHex(argb: Int): String = String.format(Locale.US, "#%08X", argb)

    private fun escapeJson(raw: String): String {
        val out = StringBuilder(raw.length)
        var index = 0
        while (index < raw.length) {
            val c = raw[index]
            when {
                c == '"' || c == '\\' -> {
                    out.append('\\').append(c)
                }

                c == '\n' -> {
                    out.append("\\n")
                }

                c == '\r' -> {
                    out.append("\\r")
                }

                c == '\t' -> {
                    out.append("\\t")
                }

                c == '\b' -> {
                    out.append("\\b")
                }

                c == '\u000C' -> {
                    out.append("\\f")
                }

                c < ' ' -> {
                    out.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                }

                c.isHighSurrogate() && index + 1 < raw.length && raw[index + 1].isLowSurrogate() -> {
                    out.append(c).append(raw[index + 1])
                    index++
                }

                c.isHighSurrogate() || c.isLowSurrogate() -> {
                    out.append("\\uFFFD")
                }

                else -> {
                    out.append(c)
                }
            }
            index++
        }
        return out.toString()
    }

    private fun decodePaletteJson(root: Any?): ColorPaletteParseResult {
        if (root !is Map<*, *>) return Code.INVALID_JSON_SCHEMA.jsonFailure("Root must be an object")
        val unknown = root.keys.firstOrNull { it != "name" && it != "columns" && it != "swatches" }
        if (unknown != null) return Code.INVALID_JSON_SCHEMA.jsonFailure("Unknown key")
        val nameValue = root["name"]
        if (nameValue != null && nameValue !is String) return Code.INVALID_JSON_SCHEMA.jsonFailure("Bad name")
        val columns =
            when (val value = root["columns"]) {
                null -> 0
                is JsonScalar -> parseColumnCount(value.raw) ?: -1
                else -> return Code.INVALID_JSON_SCHEMA.jsonFailure("Bad columns")
            }
        if (columns < 0) return Code.INVALID_JSON_SCHEMA.jsonFailure("Bad columns")
        val swatchesValue = root["swatches"] ?: return Code.INVALID_JSON_SCHEMA.jsonFailure("Missing swatches")
        if (swatchesValue !is List<*>) return Code.INVALID_JSON_SCHEMA.jsonFailure("Bad swatches")
        val swatches = mutableListOf<ColorSwatch>()
        for (item in swatchesValue) {
            if (item !is Map<*, *>) return Code.INVALID_JSON_SCHEMA.jsonFailure("Bad swatch")
            val unknownKey = item.keys.firstOrNull { it != "argb" && it != "name" }
            if (unknownKey != null) return Code.INVALID_JSON_SCHEMA.jsonFailure("Unknown swatch key")
            val argbValue = item["argb"] as? String ?: return Code.INVALID_JSON_SCHEMA.jsonFailure("Bad argb")
            val argb = parseArgbHex(argbValue) ?: return Code.INVALID_JSON_SCHEMA.jsonFailure("Bad argb")
            val swatchName = item["name"]
            if (swatchName != null && swatchName !is String) {
                return Code.INVALID_JSON_SCHEMA.jsonFailure("Bad swatch name")
            }
            if (swatches.size >= MAX_SWATCHES) return Code.SWATCH_LIMIT_EXCEEDED.jsonFailure("Too many")
            swatches += ColorSwatch(argb, swatchName as? String ?: "")
        }
        return ColorPaletteParseResult(ColorPalette(nameValue as? String ?: "Untitled", columns, swatches), emptyList())
    }

    private fun Code.jsonFailure(message: String): ColorPaletteParseResult =
        ColorPaletteParseResult(ColorPalette(), listOf(ColorPaletteDiagnostic(this, 0, message)))
}

private fun String.exceedsMaxUtf8Bytes(): Boolean {
    val max = ColorPaletteCodec.MAX_INPUT_BYTES
    if (length > max) return true
    var bytes = 0
    var index = 0
    while (index < length) {
        val c = this[index]
        if (c.isHighSurrogate() && index + 1 < length && this[index + 1].isLowSurrogate()) {
            bytes += 4
            index += 2
        } else {
            bytes +=
                if (c.code <= 0x7F) {
                    1
                } else if (c.code <= 0x7FF) {
                    2
                } else {
                    3
                }
            index++
        }
        if (bytes > max) return true
    }
    return false
}

private class JsonScalar(
    val raw: String,
)

private class JsonSyntaxError(
    val position: Int,
    message: String,
) : Exception(message)

private class JsonParser(
    private val source: String,
) {
    private var index = 0
    private var depth = 0

    fun parse(): Any? {
        skipWhitespace()
        val value = parseValue()
        skipWhitespace()
        if (index != source.length) fail("Trailing content")
        return value
    }

    private fun parseValue(): Any? {
        if (index >= source.length) fail("Unexpected end of input")
        val c = source[index]
        return when {
            c == '{' || c == '[' -> parseContainer()
            c == '"' -> parseString()
            c == 't' || c == 'f' || c == 'n' -> parseLiteral()
            c == '-' || c.isDigit() -> parseNumber()
            else -> fail("Unexpected character '$c'")
        }
    }

    private fun parseLiteral(): Any? {
        val literal =
            if (source[index] == 't') {
                "true"
            } else if (source[index] == 'f') {
                "false"
            } else {
                "null"
            }
        expectLiteral(literal)
        return JsonScalar(literal)
    }

    private fun parseContainer(): Any {
        depth++
        if (depth > 16) fail("Nesting deeper than 16")
        val isObject = source[index] == '{'
        val close = if (isObject) '}' else ']'
        index++
        val entries = LinkedHashMap<String, Any?>()
        val items = mutableListOf<Any?>()
        skipWhitespace()
        if (peek() == close) {
            index++
        } else {
            while (true) {
                skipWhitespace()
                if (isObject) {
                    if (peek() != '"') fail("Expected object key")
                    val key = parseString()
                    if (entries.containsKey(key)) fail("Duplicate key '$key'")
                    skipWhitespace()
                    expect(':')
                    skipWhitespace()
                    entries[key] = parseValue()
                } else {
                    items += parseValue()
                }
                skipWhitespace()
                when (peek()) {
                    ',' -> {
                        index++
                    }

                    close -> {
                        index++
                        break
                    }

                    else -> {
                        fail("Expected ',' or '$close'")
                    }
                }
            }
        }
        depth--
        return if (isObject) entries else items
    }

    private fun parseString(): String {
        expect('"')
        val out = StringBuilder()
        while (index < source.length) {
            val c = source[index++]
            when {
                c == '"' -> {
                    return out.toString()
                }

                c == '\\' -> {
                    parseEscape(out)
                }

                c < ' ' -> {
                    fail("Unescaped control character")
                }

                c.isHighSurrogate() -> {
                    if (index >= source.length || !source[index].isLowSurrogate()) fail("Unpaired surrogate")
                    out.append(c).append(source[index++])
                }

                c.isLowSurrogate() -> {
                    fail("Unpaired surrogate")
                }

                else -> {
                    out.append(c)
                }
            }
        }
        fail("Unterminated string")
    }

    private fun parseEscape(out: StringBuilder) {
        if (index >= source.length) fail("Unterminated escape")
        when (val escape = source[index++]) {
            'u' -> parseUnicodeEscape(out)
            '"', '\\', '/' -> out.append(escape)
            'b' -> out.append('\b')
            'f' -> out.append('\u000C')
            'n' -> out.append('\n')
            'r' -> out.append('\r')
            't' -> out.append('\t')
            else -> fail("Invalid escape '\\$escape'")
        }
    }

    private fun parseUnicodeEscape(out: StringBuilder) {
        val first = readHex4()
        if (first in 0xD800..0xDBFF) {
            val paired = index + 1 < source.length && source[index] == '\\' && source[index + 1] == 'u'
            if (!paired) fail("Unpaired surrogate")
            index += 2
            val second = readHex4()
            if (second !in 0xDC00..0xDFFF) fail("Invalid surrogate pair")
            out.append(first.toChar()).append(second.toChar())
        } else if (first in 0xDC00..0xDFFF) {
            fail("Unpaired surrogate")
        } else {
            out.append(first.toChar())
        }
    }

    private fun readHex4(): Int {
        if (index + 4 > source.length) fail("Truncated unicode escape")
        return (0 until 4).fold(0) { acc, _ ->
            val digit = hexDigit(source[index++])
            if (digit < 0) fail("Invalid unicode escape")
            (acc shl 4) or digit
        }
    }

    private fun parseNumber(): JsonScalar {
        val start = index
        if (peek() == '-') index++
        val intStart = index
        while (peek().isDigit()) index++
        if (index == intStart || (index - intStart > 1 && source[intStart] == '0')) fail("Invalid number")
        if (peek() == '.') {
            index++
            val fractionStart = index
            while (peek().isDigit()) index++
            if (index == fractionStart) fail("Invalid fraction")
        }
        if (peek() == 'e' || peek() == 'E') {
            index++
            if (peek() == '+' || peek() == '-') index++
            val exponentStart = index
            while (peek().isDigit()) index++
            if (index == exponentStart) fail("Invalid exponent")
        }
        val raw = source.substring(start, index)
        if (!raw.toDouble().isFinite()) fail("Non-finite number")
        return JsonScalar(raw)
    }

    private fun skipWhitespace() {
        while (index < source.length && source[index] in " \t\n\r") index++
    }

    private fun peek(): Char = if (index < source.length) source[index] else '\u0000'

    private fun expect(expected: Char) {
        if (peek() != expected) fail("Expected '$expected'")
        index++
    }

    private fun expectLiteral(literal: String) {
        if (!source.startsWith(literal, index)) fail("Expected '$literal'")
        index += literal.length
    }

    private fun fail(message: String): Nothing = throw JsonSyntaxError(index, message)
}

private fun hexDigit(c: Char): Int = "0123456789abcdef".indexOf(c.lowercaseChar())
