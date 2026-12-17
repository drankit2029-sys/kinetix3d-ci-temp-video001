package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.media.AudioDuckingRole
import com.kinetix3d.media.ClipAudioDuckingConfig
import com.kinetix3d.media.ClipAudioDuckingStore
import com.kinetix3d.media.FadeCurveType
import com.kinetix3d.media.OfflineMixerInputAction
import com.kinetix3d.media.OfflineMixerInputPolicy
import com.kinetix3d.render.export.ImageSequencePublishPolicy
import com.kinetix3d.render.export.OffscreenFrameAllocationPolicy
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
 * TASK-036 hardware smoke (SM-M366B SDK 37 and AVD): input-buffer retry/abort, atomic
 * ducking sidecar, atomic frame publish and allocation bounds. This androidTest lives in
 * :ui-studio, so it calls the real :engine-media/:engine-render policies while filesDir
 * stands in for the project/output directories.
 */
@RunWith(AndroidJUnit4::class)
class Task036HardwareSmokeAndroidTest {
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
                val outDir = File(context.filesDir, "task036_out").apply { mkdirs() }
                val pass = !hasFailure && verifiedChecks.size >= EXPECTED_CHECKS
                val json =
                    JSONObject()
                        .put("status", if (pass) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task036_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun tmpFiles(dir: File): List<File> = dir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }

    @Test
    fun offlineMixerInputPolicyRetriesBelowCapAndAbortsAtCap() {
        val cap = OfflineMixerInputPolicy.MAX_NULL_INPUT_BUFFERS
        val retry = OfflineMixerInputAction.RETRY_EMPTY_BUFFER
        val abort = OfflineMixerInputAction.QUEUE_EOS_ABORT
        assertEquals(retry, OfflineMixerInputPolicy.decideInputBufferAction(false, -1, 1))
        assertEquals(retry, OfflineMixerInputPolicy.decideInputBufferAction(false, 1024, cap - 1))
        assertEquals(abort, OfflineMixerInputPolicy.decideInputBufferAction(false, -1, cap))
        assertEquals(abort, OfflineMixerInputPolicy.decideInputBufferAction(false, -1, cap + 1))
        assertEquals(OfflineMixerInputAction.END_OF_STREAM, OfflineMixerInputPolicy.decideInputBufferAction(true, -1))
        assertEquals(OfflineMixerInputAction.QUEUE_SAMPLE, OfflineMixerInputPolicy.decideInputBufferAction(true, 0))
        assertEquals(OfflineMixerInputAction.QUEUE_SAMPLE, OfflineMixerInputPolicy.decideInputBufferAction(true, 1024))
        verifiedChecks += "offline_mixer_input_policy"
    }

    @Test
    fun clipAudioDuckingStoreRoundTripsAtomically() {
        val dir = File(context.filesDir, "task036_duck_${System.nanoTime()}").apply { mkdirs() }
        try {
            val projectId = "project-hardware"
            val first =
                mapOf(
                    "clip-a" to ClipAudioDuckingConfig(FadeCurveType.LINEAR, AudioDuckingRole.TRIGGER, -3f),
                    "clip-b" to ClipAudioDuckingConfig(FadeCurveType.RAISED_COSINE, AudioDuckingRole.DUCKED, -18.5f),
                )
            ClipAudioDuckingStore.save(dir, projectId, first)
            assertEquals(first, ClipAudioDuckingStore.load(dir, projectId))
            assertTrue(ClipAudioDuckingStore.fileFor(dir, projectId).isFile)
            assertTrue(tmpFiles(dir).isEmpty())
            val second = mapOf("clip-a" to ClipAudioDuckingConfig(duckGainDb = -6f))
            ClipAudioDuckingStore.save(dir, projectId, second)
            assertEquals(second, ClipAudioDuckingStore.load(dir, projectId))
            assertTrue(tmpFiles(dir).isEmpty())
        } finally {
            dir.deleteRecursively()
        }
        verifiedChecks += "clip_audio_ducking_atomic"
    }

    @Test
    fun imageSequencePublishPolicyMovesAndOverwrites() {
        val dir = File(context.filesDir, "task036_publish_${System.nanoTime()}").apply { mkdirs() }
        try {
            val finalFile = File(dir, "frame_0001.png")
            val tmpFile = File(dir, "frame_0001.png.tmp")
            val firstBytes = byteArrayOf(1, 2, 3, 42, -1)
            tmpFile.writeBytes(firstBytes)
            assertTrue(ImageSequencePublishPolicy.atomicReplace(tmpFile, finalFile))
            assertTrue(firstBytes.contentEquals(finalFile.readBytes()))
            assertFalse(tmpFile.exists())
            val secondBytes = byteArrayOf(7, 6, 5)
            tmpFile.writeBytes(secondBytes)
            assertTrue(ImageSequencePublishPolicy.atomicReplace(tmpFile, finalFile))
            assertTrue(secondBytes.contentEquals(finalFile.readBytes()))
            assertFalse(tmpFile.exists())
        } finally {
            dir.deleteRecursively()
        }
        verifiedChecks += "image_sequence_atomic_publish"
    }

    @Test
    fun offscreenFrameAllocationPolicyValidatesBounds() {
        val policy = OffscreenFrameAllocationPolicy
        val width = 1920
        val height = 1080
        // RGBA8888 contract: 4 bytes per pixel and one Int per pixel.
        assertEquals(width.toLong() * height.toLong() * 4L, policy.validateByteCount(width, height).toLong())
        assertEquals(width.toLong() * height.toLong(), policy.validatePixelCount(width, height).toLong())
        assertEquals(4, policy.validateByteCount(1, 1))
        assertEquals(1, policy.validatePixelCount(1, 1))
        for ((w, h) in listOf(0 to 1, 1 to 0, -1 to 10, 10 to -1)) {
            assertThrows(IllegalArgumentException::class.java) { policy.validateByteCount(w, h) }
            assertThrows(IllegalArgumentException::class.java) { policy.validatePixelCount(w, h) }
        }
        // 30_000 x 30_000 x 4 overflows Int.MAX_VALUE.
        assertThrows(IllegalArgumentException::class.java) { policy.validateByteCount(30_000, 30_000) }
        assertThrows(IllegalArgumentException::class.java) { policy.validatePixelCount(30_000, 30_000) }
        verifiedChecks += "offscreen_frame_allocation_bounds"
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120 // 380 MB
        const val EXPECTED_CHECKS = 4
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
