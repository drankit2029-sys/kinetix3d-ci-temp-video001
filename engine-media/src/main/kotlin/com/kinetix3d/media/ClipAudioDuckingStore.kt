package com.kinetix3d.media

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Sidecar audio metadata that has no home in the canonical
 * `ClipNode.audio: ClipAudioSpec` (volumeDb/pan/fadeInUs/fadeOutUs/isMuted stay
 * owned by Protected-6 ProjectState.kt): selectable fade curve, sidechain
 * ducking role and ducking depth. Persisted per project as
 * `<projectId>.audioduck.json` next to `<projectId>.kproj`.
 */
data class ClipAudioDuckingConfig(
    val fadeCurve: FadeCurveType = FadeCurveType.RAISED_COSINE,
    val duckingRole: AudioDuckingRole = AudioDuckingRole.NONE,
    val duckGainDb: Float = -12f, // clamped -36f..0f
)

/**
 * Minimal deterministic JSON codec + atomic sidecar persistence for
 * [ClipAudioDuckingConfig]. 100% pure Kotlin/JVM (java.io/java.nio only).
 * [save] must be called off Dispatchers.Main (Dispatchers.IO).
 */
object ClipAudioDuckingStore {
    private const val SUFFIX = ".audioduck.json"
    private const val DEFAULT_DUCK_GAIN_DB = -12f

    fun fileFor(
        projectsDir: File,
        projectId: String,
    ): File = File(projectsDir, "$projectId$SUFFIX")

    /** Deterministic (sorted clip IDs) JSON encoding. */
    fun encode(map: Map<String, ClipAudioDuckingConfig>): String {
        val sb = StringBuilder()
        sb.append('{')
        var first = true
        for (clipId in map.keys.sorted()) {
            if (!first) sb.append(',')
            first = false
            val cfg = map.getValue(clipId)
            sb.append(quote(clipId)).append(':').append('{')
            sb.append("\"fadeCurve\":").append(quote(cfg.fadeCurve.name)).append(',')
            sb.append("\"duckingRole\":").append(quote(cfg.duckingRole.name)).append(',')
            sb.append("\"duckGainDb\":").append(sanitizeDuckGain(cfg.duckGainDb))
            sb.append('}')
        }
        sb.append('}')
        return sb.toString()
    }

    /** Decodes [json]; unknown keys are ignored and corrupt/empty input yields [emptyMap]. */
    fun decode(json: String): Map<String, ClipAudioDuckingConfig> {
        if (json.isBlank()) return emptyMap()
        return runCatching {
            val parser = MiniJson(json)
            parser.consume('{')
            val result = LinkedHashMap<String, ClipAudioDuckingConfig>()
            if (parser.peek() == '}') {
                parser.consume('}')
            } else {
                while (true) {
                    val clipId = parser.parseString()
                    parser.consume(':')
                    parser.consume('{')
                    var fadeCurve = FadeCurveType.RAISED_COSINE
                    var duckingRole = AudioDuckingRole.NONE
                    var duckGainDb = DEFAULT_DUCK_GAIN_DB
                    if (parser.peek() == '}') {
                        parser.consume('}')
                    } else {
                        while (true) {
                            val field = parser.parseString()
                            parser.consume(':')
                            when (field) {
                                "fadeCurve" -> {
                                    fadeCurve =
                                        runCatching { FadeCurveType.valueOf(parser.parseString()) }
                                            .getOrDefault(FadeCurveType.RAISED_COSINE)
                                }

                                "duckingRole" -> {
                                    duckingRole =
                                        runCatching { AudioDuckingRole.valueOf(parser.parseString()) }
                                            .getOrDefault(AudioDuckingRole.NONE)
                                }

                                "duckGainDb" -> {
                                    duckGainDb = parser.parseNumber().toFloat()
                                }

                                else -> {
                                    parser.skipValue()
                                }
                            }
                            when (parser.peek()) {
                                ',' -> {
                                    parser.consume(',')
                                }

                                '}' -> {
                                    parser.consume('}')
                                    break
                                }

                                else -> {
                                    error("expected , or } in clip entry")
                                }
                            }
                        }
                    }
                    result[clipId] = ClipAudioDuckingConfig(fadeCurve, duckingRole, sanitizeDuckGain(duckGainDb))
                    when (parser.peek()) {
                        ',' -> {
                            parser.consume(',')
                        }

                        '}' -> {
                            parser.consume('}')
                            break
                        }

                        else -> {
                            error("expected , or } at top level")
                        }
                    }
                }
            }
            if (parser.hasMore()) error("trailing data")
            result
        }.getOrDefault(emptyMap())
    }

    /** Reads the sidecar for [projectId]; missing/corrupt files yield [emptyMap]. */
    fun load(
        projectsDir: File,
        projectId: String,
    ): Map<String, ClipAudioDuckingConfig> {
        val file = fileFor(projectsDir, projectId)
        if (!file.isFile) return emptyMap()
        return runCatching { decode(file.readText(Charsets.UTF_8)) }.getOrDefault(emptyMap())
    }

