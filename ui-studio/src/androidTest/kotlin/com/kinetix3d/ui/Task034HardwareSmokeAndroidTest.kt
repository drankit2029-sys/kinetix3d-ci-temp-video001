package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.media.TranscoderInputSlotPolicy
import com.kinetix3d.media.TranscoderInputSlotPolicy.SlotAction
import com.kinetix3d.platform.project.ArchiveUriReadabilityPolicy
import com.kinetix3d.render.MediaCodecInputSlotPolicy
import com.kinetix3d.render.MediaCodecInputSlotPolicy.InputSlotAction
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.round

/**
 * TASK-034 hardware smoke: pure policy contracts from MediaCodecSource, ProxyEglTranscoder
 * (slot reclaim + atomic replace on real filesDir files) and PortableProjectArchive.
 */
@RunWith(AndroidJUnit4::class)
class Task034HardwareSmokeAndroidTest {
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
                val outDir = File(context.filesDir, "task034_out").apply { mkdirs() }
                val json =
                    JSONObject()
                        .put("status", if (!hasFailure && verifiedChecks.size >= EXPECTED_CHECKS) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task034_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun codec(
        hasBuffer: Boolean,
        sampleSize: Int,
    ) = MediaCodecInputSlotPolicy.decideSlotAction(hasBuffer, sampleSize)

    private fun slot(
        hasBuffer: Boolean,
        sampleSize: Int,
    ) = TranscoderInputSlotPolicy.decideSlotAction(hasBuffer, sampleSize)

    @Test
    fun mediaCodecSlotPolicyReclaimsNullInputBuffer() {
        assertEquals(InputSlotAction.RECLAIM_EMPTY, codec(hasBuffer = false, sampleSize = -1))
        assertEquals(InputSlotAction.RECLAIM_EMPTY, codec(hasBuffer = false, sampleSize = 0))
        assertEquals(InputSlotAction.QUEUE_EOS, codec(hasBuffer = true, sampleSize = -1))
        assertEquals(InputSlotAction.QUEUE_SAMPLE, codec(hasBuffer = true, sampleSize = 0))
        assertEquals(InputSlotAction.QUEUE_SAMPLE, codec(hasBuffer = true, sampleSize = 4096))
        verifiedChecks += "media_codec_input_slot_policy"
    }

    @Test
    fun transcoderSlotPolicyAndAtomicReplaceOnRealFiles() {
        assertEquals(SlotAction.RECLAIM_EMPTY, slot(hasBuffer = false, sampleSize = -1))
        assertEquals(SlotAction.RECLAIM_EMPTY, slot(hasBuffer = false, sampleSize = 0))
        assertEquals(SlotAction.QUEUE_EOS, slot(hasBuffer = true, sampleSize = -1))
        assertEquals(SlotAction.QUEUE_SAMPLE, slot(hasBuffer = true, sampleSize = 0))
        assertEquals(SlotAction.QUEUE_SAMPLE, slot(hasBuffer = true, sampleSize = 8192))
        val dir = File(context.filesDir, "task034_atomic_${System.nanoTime()}").apply { mkdirs() }
        try {
            val target = File(dir, "proxy.mp4").apply { writeText("old") }
            val temp = File(dir, "proxy.tmp").apply { writeText("new") }
            TranscoderInputSlotPolicy.atomicReplaceFile(temp, target)
            assertEquals("new", target.readText())
            assertFalse("temp consumed by replace", temp.exists())
            val preserved = File(dir, "preserved.bin").apply { writeText("keep") }
            val missingMove =
                runCatching { TranscoderInputSlotPolicy.atomicReplaceFile(File(dir, "missing.tmp"), preserved) }
            assertTrue("missing temp must fail", missingMove.isFailure)
            assertEquals("keep", preserved.readText())
            val dirTarget = File(dir, "target_dir").apply { mkdirs() }
            File(dirTarget, "child.txt").writeText("c")
            val secondTemp = File(dir, "second.tmp").apply { writeText("x") }
            val dirMove = runCatching { TranscoderInputSlotPolicy.atomicReplaceFile(secondTemp, dirTarget) }
            assertTrue("directory target must fail", dirMove.isFailure)
            assertFalse("temp cleaned up on failure", secondTemp.exists())
            assertTrue("directory target preserved", dirTarget.isDirectory)
        } finally {
            dir.deleteRecursively()
        }
        verifiedChecks += "transcoder_slot_policy_atomic_replace"
    }

    @Test
    fun archiveUriPolicyHandlesStreamOnlyProviders() {
        assertEquals(100L, ArchiveUriReadabilityPolicy.resolveDeclaredSizeBytes(100L, 200L))
        assertEquals(200L, ArchiveUriReadabilityPolicy.resolveDeclaredSizeBytes(null, 200L))
        assertEquals(200L, ArchiveUriReadabilityPolicy.resolveDeclaredSizeBytes(-1L, 200L))
        assertNull(ArchiveUriReadabilityPolicy.resolveDeclaredSizeBytes(null, null))
        assertNull(ArchiveUriReadabilityPolicy.resolveDeclaredSizeBytes(-3L, -1L))
        assertTrue(ArchiveUriReadabilityPolicy.isSafUriReadable(afdAvailable = true, streamAvailable = false))
        assertTrue(ArchiveUriReadabilityPolicy.isSafUriReadable(afdAvailable = false, streamAvailable = true))
        assertFalse(ArchiveUriReadabilityPolicy.isSafUriReadable(afdAvailable = false, streamAvailable = false))
        verifiedChecks += "archive_uri_readability_policy"
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120
        const val EXPECTED_CHECKS = 3
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
