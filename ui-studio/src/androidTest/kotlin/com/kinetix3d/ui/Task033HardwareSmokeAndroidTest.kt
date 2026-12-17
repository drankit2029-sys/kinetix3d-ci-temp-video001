package com.kinetix3d.ui

import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.Looper
import android.os.StrictMode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.media.AudioSourceRoutingPolicy
import com.kinetix3d.media.MediaImportProbe
import com.kinetix3d.media.StreamingMixerInputPolicy
import com.kinetix3d.media.StreamingMixerInputPolicy.InputBufferAction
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
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.round

// TASK-033 hardware smoke (AVD API <= 36, SM-M366B SDK 37): no Compose test rule, no UI-test framework.
@RunWith(AndroidJUnit4::class)
class Task033HardwareSmokeAndroidTest {
    @get:Rule
    val testWatcher: TestWatcher =
        object : TestWatcher() {
            override fun failed(e: Throwable, description: Description) { hasFailure = true }
            override fun finished(description: Description) {
                val pssKb = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
                peakPssKb = maxOf(peakPssKb, pssKb).coerceAtLeast(1)
                if (pssKb !in 1 until PSS_LIMIT_KB) hasFailure = true
                val outDir = File(context.filesDir, "task033_out").apply { mkdirs() }
                val json =
                    JSONObject()
                        .put("status", if (!hasFailure && verifiedChecks.size >= EXPECTED_CHECKS) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT).put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task033_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun mixerInputPolicyReclaimsEmptyBuffersAndNeverFakesEos() {
        val cases =
            listOf(
                Triple(false, 0, InputBufferAction.RECLAIM_EMPTY), Triple(false, -1, InputBufferAction.RECLAIM_EMPTY),
                Triple(true, -1, InputBufferAction.QUEUE_EOS),
                Triple(true, 0, InputBufferAction.QUEUE_SAMPLE),
                Triple(true, 4096, InputBufferAction.QUEUE_SAMPLE),
            )
        cases.forEach { (hasBuffer, sampleSize, expected) ->
            assertEquals(expected, StreamingMixerInputPolicy.decideInputBufferAction(hasBuffer, sampleSize))
        }
        verifiedChecks += "streaming_mixer_input_policy"
    }

    @Test
    fun audioRoutingClassifiesSchemesAndNamesUniquelyUnderConcurrency() {
        val routing = AudioSourceRoutingPolicy
        assertEquals(routing.SourceRoute.ANDROID_URI, routing.classifySource("CONTENT://media/external/audio/1"))
        assertEquals(routing.SourceRoute.ANDROID_URI, routing.classifySource("File:///sdcard/Movies/clip.mp4"))
        assertEquals(routing.SourceRoute.ANDROID_URI, routing.classifySource("ANDROID.RESOURCE://pkg/raw/demo"))
        assertEquals(routing.SourceRoute.UNSUPPORTED_SCHEME, routing.classifySource("https://example.com/clip.mp4"))
        assertEquals(routing.SourceRoute.UNSUPPORTED_SCHEME, routing.classifySource("javascript:alert(1)"))
        assertEquals(routing.SourceRoute.LOCAL_FILE, routing.classifySource("/sdcard/Movies/clip.mp4"))
        val nowMs = 1_700_000_000_000L
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val names = Collections.synchronizedSet(mutableSetOf<String>())
        try {
            repeat(8) {
                pool.execute {
                    start.await()
                    repeat(16) { names.add(routing.nextOutputFileName("clip-1", nowMs)) }
                }
            }
            start.countDown()
        } finally {
            pool.shutdown()
            assertTrue("naming workers did not finish", pool.awaitTermination(30, TimeUnit.SECONDS))
        }
        assertEquals(128, names.size)
        names.forEach { name ->
            assertTrue("bad wav name: $name", Regex("^clip-1-$nowMs-\\d+-[0-9a-f]{8}\\.wav$").matches(name))
        }
        verifiedChecks += "audio_routing_and_unique_naming"
    }

    @Test
    fun probeRejectsUnsupportedSchemeAndFingerprintsFileUri() {
        val rejected = runCatching { MediaImportProbe.probe("https://example.com/clip.mp4") }.exceptionOrNull()
        assertTrue("expected IllegalArgumentException, got $rejected", rejected is IllegalArgumentException)
        val message = rejected?.message.orEmpty()
        assertTrue("unexpected message: $message", message.contains("Unsupported media URI scheme"))
        val temp = File(context.cacheDir, "task033_fp_${System.nanoTime()}.bin")
        try {
            temp.writeBytes(ByteArray(200_000) { (it % 251).toByte() })
            val uriFingerprint = MediaImportProbe.computeFastFingerprint(context, Uri.fromFile(temp))
            assertEquals(MediaImportProbe.computeFastFingerprint(temp), uriFingerprint)
            assertTrue("not a sha-256 hex digest: $uriFingerprint", uriFingerprint.matches(Regex("^[0-9a-f]{64}$")))
        } finally {
            temp.delete()
        }
        verifiedChecks += "probe_scheme_reject_and_file_uri_fingerprint"
    }

    @Test
    fun filesDirResolvesUnderDeathDiskPolicyOnWorkerThread() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val mainPolicy = arrayOfNulls<StrictMode.ThreadPolicy>(1)
        instrumentation.runOnMainSync {
            mainPolicy[0] = StrictMode.getThreadPolicy()
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().penaltyDeath().build(),
            )
        }
        try {
            val executor = Executors.newSingleThreadExecutor()
            try {
                val resolved =
                    executor.submit<String> {
                        assertTrue(Thread.currentThread() !== Looper.getMainLooper().thread)
                        val dir = context.filesDir
                        val probe = File(dir, "task033_strictmode_probe.txt")
                        probe.writeText("strictmode_ok")
                        val text = probe.readText()
                        probe.delete()
                        assertTrue("filesDir probe failed: dir=$dir", dir.isDirectory)
                        assertEquals("strictmode_ok", text)
                        dir.absolutePath
                    }.get(30, TimeUnit.SECONDS)
                assertTrue("filesDir resolved: $resolved", resolved.endsWith("/files"))
            } finally {
                executor.shutdownNow()
            }
        } finally {
            instrumentation.runOnMainSync { mainPolicy[0]?.let { StrictMode.setThreadPolicy(it) } }
        }
        verifiedChecks += "files_dir_strictmode_background"
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120
        const val EXPECTED_CHECKS = 4
        var hasFailure = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb = 0
    }
}
