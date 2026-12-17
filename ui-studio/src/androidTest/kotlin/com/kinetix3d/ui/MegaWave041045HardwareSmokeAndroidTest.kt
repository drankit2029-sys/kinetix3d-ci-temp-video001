package com.kinetix3d.ui

import android.net.Uri
import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.media.AudioEnvelope
import com.kinetix3d.media.AudioPlaybackSanitizer
import com.kinetix3d.media.BeatDetector
import com.kinetix3d.media.MediaImportProbe
import com.kinetix3d.media.TranscoderInputSlotPolicy
import com.kinetix3d.model.InMemoryWalJournal
import com.kinetix3d.model.ParametricPolygons
import com.kinetix3d.model.Quaternion
import com.kinetix3d.model.Vec2
import com.kinetix3d.model.Vec3
import com.kinetix3d.platform.project.ProjectStore
import com.kinetix3d.platform.project.ProjectStoreLoadPolicy
import com.kinetix3d.render.CurveDeformShaderCleanupPolicy
import com.kinetix3d.render.Homography
import com.kinetix3d.render.MediaCodecInputSlotPolicy
import com.kinetix3d.render.PolygonSdfDrawPolicy
import com.kinetix3d.render.export.ExportRangePolicy
import com.kinetix3d.render.export.HardwareAudioEncoderPolicy
import com.kinetix3d.render.playback.PlaybackClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * MEGA-WAVE-041-045 consolidated hardware smoke (SM-M366B SDK 37 and AVD):
 * the 15 cross-module pure-Kotlin policy/sanitizer checks from §4.1. No Compose
 * or UI-test framework is used here; the failure-aware TestWatcher writes
 * files/wave_041_045_out/wave_metrics.json.
 */
@RunWith(AndroidJUnit4::class)
class MegaWave041045HardwareSmokeAndroidTest {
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

    @Test
    fun curveDeformGlCleanupPolicy() {
        val deleted = mutableListOf<Int>()
        assertTrue(CurveDeformShaderCleanupPolicy.verifyOrCleanup(3, 4) { deleted += it })
        assertTrue(deleted.isEmpty())
        assertFalse(CurveDeformShaderCleanupPolicy.verifyOrCleanup(3, 0) { deleted += it })
        assertEquals(listOf(3), deleted)
        deleted.clear()
        assertFalse(CurveDeformShaderCleanupPolicy.verifyOrCleanup(-1, 5) { deleted += it })
        assertEquals(listOf(5), deleted)
        var released = 0
        assertTrue(CurveDeformShaderCleanupPolicy.verifyMeshOrRelease(1, 2, 3) { released++ })
        assertEquals(0, released)
        assertFalse(CurveDeformShaderCleanupPolicy.verifyMeshOrRelease(1, 0, 3) { released++ })
        assertEquals(1, released)
        verifiedChecks += "curve_deform_gl_cleanup_policy"
    }

