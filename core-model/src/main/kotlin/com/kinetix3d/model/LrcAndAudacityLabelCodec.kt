// TASK-058 WS-1: Enhanced LRC and Audacity Label Track TSV codec with read-only TimelineMarker bridges.
// Pure Kotlin/JVM: zero android.* imports, immutable value types, Locale.US numeric output.

package com.kinetix3d.model

import java.util.Locale
import kotlin.math.roundToLong

enum class LabelDiagnosticCode(
    val isFatal: Boolean,
) {
    OFFSET_CLAMPED(isFatal = false),
    FREQUENCY_LINE_ATTACHED(isFatal = false),
    UNKNOWN_METADATA_TAG_IGNORED(isFatal = false),
    BLANK_LINE_SKIPPED(isFatal = false),
    NEGATIVE_TIMESTAMP_CLAMPED(isFatal = false),
    INVALID_WORD_SPAN_IGNORED(isFatal = false),
    EMPTY_INPUT(isFatal = true),
    INPUT_TOO_LARGE(isFatal = true),
    LINE_LIMIT_EXCEEDED(isFatal = true),
    LABEL_LIMIT_EXCEEDED(isFatal = true),
    MALFORMED_TIMESTAMP(isFatal = true),
    MALFORMED_LABEL_LINE(isFatal = true),
    NON_FINITE_TIMESTAMP(isFatal = true),
    INVALID_TIME_RANGE(isFatal = true),
    INVALID_FREQUENCY_RANGE(isFatal = true),
}

data class LabelDiagnostic(
    val code: LabelDiagnosticCode,
    val lineNumber: Int,
    val message: String,
) {
    fun isFatal(): Boolean = code.isFatal
}

data class LrcMetadata(
    val artist: String? = null,
    val title: String? = null,
    val album: String? = null,
    val by: String? = null,
    val offsetMs: Long = 0L,
)

data class LrcWordSpan(
    val startUs: Long,
    val text: String,
)

data class LrcEntry(
    val startUs: Long,
    val text: String,
    val words: List<LrcWordSpan> = emptyList(),
)

data class LrcDocument(
    val metadata: LrcMetadata = LrcMetadata(),
    val entries: List<LrcEntry> = emptyList(),
)

data class LrcParseResult(
    val document: LrcDocument,
    val diagnostics: List<LabelDiagnostic>,
) {
    val isValid: Boolean get() = diagnostics.none { it.isFatal() }
}

data class AudacityLabel(
    val startUs: Long,
    val endUs: Long,
    val text: String,
    val lowFreqHz: Double? = null,
    val highFreqHz: Double? = null,
) {
    val isRegion: Boolean get() = endUs > startUs
}

data class AudacityLabelParseResult(
    val labels: List<AudacityLabel>,
    val diagnostics: List<LabelDiagnostic>,
) {
    val isValid: Boolean get() = diagnostics.none { it.isFatal() }
}

object LrcAndAudacityLabelCodec {
    const val MAX_INPUT_BYTES = 262_144
    const val MAX_LINES = 4_096
    const val MAX_LABELS = 4_096
    const val MIN_OFFSET_MS = -600_000L
    const val MAX_OFFSET_MS = 600_000L

    private val POWERS_OF_TEN = longArrayOf(1L, 10L, 100L, 1_000L, 10_000L, 100_000L, 1_000_000L)
    private val LRC_METADATA_KEYS = setOf("ar", "ti", "al", "by", "offset")

