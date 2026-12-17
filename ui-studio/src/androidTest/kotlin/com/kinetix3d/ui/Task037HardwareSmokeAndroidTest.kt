package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.media.AudioPlaybackInputAction
import com.kinetix3d.media.AudioPlaybackInputPolicy
import com.kinetix3d.media.PtsIndex
import com.kinetix3d.media.PtsIndexCodec
import com.kinetix3d.media.WavStemPublishPolicy
import com.kinetix3d.media.WaveformInputAction
import com.kinetix3d.media.WaveformInputPolicy
import com.kinetix3d.platform.project.ProjectStoreAtomicPolicy
import com.kinetix3d.render.SynchronousVideoInputAction
import com.kinetix3d.render.SynchronousVideoInputPolicy
import com.kinetix3d.ui.inspector.MattePublishPolicy
import com.kinetix3d.ui.state.ExportSnapshotPublishPolicy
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
import java.io.IOException
import kotlin.math.round

/** TASK-037 hardware smoke (SM-M366B SDK 37 and AVD): null input-buffer decisions + atomic publish/rollback in filesDir. UI-framework-free. */
@RunWith(AndroidJUnit4::class)
class Task037HardwareSmokeAndroidTest {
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
                val outDir = File(context.filesDir, "task037_out").apply { mkdirs() }
                val pass = !hasFailure && verifiedChecks.size >= EXPECTED_CHECKS
                val json =
                    JSONObject()
                        .put("status", if (pass) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task037_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun scratch(n: String): File = File(context.filesDir, "t037_${n}_${System.nanoTime()}").apply { mkdirs() }

    private fun tmpFiles(dir: File): List<File> = dir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }

    private fun assertAtomicBytes(
        dest: File,
        publish: (File, ByteArray) -> Any,
    ) {
        val dir = dest.absoluteFile.parentFile ?: File(".")
        val first = byteArrayOf(1, 2, 3)
        publish(dest, first)
        assertTrue(dest.readBytes().contentEquals(first))
        publish(dest, byteArrayOf(7))
        assertTrue(dest.readBytes().contentEquals(byteArrayOf(7)))
        assertTrue(tmpFiles(dir).isEmpty())
        val blocked = File(dir, "blocked_${dest.name}").apply { mkdirs() }
        File(blocked, "keep.bin").writeText("keep")
        assertThrows(IOException::class.java) { publish(blocked, first) }
        assertTrue(File(blocked, "keep.bin").isFile)
    }

    @Test
    fun synchronousVideoInputPolicyRetriesBelowCapAndAbortsAtCap() {
        val policy = SynchronousVideoInputPolicy
        val cap = policy.MAX_NULL_INPUT_BUFFERS
        val retry = SynchronousVideoInputAction.RETRY_EMPTY_BUFFER
        assertEquals(retry, policy.decideInputBufferAction(false, -1, 1))
        assertEquals(retry, policy.decideInputBufferAction(false, 1024, cap - 1))
        assertEquals(SynchronousVideoInputAction.QUEUE_EOS_ABORT, policy.decideInputBufferAction(false, -1, cap))
        assertEquals(SynchronousVideoInputAction.END_OF_STREAM, policy.decideInputBufferAction(true, -1))
        assertEquals(SynchronousVideoInputAction.QUEUE_SAMPLE, policy.decideInputBufferAction(true, 1024))
        verifiedChecks += "SynchronousVideoInputPolicy"
    }

    @Test
    fun audioPlaybackInputPolicyRetriesBelowCapAndAbortsAtCap() {
        val policy = AudioPlaybackInputPolicy
        val cap = policy.MAX_NULL_INPUT_BUFFERS
        val retry = AudioPlaybackInputAction.RETRY_EMPTY_BUFFER
        assertEquals(retry, policy.decideInputBufferAction(false, -1, 1))
        assertEquals(retry, policy.decideInputBufferAction(false, 1024, cap - 1))
        assertEquals(AudioPlaybackInputAction.QUEUE_EOS_ABORT, policy.decideInputBufferAction(false, -1, cap))
        assertEquals(AudioPlaybackInputAction.END_OF_STREAM, policy.decideInputBufferAction(true, -1))
        assertEquals(AudioPlaybackInputAction.QUEUE_SAMPLE, policy.decideInputBufferAction(true, 1024))
        verifiedChecks += "AudioPlaybackInputPolicy"
    }

