package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.mutableLongStateOf
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.ai.VideoFrameSampler
import com.kinetix3d.media.WaveformGenerator
import com.kinetix3d.ui.state.PlaybackCoordinator
import com.kinetix3d.ui.state.resolveAudioMasterPositionUs
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import kotlin.math.round

/**
 * TASK-031 hardware smoke: no Compose test rule and no UI-test framework (AVD API <= 36,
 * SM-M366B SDK 37). TimelineSeekBarrier / validateVideoSourcePath / waveformCacheKey are
 * internal to :engine-media / :engine-ai, so their public observable contracts are
 * exercised instead (documented per check); the failure-aware TestWatcher writes
 * files/task031_out/task031_metrics.json.
 */
@RunWith(AndroidJUnit4::class)
class Task031HardwareSmokeAndroidTest {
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
                val outDir = File(context.filesDir, "task031_out").apply { mkdirs() }
                val pass = !hasFailure && verifiedChecks.size >= EXPECTED_CHECKS && peakPssKb in 1 until PSS_LIMIT_KB
                val json =
                    JSONObject()
                        .put("status", if (pass) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task031_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun playbackCoordinatorEofResumeSurvivesSeekPendingNullAudio() {
        val playhead = mutableLongStateOf(1_000_000L)
        val coordinator = PlaybackCoordinator(playhead, durationUs = 1_000_000L, frameRate = 60.0)
        coordinator.updateTimeline(1_000_000L, 60.0)
        val audio = ArrayDeque(listOf<Long?>(null, null, 0L))
        val observed = mutableListOf<Long>()
        var playing = true
        val frameClock =
            object : MonotonicFrameClock {
                var nowNanos = System.nanoTime()

                override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                    nowNanos += 16_666_667L
                    observed += playhead.longValue
                    return onFrame(nowNanos)
                }
            }
        runBlocking {
            withContext(frameClock) {
                coordinator.runPlaybackTickLoop(
                    isPlaying = { playing },
                    stop = { playing = false },
                    playheadUs = { playhead.longValue },
                    audioPositionUs = { if (audio.isEmpty()) null else audio.removeFirst() },
                )
            }
        }
        assertEquals("EOF resume must reset the playhead", 0L, observed.first())
        // The 0L audio anchor lands during observed[2]'s frame; the wall clock may already
        // have advanced that sample by one frame, so bound it instead of pinning exact 0.
        assertTrue("seek-pending null then 0L audio clock: ${observed.take(4)}", observed[2] < 100_000L)
        assertTrue("must not re-park: ${observed.size}", observed.size >= 30)
        // A single backward step to the audio anchor is expected; staying below the
        // EOF duration afterwards proves the loop never re-parks at 1_000_000L.
        assertTrue("re-parked at EOF: max=${observed.max()}", observed.max() < 1_000_000L)
        verifiedChecks += "playback_eof_resume_null_to_zero_audio"
    }

    @Test
    fun audioMasterPositionIsGatedByActiveTransportAndSeekPendingNull() {
        assertNull(resolveAudioMasterPositionUs(isActive = false) { 42L })
        assertNull(resolveAudioMasterPositionUs(isActive = true) { null })
        assertEquals(42L, resolveAudioMasterPositionUs(isActive = true) { 42L })
        verifiedChecks += "audio_master_position_gating"
    }

    @Test
    fun waveformCacheWriteIsSha256KeyedAndAtomic() {
        val cacheDir = File(context.cacheDir, "task031_wf").apply { deleteRecursively() }
        cacheDir.mkdirs()
        val source = File(cacheDir, "clip.mp3").apply { writeBytes(ByteArray(32) { it.toByte() }) }
        WaveformGenerator.generateOrLoadPyramidCached(source.absolutePath, fastFingerprint = null, cacheDir = cacheDir)
        val cached = cacheDir.listFiles { f -> f.name.endsWith(".wf") } ?: emptyArray()
        assertEquals(1, cached.size)
        val key = cached[0].name.removeSuffix(".wf")
        val digest = MessageDigest.getInstance("SHA-256").digest(source.absolutePath.toByteArray())
        val expected = digest.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
        assertEquals("cache key must be SHA-256(path), never hashCode", expected, key)
        assertEquals(0, cacheDir.listFiles { f -> f.name.endsWith(".wf.tmp") }?.size ?: 0)
        val bytes = cached[0].readBytes()
        WaveformGenerator.generateOrLoadPyramidCached(source.absolutePath, fastFingerprint = null, cacheDir = cacheDir)
        assertTrue("second call must hit the cache unchanged", bytes.contentEquals(cached[0].readBytes()))
        WaveformGenerator.generateOrLoadPyramidCached(
            source.absolutePath,
            fastFingerprint = "fp031",
            cacheDir = cacheDir,
        )
        assertTrue(File(cacheDir, "fp031.wf").isFile)
        verifiedChecks += "waveform_sha256_key_atomic_cache"
    }

    @Test
    fun videoFrameSamplerRejectsUnsafeSchemesBeforeRetriever() {
        val sampler = VideoFrameSampler()
        val unsafe =
            listOf("http://example.com/a.mp4", "javascript:alert(1)", "data:text/plain;base64,AA==", "content:/bad")
        runBlocking {
            for (bad in unsafe) {
                val outcome = runCatching { sampler.sampleRgbFrame(context, bad, 0L) }
                assertTrue("$bad must be rejected", outcome.exceptionOrNull() is IllegalArgumentException)
            }
        }
        verifiedChecks += "video_sampler_saf_scheme_guards"
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120
        const val EXPECTED_CHECKS = 4
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
