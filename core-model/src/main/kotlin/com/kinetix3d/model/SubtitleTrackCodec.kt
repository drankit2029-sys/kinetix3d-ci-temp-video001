/*
 * Kinetix3D Studio — core-model
 * TASK-052 WS-1: pure-JVM SRT/WebVTT subtitle track codec, validator,
 * overlap normalizer and TextSource bridge.
 *
 * Strict purity invariant: zero android.* imports. Every cue is a half-open
 * interval [startUs, endUs) with exact duration (endUs - startUs).coerceAtLeast(0).
 */

package com.kinetix3d.model

/** Supported subtitle container formats. */
enum class SubtitleFormat { SRT, WEBVTT }

/** One half-open subtitle cue [startUs, endUs). */
data class SubtitleCue(
    val index: Int,
    val startUs: Long,
    val endUs: Long,
    val text: String,
    val identifier: String? = null,
    val settings: String? = null,
) {
    val durationUs: Long
        get() = (endUs - startUs).coerceAtLeast(0L)
}

/** Machine-readable subtitle diagnostic kinds. */
enum class SubtitleDiagnosticCode {
    MALFORMED_HEADER,
    MALFORMED_TIMESTAMP,
    NON_POSITIVE_DURATION,
    OVERLAPPING_CUES,
    EXCESSIVE_CPS,
    DURATION_TOO_LONG,
    DURATION_TOO_SHORT,
    EMPTY_CUE_TEXT,
    UNCLOSED_OR_INVALID_BLOCK,
}

/** One diagnostic anchored to a 1-based source line and optionally a cue index. */
data class SubtitleDiagnostic(
    val code: SubtitleDiagnosticCode,
    val lineNumber: Int,
    val cueIndex: Int? = null,
    val message: String,
)

/** A parsed subtitle track. */
data class SubtitleTrack(
    val format: SubtitleFormat,
    val cues: List<SubtitleCue>,
    val headerTitle: String? = null,
)

/** Parse output: the track plus every recoverable diagnostic. */
data class SubtitleParseResult(
    val track: SubtitleTrack,
    val diagnostics: List<SubtitleDiagnostic>,
)

/** Validation tunables; adversarial values are sanitized, never thrown. */
data class SubtitleValidationConfig(
    val maxCharsPerSecond: Float = 20f,
    val minDurationUs: Long = 500_000L,
    val maxDurationUs: Long = 7_000_000L,
    val minGapUs: Long = 0L,
)

/** Normalizer output with adjustment/drop counters. */
data class SubtitleNormalizeResult(
    val track: SubtitleTrack,
    val adjustedCueCount: Int,
    val droppedCueCount: Int,
)

/** SRT/WebVTT codec, validator, overlap normalizer and TextSource bridge. */
object SubtitleTrackCodec {
    private val TIMESTAMP_FULL = Regex("""^(\d{2,}):(\d{2}):(\d{2})[,.](\d{1,3})$""")
    private val TIMESTAMP_SHORT = Regex("""^(\d{2,}):(\d{2})[.](\d{1,3})$""")
    private val INLINE_TAG =
        Regex(
            """</?[ibu]>|</?ruby>|</?rt>|</?c(?:\.[^>]*)?>|</?v(?:\s[^>]*)?>|</?lang(?:\s[^>]*)?>|""" +
                """<\d{2,}:\d{2}(?::\d{2})?[,.]\d{1,3}>""",
        )
    private val ENTITY = Regex("""&(amp|lt|gt|nbsp|quot|#39|apos);""")
    private val WHITESPACE = Regex("""\s+""")

    // ---- Public API --------------------------------------------------------

    /** WEBVTT when the first non-blank line is a WEBVTT header, else SRT. */
    fun detectFormat(raw: String): SubtitleFormat {
        val first = normalizeInput(raw).lineSequence().firstOrNull { it.isNotBlank() } ?: return SubtitleFormat.SRT
        return if (isWebVttHeader(first)) SubtitleFormat.WEBVTT else SubtitleFormat.SRT
    }

    /** Parses [raw] using [formatHint] or the detected format. */
    fun parse(
        raw: String,
        formatHint: SubtitleFormat? = null,
    ): SubtitleParseResult =
        when (formatHint ?: detectFormat(raw)) {
            SubtitleFormat.SRT -> parseSrt(raw)
            SubtitleFormat.WEBVTT -> parseWebVtt(raw)
        }

