package com.kinetix3d.ui.workspace

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

/** Schema version of every BSP layout / custom preset document. */
const val BSP_SCHEMA_VERSION = 1

/** Maximum JSON nesting depth accepted by the BSP decoder. */
const val BSP_JSON_MAX_DEPTH = 32

private const val KEY_SCHEMA_VERSION = "schemaVersion"
private const val KEY_FORM_FACTOR = "formFactor"
private const val KEY_ROOT = "root"
private const val KEY_PRESETS = "presets"
private const val KEY_KIND = "kind"
private const val KEY_PANE_ID = "paneId"
private const val KEY_PANE_TYPE = "paneType"
private const val KEY_SPLIT_ID = "splitId"
private const val KEY_AXIS = "axis"
private const val KEY_RATIO = "ratio"
private const val KEY_FIRST = "first"
private const val KEY_SECOND = "second"
private const val KEY_ID = "id"
private const val KEY_NAME = "name"
private const val KEY_SAVED_AT = "savedAtEpochMs"
private const val KIND_LEAF = "leaf"
private const val KIND_SPLIT = "split"

private data class BspLayoutDocument(
    val formFactor: WorkspaceFormFactor,
    val root: WorkspaceBspNode,
)

/** Serializes [formFactor] + [root] as a compact RFC 8259 JSON layout document. */
fun encode(
    formFactor: WorkspaceFormFactor,
    root: WorkspaceBspNode,
): String =
    buildString {
        append('{')
        append('"').append(KEY_SCHEMA_VERSION).append("\":").append(BSP_SCHEMA_VERSION)
        append(",\"").append(KEY_FORM_FACTOR).append("\":").append(encodeJsonString(formFactor.name))
        append(",\"").append(KEY_ROOT).append("\":").append(encodeNode(root))
        append('}')
    }

/**
 * Parses a layout document, validating schema version, nesting depth, enum names
 * and the tree itself (via [validateAndNormalize]). Returns null on any corruption.
 */
fun decodeOrNull(json: String): WorkspaceBspNode? = decodeLayoutOrNull(json)?.root

/** Decodes [json] for [formFactor], falling back to the canonical preset on any mismatch. */
fun decodeOrDefault(
    json: String?,
    formFactor: WorkspaceFormFactor,
): WorkspaceBspNode {
    if (json == null) return defaultWorkspaceBspTree(formFactor)
    val document = decodeLayoutOrNull(json) ?: return defaultWorkspaceBspTree(formFactor)
    return if (document.formFactor == formFactor) document.root else defaultWorkspaceBspTree(formFactor)
}

/** Per-form-factor layout file inside the app layouts directory. */
fun layoutFile(
    layoutsDir: File,
    formFactor: WorkspaceFormFactor,
): File = File(layoutsDir, "bsp_${formFactor.name.lowercase(Locale.US)}.json")

/**
 * Atomically persists [root] for [formFactor]: writes a unique temp file in
 * [layoutsDir], fsyncs it, then moves it over the target with ATOMIC_MOVE
 * (REPLACE_EXISTING fallback). Blocking; callers serialize IO themselves.
 */
fun writeAtomic(
    layoutsDir: File,
    formFactor: WorkspaceFormFactor,
    root: WorkspaceBspNode,
) {
    layoutsDir.mkdirs()
    writeTextAtomic(layoutFile(layoutsDir, formFactor), encode(formFactor, root))
}

/** Reads the persisted layout for [formFactor], falling back to its canonical preset. */
fun readOrDefault(
    layoutsDir: File,
    formFactor: WorkspaceFormFactor,
): WorkspaceBspNode {
    val file = layoutFile(layoutsDir, formFactor)
    val json =
        try {
            if (file.isFile) file.readText(Charsets.UTF_8) else null
        } catch (error: IOException) {
            null
        }
    return decodeOrDefault(json, formFactor)
}

