package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.KinetixPluginRegistry
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.OperatorSearchIndex
import com.kinetix3d.model.TimeRemapSpec
import com.kinetix3d.platform.api.resolveAssetSize
import com.kinetix3d.render.export.VideoSegment
import com.kinetix3d.render.export.resolveExportLayerStack
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException
import kotlin.math.round

/**
 * TASK-030 hardware smoke: no Compose test rule and no UI-test framework (AVD API <= 36,
 * SM-M366B SDK 37). Runs 3 public-API checks in one @Test so the TestWatcher writes one
 * coherent task030_metrics.json payload.
 */
@RunWith(AndroidJUnit4::class)
class Task030HardwareSmokeAndroidTest {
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
                val pssKb = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
                peakPssKb = maxOf(peakPssKb, pssKb).coerceAtLeast(1)
                if (pssKb !in 1 until PSS_LIMIT_KB) hasFailure = true
                val outDir = File(context.filesDir, "task030_out").apply { mkdirs() }
                val json =
                    JSONObject()
                        .put(
                            "status",
                            if (!hasFailure && verifiedChecks.size >= 3 &&
                                peakPssKb in 1 until PSS_LIMIT_KB
                            ) {
                                "PASS"
                            } else {
                                "FAIL"
                            },
                        ).put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task030_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun testTask030HardwareSmokeChecks() {
        val pssKb = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
        assertTrue("pss out of range: $pssKb", pssKb in 1 until PSS_LIMIT_KB)
        peakPssKb = maxOf(peakPssKb, pssKb)

        val v1Out = seg("v1out", 1)
        val v1In = seg("v1in", 1)
        val v2 = seg("v2", 2)
        val v3 = seg("v3", 3)
        val plan =
            resolveExportLayerStack(
                transitionPair = v1Out to v1In,
                ordered = listOf(v1Out, v1In, v2, v3),
            )
        assertEquals(v1Out, plan.baseSegment)
        assertEquals(v1In, plan.transitionIncomingSegment)
        assertEquals(listOf(v2, v3), plan.overlaySegments)
        verifiedChecks += "multilayer_export_plan"

        val size =
            resolveAssetSize(
                openAfdLength = { throw FileNotFoundException("stream-only") },
                queryOpenableSize = { 4_096L },
            )
        assertEquals(4_096L, size)
        val unknown = resolveAssetSize(openAfdLength = { null }, queryOpenableSize = { -1L })
        assertEquals(-1L, unknown)
        verifiedChecks += "saf_stream_only_size_fallback"

        val hits = OperatorSearchIndex(KinetixPluginRegistry.default).search("blur")
        assertTrue("operator search returned no hits", hits.isNotEmpty())
        assertTrue(hits.any { it.schema.displayName.contains("Blur", ignoreCase = true) })
        verifiedChecks += "operator_search_index"
    }

    private fun seg(
        clipId: String,
        trackOrder: Int,
    ): VideoSegment =
        VideoSegment(
            clipId = clipId,
            sourcePath = "/tmp/$clipId.mp4",
            timelineStartUs = 0L,
            timelineEndUs = 1_000_000L,
            outputStartUs = 0L,
            outputEndUs = 1_000_000L,
            sourceStartUs = 0L,
            sourceEndUs = 1_000_000L,
            sourceWidth = 1280,
            sourceHeight = 720,
            reversed = false,
            trackId = "t$trackOrder",
            trackOrder = trackOrder,
            clipTimelineInUs = 0L,
            clipTimelineOutUs = 1_000_000L,
            clipSourceInUs = 0L,
            clipSourceOutUs = 1_000_000L,
            timeRemap = TimeRemapSpec.ConstantRate(1f),
            nodeGraph = NodeGraph(),
        )

    private companion object {
        const val PSS_LIMIT_KB = 389120
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