    /** Parses an SRT document; malformed blocks become diagnostics, never throws. */
    fun parseSrt(raw: String): SubtitleParseResult {
        val diagnostics = mutableListOf<SubtitleDiagnostic>()
        val lines = normalizeInput(raw).split('\n')
        val cues = mutableListOf<SubtitleCue>()
        var i = 0
        while (i < lines.size) {
            if (lines[i].isBlank()) {
                i++
                continue
            }
            val blockLine = i + 1
            val explicitIndex = lines[i].trim().toIntOrNull()
            if (explicitIndex != null) i++
            if (i >= lines.size || !lines[i].contains("-->")) {
                diagnostics +=
                    SubtitleDiagnostic(
                        SubtitleDiagnosticCode.UNCLOSED_OR_INVALID_BLOCK,
                        blockLine,
                        message = "Block has no start --> end timestamp line",
                    )
                while (i < lines.size && lines[i].isNotBlank()) i++
                continue
            }
            val (start, end) = parseCueTiming(lines[i], i + 1, diagnostics)
            i++
            val textLines = mutableListOf<String>()
            while (i < lines.size && lines[i].isNotBlank()) {
                textLines += lines[i]
                i++
            }
            if (start != null && end != null) {
                cues +=
                    SubtitleCue(
                        index = explicitIndex ?: (cues.size + 1),
                        startUs = start,
                        endUs = end,
                        text = cleanText(textLines.joinToString("\n")),
                    )
            }
        }
        return SubtitleParseResult(SubtitleTrack(SubtitleFormat.SRT, cues), diagnostics)
    }

    /** Parses a WebVTT document, preserving identifiers, settings and the header title. */
    fun parseWebVtt(raw: String): SubtitleParseResult {
        val diagnostics = mutableListOf<SubtitleDiagnostic>()
        val lines = normalizeInput(raw).split('\n')
        val firstNonBlank = lines.indexOfFirst { it.isNotBlank() }
        if (firstNonBlank < 0) {
            return SubtitleParseResult(SubtitleTrack(SubtitleFormat.WEBVTT, emptyList()), diagnostics)
        }
        val headerLine = lines[firstNonBlank]
        val headerValid = isWebVttHeader(headerLine)
        if (!headerValid) {
            diagnostics +=
                SubtitleDiagnostic(
                    SubtitleDiagnosticCode.MALFORMED_HEADER,
                    firstNonBlank + 1,
                    message = "Missing WEBVTT header line",
                )
        }
        val headerTitle = if (headerValid) headerLine.removePrefix("WEBVTT").trim().ifEmpty { null } else null
        val cues = mutableListOf<SubtitleCue>()
        var i = if (headerValid) firstNonBlank + 1 else firstNonBlank
        while (i < lines.size) {
            if (lines[i].isBlank()) {
                i++
                continue
            }
            val blockStart = i
            val block = mutableListOf<Pair<Int, String>>()
            while (i < lines.size && lines[i].isNotBlank()) {
                block += (i + 1) to lines[i]
                i++
            }
            val lead = block.first().second.trim()
            if (isWebVttMetaBlock(lead)) continue
            val tsPos = block.indexOfFirst { it.second.contains("-->") }
            if (tsPos < 0) {
                diagnostics +=
                    SubtitleDiagnostic(
                        SubtitleDiagnosticCode.UNCLOSED_OR_INVALID_BLOCK,
                        blockStart + 1,
                        message = "Cue block has no start --> end timestamp line",
                    )
                continue
            }
            if (tsPos > 1) {
                diagnostics +=
                    SubtitleDiagnostic(
                        SubtitleDiagnosticCode.UNCLOSED_OR_INVALID_BLOCK,
                        block[tsPos - 1].first,
                        message = "Unexpected lines before the cue identifier",
                    )
            }
            val identifier = if (tsPos >= 1) block[tsPos - 1].second.trim().ifEmpty { null } else null
            val timingLine = block[tsPos]
            val arrow = timingLine.second.indexOf("-->")
            val startToken = timingLine.second.substring(0, arrow).trim()
            val endAndSettings = timingLine.second.substring(arrow + 3).trim()
            val endToken = endAndSettings.split(WHITESPACE).firstOrNull().orEmpty()
            val settings = endAndSettings.removePrefix(endToken).trim().ifEmpty { null }
            val start = parseTimestampUs(startToken, timingLine.first, diagnostics)
            val end = parseTimestampUs(endToken, timingLine.first, diagnostics)
            if (start != null && end != null) {
                cues +=
                    SubtitleCue(
                        index = cues.size + 1,
                        startUs = start,
                        endUs = end,
                        text = cleanText(block.drop(tsPos + 1).joinToString("\n") { it.second }),
                        identifier = identifier,
                        settings = settings,
                    )
            }
        }
        return SubtitleParseResult(SubtitleTrack(SubtitleFormat.WEBVTT, cues, headerTitle), diagnostics)
    }

