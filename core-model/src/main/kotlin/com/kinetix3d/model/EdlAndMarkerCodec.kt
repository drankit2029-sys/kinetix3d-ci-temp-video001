// TASK-054 WS-1: CMX 3600 EDL, YouTube chapters and FFmpeg ;FFMETADATA1 marker codec. Zero android.* imports.

package com.kinetix3d.model

import java.util.Locale
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.roundToLong

enum class CodecFormat { CMX3600_EDL, YOUTUBE_CHAPTERS, FFMPEG_METADATA }

enum class EdlDiagnosticCode(
    val isFatal: Boolean,
) {
    UNKNOWN_LINE(isFatal = false),
    DROP_FRAME_ADJUSTED(isFatal = false),
    DUPLICATE_MARKER_ID(isFatal = false),

    EMPTY_INPUT(isFatal = true),
    INPUT_TOO_LARGE(isFatal = true),
    INVALID_TIMECODE(isFatal = true),
    INVALID_FPS(isFatal = true),
    INVALID_RANGE(isFatal = true),
    NON_MONOTONIC_CHAPTERS(isFatal = true),
    MALFORMED_EVENT(isFatal = true),
    MISSING_HEADER(isFatal = true),
}

data class EdlDiagnostic(
    val code: EdlDiagnosticCode,
    val lineNumber: Int,
    val message: String,
) {
    fun isFatal(): Boolean = code.isFatal
}

data class SmpteTimecode(
    val hours: Int,
    val minutes: Int,
    val seconds: Int,
    val frames: Int,
    val dropFrame: Boolean = false,
)

data class EdlEvent(
    val eventNumber: Int,
    val reelName: String,
    val trackCode: String,
    val editType: String = "C",
    val sourceIn: SmpteTimecode,
    val sourceOut: SmpteTimecode,
    val recordIn: SmpteTimecode,
    val recordOut: SmpteTimecode,
    val clipName: String? = null,
    val sourceFile: String? = null,
)

data class EdlDocument(
    val title: String,
    val fcmDropFrame: Boolean,
    val events: List<EdlEvent>,
) {
    val safeEvents: List<EdlEvent> get() = events.toList()
}

data class EdlParseResult(
    val document: EdlDocument?,
    val diagnostics: List<EdlDiagnostic>,
) {
    val isValid: Boolean get() = document != null && diagnostics.none { it.isFatal() }
}

data class ChapterParseResult(
    val markers: List<TimelineMarker>,
    val diagnostics: List<EdlDiagnostic>,
) {
    val isValid: Boolean get() = diagnostics.none { it.isFatal() }
}

object EdlAndMarkerCodec {
    const val MAX_INPUT_BYTES = 8 * 1024 * 1024
    const val MAX_INPUT_LINES = 100_000
    const val MAX_EVENTS = 25_000
    const val MAX_MARKERS = 10_000

    private val TIMECODE = Regex("""^(\d{2,}):(\d{2}):(\d{2})([:;])(\d{2})$""")
    private val METADATA_ESCAPE = Regex("""\\([\\=;#\n])""")

    // ---- SMPTE timecode math ----------------------------------------------

    fun isDropFrameRate(fps: Double): Boolean =
        fps.isFinite() &&
            (abs(fps - 30000.0 / 1001.0) < 0.02 || abs(fps - 60000.0 / 1001.0) < 0.02)

    fun formatTimecode(
        ptsUs: Long,
        fps: Double,
        dropFrame: Boolean = isDropFrameRate(fps),
    ): String {
        require(fps.isFinite() && fps > 0.0) { "fps must be finite and positive: $fps" }
        val nom = round(fps).toInt().coerceAtLeast(1)
        val df = dropFrame && isDropFrameRate(fps)
        val rate = if (df) nom * 1000.0 / 1001.0 else nom.toDouble()
        val realFrames = (ptsUs.coerceAtLeast(0L) * rate / 1_000_000.0).roundToLong().coerceAtLeast(0L)
        val display = if (df) toDropFrameNumber(realFrames, nom) else realFrames
        val hh = display / (3600L * nom)
        val mm = (display / (60L * nom)) % 60
        val ss = (display / nom) % 60
        val ff = display % nom
        return String.format(Locale.US, "%02d:%02d:%02d%c%02d", hh, mm, ss, if (df) ';' else ':', ff)
    }

