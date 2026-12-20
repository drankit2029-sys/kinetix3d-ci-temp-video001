package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.media.AudioSegmentKind
import com.kinetix3d.media.SilenceDeadAirDetector
import com.kinetix3d.media.SilenceDetectorConfig
import com.kinetix3d.model.KinetixPluginRegistry
import com.kinetix3d.model.QrMatrix
import com.kinetix3d.render.demoKernelGraph
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin

/**
 * TASK-051: Wave-051 hardware smoke (no Compose test rules, no UI-test framework).
 * Pure model/engine checks for the silence detector, share-card codec materialization,
 * particle caps and NaN math, plus the SDK and PSS budgets.
 */
@RunWith(AndroidJUnit4::class)
class Task051HardwareSmokeAndroidTest {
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
                val dir = ctx.filesDir.resolve("wave_051_out").apply { mkdirs() }
                dir.resolve("wave_metrics.json").writeText(json.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun tone(
        ms: Int,
        amplitude: Float,
    ): FloatArray {
        val n = 48_000 * ms / 1000
        return FloatArray(n) { i -> (amplitude * sin(2.0 * PI * 440.0 * i / 48_000)).toFloat() }
    }

    @Test
    fun silence_detector_speech_and_dead_air_conservation() {
        val detector = SilenceDeadAirDetector()
        detector.feedPcmFloat(tone(300, 0.25f))
        detector.feedPcmFloat(FloatArray(24_000))
        detector.feedPcmFloat(tone(300, 0.25f))
        val plan = detector.finish()
        assertEquals(2, plan.keptRangesUs.size)
        assertEquals(1, plan.removedRangesUs.size)
        assertEquals(plan.totalDurationUs, plan.keptDurationUs + plan.removedDurationUs)

        val shorts = ShortArray(24_000) { i -> (12_000 * sin(2.0 * PI * 440.0 * i / 48_000)).toInt().toShort() }
        val shortDetector = SilenceDeadAirDetector()
        shortDetector.feedPcm16(shorts)
        val shortPlan = shortDetector.finish()
        assertEquals(shortPlan.totalDurationUs, shortPlan.keptDurationUs + shortPlan.removedDurationUs)
        verifiedChecks += "silence_detector_speech_and_dead_air_conservation"
    }

    @Test
    fun silence_detector_breath_and_nan_safety() {
        val evil =
            FloatArray(4_800) { i ->
                when (i % 4) {
                    0 -> Float.NaN
                    1 -> Float.POSITIVE_INFINITY
                    2 -> Float.NEGATIVE_INFINITY
                    else -> 0.1f
                }
            }
        val detector = SilenceDeadAirDetector()
        detector.feedPcmFloat(evil)
        val nanPlan = detector.finish()
        assertTrue(nanPlan.estimatedNoiseFloorDbfs.isFinite())
        assertTrue(nanPlan.speechRatio.isFinite())
        nanPlan.segments.forEach {
            assertTrue(it.meanRmsDbfs.isFinite() && it.peakDbfs.isFinite() && it.meanZcr.isFinite())
        }

        val breathAmp = 10.0.pow(-42.0 / 20.0).toFloat()
        val breath = FloatArray(12_000) { i -> if (i % 2 == 0) breathAmp else -breathAmp }
        val breathDetector = SilenceDeadAirDetector()
        breathDetector.feedPcmFloat(FloatArray(28_800))
        breathDetector.feedPcmFloat(breath)
        breathDetector.feedPcmFloat(FloatArray(28_800))
        val breathPlan = breathDetector.finish()
        assertTrue(
            "no BREATH: ${breathPlan.segments.map { it.kind }}",
            breathPlan.segments.any { it.kind == AudioSegmentKind.BREATH },
        )
        assertEquals(breathPlan.totalDurationUs, breathPlan.keptDurationUs + breathPlan.removedDurationUs)
        verifiedChecks += "silence_detector_breath_and_nan_safety"
    }

    @Test
    fun preset_share_card_codec_and_materialization() {
        val graph = demoKernelGraph(listOf("glitch"))
        val ready =
            PresetShareCardUiHelper.buildShareCard(
                title = "Smoke preset",
                creatorHandle = "@kinetix_creator",
                graph = graph,
                useAppScheme = true,
            )
        assertTrue("share card not ready: $ready", ready is PresetEncodeState.Ready)
        val shareUrl = (ready as PresetEncodeState.Ready).shareUrl
        val preview = PresetShareCardUiHelper.parseImportInput(shareUrl, KinetixPluginRegistry.default)
        assertTrue("import not previewed: $preview", preview is PresetDecodeState.Preview)
        val materialized = (preview as PresetDecodeState.Preview).payload
        assertTrue(materialized.graph.nodes.isNotEmpty())
        verifiedChecks += "preset_share_card_codec_and_materialization"
    }

    @Test
    fun particles_3d_physics_caps_and_nan_math() {
        assertEquals(2_000, particlePreviewCap(isTier3 = true))
        assertEquals(8_000, particleExportCap(isTier3 = true))
        assertEquals(20_000, particlePreviewCap(isTier3 = false))
        assertEquals(0, estimatedLiveParticles(Particles3DPhysicsState(emitterRate = Float.NaN, lifetimeSec = 2f)))
        assertEquals(
            0,
            estimatedLiveParticles(Particles3DPhysicsState(emitterRate = Float.POSITIVE_INFINITY, lifetimeSec = 2f)),
        )
        val overflow =
            estimatedLiveParticles(
                Particles3DPhysicsState(emitterRate = Float.MAX_VALUE, lifetimeSec = Float.MAX_VALUE),
            )
        assertTrue("overflow $overflow", overflow == 0)
        assertEquals(2_500, estimatedLiveParticles(Particles3DPhysicsState(emitterRate = 1_000f, lifetimeSec = 2.5f)))
        verifiedChecks += "particles_3d_physics_caps_and_nan_math"
    }

    private companion object {
        private const val PSS_LIMIT_KB = 389120
        private const val EXPECTED_CHECKS = 4
        private var peakPssKb = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
