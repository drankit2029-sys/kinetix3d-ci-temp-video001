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
        val channels = if (includeAlpha) listOf(red, green, blue, alpha) else listOf(red, green, blue)
        return channels.joinToString("", "#") { "%02X".format(it) }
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

private val ESCAPE_CHARS = mapOf('b' to '\b', 'f' to '\u000C', 'n' to '\n', 'r' to '\r', 't' to '\t')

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

        fun fail(diagnostic: ColorPaletteDiagnostic): ColorPaletteParseResult {
            diagnostics += diagnostic
            return ColorPaletteParseResult(ColorPalette(name, columns, swatches.toList()), diagnostics.toList())
        }

        val lines = input.lines()
        val headerIndex = lines.indexOfFirst { it.isNotBlank() }
        if (lines[headerIndex].trim() != "GIMP Palette") return fail(Code.INVALID_HEADER.diag(headerIndex + 1))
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
                val headerTokens = line.split(WHITESPACE)
                if (headerTokens.size >= 3 && (0..2).all { INTEGER_TOKEN.matches(headerTokens[it]) }) {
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
            if (tokens.size < 3) return fail(Code.MALFORMED_COLOR_LINE.diag(lineNo))
            val channels = IntArray(3)
            for (channel in 0..2) {
                val token = tokens[channel]
                if (!INTEGER_TOKEN.matches(token)) return fail(Code.MALFORMED_COLOR_LINE.diag(lineNo))
                val value = token.toLongOrNull()
                if (value == null || value !in 0L..255L) return fail(Code.CHANNEL_OUT_OF_RANGE.diag(lineNo))
                channels[channel] = value.toInt()
            }
            if (swatches.size >= MAX_SWATCHES) return fail(Code.SWATCH_LIMIT_EXCEEDED.diag(lineNo))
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
            sanitizeGplText(swatch.name).takeIf { it.isNotEmpty() }?.let { out.append('\t').append(it) }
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

        fun fail(diagnostic: ColorPaletteDiagnostic): ColorPaletteParseResult =
            ColorPaletteParseResult(
                ColorPalette(defaultName, swatches = swatches.toList()),
                diagnostics + diagnostic,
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
            if (line.startsWith("//") || line.startsWith(";") || line == "#") continue
            if (line.startsWith("#") && line.length > 1 && line[1].isWhitespace()) continue
            val boundary = line.indexOfFirst { it == ',' || it.isWhitespace() }.let { if (it < 0) line.length else it }
            val argb = parseCssHex(line.substring(0, boundary)) ?: return fail(Code.INVALID_HEX_COLOR.diag(lineNo))
            if (swatches.size >= MAX_SWATCHES) return fail(Code.SWATCH_LIMIT_EXCEEDED.diag(lineNo))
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
                return Code.MALFORMED_JSON.jsonFailure(line, "Malformed JSON")
            }
        return decodePaletteJson(root)
    }

    fun exportJson(palette: ColorPalette): String {
        val out = StringBuilder("{\"name\":\"").append(escapeJson(palette.name)).append('"')
        out.append(",\"columns\":").append(maxOf(0, palette.columns)).append(",\"swatches\":[")
        palette.swatches.forEachIndexed { index, swatch ->
            if (index > 0) out.append(',')
            out.append("{\"argb\":\"").append(String.format(Locale.US, "#%08X", swatch.argb)).append('"')
            out.append(",\"name\":\"").append(escapeJson(swatch.name)).append("\"}")
        }
        return out.append("]}").toString()
    }

    fun deduplicate(
        palette: ColorPalette,
        preserveFirst: Boolean = true,
    ): ColorPalette {
        val source = if (preserveFirst) palette.swatches else palette.swatches.reversed()
        val kept = source.distinctBy { it.argb }
        return palette.copy(swatches = if (preserveFirst) kept else kept.reversed())
    }

    fun sortByLuminance(
        palette: ColorPalette,
        ascending: Boolean = true,
    ): ColorPalette {
        val cmp = compareBy<ColorSwatch> { relativeLuminance(it.argb) }
        return palette.copy(swatches = palette.swatches.sortedWith(if (ascending) cmp else cmp.reversed()))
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

    private fun precheckInput(input: String): ColorPaletteParseResult? =
        when {
            input.exceedsMaxUtf8Bytes() -> earlyFailure(Code.INPUT_TOO_LARGE)
            input.isBlank() -> earlyFailure(Code.EMPTY_INPUT)
            else -> null
        }

    private fun Code.diag(line: Int): ColorPaletteDiagnostic = ColorPaletteDiagnostic(this, line, name)

    private fun earlyFailure(code: ColorPaletteDiagnosticCode): ColorPaletteParseResult =
        ColorPaletteParseResult(ColorPalette(), listOf(ColorPaletteDiagnostic(code, 0, code.name)))

    private fun parseCssHex(token: String): Int? {
        if (!token.startsWith("#")) return null
        val hex = token.substring(1)
        if (hex.length !in setOf(3, 4, 6, 8)) return null
        val digits = hex.map { hexDigit(it) }
        if (digits.any { it < 0 }) return null

        fun pair(index: Int): Int = (digits[index] shl 4) or digits[index + 1]

        fun expand(index: Int): Int = digits[index] * 0x11
        return when (hex.length) {
            3 -> OPAQUE_ALPHA or (expand(0) shl 16) or (expand(1) shl 8) or expand(2)
            4 -> (expand(3) shl 24) or (expand(0) shl 16) or (expand(1) shl 8) or expand(2)
            6 -> OPAQUE_ALPHA or (pair(0) shl 16) or (pair(2) shl 8) or pair(4)
            else -> (pair(6) shl 24) or (pair(0) shl 16) or (pair(2) shl 8) or pair(4)
        }
    }

    private fun flatten(text: String): String = text.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ')

    private fun sanitizeGplText(text: String): String = flatten(text).trim()

    private fun sanitizeHexName(name: String): String =
        flatten(name).trimStart { it == ',' || it.isWhitespace() }.trimEnd()

    private fun linearChannel(channel: Int): Double {
        val c = channel / 255.0
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun parseColumnCount(raw: String): Int? =
        if (COLUMN_COUNT.matches(raw)) raw.toIntOrNull()?.takeIf { it >= 0 } else null

    private fun parseArgbHex(value: String): Int? {
        val hex = value.removePrefix("#")
        if (hex.length == value.length || (hex.length != 6 && hex.length != 8)) return null
        if (hex.any { hexDigit(it) < 0 }) return null
        val packed = hex.fold(0) { acc, c -> (acc shl 4) or hexDigit(c) }
        return if (hex.length == 6) packed or OPAQUE_ALPHA else packed
    }

    private fun escapeJson(raw: String): String {
        val out = StringBuilder(raw.length)
        var index = 0
        while (index < raw.length) {
            val c = raw[index]
            val low = if (index + 1 < raw.length) raw[index + 1] else '\u0000'
            when {
                c == '"' || c == '\\' -> out.append('\\').append(c)
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c == '\b' -> out.append("\\b")
                c == '\u000C' -> out.append("\\f")
                c < ' ' -> out.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                c.isHighSurrogate() && low.isLowSurrogate() -> out.append(c).append(raw[++index])
                c.isHighSurrogate() || c.isLowSurrogate() -> out.append("\\uFFFD")
                else -> out.append(c)
            }
            index++
        }
        return out.toString()
    }

    private fun decodePaletteJson(root: Any?): ColorPaletteParseResult {
        if (root !is Map<*, *>) return Code.INVALID_JSON_SCHEMA.jsonFailure(0, "Root must be an object")
        val unknown = root.keys.firstOrNull { it != "name" && it != "columns" && it != "swatches" }
        if (unknown != null) return Code.INVALID_JSON_SCHEMA.jsonFailure(0, "Unknown key")
        val nameValue = root["name"]
        if (nameValue != null && nameValue !is String) return Code.INVALID_JSON_SCHEMA.jsonFailure(0, "Bad name")
        val cv = root["columns"]
        if (cv != null && cv !is JsonScalar) return Code.INVALID_JSON_SCHEMA.jsonFailure(0, "Bad columns")
        val columns = if (cv == null) 0 else parseColumnCount((cv as JsonScalar).raw) ?: -1
        if (columns < 0) return Code.INVALID_JSON_SCHEMA.jsonFailure(0, "Bad columns")
        val swatchesValue = root["swatches"] ?: return Code.INVALID_JSON_SCHEMA.jsonFailure(0, "Missing swatches")
        if (swatchesValue !is List<*>) return Code.INVALID_JSON_SCHEMA.jsonFailure(0, "Bad swatches")
        val swatches = mutableListOf<ColorSwatch>()
        for (item in swatchesValue) {
            if (item !is Map<*, *>) return Code.INVALID_JSON_SCHEMA.jsonFailure(0, "Bad swatch")
            val unknownKey = item.keys.firstOrNull { it != "argb" && it != "name" }
            if (unknownKey != null) return Code.INVALID_JSON_SCHEMA.jsonFailure(0, "Unknown swatch key")
            val argbValue = item["argb"] as? String ?: return Code.INVALID_JSON_SCHEMA.jsonFailure(0, "Bad argb")
            val argb = parseArgbHex(argbValue) ?: return Code.INVALID_JSON_SCHEMA.jsonFailure(0, "Bad argb")
            val swatchName = item["name"]
            if (swatchName != null && swatchName !is String) return Code.INVALID_JSON_SCHEMA.jsonFailure(0, "Bad name")
            if (swatches.size >= MAX_SWATCHES) return Code.SWATCH_LIMIT_EXCEEDED.jsonFailure(0, "Too many")
            swatches += ColorSwatch(argb, swatchName as? String ?: "")
        }
        return ColorPaletteParseResult(ColorPalette(nameValue as? String ?: "Untitled", columns, swatches), emptyList())
    }

    private fun Code.jsonFailure(
        line: Int,
        message: String,
    ): ColorPaletteParseResult =
        ColorPaletteParseResult(ColorPalette(), listOf(ColorPaletteDiagnostic(this, line, message)))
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
        return parseValue().also {
            skipWhitespace()
            if (index != source.length) fail("Trailing content")
        }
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
        if (!source.startsWith(literal, index)) fail("Expected '$literal'")
        index += literal.length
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
        if (peek() != close) {
            while (true) {
                skipWhitespace()
                if (isObject) parseObjectEntry(entries) else items += parseValue()
                skipWhitespace()
                if (peek() == close) break
                expect(',')
            }
        }
        index++
        depth--
        return if (isObject) entries else items
    }

    private fun parseObjectEntry(entries: MutableMap<String, Any?>) {
        if (peek() != '"') fail("Expected object key")
        val key = parseString()
        if (entries.containsKey(key)) fail("Duplicate key '$key'")
        skipWhitespace()
        expect(':')
        skipWhitespace()
        entries[key] = parseValue()
    }

    private fun parseString(): String {
        expect('"')
        val out = StringBuilder()
        while (index < source.length) {
            val c = source[index++]
            when {
                c == '"' -> return out.toString()
                c == '\\' -> parseEscape(out)
                c < ' ' -> fail("Unescaped control character")
                c.isHighSurrogate() -> appendSurrogatePair(out, c)
                c.isLowSurrogate() -> fail("Unpaired surrogate")
                else -> out.append(c)
            }
        }
        fail("Unterminated string")
    }

    private fun appendSurrogatePair(
        out: StringBuilder,
        high: Char,
    ) {
        if (index >= source.length || !source[index].isLowSurrogate()) fail("Unpaired surrogate")
        out.append(high).append(source[index++])
    }

    private fun parseEscape(out: StringBuilder) {
        val escape = source.getOrNull(index++) ?: fail("Unterminated escape")
        when (escape) {
            'u' -> parseUnicodeEscape(out)
            '"', '\\', '/' -> out.append(escape)
            'b', 'f', 'n', 'r', 't' -> out.append(ESCAPE_CHARS.getValue(escape))
            else -> fail("Invalid escape '\\$escape'")
        }
    }

    private fun parseUnicodeEscape(out: StringBuilder) {
        val first = readHex4()
        if (first in 0xD800..0xDBFF) {
            if (index + 1 >= source.length || source[index] != '\\' || source[index + 1] != 'u') fail("Unpaired")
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
        var value = 0
        repeat(4) { value = (value shl 4) or hexDigit(source[index++]).also { if (it < 0) fail("Invalid escape") } }
        return value
    }

    private fun readDigits(): Int {
        val start = index
        while (peek().isDigit()) index++
        return index - start
    }

    private fun parseNumber(): JsonScalar {
        val start = index
        if (peek() == '-') index++
        val intDigits = readDigits()
        if (intDigits == 0 || (intDigits > 1 && source[index - intDigits] == '0')) fail("Invalid number")
        if (peek() == '.') {
            index++
            if (readDigits() == 0) fail("Invalid fraction")
        }
        if (peek() == 'e' || peek() == 'E') {
            index++
            if (peek() == '+' || peek() == '-') index++
            if (readDigits() == 0) fail("Invalid exponent")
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

    private fun fail(message: String): Nothing = throw JsonSyntaxError(index, message)
}

private fun hexDigit(c: Char): Int = "0123456789abcdef".indexOf(c.lowercaseChar())