    /** Canonical SRT export with sequential 1-based indices. */
    fun toSrt(track: SubtitleTrack): String =
        buildString {
            track.cues.forEachIndexed { i, cue ->
                if (i > 0) append("\n\n")
                val start = cue.startUs.coerceAtLeast(0L)
                val end = cue.endUs.coerceAtLeast(start)
                append(i + 1).append('\n')
                append(formatTimestamp(start, ',')).append(" --> ").append(formatTimestamp(end, ',')).append('\n')
                append(sanitizeCueText(cue.text))
            }
        }

    /** Canonical WebVTT export preserving header title, identifiers and settings. */
    fun toWebVtt(track: SubtitleTrack): String =
        buildString {
            append("WEBVTT")
            sanitizeMetadata(track.headerTitle)?.let { append(' ').append(it) }
            append("\n\n")
            track.cues.forEachIndexed { i, cue ->
                if (i > 0) append("\n\n")
                sanitizeMetadata(cue.identifier)?.let { append(it).append('\n') }
                val start = cue.startUs.coerceAtLeast(0L)
                val end = cue.endUs.coerceAtLeast(start)
                append(formatTimestamp(start, '.')).append(" --> ").append(formatTimestamp(end, '.'))
                sanitizeMetadata(cue.settings)?.let { append(' ').append(it) }
                append('\n').append(sanitizeCueText(cue.text))
            }
        }

    /** Validates [track], reporting every cue-level problem without throwing. */
    fun validate(
        track: SubtitleTrack,
        config: SubtitleValidationConfig = SubtitleValidationConfig(),
    ): List<SubtitleDiagnostic> {
        val cpsLimit =
            if (!config.maxCharsPerSecond.isFinite() || config.maxCharsPerSecond <= 0f) 20f else config.maxCharsPerSecond
        val minDuration = config.minDurationUs.coerceAtLeast(0L)
        val maxDuration = config.maxDurationUs.coerceAtLeast(0L)
        val minGap = config.minGapUs.coerceAtLeast(0L)
        val out = mutableListOf<SubtitleDiagnostic>()
        track.cues.forEachIndexed { pos, cue ->
            val line = pos + 1
            val duration = cue.durationUs
            if (cue.endUs <= cue.startUs) {
                out += diag(SubtitleDiagnosticCode.NON_POSITIVE_DURATION, line, cue, "endUs <= startUs")
            }
            if (duration < minDuration) {
                out += diag(SubtitleDiagnosticCode.DURATION_TOO_SHORT, line, cue, "duration $duration < $minDuration")
            }
            if (duration > maxDuration) {
                out += diag(SubtitleDiagnosticCode.DURATION_TOO_LONG, line, cue, "duration $duration > $maxDuration")
            }
            if (cue.text.isBlank()) {
                out += diag(SubtitleDiagnosticCode.EMPTY_CUE_TEXT, line, cue, "Cue text is blank")
            }
            if (duration > 0L) {
                val visible = cue.text.count { it != '\n' && it != '\r' }
                val cps = visible / (duration / 1_000_000.0)
                if (cps > cpsLimit) {
                    out += diag(SubtitleDiagnosticCode.EXCESSIVE_CPS, line, cue, "cps %.2f > %.2f".format(cps, cpsLimit))
                }
            }
        }
        val sorted = track.cues.sortedWith(compareBy({ it.startUs }, { it.endUs }, { it.index }))
        var runningMaxEndUs = Long.MIN_VALUE
        sorted.forEachIndexed { pos, cue ->
            if (runningMaxEndUs != Long.MIN_VALUE && cue.startUs < saturatingAdd(runningMaxEndUs, minGap)) {
                out +=
                    diag(
                        SubtitleDiagnosticCode.OVERLAPPING_CUES,
                        pos + 1,
                        cue,
                        "start ${cue.startUs} < previous end + gap",
                    )
            }
            runningMaxEndUs = maxOf(runningMaxEndUs, cue.endUs)
        }
        return out
    }

