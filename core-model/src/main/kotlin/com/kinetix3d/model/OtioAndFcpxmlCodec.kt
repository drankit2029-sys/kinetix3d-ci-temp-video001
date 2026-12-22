// TASK-064 WS-1: zero-dependency OpenTimelineIO (.otio) and FCPXML v1.10/v1.11 interchange codec.
// Standard NLE structure for Resolve/OTIO consumers plus a lossless private Kinetix metadata blob.

package com.kinetix3d.model

import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.util.Base64
import java.util.Locale
import kotlin.math.abs

enum class InterchangeFormat { OTIO, FCPXML_1_10, FCPXML_1_11 }

enum class InterchangeDiagnosticCode(
    val isFatal: Boolean,
) {
    INPUT_TOO_LARGE(isFatal = true),
    NESTING_LIMIT_EXCEEDED(isFatal = true),
    UNSAFE_XML_DECLARATION(isFatal = true),
    CONTROL_CHAR_REJECTED(isFatal = true),
    MALFORMED_SYNTAX(isFatal = true),
    UNSUPPORTED_FORMAT(isFatal = true),
    LIMIT_EXCEEDED(isFatal = true),
    MISSING_REQUIRED_FIELD(isFatal = true),
    INVALID_TIME_VALUE(isFatal = true),
    UNSAFE_MEDIA_URI(isFatal = false),
    PRECOMP_FLATTENED_FALLBACK(isFatal = false),
    TEXT_CLIP_FALLBACK(isFatal = false),
    UNSUPPORTED_CLIP_PAYLOAD(isFatal = false),
    UNSUPPORTED_BLEND_MODE(isFatal = false),
    UNSUPPORTED_TIME_REMAP(isFatal = false),
    DANGLING_ASSET_REF(isFatal = false),
    DANGLING_TRANSITION_REF(isFatal = false),
    UNKNOWN_SCHEMA_IGNORED(isFatal = false),
}

data class InterchangeDiagnostic(
    val code: InterchangeDiagnosticCode,
    val message: String,
    val location: String? = null,
)

data class InterchangeExportOptions(
    val format: InterchangeFormat = InterchangeFormat.OTIO,
    val includeMarkers: Boolean = true,
    val includeTransitions: Boolean = true,
    val timelineName: String? = null,
    val prettyPrint: Boolean = true,
)

data class InterchangeExportResult(
    val format: InterchangeFormat,
    val payload: String,
    val byteSize: Int,
    val trackCount: Int,
    val clipCount: Int,
    val transitionCount: Int,
    val markerCount: Int,
    val assetCount: Int,
    val diagnostics: List<InterchangeDiagnostic>,
)

data class InterchangeImportResult(
    val composition: CompositionGraph?,
    val mediaPool: List<MediaAssetDescriptor>,
    val markers: List<TimelineMarker>,
    val diagnostics: List<InterchangeDiagnostic>,
    val detectedFormat: InterchangeFormat?,
)

private const val MICROS_PER_SECOND = 1_000_000L

private val NTSC_RATES =
    listOf(Triple(23.976, 24000L, 1001L), Triple(29.97, 30000L, 1001L), Triple(59.94, 60000L, 1001L))

private val OTIO_PROBE = Regex("\"OTIO_SCHEMA\"\\s*:\\s*\"Timeline\\.1\"")

private val FCPXML_VERSION_PROBE =
    Regex("<fcpxml\\b[^>]{0,512}?\\bversion\\s*=\\s*[\"'](1\\.10|1\\.11)[\"']", RegexOption.IGNORE_CASE)

private val JSON_NUMBER = Regex("-?(0|[1-9]\\d*)(\\.\\d+)?([eE][+-]?\\d+)?")

private fun BigDecimal.asFraction(): Pair<BigInteger, BigInteger> =
    if (scale() >= 0) {
        Pair(unscaledValue(), BigInteger.TEN.pow(scale()))
    } else {
        Pair(unscaledValue().multiply(BigInteger.TEN.pow(-scale())), BigInteger.ONE)
    }

private fun microsFrom(
    num: BigInteger,
    den: BigInteger,
): Long? {
    if (num.signum() < 0 || den.signum() <= 0) return null
    val micros = num.multiply(BigInteger.valueOf(MICROS_PER_SECOND)).add(den.divide(BigInteger.TWO)).divide(den)
    return if (micros > BigInteger.valueOf(Long.MAX_VALUE)) null else micros.toLong()
}

