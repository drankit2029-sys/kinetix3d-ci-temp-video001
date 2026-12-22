package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.ai.AiModelKind
import com.kinetix3d.ai.AiModelPackManifest
import com.kinetix3d.ai.DepthAnythingV2Runner
import com.kinetix3d.ai.ModelPackStatus
import com.kinetix3d.ai.ModelPackValidationError
import com.kinetix3d.ai.ModelPackValidationResult
import com.kinetix3d.ai.MonoPcmBuffer
import com.kinetix3d.ai.OfflineModelPackRegistry
import com.kinetix3d.ai.OfflineModelPackValidator
import com.kinetix3d.ai.RgbFrameBuffer
import com.kinetix3d.ai.RifeSlowMoRunner
import com.kinetix3d.ai.Sam2PromptPoint
import com.kinetix3d.ai.Sam2SegmentationRunner
import com.kinetix3d.ai.WhisperCaptionRunner
import com.kinetix3d.platform.api.PreferredNpuBackend
import kotlinx.coroutines.runBlocking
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
import kotlin.math.PI
import kotlin.math.round
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class Task063HardwareSmokeAndroidTest {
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
                val dir = ctx.filesDir.resolve("wave_063_out").apply { mkdirs() }
                dir.resolve("wave_metrics.json").writeText(j.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun frame(
        w: Int = 32,
        h: Int = 24,
    ): RgbFrameBuffer {
        val bytes = ByteArray(w * h * 3) { i -> ((i * 7 + i / 5) % 256).toByte() }
        return RgbFrameBuffer(w, h, bytes)
    }

    @Test
    fun model_pack_validator_and_registry_roundtrip() {
        val bytes = ByteArray(4096) { (it % 251).toByte() }
        val manifest =
            AiModelPackManifest(
                packId = "sam2-test-pack",
                kind = AiModelKind.SAM2,
                fileName = "sam2_test.kmodel",
                sha256Hex = OfflineModelPackValidator.computeSha256Hex(bytes),
                sizeBytes = bytes.size.toLong(),
            )
        val registry = OfflineModelPackRegistry()
        assertTrue(
            registry.installOrReplace(
                manifest,
                "/data/local/tmp/packs/sam2_test.kmodel",
                1_000L,
                bytes,
            ) is ModelPackValidationResult.Valid,
        )
        assertEquals(ModelPackStatus.INSTALLED, registry.statusOf(AiModelKind.SAM2))
        val installed = registry.get(AiModelKind.SAM2)!!
        assertEquals(manifest.packId, installed.manifest.packId)
        val tampered = bytes.copyOf().also { it[10] = (it[10].toInt() xor 0xFF).toByte() }
        val rejected = registry.installOrReplace(manifest, "/data/local/tmp/packs/sam2_test.kmodel", 2_000L, tampered)
        assertTrue(rejected is ModelPackValidationResult.Invalid)
        assertTrue(
            (rejected as ModelPackValidationResult.Invalid).errors.contains(ModelPackValidationError.SHA256_MISMATCH),
        )
        assertEquals(installed, registry.get(AiModelKind.SAM2))
        assertTrue(registry.remove(AiModelKind.SAM2))
        assertFalse(registry.remove(AiModelKind.SAM2))
        assertEquals(ModelPackStatus.NOT_INSTALLED, registry.statusOf(AiModelKind.SAM2))
        verifiedChecks += "model_pack_validator_and_registry_roundtrip"
    }

    @Test
    fun sam2_and_depth_cpu_fallbacks_deterministic() =
        runBlocking {
            val f = frame()
            val prompts = listOf(Sam2PromptPoint(0.25f, 0.75f, true), Sam2PromptPoint(0.8f, 0.2f, false))
            val sam2a = Sam2SegmentationRunner().segment(f, prompts)
            val sam2b = Sam2SegmentationRunner().segment(f, prompts)
            assertEquals(PreferredNpuBackend.XNNPACK_CPU, sam2a.usedBackend)
            assertTrue(sam2a.matte.alphaBytes.contentEquals(sam2b.matte.alphaBytes))
            assertTrue(sam2a.matte.foregroundCoverage.isFinite())
            val depthA = DepthAnythingV2Runner().estimateDepth(f)
            val depthB = DepthAnythingV2Runner().estimateDepth(f)
            assertEquals(PreferredNpuBackend.XNNPACK_CPU, depthA.usedBackend)
            assertTrue(depthA.depth01.contentEquals(depthB.depth01))
            assertTrue(depthA.depth01.all { it.isFinite() && it in 0f..1f })
            verifiedChecks += "sam2_and_depth_cpu_fallbacks_deterministic"
        }

    @Test
    fun whisper_and_rife_cpu_fallbacks_contract() =
        runBlocking {
            val rate = 16_000
            val samples =
                FloatArray(rate) { i ->
                    if (i <
                        rate / 2
                    ) {
                        (0.6 * sin(2.0 * PI * 440.0 * i / rate)).toFloat()
                    } else {
                        0f
                    }
                }
            val result = WhisperCaptionRunner().transcribe(MonoPcmBuffer(rate, samples))
            assertEquals(PreferredNpuBackend.XNNPACK_CPU, result.usedBackend)
            assertTrue(result.segments.isNotEmpty())
            result.segments.zipWithNext().forEach { (a, b) -> assertTrue(a.endUs <= b.startUs) }
            val track = result.toSubtitleTrack()
            assertEquals(result.segments.size, track.cues.size)
            track.cues.zipWithNext().forEach { (a, b) -> assertTrue(a.endUs <= b.startUs) }
            val a = frame().let { RgbFrameBuffer(it.width, it.height, ByteArray(it.rgbBytes.size)) }
            val b =
                frame().let {
                    RgbFrameBuffer(
                        it.width,
                        it.height,
                        ByteArray(it.rgbBytes.size) { p -> 200.toByte() },
                    )
                }
            val rife = RifeSlowMoRunner()
            val at0 = rife.interpolate(a, b, 0f)
            val at1 = rife.interpolate(a, b, 1f)
            val mid = rife.interpolate(a, b, 0.5f)
            assertTrue(at0.frame.rgbBytes.contentEquals(a.rgbBytes))
            assertTrue(at1.frame.rgbBytes.contentEquals(b.rgbBytes))
            assertTrue(mid.frame.rgbBytes.all { it.toInt() and 0xFF == 100 })
            verifiedChecks += "whisper_and_rife_cpu_fallbacks_contract"
        }

    @Test
    fun hw_smoke_pss_within_budget() {
        val pss = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
        assertTrue(Build.VERSION.SDK_INT >= 26)
        assertTrue("PSS $pss KB outside budget", pss in 1 until 389120)
        verifiedChecks += "hw_smoke_pss_within_budget"
    }

    private companion object {
        var pss = 1
        var hasFailure = false
        val verifiedChecks = mutableListOf<String>()
    }
}