    fun parseLrc(input: String): LrcParseResult {
        if (utf8ExceedsLimit(input)) return lrcFailure(LabelDiagnosticCode.INPUT_TOO_LARGE)
        val lines = normalizedLines(input)
        if (lines.all { it.isBlank() }) return lrcFailure(LabelDiagnosticCode.EMPTY_INPUT)
        if (lines.size > MAX_LINES) return lrcFailure(LabelDiagnosticCode.LINE_LIMIT_EXCEEDED)
        val diagnostics = mutableListOf<LabelDiagnostic>()
        val metadata = mutableMapOf<String, String>()
        val rawEntries = mutableListOf<RawLrcEntry>()
        var offsetMs = 0L
        linesLoop@ for ((index, line) in lines.withIndex()) {
            val lineNumber = index + 1
            if (line.isBlank()) {
                diagnostics += LabelDiagnostic(LabelDiagnosticCode.BLANK_LINE_SKIPPED, lineNumber, "Blank line")
                continue
            }
            var pos = 0
            var malformedTag = false
            val timestamps = mutableListOf<Long>()
            while (pos < line.length && line[pos] == '[') {
                val close = line.indexOf(']', pos + 1)
                if (close < 0) {
                    diagnostics += LabelDiagnostic(LabelDiagnosticCode.MALFORMED_TIMESTAMP, lineNumber, "Unclosed")
                    malformedTag = true
                    break
                }
                val tag = line.substring(pos + 1, close)
                pos = close + 1
                val tagUs = parseLrcTimestamp(tag)
                if (tagUs != null) {
                    timestamps += tagUs
                } else if (tag.contains(':') && tag.substringBefore(':') in LRC_METADATA_KEYS) {
                    if (tag.startsWith("offset:")) {
                        offsetMs = applyOffsetTag(tag, lineNumber, offsetMs, diagnostics)
                    } else {
                        metadata[tag.substringBefore(':')] = tag.substringAfter(':')
                    }
                } else if (timestamps.isEmpty() && line.substring(pos).isBlank() && tag.contains(':')) {
                    diagnostics +=
                        LabelDiagnostic(LabelDiagnosticCode.UNKNOWN_METADATA_TAG_IGNORED, lineNumber, "Tag [$tag]")
                } else {
                    diagnostics += LabelDiagnostic(LabelDiagnosticCode.MALFORMED_TIMESTAMP, lineNumber, "Tag [$tag]")
                    malformedTag = true
                }
            }
            if (malformedTag || timestamps.isEmpty()) continue
            val body = line.substring(pos)
            for (rawUs in timestamps) {
                if (rawEntries.size >= MAX_LABELS) {
                    diagnostics +=
                        LabelDiagnostic(LabelDiagnosticCode.LABEL_LIMIT_EXCEEDED, lineNumber, "Too many entries")
                    break@linesLoop
                }
                val (spans, plainText) = parseWordSpans(body, rawUs, lineNumber, diagnostics)
                rawEntries += RawLrcEntry(lineNumber, rawUs, plainText, spans)
            }
        }
        val offsetUs = offsetMs * 1_000L
        val entries =
            rawEntries
                .sortedBy { it.startUs }
                .map { raw ->
                    val words =
                        raw.words.map { word ->
                            if (word.startUs < offsetUs) diagnostics += clamped(raw.lineNumber)
                            LrcWordSpan(applyLrcOffset(word.startUs, offsetUs), word.text)
                        }
                    if (raw.startUs < offsetUs) diagnostics += clamped(raw.lineNumber)
                    LrcEntry(applyLrcOffset(raw.startUs, offsetUs), raw.text, words)
                }
        val meta = LrcMetadata(metadata["ar"], metadata["ti"], metadata["al"], metadata["by"], offsetMs)
        val sortedDiagnostics = diagnostics.sortedBy { it.lineNumber }.toList()
        return LrcParseResult(LrcDocument(meta, entries.toList()), sortedDiagnostics)
    }