/** Serializes user-saved presets as a compact RFC 8259 JSON document. */
fun encodeCustomPresets(presets: List<BspCustomPreset>): String =
    buildString {
        append('{')
        append('"').append(KEY_SCHEMA_VERSION).append("\":").append(BSP_SCHEMA_VERSION)
        append(",\"").append(KEY_PRESETS).append("\":[")
        presets.forEachIndexed { index, preset ->
            if (index > 0) append(',')
            append('{')
            append('"').append(KEY_ID).append("\":").append(encodeJsonString(preset.id))
            append(",\"").append(KEY_NAME).append("\":").append(encodeJsonString(preset.name))
            append(",\"").append(KEY_FORM_FACTOR).append("\":").append(encodeJsonString(preset.formFactor.name))
            append(",\"").append(KEY_SAVED_AT).append("\":").append(preset.savedAtEpochMs)
            append(",\"").append(KEY_ROOT).append("\":").append(encodeNode(preset.root))
            append('}')
        }
        append("]}")
    }

/**
 * Parses user-saved presets. Corrupt entries are skipped, names are sanitized,
 * trees are normalized, entries for another [expectedFormFactor] are filtered,
 * duplicate ids keep the newest [BspCustomPreset.savedAtEpochMs], and only the
 * newest [BSP_MAX_CUSTOM_PRESETS_PER_FORM_FACTOR] survive (ascending by timestamp).
 */
fun decodeCustomPresets(
    json: String,
    expectedFormFactor: WorkspaceFormFactor? = null,
): List<BspCustomPreset> {
    val parsed =
        try {
            JsonParser(json).parse()
        } catch (error: IllegalArgumentException) {
            return emptyList()
        }
    val document = parsed as? JsonValue.Obj ?: return emptyList()
    if (document.int(KEY_SCHEMA_VERSION) != BSP_SCHEMA_VERSION) return emptyList()
    val entries = (document[KEY_PRESETS] as? JsonValue.Arr)?.items ?: return emptyList()
    val decoded = entries.mapNotNull { decodePresetEntry(it, expectedFormFactor) }
    val newestById = LinkedHashMap<String, BspCustomPreset>()
    for (preset in decoded) {
        val existing = newestById[preset.id]
        if (existing == null || preset.savedAtEpochMs >= existing.savedAtEpochMs) {
            newestById[preset.id] = preset
        }
    }
    return newestById.values
        .sortedBy { it.savedAtEpochMs }
        .takeLast(BSP_MAX_CUSTOM_PRESETS_PER_FORM_FACTOR)
}

/** Per-form-factor custom preset file inside the app layouts directory. */
fun customPresetsFile(
    layoutsDir: File,
    formFactor: WorkspaceFormFactor,
): File = File(layoutsDir, "bsp_custom_presets_${formFactor.name.lowercase(Locale.US)}.json")

/**
 * Atomically persists [presets] for [formFactor] using the same temp-file +
 * fsync + atomic-move protocol as [writeAtomic]. Blocking pure-JVM helper.
 */
fun writeCustomPresetsAtomic(
    layoutsDir: File,
    formFactor: WorkspaceFormFactor,
    presets: List<BspCustomPreset>,
) {
    layoutsDir.mkdirs()
    writeTextAtomic(customPresetsFile(layoutsDir, formFactor), encodeCustomPresets(presets))
}

/** Reads the persisted custom presets for [formFactor]; empty when absent or corrupt. */
fun readCustomPresets(
    layoutsDir: File,
    formFactor: WorkspaceFormFactor,
): List<BspCustomPreset> {
    val file = customPresetsFile(layoutsDir, formFactor)
    val json =
        try {
            if (file.isFile) file.readText(Charsets.UTF_8) else null
        } catch (error: IOException) {
            null
        } ?: return emptyList()
    return decodeCustomPresets(json, expectedFormFactor = formFactor)
}

