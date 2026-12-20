/*
 * Kinetix3D Studio — core-model
 * TASK-052 WS-1: pure-JVM tests for SubtitleTrackCodec (JUnit5 + kotlin.test).
 */

package com.kinetix3d.model

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class Task052SubtitleTrackCodecTest {
    private fun cue(
        index: Int,
        startUs: Long,
        endUs: Long,
        text: String = "Text",
    ) = SubtitleCue(index = index, startUs = startUs, endUs = endUs, text = text)

    private fun srt(vararg blocks: String): String = blocks.joinToString("\n\n") + "\n"

    @Test
    fun `detectFormat identifies WEBVTT with and without BOM and title versus SRT`() {
        assertEquals(SubtitleFormat.WEBVTT, SubtitleTrackCodec.detectFormat("WEBVTT"))
        assertEquals(
            SubtitleFormat.WEBVTT,
            SubtitleTrackCodec.detectFormat("\uFEFFWEBVTT Some title\n\n00:01.000 --> 00:02.000\nHi"),
        )
        assertEquals(SubtitleFormat.WEBVTT, SubtitleTrackCodec.detectFormat("\n\nWEBVTT\tTabbed title\n"))
        assertEquals(SubtitleFormat.SRT, SubtitleTrackCodec.detectFormat("1\n00:00:01,000 --> 00:00:02,000\nHi"))
        assertEquals(SubtitleFormat.SRT, SubtitleTrackCodec.detectFormat(""))
        assertEquals(SubtitleFormat.SRT, SubtitleTrackCodec.detectFormat("WEBVTT2 not a header"))
    }

    @Test
    fun `parseSrt parses standard multi-cue SRT with multi-line text`() {
        val raw =
            srt(
                "1\n00:00:01,000 --> 00:00:04,000\nFirst line\nSecond line",
                "2\n00:00:05,500 --> 00:00:07,250\nAnother cue",
            )
        val result = SubtitleTrackCodec.parseSrt(raw)
        assertEquals(SubtitleFormat.SRT, result.track.format)
        assertEquals(2, result.track.cues.size)
        assertEquals(1_000_000L, result.track.cues[0].startUs)
        assertEquals(4_000_000L, result.track.cues[0].endUs)
        assertEquals("First line\nSecond line", result.track.cues[0].text)
        assertEquals(3_000_000L, result.track.cues[0].durationUs)
        assertEquals(5_500_000L, result.track.cues[1].startUs)
        assertEquals(7_250_000L, result.track.cues[1].endUs)
        assertTrue(result.diagnostics.isEmpty(), "diagnostics ${result.diagnostics}")
    }

    @Test
    fun `parseSrt handles BOM and mixed line endings`() {
        val raw =
            "\uFEFF1\r\n00:00:01,000 --> 00:00:02,000\rLine one\r\nLine two\n\n" +
                "2\r\n00:00:03,000 --> 00:00:04,000\nLast\n"
        val result = SubtitleTrackCodec.parseSrt(raw)
        assertEquals(2, result.track.cues.size)
        assertEquals("Line one\nLine two", result.track.cues[0].text)
        assertEquals(3_000_000L, result.track.cues[1].startUs)
    }

    @Test
    fun `parseSrt tolerates dot millis and a missing trailing newline`() {
        val raw = "1\n00:00:01.500 --> 00:00:02.750\nDot separator"
        val result = SubtitleTrackCodec.parseSrt(raw)
        assertEquals(1, result.track.cues.size)
        assertEquals(1_500_000L, result.track.cues[0].startUs)
        assertEquals(2_750_000L, result.track.cues[0].endUs)
    }

    @Test
    fun `parseWebVtt parses header title identifiers and settings`() {
        val raw =
            "WEBVTT Demo title\n\nintro\n00:00:01.000 --> 00:00:03.500 align:start position:20%\nHello world\n"
        val result = SubtitleTrackCodec.parseWebVtt(raw)
        assertEquals("Demo title", result.track.headerTitle)
        assertEquals(1, result.track.cues.size)
        val parsed = result.track.cues[0]
        assertEquals("intro", parsed.identifier)
        assertEquals("align:start position:20%", parsed.settings)
        assertEquals(1_000_000L, parsed.startUs)
        assertEquals(3_500_000L, parsed.endUs)
        assertEquals("Hello world", parsed.text)
    }

    @Test
    fun `parseWebVtt parses MM SS mmm short timestamps`() {
        val raw = "WEBVTT\n\n00:01.250 --> 00:03.000\nShort form\n"
        val result = SubtitleTrackCodec.parseWebVtt(raw)
        assertEquals(1, result.track.cues.size)
        assertEquals(1_250_000L, result.track.cues[0].startUs)
        assertEquals(3_000_000L, result.track.cues[0].endUs)
    }

    @Test
    fun `parseWebVtt skips NOTE STYLE and REGION blocks`() {
        val raw =
            "WEBVTT\n\nNOTE a note\ncontinued note\n\nSTYLE\n::cue { color: red }\n\nREGION\nid:fred width:40%\n\n00:00:01.000 --> 00:00:02.000\nOnly cue\n"
        val result = SubtitleTrackCodec.parseWebVtt(raw)
        assertEquals(1, result.track.cues.size)
        assertEquals("Only cue", result.track.cues[0].text)
    }

    @Test
    fun `parseWebVtt emits MALFORMED_HEADER when the header is missing`() {
        val result = SubtitleTrackCodec.parseWebVtt("00:00:01.000 --> 00:00:02.000\nNo header\n")
        assertEquals(1, result.diagnostics.count { it.code == SubtitleDiagnosticCode.MALFORMED_HEADER })
        assertEquals(1, result.track.cues.size)
    }

    @Test
    fun `inline html and webvtt tags are stripped before entity unescaping`() {
        val raw =
            "1\n00:00:01,000 --> 00:00:02,000\n" +
                "<i>Hi</i> <b>there</b> <u>under</u> <c.yellow>color</c> <v Speaker>voice</v> <00:01.250>tail\n"
        val result = SubtitleTrackCodec.parseSrt(raw)
        assertEquals(
            "Hi there under color voice tail",
            result.track.cues
                .single()
                .text,
        )
    }

    @Test
    fun `html entities unescape in a single pass after tag stripping`() {
        val raw = "1\n00:00:01,000 --> 00:00:02,000\nA&amp;B &lt;i&gt; &amp;lt; &nbsp;X &quot;Q&quot; &#39;S&#39;\n"
        val text =
            SubtitleTrackCodec
                .parseSrt(raw)
                .track.cues
                .single()
                .text
        assertEquals("A&B <i> &lt;  X \"Q\" 'S'", text)
    }

    @Test
    fun `malformed timestamps report accurate line numbers and never throw`() {
        val raw =
            "1\n99:99:99,000 --> 00:00:02,000\nBad minutes\n\n" +
                "2\n-00:00:01,000 --> 00:00:02,000\nNegative\n\n" +
                "3\nNaN --> 00:00:02,000\nNot a timestamp\n\n" +
                "4\n00:00:aa,000 --> 00:00:02,000\nNon numeric\n"
        val result = SubtitleTrackCodec.parseSrt(raw)
        assertTrue(result.track.cues.isEmpty(), "cues ${result.track.cues}")
        val malformed = result.diagnostics.filter { it.code == SubtitleDiagnosticCode.MALFORMED_TIMESTAMP }
        assertEquals(4, malformed.size, "diagnostics ${result.diagnostics}")
        assertEquals(listOf(2, 6, 10, 14), malformed.map { it.lineNumber })
    }

    @Test
    fun `empty and whitespace only input return empty cues`() {
        listOf("", "   \n\t\n  ").forEach { raw ->
            assertTrue(
                SubtitleTrackCodec
                    .parseSrt(raw)
                    .track.cues
                    .isEmpty(),
            )
            assertTrue(
                SubtitleTrackCodec
                    .parseWebVtt(raw)
                    .track.cues
                    .isEmpty(),
            )
        }
    }

    @Test
    fun `toSrt emits canonical sequential indices and round-trips`() {
        val track =
            SubtitleTrack(
                SubtitleFormat.SRT,
                listOf(cue(7, 0L, 1_000_000L, "Hello"), cue(9, 2_000_000L, 3_500_000L, "World\r\n\r\nline2")),
            )
        val out = SubtitleTrackCodec.toSrt(track)
        assertTrue(out.startsWith("1\n00:00:00,000 --> 00:00:01,000\nHello"), out)
        assertTrue(out.contains("\n\n2\n00:00:02,000 --> 00:00:03,500\nWorld\nline2"), out)
        val roundTrip = SubtitleTrackCodec.parseSrt(out)
        assertEquals(2, roundTrip.track.cues.size)
        assertEquals(track.cues[0].startUs, roundTrip.track.cues[0].startUs)
        assertEquals(track.cues[1].endUs, roundTrip.track.cues[1].endUs)
        assertEquals("World\nline2", roundTrip.track.cues[1].text)
    }

    @Test
    fun `toWebVtt preserves header title identifier and settings and round-trips`() {
        val track =
            SubtitleTrack(
                SubtitleFormat.WEBVTT,
                listOf(
                    SubtitleCue(
                        index = 1,
                        startUs = 1_250_000L,
                        endUs = 3_000_000L,
                        text = "Hello world",
                        identifier = "intro",
                        settings = "align:start position:20%",
                    ),
                ),
                headerTitle = "Demo title",
            )
        val out = SubtitleTrackCodec.toWebVtt(track)
        assertTrue(
            out.startsWith(
                "WEBVTT Demo title\n\nintro\n00:00:01.250 --> 00:00:03.000 align:start position:20%\nHello world",
            ),
            out,
        )
        val roundTrip = SubtitleTrackCodec.parseWebVtt(out)
        assertEquals(track.headerTitle, roundTrip.track.headerTitle)
        assertEquals(track.cues, roundTrip.track.cues)
    }

    @Test
    fun `validate detects NON_POSITIVE_DURATION`() {
        val diagnostics =
            SubtitleTrackCodec.validate(
                SubtitleTrack(
                    SubtitleFormat.SRT,
                    listOf(cue(1, 1_000_000L, 1_000_000L), cue(2, 3_000_000L, 2_000_000L)),
                ),
            )
        assertEquals(2, diagnostics.count { it.code == SubtitleDiagnosticCode.NON_POSITIVE_DURATION })
    }

    @Test
    fun `validate detects OVERLAPPING_CUES including gaps and saturation`() {
        val overlapping =
            SubtitleTrack(
                SubtitleFormat.SRT,
                listOf(cue(1, 0L, 10_000_000L), cue(2, 1_000_000L, 2_000_000L), cue(3, 5_000_000L, 6_000_000L)),
            )
        assertEquals(
            2,
            SubtitleTrackCodec.validate(overlapping).count {
                it.code ==
                    SubtitleDiagnosticCode.OVERLAPPING_CUES
            },
        )

        val gapped = SubtitleTrack(SubtitleFormat.SRT, listOf(cue(1, 0L, 1_000_000L), cue(2, 1_000_500L, 2_000_000L)))
        assertTrue(SubtitleTrackCodec.validate(gapped).none { it.code == SubtitleDiagnosticCode.OVERLAPPING_CUES })
        assertEquals(
            1,
            SubtitleTrackCodec
                .validate(gapped, SubtitleValidationConfig(minGapUs = 10_000L))
                .count { it.code == SubtitleDiagnosticCode.OVERLAPPING_CUES },
        )

        val saturated =
            SubtitleTrack(
                SubtitleFormat.SRT,
                listOf(cue(1, 0L, Long.MAX_VALUE), cue(2, Long.MAX_VALUE - 5, Long.MAX_VALUE)),
            )
        assertEquals(
            1,
            SubtitleTrackCodec
                .validate(saturated, SubtitleValidationConfig(minGapUs = 10L))
                .count { it.code == SubtitleDiagnosticCode.OVERLAPPING_CUES },
        )
    }

    @Test
    fun `validate detects EXCESSIVE_CPS`() {
        val fast = SubtitleTrack(SubtitleFormat.SRT, listOf(cue(1, 0L, 1_000_000L, "x".repeat(50))))
        assertEquals(1, SubtitleTrackCodec.validate(fast).count { it.code == SubtitleDiagnosticCode.EXCESSIVE_CPS })
        val slow = SubtitleTrack(SubtitleFormat.SRT, listOf(cue(1, 0L, 5_000_000L, "x".repeat(50))))
        assertTrue(SubtitleTrackCodec.validate(slow).none { it.code == SubtitleDiagnosticCode.EXCESSIVE_CPS })
    }

    @Test
    fun `validate detects DURATION_TOO_SHORT and DURATION_TOO_LONG`() {
        val short = SubtitleTrack(SubtitleFormat.SRT, listOf(cue(1, 0L, 100_000L)))
        assertEquals(
            1,
            SubtitleTrackCodec.validate(short).count { it.code == SubtitleDiagnosticCode.DURATION_TOO_SHORT },
        )
        val long = SubtitleTrack(SubtitleFormat.SRT, listOf(cue(1, 0L, 10_000_000L)))
        assertEquals(1, SubtitleTrackCodec.validate(long).count { it.code == SubtitleDiagnosticCode.DURATION_TOO_LONG })
    }

    @Test
    fun `validate detects EMPTY_CUE_TEXT and sanitizes adversarial config`() {
        val track =
            SubtitleTrack(
                SubtitleFormat.SRT,
                listOf(cue(1, 0L, 1_000_000L, " \n "), cue(2, 2_000_000L, 3_000_000L, "x".repeat(100))),
            )
        val hostile = SubtitleValidationConfig(Float.NaN, minDurationUs = -5L, maxDurationUs = -1L, minGapUs = -10L)
        val sanitized =
            SubtitleValidationConfig(maxCharsPerSecond = 20f, minDurationUs = 0L, maxDurationUs = 0L, minGapUs = 0L)
        assertEquals(SubtitleTrackCodec.validate(track, sanitized), SubtitleTrackCodec.validate(track, hostile))
        val defaults = SubtitleTrackCodec.validate(track)
        assertEquals(1, defaults.count { it.code == SubtitleDiagnosticCode.EMPTY_CUE_TEXT })
        assertEquals(1, defaults.count { it.code == SubtitleDiagnosticCode.EXCESSIVE_CPS })
        listOf(Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f, -3f).forEach { limit ->
            assertEquals(
                SubtitleTrackCodec.validate(track, hostile.copy(maxCharsPerSecond = 20f)),
                SubtitleTrackCodec.validate(track, hostile.copy(maxCharsPerSecond = limit)),
            )
        }
    }

    @Test
    fun `normalizeAndResolveOverlaps makes cues monotonic including near Long MAX`() {
        val track =
            SubtitleTrack(
                SubtitleFormat.SRT,
                listOf(cue(1, 0L, 1_000_000L), cue(2, 500_000L, 1_500_000L), cue(3, 800_000L, 2_000_000L)),
            )
        val result = SubtitleTrackCodec.normalizeAndResolveOverlaps(track, minGapUs = 100_000L)
        result.track.cues.zipWithNext().forEach { (prev, curr) ->
            assertTrue(prev.startUs < prev.endUs)
            assertTrue(prev.endUs + 100_000L <= curr.startUs, "$prev overlaps $curr")
        }

        val nearMax =
            SubtitleTrack(
                SubtitleFormat.SRT,
                listOf(cue(1, 0L, Long.MAX_VALUE), cue(2, Long.MAX_VALUE - 50, Long.MAX_VALUE)),
            )
        val resolved = SubtitleTrackCodec.normalizeAndResolveOverlaps(nearMax, minGapUs = 10L)
        assertTrue(resolved.track.cues.size >= 1)
        resolved.track.cues.zipWithNext().forEach { (prev, curr) ->
            assertTrue(prev.endUs <= curr.startUs)
        }
        assertTrue(resolved.track.cues.none { it.endUs <= it.startUs })
    }

    @Test
    fun `normalizeAndResolveOverlaps drops invalid cues with exact counts`() {
        val track =
            SubtitleTrack(
                SubtitleFormat.SRT,
                listOf(
                    cue(1, 0L, 1_000_000L, "   "),
                    cue(2, 2_000_000L, 2_000_000L, "zero"),
                    cue(3, 10_000L, 20_000L, "short"),
                    cue(4, 50_000L, 60_000L, "overlaps the extended short cue"),
                ),
            )
        val result = SubtitleTrackCodec.normalizeAndResolveOverlaps(track, minDurationUs = 100_000L)
        assertEquals(2, result.droppedCueCount)
        assertEquals(2, result.track.cues.size)
        assertEquals(2, result.adjustedCueCount)
        assertEquals(110_000L, result.track.cues[0].endUs)
        assertEquals(110_000L, result.track.cues[1].startUs)
    }

    @Test
    fun `normalizeAndResolveOverlaps wraps long lines and caps lines per cue`() {
        val track = SubtitleTrack(SubtitleFormat.SRT, listOf(cue(1, 0L, 1_000_000L, "one two three four five six")))
        val result = SubtitleTrackCodec.normalizeAndResolveOverlaps(track, maxLineChars = 10, maxLinesPerCue = 2)
        val lines =
            result.track.cues
                .single()
                .text
                .split('\n')
        assertEquals(2, lines.size)
        assertTrue(lines[0].length <= 10, "line '${lines[0]}'")
        assertEquals("one two", lines[0])
        assertEquals("three four five six", lines[1])
        assertEquals(1, result.adjustedCueCount)
    }

    @Test
    fun `toTextSources maps every cue preserving the template styling`() {
        val template =
            TextSource(
                text = "ignored",
                alignment = TextAlignment.RIGHT,
                fontSizeSp = 64f,
                fillColor = Color4f(1f, 0.5f, 0.25f, 1f),
                rangeMode = TextRangeMode.WORD,
            )
        val track =
            SubtitleTrack(SubtitleFormat.SRT, listOf(cue(1, 0L, 1_000_000L, "A"), cue(2, 1_000_000L, 2_000_000L, "B")))
        val sources = SubtitleTrackCodec.toTextSources(track, template)
        assertEquals(2, sources.size)
        assertEquals(template.copy(text = "A"), sources[0].second)
        assertEquals(template.copy(text = "B"), sources[1].second)
        assertEquals(track.cues[1], sources[1].first)
    }

    @Test
    fun `toTextSources round-trips through TextClipHelper`() {
        val template =
            TextSource(
                text = "",
                fontAssetId = "font-1",
                alignment = TextAlignment.LEFT,
                fontSizeSp = 42.5f,
                fontFamily = "serif",
                bold = true,
                italic = true,
                letterSpacingEm = 0.05f,
                lineHeightMultiplier = 1.25f,
                fillColor = Color4f(0.1f, 0.2f, 0.3f, 1f),
                strokeColor = Color4f(0.9f, 0.8f, 0.7f, 1f),
                strokeWidthPx = 2f,
                backgroundColor = Color4f(0f, 0f, 0f, 0.5f),
                rangeMode = TextRangeMode.LINE,
                rangeStart = 0.2f,
                rangeEnd = 0.8f,
            )
        val track = SubtitleTrack(SubtitleFormat.SRT, listOf(cue(1, 0L, 1_000_000L, "Round trip")))
        val source = SubtitleTrackCodec.toTextSources(track, template).single().second
        val decoded = TextClipHelper.decodeTextSourceFromInputs(TextClipHelper.encodeTextSourceToInputs(source))
        assertEquals(source, decoded)
    }

    @Test
    fun `adversarial fuzz input completes deterministically without throwing`() {
        val junk = StringBuilder()
        for (k in 0 until 300) {
            junk
                .append(k)
                .append("\n00:00:0")
                .append(k % 10)
                .append(",000 --> \n")
            junk.append("text <i>&amp; \u0000 \u0007\n\n")
            if (k % 7 == 0) junk.append("-->\n")
        }
        val raw = junk.toString()
        assertTrue(raw.lines().size > 1_000)
        val srt = SubtitleTrackCodec.parseSrt(raw)
        val vtt = SubtitleTrackCodec.parseWebVtt(raw)
        assertEquals(srt, SubtitleTrackCodec.parseSrt(raw))
        assertEquals(vtt, SubtitleTrackCodec.parseWebVtt(raw))
        SubtitleTrackCodec.validate(srt.track)
        SubtitleTrackCodec.normalizeAndResolveOverlaps(vtt.track)
    }

    @Test
    fun `large 500 cue track normalizes and exports with the monotonic invariant`() {
        val cues = (0 until 500).map { i -> cue(i + 1, i * 500_000L, i * 500_000L + 1_000_000L, "Cue $i") }
        val track = SubtitleTrack(SubtitleFormat.SRT, cues)
        val result = SubtitleTrackCodec.normalizeAndResolveOverlaps(track)
        assertEquals(500, result.track.cues.size)
        result.track.cues.zipWithNext().forEach { (prev, curr) ->
            assertTrue(prev.startUs < prev.endUs)
            assertTrue(prev.endUs <= curr.startUs)
        }
        val exported = SubtitleTrackCodec.toSrt(result.track)
        val reparsed = SubtitleTrackCodec.parseSrt(exported)
        assertEquals(500, reparsed.track.cues.size)
        assertEquals(
            result.track.cues.map { it.startUs to it.endUs },
            reparsed.track.cues.map { it.startUs to it.endUs },
        )
    }
}
