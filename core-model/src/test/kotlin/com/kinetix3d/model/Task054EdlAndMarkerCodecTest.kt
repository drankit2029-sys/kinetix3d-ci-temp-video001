/*
 * Kinetix3D Studio — core-model
 * TASK-054 WS-1: pure-JVM tests for EdlAndMarkerCodec (JUnit5 + kotlin.test).
 */

package com.kinetix3d.model

import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import org.junit.jupiter.api.Test
import java.util.Locale
import kotlin.math.round
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class Task054EdlAndMarkerCodecTest {
    private fun project(
        fps: Double = 24.0,
        clips: List<ClipNode> = emptyList(),
        tracks: List<TrackNode> = listOf(TrackNode("V1", TrackType.VIDEO), TrackNode("A1", TrackType.AUDIO)),
        media: List<MediaAssetDescriptor> = emptyList(),
    ): ProjectState {
        val settings = CompSettings(1920, 1080, fps)
        val comp =
            CompositionGraph(
                compositionId = "main",
                name = "Demo Edit",
                settings = settings,
                clips = clips.associateBy { it.clipId }.toPersistentMap(),
                tracks = tracks.toPersistentList(),
            )
        return ProjectState(
            projectId = "demo",
            settings = settings,
            compositions = mapOf("main" to comp).toPersistentMap(),
            activeCompId = "main",
            mediaPool = media.associateBy { it.assetId }.toPersistentMap(),
        )
    }

    private fun clip(
        id: String,
        track: String = "V1",
        inUs: Long,
        outUs: Long,
        assetId: String? = null,
    ): ClipNode = ClipNode(clipId = id, trackId = track, timelineInUs = inUs, timelineOutUs = outUs, assetId = assetId)

    private fun asset(
        id: String,
        name: String,
        uri: String = "content://media/$id",
    ): MediaAssetDescriptor = MediaAssetDescriptor(id, uri, "video/mp4", 1_000L, AssetKind.VIDEO, name = name)

    private fun marker(
        id: String,
        ptsUs: Long,
        label: String = "",
    ): TimelineMarker = TimelineMarker(id, ptsUs, label)

    @Test
    fun `formatTimecode and parseTimecode round-trip NDF at integer rates`() {
        listOf(24.0, 25.0, 30.0, 60.0).forEach { fps ->
            val tc = SmpteTimecode(1, 2, 3, round(fps).toInt() / 2)
            val pts = EdlAndMarkerCodec.timecodeToPtsUs(tc, fps)
            assertEquals(
                tc,
                EdlAndMarkerCodec.parseTimecode(EdlAndMarkerCodec.formatTimecode(pts, fps), fps),
                "fps $fps",
            )
        }
    }

    @Test
    fun `drop frame 29_97 round-trips across minute boundaries`() {
        val fps = 30000.0 / 1001.0
        listOf(
            SmpteTimecode(0, 0, 59, 29, dropFrame = true),
            SmpteTimecode(0, 1, 0, 2, dropFrame = true),
            SmpteTimecode(0, 9, 59, 29, dropFrame = true),
            SmpteTimecode(0, 10, 0, 0, dropFrame = true),
        ).forEach { tc ->
            val pts = EdlAndMarkerCodec.timecodeToPtsUs(tc, fps)
            assertEquals(tc, EdlAndMarkerCodec.parseTimecode(EdlAndMarkerCodec.formatTimecode(pts, fps), fps))
        }
        val before = EdlAndMarkerCodec.timecodeToPtsUs(SmpteTimecode(0, 0, 59, 29, true), fps)
        val after = EdlAndMarkerCodec.timecodeToPtsUs(SmpteTimecode(0, 1, 0, 2, true), fps)
        assertTrue(after - before in 33_000L..34_000L, "one frame step was ${after - before}")
    }

    @Test
    fun `drop frame 59_94 round-trips across minute boundaries`() {
        val fps = 60000.0 / 1001.0
        listOf(
            SmpteTimecode(0, 0, 59, 59, dropFrame = true),
            SmpteTimecode(0, 1, 0, 4, dropFrame = true),
            SmpteTimecode(0, 9, 59, 59, dropFrame = true),
            SmpteTimecode(0, 10, 0, 0, dropFrame = true),
        ).forEach { tc ->
            val pts = EdlAndMarkerCodec.timecodeToPtsUs(tc, fps)
            assertEquals(tc, EdlAndMarkerCodec.parseTimecode(EdlAndMarkerCodec.formatTimecode(pts, fps), fps))
        }
    }

    @Test
    fun `parseTimecode rejects dropped frame numbers`() {
        val fps = 30000.0 / 1001.0
        assertEquals(null, EdlAndMarkerCodec.parseTimecode("00:01:00;00", fps))
        assertEquals(null, EdlAndMarkerCodec.parseTimecode("00:01:00;01", fps))
        assertNotNull(EdlAndMarkerCodec.parseTimecode("00:01:00;02", fps))
        assertNotNull(EdlAndMarkerCodec.parseTimecode("00:10:00;00", fps))
    }

    @Test
    fun `parseTimecode rejects invalid fields and malformed strings`() {
        val fps = 30.0
        listOf("00:60:00:00", "00:00:60:00", "00:00:00:30", "abc", "1:2:3:4", "00:00:00").forEach { bad ->
            assertEquals(null, EdlAndMarkerCodec.parseTimecode(bad, fps), bad)
        }
    }

    @Test
    fun `formatTimecode clamps negatives and rejects invalid fps`() {
        assertEquals("00:00:00:00", EdlAndMarkerCodec.formatTimecode(-5L, 24.0))
        listOf(Double.NaN, 0.0, -24.0).forEach { bad ->
            assertTrue(
                runCatching { EdlAndMarkerCodec.formatTimecode(0L, bad) }.exceptionOrNull() is IllegalArgumentException,
                "fps $bad",
            )
        }
    }

    @Test
    fun exportEdl_emits_sorted_events_with_metadata() {
        val p =
            project(
                clips =
                    listOf(
                        clip("late", track = "A1", inUs = 2_000_000L, outUs = 4_000_000L, assetId = "a1"),
                        clip("first", inUs = 0L, outUs = 2_000_000L, assetId = "a2"),
                        clip("middle", inUs = 1_000_000L, outUs = 3_000_000L),
                    ),
                media = listOf(asset("a1", "Music"), asset("a2", "Interview")),
            )
        val out = EdlAndMarkerCodec.exportEdl(p)
        val lines = out.lines()
        assertEquals("TITLE: Demo Edit", lines[0])
        assertEquals("FCM: NON-DROP FRAME", lines[1])
        assertTrue(lines[2].startsWith("001  INTERVIE V"), lines[2])
        assertTrue(lines[3].startsWith("* FROM CLIP NAME: Interview"), lines[3])
        assertTrue(out.contains("* SOURCE FILE: content://media/a2"))
        val eventLines = out.lines().filter { Regex("""^\d{3}  """).containsMatchIn(it) }
        assertEquals(3, eventLines.size)
        assertTrue(eventLines[0].contains(" V "), eventLines[0])
        assertTrue(eventLines[1].contains(" V "), eventLines[1])
        assertTrue(eventLines[2].contains(" A "), eventLines[2])
    }

    @Test
    fun `exportEdl at 29_97 emits drop frame timecodes`() {
        val p = project(fps = 30000.0 / 1001.0, clips = listOf(clip("c1", inUs = 0L, outUs = 1_000_000L)))
        val out = EdlAndMarkerCodec.exportEdl(p)
        assertTrue(out.contains("FCM: DROP FRAME"), out)
        assertTrue(out.contains(";"), out)
    }

    @Test
    fun `exportEdl sanitizes reel names and falls back to AX`() {
        val p =
            project(
                clips =
                    listOf(
                        clip("with", inUs = 0L, outUs = 1_000_000L, assetId = "a1"),
                        clip("without", inUs = 2_000_000L, outUs = 3_000_000L),
                    ),
                media = listOf(asset("a1", "my very long clip name!!")),
            )
        val out = EdlAndMarkerCodec.exportEdl(p)
        assertTrue(out.contains("MY_VERY"), out)
        assertTrue(out.contains("AX"), out)
    }

    @Test
    fun `exportEdl skips folder tracks and handles an empty composition`() {
        val p =
            project(
                tracks =
                    listOf(
                        TrackNode("V1", TrackType.VIDEO),
                        TrackNode("F1", TrackType.FOLDER),
                    ),
                clips =
                    listOf(
                        clip("v", inUs = 0L, outUs = 1_000_000L),
                        clip("f", track = "F1", inUs = 0L, outUs = 1_000_000L),
                    ),
            )
        val out = EdlAndMarkerCodec.exportEdl(p)
        assertEquals(1, Regex("""^00\d  """, RegexOption.MULTILINE).findAll(out).count())
        val empty = EdlAndMarkerCodec.exportEdl(project())
        assertEquals("TITLE: Demo Edit", empty.lines()[0])
        assertTrue(empty.lines().none { it.startsWith("001") })
    }

    @Test
    fun `parseEdl round-trips exported NDF EDL`() {
        val fps = 24.0
        val p =
            project(
                fps = fps,
                clips =
                    listOf(
                        clip("first", inUs = 0L, outUs = 2_000_000L),
                        clip("second", track = "A1", inUs = 2_000_000L, outUs = 4_000_000L),
                    ),
            )
        val exported = EdlAndMarkerCodec.exportEdl(p)
        val result = EdlAndMarkerCodec.parseEdl(exported, fps)
        assertTrue(result.isValid, "diagnostics ${result.diagnostics}")
        val doc = assertNotNull(result.document)
        assertEquals("Demo Edit", doc.title)
        assertFalse(doc.fcmDropFrame)
        assertEquals(2, doc.events.size)
        assertEquals(listOf("AX", "AX"), doc.events.map { it.reelName })
        assertEquals(listOf("V", "A"), doc.events.map { it.trackCode })
        assertEquals(listOf("first", "second"), doc.events.map { it.clipName })
        val firstLine =
            exported
                .lines()
                .first { it.startsWith("001") }
                .trim()
                .split(Regex("""\s+"""))
        doc.events.forEach { event ->
            assertEquals(
                "00:00:00:00",
                EdlAndMarkerCodec.formatTimecode(EdlAndMarkerCodec.timecodeToPtsUs(event.sourceIn, fps), fps),
            )
        }
        assertEquals(
            "00:00:02:00",
            EdlAndMarkerCodec.formatTimecode(EdlAndMarkerCodec.timecodeToPtsUs(doc.events[0].sourceOut, fps), fps),
        )
        assertEquals(
            firstLine[4],
            EdlAndMarkerCodec.formatTimecode(EdlAndMarkerCodec.timecodeToPtsUs(doc.events[0].sourceIn, fps), fps),
        )
    }

    @Test
    fun `parseEdl round-trips exported DF EDL`() {
        val fps = 30000.0 / 1001.0
        val p = project(fps = fps, clips = listOf(clip("c1", inUs = 0L, outUs = 3_000_000L)))
        val result = EdlAndMarkerCodec.parseEdl(EdlAndMarkerCodec.exportEdl(p), fps)
        assertTrue(result.isValid, "diagnostics ${result.diagnostics}")
        val doc = assertNotNull(result.document)
        assertTrue(doc.fcmDropFrame)
        assertEquals(1, doc.events.size)
        assertTrue(doc.events[0].recordOut.dropFrame)
    }

    @Test
    fun `parseEdl rejects empty input`() {
        val result = EdlAndMarkerCodec.parseEdl("   \n\t\n", 24.0)
        assertEquals(EdlDiagnosticCode.EMPTY_INPUT, result.diagnostics.first().code)
        assertFalse(result.isValid)
    }

    @Test
    fun `parseEdl rejects oversized input before parsing`() {
        val manyLines = (0..EdlAndMarkerCodec.MAX_INPUT_LINES).joinToString("\n") { "x" }
        assertTrue(
            EdlAndMarkerCodec.parseEdl(manyLines, 24.0).diagnostics.any {
                it.code ==
                    EdlDiagnosticCode.INPUT_TOO_LARGE
            },
        )
        val manyBytes = "x".repeat(EdlAndMarkerCodec.MAX_INPUT_BYTES + 1)
        assertEquals(
            EdlDiagnosticCode.INPUT_TOO_LARGE,
            EdlAndMarkerCodec
                .parseEdl(manyBytes, 24.0)
                .diagnostics
                .first()
                .code,
        )
    }

    @Test
    fun `parseEdl rejects inverted source and record ranges`() {
        val raw =
            "TITLE: X\nFCM: NON-DROP FRAME\n001  AX       V     C        " +
                "00:00:05:00 00:00:01:00 00:00:00:00 00:00:02:00\n"
        val result = EdlAndMarkerCodec.parseEdl(raw, 24.0)
        assertEquals(EdlDiagnosticCode.INVALID_RANGE, result.diagnostics.first().code)
        assertFalse(result.isValid)
    }

    @Test
    fun `parseEdl warns on unknown comment lines and stays valid`() {
        val p = project(clips = listOf(clip("c1", inUs = 0L, outUs = 1_000_000L)))
        val raw = EdlAndMarkerCodec.exportEdl(p) + "* RANDOM COMMENT\n"
        val result = EdlAndMarkerCodec.parseEdl(raw, 24.0)
        assertTrue(result.isValid, "diagnostics ${result.diagnostics}")
        assertTrue(result.diagnostics.any { it.code == EdlDiagnosticCode.UNKNOWN_LINE && !it.isFatal() })
    }

    @Test
    fun `validate catches invalid fps inverted ranges and negative event numbers`() {
        val tc = SmpteTimecode(0, 0, 1, 0)
        val bad =
            EdlDocument(
                "T",
                false,
                listOf(EdlEvent(-1, "AX", "V", "C", tc, SmpteTimecode(0, 0, 0, 0), tc, tc)),
            )
        val codes = EdlAndMarkerCodec.validate(bad, 24.0).map { it.code }
        assertTrue(EdlDiagnosticCode.INVALID_RANGE in codes)
        assertTrue(EdlDiagnosticCode.MALFORMED_EVENT in codes)
        assertTrue(
            EdlAndMarkerCodec.validate(EdlDocument("T", false, emptyList()), Double.NaN).any {
                it.code ==
                    EdlDiagnosticCode.INVALID_FPS
            },
        )
    }

    @Test
    fun `exportYouTubeChapters switches from MM SS to HH MM SS at one hour`() {
        val short = EdlAndMarkerCodec.exportYouTubeChapters(listOf(marker("a", 65_000_000L, "Intro")))
        assertEquals("01:05 Intro", short)
        val withHour =
            EdlAndMarkerCodec.exportYouTubeChapters(
                listOf(marker("a", 65_000_000L, "Intro"), marker("b", 3_600_000_000L, "Hour")),
            )
        assertTrue(withHour.startsWith("00:01:05 Intro"), withHour)
        assertTrue(withHour.contains("01:00:00 Hour"), withHour)
        val forced =
            EdlAndMarkerCodec.exportYouTubeChapters(
                listOf(marker("a", 65_000_000L, "Intro")),
                includeHours = true,
            )
        assertEquals("00:01:05 Intro", forced)
    }

    @Test
    fun `exportYouTubeChapters sorts a copy and normalizes label newlines`() {
        val markers = mutableListOf(marker("b", 2_000_000L, "Two"), marker("a", 0L, "One\nline"))
        val snapshot = markers.toList()
        val out = EdlAndMarkerCodec.exportYouTubeChapters(markers)
        assertEquals(snapshot, markers)
        assertEquals("00:00 One line\n00:02 Two", out)
    }

    @Test
    fun `parseYouTubeChapters round-trips with unique ids`() {
        val exported =
            EdlAndMarkerCodec.exportYouTubeChapters(
                listOf(marker("a", 0L, "One"), marker("b", 61_000_000L, "Two")),
            )
        val result = EdlAndMarkerCodec.parseYouTubeChapters(exported)
        assertTrue(result.isValid, "diagnostics ${result.diagnostics}")
        assertEquals(2, result.markers.size)
        assertEquals(listOf("yt-ch-1", "yt-ch-2"), result.markers.map { it.markerId })
        assertEquals(listOf("One", "Two"), result.markers.map { it.label })
        assertTrue(result.markers.zipWithNext().all { (a, b) -> a.ptsUs <= b.ptsUs })
    }

    @Test
    fun `parseYouTubeChapters rejects decreasing timestamps`() {
        val result = EdlAndMarkerCodec.parseYouTubeChapters("00:10 Intro\n00:05 Back")
        assertTrue(result.diagnostics.any { it.code == EdlDiagnosticCode.NON_MONOTONIC_CHAPTERS })
        assertFalse(result.isValid)
    }

    @Test
    fun `parseYouTubeChapters rejects invalid timestamps`() {
        val result = EdlAndMarkerCodec.parseYouTubeChapters("01:65 Intro\n00:01 Ok")
        assertTrue(result.diagnostics.any { it.code == EdlDiagnosticCode.INVALID_TIMECODE })
        assertEquals(1, result.markers.size)
    }

    @Test
    fun `ffmpeg metadata round-trips escaped titles`() {
        val markers =
            listOf(
                marker("a", 0L, "a=b;c#d\\e\nf"),
                marker("b", 2_500_000L, "second # chapter"),
            )
        val text = EdlAndMarkerCodec.exportFfmpegMetadata(markers, totalDurationUs = 9_000_000L, title = "My = Project")
        assertTrue(text.startsWith(";FFMETADATA1"), text)
        val parsed = EdlAndMarkerCodec.parseFfmpegMetadata(text)
        assertTrue(parsed.isValid, "diagnostics ${parsed.diagnostics}")
        assertEquals(markers.map { it.ptsUs to it.label }, parsed.markers.map { it.ptsUs to it.label })
        assertEquals(listOf("ff-ch-1", "ff-ch-2"), parsed.markers.map { it.markerId })
    }

    @Test
    fun `parseFfmpegMetadata supports arbitrary timebase and rejects inverted ends`() {
        val ok =
            ";FFMETADATA1\n[CHAPTER]\nTIMEBASE=1/1000000\nSTART=1500000\nEND=2500000\ntitle=Fine\n"
        val parsed = EdlAndMarkerCodec.parseFfmpegMetadata(ok)
        assertTrue(parsed.isValid, "diagnostics ${parsed.diagnostics}")
        assertEquals(1_500_000L, parsed.markers.single().ptsUs)
        assertEquals("Fine", parsed.markers.single().label)
        val inverted = ";FFMETADATA1\n[CHAPTER]\nTIMEBASE=1/1000\nSTART=5000\nEND=1000\ntitle=Bad\n"
        val bad = EdlAndMarkerCodec.parseFfmpegMetadata(inverted)
        assertTrue(bad.diagnostics.any { it.code == EdlDiagnosticCode.INVALID_RANGE })
        assertFalse(bad.isValid)
    }

    @Test
    fun `exportFfmpegMetadata respects total duration for the final chapter`() {
        val markers = listOf(marker("a", 1_000_000L), marker("b", 3_000_000L))
        val bounded = EdlAndMarkerCodec.exportFfmpegMetadata(markers, totalDurationUs = 5_000_000L)
        assertTrue(bounded.contains("START=1000\nEND=3000"), bounded)
        assertTrue(bounded.contains("START=3000\nEND=5000"), bounded)
        val unbounded = EdlAndMarkerCodec.exportFfmpegMetadata(markers)
        assertTrue(unbounded.contains("START=3000\nEND=4000"), unbounded)
    }

    @Test
    fun `exports are locale independent`() {
        val original = Locale.getDefault()
        val p = project(clips = listOf(clip("c1", inUs = 0L, outUs = 1_500_000L)))
        val markers = listOf(marker("a", 61_500_000L, "One"))
        try {
            Locale.setDefault(Locale.US)
            val us =
                Triple(
                    EdlAndMarkerCodec.exportEdl(p),
                    EdlAndMarkerCodec.exportYouTubeChapters(markers),
                    EdlAndMarkerCodec.exportFfmpegMetadata(markers),
                )
            Locale.setDefault(Locale.FRANCE)
            val fr =
                Triple(
                    EdlAndMarkerCodec.exportEdl(p),
                    EdlAndMarkerCodec.exportYouTubeChapters(markers),
                    EdlAndMarkerCodec.exportFfmpegMetadata(markers),
                )
            assertEquals(us, fr)
        } finally {
            Locale.setDefault(original)
        }
    }
}