private fun decodeLayoutOrNull(json: String): BspLayoutDocument? {
    val parsed =
        try {
            JsonParser(json).parse()
        } catch (error: IllegalArgumentException) {
            return null
        }
    val document = parsed as? JsonValue.Obj ?: return null
    if (document.int(KEY_SCHEMA_VERSION) != BSP_SCHEMA_VERSION) return null
    val formFactor = document.string(KEY_FORM_FACTOR)?.let(::parseFormFactor) ?: return null
    val root = document[KEY_ROOT]?.let(::decodeNode) ?: return null
    return BspLayoutDocument(formFactor, root.validateAndNormalize())
}

private fun decodePresetEntry(
    value: JsonValue,
    expectedFormFactor: WorkspaceFormFactor?,
): BspCustomPreset? {
    val entry = value as? JsonValue.Obj ?: return null
    val id = entry.string(KEY_ID)?.takeIf { it.isNotBlank() } ?: return null
    val formFactor = entry.string(KEY_FORM_FACTOR)?.let(::parseFormFactor) ?: return null
    if (expectedFormFactor != null && formFactor != expectedFormFactor) return null
    val name = sanitizeBspPresetName(entry.string(KEY_NAME) ?: "")
    val savedAtEpochMs = entry.long(KEY_SAVED_AT) ?: return null
    val root = entry[KEY_ROOT]?.let(::decodeNode) ?: return null
    return BspCustomPreset(
        id = id,
        name = name,
        formFactor = formFactor,
        root = root.validateAndNormalize(),
        savedAtEpochMs = savedAtEpochMs,
    )
}

private fun parseFormFactor(name: String): WorkspaceFormFactor? =
    WorkspaceFormFactor.entries.firstOrNull { it.name == name }

private fun parsePaneType(name: String): WorkspacePaneType? {
    if (name == "STAGE_3D_GLSL") return WorkspacePaneType.INSPECTOR_FX
    return WorkspacePaneType.entries.firstOrNull { it.name == name }
}

private fun parseAxis(name: String): BspSplitAxis? = BspSplitAxis.entries.firstOrNull { it.name == name }

private fun decodeNode(value: JsonValue): WorkspaceBspNode? {
    val entry = value as? JsonValue.Obj ?: return null
    return when (entry.string(KEY_KIND)) {
        KIND_LEAF -> {
            val paneId = entry.string(KEY_PANE_ID) ?: return null
            val type = entry.string(KEY_PANE_TYPE)?.let(::parsePaneType) ?: return null
            WorkspaceBspNode.Leaf(paneId, type)
        }

        KIND_SPLIT -> {
            val splitId = entry.string(KEY_SPLIT_ID) ?: return null
            val axis = entry.string(KEY_AXIS)?.let(::parseAxis) ?: return null
            val ratio = entry.float(KEY_RATIO) ?: return null
            val first = entry[KEY_FIRST]?.let(::decodeNode) ?: return null
            val second = entry[KEY_SECOND]?.let(::decodeNode) ?: return null
            WorkspaceBspNode.Split(splitId, axis, ratio, first, second)
        }

        else -> {
            null
        }
    }
}

private fun encodeNode(node: WorkspaceBspNode): String =
    when (node) {
        is WorkspaceBspNode.Leaf -> {
            buildString {
                append('{')
                append('"')
                    .append(KEY_KIND)
                    .append("\":\"")
                    .append(KIND_LEAF)
                    .append('"')
                append(",\"").append(KEY_PANE_ID).append("\":").append(encodeJsonString(node.paneId))
                append(",\"").append(KEY_PANE_TYPE).append("\":").append(encodeJsonString(node.type.name))
                append('}')
            }
        }

        is WorkspaceBspNode.Split -> {
            buildString {
                append('{')
                append('"')
                    .append(KEY_KIND)
                    .append("\":\"")
                    .append(KIND_SPLIT)
                    .append('"')
                append(",\"").append(KEY_SPLIT_ID).append("\":").append(encodeJsonString(node.splitId))
                append(",\"").append(KEY_AXIS).append("\":").append(encodeJsonString(node.axis.name))
                append(",\"").append(KEY_RATIO).append("\":").append(String.format(Locale.US, "%.4f", node.ratio))
                append(",\"").append(KEY_FIRST).append("\":").append(encodeNode(node.first))
                append(",\"").append(KEY_SECOND).append("\":").append(encodeNode(node.second))
                append('}')
            }
        }
    }