    fun parseTimecode(
        text: String,
        fps: Double,
    ): SmpteTimecode? {
        if (!fps.isFinite() || fps <= 0.0) return null
        val match = TIMECODE.matchEntire(text.trim()) ?: return null
        val hh = match.groupValues[1].toIntOrNull() ?: return null
        val mm = match.groupValues[2].toInt()
        val ss = match.groupValues[3].toInt()
        val ff = match.groupValues[5].toInt()
        val nom = round(fps).toInt().coerceAtLeast(1)
        if (mm >= 60 || ss >= 60 || ff >= nom) return null
        val df = match.groupValues[4] == ";" && isDropFrameRate(fps)
        val drop = dropFrames(nom)
        if (df && mm % 10 != 0 && ss == 0 && ff < drop) return null
        return SmpteTimecode(hh, mm, ss, ff, dropFrame = df)
    }

    fun timecodeToPtsUs(
        tc: SmpteTimecode,
        fps: Double,
    ): Long {
        require(fps.isFinite() && fps > 0.0) { "fps must be finite and positive: $fps" }
        val nom = round(fps).toInt().coerceAtLeast(1)
        val total = ((tc.hours.toLong() * 60 + tc.minutes) * 60 + tc.seconds) * nom + tc.frames
        val df = tc.dropFrame && isDropFrameRate(fps)
        val minutes = tc.hours * 60 + tc.minutes
        val real = if (df) total - dropFrames(nom) * (minutes - minutes / 10) else total
        val rate = if (df) nom * 1000.0 / 1001.0 else nom.toDouble()
        return (real * 1_000_000.0 / rate).roundToLong().coerceAtLeast(0L)
    }

    // ---- CMX 3600 EDL ------------------------------------------------------

    fun exportEdl(
        project: ProjectState,
        comp: CompositionGraph = project.activeComposition(),
        title: String = comp.name,
        dropFrame: Boolean = isDropFrameRate(comp.settings.fps),
    ): String {
        val fps = comp.settings.fps
        val df = dropFrame && isDropFrameRate(fps)
        val tracks = comp.tracks.associateBy { it.trackId }
        val ordered =
            comp.clips.values
                .filter { clip -> tracks[clip.trackId]?.let { it.type != TrackType.FOLDER } == true }
                .sortedWith(compareBy({ it.timelineInUs }, { it.clipId }))
        val sb = StringBuilder()
        sb.append("TITLE: ").append(sanitizeTitle(title)).append('\n')
        sb.append("FCM: ").append(if (df) "DROP FRAME" else "NON-DROP FRAME").append('\n')
        ordered.take(MAX_EVENTS).forEachIndexed { i, clip ->
            val track = tracks.getValue(clip.trackId)
            val trackCode = if (track.type == TrackType.AUDIO) "A" else "V"
            val asset = clip.assetId?.let { project.mediaPool[it] }
            val reel = sanitizeReel(asset?.displayName())
            sb.append(String.format(Locale.US, "%03d  %-8s %-5s %-4s", i + 1, reel, trackCode, "C"))
            listOf(clip.sourceInUs, clip.sourceOutUs, clip.timelineInUs, clip.timelineOutUs)
                .forEach { sb.append(' ').append(formatTimecode(it, fps, df)) }
            sb.append('\n')
            sb.append("* FROM CLIP NAME: ").append(asset?.displayName() ?: clip.clipId).append('\n')
            if (!asset?.uri.isNullOrBlank()) sb.append("* SOURCE FILE: ").append(asset?.uri).append('\n')
        }
        return sb.toString()
    }