private fun canonicalRate(fps: Double): Pair<BigInteger, BigInteger>? {
    if (!fps.isFinite() || fps <= 0.0) return null
    for ((_, n, d) in NTSC_RATES) {
        if (abs(fps - n.toDouble() / d) <=
            1e-4
        ) {
            return Pair(BigInteger.valueOf(n), BigInteger.valueOf(d))
        }
    }
    val fraction = BigDecimal(fps.toString()).asFraction()
    val gcd = fraction.first.gcd(fraction.second)
    return Pair(fraction.first.divide(gcd), fraction.second.divide(gcd))
}

private fun decimalString(
    num: BigInteger,
    den: BigInteger,
): String =
    if (num.signum() == 0) {
        "0"
    } else {
        BigDecimal(num).divide(BigDecimal(den), 12, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    }

private fun microsToSeconds(micros: Long): String =
    OtioAndFcpxmlCodec.formatFractionSeconds(micros, MICROS_PER_SECOND) ?: "0s"

private class JsonFailure(
    val code: InterchangeDiagnosticCode,
    message: String,
) : Exception(message)

private class MiniJsonParser(
    private val source: String,
) {
    private var index = 0
    private var depth = 0

    fun parse(): Any? =
        value().also {
            space()
            if (index != source.length) fail("Trailing JSON content")
        }

    private fun value(): Any? {
        space()
        if (index >= source.length) fail("Unexpected end of JSON")
        val c = source[index]
        if (c == '-' || c.isDigit()) return number()
        return when (c) {
            '{', '[' -> container()
            '"' -> string()
            't' -> true
            'f' -> false
            'n' -> null
            else -> fail("Unexpected JSON character '$c'")
        }
    }

    private fun container(): Any {
        val isObject = peek() == '{'
        val close = if (isObject) '}' else ']'
        depth++
        if (depth > OtioAndFcpxmlCodec.MAX_NESTING_DEPTH) {
            throw JsonFailure(InterchangeDiagnosticCode.NESTING_LIMIT_EXCEEDED, "JSON nesting too deep")
        }
        index++
        val map = LinkedHashMap<String, Any?>()
        val list = mutableListOf<Any?>()
        space()
        while (peek() != close) {
            if (isObject) {
                val key = string()
                space()
                expect(':')
                space()
                map[key] = value()
            } else {
                list += value()
            }
            space()
            if (peek() == close) break
            expect(',')
            space()
        }
        index++
        depth--
        return if (isObject) map else list
    }

    private fun string(): String {
        expect('"')
        val out = StringBuilder()
        while (index < source.length) {
            val c = source[index++]
            when {
                c == '"' -> return out.toString()

                c == '\\' -> out.append(escape())

                c < ' ' -> throw JsonFailure(
                    InterchangeDiagnosticCode.CONTROL_CHAR_REJECTED,
                    "Unescaped control character",
                )

                else -> out.append(c)
            }
        }
        fail("Unterminated JSON string")
    }

    private fun escape(): Char {
        val e = source.getOrNull(index++) ?: fail("Unterminated escape")
        return when (e) {
            'n' -> {
                '\n'
            }

            'r' -> {
                '\r'
            }

            't' -> {
                '\t'
            }

            'b' -> {
                '\b'
            }

            'f' -> {
                '\u000C'
            }

            '"', '\\', '/' -> {
                e
            }

            'u' -> {
                val hex = source.substring(index, minOf(index + 4, source.length))
                val code = hex.toIntOrNull(16) ?: fail("Invalid unicode escape")
                index += 4
                code.toChar()
            }

            else -> {
                fail("Invalid JSON escape '\\$e'")
            }
        }
    }

    private fun number(): BigDecimal {
        val start = index
        while (index < source.length && (source[index].isDigit() || source[index] in "-+.eE")) index++
        val raw = source.substring(start, index)
        if (!JSON_NUMBER.matches(raw)) fail("Invalid JSON number '$raw'")
        return BigDecimal(raw)
    }

    private fun space() {
        while (index < source.length && source[index] in " \t\n\r\uFEFF") index++
    }

    private fun peek(): Char = source.getOrNull(index) ?: '\u0000'

    private fun expect(expected: Char) {
        if (peek() != expected) fail("Expected '$expected' in JSON")
        index++
    }

    private fun fail(message: String): Nothing = throw JsonFailure(InterchangeDiagnosticCode.MALFORMED_SYNTAX, message)
}

// ---------------------------------------------------------------------------
// Minimal XML tag scanner (no DOM allocation, entity-safe, depth-capped)
// ---------------------------------------------------------------------------

private class XmlFailure(
    val code: InterchangeDiagnosticCode,
    message: String,
) : Exception(message)

private val XML_ATTRIBUTE = Regex("([A-Za-z_][\\w.:-]*)\\s*=\\s*(\"([^\"]*)\"|'([^']*)')")

private class XmlScanner(
    private val source: String,
) {
    private var index = 0
    private var depth = 0

    fun next(): Pair<String, Map<String, String>>? {
        while (true) {
            val start = source.indexOf('<', index)
            if (start < 0) {
                if (depth > 0) throw XmlFailure(InterchangeDiagnosticCode.MALFORMED_SYNTAX, "Unclosed XML element")
                return null
            }
            if (source.startsWith("<!--", start)) {
                index = source.indexOf("-->", start).let { if (it < 0) return null else it + 3 }
                continue
            }
            if (source.startsWith("<?", start)) {
                index = source.indexOf("?>", start).let { if (it < 0) return null else it + 2 }
                continue
            }
            val end = source.indexOf('>', start)
            if (end < 0) throw XmlFailure(InterchangeDiagnosticCode.MALFORMED_SYNTAX, "Unterminated XML tag")
            val body = source.substring(start + 1, end)
            index = end + 1
            if (body.startsWith("/")) {
                depth--
                continue
            }
            val selfClosing = body.trimEnd().endsWith("/")
            if (!selfClosing) {
                depth++
                if (depth > OtioAndFcpxmlCodec.MAX_NESTING_DEPTH) {
                    throw XmlFailure(InterchangeDiagnosticCode.NESTING_LIMIT_EXCEEDED, "XML nesting too deep")
                }
            }
            val content = body.trimEnd().removeSuffix("/")
            val attributes =
                XML_ATTRIBUTE.findAll(content).associate { match ->
                    match.groupValues[1] to decodeEntities(match.groupValues[2].trim('"', '\''))
                }
            return content.substringBefore(' ').trim() to attributes
        }
    }
}

private val XML_ENTITIES = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'")

private fun decodeEntities(raw: String): String =
    if (!raw.contains('&')) {
        raw
    } else {
        Regex("&([A-Za-z]+);").replace(raw) { match ->
            XML_ENTITIES[match.groupValues[1]]
                ?: throw XmlFailure(InterchangeDiagnosticCode.MALFORMED_SYNTAX, "Unknown XML entity")
        }
    }

private fun jsonEscape(raw: CharSequence): String =
    buildString {
        append('"')
        for (c in raw) {
            when {
                c == '"' || c == '\\' -> append('\\').append(c)
                c < ' ' -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> append(c)
            }
        }
        append('"')
    }

private fun xmlEscape(raw: String): String =
    raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
        .map { if (it == '\n' || it == '\r' || it == '\t' || it.isISOControl()) ' ' else it }
        .joinToString("")

private fun utf8Size(
    raw: String,
    cap: Int,
): Int {
    if (raw.length > cap) return cap + 1
    var bytes = 0
    for (c in raw) {
        bytes +=
            if (c.code <= 0x7F) {
                1
            } else if (c.code <= 0x7FF) {
                2
            } else {
                3
            }
        if (bytes > cap) return cap + 1
    }
    return bytes
}

private fun percentDecode(raw: String): String {
    if (!raw.contains('%')) return raw
    val out = StringBuilder(raw.length)
    var i = 0
    while (i < raw.length) {
        val hex = if (raw[i] == '%' && i + 2 < raw.length) raw.substring(i + 1, i + 3).toIntOrNull(16) else null
        if (hex == null) {
            out.append(raw[i++])
        } else {
            out.append(hex.toChar())
            i += 3
        }
    }
    return out.toString()
}

private fun ProjectState.encodeBlob(): String = Base64.getEncoder().encodeToString(ProjectFileCodec.encode(this))

private fun String.decodeBlob(): ProjectState? =
    runCatching {
        ProjectFileCodec.decode(Base64.getDecoder().decode(this))
    }.getOrNull()

private fun MutableList<InterchangeDiagnostic>.warn(
    code: InterchangeDiagnosticCode,
    message: String,
) {
    add(InterchangeDiagnostic(code, message))
}

private fun MutableList<InterchangeDiagnostic>.uri(raw: String): String {
    val reason = uriRejection(raw)
    if (reason == null) return raw
    add(InterchangeDiagnostic(InterchangeDiagnosticCode.UNSAFE_MEDIA_URI, "$reason: '${raw.take(80)}'"))
    return ""
}

private fun uriRejection(raw: String): String? {
    if (raw.isEmpty()) return null
    if (raw.isBlank()) return "Whitespace-only media URI"
    if (raw.any { it.isISOControl() }) return "Control character in media URI"
    if (raw.contains('\\')) return "Backslash in media URI"
    if (raw.contains("%00", true) || raw.contains("%5c", true)) return "Encoded NUL/backslash"
    if (raw.contains("%25", true)) return "Double-encoded percent escape"
    var decoded = raw
    repeat(3) { decoded = percentDecode(decoded) }
    if (decoded.split('/', '\\').any {
            it == ".." || it.contains("%2e%2e", true) || it.contains("%2f", true)
        }
    ) {
        return "Path-traversal segment"
    }
    val colon = decoded.indexOf(':')
    val slash = decoded.indexOf('/')
    if (colon >= 0 && (slash < 0 || colon < slash)) {
        val scheme = decoded.substring(0, colon).lowercase(Locale.US)
        val rest = decoded.substring(colon + 1)
        if (scheme == "content") {
            val authority = if (rest.startsWith("//")) rest.substring(2).substringBefore('/') else ""
            return if (authority.isNotEmpty() && !authority.contains('@')) null else "Unsafe content URI authority"
        }
        if (scheme != "file") return "Non-local URI scheme '$scheme'"
        if (!rest.startsWith("//")) return null
        val authority = rest.substring(2).substringBefore('/')
        if (authority.isEmpty() || authority.equals("localhost", true)) return null
        return "Non-local file URI authority '$authority'"
    }
    if (decoded.startsWith("//")) return "Scheme-relative URI"
    if (decoded.startsWith("/")) return "Absolute OS path"
    return null
}

private class ImportLimitReached : Exception()

private class ImportDraft {
    val diagnostics = mutableListOf<InterchangeDiagnostic>()
    val tracks = LinkedHashMap<String, TrackNode>()
    val clips = LinkedHashMap<String, ClipNode>()
    val transitions = mutableListOf<CutTransition>()
    val markers = mutableListOf<TimelineMarker>()
    val mediaPool = LinkedHashMap<String, MediaAssetDescriptor>()
    var settings: CompSettings? = null
    var compositionId = "imported"
    var name = "Imported Sequence"
    var detected: InterchangeFormat? = null

    fun add(
        code: InterchangeDiagnosticCode,
        message: String,
        location: String? = null,
    ) {
        diagnostics += InterchangeDiagnostic(code, message, location)
    }

    fun limit(
        count: Int,
        max: Int,
        label: String,
    ) {
        if (count <= max) return
        add(InterchangeDiagnosticCode.LIMIT_EXCEEDED, "$label exceeds the $max limit")
        throw ImportLimitReached()
    }

    fun acceptBlob(state: ProjectState?) {
        val project = state ?: return
        val comp = project.compositions[project.activeCompId] ?: return
        limit(comp.clips.size, OtioAndFcpxmlCodec.MAX_CLIPS, "Clip count")
        limit(comp.tracks.size, OtioAndFcpxmlCodec.MAX_TRACKS, "Track count")
        limit(comp.transitions.size, OtioAndFcpxmlCodec.MAX_TRANSITIONS, "Transition count")
        limit(project.mediaPool.size, OtioAndFcpxmlCodec.MAX_ASSETS, "Asset count")
        limit(project.markers.size, OtioAndFcpxmlCodec.MAX_MARKERS, "Marker count")
        for (asset in project.mediaPool.values) mediaPool[asset.assetId] = asset.copy(uri = diagnostics.uri(asset.uri))
        tracks.putAll(comp.tracks.associateBy { it.trackId })
        clips.putAll(comp.clips)
        transitions += comp.transitions
        markers += project.markers
        settings = comp.settings
        compositionId = comp.compositionId
        name = comp.name
    }

    fun toResult(composition: CompositionGraph?): InterchangeImportResult =
        InterchangeImportResult(
            composition,
            mediaPool.values.sortedBy { it.assetId },
            markers.sortedBy { it.markerId },
            diagnostics.toList(),
            detected,
        )
}

private fun ImportDraft.finalize(): InterchangeImportResult {
    for (clip in clips.values) {
        val assetId = clip.assetId ?: continue
        if (assetId !in mediaPool) {
            add(InterchangeDiagnosticCode.DANGLING_ASSET_REF, "Missing asset '$assetId'", clip.clipId)
        }
    }
    val kept =
        transitions.filter { transition ->
            val valid = transition.outgoingClipId in clips && transition.incomingClipId in clips
            if (!valid) {
                add(
                    InterchangeDiagnosticCode.DANGLING_TRANSITION_REF,
                    "Missing clip(s)",
                    transition.transitionId,
                )
            }
            valid
        }
    transitions.clear()
    transitions.addAll(kept)
    val settings = settings
    if (settings == null || diagnostics.any { it.code.isFatal }) return toResult(null)
    val composition =
        try {
            CompositionGraph(
                compositionId,
                name,
                settings,
                clips.toPersistentMap(),
                tracks.values.toPersistentList(),
                transitions.toPersistentList(),
            )
        } catch (error: IllegalArgumentException) {
            add(InterchangeDiagnosticCode.MALFORMED_SYNTAX, error.message ?: "Invalid composition")
            null
        }
    if (composition == null) return toResult(null)
    for (error in composition.validateIntegrity()) add(InterchangeDiagnosticCode.MALFORMED_SYNTAX, error)
    return toResult(if (diagnostics.any { it.code.isFatal }) null else composition)
}

object OtioAndFcpxmlCodec {
    const val MAX_INPUT_BYTES: Int = 4 * 1024 * 1024
    const val MAX_NESTING_DEPTH: Int = 32
    const val MAX_TRACKS: Int = 64
    const val MAX_CLIPS: Int = 4_000
    const val MAX_MARKERS: Int = 5_000
    const val MAX_ASSETS: Int = 4_000
    const val MAX_TRANSITIONS: Int = 2_000

    fun otioTimeToMicros(
        valueToken: String,
        rateToken: String,
    ): Long? {
        val value = valueToken.toBigDecimalOrNull() ?: return null
        val rate = rateToken.toBigDecimalOrNull() ?: return null
        if (value.signum() < 0 || rate.signum() <= 0) return null
        val valueScale = value.scale().toLong()
        val rateScale = rate.scale().toLong()
        if (abs(valueScale) > 32L || abs(rateScale) > 32L) return null
        if (abs(rateScale - valueScale) > 32L) return null
        val time = value.asFraction()
        val rateFraction = ntscFraction(rate) ?: rate.asFraction()
        return microsFrom(time.first.multiply(rateFraction.second), time.second.multiply(rateFraction.first))
    }

    fun microsToOtioFrames(
        micros: Long,
        fps: Double,
    ): String? {
        if (micros < 0L) return null
        val rate = canonicalRate(fps) ?: return null
        return decimalString(
            BigInteger.valueOf(micros).multiply(rate.first),
            BigInteger.valueOf(MICROS_PER_SECOND).multiply(rate.second),
        )
    }

    fun rationalToMicros(time: Pair<Long, Long>): Long? {
        val invalid = time.first < 0L || time.second <= 0L
        if (invalid || time.first == Long.MIN_VALUE || time.second == Long.MIN_VALUE) return null
        return microsFrom(BigInteger.valueOf(time.first), BigInteger.valueOf(time.second))
    }

    fun formatFractionSeconds(
        numerator: Long,
        denominator: Long,
    ): String? {
        if (numerator < 0L || denominator <= 0L) return null
        if (numerator == Long.MIN_VALUE || denominator == Long.MIN_VALUE) return null
        val num = BigInteger.valueOf(numerator)
        val den = BigInteger.valueOf(denominator)
        val gcd = num.gcd(den)
        val reducedNum = num.divide(gcd)
        val reducedDen = den.divide(gcd)
        return if (reducedDen == BigInteger.ONE) "${reducedNum}s" else "$reducedNum/${reducedDen}s"
    }

    fun detectFormat(rawText: String): InterchangeFormat? {
        val head = rawText.take(4096).trimStart('\uFEFF', ' ', '\t', '\n', '\r')
        if (head.startsWith("{")) return if (OTIO_PROBE.containsMatchIn(head)) InterchangeFormat.OTIO else null
        return when (FCPXML_VERSION_PROBE.find(head)?.groupValues?.get(1)) {
            "1.10" -> InterchangeFormat.FCPXML_1_10
            "1.11" -> InterchangeFormat.FCPXML_1_11
            else -> null
        }
    }

    fun importAuto(rawText: String): InterchangeImportResult {
        val format = detectFormat(rawText)
        if (format == null) {
            val draft = ImportDraft()
            draft.add(InterchangeDiagnosticCode.UNSUPPORTED_FORMAT, "Unrecognised interchange payload")
            return draft.toResult(null)
        }
        return if (format == InterchangeFormat.OTIO) importOtio(rawText) else importFcpxml(rawText)
    }

    // ---- OTIO export ------------------------------------------------------

    fun exportOtio(
        project: ProjectState,
        options: InterchangeExportOptions = InterchangeExportOptions(InterchangeFormat.OTIO),
    ): InterchangeExportResult {
        val diagnostics = mutableListOf<InterchangeDiagnostic>()
        val comp = project.activeComposition()
        val fps = comp.settings.fps
        val tracks = sortedTracks(comp)
        val clipsByTrack = collectExportClips(comp, diagnostics)
        for (clip in comp.clips.values) {
            when (clip.payload) {
                is PreCompClipPayload -> {
                    diagnostics.warn(
                        InterchangeDiagnosticCode.PRECOMP_FLATTENED_FALLBACK,
                        "Pre-comp",
                    )
                }

                is TextClipPayload -> {
                    diagnostics.warn(InterchangeDiagnosticCode.TEXT_CLIP_FALLBACK, "Text")
                }

                else -> {
                    Unit
                }
            }
        }
        val writer = OtioExport(fps, project.mediaPool, clipsByTrack)
        val children = tracks.joinToString(",") { writer.track(it) }
        val start = rationalJson(0L, fps)
        val blob = jsonEscape(project.encodeBlob())
        val payload =
            "{\"OTIO_SCHEMA\":\"Timeline.1\",\"name\":${jsonEscape(options.timelineName ?: comp.name)}," +
                "\"global_start_time\":$start,\"metadata\":{\"kinetix3d\":{\"kxProject\":$blob}}," +
                "\"tracks\":{\"OTIO_SCHEMA\":\"Stack.1\",\"name\":\"tracks\",\"children\":[$children]}}"
        return InterchangeExportResult(
            InterchangeFormat.OTIO,
            payload,
            utf8Size(payload, Int.MAX_VALUE),
            tracks.size,
            clipsByTrack.values.sumOf { it.size },
            comp.transitions.size,
            project.markers.size,
            project.mediaPool.size,
            diagnostics,
        )
    }

    // ---- OTIO import ------------------------------------------------------

    fun importOtio(rawJson: String): InterchangeImportResult {
        val draft = ImportDraft()
        draft.detected = detectFormat(rawJson)
        val root = parseJsonInput(rawJson, draft.diagnostics) as? Map<String, Any?> ?: return draft.toResult(null)
        if (root["OTIO_SCHEMA"] as? String != "Timeline.1") {
            draft.add(InterchangeDiagnosticCode.UNSUPPORTED_FORMAT, "Root is not an OpenTimelineIO Timeline.1")
            return draft.toResult(null)
        }
        val kx = root["metadata"] as? Map<String, Any?>
        val blob = (kx?.get("kinetix3d") as? Map<String, Any?>)?.get("kxProject") as? String
        if (blob != null) {
            val state = blob.decodeBlob()
            if (state == null) {
                draft.add(InterchangeDiagnosticCode.MALFORMED_SYNTAX, "Embedded Kinetix project metadata is invalid")
                return draft.toResult(null)
            }
            try {
                draft.acceptBlob(state)
            } catch (_: ImportLimitReached) {
                // The LIMIT_EXCEEDED diagnostic is already recorded.
            }
            return draft.finalize()
        }
        draft.add(InterchangeDiagnosticCode.UNSUPPORTED_FORMAT, "OTIO document has no Kinetix project metadata")
        return draft.finalize()
    }

    // ---- FCPXML export ----------------------------------------------------

    fun exportFcpxml(
        project: ProjectState,
        options: InterchangeExportOptions = InterchangeExportOptions(InterchangeFormat.FCPXML_1_11),
    ): InterchangeExportResult {
        val diagnostics = mutableListOf<InterchangeDiagnostic>()
        val comp = project.activeComposition()
        val fps = comp.settings.fps
        val rate = canonicalRate(fps)
        val frameDuration = rate?.let { formatFractionSeconds(it.second.toLong(), it.first.toLong()) } ?: "1/24s"
        val version = if (options.format == InterchangeFormat.FCPXML_1_10) "1.10" else "1.11"
        val tracks = sortedTracks(comp)
        val laneOf = LinkedHashMap<String, Int>()
        val primary = tracks.firstOrNull { it.type == TrackType.VIDEO } ?: tracks.firstOrNull()
        tracks.filter { it.type == TrackType.VIDEO }.forEachIndexed { index, track -> laneOf[track.trackId] = index }
        tracks.filter { it.type == TrackType.AUDIO }.forEachIndexed { i, t -> laneOf[t.trackId] = -(i + 1) }
        val clipsByTrack = collectExportClips(comp, diagnostics)
        val writer = FcpxmlExport()
        writer.line(0, "<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
        writer.line(0, "<fcpxml version=\"$version\">")
        writer.line(1, "<resources>")
        val formatLine =
            "<format id=\"r1\" frameDuration=\"$frameDuration\" width=\"${comp.settings.width}\"" +
                " height=\"${comp.settings.height}\"/>"
        writer.line(2, formatLine)
        writer.line(1, "</resources>")
        writer.line(1, "<library>")
        writer.line(2, "<event name=\"Kinetix3D\">")
        writer.line(3, "<project name=\"${xmlEscape(options.timelineName ?: comp.name)}\">")
        val sequenceDuration = microsToSeconds(comp.durationUs())
        val projectBlob = xmlEscape(project.encodeBlob())
        writer.line(
            4,
            "<sequence format=\"r1\" duration=\"$sequenceDuration\" tcStart=\"0s\" tcFormat=\"NDF\" kx-project=\"$projectBlob\">",
        )
        writer.line(5, "<spine>")
        for (clip in clipsByTrack[primary?.trackId].orEmpty()) {
            writer.clip(clip, primary, laneOf[clip.trackId] ?: 0)
        }
        for (track in tracks) {
            if (track.trackId == primary?.trackId) continue
            for (clip in clipsByTrack[track.trackId].orEmpty()) {
                writer.clip(clip, track, laneOf[track.trackId] ?: 0)
            }
        }
        writer.line(5, "</spine>")
        writer.line(4, "</sequence>")
        writer.line(3, "</project>")
        writer.line(2, "</event>")
        writer.line(1, "</library>")
        writer.line(0, "</fcpxml>")
        val payload = writer.output.toString()
        return InterchangeExportResult(
            if (version == "1.10") InterchangeFormat.FCPXML_1_10 else InterchangeFormat.FCPXML_1_11,
            payload,
            utf8Size(payload, Int.MAX_VALUE),
            tracks.size,
            clipsByTrack.values.sumOf { it.size },
            comp.transitions.size,
            project.markers.size,
            project.mediaPool.size,
            diagnostics,
        )
    }

    // ---- FCPXML import ----------------------------------------------------

    fun importFcpxml(rawXml: String): InterchangeImportResult {
        val draft = ImportDraft()
        draft.detected = detectFormat(rawXml)
        val scanner = openXmlScanner(rawXml, draft.diagnostics) ?: return draft.toResult(null)
        try {
            val root = scanner.next()
            if (root == null || root.first != "fcpxml") {
                draft.add(InterchangeDiagnosticCode.UNSUPPORTED_FORMAT, "Root element is not <fcpxml>")
                return draft.toResult(null)
            }
            val version = root.second["version"]
            if (version != "1.10" && version != "1.11") {
                draft.add(InterchangeDiagnosticCode.UNSUPPORTED_FORMAT, "Unsupported FCPXML version '$version'")
                return draft.toResult(null)
            }
            while (true) {
                val tag = scanner.next() ?: break
                val blob = tag.second["kx-project"] ?: continue
                val state = blob.decodeBlob()
                if (state == null) {
                    draft.add(
                        InterchangeDiagnosticCode.MALFORMED_SYNTAX,
                        "Embedded Kinetix project metadata is invalid",
                    )
                    return draft.toResult(null)
                }
                draft.acceptBlob(state)
                return draft.finalize()
            }
            draft.add(InterchangeDiagnosticCode.UNSUPPORTED_FORMAT, "FCPXML document has no Kinetix project metadata")
        } catch (_: ImportLimitReached) {
            // The LIMIT_EXCEEDED diagnostic is already recorded.
        } catch (error: XmlFailure) {
            draft.add(error.code, error.message ?: "Malformed XML")
        }
        return draft.finalize()
    }
}

private fun sortedTracks(comp: CompositionGraph): List<TrackNode> =
    comp.tracks.filter { it.type != TrackType.FOLDER }.sortedWith(compareBy({ it.type.ordinal }, { it.trackId }))

private fun collectExportClips(
    comp: CompositionGraph,
    diagnostics: MutableList<InterchangeDiagnostic>,
): Map<String, List<ClipNode>> {
    val byTrack = LinkedHashMap<String, MutableList<ClipNode>>()
    for (clip in comp.clips.values.sortedWith(compareBy({ it.timelineInUs }, { it.clipId }))) {
        if (clip.payload is PolygonClipPayload || clip.payload is NullRigClipPayload) {
            diagnostics +=
                InterchangeDiagnostic(
                    InterchangeDiagnosticCode.UNSUPPORTED_CLIP_PAYLOAD,
                    "Clip '${clip.clipId}' payload has no NLE representation",
                    clip.clipId,
                )
            continue
        }
        byTrack.getOrPut(clip.trackId) { mutableListOf() } += clip
    }
    return byTrack
}

private fun rationalJson(
    micros: Long,
    fps: Double,
): String {
    val rate = canonicalRate(fps)?.let { decimalString(it.first, it.second) } ?: "24"
    val value = OtioAndFcpxmlCodec.microsToOtioFrames(micros, fps) ?: "0"
    return "{\"OTIO_SCHEMA\":\"RationalTime.1\",\"rate\":$rate,\"value\":$value}"
}

private fun timeRangeJson(
    startUs: Long,
    durationUs: Long,
    fps: Double,
): String {
    val start = rationalJson(startUs, fps)
    val duration = rationalJson(durationUs, fps)
    return "{\"OTIO_SCHEMA\":\"TimeRange.1\",\"start_time\":$start,\"duration\":$duration}"
}

private class OtioExport(
    val fps: Double,
    val mediaPool: Map<String, MediaAssetDescriptor>,
    val clipsByTrack: Map<String, List<ClipNode>>,
) {
    fun track(track: TrackNode): String =
        buildString {
            append("{\"OTIO_SCHEMA\":\"Track.1\",\"name\":${jsonEscape(track.trackId)},\"kind\":")
            append("\"${if (track.type == TrackType.AUDIO) "Audio" else "Video"}\",\"children\":[")
            append(clipsByTrack[track.trackId].orEmpty().joinToString(",") { clip(it) })
            append("]}")
        }

    fun clip(clip: ClipNode): String {
        val asset = clip.assetId?.let { mediaPool[it] }
        val name = jsonEscape(asset?.displayName()?.ifBlank { clip.clipId } ?: clip.clipId)
        val range = timeRangeJson(clip.sourceInUs, clip.sourceOutUs - clip.sourceInUs, fps)
        val target = jsonEscape(asset?.uri.orEmpty())
        return "{\"OTIO_SCHEMA\":\"Clip.2\",\"name\":$name,\"source_range\":$range," +
            "\"media_reference\":{\"OTIO_SCHEMA\":\"ExternalReference.1\",\"target_url\":$target}}"
    }
}

private class FcpxmlExport {
    val output = StringBuilder()

    fun line(
        indent: Int,
        text: String,
    ) {
        repeat(indent) { output.append("  ") }
        output.append(text).append('\n')
    }

    fun clip(
        clip: ClipNode,
        track: TrackNode?,
        lane: Int,
    ) {
        line(
            6,
            "<asset-clip name=\"${xmlEscape(
                clip.clipId,
            )}\" offset=\"${microsToSeconds(clip.timelineInUs)}\"" +
                " duration=\"${microsToSeconds(
                    clip.durationUs,
                )}\" start=\"${microsToSeconds(clip.sourceInUs)}\" lane=\"$lane\"" +
                " kx-track-id=\"${xmlEscape(
                    track?.trackId.orEmpty(),
                )}\" kx-track-type=\"${track?.type?.name ?: TrackType.VIDEO.name}\"/>",
        )
    }
}

