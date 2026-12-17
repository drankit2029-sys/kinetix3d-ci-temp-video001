package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.evaluator.DagExpressionContext
import com.kinetix3d.evaluator.ExpressionRuntimeCache
import com.kinetix3d.evaluator.PolygonEvaluator
import com.kinetix3d.evaluator.PolygonPoint
import com.kinetix3d.media.OfflineAudioResampler
import com.kinetix3d.model.CutTransition
import com.kinetix3d.model.HandlePolicy
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.ParametricPolygons
import com.kinetix3d.render.export.ExportClipSource
import com.kinetix3d.render.export.MultiClipExportTimeline
import com.kinetix3d.render.export.TransitionFrameParams
import com.kinetix3d.render.export.TransitionKind
import com.kinetix3d.render.export.TransitionOverlap
import com.kinetix3d.render.export.TransitionPlanEvaluator
import com.kinetix3d.render.export.resolveCompositeCall
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.round

/**
 * TASK-043 consolidated hardware smoke (SM-M366B SDK 37 and AVD): the 5
 * cross-module public-API checks from §4.1 (saturating multi-clip planning,
 * NaN-safe transition compositing, resampler overflow rejection, polygon
 * flatten caps, expression cache capacity). No Compose or UI-test framework is
 * used here; the failure-aware TestWatcher writes files/wave_043_out/wave_metrics.json.
 */
@RunWith(AndroidJUnit4::class)
class Task043HardwareSmokeAndroidTest {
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
                val outDir = File(context.filesDir, OUT_DIR_NAME).apply { mkdirs() }
                val pass = !hasFailure && verifiedChecks.size >= EXPECTED_CHECKS && peakPssKb in 1 until PSS_LIMIT_KB
                val json =
                    JSONObject()
                        .put("status", if (pass) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "wave_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun clip(
        id: String,
        inUs: Long,
        outUs: Long,
    ) = ExportClipSource(
        clipId = id,
        sourcePath = "/sdcard/DCIM/original_$id.mp4",
        timelineInUs = inUs,
        timelineOutUs = outUs,
    )

    @Test
    fun multiclipExportTimelineNanAlignmentSafe() {
        // CutTransition keeps its strict finite-alignment contract, so plan() can
        // never receive NaN; the model rejects it at the boundary.
        assertThrows(IllegalArgumentException::class.java) {
            CutTransition("t1", "a", "b", durationUs = 500_000L, alignment = Float.NaN)
        }
        val clips = listOf(clip("a", 0L, 1_000_000L), clip("b", 1_000_000L, 2_000_000L))
        val plan =
            MultiClipExportTimeline.plan(
                clips,
                listOf(CutTransition("t1", "a", "b", durationUs = 500_000L, alignment = 0.5f)),
                startUs = 0L,
                rangeUs = 2_000_000L,
            )
        val overlap = plan.transitions.single()
        assertEquals(0.5f, overlap.alignment, 0f)
        assertEquals(500_000L, overlap.durationUs)
        assertTrue(overlap.timelineStartUs >= 0L)
        assertTrue(overlap.timelineEndUs >= overlap.timelineStartUs)
        // Saturated window never wraps the segment output bounds negative.
        val saturated =
            MultiClipExportTimeline.plan(
                listOf(clip("z", Long.MAX_VALUE - 100L, Long.MAX_VALUE)),
                startUs = Long.MAX_VALUE - 50L,
                rangeUs = Long.MAX_VALUE,
            )
        val segment = saturated.videoSegments.single()
        assertEquals(0L, segment.outputStartUs)
        assertEquals(50L, segment.outputEndUs)
        verifiedChecks += "multiclip_export_timeline_nan_alignment_safe"
    }