    fun parseEdl(
        raw: String,
        fps: Double,
    ): EdlParseResult {
        val diagnostics = mutableListOf<EdlDiagnostic>()

        fun fail(
            code: EdlDiagnosticCode,
            line: Int,
            message: String,
        ): EdlParseResult {
            diagnostics += EdlDiagnostic(code, line, message)
            return EdlParseResult(null, diagnostics)
        }
        if (!fps.isFinite() || fps <= 0.0) return fail(EdlDiagnosticCode.INVALID_FPS, 0, "Invalid fps: $fps")
        if (exceedsUtf8ByteLimit(raw, MAX_INPUT_BYTES)) return fail(EdlDiagnosticCode.INPUT_TOO_LARGE, 0, "Too big")
        val input = raw.removePrefix("\uFEFF")
        if (input.isBlank()) return fail(EdlDiagnosticCode.EMPTY_INPUT, 0, "Empty EDL input")
        var title = ""
        var fcmDrop = false
        var sawHeader = false
        val events = mutableListOf<EdlEvent>()
        var lastEvent: EdlEvent? = null
        var lineNumber = 0
        for (line in input.lineSequence()) {
            lineNumber++
            if (lineNumber > MAX_INPUT_LINES) {
                return fail(EdlDiagnosticCode.INPUT_TOO_LARGE, lineNumber, "Input exceeds $MAX_INPUT_LINES lines")
            }
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            when {
                trimmed.startsWith("TITLE:") -> {
                    title = trimmed.removePrefix("TITLE:").trim()
                    sawHeader = true
                }

                trimmed.startsWith("FCM:") -> {
                    fcmDrop =
                        trimmed
                            .substringAfter(':')
                            .trim()
                            .uppercase(Locale.US)
                            .startsWith("DROP")
                    sawHeader = true
                }

                trimmed.startsWith("* FROM CLIP NAME:") || trimmed.startsWith("* SOURCE FILE:") -> {
                    val isName = trimmed.startsWith("* FROM CLIP NAME:")
                    val value = trimmed.substringAfter(':').trim()
                    lastEvent?.let { ev ->
                        val next = if (isName) ev.copy(clipName = value) else ev.copy(sourceFile = value)
                        events[events.lastIndex] = next
                        lastEvent = next
                    }
                }

                trimmed.startsWith("*") -> {
                    diagnostics += EdlDiagnostic(EdlDiagnosticCode.UNKNOWN_LINE, lineNumber, "?")
                }

                else -> {
                    val tokens = trimmed.split(Regex("""\s+"""))
                    val eventNumber = tokens[0].toIntOrNull()
                    if (eventNumber == null) {
                        diagnostics +=
                            EdlDiagnostic(EdlDiagnosticCode.UNKNOWN_LINE, lineNumber, "Unknown line: $trimmed")
                        continue
                    }
                    if (tokens.size < 8) return fail(EdlDiagnosticCode.MALFORMED_EVENT, lineNumber, "Short event")
                    if (events.size >= MAX_EVENTS) {
                        return fail(EdlDiagnosticCode.INPUT_TOO_LARGE, lineNumber, "More than $MAX_EVENTS events")
                    }
                    val tc = (4..7).map { parseTimecode(tokens[it], fps) }
                    if (tc.any { it == null }) return fail(EdlDiagnosticCode.INVALID_TIMECODE, lineNumber, "TC")
                    val srcIn = tc[0]!!
                    val srcOut = tc[1]!!
                    val recIn = tc[2]!!
                    val recOut = tc[3]!!
                    if (inverted(srcIn, srcOut, fps) || inverted(recIn, recOut, fps)) {
                        return fail(EdlDiagnosticCode.INVALID_RANGE, lineNumber, "Inverted range in event $eventNumber")
                    }
                    val event = EdlEvent(eventNumber, tokens[1], tokens[2], tokens[3], srcIn, srcOut, recIn, recOut)
                    events += event
                    lastEvent = event
                }
            }
        }
        if (!sawHeader && events.isEmpty()) {
            return fail(EdlDiagnosticCode.MISSING_HEADER, 1, "No TITLE:/FCM: header or edit events")
        }
        return EdlParseResult(EdlDocument(title, fcmDrop, events.toList()), diagnostics)
    }

