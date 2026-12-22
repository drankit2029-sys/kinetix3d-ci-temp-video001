package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.InterchangeDiagnosticCode
import com.kinetix3d.model.InterchangeExportOptions
import com.kinetix3d.model.InterchangeFormat
import com.kinetix3d.model.InterchangeImportResult
import com.kinetix3d.model.OtioAndFcpxmlCodec
import com.kinetix3d.model.TimelineMarker
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.round

@RunWith(AndroidJUnit4::class)
class Task064HardwareSmokeAndroidTest {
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
                val dir = ctx.filesDir.resolve("wave_064_out").apply { mkdirs() }
                dir.resolve("wave_metrics.json").writeText(j.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun markedProject() =
        demoProjectState().copy(
            markers =
                persistentListOf(
                    TimelineMarker("m1", 500_000L, "Beat"),
                    TimelineMarker("m2", 1_500_000L, "Cut"),
                ),
        )

    private fun assertCleanImport(imported: InterchangeImportResult) {
        assertNotNull(imported.composition)
        assertTrue(imported.diagnostics.none { it.code.isFatal })
    }

    @Test
    fun otio_round_trip_on_device() {
        val project = markedProject()
        val exported = OtioAndFcpxmlCodec.exportOtio(project)
        assertTrue(exported.payload.isNotEmpty())
        assertEquals(exported.payload.toByteArray(Charsets.UTF_8).size, exported.byteSize)
        assertTrue(exported.trackCount > 0 && exported.clipCount > 0)
        val imported = OtioAndFcpxmlCodec.importOtio(exported.payload)
        assertCleanImport(imported)
        val source = project.compositions.getValue(project.activeCompId)
        val roundTripped = imported.composition!!
        assertEquals(source.name, roundTripped.name)
        assertEquals(source.tracks.size, roundTripped.tracks.size)
        assertTrue(imported.markers.size >= 2)
        verifiedChecks += "otio_round_trip_on_device"
    }

    @Test
    fun fcpxml_1_11_round_trip_on_device() {
        val project = markedProject()
        val exported = OtioAndFcpxmlCodec.exportFcpxml(project, InterchangeExportOptions(InterchangeFormat.FCPXML_1_11))
        assertTrue(exported.payload.contains("<fcpxml version=\"1.11\""))
        val imported = OtioAndFcpxmlCodec.importFcpxml(exported.payload)
        assertCleanImport(imported)
        assertEquals(InterchangeFormat.FCPXML_1_11, imported.detectedFormat)
        assertEquals(
            project.compositions
                .getValue(project.activeCompId)
                .tracks.size,
            imported.composition!!.tracks.size,
        )
        verifiedChecks += "fcpxml_1_11_round_trip_on_device"
    }

    @Test
    fun xxe_rejection_on_device() {
        val xxe =
            "<?xml version=\"1.0\"?><!DOCTYPE fcpxml [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>" +
                "<fcpxml version=\"1.11\"><resources>&xxe;</resources></fcpxml>"
        val result = OtioAndFcpxmlCodec.importFcpxml(xxe)
        assertNull(result.composition)
        assertTrue(
            result.diagnostics.any { it.code == InterchangeDiagnosticCode.UNSAFE_XML_DECLARATION && it.code.isFatal },
        )
        val billionLaughs = "<!ENTITY lol \"lol\">"
        assertTrue(
            OtioAndFcpxmlCodec.importFcpxml("<fcpxml version=\"1.10\">$billionLaughs</fcpxml>").composition == null,
        )
        verifiedChecks += "xxe_rejection_on_device"
    }

    @Test
    fun stress_200_clips_latency_and_pss() {
        val project = demoProjectState()
        val comp = project.compositions.getValue(project.activeCompId)
        val template = comp.clips.values.first()
        val pairs =
            (0 until 200).map { i ->
                val id = "stress_$i"
                id to
                    template.copy(
                        clipId = id,
                        timelineInUs = i * 1_000_000L,
                        timelineOutUs = i * 1_000_000L + 500_000L,
                        sourceInUs = 0L,
                        sourceOutUs = 500_000L,
                    )
            }
        val stress =
            project.copy(
                compositions =
                    persistentMapOf(project.activeCompId to comp.copy(clips = persistentMapOf(*pairs.toTypedArray()))),
            )
        val started = System.nanoTime()
        val exported = OtioAndFcpxmlCodec.exportFcpxml(stress, InterchangeExportOptions(InterchangeFormat.FCPXML_1_10))
        val imported = OtioAndFcpxmlCodec.importFcpxml(exported.payload)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        assertNotNull(imported.composition)
        assertTrue("elapsed $elapsedMs ms", elapsedMs < 30_000L)
        val pss = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
        assertTrue("PSS $pss KB outside budget", pss in 1 until 389120)
        assertTrue(Build.VERSION.SDK_INT >= 26)
        verifiedChecks += "stress_200_clips_latency_and_pss"
    }

    private companion object {
        var pss = 1
        var hasFailure = false
        val verifiedChecks = mutableListOf<String>()
    }
}