    /**
     * Atomically publishes [map] to `<projectId>.audioduck.json`: writes a
     * unique `.tmp` file, fsyncs it, then moves it into place (ATOMIC_MOVE with
     * a non-atomic REPLACE_EXISTING fallback). Mirrors ProjectStore's
     * tmp-then-publish pattern.
     */
    fun save(
        projectsDir: File,
        projectId: String,
        map: Map<String, ClipAudioDuckingConfig>,
    ) {
        projectsDir.mkdirs()
        val target = fileFor(projectsDir, projectId)
        val tmp = Files.createTempFile(projectsDir.toPath(), "$projectId$SUFFIX.", ".tmp").toFile()
        try {
            FileOutputStream(tmp).use { out ->
                out.write(encode(map).toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { if (tmp.exists()) tmp.delete() }
        }
    }

    private fun sanitizeDuckGain(db: Float): Float = if (!db.isFinite()) DEFAULT_DUCK_GAIN_DB else db.coerceIn(-36f, 0f)

    private fun quote(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (c in value) {
            when (c) {
                '"' -> {
                    sb.append("\\\"")
                }

                '\\' -> {
                    sb.append("\\\\")
                }

                '\n' -> {
                    sb.append("\\n")
                }

                '\r' -> {
                    sb.append("\\r")
                }

                '\t' -> {
                    sb.append("\\t")
                }

                '\b' -> {
                    sb.append("\\b")
                }

                '\u000C' -> {
                    sb.append("\\f")
                }

                else -> {
                    if (c < ' ') {
                        sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(c)
                    }
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    /** Tiny strict-enough JSON reader (objects, arrays, strings, numbers, literals). */
    private class MiniJson(
        private val text: String,
    ) {
        private var index = 0

        fun skipWs() {
            while (index < text.length && text[index].isWhitespace()) index++
        }

        fun hasMore(): Boolean {
            skipWs()
            return index < text.length
        }

        fun peek(): Char {
            skipWs()
            return if (index < text.length) text[index] else '\u0000'
        }

        fun consume(expected: Char) {
            skipWs()
            require(index < text.length && text[index] == expected) { "expected $expected at $index" }
            index++
        }

        fun parseString(): String {
            consume('"')
            val sb = StringBuilder()
            while (true) {
                require(index < text.length) { "unterminated string" }
                when (val c = text[index++]) {
                    '"' -> {
                        return sb.toString()
                    }

                    '\\' -> {
                        require(index < text.length) { "unterminated escape" }
                        when (val e = text[index++]) {
                            '"' -> {
                                sb.append('"')
                            }

                            '\\' -> {
                                sb.append('\\')
                            }

                            '/' -> {
                                sb.append('/')
                            }

                            'b' -> {
                                sb.append('\b')
                            }

                            'f' -> {
                                sb.append('\u000C')
                            }

                            'n' -> {
                                sb.append('\n')
                            }

                            'r' -> {
                                sb.append('\r')
                            }

                            't' -> {
                                sb.append('\t')
                            }

                            'u' -> {
                                require(index + 4 <= text.length) { "bad unicode escape" }
                                val hex = text.substring(index, index + 4)
                                index += 4
                                sb.append(hex.toInt(16).toChar())
                            }

                            else -> {
                                error("bad escape $e")
                            }
                        }
                    }

                    else -> {
                        sb.append(c)
                    }
                }
            }
        }

        fun parseNumber(): Double {
            skipWs()
            val start = index
            if (index < text.length && (text[index] == '-' || text[index] == '+')) index++
            while (index < text.length &&
                (
                    text[index].isDigit() || text[index] == '.' || text[index] == 'e' ||
                        text[index] == 'E' || text[index] == '-' || text[index] == '+'
                )
            ) {
                index++
            }
            require(index > start) { "expected number at $start" }
            return text.substring(start, index).toDouble()
        }

        fun skipValue() {
            when (peek()) {
                '"' -> {
                    parseString()
                }

                '{' -> {
                    skipObject()
                }

                '[' -> {
                    skipArray()
                }

                't' -> {
                    require(text.startsWith("true", index)) { "bad literal" }
                    index += 4
                }

                'f' -> {
                    require(text.startsWith("false", index)) { "bad literal" }
                    index += 5
                }

                'n' -> {
                    require(text.startsWith("null", index)) { "bad literal" }
                    index += 4
                }

                else -> {
                    parseNumber()
                }
            }
        }

        private fun skipObject() {
            consume('{')
            if (peek() == '}') {
                consume('}')
                return
            }
            while (true) {
                parseString()
                consume(':')
                skipValue()
                when (peek()) {
                    ',' -> {
                        consume(',')
                    }

                    '}' -> {
                        consume('}')
                        return
                    }

                    else -> {
                        error("expected , or }")
                    }
                }
            }
        }

        private fun skipArray() {
            consume('[')
            if (peek() == ']') {
                consume(']')
                return
            }
            while (true) {
                skipValue()
                when (peek()) {
                    ',' -> {
                        consume(',')
                    }

                    ']' -> {
                        consume(']')
                        return
                    }

                    else -> {
                        error("expected , or ]")
                    }
                }
            }
        }
    }
}