    @Test
    fun playbackClockNanSanitized() {
        val clock = PlaybackClock(durationUs = 1_000_000L)
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            clock.frameRate = bad
            assertEquals(60.0, clock.frameRate, 0.0)
            assertEquals((1_000_000.0 / clock.frameRate).toLong(), clock.frameDurationUs)
        }
        clock.frameRate = 0.25
        assertEquals(1.0, clock.frameRate, 0.0)
        clock.speed = Float.NaN
        assertEquals(1f, clock.speed, 0f)
        clock.speed = 100f
        assertEquals(8f, clock.speed, 0f)
        clock.speed = -1f
        assertEquals(0.1f, clock.speed, 0f)
        clock.speed = Float.NaN
        clock.play(nowNanos = 0L)
        assertEquals((1_000_000L / 1_000.0 * clock.speed).toLong(), clock.ptsUsAt(1_000_000L))
        verifiedChecks += "playback_clock_nan_sanitized"
    }

    @Test
    fun beatDetectorNanSanitized() {
        val envelope =
            AudioEnvelope(
                hopUs = 1_000L,
                values = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, 0.5f, Float.NEGATIVE_INFINITY),
            )
        assertEquals(0f, envelope.sampleAt(0L), 0f)
        assertEquals(0f, envelope.sampleAt(500L), 0f)
        assertEquals(0.25f, envelope.sampleAt(2_500L), 0f)
        assertEquals(0f, envelope.sampleAt(3_000L), 0f)
        assertEquals(0.5f, envelope.sampleAt(2_000L), 0f)
        val pcm = ShortArray(8_192) { (sin(it / 16.0) * 12_000.0).toInt().toShort() }
        val nanSensitivity = BeatDetector.analyzePcm16(pcm, sampleRate = 44_100, sensitivity = Float.NaN)
        val halfSensitivity = BeatDetector.analyzePcm16(pcm, sampleRate = 44_100, sensitivity = 0.5f)
        assertEquals(halfSensitivity, nanSensitivity)
        verifiedChecks += "beat_detector_nan_sanitized"
    }

    @Test
    fun homographyAndMathTypesFiniteGuards() {
        assertNull(Homography.inverseFromUnitSquare(floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f)))
        assertNull(Homography.inverseFromUnitSquare(floatArrayOf(0f, 0f, Float.NaN, 0f, 1f, 1f, 0f, 1f)))
        assertNull(Homography.inverseFromUnitSquare(floatArrayOf(0f, 0f, Float.POSITIVE_INFINITY, 0f, 1f, 1f, 0f, 1f)))
        assertNull(Homography.inverseFromUnitSquare(floatArrayOf(1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f)))
        val valid = Homography.inverseFromUnitSquare(floatArrayOf(0f, 0f, 2f, 0f, 2f, 1f, 0f, 1f))
        assertNotNull(valid)
        assertTrue(valid!!.all { it.isFinite() })
        assertTrue("zero entries must be +0.0", valid.none { it == 0f && it.toRawBits() == (-0.0f).toRawBits() })
        verifiedChecks += "homography_finite_guards"
        assertEquals(Vec2.ZERO, Vec2(Float.NaN, 1f).normalized())
        assertEquals(Vec2.ZERO, Vec2(0f, Float.POSITIVE_INFINITY).normalized())
        assertEquals(Vec3.ZERO, Vec3(Float.NaN, 1f, 1f).normalized())
        assertEquals(Vec3.ZERO, Vec3(Float.NEGATIVE_INFINITY, 1f, 1f).normalized())
        assertEquals(Quaternion.IDENTITY, Quaternion(Float.NaN, 0f, 0f, 1f).normalized())
        assertEquals(Quaternion.IDENTITY, Quaternion.fromAxisAngle(Vec3.UP, Float.NaN))
        assertEquals(Quaternion.IDENTITY, Quaternion.fromAxisAngle(Vec3.ZERO, 1f))
        val q = Quaternion(0f, 0f, 0.70710677f, 0.70710677f)
        assertEquals(q.normalized(), Quaternion.slerp(q, q, Float.NaN))
        val slerped = Quaternion.slerp(Quaternion(0f, 0f, 0f, 1f), Quaternion(0f, 0f, 1f, 0f), 0.5f)
        assertTrue(listOf(slerped.x, slerped.y, slerped.z, slerped.w).all { it.isFinite() })
        verifiedChecks += "math_types_finite_guards"
    }

    @Test
    fun polygonPoliciesSanitizeNonFinite() {
        assertNull(PolygonSdfDrawPolicy.sanitize(0, 100, null, 0f, 1f, 0, 1f))
        assertNull(PolygonSdfDrawPolicy.sanitize(100, -1, null, 0f, 1f, 0, 1f))
        val dirty =
            PolygonSdfDrawPolicy.sanitize(
                width = 100,
                height = 200,
                featherOverride = Float.NaN,
                shapeFeather = Float.NaN,
                opacity = Float.NaN,
                mode = 9,
                strokeWidth = Float.NaN,
                tileOffsetX = Float.NaN,
                tileOffsetY = Float.NEGATIVE_INFINITY,
                tileScaleX = 0f,
                tileScaleY = Float.NaN,
            )!!
        assertEquals(0f, dirty.effectiveFeather, 0f)
        assertEquals(0f, dirty.opacity, 0f)
        assertEquals(2, dirty.mode)
        assertEquals(0.01f, dirty.strokeWidth, 0f)
        assertEquals(0f, dirty.tileOffsetX, 0f)
        assertEquals(0f, dirty.tileOffsetY, 0f)
        assertEquals(1f, dirty.tileScaleX, 0f)
        assertEquals(1f, dirty.tileScaleY, 0f)
        val clamped = PolygonSdfDrawPolicy.sanitize(100, 200, null, 4f, 0.5f, -1, 0.5f, 2f, -3f, -2f, 5f)!!
        assertEquals(4f, clamped.effectiveFeather, 0f)
        assertEquals(0.5f, clamped.opacity, 0f)
        assertEquals(0, clamped.mode)
        assertEquals(2f, clamped.tileOffsetX, 0f)
        assertEquals(-3f, clamped.tileOffsetY, 0f)
        assertEquals(-2f, clamped.tileScaleX, 0f)
        assertEquals(5f, clamped.tileScaleY, 0f)
        assertEquals(0f, PolygonSdfDrawPolicy.sanitizeFeather(Float.NaN), 0f)
        assertEquals(0f, PolygonSdfDrawPolicy.sanitizeFeather(-2f), 0f)
        verifiedChecks += "polygon_sdf_draw_policy"

        val regular = ParametricPolygons.regularPolygon("p", radius = Float.NaN)
        assertTrue(regular.vertices.all { it.x.isFinite() && it.y.isFinite() })
        val star = ParametricPolygons.star("s", outerRadius = Float.POSITIVE_INFINITY, innerRadius = -1f)
        assertTrue(star.vertices.all { it.x.isFinite() && it.y.isFinite() })
        val rounded =
            ParametricPolygons.roundedRect(
                "r",
                left = 0.9f,
                top = 0.8f,
                right = 0.1f,
                bottom = 0.2f,
                cornerRadius = 10f,
            )
        assertTrue(rounded.vertices.all { it.x in 0.1f..0.9f && it.y in 0.2f..0.8f })
        val clampedRadius = minOf(0.9f - 0.1f, 0.8f - 0.2f) * 0.5f
        assertTrue(rounded.vertices.all { it.cornerRadius in 0f..clampedRadius })
        val ellipse = ParametricPolygons.ellipse("e", radiusX = Float.NaN, radiusY = -2f)
        assertTrue(
            ellipse.vertices.all {
                it.x.isFinite() && it.y.isFinite() && it.inX.isFinite() && it.outX.isFinite() &&
                    it.inY.isFinite() && it.outY.isFinite()
            },
        )
        verifiedChecks += "parametric_polygons_finite"
    }

    @Test
    fun inputSlotPoliciesCapNullBuffers() {
        assertEquals(64, MediaCodecInputSlotPolicy.MAX_NULL_INPUT_BUFFERS)
        assertEquals(
            MediaCodecInputSlotPolicy.InputSlotAction.RECLAIM_EMPTY,
            MediaCodecInputSlotPolicy.decideSlotAction(false, 0),
        )
        assertEquals(
            MediaCodecInputSlotPolicy.InputSlotAction.RECLAIM_EMPTY,
            MediaCodecInputSlotPolicy.decideSlotAction(false, 0, MediaCodecInputSlotPolicy.MAX_NULL_INPUT_BUFFERS - 1),
        )
        assertEquals(
            MediaCodecInputSlotPolicy.InputSlotAction.QUEUE_EOS_ABORT,
            MediaCodecInputSlotPolicy.decideSlotAction(false, 0, MediaCodecInputSlotPolicy.MAX_NULL_INPUT_BUFFERS),
        )
        assertEquals(
            MediaCodecInputSlotPolicy.InputSlotAction.QUEUE_SAMPLE,
            MediaCodecInputSlotPolicy.decideSlotAction(true, 10),
        )
        assertEquals(
            MediaCodecInputSlotPolicy.InputSlotAction.QUEUE_EOS,
            MediaCodecInputSlotPolicy.decideSlotAction(true, -1),
        )
        assertEquals(0L, MediaCodecInputSlotPolicy.sanitizePtsUs(-1L))
        assertEquals(7L, MediaCodecInputSlotPolicy.sanitizePtsUs(7L))
        verifiedChecks += "mediacodec_slot_policy_cap"

        assertEquals(64, TranscoderInputSlotPolicy.MAX_NULL_INPUT_BUFFERS)
        assertEquals(
            TranscoderInputSlotPolicy.SlotAction.RECLAIM_EMPTY,
            TranscoderInputSlotPolicy.decideSlotAction(false, 0),
        )
        assertEquals(
            TranscoderInputSlotPolicy.SlotAction.QUEUE_EOS_ABORT,
            TranscoderInputSlotPolicy.decideSlotAction(false, 0, TranscoderInputSlotPolicy.MAX_NULL_INPUT_BUFFERS),
        )
        assertEquals(
            TranscoderInputSlotPolicy.SlotAction.QUEUE_SAMPLE,
            TranscoderInputSlotPolicy.decideSlotAction(true, 10),
        )
        assertEquals(
            TranscoderInputSlotPolicy.SlotAction.QUEUE_EOS,
            TranscoderInputSlotPolicy.decideSlotAction(true, -1),
        )
        assertEquals(0L, TranscoderInputSlotPolicy.sanitizePtsUs(-1L))
        verifiedChecks += "transcoder_slot_policy_cap"
    }

    @Test
    fun transcoderUniqueTempAndAtomicReplace() {
        val dir = File(context.cacheDir, "wave-041-045-tmp").apply { deleteRecursively() }
        try {
            val target = File(dir, "nested/proxy.mp4")
            val first = TranscoderInputSlotPolicy.createUniqueTempFile(target)
            val second = TranscoderInputSlotPolicy.createUniqueTempFile(target)
            assertTrue(target.absoluteFile.parentFile!!.isDirectory)
            assertNotEquals(first, second)
            assertEquals(target.absoluteFile.parentFile, first.parentFile)
            first.writeText("proxy")
            TranscoderInputSlotPolicy.atomicReplaceFile(first, target)
            assertEquals("proxy", target.readText())
            assertFalse(first.exists())
            assertTrue(second.delete())
        } finally {
            dir.deleteRecursively()
        }
        verifiedChecks += "transcoder_unique_temp_and_atomic_replace"
    }

    @Test
    fun audioSanitizersClampNonFinite() {
        assertEquals(1f, AudioPlaybackSanitizer.sanitizeUnitGain(Float.NaN), 0f)
        assertEquals(1f, AudioPlaybackSanitizer.sanitizeUnitGain(Float.NaN, Float.NaN), 0f)
        assertEquals(0.25f, AudioPlaybackSanitizer.sanitizeUnitGain(Float.POSITIVE_INFINITY, 0.25f), 0f)
        assertEquals(0f, AudioPlaybackSanitizer.sanitizeUnitGain(-1f), 0f)
        assertEquals(0f, AudioPlaybackSanitizer.sanitizeEqDb(Float.NaN), 0f)
        assertEquals(12f, AudioPlaybackSanitizer.sanitizeEqDb(50f), 0f)
        assertEquals(-12f, AudioPlaybackSanitizer.sanitizeEqDb(-50f), 0f)
        assertEquals(0.toShort(), AudioPlaybackSanitizer.sanitizePcmSampleToShort(Float.NaN))
        val loud = 2f
        assertEquals(
            (loud.coerceIn(-1f, 1f) * 32767f).toInt().toShort(),
            AudioPlaybackSanitizer.sanitizePcmSampleToShort(loud),
        )
        assertEquals(0L, AudioPlaybackSanitizer.sanitizePtsUs(-5L))
        verifiedChecks += "audio_playback_sanitizer_nan"

        assertEquals(512, HardwareAudioEncoderPolicy.MAX_DEQUEUE_TRY_AGAIN)
        assertFalse(HardwareAudioEncoderPolicy.isTryAgainExceeded(HardwareAudioEncoderPolicy.MAX_DEQUEUE_TRY_AGAIN - 1))
        assertTrue(HardwareAudioEncoderPolicy.isTryAgainExceeded(HardwareAudioEncoderPolicy.MAX_DEQUEUE_TRY_AGAIN))
        assertTrue(HardwareAudioEncoderPolicy.isTryAgainExceeded(3, maxTryAgain = 3))
        assertEquals(0.toShort(), HardwareAudioEncoderPolicy.sanitizePcmSampleToShort(Float.NaN))
        assertEquals(0L, HardwareAudioEncoderPolicy.sanitizeStartUs(-3L))
        assertEquals(9L, HardwareAudioEncoderPolicy.sanitizeStartUs(9L))
        verifiedChecks += "hardware_audio_encoder_policy_cap"
    }

    @Test
    fun exportRangePolicyNanInf() {
        assertEquals(30.0, ExportRangePolicy.sanitizeFps(Double.NaN), 0.0)
        assertEquals(30.0, ExportRangePolicy.sanitizeFps(Double.POSITIVE_INFINITY), 0.0)
        assertEquals(30.0, ExportRangePolicy.sanitizeFps(Double.NEGATIVE_INFINITY), 0.0)
        assertEquals(30.0, ExportRangePolicy.sanitizeFps(0.0), 0.0)
        assertEquals(1.0, ExportRangePolicy.sanitizeFps(0.5), 0.0)
        assertEquals(240.0, ExportRangePolicy.sanitizeFps(1_000.0), 0.0)
        val durationUs = 2_000_000L
        for (fps in listOf(Double.NaN, Double.POSITIVE_INFINITY)) {
            val safe = ExportRangePolicy.sanitizeFps(fps)
            val expectedFrames = ((durationUs / 1_000_000.0) * safe).roundToInt().coerceAtLeast(1)
            assertEquals(expectedFrames, ExportRangePolicy.frameCount(durationUs, fps))
            assertEquals(Math.round(1_000_000.0 / safe), ExportRangePolicy.relativePtsUs(1, fps))
        }
        assertEquals(0L, ExportRangePolicy.relativePtsUs(-5, Double.NaN))
        verifiedChecks += "export_range_policy_nan_inf"
    }

    @Test
    fun mediaImportProbeStreamParity() {
        val file = File(context.cacheDir, "wave-041-045-fingerprint.bin")
        file.writeBytes(ByteArray(200_000) { ((it * 31 + 7) and 0xFF).toByte() })
        try {
            val viaFile = MediaImportProbe.computeFastFingerprint(file)
            val viaUri = MediaImportProbe.computeFastFingerprint(context, Uri.fromFile(file))
            assertEquals(viaFile, viaUri)
            assertTrue(viaFile.isNotEmpty())
        } finally {
            file.delete()
        }
        verifiedChecks += "media_import_probe_stream_parity"
    }

    @Test
    fun projectStoreCancelPreservesKproj() {
        val dir =
            File(context.cacheDir, "wave-041-045-kproj").apply {
                deleteRecursively()
                mkdirs()
            }
        try {
            runBlocking {
                val store = ProjectStore(dir, InMemoryWalJournal(), "wave041045")
                store.save(demoProjectState())
                val snapshot = File(dir, "wave041045.kproj")
                assertTrue(snapshot.isFile)
                val job = Job().apply { cancel() }
                val outcome = runCatching { withContext(job + Dispatchers.IO) { store.loadResult() } }
                assertTrue(
                    "expected cancellation, got ${outcome.exceptionOrNull()}",
                    outcome.exceptionOrNull() is CancellationException,
                )
                assertTrue("cancelled load must preserve the snapshot", snapshot.isFile)
                assertFalse(File(dir, "wave041045.kproj.corrupt").exists())
                val rethrown =
                    runCatching {
                        ProjectStoreLoadPolicy.executeLoad<Unit>(load = { throw CancellationException("cancel") }) { }
                    }
                assertTrue(rethrown.exceptionOrNull() is CancellationException)
                val recovered =
                    ProjectStoreLoadPolicy.executeLoad<Int>(load = { throw IllegalStateException("bad") }) { -1 }
                assertEquals(-1, recovered)
            }
        } finally {
            dir.deleteRecursively()
        }
        verifiedChecks += "project_store_cancel_preserves_kproj"
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120 // 380 MB
        const val EXPECTED_CHECKS = 15
        const val OUT_DIR_NAME = "wave_041_045_out"
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