    @Test
    fun waveformInputPolicyRetriesBelowCapAndAbortsAtCap() {
        val policy = WaveformInputPolicy
        val cap = policy.MAX_NULL_INPUT_BUFFERS
        val retry = WaveformInputAction.RETRY_EMPTY_BUFFER
        assertEquals(retry, policy.decideInputBufferAction(false, -1, 1))
        assertEquals(retry, policy.decideInputBufferAction(false, 1024, cap - 1))
        assertEquals(WaveformInputAction.QUEUE_EOS_ABORT, policy.decideInputBufferAction(false, -1, cap))
        assertEquals(WaveformInputAction.END_OF_STREAM, policy.decideInputBufferAction(true, -1))
        assertEquals(WaveformInputAction.QUEUE_SAMPLE, policy.decideInputBufferAction(true, 1024))
        verifiedChecks += "WaveformInputPolicy"
    }

    @Test
    fun wavStemPublishPolicyReplacesDestAndCleansSource() {
        val dir = scratch("wav")
        val source = File(dir, "stem.pending").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val dest = File(dir, "stem.wav").apply { writeBytes(byteArrayOf(9)) }
        WavStemPublishPolicy.publishAtomically(source, dest)
        assertTrue(dest.readBytes().contentEquals(byteArrayOf(1, 2, 3)))
        assertFalse(source.exists())
        val failedSource = File(dir, "failed.pending").apply { writeBytes(byteArrayOf(4)) }
        val blocked = File(dir, "blocked.wav").apply { mkdirs() }
        File(blocked, "keep.bin").writeBytes(byteArrayOf(5))
        assertThrows(IOException::class.java) { WavStemPublishPolicy.publishAtomically(failedSource, blocked) }
        assertTrue(File(blocked, "keep.bin").isFile)
        assertFalse(failedSource.exists())
        verifiedChecks += "WavStemPublishPolicy"
    }

    @Test
    fun ptsIndexCodecRoundTripsAtomically() {
        val file = File(scratch("pts"), "clip.ptsidx")
        val index = PtsIndex(1_000_000L, 30, longArrayOf(0L, 500_000L, 1_000_000L))
        assertEquals(file, PtsIndexCodec.writeAtomic(file, index))
        assertEquals(index, PtsIndexCodec.readOrNull(file))
        assertTrue(tmpFiles(file.parentFile!!).isEmpty())
        verifiedChecks += "PtsIndexCodec"
    }

    @Test
    fun projectStoreAtomicPolicyReplacesTargetAndRollsBack() {
        val dir = scratch("project")
        val target = File(dir, "project.kinetix").apply { writeText("old") }
        val source = File(dir, "project.pending").apply { writeText("new") }
        ProjectStoreAtomicPolicy.replaceWithBackup(source, target)
        assertEquals("new", target.readText())
        assertFalse(File(target.path + ".bak").exists())
        val missing = File(dir, "missing.pending")
        assertThrows(IllegalStateException::class.java) { ProjectStoreAtomicPolicy.replaceWithBackup(missing, target) }
        assertEquals("new", target.readText())
        verifiedChecks += "ProjectStoreAtomicPolicy"
    }

    @Test
    fun mattePublishPolicyWritesAtomically() {
        val dest = File(scratch("matte"), "clip.kmat")
        assertEquals(dest.absolutePath, MattePublishPolicy.writeMatteAtomically(dest, byteArrayOf(1, 2, 3)))
        assertAtomicBytes(dest, MattePublishPolicy::writeMatteAtomically)
        verifiedChecks += "MattePublishPolicy"
    }

    @Test
    fun exportSnapshotPublishPolicyWritesAtomically() {
        assertAtomicBytes(
            File(scratch("snapshot"), "run.kproj.bin"),
            ExportSnapshotPublishPolicy::writeSnapshotAtomically,
        )
        verifiedChecks += "ExportSnapshotPublishPolicy"
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120 // 380 MB
        const val EXPECTED_CHECKS = 8
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