private fun encodeJsonString(value: String): String =
    buildString(value.length + 2) {
        append('"')
        for (char in value) {
            when (char) {
                '\\' -> {
                    append("\\\\")
                }

                '"' -> {
                    append("\\\"")
                }

                else -> {
                    if (char < ' ') {
                        append("\\u").append(String.format(Locale.US, "%04x", char.code))
                    } else {
                        append(char)
                    }
                }
            }
        }
        append('"')
    }

private fun writeTextAtomic(
    target: File,
    content: String,
) {
    val directory = target.parentFile ?: return
    directory.mkdirs()
    val tempFile = File.createTempFile("${target.name}.", ".tmp", directory)
    try {
        FileOutputStream(tempFile).use { output ->
            output.write(content.toByteArray(Charsets.UTF_8))
            output.flush()
            output.fd.sync()
        }
        val source = tempFile.toPath()
        val destination = target.toPath()
        try {
            Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE)
        } catch (error: AtomicMoveNotSupportedException) {
            Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        if (tempFile.exists()) {
            tempFile.delete()
        }
    }
}

private sealed interface JsonValue {
    data class Obj(
        val entries: Map<String, JsonValue>,
    ) : JsonValue

    data class Arr(
        val items: List<JsonValue>,
    ) : JsonValue

    data class Str(
        val value: String,
    ) : JsonValue

    data class Num(
        val raw: String,
    ) : JsonValue

    data class Bool(
        val value: Boolean,
    ) : JsonValue

    data object Null : JsonValue
}

private fun JsonValue.Obj.string(key: String): String? = (this[key] as? JsonValue.Str)?.value

private fun JsonValue.Obj.int(key: String): Int? = (this[key] as? JsonValue.Num)?.raw?.toIntOrNull()

private fun JsonValue.Obj.long(key: String): Long? = (this[key] as? JsonValue.Num)?.raw?.toLongOrNull()

private fun JsonValue.Obj.float(key: String): Float? = (this[key] as? JsonValue.Num)?.raw?.toFloatOrNull()

private operator fun JsonValue.Obj.get(key: String): JsonValue? = entries[key]