    @Test
    fun transitionCompositorNanCurveSafe() {
        val nanCurve =
            KeyframeCurve.linear(
                listOf(
                    Keyframe(0L, Float.NaN),
                    Keyframe(500_000L, Float.NaN),
                ),
            )
        val overlap =
            TransitionOverlap(
                transitionId = "t1",
                outgoingClipId = "a",
                incomingClipId = "b",
                cutUs = 1_000_000L,
                outputStartUs = 0L,
                outputEndUs = 1_000_000L,
                timelineStartUs = 0L,
                timelineEndUs = 1_000_000L,
                handlePolicy = HandlePolicy.OVERLAP_HANDLES,
                alignment = Float.NaN,
                durationUs = 1_000_000L,
                progressCurve = nanCurve,
            )
        val params = TransitionPlanEvaluator.evaluate(overlap, outputUs = 500_000L)
        val unitValues =
            listOf(
                params.progress,
                params.mixAlpha,
                params.flashBoost,
                params.wipeThreshold,
                params.splitOffset,
                params.effectIntensity,
            )
        for (value in unitValues) {
            assertTrue("expected finite, got $value", value.isFinite())
            assertTrue("expected unit range, got $value", value in 0f..1f)
        }
        val nanParams =
            TransitionFrameParams(
                progress = Float.NaN,
                kind = TransitionKind.FLASH_BLOOM,
                mixAlpha = Float.NaN,
                blendShaderMode = 0,
                flashBoost = Float.NaN,
                wipeThreshold = Float.NaN,
                splitOffset = Float.NaN,
                effectIntensity = Float.NaN,
            )
        val flash = resolveCompositeCall(nanParams)
        assertFalse(flash.swapBaseAndOverlay)
        assertEquals(0f, flash.opacity, 0f)
        val dissolve = resolveCompositeCall(nanParams.copy(kind = TransitionKind.CROSS_DISSOLVE))
        assertEquals(0f, dissolve.opacity, 0f)
        verifiedChecks += "transition_compositor_nan_curve_safe"
    }

    @Test
    fun offlineAudioResamplerOverflowRejected() {
        // 50 source frames * 30_000_000 / 1 = 1_500_000_000 output frames, above
        // Int.MAX_VALUE / OUTPUT_CHANNELS: reject before allocating.
        assertThrows(IllegalArgumentException::class.java) {
            OfflineAudioResampler.resample(
                FloatArray(100),
                sourceSampleRate = 1,
                sourceChannels = 2,
                outputSampleRate = 30_000_000,
            )
        }
        val normal = OfflineAudioResampler.resample(FloatArray(441) { 0.5f }, 44_100, 1, 48_000)
        assertEquals(480 * OfflineAudioResampler.OUTPUT_CHANNELS, normal.size)
        assertTrue(normal.all { it.isFinite() })
        verifiedChecks += "offline_audio_resampler_overflow_rejected"
    }

    @Test
    fun polygonEvaluatorNegativeMaxPointsSafe() {
        val shape = ParametricPolygons.regularPolygon("p1", sides = 6)
        assertEquals(emptyList<PolygonPoint>(), PolygonEvaluator.flatten(shape, maxPoints = -1))
        assertEquals(emptyList<PolygonPoint>(), PolygonEvaluator.flatten(shape, maxPoints = 0))
        assertEquals(1, PolygonEvaluator.flatten(shape, maxPoints = 1).size)
        val capped = PolygonEvaluator.flatten(shape, maxPoints = 16)
        assertTrue(capped.isNotEmpty())
        assertTrue("expected <= 16 points, got ${capped.size}", capped.size <= 16)
        verifiedChecks += "polygon_evaluator_negative_max_points_safe"
    }

    @Test
    fun expressionRuntimeCacheMaxEntriesSafe() {
        val cache = ExpressionRuntimeCache(Int.MAX_VALUE)
        val context = DagExpressionContext().update(0f, 0f)
        assertEquals(2f, cache.evaluateOrFallback("1 + 1", context, -1f), 1e-6f)
        assertEquals(1, cache.size())
        verifiedChecks += "expression_runtime_cache_max_entries_safe"
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120 // 380 MB
        const val EXPECTED_CHECKS = 5
        const val OUT_DIR_NAME = "wave_043_out"
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
