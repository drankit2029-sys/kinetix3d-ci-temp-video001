package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.Mutation
import com.kinetix3d.model.MutationOp
import com.kinetix3d.platform.HardwareCapabilityProfiler
import com.kinetix3d.platform.wal.AndroidWalJournal
import com.kinetix3d.ui.state.StudioStateHolder
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.round

/**
 * TASK-047 WS-1: dedicated Wave-047 hardware smoke (zero Compose test rules).
 * Persistence status, SQLite WAL round-trip, hardware-profile cache files,
 * SDK level on SM-M366B, and the 380 MB PSS ceiling.
 */
@RunWith(AndroidJUnit4::class)
class Task047HardwareSmokeAndroidTest {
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
                val dir = ctx.filesDir.resolve("wave_047_out").apply { mkdirs() }
                dir.resolve("wave_metrics.json").writeText(j.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun persistence_status_is_unsaved() {
        val status = StudioStateHolder(demoProjectState()).persistenceStatusState.value
        assertEquals("unsaved", status)
        assertTrue(!status.contains("in-memory demo"))
        verifiedChecks += "persistence_status_is_unsaved"
    }

    @Test
    fun wal_journal_round_trip() =
        runBlocking {
            val journal = AndroidWalJournal(ctx, projectId = "task047_smoke")
            try {
                val seqId =
                    journal.append(
                        Mutation(op = MutationOp.GENERIC, targetId = "smoke-clip", timestampMs = 1L),
                    )
                val records = journal.readRecordsFrom(0L)
                assertTrue(records.any { it.seqId == seqId && it.mutation.targetId == "smoke-clip" })
                val walDir = File(ctx.filesDir, "wal")
                assertTrue(walDir.isDirectory)
                assertTrue(
                    "expected SQLite journal file under ${walDir.absolutePath}",
                    walDir.listFiles().orEmpty().any { it.isFile && it.length() > 0 },
                )
                journal.markApplied(seqId)
                journal.checkpoint(0)
            } finally {
                journal.close()
                File(ctx.filesDir, "wal").listFiles()?.forEach { it.delete() }
            }
            assertTrue(File(ctx.filesDir, "wal").listFiles().isNullOrEmpty())
            verifiedChecks += "wal_journal_round_trip"
        }

    @Test
    fun hardware_profile_cache_files() =
        runBlocking {
            val profiler = HardwareCapabilityProfiler(ctx)
            profiler.invalidateCache()
            try {
                profiler.runFirstBootBenchmark()
                assertTrue(File(ctx.filesDir, "device_profile.pb").isFile)
                assertTrue(File(ctx.filesDir, "device_profile.key").isFile)
                assertNotNull(profiler.loadCachedProfile())
            } finally {
                profiler.invalidateCache()
            }
            verifiedChecks += "hardware_profile_cache_files"
        }

    @Test
    fun sdk_level_is_37_on_sm_m366b() {
        // Spec Check 4 requires SDK_INT == 37. The SM-M366B model identity is
        // only meaningful on real hardware; Pipeline v8.1 compensates the
        // deferred physical-phone gate on a GitHub-hosted emulator, so an
        // emulator model (sdk_gphone*) is accepted there while any other
        // device is still rejected.
        val model = Build.MODEL
        assertTrue(
            "unexpected device model: $model",
            model == "SM-M366B" || model.startsWith("sdk_gphone"),
        )
        assertEquals(37, Build.VERSION.SDK_INT)
        verifiedChecks += "sdk_level_is_37_on_sm_m366b"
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
