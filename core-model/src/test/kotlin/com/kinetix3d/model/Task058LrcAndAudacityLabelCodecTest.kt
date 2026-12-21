/*
 * Kinetix3D Studio - core-model
 * TASK-058 WS-1: pure-JVM tests for LrcAndAudacityLabelCodec (JUnit5 + kotlin.test).
 */

package com.kinetix3d.model

import org.junit.jupiter.api.Test
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Task058LrcAndAudacityLabelCodecTest {
    private val codec = LrcAndAudacityLabelCodec

    private fun lrcCodes(result: LrcParseResult): List<LabelDiagnosticCode> = result.diagnostics.map { it.code }

    private fun audacityCodes(result: AudacityLabelParseResult): List<LabelDiagnosticCode> =
        result.diagnostics.map { it.code }

    @Test
    fun `empty whitespace-only and BOM-only input is fatal for both formats`() {
        listOf("", "   ", "\t\n", "\uFEFF", "\uFEFF\uFEFF").forEach { input ->
            val lrc = codec.parseLrc(input)
            assertEquals(listOf(LabelDiagnosticCode.EMPTY_INPUT), lrcCodes(lrc))
            assertFalse(lrc.isValid)
            val audacity = codec.parseAudacityLabels(input)
            assertEquals(listOf(LabelDiagnosticCode.EMPTY_INPUT), audacityCodes(audacity))
            assertFalse(audacity.isValid)
        }
    }

    @Test
    fun `oversized UTF-8 input is fatal for ASCII and multibyte text`() {
        val maxBytes = LrcAndAudacityLabelCodec.MAX_INPUT_BYTES
        val oversized =
            listOf(
                "a".repeat(maxBytes + 1),
                "é".repeat(maxBytes / 2 + 1),
                "😀".repeat(maxBytes / 4 + 1),
            )
        assertTrue(oversized[1].length < maxBytes)
        assertTrue(oversized[2].length < maxBytes)
        for (input in oversized) {
            assertEquals(listOf(LabelDiagnosticCode.INPUT_TOO_LARGE), lrcCodes(codec.parseLrc(input)))
            assertEquals(
                listOf(LabelDiagnosticCode.INPUT_TOO_LARGE),
                audacityCodes(codec.parseAudacityLabels(input)),
            )
        }
    }

    @Test
    fun `line limit is enforced for both formats`() {
        val maxLines = LrcAndAudacityLabelCodec.MAX_LINES
        val lrcAtLimit = (0 until maxLines).joinToString("\n") { "[00:00.00]" }
        assertTrue(codec.parseLrc(lrcAtLimit).isValid)
        val lrcOverLimit = (0 until maxLines + 1).joinToString("\n") { "[00:00.00]" }
        assertEquals(listOf(LabelDiagnosticCode.LINE_LIMIT_EXCEEDED), lrcCodes(codec.parseLrc(lrcOverLimit)))
        val audacityAtLimit = (0 until maxLines).joinToString("\n") { "0\t1\tx" }
        assertEquals(maxLines, codec.parseAudacityLabels(audacityAtLimit).labels.size)
        val audacityOverLimit = (0 until maxLines + 1).joinToString("\n") { "0\t1\tx" }
        assertEquals(
            listOf(LabelDiagnosticCode.LINE_LIMIT_EXCEEDED),
            audacityCodes(codec.parseAudacityLabels(audacityOverLimit)),
        )
    }

    @Test
    fun `label limit is enforced across multi-timestamp expansion`() {
        val line = "[00:00.00]".repeat(LrcAndAudacityLabelCodec.MAX_LABELS + 1) + "x"
        val result = codec.parseLrc(line)
        assertTrue(LabelDiagnosticCode.LABEL_LIMIT_EXCEEDED in lrcCodes(result))
        assertFalse(result.isValid)
        assertEquals(LrcAndAudacityLabelCodec.MAX_LABELS, result.document.entries.size)
    }

    @Test
    fun `metadata tags parse accurately`() {
        val source = "[ar:Artist]\n[ti:Title]\n[al:Album]\n[by:Author]\n[offset:+500]\n[00:01.00]hi"
        val document = codec.parseLrc(source).document
        assertEquals(LrcMetadata("Artist", "Title", "Album", "Author", 500L), document.metadata)
        val entry = document.entries.single()
        assertEquals(500_000L, entry.startUs)
        assertEquals("hi", entry.text)
    }

    @Test
    fun `offset clamping above and below bounds emits OFFSET_CLAMPED`() {
        val high = codec.parseLrc("[offset:700000]")
        assertTrue(LabelDiagnosticCode.OFFSET_CLAMPED in lrcCodes(high))
        assertEquals(LrcAndAudacityLabelCodec.MAX_OFFSET_MS, high.document.metadata.offsetMs)
        val low = codec.parseLrc("[offset:-700000]")
        assertTrue(LabelDiagnosticCode.OFFSET_CLAMPED in lrcCodes(low))
        assertEquals(LrcAndAudacityLabelCodec.MIN_OFFSET_MS, low.document.metadata.offsetMs)
    }

    @Test
    fun `offset shifting below zero clamps to zero with NEGATIVE_TIMESTAMP_CLAMPED`() {
        val result = codec.parseLrc("[offset:+2000]\n[00:01.00]x")
        assertEquals(
            0L,
            result.document.entries
                .single()
                .startUs,
        )
        assertTrue(LabelDiagnosticCode.NEGATIVE_TIMESTAMP_CLAMPED in lrcCodes(result))
        assertTrue(result.isValid)
    }

    @Test
    fun `unknown metadata tag is ignored while entries survive`() {
        val result = codec.parseLrc("[length:03:00]\n[00:01.00]kept")
        assertTrue(LabelDiagnosticCode.UNKNOWN_METADATA_TAG_IGNORED in lrcCodes(result))
        assertEquals(
            "kept",
            result.document.entries
                .single()
                .text,
        )
        assertEquals(0L, result.document.metadata.offsetMs)
        assertTrue(result.isValid)
        val badOffset = codec.parseLrc("[offset:abc]\n[offset:+250]")
        assertTrue(LabelDiagnosticCode.UNKNOWN_METADATA_TAG_IGNORED in lrcCodes(badOffset))
        assertEquals(250L, badOffset.document.metadata.offsetMs)
    }

    @Test
    fun `multi-timestamp line expands into sorted entries`() {
        val entries = codec.parseLrc("[00:12.50][01:05.00]chorus").document.entries
        assertEquals(listOf(12_500_000L, 65_000_000L), entries.map { it.startUs })
        assertTrue(entries.all { it.text == "chorus" })
    }

    @Test
    fun `centisecond millisecond and whole-second precision parse exactly`() {
        assertEquals(
            62_340_000L,
            codec
                .parseLrc("[01:02.34]x")
                .document.entries
                .single()
                .startUs,
        )
        assertEquals(
            62_345_000L,
            codec
                .parseLrc("[01:02.345]x")
                .document.entries
                .single()
                .startUs,
        )
        assertEquals(
            62_000_000L,
            codec
                .parseLrc("[01:02]x")
                .document.entries
                .single()
                .startUs,
        )
    }

    @Test
    fun `malformed timestamps are fatal including the Long boundary`() {
        for (input in listOf("[00:60.00]x", "[ab:cd.ef]x", "[01:02.1234]x")) {
            val result = codec.parseLrc(input)
            assertEquals(listOf(LabelDiagnosticCode.MALFORMED_TIMESTAMP), lrcCodes(result))
            assertFalse(result.isValid)
        }
        val boundary = codec.parseLrc("[153722867280:54.775]x")
        assertEquals(
            9_223_372_036_854_775_000L,
            boundary.document.entries
                .single()
                .startUs,
        )
        assertFalse(codec.parseLrc("[153722867280:54.776]x").isValid)
    }

    @Test
    fun `karaoke word spans parse with verbatim whitespace and joined text`() {
        val entry =
            codec
                .parseLrc("[00:00.00]<00:01.00>Hello <00:01.50>world")
                .document.entries
                .single()
        assertEquals("Hello world", entry.text)
        assertEquals(
            listOf(LrcWordSpan(1_000_000L, "Hello "), LrcWordSpan(1_500_000L, "world")),
            entry.words,
        )
        val leading =
            codec
                .parseLrc("[00:02.00]Intro <00:03.00>hi")
                .document.entries
                .single()
        assertEquals("Intro hi", leading.text)
        assertEquals(listOf(LrcWordSpan(2_000_000L, "Intro "), LrcWordSpan(3_000_000L, "hi")), leading.words)
    }

    @Test
    fun `malformed inline word span warns without failing the line`() {
        val result = codec.parseLrc("[00:00.00]<bad>Hello")
        assertTrue(LabelDiagnosticCode.INVALID_WORD_SPAN_IGNORED in lrcCodes(result))
        assertTrue(result.isValid)
        val entry = result.document.entries.single()
        assertEquals("Hello", entry.text)
        assertEquals(listOf(LrcWordSpan(0L, "Hello")), entry.words)
        val attached =
            codec
                .parseLrc("[00:00.00]<00:01.00>a<xx>b")
                .document.entries
                .single()
        assertEquals("ab", attached.text)
        assertEquals(listOf(LrcWordSpan(1_000_000L, "ab")), attached.words)
    }

    @Test
    fun `export round-trips metadata offsets word spans and milliseconds`() {
        val source = "[ar:Artist]\n[ti:Title]\n[offset:+500]\n[00:05.00]<00:05.00>He<00:05.50>llo"
        val parsed = codec.parseLrc(source).document
        val exported = codec.exportLrc(parsed, includeMilliseconds = true)
        assertTrue(exported.contains("[offset:+500]"))
        assertTrue(exported.contains("[00:05.000]"))
        assertTrue(exported.contains("<00:05.000>He"))
        assertFalse(exported.contains("\r"))
        assertEquals(parsed, codec.parseLrc(exported).document)
        val negative = codec.parseLrc("[offset:-250]\n[00:05.00]x").document
        val negativeExport = codec.exportLrc(negative, includeMilliseconds = true)
        assertTrue(negativeExport.contains("[offset:-250]"))
        assertEquals(negative, codec.parseLrc(negativeExport).document)
    }

    @Test
    fun `export without word spans strips inline karaoke tokens`() {
        val document = codec.parseLrc("[00:00.00]<00:01.00>Hello <00:01.50>world").document
        val exported = codec.exportLrc(document, includeWordSpans = false)
        assertFalse(exported.contains("<"))
        assertTrue(exported.contains("Hello world"))
    }

    @Test
    fun `CRLF CR BOM and internal blank lines are handled cleanly`() {
        val lrc = codec.parseLrc("\uFEFF[00:01.00]a\r\n\r\n[00:02.00]b\r[00:03.00]c")
        assertEquals(listOf(1_000_000L, 2_000_000L, 3_000_000L), lrc.document.entries.map { it.startUs })
        assertTrue(LabelDiagnosticCode.BLANK_LINE_SKIPPED in lrcCodes(lrc))
        assertTrue(lrc.isValid)
        val audacity = codec.parseAudacityLabels("\uFEFF0\t1\ta\r\n\r\n1\t2\tb\r2\t3\tc")
        assertEquals(3, audacity.labels.size)
        assertEquals(listOf(0L, 1_000_000L, 2_000_000L), audacity.labels.map { it.startUs })
        assertTrue(LabelDiagnosticCode.BLANK_LINE_SKIPPED in audacityCodes(audacity))
        assertTrue(audacity.isValid)
    }

    @Test
    fun `audacity point label is not a region`() {
        val label = codec.parseAudacityLabels("1.250000\t1.250000\tBeat").labels.single()
        assertEquals(1_250_000L, label.startUs)
        assertEquals(1_250_000L, label.endUs)
        assertFalse(label.isRegion)
        assertEquals("Beat", label.text)
    }

    @Test
    fun `audacity region label keeps exact microsecond bounds`() {
        val label = codec.parseAudacityLabels("1.000000\t3.500000\tChorus").labels.single()
        assertEquals(1_000_000L, label.startUs)
        assertEquals(3_500_000L, label.endUs)
        assertTrue(label.isRegion)
        assertEquals("Chorus", label.text)
    }

    @Test
    fun `frequency continuation attaches and round-trips canonically`() {
        val result = codec.parseAudacityLabels("1.0\t2.0\tTone\n\\\t100.0\t4000.0")
        val label = result.labels.single()
        assertEquals(100.0, label.lowFreqHz)
        assertEquals(4000.0, label.highFreqHz)
        assertTrue(LabelDiagnosticCode.FREQUENCY_LINE_ATTACHED in audacityCodes(result))
        val exported = codec.exportAudacityLabels(result.labels)
        assertTrue(exported.contains("\\\t100.000000\t4000.000000"))
        val legacy = codec.parseAudacityLabels("1.0\t2.0\tTone\n\t\t100.0\t4000.0")
        assertEquals(100.0, legacy.labels.single().lowFreqHz)
        assertEquals(4000.0, legacy.labels.single().highFreqHz)
    }

    @Test
    fun `frequency sentinel maps to null and inverted range is fatal`() {
        val sentinel = codec.parseAudacityLabels("1\t2\tx\n\\\t-1.0\t-1.0").labels.single()
        assertNull(sentinel.lowFreqHz)
        assertNull(sentinel.highFreqHz)
        val inverted = codec.parseAudacityLabels("1\t2\tx\n\\\t4000.0\t100.0")
        assertTrue(LabelDiagnosticCode.INVALID_FREQUENCY_RANGE in audacityCodes(inverted))
        assertFalse(inverted.isValid)
    }

    @Test
    fun `audacity non-finite timestamps are fatal`() {
        for (input in listOf("NaN\t1.0\tx", "0\tInfinity\tx", "abc\t1.0\tx")) {
            val result = codec.parseAudacityLabels(input)
            assertEquals(listOf(LabelDiagnosticCode.NON_FINITE_TIMESTAMP), audacityCodes(result))
            assertFalse(result.isValid)
        }
    }

    @Test
    fun `audacity negative or inverted time ranges are fatal`() {
        for (input in listOf("-1\t2\tx", "2\t1\tx", "0\t-5\tx")) {
            val result = codec.parseAudacityLabels(input)
            assertEquals(listOf(LabelDiagnosticCode.INVALID_TIME_RANGE), audacityCodes(result))
            assertFalse(result.isValid)
        }
    }

    @Test
    fun `audacity malformed rows and orphan continuations are fatal`() {
        assertEquals(
            listOf(LabelDiagnosticCode.MALFORMED_LABEL_LINE),
            audacityCodes(codec.parseAudacityLabels("no-tab-line")),
        )
        assertEquals(
            listOf(LabelDiagnosticCode.MALFORMED_LABEL_LINE),
            audacityCodes(codec.parseAudacityLabels("\\\t100\t200")),
        )
        assertEquals(
            listOf(LabelDiagnosticCode.MALFORMED_LABEL_LINE),
            audacityCodes(codec.parseAudacityLabels("1\t2\tx\n\\\t")),
        )
    }

    @Test
    fun `audacity export stays Locale US under France and sanitizes text`() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.FRANCE)
            val exported = codec.exportAudacityLabels(listOf(AudacityLabel(1_250_000L, 2_500_000L, "a\tb\nc")))
            assertEquals("1.250000\t2.500000\ta b c", exported)
            assertFalse(exported.contains(","))
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun `audacity export round-trips points regions and frequencies`() {
        val labels =
            listOf(
                AudacityLabel(1_000_000L, 1_000_000L, "Beat"),
                AudacityLabel(2_000_000L, 5_000_000L, "Chorus", 120.0, 8_000.0),
                AudacityLabel(7_000_000L, 8_000_000L, "Tone", 9_000.0, 100.0),
            )
        val parsed = codec.parseAudacityLabels(codec.exportAudacityLabels(labels))
        assertTrue(parsed.isValid)
        assertEquals(3, parsed.labels.size)
        assertEquals(1_000_000L, parsed.labels[0].startUs)
        assertEquals(1_000_000L, parsed.labels[0].endUs)
        assertEquals(2_000_000L, parsed.labels[1].startUs)
        assertEquals(5_000_000L, parsed.labels[1].endUs)
        assertEquals(120.0, parsed.labels[1].lowFreqHz)
        assertEquals(8_000.0, parsed.labels[1].highFreqHz)
        assertEquals(100.0, parsed.labels[2].lowFreqHz)
        assertEquals(9_000.0, parsed.labels[2].highFreqHz)
        val carried = codec.exportAudacityLabels(listOf(AudacityLabel(59_999_999L, 59_999_999L, "")), precision = 2)
        assertTrue(carried.startsWith("60.00\t60.00"))
    }

    @Test
    fun `lrc TimelineMarker bridge round-trips order ptsUs and label`() {
        val document = LrcDocument(entries = listOf(LrcEntry(2_000_000L, "b"), LrcEntry(0L, "a")))
        val markers = codec.lrcToTimelineMarkers(document)
        assertEquals(listOf("lrc_0", "lrc_1"), markers.map { it.markerId })
        assertEquals(listOf(2_000_000L, 0L), markers.map { it.ptsUs })
        assertEquals(listOf("b", "a"), markers.map { it.label })
        val roundTrip = codec.timelineMarkersToLrc(markers)
        assertEquals(listOf(0L, 2_000_000L), roundTrip.entries.map { it.startUs })
        assertEquals(listOf("a", "b"), roundTrip.entries.map { it.text })
        assertEquals("lrc_0", codec.lrcToTimelineMarkers(document, idPrefix = "  ").first().markerId)
    }

    @Test
    fun `audacity TimelineMarker bridge round-trips ptsUs label and ids`() {
        val labels = listOf(AudacityLabel(0L, 0L, "a"), AudacityLabel(2_000_000L, 2_000_000L, "b"))
        val markers = codec.audacityToTimelineMarkers(labels)
        assertEquals(listOf("aud_0", "aud_1"), markers.map { it.markerId })
        assertTrue(markers.all { it.markerId.isNotBlank() })
        assertEquals(listOf(0L, 2_000_000L), markers.map { it.ptsUs })
        val roundTrip = codec.timelineMarkersToAudacity(markers.reversed())
        assertEquals(listOf(0L, 2_000_000L), roundTrip.map { it.startUs })
        assertEquals(listOf("a", "b"), roundTrip.map { it.text })
        assertTrue(roundTrip.all { it.startUs == it.endUs })
    }
}
