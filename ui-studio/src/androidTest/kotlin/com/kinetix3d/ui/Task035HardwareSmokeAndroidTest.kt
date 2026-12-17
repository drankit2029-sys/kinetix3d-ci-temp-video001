package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.DirtyRenderLock
import com.kinetix3d.model.DirtyRenderLockPolicy
import com.kinetix3d.platform.CapabilityAtomicWritePolicy
import com.kinetix3d.render.MediaSourceGuardPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.Closeable
import java.io.File
import java.io.IOException
import kotlin.math.round

/**
 * TASK-035 hardware smoke: MediaSourceGuardPolicy releases on every path,
 * CapabilityAtomicWritePolicy writes real filesDir files atomically and
 * DirtyRenderLock + DirtyRenderLockPolicy survive a dual close.
 */
@RunWith(AndroidJUnit4::class)
class Task035HardwareSmokeAndroidTest {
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
                val outDir = File(context.filesDir, "task035_out").apply { mkdirs() }
                val json =
                    JSONObject()
                        .put("status", if (!hasFailure && verifiedChecks.size >= EXPECTED_CHECKS) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task035_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun mediaSourceGuardPolicyReleasesOnEveryPath() {
        var releases = 0
        val length =
            MediaSourceGuardPolicy.withGuardedResource(
                acquire = { "resource" },
                release = { releases++ },
            ) { it.length }
        assertEquals("resource".length, length)
        assertEquals(1, releases)
        var releasedOnFailure = false
        val failure =
            runCatching {
                MediaSourceGuardPolicy.withGuardedResource(
                    acquire = { Any() },
                    release = {
                        releasedOnFailure = true
                        throw IllegalStateException("release failed")
                    },
                ) { throw IllegalArgumentException("block failed") }
            }.exceptionOrNull()
        assertTrue(releasedOnFailure)
        assertTrue(failure is IllegalArgumentException)
        assertEquals("block failed", failure?.message)
        assertEquals(500_000L, MediaSourceGuardPolicy.computeFrameTimestampUs(1_000L))
        assertEquals(0L, MediaSourceGuardPolicy.computeFrameTimestampUs(null))
        verifiedChecks += "media_source_guard_policy"
    }

    @Test
    fun capabilityAtomicWritePolicyWritesRealFiles() {
        val dir = File(context.filesDir, "task035_atomic_${System.nanoTime()}").apply { mkdirs() }
        try {
            val target = File(File(dir, "nested"), "device_profile.pb")
            val bytes = byteArrayOf(1, 2, 3, 42, -1)
            CapabilityAtomicWritePolicy.writeAtomically(target, bytes)
            assertTrue(target.isFile)
            assertTrue(bytes.contentEquals(target.readBytes()))
            assertFalse(File(target.parentFile, "${target.name}.tmp").exists())
            val replacement = byteArrayOf(7, 6, 5)
            CapabilityAtomicWritePolicy.writeAtomically(target, replacement)
            assertTrue(replacement.contentEquals(target.readBytes()))
            assertFalse(File(target.parentFile, "${target.name}.tmp").exists())
        } finally {
            dir.deleteRecursively()
        }
        verifiedChecks += "capability_atomic_write_policy"
    }

    @Test
    fun dirtyRenderLockRoundTripAndSeparateClose() {
        val dir = File(context.filesDir, "task035_lock_${System.nanoTime()}").apply { mkdirs() }
        try {
            DirtyRenderLock(dir).use { lock ->
                lock.beginFrame(generation = 7L, nodeIdHash = 99L)
                assertEquals(DirtyRenderLock.State.ACTIVE_RECORD, lock.inspect().state)
                lock.clearAfterSwap()
                assertEquals(DirtyRenderLock.State.CLEAN, lock.inspect().state)
            }
            DirtyRenderLock(dir).use { reopened ->
                assertEquals(DirtyRenderLock.State.CLEAN, reopened.inspect().state)
            }
            val channelError = IOException("channel close failed")
            var accessClosed = false
            val returned =
                DirtyRenderLockPolicy.closeSeparately(
                    channel = Closeable { throw channelError },
                    access = Closeable { accessClosed = true },
                )
            assertSame(channelError, returned)
            assertTrue(accessClosed)
        } finally {
            dir.deleteRecursively()
        }
        verifiedChecks += "dirty_render_lock_policy"
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120
        const val EXPECTED_CHECKS = 3
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