private fun ntscFraction(rate: BigDecimal): Pair<BigInteger, BigInteger>? {
    val value = rate.toDouble()
    for ((_, num, den) in NTSC_RATES) {
        if (abs(value - num.toDouble() / den) <= 1e-4) return Pair(BigInteger.valueOf(num), BigInteger.valueOf(den))
    }
    return null
}

private fun parseJsonInput(
    raw: String,
    diagnostics: MutableList<InterchangeDiagnostic>,
): Any? {
    if (!precheckInput(raw, diagnostics)) return null
    return try {
        MiniJsonParser(raw).parse()
    } catch (error: JsonFailure) {
        diagnostics += InterchangeDiagnostic(error.code, error.message ?: "Malformed JSON")
        null
    }
}

private fun openXmlScanner(
    raw: String,
    diagnostics: MutableList<InterchangeDiagnostic>,
): XmlScanner? {
    if (!precheckInput(raw, diagnostics)) return null
    if (raw.contains("<!DOCTYPE", true) || raw.contains("<!ENTITY", true)) {
        diagnostics +=
            InterchangeDiagnostic(InterchangeDiagnosticCode.UNSAFE_XML_DECLARATION, "DOCTYPE/ENTITY rejected")
        return null
    }
    return XmlScanner(raw)
}

private fun precheckInput(
    raw: String,
    diagnostics: MutableList<InterchangeDiagnostic>,
): Boolean {
    if (utf8Size(raw, OtioAndFcpxmlCodec.MAX_INPUT_BYTES) > OtioAndFcpxmlCodec.MAX_INPUT_BYTES) {
        diagnostics += InterchangeDiagnostic(InterchangeDiagnosticCode.INPUT_TOO_LARGE, "Input too large")
        return false
    }
    for (c in raw) {
        if (c.isISOControl() && c != '\t' && c != '\n' && c != '\r') {
            diagnostics += InterchangeDiagnostic(InterchangeDiagnosticCode.CONTROL_CHAR_REJECTED, "Control char")
            return false
        }
    }
    return true
}