    fun exportLrc(
        document: LrcDocument,
        includeMilliseconds: Boolean = false,
        includeWordSpans: Boolean = true,
    ): String {
        val metadata = document.metadata
        val rawOffsetUs = metadata.offsetMs.takeIf { it in MIN_OFFSET_MS..MAX_OFFSET_MS }?.times(1_000L) ?: 0L
        val emitOffset =
            rawOffsetUs != 0L &&
                document.entries.all { entry ->
                    isOffsetSafe(entry.startUs, rawOffsetUs) &&
                        (
                            !includeWordSpans || entry.words.isEmpty() ||
                                entry.words.all { isOffsetSafe(it.startUs, rawOffsetUs) }
                        )
                }
        val offsetUs = if (emitOffset) rawOffsetUs else 0L
        val lines = mutableListOf<String>()
        metadata.artist?.let { lines += "[ar:${sanitizeLrcText(it)}]" }
        metadata.title?.let { lines += "[ti:${sanitizeLrcText(it)}]" }
        metadata.album?.let { lines += "[al:${sanitizeLrcText(it)}]" }
        metadata.by?.let { lines += "[by:${sanitizeLrcText(it)}]" }
        if (emitOffset) {
            val sign = if (metadata.offsetMs > 0L) "+" else ""
            lines += "[offset:$sign${metadata.offsetMs}]"
        }
        for (entry in document.entries) {
            val body =
                if (includeWordSpans && entry.words.isNotEmpty()) {
                    entry.words.joinToString("") { word ->
                        val wordUs = word.startUs.coerceAtLeast(0L) + offsetUs
                        "<${formatLrcTimestamp(wordUs, includeMilliseconds)}>${sanitizeLrcText(word.text)}"
                    }
                } else {
                    sanitizeLrcText(entry.text)
                }
            val startUs = entry.startUs.coerceAtLeast(0L) + offsetUs
            lines += "[${formatLrcTimestamp(startUs, includeMilliseconds)}]$body"
        }
        return lines.joinToString("\n")
    }

    fun parseAudacityLabels(input: String): AudacityLabelParseResult {
        if (utf8ExceedsLimit(input)) return audacityFailure(LabelDiagnosticCode.INPUT_TOO_LARGE)
        val lines = normalizedLines(input)
        if (lines.all { it.isBlank() }) return audacityFailure(LabelDiagnosticCode.EMPTY_INPUT)
        if (lines.size > MAX_LINES) return audacityFailure(LabelDiagnosticCode.LINE_LIMIT_EXCEEDED)
        val diagnostics = mutableListOf<LabelDiagnostic>()
        val labels = mutableListOf<AudacityLabel>()
        for ((index, line) in lines.withIndex()) {
            val lineNumber = index + 1
            if (line.isBlank()) {
                diagnostics += LabelDiagnostic(LabelDiagnosticCode.BLANK_LINE_SKIPPED, lineNumber, "Blank line")
                continue
            }
            if (line.startsWith("\\\t") || line.startsWith("\t\t")) {
                handleContinuation(line, lineNumber, labels, diagnostics)
                continue
            }
            val parts = line.split('\t', limit = 3)
            if (parts.size < 2) {
                diagnostics += LabelDiagnostic(LabelDiagnosticCode.MALFORMED_LABEL_LINE, lineNumber, "Missing tab")
                continue
            }
            val start = parts[0].trim().toDoubleOrNull()
            val end = parts[1].trim().toDoubleOrNull()
            if (start == null || end == null || !start.isFinite() || !end.isFinite() ||
                start * 1_000_000.0 >= Long.MAX_VALUE.toDouble() ||
                end * 1_000_000.0 >= Long.MAX_VALUE.toDouble()
            ) {
                diagnostics += LabelDiagnostic(LabelDiagnosticCode.NON_FINITE_TIMESTAMP, lineNumber, "Bad time")
                continue
            }
            if (start < 0.0 || end < 0.0 || end < start) {
                diagnostics += LabelDiagnostic(LabelDiagnosticCode.INVALID_TIME_RANGE, lineNumber, "Bad range")
                continue
            }
            if (labels.size >= MAX_LABELS) {
                diagnostics += LabelDiagnostic(LabelDiagnosticCode.LABEL_LIMIT_EXCEEDED, lineNumber, "Too many labels")
                break
            }
            val startUs = (start * 1_000_000.0).roundToLong().coerceAtLeast(0L)
            val endUs = (end * 1_000_000.0).roundToLong().coerceAtLeast(0L)
            labels += AudacityLabel(startUs, endUs, parts.getOrElse(2) { "" })
        }
        return AudacityLabelParseResult(labels.toList(), diagnostics.toList())
    }

