package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.LabelDiagnosticCode
import com.kinetix3d.model.LrcAndAudacityLabelCodec
import com.kinetix3d.model.TimelineMarker
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.round

@RunWith(AndroidJUnit4::class)
class Task058HardwareSmokeAndroidTest {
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
                pss = maxOf(pss, Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss).coerceAtLeast(1)
                if (pss !in 1 until 389120) hasFailure = true
                val j = JSONObject().put("status", if (hasFailure || verifiedChecks.size < 4) "FAIL" else "PASS")
                j.put("sdk_int", Build.VERSION.SDK_INT).put("pss_mb", round(pss / 1024.0 * 10.0) / 10.0)
                j.put("verified_checks", JSONArray(verifiedChecks.toList()))
                val dir = ctx.filesDir.resolve("wave_058_out").apply { mkdirs() }
                dir.resolve("wave_metrics.json").writeText(j.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun lrc_enhanced_parse_and_roundtrip() {
        val input =
            "[ar:Artist]\n[ti:Title]\n[offset:+500]\n[00:12.50][01:05.00]chorus\n" +
                "[00:20.00]<00:20.50>Hello <00:21.00>world\n"
        val parsed = LrcAndAudacityLabelCodec.parseLrc(input)
        assertTrue(parsed.diagnostics.toString(), parsed.isValid)
        assertEquals(3, parsed.document.entries.size)
        assertTrue(parsed.document.entries.any { it.words.isNotEmpty() })
        val exported = LrcAndAudacityLabelCodec.exportLrc(parsed.document, includeMilliseconds = true)
        val reparsed = LrcAndAudacityLabelCodec.parseLrc(exported)
        assertTrue(reparsed.diagnostics.toString(), reparsed.isValid)
        assertEquals(
            parsed.document.entries.map { it.startUs to it.text },
            reparsed.document.entries.map { it.startUs to it.text },
        )
        verifiedChecks += "lrc_enhanced_parse_and_roundtrip"
    }

    @Test
    fun audacity_label_region_and_freq_roundtrip() {
        val tsv = "1.000000\t3.500000\tChorus\n2.000000\t2.000000\tBeat\n\\\t100.000000\t4000.000000\n"
        val parsed = LrcAndAudacityLabelCodec.parseAudacityLabels(tsv)
        assertTrue(parsed.diagnostics.toString(), parsed.isValid)
        assertEquals(2, parsed.labels.size)
        assertTrue(parsed.labels[0].isRegion)
        assertEquals(1_000_000L, parsed.labels[0].startUs)
        assertEquals(3_500_000L, parsed.labels[0].endUs)
        assertEquals(100.0, parsed.labels[1].lowFreqHz)
        assertEquals(4000.0, parsed.labels[1].highFreqHz)
        val exported = LrcAndAudacityLabelCodec.exportAudacityLabels(parsed.labels)
        val reparsed = LrcAndAudacityLabelCodec.parseAudacityLabels(exported)
        assertTrue(reparsed.diagnostics.toString(), reparsed.isValid)
        assertEquals(
            parsed.labels.map { Triple(it.startUs, it.endUs, it.text) },
            reparsed.labels.map { Triple(it.startUs, it.endUs, it.text) },
        )
        verifiedChecks += "audacity_label_region_and_freq_roundtrip"
    }

    @Test
    fun timeline_marker_bridge_and_limits() {
        val markers =
            listOf(
                TimelineMarker(markerId = "m1", ptsUs = 1_000_000L, label = "One"),
                TimelineMarker(markerId = "m2", ptsUs = 2_500_000L, label = "Two"),
            )
        val document = LrcAndAudacityLabelCodec.timelineMarkersToLrc(markers)
        val lrcMarkers = LrcAndAudacityLabelCodec.lrcToTimelineMarkers(document)
        assertEquals(markers.map { it.ptsUs }, lrcMarkers.map { it.ptsUs })
        assertEquals(markers.map { it.label }, lrcMarkers.map { it.label })
        assertTrue(lrcMarkers.all { it.markerId.isNotBlank() })
        val labels = LrcAndAudacityLabelCodec.timelineMarkersToAudacity(markers)
        val audMarkers = LrcAndAudacityLabelCodec.audacityToTimelineMarkers(labels)
        assertEquals(markers.map { it.ptsUs }, audMarkers.map { it.ptsUs })
        assertEquals(markers.map { it.label }, audMarkers.map { it.label })
        val oversized = "x".repeat(LrcAndAudacityLabelCodec.MAX_INPUT_BYTES + 1)
        val tooLarge = LrcAndAudacityLabelCodec.parseLrc(oversized)
        assertFalse(tooLarge.isValid)
        assertEquals(LabelDiagnosticCode.INPUT_TOO_LARGE, tooLarge.diagnostics.first().code)
        verifiedChecks += "timeline_marker_bridge_and_limits"
    }

    @Test
    fun hw_smoke_pss_within_budget() {
        val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        assertTrue(info.totalPss in 1 until 389120)
        assertTrue(Build.VERSION.SDK_INT >= 26)
        verifiedChecks += "hw_smoke_pss_within_budget"
    }

    private companion object {
        private var pss = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