    /** Drops invalid cues, extends short ones, resolves overlaps and word-wraps text. */
    fun normalizeAndResolveOverlaps(
        track: SubtitleTrack,
        minGapUs: Long = 0L,
        minDurationUs: Long = 100_000L,
        maxLineChars: Int = 42,
        maxLinesPerCue: Int = 2,
    ): SubtitleNormalizeResult {
        val safeMinGapUs = minGapUs.coerceAtLeast(0L)
        val safeMinDurationUs = minDurationUs.coerceAtLeast(1L)
        val safeMaxLineChars = maxLineChars.coerceAtLeast(1)
        val safeMaxLines = maxLinesPerCue.coerceAtLeast(1)
        var dropped = 0
        val work = mutableListOf<CueWork>()
        for (cue in track.cues) {
            val start = cue.startUs.coerceAtLeast(0L)
            if (cue.endUs <= start || cue.text.isBlank()) {
                dropped++
                continue
            }
            var end = cue.endUs
            if (end - start < safeMinDurationUs) {
                end = saturatingAdd(start, safeMinDurationUs)
                if (end - start < safeMinDurationUs) {
                    dropped++
                    continue
                }
            }
            work += CueWork(cue, cue.copy(startUs = start, endUs = end))
        }
        work.sortWith(compareBy({ it.current.startUs }, { it.current.endUs }, { it.current.index }))
        val resolved = mutableListOf<CueWork>()
        for (item in work) {
            val prev = resolved.lastOrNull()
            if (prev == null) {
                resolved += item
                continue
            }
            val prevCue = prev.current
            val gapEnd = saturatingAdd(prevCue.endUs, safeMinGapUs)
            if (item.current.startUs >= gapEnd) {
                resolved += item
                continue
            }
            val trimmedEnd = item.current.startUs - safeMinGapUs
            if (trimmedEnd >= 0L && trimmedEnd - prevCue.startUs >= safeMinDurationUs) {
                prev.current = prevCue.copy(endUs = trimmedEnd)
                resolved += item
            } else {
                val newStart = gapEnd
                val newEnd = maxOf(item.current.endUs, saturatingAdd(newStart, safeMinDurationUs))
                if (newEnd <= newStart || newEnd - newStart < safeMinDurationUs) {
                    dropped++
                } else {
                    item.current = item.current.copy(startUs = newStart, endUs = newEnd)
                    resolved += item
                }
            }
        }
        var adjusted = 0
        val cues =
            resolved.map { item ->
                val wrapped = wrapText(item.current.text, safeMaxLineChars, safeMaxLines)
                val finalCue = item.current.copy(text = wrapped)
                if (finalCue != item.original) adjusted++
                finalCue
            }
        return SubtitleNormalizeResult(track.copy(cues = cues), adjusted, dropped)
    }

    /** Maps each cue to a [TextSource] copied from [template] with the cue text. */
    fun toTextSources(
        track: SubtitleTrack,
        template: TextSource = TextSource(text = ""),
    ): List<Pair<SubtitleCue, TextSource>> = track.cues.map { it to template.copy(text = it.text) }

    // ---- Internals ---------------------------------------------------------

    private class CueWork(
        val original: SubtitleCue,
        var current: SubtitleCue,
    )

    private fun normalizeInput(raw: String): String =
        raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')

    private fun isWebVttHeader(line: String): Boolean =
        line == "WEBVTT" || line.startsWith("WEBVTT ") || line.startsWith("WEBVTT\t")

    private fun isWebVttMetaBlock(lead: String): Boolean =
        lead == "NOTE" ||
            lead.startsWith("NOTE ") ||
            lead.startsWith("NOTE\t") ||
            lead == "STYLE" ||
            lead.startsWith("STYLE ") ||
            lead == "REGION" ||
            lead.startsWith("REGION ")

    private fun parseCueTiming(
        line: String,
        lineNumber: Int,
        diagnostics: MutableList<SubtitleDiagnostic>,
    ): Pair<Long?, Long?> {
        val arrow = line.indexOf("-->")
        val startToken = line.substring(0, arrow).trim()
        val endToken = line.substring(arrow + 3).trim().split(WHITESPACE).firstOrNull().orEmpty()
        return parseTimestampUs(startToken, lineNumber, diagnostics) to
            parseTimestampUs(endToken, lineNumber, diagnostics)
    }