    fun exportAudacityLabels(
        labels: List<AudacityLabel>,
        precision: Int = 6,
    ): String {
        val p = precision.coerceIn(0, 6)
        val lines = mutableListOf<String>()
        for (label in labels) {
            val safeStart = label.startUs.coerceAtLeast(0L)
            val safeEnd = label.endUs.coerceAtLeast(safeStart)
            val start = formatAudacitySeconds(safeStart, p)
            val end = formatAudacitySeconds(safeEnd, p)
            lines += "$start\t$end\t${sanitizeAudacityText(label.text)}"
            val low = sanitizeFrequency(label.lowFreqHz)
            val high = sanitizeFrequency(label.highFreqHz)
            if (low == null && high == null) continue
            val lowHz = if (low != null && high != null) minOf(low, high) else low
            val highHz = if (low != null && high != null) maxOf(low, high) else high
            val lowText = String.format(Locale.US, "%.${p}f", lowHz ?: -1.0)
            val highText = String.format(Locale.US, "%.${p}f", highHz ?: -1.0)
            lines += "\\\t$lowText\t$highText"
        }
        return lines.joinToString("\n")
    }

    fun lrcToTimelineMarkers(
        document: LrcDocument,
        idPrefix: String = "lrc",
    ): List<TimelineMarker> {
        val safePrefix = idPrefix.ifBlank { "lrc" }
        return document.entries.mapIndexed { index, entry ->
            TimelineMarker("${safePrefix}_$index", entry.startUs.coerceAtLeast(0L), entry.text)
        }
    }

    fun timelineMarkersToLrc(
        markers: List<TimelineMarker>,
        metadata: LrcMetadata = LrcMetadata(),
    ): LrcDocument =
        LrcDocument(metadata, markers.sortedBy { it.ptsUs }.map { LrcEntry(it.ptsUs.coerceAtLeast(0L), it.label) })

    fun audacityToTimelineMarkers(
        labels: List<AudacityLabel>,
        idPrefix: String = "aud",
    ): List<TimelineMarker> {
        val safePrefix = idPrefix.ifBlank { "aud" }
        return labels.mapIndexed { index, label ->
            TimelineMarker("${safePrefix}_$index", label.startUs.coerceAtLeast(0L), label.text)
        }
    }

    fun timelineMarkersToAudacity(markers: List<TimelineMarker>): List<AudacityLabel> =
        markers
            .sortedBy { it.ptsUs }
            .map {
                val us = it.ptsUs.coerceAtLeast(0L)
                AudacityLabel(startUs = us, endUs = us, text = it.label)
            }

    private fun lrcFailure(code: LabelDiagnosticCode): LrcParseResult =
        LrcParseResult(LrcDocument(), listOf(LabelDiagnostic(code, 1, code.name)))

    private fun audacityFailure(code: LabelDiagnosticCode): AudacityLabelParseResult =
        AudacityLabelParseResult(emptyList(), listOf(LabelDiagnostic(code, 1, code.name)))

    private fun clamped(lineNumber: Int): LabelDiagnostic =
        LabelDiagnostic(LabelDiagnosticCode.NEGATIVE_TIMESTAMP_CLAMPED, lineNumber, "Clamped to zero")

    private fun applyOffsetTag(
        tag: String,
        lineNumber: Int,
        previousOffsetMs: Long,
        diagnostics: MutableList<LabelDiagnostic>,
    ): Long {
        val parsed = tag.substringAfter(':').trim().toLongOrNull()
        if (parsed == null) {
            diagnostics += LabelDiagnostic(LabelDiagnosticCode.UNKNOWN_METADATA_TAG_IGNORED, lineNumber, "Tag [$tag]")
            return previousOffsetMs
        }
        val clamped = parsed.coerceIn(MIN_OFFSET_MS, MAX_OFFSET_MS)
        if (clamped != parsed) {
            diagnostics += LabelDiagnostic(LabelDiagnosticCode.OFFSET_CLAMPED, lineNumber, "Clamped")
        }
        return clamped
    }