    fun validate(
        doc: EdlDocument,
        fps: Double,
    ): List<EdlDiagnostic> {
        val out = mutableListOf<EdlDiagnostic>()
        if (!fps.isFinite() || fps <= 0.0) out += EdlDiagnostic(EdlDiagnosticCode.INVALID_FPS, 0, "Invalid fps: $fps")
        doc.events.forEachIndexed { pos, event ->
            val line = pos + 1

            fun add(
                code: EdlDiagnosticCode,
                msg: String,
            ) = out.add(EdlDiagnostic(code, line, msg))
            if (event.eventNumber < 0) add(EdlDiagnosticCode.MALFORMED_EVENT, "Negative event number")
            if (fps.isFinite() && fps > 0.0) {
                if (inverted(event.sourceIn, event.sourceOut, fps)) add(EdlDiagnosticCode.INVALID_RANGE, "src out < in")
                if (inverted(event.recordIn, event.recordOut, fps)) add(EdlDiagnosticCode.INVALID_RANGE, "rec out < in")
            }
        }
        return out
    }

    // ---- YouTube chapters --------------------------------------------------

    fun exportYouTubeChapters(
        markers: List<TimelineMarker>,
        includeHours: Boolean? = null,
    ): String {
        val sorted = markers.sortedBy { it.ptsUs }
        val withHours = includeHours ?: ((sorted.lastOrNull()?.ptsUs ?: 0L) >= 3_600_000_000L)
        return sorted
            .mapIndexed { i, marker ->
                val raw = marker.label.replace('\r', ' ').replace('\n', ' ')
                val label = raw.trim().ifEmpty { "Chapter ${i + 1}" }
                val s = marker.ptsUs.coerceAtLeast(0L) / 1_000_000L
                val stamp =
                    if (withHours) {
                        String.format(Locale.US, "%02d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
                    } else {
                        String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
                    }
                "$stamp $label"
            }.joinToString("\n")
    }

    fun parseYouTubeChapters(
        raw: String,
        idPrefix: String = "yt-ch",
    ): ChapterParseResult {
        val diagnostics = mutableListOf<EdlDiagnostic>()
        val markers = mutableListOf<TimelineMarker>()
        var lineNumber = 0
        for (line in raw.removePrefix("\uFEFF").lineSequence()) {
            lineNumber++
            if (lineNumber > MAX_INPUT_LINES || markers.size > MAX_MARKERS) {
                diagnostics += EdlDiagnostic(EdlDiagnosticCode.INPUT_TOO_LARGE, lineNumber, "Chapter input too large")
                return ChapterParseResult(markers.toList(), diagnostics)
            }
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val stamp = trimmed.substringBefore(' ')
            val label = trimmed.substringAfter(' ', "").trim()
            val pts = parseChapterTimestampUs(stamp)
            if (pts == null) {
                diagnostics += EdlDiagnostic(EdlDiagnosticCode.INVALID_TIMECODE, lineNumber, "Bad: $stamp")
                continue
            }
            val prevPts = markers.lastOrNull()?.ptsUs
            if (prevPts != null && pts < prevPts) {
                diagnostics += EdlDiagnostic(EdlDiagnosticCode.NON_MONOTONIC_CHAPTERS, lineNumber, "Decreasing")
            }
            markers +=
                TimelineMarker("$idPrefix-${markers.size + 1}", pts, label.ifEmpty { "Chapter ${markers.size + 1}" })
        }
        return ChapterParseResult(markers.toList(), diagnostics)
    }

    // ---- FFmpeg ;FFMETADATA1 ----------------------------------------------

    fun exportFfmpegMetadata(
        markers: List<TimelineMarker>,
        totalDurationUs: Long? = null,
        title: String? = null,
    ): String {
        val sorted = markers.sortedBy { it.ptsUs }
        val sb = StringBuilder()
        sb.append(";FFMETADATA1\n")
        title?.let { sb.append("title=").append(escapeMetadata(it)).append('\n') }
        sorted.forEachIndexed { i, marker ->
            val startMs = marker.ptsUs.coerceAtLeast(0L) / 1_000L
            val nextMs = sorted.getOrNull(i + 1)?.ptsUs?.let { it.coerceAtLeast(0L) / 1_000L }
            val endMs = nextMs ?: totalDurationUs?.let { maxOf(startMs + 1, it / 1_000L) } ?: (startMs + 1_000L)
            sb.append("[CHAPTER]\nTIMEBASE=1/1000\nSTART=").append(startMs).append('\n')
            sb.append("END=").append(endMs).append('\n')
            sb.append("title=").append(escapeMetadata(marker.label.ifBlank { "Chapter ${i + 1}" })).append('\n')
        }
        return sb.toString()
    }

    fun parseFfmpegMetadata(
        raw: String,
        idPrefix: String = "ff-ch",
    ): ChapterParseResult {
        val diagnostics = mutableListOf<EdlDiagnostic>()
        val markers = mutableListOf<TimelineMarker>()
        var chapter = Triple<Long?, Long?, String?>(null, null, null)
        var tbNum = 1L
        var tbDen = 1000L
        var lineNumber = 0

        fun flush() {
            val (start, end, name) = chapter
            if (start != null) {
                if (end != null && end < start) {
                    diagnostics += EdlDiagnostic(EdlDiagnosticCode.INVALID_RANGE, lineNumber, "END < START")
                } else {
                    markers += TimelineMarker("$idPrefix-${markers.size + 1}", start, name.orEmpty())
                }
            }
            chapter = Triple(null, null, null)
            tbNum = 1L
            tbDen = 1000L
        }
        var pending: String? = null
        for (physical in raw.removePrefix("\uFEFF").lineSequence()) {
            lineNumber++
            if (lineNumber > MAX_INPUT_LINES) {
                diagnostics += EdlDiagnostic(EdlDiagnosticCode.INPUT_TOO_LARGE, lineNumber, "Metadata input too large")
                return ChapterParseResult(markers.toList(), diagnostics)
            }
            val combined = if (pending == null) physical else pending + "\n" + physical
            if (hasOddTrailingBackslashes(combined)) {
                pending = combined
                continue
            }
            pending = null
            val line = unescapeMetadata(combined)
            val trimmed = line.trim()
            when {
                trimmed == "[CHAPTER]" -> {
                    flush()
                }

                trimmed.startsWith(";") || trimmed.isEmpty() -> {
                    Unit
                }

                trimmed.startsWith("TIMEBASE=") -> {
                    val parts = trimmed.substringAfter('=').split('/')
                    val num = parts.getOrNull(0)?.toLongOrNull() ?: 0L
                    val den = parts.getOrNull(1)?.toLongOrNull() ?: 0L
                    if (num > 0L && den > 0L) {
                        tbNum = num
                        tbDen = den
                    }
                }

                trimmed.startsWith("START=") -> {
                    chapter = chapter.copy(first = metadataTimeToUs(trimmed.substringAfter('='), tbNum, tbDen))
                }

                trimmed.startsWith("END=") -> {
                    chapter = chapter.copy(second = metadataTimeToUs(trimmed.substringAfter('='), tbNum, tbDen))
                }

                trimmed.startsWith("title=") -> {
                    chapter = chapter.copy(third = trimmed.removePrefix("title="))
                }

                else -> {
                    Unit
                } // Unknown global/chapter keys are ignored cleanly.
            }
        }
        flush()
        return ChapterParseResult(markers.toList(), diagnostics)
    }

    // ---- Internals ---------------------------------------------------------

    private fun dropFrames(nom: Int): Int = if (nom >= 60) 4 else 2

    private fun inverted(
        from: SmpteTimecode,
        to: SmpteTimecode,
        fps: Double,
    ): Boolean = timecodeToPtsUs(to, fps) < timecodeToPtsUs(from, fps)

    private fun toDropFrameNumber(
        realFrames: Long,
        nom: Int,
    ): Long {
        val drop = dropFrames(nom).toLong()
        val perMin = nom * 60L - drop
        val per10Min = nom * 600L - 9 * drop
        val d = realFrames / per10Min
        val m = realFrames % per10Min
        return realFrames + drop * 9 * d + if (m > drop) drop * ((m - drop) / perMin) else 0L
    }

    private fun parseChapterTimestampUs(stamp: String): Long? {
        val values = stamp.split(':').map { it.toLongOrNull() ?: return null }
        if (values.size !in 2..3) return null
        val (hours, minutes, seconds) =
            if (values.size == 3) Triple(values[0], values[1], values[2]) else Triple(0L, values[0], values[1])
        if (seconds >= 60L || (values.size == 3 && minutes >= 60L)) return null
        return ((hours * 60 + minutes) * 60 + seconds) * 1_000_000L
    }

    private fun sanitizeTitle(title: String): String =
        title
            .replace("\r\n", " ")
            .replace('\r', ' ')
            .replace('\n', ' ')
            .trim()
            .ifEmpty { "UNTITLED" }

    private fun sanitizeReel(name: String?): String {
        val sb = StringBuilder()
        for (ch in (name ?: "").uppercase(Locale.US)) {
            if (sb.length >= 8) break
            sb.append(if (ch in 'A'..'Z' || ch in '0'..'9' || ch == '_') ch else '_')
        }
        return sb.toString().trim('_').ifEmpty { "AX" }
    }

    private fun metadataTimeToUs(
        value: String,
        num: Long,
        den: Long,
    ): Long? {
        val v = value.trim().toLongOrNull() ?: return null
        if (v < 0L || num <= 0L || v > Long.MAX_VALUE / 1_000_000L) return null
        val scaled = v * 1_000_000L
        return if (scaled > Long.MAX_VALUE / num) null else scaled * num / den
    }

    private fun escapeMetadata(value: String): String {
        val sb = StringBuilder()
        for (ch in value.replace("\r", "")) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '=' -> sb.append("\\=")
                ';' -> sb.append("\\;")
                '#' -> sb.append("\\#")
                '\n' -> sb.append("\\\n")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun hasOddTrailingBackslashes(line: String): Boolean = line.takeLastWhile { it == '\\' }.length % 2 == 1

    private fun unescapeMetadata(line: String): String = METADATA_ESCAPE.replace(line) { it.groupValues[1] }

    // Zero-allocation UTF-8 probe: UTF-16 length is always <= UTF-8 length.
    private fun exceedsUtf8ByteLimit(
        raw: String,
        maxBytes: Int,
    ): Boolean {
        if (raw.length > maxBytes) return true
        var bytes = 0L
        var i = 0
        while (i < raw.length) {
            val cp = Character.codePointAt(raw, i)
            val wide = Character.charCount(cp) == 2
            val width =
                if (cp <= 0x7F) {
                    1
                } else if (cp <= 0x7FF) {
                    2
                } else if (wide) {
                    4
                } else {
                    3
                }
            bytes += width
            if (bytes > maxBytes) return true
            i += Character.charCount(cp)
        }
        return false
    }
}
