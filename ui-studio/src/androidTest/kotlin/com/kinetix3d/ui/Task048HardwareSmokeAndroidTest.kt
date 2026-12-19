package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.ai.LumaFrameBuffer
import com.kinetix3d.ai.VideoStabilizerEngine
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
import kotlin.math.atan
import kotlin.math.round

/**
 * TASK-048 WS-2: dedicated Wave-048 hardware smoke (zero Compose test rules).
 * Stabilizer end-to-end, delivery-preset clamping, 3D lens/light preset math,
 * SDK level and the 380 MB PSS ceiling.
 */
@RunWith(AndroidJUnit4::class)
class Task048HardwareSmokeAndroidTest {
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
                val j = JSONObject().put("status", if (hasFailure || verifiedChecks.size < 5) "FAIL" else "PASS")
                j.put("sdk_int", Build.VERSION.SDK_INT).put("pss_mb", round(pss / 1024.0 * 10.0) / 10.0)
                j.put("verified_checks", JSONArray(verifiedChecks.toList()))
                val dir = ctx.filesDir.resolve("wave_048_out").apply { mkdirs() }
                dir.resolve("wave_metrics.json").writeText(j.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun stabilizer_runs_on_synthetic_ten_frames() {
        val width = 160
        val height = 90
        val frames =
            (0 until 10).map { i ->
                val jitterX = (i % 3) - 1
                val jitterY = ((i * 2) % 4) - 2
                val shear = i * 0.4f
                val bytes =
                    ByteArray(width * height) { idx ->
                        val x = idx % width
                        val y = idx / width
                        val srcX = (x - jitterX).coerceIn(0, width - 1)
                        val srcY = (y - jitterY).coerceIn(0, height - 1)
                        val shiftedX = (srcX + (srcY * shear).toInt()).coerceIn(0, width - 1)
                        val base = (shiftedX * 7 + srcY * 13) % 50
                        ((base + 90) and 0xFF).toByte()
                    }
                LumaFrameBuffer(width, height, bytes)
            }
        val result = VideoStabilizerEngine().stabilize(frames)
        assertEquals(10, result.samples.size)
        assertTrue("autoCropScale ${result.autoCropScale}", result.autoCropScale in 1.0f..1.5f)
        result.samples.forEach { sample ->
            listOf(
                sample.dx,
                sample.dy,
                sample.dThetaRad,
                sample.dScale,
                sample.skewX,
                sample.skewY,
                sample.correctionDx,
                sample.correctionDy,
                sample.correctionThetaRad,
                sample.correctionScale,
                sample.confidence,
            ).forEach { assertTrue("non-finite sample field $it", it.isFinite()) }
        }
        val curves = result.cornerPinCurves
        listOf(
            curves.tlX,
            curves.tlY,
            curves.trX,
            curves.trY,
            curves.brX,
            curves.brY,
            curves.blX,
            curves.blY,
        ).forEach { curve ->
            val times = curve.keyframes.map { it.timeUs }
            assertEquals("duplicate/dirty timestamps $times", times.size, times.distinct().size)
            assertTrue(
                "timestamps not strictly increasing $times",
                times == times.sorted() && times.zipWithNext().all { (a, b) -> b > a },
            )
            curve.keyframes.forEach { assertTrue("non-finite corner ${it.value}", it.value.isFinite()) }
        }
        verifiedChecks += "stabilizer_runs_on_synthetic_ten_frames"
    }

    @Test
    fun delivery_preset_tier3_clamping() {
        val clamped =
            resolveExportDeliveryPreset(
                ExportDeliveryPreset.MASTER_4K,
                CanvasAspectPreset.RATIO_16_9,
                isTier3 = true,
                lowRamMode = true,
            )
        assertEquals(0, clamped.resolutionIndex)
        assertTrue(clamped.fpsIndex <= 1)
        assertTrue(clamped.bitRateMbps <= 6f)
        val full =
            resolveExportDeliveryPreset(
                ExportDeliveryPreset.MASTER_4K,
                CanvasAspectPreset.RATIO_16_9,
                isTier3 = true,
                lowRamMode = false,
            )
        assertEquals(2, full.resolutionIndex)
        assertEquals(30, full.fps)
        assertEquals(35f, full.bitRateMbps)
        verifiedChecks += "delivery_preset_tier3_clamping"
    }

    @Test
    fun lens_and_light_preset_math_is_bounded() {
        val fovs =
            mapOf(
                24.0 to 53.1f,
                35.0 to 37.8f,
                50.0 to 27.0f,
                85.0 to 16.1f,
            )
        fovs.forEach { (focalMm, expected) ->
            val computed = (2.0 * atan(24.0 / (2.0 * focalMm)) * 180.0 / PI).toFloat()
            assertEquals("${focalMm}mm", expected.toDouble(), computed.toDouble(), 0.15)
            assertTrue(computed in 10f..120f)
        }
        val state = Stage3DInspectorState()
        listOf(state.keyLight, state.fillLight, state.rimLight, state.iblIntensity).forEach {
            assertTrue("light preset value $it not finite/in range", it.isFinite() && it in 0f..4f)
        }
        verifiedChecks += "lens_and_light_preset_math_is_bounded"
    }

    @Test
    fun sdk_level_is_37() {
        assertEquals(37, Build.VERSION.SDK_INT)
        verifiedChecks += "sdk_level_is_37"
    }

    @Test
    fun hw_smoke_pss_within_budget() {
        val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        assertTrue("PSS ${info.totalPss} KB outside (0, 380 MB)", info.totalPss in 1 until 389120)
        verifiedChecks += "hw_smoke_pss_within_budget"
    }

    private companion object {
        private var pss = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