    private fun normalizedLines(input: String): List<String> {
        val text = input.trimStart('\uFEFF').replace("\r\n", "\n").replace('\r', '\n')
        val lines = text.split('\n')
        return if (lines.size > 1 && lines.last().isEmpty()) lines.dropLast(1) else lines
    }

    private fun utf8ExceedsLimit(input: String): Boolean {
        if (input.length > MAX_INPUT_BYTES) return true
        var bytes = 0
        var index = 0
        while (index < input.length) {
            val c = input[index]
            val pair = c.isHighSurrogate() && index + 1 < input.length && input[index + 1].isLowSurrogate()
            bytes +=
                when {
                    c.code <= 0x7F -> 1
                    c.code <= 0x7FF -> 2
                    pair -> 4
                    else -> 3
                }
            index += if (pair) 2 else 1
            if (bytes > MAX_INPUT_BYTES) return true
        }
        return false
    }

    private fun parseLrcTimestamp(raw: String): Long? {
        val colon = raw.indexOf(':')
        if (colon <= 0) return null
        val mm = raw.substring(0, colon).toLongOrNull() ?: return null
        if (mm < 0L) return null
        val rest = raw.substring(colon + 1)
        val dot = rest.indexOf('.')
        val ssText = if (dot < 0) rest else rest.substring(0, dot)
        if (ssText.length != 2 || ssText.any { !it.isDigit() }) return null
        val ss = ssText.toLong()
        if (ss >= 60L) return null
        val frac = if (dot < 0) "" else rest.substring(dot + 1)
        if (frac.isNotEmpty() && (frac.length !in 2..3 || frac.any { !it.isDigit() })) return null
        val fracUs = if (frac.isEmpty()) 0L else frac.toLong() * (if (frac.length == 2) 10_000L else 1_000L)
        val subUs = ss * 1_000_000L + fracUs
        if (mm > (Long.MAX_VALUE - subUs) / 60_000_000L) return null
        return mm * 60_000_000L + subUs
    }

    private fun applyLrcOffset(
        rawUs: Long,
        offsetUs: Long,
    ): Long =
        when {
            offsetUs < 0L && rawUs > Long.MAX_VALUE + offsetUs -> Long.MAX_VALUE
            rawUs < offsetUs -> 0L
            else -> rawUs - offsetUs
        }

    private fun parseWordSpans(
        body: String,
        entryStartUs: Long,
        lineNumber: Int,
        diagnostics: MutableList<LabelDiagnostic>,
    ): Pair<List<LrcWordSpan>, String> {
        val spans = mutableListOf<LrcWordSpan>()
        val buffer = StringBuilder()
        var spanStartUs = entryStartUs
        var spanOpen = false
        var sawTag = false
        var index = 0

        fun flushSpan() {
            if (!spanOpen && buffer.isEmpty()) return
            spans += LrcWordSpan(spanStartUs, buffer.toString())
            buffer.setLength(0)
            spanOpen = false
        }

        while (index < body.length) {
            if (body[index] != '<') {
                buffer.append(body[index++])
                continue
            }
            sawTag = true
            val close = body.indexOf('>', index + 1)
            val tagUs = if (close < 0) null else parseLrcTimestamp(body.substring(index + 1, close))
            if (tagUs == null) {
                diagnostics += LabelDiagnostic(LabelDiagnosticCode.INVALID_WORD_SPAN_IGNORED, lineNumber, "Bad span")
                index = if (close < 0) body.length else close + 1
                continue
            }
            flushSpan()
            spanStartUs = tagUs
            spanOpen = true
            index = close + 1
        }
        if (spanOpen || sawTag) flushSpan()
        val plainText = if (sawTag) spans.joinToString("") { it.text } else body
        return spans to plainText
    }

    private fun formatLrcTimestamp(
        us: Long,
        includeMilliseconds: Boolean,
    ): String {
        val unit = if (includeMilliseconds) 1_000L else 10_000L
        val digits = if (includeMilliseconds) 3 else 2
        val scale = POWERS_OF_TEN[digits]
        val rounded = roundHalfUp(us, unit)
        val totalSeconds = rounded / scale
        val fraction = rounded % scale
        return String.format(Locale.US, "%02d:%02d.%0${digits}d", totalSeconds / 60L, totalSeconds % 60L, fraction)
    }

