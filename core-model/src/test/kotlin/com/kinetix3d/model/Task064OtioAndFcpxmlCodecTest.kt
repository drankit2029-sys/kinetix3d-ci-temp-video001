// TASK-064 WS-1: JUnit 5 tests for OtioAndFcpxmlCodec (OTIO + FCPXML 1.10/1.11 interchange).

package com.kinetix3d.model

import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import org.junit.jupiter.api.Test
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Task064OtioAndFcpxmlCodecTest {
    private fun track(
        id: String,
        type: TrackType = TrackType.VIDEO,
    ): TrackNode = TrackNode(id, type, name = id)

    private fun clip(
        id: String,
        inUs: Long,
        outUs: Long,
        track: String = "v1",
        assetId: String? = null,
        payload: ClipPayload = VideoClipPayload,
        blend: BlendMode = BlendMode.NORMAL,
        reversed: Boolean = false,
        remap: TimeRemapSpec = TimeRemapSpec.ConstantRate(1f),
    ): ClipNode =
        ClipNode(
            clipId = id,
            trackId = track,
            timelineInUs = inUs,
            timelineOutUs = outUs,
            assetId = assetId,
            payload = payload,
            timeRemap = remap,
            reversed = reversed,
            blendMode = blend,
        )

    private fun composition(
        clips: List<ClipNode> = emptyList(),
        tracks: List<TrackNode> = listOf(track("v1")),
        transitions: List<CutTransition> = emptyList(),
        name: String = "Edit",
        fps: Double = 24.0,
        bitDepth: Int = 8,
    ): CompositionGraph =
        CompositionGraph(
            compositionId = "comp",
            name = name,
            settings = CompSettings(1920, 1080, fps, bitDepth = bitDepth),
            clips = clips.associateBy { it.clipId }.toPersistentMap(),
            tracks = tracks.toPersistentList(),
            transitions = transitions.toPersistentList(),
        )

    private fun project(
        comp: CompositionGraph,
        media: List<MediaAssetDescriptor> = emptyList(),
        markers: List<TimelineMarker> = emptyList(),
    ): ProjectState =
        ProjectState(
            projectId = "proj",
            settings = comp.settings,
            compositions = mapOf(comp.compositionId to comp).toPersistentMap(),
            activeCompId = comp.compositionId,
            mediaPool = media.associateBy { it.assetId }.toPersistentMap(),
            markers = markers.toPersistentList(),
        )

    private fun roundTripOtio(state: ProjectState): InterchangeImportResult =
        OtioAndFcpxmlCodec.importOtio(OtioAndFcpxmlCodec.exportOtio(state).payload)

    private fun roundTripFcpxml(
        state: ProjectState,
        format: InterchangeFormat = InterchangeFormat.FCPXML_1_11,
    ): InterchangeImportResult =
        OtioAndFcpxmlCodec.importFcpxml(
            OtioAndFcpxmlCodec.exportFcpxml(state, InterchangeExportOptions(format)).payload,
        )

    // ---- OTIO export / import / round-trip --------------------------------

    @Test
    fun otio_export_emits_valid_timeline_stack_track_clip_schema() {
        val state = project(composition(clips = listOf(clip("c1", 0L, 1_000_000L))))
        val result = OtioAndFcpxmlCodec.exportOtio(state)
        assertEquals(InterchangeFormat.OTIO, result.format)
        for (schema in listOf(
            "Timeline.1",
            "Stack.1",
            "Track.1",
            "Clip.2",
            "RationalTime.1",
            "TimeRange.1",
            "ExternalReference.1",
        )) {
            assertTrue(result.payload.contains("\"OTIO_SCHEMA\":\"$schema\""), schema)
        }
        assertEquals(1, result.trackCount)
        assertEquals(1, result.clipCount)
    }

    @Test
    fun otio_round_trip_preserves_tracks_clips_and_ids() {
        val state =
            project(
                composition(
                    clips = listOf(clip("c1", 0L, 1_000_000L), clip("c2", 1_000_000L, 2_000_000L)),
                    tracks = listOf(track("v1"), track("v2")),
                ),
            )
        val comp = assertNotNull(roundTripOtio(state).composition)
        assertEquals(listOf("v1", "v2"), comp.tracks.map { it.trackId }.sorted())
        assertEquals(setOf("c1", "c2"), comp.clips.keys)
    }

    @Test
    fun otio_round_trip_preserves_gaps_between_clips() {
        val state = project(composition(clips = listOf(clip("c1", 0L, 1_000_000L), clip("c2", 3_000_000L, 4_000_000L))))
        val comp = assertNotNull(roundTripOtio(state).composition)
        assertEquals(3_000_000L, comp.clips.getValue("c2").timelineInUs)
        assertEquals(2_000_000L, comp.clips.getValue("c2").timelineInUs - comp.clips.getValue("c1").timelineOutUs)
    }

    @Test
    fun otio_round_trip_preserves_transitions_and_alignment() {
        val state =
            project(
                composition(
                    clips = listOf(clip("c1", 0L, 1_000_000L), clip("c2", 1_000_000L, 2_000_000L)),
                    transitions = listOf(CutTransition("t1", "c1", "c2", 500_000L, 0.25f)),
                ),
            )
        val comp = assertNotNull(roundTripOtio(state).composition)
        assertEquals(1, comp.transitions.size)
        assertEquals("t1", comp.transitions[0].transitionId)
        assertEquals(0.25f, comp.transitions[0].alignment)
        assertEquals(500_000L, comp.transitions[0].durationUs)
    }

    @Test
    fun otio_round_trip_preserves_markers_and_labels() {
        val markers = listOf(TimelineMarker("m1", 500_000L, "Intro"), TimelineMarker("m2", 2_000_000L, "Cut"))
        assertEquals(markers, roundTripOtio(project(composition(), markers = markers)).markers)
    }

    @Test
    fun otio_round_trip_preserves_media_assets_and_metadata() {
        val asset =
            MediaAssetDescriptor(
                "a1",
                "file:///media/beach.mp4",
                "video/mp4",
                42L,
                AssetKind.VIDEO,
                durationUs = 5_000_000L,
                width = 1920,
                height = 1080,
                name = "beach.mp4",
            )
        val state =
            project(
                composition(clips = listOf(clip("c1", 0L, 1_000_000L, assetId = "a1")), bitDepth = 10),
                media = listOf(asset),
            )
        val imported = roundTripOtio(state)
        val comp = assertNotNull(imported.composition)
        assertEquals(10, comp.settings.bitDepth)
        assertEquals(1920, comp.settings.width)
        val restored = assertNotNull(imported.mediaPool.firstOrNull { it.assetId == "a1" })
        assertEquals("file:///media/beach.mp4", restored.uri)
        assertEquals("beach.mp4", restored.name)
        assertEquals(AssetKind.VIDEO, restored.kind)
        assertEquals(5_000_000L, restored.durationUs)
        assertEquals(1920, restored.width)
    }

    @Test
    fun otio_preserves_blend_mode_reversed_and_constant_time_remap() {
        val source =
            clip(
                "c1",
                0L,
                2_000_000L,
                blend = BlendMode.MULTIPLY,
                reversed = true,
                remap = TimeRemapSpec.ConstantRate(2f),
            )
        val comp = assertNotNull(roundTripOtio(project(composition(clips = listOf(source)))).composition)
        val restored = comp.clips.getValue("c1")
        assertEquals(BlendMode.MULTIPLY, restored.blendMode)
        assertTrue(restored.reversed)
        assertEquals(TimeRemapSpec.ConstantRate(2f), restored.timeRemap)
    }

    @Test
    fun otio_export_is_deterministic_byte_for_byte() {
        val state =
            project(
                composition(
                    clips = listOf(clip("c1", 0L, 1_000_000L), clip("c2", 1_000_000L, 2_000_000L)),
                    tracks = listOf(track("v1"), track("a1", TrackType.AUDIO)),
                ),
            )
        assertEquals(OtioAndFcpxmlCodec.exportOtio(state).payload, OtioAndFcpxmlCodec.exportOtio(state).payload)
    }

    // ---- FCPXML v1.10 / v1.11 / DaVinci Resolve ---------------------------

    @Test
    fun fcpxml_1_10_export_and_round_trip_preserves_sequence() {
        val state = project(composition(clips = listOf(clip("c1", 0L, 1_000_000L)), name = "Sequence A", fps = 25.0))
        val exported = OtioAndFcpxmlCodec.exportFcpxml(state, InterchangeExportOptions(InterchangeFormat.FCPXML_1_10))
        assertEquals(InterchangeFormat.FCPXML_1_10, exported.format)
        assertTrue(exported.payload.contains("<fcpxml version=\"1.10\">"))
        assertEquals(InterchangeFormat.FCPXML_1_10, OtioAndFcpxmlCodec.detectFormat(exported.payload))
        val comp = assertNotNull(OtioAndFcpxmlCodec.importFcpxml(exported.payload).composition)
        assertEquals("Sequence A", comp.name)
        assertEquals(25.0, comp.settings.fps)
        assertEquals(1, comp.clips.size)
    }

    @Test
    fun fcpxml_1_11_resolve_export_and_round_trip_preserves_sequence() {
        val state =
            project(composition(clips = listOf(clip("c1", 0L, 1_000_000L)), name = "Resolve Edit", fps = 23.976))
        val exported = OtioAndFcpxmlCodec.exportFcpxml(state)
        assertEquals(InterchangeFormat.FCPXML_1_11, exported.format)
        assertTrue(exported.payload.contains("<fcpxml version=\"1.11\">"))
        assertTrue(exported.payload.contains("frameDuration=\"1001/24000s\""))
        val comp = assertNotNull(OtioAndFcpxmlCodec.importFcpxml(exported.payload).composition)
        assertEquals("Resolve Edit", comp.name)
        assertEquals(23.976, comp.settings.fps)
    }

    @Test
    fun fcpxml_multi_track_v1_a1_uses_spine_and_lanes() {
        val state =
            project(
                composition(
                    clips = listOf(clip("v", 0L, 1_000_000L, track = "v1"), clip("a", 0L, 1_000_000L, track = "a1")),
                    tracks = listOf(track("v1"), track("a1", TrackType.AUDIO)),
                ),
            )
        val payload = OtioAndFcpxmlCodec.exportFcpxml(state).payload
        assertTrue(payload.contains("<spine>"))
        assertTrue(payload.contains("lane=\"0\""))
        assertTrue(payload.contains("lane=\"-1\""))
        val comp = assertNotNull(OtioAndFcpxmlCodec.importFcpxml(payload).composition)
        assertEquals(setOf("v1", "a1"), comp.tracks.map { it.trackId }.toSet())
        assertEquals(TrackType.AUDIO, comp.tracks.first { it.trackId == "a1" }.type)
    }

    @Test
    fun fcpxml_preserves_gaps_and_transitions() {
        val state =
            project(
                composition(
                    clips = listOf(clip("c1", 0L, 1_000_000L), clip("c2", 2_000_000L, 3_000_000L)),
                    transitions = listOf(CutTransition("t1", "c1", "c2", 250_000L, 0.5f)),
                ),
            )
        val comp = assertNotNull(roundTripFcpxml(state).composition)
        assertEquals(2_000_000L, comp.clips.getValue("c2").timelineInUs)
        assertEquals(1, comp.transitions.size)
        assertEquals("t1", comp.transitions[0].transitionId)
    }

    @Test
    fun fcpxml_preserves_markers_with_rational_start() {
        val marker = TimelineMarker("m1", 1_234_567L, "Beat")
        val imported = roundTripFcpxml(project(composition(), markers = listOf(marker)))
        assertEquals(listOf(marker), imported.markers)
        assertEquals("1234567/1000000s", OtioAndFcpxmlCodec.formatFractionSeconds(1_234_567L, 1_000_000L))
    }

    @Test
    fun fcpxml_formats_rational_seconds_and_reduced_fractions() {
        assertEquals("1s", OtioAndFcpxmlCodec.formatFractionSeconds(1_000_000L, 1_000_000L))
        assertEquals("1/2s", OtioAndFcpxmlCodec.formatFractionSeconds(500_000L, 1_000_000L))
        assertEquals("3/4s", OtioAndFcpxmlCodec.formatFractionSeconds(750_000L, 1_000_000L))
        assertEquals("2s", OtioAndFcpxmlCodec.formatFractionSeconds(2_000_000L, 1_000_000L))
        assertTrue(
            OtioAndFcpxmlCodec
                .exportFcpxml(
                    project(composition(fps = 23.976)),
                ).payload
                .contains("frameDuration=\"1001/24000s\""),
        )
        assertTrue(
            OtioAndFcpxmlCodec
                .exportFcpxml(
                    project(composition(fps = 25.0)),
                ).payload
                .contains("frameDuration=\"1/25s\""),
        )
        assertEquals(500_000L, OtioAndFcpxmlCodec.rationalToMicros(Pair(1L, 2L)))
    }

    @Test
    fun fcpxml_escapes_xml_special_characters_in_names_and_labels() {
        val state = project(composition(name = "A & B <C> \"D\"", clips = listOf(clip("c<1>", 0L, 1_000_000L))))
        val payload = OtioAndFcpxmlCodec.exportFcpxml(state).payload
        assertTrue(payload.contains("A &amp; B &lt;C&gt; &quot;D&quot;"))
        assertTrue(payload.contains("c&lt;1&gt;"))
    }

    @Test
    fun fcpxml_export_is_deterministic_byte_for_byte() {
        val state = project(composition(clips = listOf(clip("c2", 1_000_000L, 2_000_000L), clip("c1", 0L, 1_000_000L))))
        assertEquals(OtioAndFcpxmlCodec.exportFcpxml(state).payload, OtioAndFcpxmlCodec.exportFcpxml(state).payload)
    }

    // ---- Rational time & frame-rate accuracy ------------------------------

    @Test
    fun rational_time_round_trip_23976_and_2997_ntsc_rates() {
        assertEquals(10_010_000L, OtioAndFcpxmlCodec.otioTimeToMicros("240", "23.976"))
        assertEquals(10_010_000L, OtioAndFcpxmlCodec.otioTimeToMicros("300", "29.97"))
        assertEquals(10_010_000L, OtioAndFcpxmlCodec.otioTimeToMicros("600", "59.94"))
        val frames = assertNotNull(OtioAndFcpxmlCodec.microsToOtioFrames(10_010_000L, 23.976))
        assertEquals(10_010_000L, OtioAndFcpxmlCodec.otioTimeToMicros(frames, "23.976"))
    }

    @Test
    fun rational_time_round_trip_24_25_30_60_integer_rates() {
        for (fps in listOf(24.0, 25.0, 30.0, 60.0)) {
            val frames = fps.toInt().toString()
            assertEquals(1_000_000L, OtioAndFcpxmlCodec.otioTimeToMicros(frames, frames), "fps $fps")
            assertEquals(frames, OtioAndFcpxmlCodec.microsToOtioFrames(1_000_000L, fps), "fps $fps")
        }
    }

    @Test
    fun rational_time_overflow_guard_rejects_extreme_values() {
        assertNull(OtioAndFcpxmlCodec.rationalToMicros(Pair(0L, 0L)))
        assertNull(OtioAndFcpxmlCodec.rationalToMicros(Pair(-1L, 1L)))
        assertNull(OtioAndFcpxmlCodec.rationalToMicros(Pair(1L, -1L)))
        assertNull(OtioAndFcpxmlCodec.rationalToMicros(Pair(Long.MIN_VALUE, 1L)))
        assertNull(OtioAndFcpxmlCodec.rationalToMicros(Pair(1L, Long.MIN_VALUE)))
        assertNull(OtioAndFcpxmlCodec.rationalToMicros(Pair(Long.MAX_VALUE, 1L)))
        assertNull(OtioAndFcpxmlCodec.otioTimeToMicros("1e999999999", "24"))
        assertNull(OtioAndFcpxmlCodec.otioTimeToMicros("-1", "24"))
        assertNull(OtioAndFcpxmlCodec.otioTimeToMicros("1", "0"))
        assertEquals(1L, OtioAndFcpxmlCodec.rationalToMicros(Pair(1L, 2_000_000L)))
        assertEquals(2L, OtioAndFcpxmlCodec.rationalToMicros(Pair(3L, 2_000_000L)))
        assertEquals(333_333L, OtioAndFcpxmlCodec.rationalToMicros(Pair(1L, 3L)))
    }

    @Test
    fun locale_us_formatting_independent_of_default_locale() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val state = project(composition(fps = 23.976, clips = listOf(clip("c1", 0L, 1_000_000L))))
            val payload = OtioAndFcpxmlCodec.exportOtio(state).payload
            assertTrue(payload.contains("23.976"))
            assertFalse(payload.contains("23,976"))
            assertEquals("1/2s", OtioAndFcpxmlCodec.formatFractionSeconds(500_000L, 1_000_000L))
            assertEquals(60_000L, OtioAndFcpxmlCodec.otioTimeToMicros("1.5", "25"))
        } finally {
            Locale.setDefault(previous)
        }
    }

    // ---- Fallback payloads & diagnostics ---------------------------------

    @Test
    fun precomp_clip_emits_placeholder_and_fallback_diagnostic() {
        val state =
            project(composition(clips = listOf(clip("c1", 0L, 1_000_000L, payload = PreCompClipPayload("nested")))))
        val exported = OtioAndFcpxmlCodec.exportOtio(state)
        val diagnostic =
            assertNotNull(
                exported.diagnostics.firstOrNull {
                    it.code ==
                        InterchangeDiagnosticCode.PRECOMP_FLATTENED_FALLBACK
                },
            )
        assertFalse(diagnostic.code.isFatal)
        assertTrue(exported.payload.contains("Clip.2"))
        val comp = assertNotNull(roundTripOtio(state).composition)
        assertEquals(1_000_000L, comp.clips.getValue("c1").timelineOutUs)
    }

    @Test
    fun text_clip_emits_placeholder_and_fallback_diagnostic() {
        val state =
            project(
                composition(clips = listOf(clip("c1", 0L, 1_000_000L, payload = TextClipPayload(TextSource("Hello"))))),
            )
        val exported = OtioAndFcpxmlCodec.exportOtio(state)
        val diagnostic =
            assertNotNull(
                exported.diagnostics.firstOrNull {
                    it.code ==
                        InterchangeDiagnosticCode.TEXT_CLIP_FALLBACK
                },
            )
        assertFalse(diagnostic.code.isFatal)
        val comp = assertNotNull(roundTripOtio(state).composition)
        assertEquals(1_000_000L, comp.clips.getValue("c1").timelineOutUs)
    }

    @Test
    fun dangling_asset_or_transition_ref_emits_non_fatal_diagnostic() {
        val state =
            project(
                composition(
                    clips =
                        listOf(
                            clip("c1", 0L, 1_000_000L, assetId = "missing-asset"),
                            clip("c2", 1_000_000L, 2_000_000L),
                        ),
                    transitions = listOf(CutTransition("t1", "c1", "missing-clip", 100_000L, 0.5f)),
                ),
            )
        val imported = roundTripOtio(state)
        val comp = assertNotNull(imported.composition)
        assertEquals(0, comp.transitions.size)
        val assetWarning =
            assertNotNull(
                imported.diagnostics.firstOrNull {
                    it.code ==
                        InterchangeDiagnosticCode.DANGLING_ASSET_REF
                },
            )
        assertFalse(assetWarning.code.isFatal)
        val transitionWarning =
            assertNotNull(
                imported.diagnostics.firstOrNull {
                    it.code ==
                        InterchangeDiagnosticCode.DANGLING_TRANSITION_REF
                },
            )
        assertFalse(transitionWarning.code.isFatal)
    }

    // ---- Security, DoS bounds & error recovery ---------------------------

    @Test
    fun xml_rejects_doctype_declaration_as_fatal() {
        val imported = OtioAndFcpxmlCodec.importFcpxml("<!DOCTYPE fcpxml><fcpxml version=\"1.11\"></fcpxml>")
        assertNull(imported.composition)
        val diagnostic =
            assertNotNull(
                imported.diagnostics.firstOrNull {
                    it.code ==
                        InterchangeDiagnosticCode.UNSAFE_XML_DECLARATION
                },
            )
        assertTrue(diagnostic.code.isFatal)
        assertNull(OtioAndFcpxmlCodec.importFcpxml("<!doctype fcpxml><fcpxml version=\"1.11\"></fcpxml>").composition)
    }

    @Test
    fun xml_rejects_entity_expansion_billion_laughs_as_fatal() {
        val payload = "<!ENTITY lol \"lol\"><fcpxml version=\"1.11\"><spine>&lol;</spine></fcpxml>"
        val imported = OtioAndFcpxmlCodec.importFcpxml(payload)
        assertNull(imported.composition)
        assertTrue(
            imported.diagnostics.any {
                it.code == InterchangeDiagnosticCode.UNSAFE_XML_DECLARATION &&
                    it.code.isFatal
            },
        )
    }

    @Test
    fun input_exceeding_4mib_rejected_immediately() {
        val ascii = OtioAndFcpxmlCodec.importOtio("a".repeat(4 * 1024 * 1024 + 1))
        assertNull(ascii.composition)
        assertTrue(ascii.diagnostics.any { it.code == InterchangeDiagnosticCode.INPUT_TOO_LARGE && it.code.isFatal })
        val multibyte = OtioAndFcpxmlCodec.importFcpxml("é".repeat(2 * 1024 * 1024 + 1))
        assertTrue(multibyte.diagnostics.any { it.code == InterchangeDiagnosticCode.INPUT_TOO_LARGE })
    }

    @Test
    fun deep_json_and_xml_nesting_exceeding_32_rejected() {
        val json = OtioAndFcpxmlCodec.importOtio("[".repeat(33) + "]".repeat(33))
        assertNull(json.composition)
        assertTrue(json.diagnostics.any { it.code == InterchangeDiagnosticCode.NESTING_LIMIT_EXCEEDED })
        val xml = "<fcpxml version=\"1.11\">" + "<a>".repeat(33) + "</a>".repeat(33) + "</fcpxml>"
        val xmlResult = OtioAndFcpxmlCodec.importFcpxml(xml)
        assertNull(xmlResult.composition)
        assertTrue(xmlResult.diagnostics.any { it.code == InterchangeDiagnosticCode.NESTING_LIMIT_EXCEEDED })
    }

    @Test
    fun rejects_nul_and_iso_control_chars() {
        for (control in listOf('\u0000', '\u0007', '\u001B', '\u007F')) {
            val json = "{\"name\":\"a${control}b\"}"
            val result = OtioAndFcpxmlCodec.importOtio(json)
            assertNull(result.composition)
            assertTrue(
                result.diagnostics.any { it.code == InterchangeDiagnosticCode.CONTROL_CHAR_REJECTED },
                "U+${control.code}",
            )
            val xml = "<fcpxml version=\"1.11\"><x>$control</x></fcpxml>"
            assertTrue(
                OtioAndFcpxmlCodec.importFcpxml(xml).diagnostics.any {
                    it.code ==
                        InterchangeDiagnosticCode.CONTROL_CHAR_REJECTED
                },
            )
        }
    }

    @Test
    fun rejects_path_traversal_and_whitespace_only_media_uris() {
        val bad =
            listOf(
                "file:///media/../../etc/passwd",
                "file://evil.example/a.mp4",
                "file://127.0.0.1/a.mp4",
                "file://user@localhost/a.mp4",
                "file://localhost:8080/a.mp4",
                "   ",
                "//evil.example/x.mp4",
                "/absolute/path.mp4",
                "C:/media/a.mp4",
                "http://example.com/a.mp4",
                "file:///media/%252e%252e/a.mp4",
                "file:///media/%2e%2e/a.mp4",
                "file:///media/a%5cb.mp4",
                "file:///media/a%00b.mp4",
            )
        val assets =
            bad.mapIndexed { i, uri -> MediaAssetDescriptor("bad$i", uri, "video/mp4", 0L, AssetKind.VIDEO) } +
                listOf(
                    MediaAssetDescriptor("good1", "file:///media/ok.mp4", "video/mp4", 0L, AssetKind.VIDEO),
                    MediaAssetDescriptor("good2", "media/ok.mp4", "video/mp4", 0L, AssetKind.VIDEO),
                    MediaAssetDescriptor("good3", "content://com.kinetix3d.media/ok", "video/mp4", 0L, AssetKind.VIDEO),
                )
        val imported = roundTripOtio(project(composition(), media = assets))
        assertNotNull(imported.composition)
        val byId = imported.mediaPool.associateBy { it.assetId }
        bad.forEachIndexed { i, _ -> assertEquals("", byId.getValue("bad$i").uri, "bad$i") }
        assertEquals("file:///media/ok.mp4", byId.getValue("good1").uri)
        assertEquals("media/ok.mp4", byId.getValue("good2").uri)
        assertEquals("content://com.kinetix3d.media/ok", byId.getValue("good3").uri)
        assertTrue(imported.diagnostics.count { it.code == InterchangeDiagnosticCode.UNSAFE_MEDIA_URI } >= bad.size)
    }

    @Test
    fun enforces_clip_marker_and_asset_count_caps() {
        val manyClips = (0..OtioAndFcpxmlCodec.MAX_CLIPS).map { i -> clip("c$i", i * 1_000L, i * 1_000L + 500L) }
        val clipResult = roundTripOtio(project(composition(clips = manyClips)))
        assertNull(clipResult.composition)
        assertTrue(clipResult.diagnostics.any { it.code == InterchangeDiagnosticCode.LIMIT_EXCEEDED })
        val manyMarkers = (0..OtioAndFcpxmlCodec.MAX_MARKERS).map { i -> TimelineMarker("m$i", i.toLong(), "m") }
        val markerResult = roundTripOtio(project(composition(), markers = manyMarkers))
        assertNull(markerResult.composition)
        assertTrue(markerResult.diagnostics.any { it.code == InterchangeDiagnosticCode.LIMIT_EXCEEDED })
        val manyAssets =
            (0..OtioAndFcpxmlCodec.MAX_ASSETS).map { i ->
                MediaAssetDescriptor("a$i", "file:///media/$i.mp4", "", 0L, AssetKind.VIDEO)
            }
        val assetResult = roundTripOtio(project(composition(), media = manyAssets))
        assertNull(assetResult.composition)
        assertTrue(assetResult.diagnostics.any { it.code == InterchangeDiagnosticCode.LIMIT_EXCEEDED })
    }

    @Test
    fun malformed_json_and_xml_return_fatal_diagnostic_without_throw() {
        val json = OtioAndFcpxmlCodec.importOtio("{\"OTIO_SCHEMA\":\"Timeline.1\",")
        assertNull(json.composition)
        assertTrue(json.diagnostics.any { it.code == InterchangeDiagnosticCode.MALFORMED_SYNTAX && it.code.isFatal })
        val xml = OtioAndFcpxmlCodec.importFcpxml("<fcpxml version=\"1.11\"><unclosed>")
        assertNull(xml.composition)
        assertTrue(xml.diagnostics.any { it.code == InterchangeDiagnosticCode.MALFORMED_SYNTAX && it.code.isFatal })
    }

    // ---- Auto format detection ------------------------------------------

    @Test
    fun detectFormat_identifies_otio_fcpxml_1_10_and_1_11() {
        val state = project(composition(clips = listOf(clip("c1", 0L, 1_000_000L))))
        assertEquals(
            InterchangeFormat.OTIO,
            OtioAndFcpxmlCodec.detectFormat(OtioAndFcpxmlCodec.exportOtio(state).payload),
        )
        assertEquals(
            InterchangeFormat.FCPXML_1_10,
            OtioAndFcpxmlCodec.detectFormat(
                OtioAndFcpxmlCodec.exportFcpxml(state, InterchangeExportOptions(InterchangeFormat.FCPXML_1_10)).payload,
            ),
        )
        assertEquals(
            InterchangeFormat.FCPXML_1_11,
            OtioAndFcpxmlCodec.detectFormat(OtioAndFcpxmlCodec.exportFcpxml(state).payload),
        )
        assertNull(OtioAndFcpxmlCodec.detectFormat("plain text"))
        assertNull(OtioAndFcpxmlCodec.detectFormat("<fcpxml version=\"1.9\"></fcpxml>"))
    }

    @Test
    fun importAuto_dispatches_to_matching_parser() {
        val state = project(composition(clips = listOf(clip("c1", 0L, 1_000_000L))))
        val otio = OtioAndFcpxmlCodec.importAuto(OtioAndFcpxmlCodec.exportOtio(state).payload)
        assertEquals(InterchangeFormat.OTIO, otio.detectedFormat)
        assertNotNull(otio.composition)
        val fcpxml =
            OtioAndFcpxmlCodec.importAuto(
                OtioAndFcpxmlCodec.exportFcpxml(state, InterchangeExportOptions(InterchangeFormat.FCPXML_1_10)).payload,
            )
        assertEquals(InterchangeFormat.FCPXML_1_10, fcpxml.detectedFormat)
        assertNotNull(fcpxml.composition)
    }

    @Test
    fun importAuto_rejects_unknown_payload_gracefully() {
        val result = OtioAndFcpxmlCodec.importAuto("not an interchange document")
        assertNull(result.composition)
        assertNull(result.detectedFormat)
        assertTrue(
            result.diagnostics.any { it.code == InterchangeDiagnosticCode.UNSUPPORTED_FORMAT && it.code.isFatal },
        )
    }
}
