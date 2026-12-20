package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.EdlAndMarkerCodec
import com.kinetix3d.model.EdlDiagnosticCode
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TimelineMarker
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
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
class Task054HardwareSmokeAndroidTest {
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
                val dir = ctx.filesDir.resolve("wave_054_out").apply { mkdirs() }
                dir.resolve("wave_metrics.json").writeText(j.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun project(fps: Double): ProjectState {
        val settings = CompSettings(1920, 1080, fps)
        val comp =
            CompositionGraph(
                compositionId = "main",
                name = "Smoke",
                settings = settings,
                clips =
                    persistentMapOf(
                        "c1" to ClipNode("c1", "V1", 0L, 2_000_000L),
                        "c2" to ClipNode("c2", "A1", 2_000_000L, 3_000_000L),
                    ),
                tracks = persistentListOf(TrackNode("V1", TrackType.VIDEO), TrackNode("A1", TrackType.AUDIO)),
            )
        return ProjectState("smoke", settings, persistentMapOf("main" to comp), "main")
    }

    private fun assertEdlRoundTrip(
        fps: Double,
        dropFrame: Boolean,
    ) {
        val exported = EdlAndMarkerCodec.exportEdl(project(fps))
        val result = EdlAndMarkerCodec.parseEdl(exported, fps)
        assertTrue(result.isValid)
        val doc = result.document!!
        assertEquals(dropFrame, doc.fcmDropFrame)
        val eventLines = exported.lines().filter { EVENT_LINE.containsMatchIn(it) }
        assertEquals(eventLines.size, doc.events.size)
        doc.events.zip(eventLines).forEach { (event, line) ->
            val tokens = line.trim().split(WHITESPACE)
            assertEquals(
                tokens[4],
                EdlAndMarkerCodec.formatTimecode(EdlAndMarkerCodec.timecodeToPtsUs(event.sourceIn, fps), fps),
            )
            assertEquals(
                tokens[5],
                EdlAndMarkerCodec.formatTimecode(EdlAndMarkerCodec.timecodeToPtsUs(event.sourceOut, fps), fps),
            )
            assertEquals(
                tokens[6],
                EdlAndMarkerCodec.formatTimecode(EdlAndMarkerCodec.timecodeToPtsUs(event.recordIn, fps), fps),
            )
            assertEquals(
                tokens[7],
                EdlAndMarkerCodec.formatTimecode(EdlAndMarkerCodec.timecodeToPtsUs(event.recordOut, fps), fps),
            )
        }
    }

    @Test
    fun edl_ndf_and_df_roundtrip() {
        assertEdlRoundTrip(24.0, dropFrame = false)
        assertEdlRoundTrip(30000.0 / 1001.0, dropFrame = true)
        verifiedChecks += "edl_ndf_and_df_roundtrip"
    }

    @Test
    fun youtube_chapters_roundtrip() {
        val markers =
            listOf(
                TimelineMarker("m1", 0L, "Intro"),
                TimelineMarker("m2", 61_000_000L, "Two"),
                TimelineMarker("m3", 3_661_000_000L, "Hour"),
            )
        val exported = EdlAndMarkerCodec.exportYouTubeChapters(markers)
        val parsed = EdlAndMarkerCodec.parseYouTubeChapters(exported)
        assertTrue(parsed.isValid)
        assertEquals(markers.size, parsed.markers.size)
        assertTrue(parsed.markers.zipWithNext().all { (a, b) -> a.ptsUs <= b.ptsUs })
        assertEquals(
            parsed.markers.size,
            parsed.markers
                .map { it.markerId }
                .distinct()
                .size,
        )
        assertEquals(markers.map { it.label }, parsed.markers.map { it.label })
        verifiedChecks += "youtube_chapters_roundtrip"
    }

    @Test
    fun ffmpeg_metadata_escaping_and_guards() {
        val markers =
            listOf(
                TimelineMarker("m1", 0L, "a=b;c#d\\e\nf"),
                TimelineMarker("m2", 2_500_000L, "second # chapter"),
            )
        val text = EdlAndMarkerCodec.exportFfmpegMetadata(markers)
        val parsed = EdlAndMarkerCodec.parseFfmpegMetadata(text)
        assertTrue(parsed.isValid)
        assertEquals(markers.map { it.ptsUs to it.label }, parsed.markers.map { it.ptsUs to it.label })
        val oversized = "x".repeat(EdlAndMarkerCodec.MAX_INPUT_BYTES + 1)
        assertEquals(
            EdlDiagnosticCode.INPUT_TOO_LARGE,
            EdlAndMarkerCodec
                .parseEdl(oversized, 24.0)
                .diagnostics
                .first()
                .code,
        )
        assertFalse(EdlAndMarkerCodec.parseEdl("", 24.0).isValid)
        verifiedChecks += "ffmpeg_metadata_escaping_and_guards"
    }

    @Test
    fun hw_smoke_pss_within_budget() {
        val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        assertTrue(info.totalPss in 1 until 389120)
        assertTrue(Build.VERSION.SDK_INT >= 26)
        verifiedChecks += "hw_smoke_pss_within_budget"
    }

    private companion object {
        private val EVENT_LINE = Regex("""^\d{3}  """)
        private val WHITESPACE = Regex("""\s+""")
        private var pss = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