    private fun roundHalfUp(
        us: Long,
        unit: Long,
    ): Long {
        val safeUs = us.coerceAtLeast(0L)
        val q = safeUs / unit
        val r = safeUs % unit
        val maxQ = Long.MAX_VALUE / unit
        return if (unit > 1L && r >= unit / 2 && q < maxQ) q + 1L else q.coerceAtMost(maxQ)
    }

    private fun isOffsetSafe(
        us: Long,
        offsetUs: Long,
    ): Boolean {
        val safeUs = us.coerceAtLeast(0L)
        return if (offsetUs < 0L) safeUs >= -offsetUs else safeUs <= Long.MAX_VALUE - offsetUs
    }

    private fun handleContinuation(
        line: String,
        lineNumber: Int,
        labels: MutableList<AudacityLabel>,
        diagnostics: MutableList<LabelDiagnostic>,
    ) {
        val parts = line.split('\t')
        val base = if (line.startsWith("\t\t")) 2 else 1
        val lowToken = parts.getOrNull(base)
        val highToken = parts.getOrNull(base + 1)
        if (parts.size < base + 2 || lowToken.isNullOrBlank() || highToken.isNullOrBlank()) {
            diagnostics += LabelDiagnostic(LabelDiagnosticCode.MALFORMED_LABEL_LINE, lineNumber, "Bad frequency row")
            return
        }
        val previous = labels.lastOrNull()
        if (previous == null) {
            diagnostics += LabelDiagnostic(LabelDiagnosticCode.MALFORMED_LABEL_LINE, lineNumber, "Orphan frequency row")
            return
        }
        val low = lowToken.trim().toDoubleOrNull()
        val high = highToken.trim().toDoubleOrNull()
        val invalid =
            low == null || high == null || !low.isFinite() || !high.isFinite() ||
                (low < 0.0 && low != -1.0) || (high < 0.0 && high != -1.0)
        if (invalid) {
            diagnostics += LabelDiagnostic(LabelDiagnosticCode.INVALID_FREQUENCY_RANGE, lineNumber, "Bad frequency")
            return
        }
        val lowHz = low?.let { if (it == -1.0) null else it + 0.0 }
        val highHz = high?.let { if (it == -1.0) null else it + 0.0 }
        if (lowHz != null && highHz != null && highHz < lowHz) {
            diagnostics += LabelDiagnostic(LabelDiagnosticCode.INVALID_FREQUENCY_RANGE, lineNumber, "Inverted range")
            return
        }
        labels[labels.size - 1] = previous.copy(lowFreqHz = lowHz, highFreqHz = highHz)
        diagnostics += LabelDiagnostic(LabelDiagnosticCode.FREQUENCY_LINE_ATTACHED, lineNumber, "Frequency attached")
    }

    private fun formatAudacitySeconds(
        us: Long,
        precision: Int,
    ): String {
        val power = POWERS_OF_TEN[precision]
        val rounded = roundHalfUp(us, POWERS_OF_TEN[6 - precision])
        val seconds = rounded / power
        val fraction = rounded % power
        return if (precision == 0) {
            seconds.toString()
        } else {
            String.format(Locale.US, "%d.%0${precision}d", seconds, fraction)
        }
    }

    private fun sanitizeFrequency(freq: Double?): Double? {
        if (freq == null || !freq.isFinite() || freq < 0.0 || freq > 1e12) return null
        return if (freq == 0.0) 0.0 else freq
    }

    private fun sanitizeAudacityText(text: String): String =
        text.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ')

    private fun sanitizeLrcText(raw: String): String =
        raw
            .replace("\r\n", " ")
            .replace('\r', ' ')
            .replace('\n', ' ')
            .replace("[", "")
            .replace("]", "")
            .replace("<", "")
            .replace(">", "")

    private class RawLrcEntry(
        val lineNumber: Int,
        val startUs: Long,
        val text: String,
        val words: List<LrcWordSpan>,
    )
}
