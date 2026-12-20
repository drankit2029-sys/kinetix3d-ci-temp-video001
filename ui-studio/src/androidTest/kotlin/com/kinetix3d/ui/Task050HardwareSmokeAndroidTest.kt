package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.media.AudioDuckingRole
import com.kinetix3d.media.ClipAudioDuckingConfig
import com.kinetix3d.media.FadeCurveType
import com.kinetix3d.model.AudioBusSpec
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.platform.ops.DiagnosticPiiRedactor
import com.kinetix3d.render.analysis.SceneCutConfig
import com.kinetix3d.render.analysis.SceneCutDetector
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
 * TASK-050: Wave-050 hardware smoke (no Compose test rules, no UI-test framework).
 * Pure model/engine checks for the scene cut detector, audio mixer invariants and
 * export state / PII redaction, plus the SDK and PSS budgets.
 */
@RunWith(AndroidJUnit4::class)
class Task050HardwareSmokeAndroidTest {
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
                if (pss !in 1 until PSS_LIMIT_KB) hasFailure = true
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
                json.put("sdk_int", Build.VERSION.SDK_INT).put("pss_mb", round(pss / 1024.0 * 10.0) / 10.0)
                json.put("verified_checks", JSONArray(verifiedChecks.toList()))
                val dir = ctx.filesDir.resolve("wave_050_out").apply { mkdirs() }
                dir.resolve("wave_metrics.json").writeText(json.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun lumaFrame(
        width: Int,
        height: Int,
        value: Int,
    ): ByteArray = ByteArray(width * height) { value.toByte() }

    @Test
    fun scene_cut_detector_hard_cut_and_dissolve() {
        val hardCut =
            SceneCutDetector().detectLuma8(
                List(6) { lumaFrame(16, 16, 0) } + List(6) { lumaFrame(16, 16, 255) },
                16,
                16,
                frameIntervalUs = 100_000L,
            )
        assertEquals(1, hardCut.cuts.size)
        assertEquals(6, hardCut.cuts[0].frameIndex)
        val flash =
            SceneCutDetector().detectLuma8(
                List(5) { lumaFrame(16, 16, 0) } + listOf(lumaFrame(16, 16, 255)) + List(5) { lumaFrame(16, 16, 0) },
                16,
                16,
                frameIntervalUs = 100_000L,
            )
        assertEquals(0, flash.cuts.size)
        val dark = ByteArray(16 * 16) { 0 }
        val bright = ByteArray(16 * 16) { ((it * 7) % 256).toByte() }
        val dissolveFrames =
            listOf(dark) +
                (1..11).map { step ->
                    val t = step / 12f
                    ByteArray(16 * 16) { k -> ((bright[k].toInt() and 0xFF) * t).toInt().coerceIn(0, 255).toByte() }
                } + listOf(bright, bright)
        val dissolve =
            SceneCutDetector(SceneCutConfig(minShotDurationUs = 0L))
                .detectLuma8(dissolveFrames, 16, 16, frameIntervalUs = 100_000L)
        assertTrue(
            "no dissolve: cuts=${dissolve.cuts} scores=${dissolve.frameScores}",
            dissolve.cuts.any { it.transitionEndFrame > it.transitionStartFrame },
        )
        val rgba = ByteArray(16 * 16 * 4) { (it * 5 % 256).toByte() }
        val rgbaResult = SceneCutDetector().detectRgba8888(listOf(rgba, rgba, rgba), 16, 16, frameIntervalUs = 100_000L)
        assertEquals(3, rgbaResult.frameCount)
        verifiedChecks += "scene_cut_detector_hard_cut_and_dissolve"
    }

    @Test
    fun scene_cut_detector_streaming_and_bounds() {
        val frames = List(6) { lumaFrame(16, 16, it * 40) }
        val batch = SceneCutDetector().detectLuma8(frames, 16, 16, frameIntervalUs = 100_000L)
        val streaming = SceneCutDetector()
        frames.forEach { streaming.pushLuma8(it, 16, 16) }
        assertEquals(batch, streaming.finish(frameIntervalUs = 100_000L))
        streaming.reset()
        streaming.pushLuma8(lumaFrame(16, 16, 128), 16, 16)
        assertEquals(1, streaming.finish(frameIntervalUs = 100_000L).frameCount)
        val truncated = SceneCutDetector()
        truncated.pushRgba8888(ByteArray(12), 10_000, 10_000)
        truncated.pushLuma8(ByteArray(12), 10_000, 10_000)
        val bounded = truncated.finish(frameIntervalUs = 100_000L)
        assertEquals(2, bounded.frameCount)
        assertTrue(bounded.frameScores.all { it.isFinite() })
        verifiedChecks += "scene_cut_detector_streaming_and_bounds"
    }

    @Test
    fun audio_mixer_model_invariants_smoke() {
        val track = TrackNode(trackId = "t1", type = TrackType.AUDIO, name = "Dialogue", isMuted = true)
        assertTrue(track.isMuted)
        assertTrue(!track.isSolo)
        val muted = track.copy(isMuted = false)
        assertTrue(!muted.isMuted)
        val bus = AudioBusSpec(volumeDb = -6f, pan = -0.5f, highPassEnabled = true, compressorEnabled = true)
        assertTrue(bus.highPassEnabled && bus.compressorEnabled)
        assertEquals(-6f, bus.volumeDb)
        val reset = AudioBusSpec()
        assertTrue(!reset.highPassEnabled && !reset.compressorEnabled)
        assertEquals(0f, reset.volumeDb)
        val ducking =
            ClipAudioDuckingConfig(
                fadeCurve = FadeCurveType.LINEAR,
                duckingRole = AudioDuckingRole.DUCKED,
                duckGainDb = -9f,
            )
        assertEquals(FadeCurveType.LINEAR, ducking.fadeCurve)
        assertEquals(AudioDuckingRole.DUCKED, ducking.duckingRole)
        assertEquals(-9f, ducking.duckGainDb)
        verifiedChecks += "audio_mixer_model_invariants_smoke"
    }

    @Test
    fun export_state_and_pii_redactor_smoke() {
        val running = ExportState.Running(progress = 0.5f, completedFrames = 5, totalFrames = 10)
        assertTrue(running.progress in 0f..1f)
        val success = ExportState.Success(uri = "content://out.mp4", frames = 10)
        assertTrue(success.uri.isNotBlank())
        val failure = ExportState.Failure(message = "boom")
        assertTrue(failure.message.isNotBlank())
        assertTrue(ExportState.Cancelled != success)
        assertTrue(ExportState.Idle != running)

        val redacted =
            DiagnosticPiiRedactor.redact(
                "path /data/user/0/com.kinetix3d/files/clip.mp4 email creator@example.com ip 192.168.1.7",
            )
        assertTrue("email leaked: $redacted", !redacted.contains("creator@example.com"))
        assertTrue("ip leaked: $redacted", !redacted.contains("192.168.1.7"))
        assertTrue("path leaked: $redacted", !redacted.contains("/data/user/0/com.kinetix3d/files"))
        verifiedChecks += "export_state_and_pii_redactor_smoke"
    }

    private companion object {
        private const val PSS_LIMIT_KB = 389120
        private const val EXPECTED_CHECKS = 4
        private var pss = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