    private fun parseTimestampUs(
        token: String,
        lineNumber: Int,
        diagnostics: MutableList<SubtitleDiagnostic>,
    ): Long? {
        var hours = 0L
        var minutes: Long
        var seconds: Long
        var millis: Long
        val full = TIMESTAMP_FULL.matchEntire(token)
        val short = if (full == null) TIMESTAMP_SHORT.matchEntire(token) else null
        if (full != null) {
            hours = full.groupValues[1].toLongOrNull() ?: return malformed(token, lineNumber, diagnostics)
            minutes = full.groupValues[2].toLong()
            seconds = full.groupValues[3].toLong()
            millis = full.groupValues[4].padEnd(3, '0').toLong()
        } else if (short != null) {
            minutes = short.groupValues[1].toLongOrNull() ?: return malformed(token, lineNumber, diagnostics)
            seconds = short.groupValues[2].toLong()
            millis = short.groupValues[3].padEnd(3, '0').toLong()
        } else {
            return malformed(token, lineNumber, diagnostics)
        }
        if (minutes !in 0..59 || seconds !in 0..59 || millis !in 0..999) {
            return malformed(token, lineNumber, diagnostics)
        }
        if (hours > Long.MAX_VALUE / 3_600_000_000L) return malformed(token, lineNumber, diagnostics)
        return hours * 3_600_000_000L + minutes * 60_000_000L + seconds * 1_000_000L + millis * 1_000L
    }

    private fun malformed(
        token: String,
        lineNumber: Int,
        diagnostics: MutableList<SubtitleDiagnostic>,
    ): Long? {
        diagnostics +=
            SubtitleDiagnostic(
                SubtitleDiagnosticCode.MALFORMED_TIMESTAMP,
                lineNumber,
                message = "Malformed timestamp: $token",
            )
        return null
    }

    private fun cleanText(raw: String): String = unescapeEntities(raw.replace(INLINE_TAG, ""))

    private fun unescapeEntities(text: String): String =
        ENTITY.replace(text) { match ->
            when (match.groupValues[1]) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "nbsp" -> " "
                "quot" -> "\""
                "apos", "#39" -> "'"
                else -> match.value
            }
        }

    private fun sanitizeCueText(text: String): String =
        text
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace(Regex("\n{2,}"), "\n")
            .trim()

    private fun sanitizeMetadata(value: String?): String? =
        value?.replace("\r\n", " ")?.replace('\r', ' ')?.replace('\n', ' ')?.trim()?.ifEmpty { null }

    private fun formatTimestamp(
        us: Long,
        separator: Char,
    ): String {
        val total = us.coerceAtLeast(0L)
        val hours = total / 3_600_000_000L
        val minutes = (total / 60_000_000L) % 60
        val seconds = (total / 1_000_000L) % 60
        val millis = (total % 1_000_000L) / 1_000L
        return "%02d:%02d:%02d%c%03d".format(hours, minutes, seconds, separator, millis)
    }

    private fun diag(
        code: SubtitleDiagnosticCode,
        lineNumber: Int,
        cue: SubtitleCue,
        message: String,
    ): SubtitleDiagnostic = SubtitleDiagnostic(code, lineNumber, cue.index, message)

    private fun saturatingAdd(
        a: Long,
        b: Long,
    ): Long = when {
        b > 0L && a > Long.MAX_VALUE - b -> Long.MAX_VALUE
        b < 0L && a < Long.MIN_VALUE - b -> Long.MIN_VALUE
        else -> a + b
    }

    private fun wrapText(
        text: String,
        maxChars: Int,
        maxLines: Int,
    ): String {
        val lines = mutableListOf<String>()
        for (paragraph in text.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            var current = ""
            for (word in paragraph.trim().split(WHITESPACE).filter { it.isNotEmpty() }) {
                current =
                    when {
                        current.isEmpty() -> word
                        current.length + 1 + word.length <= maxChars -> "$current $word"
                        else -> {
                            lines += current
                            word
                        }
                    }
            }
            if (current.isNotEmpty()) lines += current
        }
        if (lines.isEmpty()) return ""
        if (lines.size <= maxLines) return lines.joinToString("\n")
        return (lines.take(maxLines - 1) + lines.drop(maxLines - 1).joinToString(" ")).joinToString("\n")
    }
}
