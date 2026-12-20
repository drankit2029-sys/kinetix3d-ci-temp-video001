package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.SubtitleFormat
import com.kinetix3d.model.SubtitleTrackCodec
import com.kinetix3d.model.TextClipHelper
import com.kinetix3d.model.TextSource
import com.kinetix3d.ui.inspector.ColorWheelDefaults
import com.kinetix3d.ui.inspector.ColorWheelRgb
import com.kinetix3d.ui.inspector.colorWheelPuckFor
import com.kinetix3d.ui.inspector.colorWheelRgbFor
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.round

/**
 * TASK-052: Wave-052 hardware smoke (no Compose test rules, no UI-test framework).
 * Pure model/engine checks for the subtitle codec, the TextSource bridge and the
 * color-wheel CDL math, plus the SDK and PSS budgets.
 */
@RunWith(AndroidJUnit4::class)
class Task052HardwareSmokeAndroidTest {
    @get:Rule
    val testWatcher: TestWatcher =
        object : TestWatcher() {
            override fun failed(
                e: Throwable,
                description: Description,
            ) {
                hasFailure = true
            }

            override fun finished(description: Description) {
                peakPssKb =
                    maxOf(peakPssKb, Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss)
                        .coerceAtLeast(1)
                if (peakPssKb !in 1 until PSS_LIMIT_KB) hasFailure = true
                val json =
                    JSONObject().put(
                        "status",
                        if (hasFailure ||
                            verifiedChecks.size < EXPECTED_CHECKS
                        ) {
                            "FAIL"
                        } else {
                            "PASS"
                        },
                    )
                json.put("sdk_int", Build.VERSION.SDK_INT).put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                json.put("verified_checks", JSONArray(verifiedChecks.toList()))
                val dir = ctx.filesDir.resolve("wave_052_out").apply { mkdirs() }
                dir.resolve("wave_metrics.json").writeText(json.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun subtitle_srt_parse_and_roundtrip() {
        val raw =
            "\uFEFF1\r\n00:00:01,000 --> 00:00:04,000\r\n<i>First</i> &amp; second\r\nline two\r\n\r\n" +
                "2\r\n00:00:05,500 --> 00:00:07,250\r\nAnother cue\r\n"
        val parsed = SubtitleTrackCodec.parse(raw)
        assertEquals(SubtitleFormat.SRT, parsed.track.format)
        assertEquals(2, parsed.track.cues.size)
        assertEquals(1_000_000L, parsed.track.cues[0].startUs)
        assertEquals(4_000_000L, parsed.track.cues[0].endUs)
        assertEquals("First & second\nline two", parsed.track.cues[0].text)
        val exported = SubtitleTrackCodec.toSrt(parsed.track)
        val roundTrip = SubtitleTrackCodec.parseSrt(exported)
        assertEquals(parsed.track.cues.size, roundTrip.track.cues.size)
        parsed.track.cues.zip(roundTrip.track.cues).forEach { (a, b) ->
            assertEquals(a.startUs, b.startUs)
            assertEquals(a.endUs, b.endUs)
            assertTrue(a.startUs < a.endUs)
        }
        verifiedChecks += "subtitle_srt_parse_and_roundtrip"
    }

    @Test
    fun subtitle_webvtt_blocks_and_overlap_normalization() {
        val raw =
            "WEBVTT Smoke\n\nNOTE a note\n\nSTYLE\n::cue { color: red }\n\nREGION\nid:fred width:40%\n\n" +
                "intro\n00:00:00.000 --> 00:00:06.000 align:start position:20%\nOverlapping one\n\n" +
                "00:00:01.000 --> 00:00:02.000\nOverlapping two\n\n" +
                "00:05.000 --> 00:07.000\nShort-form timestamp\n"
        val parsed = SubtitleTrackCodec.parseWebVtt(raw)
        assertEquals("Smoke", parsed.track.headerTitle)
        assertEquals(3, parsed.track.cues.size)
        assertEquals("align:start position:20%", parsed.track.cues[0].settings)
        val normalized = SubtitleTrackCodec.normalizeAndResolveOverlaps(parsed.track, minGapUs = 10_000L)
        assertEquals(3, normalized.track.cues.size)
        normalized.track.cues.zipWithNext().forEach { (prev, curr) ->
            assertTrue(prev.startUs < prev.endUs)
            assertTrue(prev.endUs + 10_000L <= curr.startUs)
        }
        verifiedChecks += "subtitle_webvtt_blocks_and_overlap_normalization"
    }

    @Test
    fun subtitle_to_text_source_and_helper_roundtrip() {
        val template =
            TextSource(
                text = "",
                fontSizeSp = 36f,
                alignment = com.kinetix3d.model.TextAlignment.RIGHT,
                fillColor = com.kinetix3d.model.Color4f(0.2f, 0.4f, 0.6f, 1f),
                rangeMode = com.kinetix3d.model.TextRangeMode.WORD,
            )
        val track =
            SubtitleTrackCodec
                .parseSrt("1\n00:00:00,000 --> 00:00:02,000\nBridge me\n")
                .track
        val sources = SubtitleTrackCodec.toTextSources(track, template)
        assertEquals(1, sources.size)
        assertEquals("Bridge me", sources[0].second.text)
        val decoded =
            TextClipHelper.decodeTextSourceFromInputs(
                TextClipHelper.encodeTextSourceToInputs(sources[0].second),
            )
        assertEquals(sources[0].second, decoded)
        verifiedChecks += "subtitle_to_text_source_and_helper_roundtrip"
    }

    @Test
    fun color_wheel_cdl_nan_and_puck_math() {
        val default = ColorWheelDefaults.gamma.default
        colorWheelRgbFor(Float.NaN, Float.POSITIVE_INFINITY, default, range = Float.NaN).let { rgb ->
            assertTrue(rgb.r.isFinite() && rgb.g.isFinite() && rgb.b.isFinite() && rgb.a.isFinite())
            assertTrue(rgb.r in 0f..2f && rgb.g in 0f..2f && rgb.b in 0f..2f)
        }
        val edge = colorWheelRgbFor(0f, 1f, default, range = 100f)
        assertTrue(edge.r in 0f..2f && edge.g in 0f..2f && edge.b in 0f..2f)
        val (fx, fy) = colorWheelPuckFor(edge, default, range = 100f)
        assertTrue(fx in 0f..1f && fy in 0f..1f)
        val nanPuck =
            colorWheelPuckFor(
                ColorWheelRgb(Float.NaN, Float.NaN, Float.NaN, Float.NaN),
                default,
                Float.POSITIVE_INFINITY,
            )
        assertTrue(nanPuck.first.isFinite() && nanPuck.second.isFinite())
        val neutral = colorWheelPuckFor(default, default, 0.8f)
        assertEquals(0.5f, neutral.first)
        assertEquals(0.5f, neutral.second)
        verifiedChecks += "color_wheel_cdl_nan_and_puck_math"
    }

    private companion object {
        private const val PSS_LIMIT_KB = 389120
        private const val EXPECTED_CHECKS = 4
        private var peakPssKb = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