private class JsonParser(
    private val source: String,
) {
    private var index = 0
    private var depth = 0

    fun parse(): JsonValue {
        skipWhitespace()
        val value = parseValue()
        skipWhitespace()
        if (index != source.length) fail("trailing content")
        return value
    }

    private fun parseValue(): JsonValue {
        if (index >= source.length) fail("unexpected end of input")
        return when (val char = source[index]) {
            '{' -> {
                parseObject()
            }

            '[' -> {
                parseArray()
            }

            '"' -> {
                JsonValue.Str(parseString())
            }

            't' -> {
                expectLiteral("true")
                JsonValue.Bool(true)
            }

            'f' -> {
                expectLiteral("false")
                JsonValue.Bool(false)
            }

            'n' -> {
                expectLiteral("null")
                JsonValue.Null
            }

            else -> {
                if (char == '-' || char.isDigit()) parseNumber() else fail("unexpected '$char'")
            }
        }
    }

    private fun parseObject(): JsonValue {
        enterContainer()
        index++
        val entries = LinkedHashMap<String, JsonValue>()
        skipWhitespace()
        if (peek() == '}') {
            index++
            leaveContainer()
            return JsonValue.Obj(entries)
        }
        while (true) {
            skipWhitespace()
            if (peek() != '"') fail("expected object key")
            val key = parseString()
            skipWhitespace()
            expect(':')
            skipWhitespace()
            entries[key] = parseValue()
            skipWhitespace()
            when (peek()) {
                ',' -> {
                    index++
                }

                '}' -> {
                    index++
                    break
                }

                else -> {
                    fail("expected ',' or '}'")
                }
            }
        }
        leaveContainer()
        return JsonValue.Obj(entries)
    }

    private fun parseArray(): JsonValue {
        enterContainer()
        index++
        val items = mutableListOf<JsonValue>()
        skipWhitespace()
        if (peek() == ']') {
            index++
            leaveContainer()
            return JsonValue.Arr(items)
        }
        while (true) {
            skipWhitespace()
            items += parseValue()
            skipWhitespace()
            when (peek()) {
                ',' -> {
                    index++
                }

                ']' -> {
                    index++
                    break
                }

                else -> {
                    fail("expected ',' or ']'")
                }
            }
        }
        leaveContainer()
        return JsonValue.Arr(items)
    }

    private fun parseString(): String {
        expect('"')
        val builder = StringBuilder()
        while (index < source.length) {
            val char = source[index++]
            when {
                char == '"' -> {
                    return builder.toString()
                }

                char == '\\' -> {
                    if (index >= source.length) fail("unterminated escape")
                    when (val escape = source[index++]) {
                        '"' -> builder.append('"')
                        '\\' -> builder.append('\\')
                        '/' -> builder.append('/')
                        'b' -> builder.append('\b')
                        'f' -> builder.append('\u000C')
                        'n' -> builder.append('\n')
                        'r' -> builder.append('\r')
                        't' -> builder.append('\t')
                        'u' -> builder.append(parseUnicodeEscape())
                        else -> fail("unrecognized escape '\\$escape'")
                    }
                }

                char < ' ' -> {
                    fail("raw control character in string")
                }

                else -> {
                    builder.append(char)
                }
            }
        }
        fail("unterminated string")
    }

    private fun parseUnicodeEscape(): Char {
        if (index + 4 > source.length) fail("truncated unicode escape")
        var code = 0
        repeat(4) {
            val digit = hexDigit(source[index++])
            if (digit < 0) fail("invalid unicode escape")
            code = code * 16 + digit
        }
        return code.toChar()
    }

    private fun parseNumber(): JsonValue.Num {
        val start = index
        if (peek() == '-') index++
        if (peek() == '0') {
            index++
        } else {
            if (!isDigit(peek())) fail("invalid number")
            while (isDigit(peek())) index++
        }
        if (peek() == '.') {
            index++
            if (!isDigit(peek())) fail("invalid fraction")
            while (isDigit(peek())) index++
        }
        if (peek() == 'e' || peek() == 'E') {
            index++
            if (peek() == '+' || peek() == '-') index++
            if (!isDigit(peek())) fail("invalid exponent")
            while (isDigit(peek())) index++
        }
        return JsonValue.Num(source.substring(start, index))
    }

    private fun expectLiteral(literal: String) {
        if (!source.startsWith(literal, index)) fail("expected '$literal'")
        index += literal.length
    }

    private fun enterContainer() {
        depth++
        if (depth > BSP_JSON_MAX_DEPTH) fail("maximum nesting depth exceeded")
    }

    private fun leaveContainer() {
        depth--
    }

    private fun expect(char: Char) {
        if (peek() != char) fail("expected '$char'")
        index++
    }

    private fun peek(): Char? = if (index < source.length) source[index] else null

    private fun isDigit(char: Char?): Boolean = char != null && char in '0'..'9'

    private fun hexDigit(char: Char): Int =
        when (char) {
            in '0'..'9' -> char - '0'
            in 'a'..'f' -> char - 'a' + 10
            in 'A'..'F' -> char - 'A' + 10
            else -> -1
        }

    private fun skipWhitespace() {
        while (index < source.length && source[index].isWhitespace()) index++
    }

    private fun fail(message: String): Nothing = throw IllegalArgumentException("BSP JSON: $message at $index")
}
