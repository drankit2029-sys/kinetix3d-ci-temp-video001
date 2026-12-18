package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.media.WavFileReader
import com.kinetix3d.media.decodeRangeToStereo48k
import com.kinetix3d.model.AudioClipPayload
import com.kinetix3d.model.KinetixOperatorCatalog
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ProjectEditor
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TextClipHelper
import com.kinetix3d.model.TransientMutationManager
import com.kinetix3d.ui.state.StudioPreferencesStore
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.round

@RunWith(AndroidJUnit4::class)
class Task045HardwareSmokeAndroidTest {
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
                val dir = ctx.filesDir.resolve("wave_045_out").apply { mkdirs() }
                dir.resolve("wave_metrics.json").writeText(j.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun ProjectState.withLockedTrack(trackId: String): ProjectState {
        val comp = activeComposition()
        val index = comp.tracks.indexOfFirst { it.trackId == trackId }
        val tracks = comp.tracks.set(index, comp.tracks[index].copy(isLocked = true))
        return copy(compositions = compositions.put(comp.compositionId, comp.copy(tracks = tracks)))
    }

    @Test
    fun linkedGroupLockEnforcementAndTextTrackSkipping() {
        var project = ProjectEditor.detachAudio(demoProjectState(), "Winter Olympics")
        val comp = project.activeComposition()
        val audio = comp.clips.values.first { it.payload == AudioClipPayload && it.linkGroupId != null }
        val keys = comp.clips.keys
        val lowerIds = keys.filter { it != "Winter Olympics" && it != audio.clipId }
        project = lowerIds.fold(project) { acc, id -> ProjectEditor.removeClip(acc, id) }
        val locked = project.withLockedTrack(audio.trackId)
        assertSame(locked, ProjectEditor.splitClip(locked, "Winter Olympics", 4_000_000L))
        assertSame(locked, ProjectEditor.slipClip(locked, "Winter Olympics", 500_000L))
        assertSame(locked, ProjectEditor.moveClip(locked, "Winter Olympics", 1_000_000L))
        assertSame(locked, ProjectEditor.moveClipToTrack(locked, "Winter Olympics", "V2", 1_000_000L))
        assertSame(locked, ProjectEditor.detachAudio(locked, "Winter Olympics"))
        assertSame(locked, ProjectEditor.splitAll(locked, 4_000_000L))
        val targetLocked = project.withLockedTrack("V2")
        assertSame(targetLocked, ProjectEditor.moveClipToTrack(targetLocked, "Winter Olympics", "V2", 0L))
        val allLocked = demoProjectState().withLockedTrack("V1").withLockedTrack("V2")
        val (withText, textClipId) = TextClipHelper.createTextClip(allLocked, 0L)
        val textComp = withText.activeComposition()
        val textTrackId = textComp.clips.getValue(textClipId).trackId
        assertFalse(textComp.trackById(textTrackId)!!.isLocked)
        verifiedChecks += "lock"
    }

    @Test
    fun wavSubchunkRangeAndDataChunkClamp() {
        val samples = shortArrayOf(0, 8192, -8192, 16384, -16384, 32767, -32768, 1000)
        val buf = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { buf.putShort(it) }
        val file = ctx.cacheDir.resolve("wave045_subchunks.wav").apply { writeBytes(wavBytes(buf.array())) }
        val out = WavFileReader.readRange(file, 0L, 0L)!!
        assertEquals(samples.size * 2, out.size).also { verifiedChecks += "wav_clamp" }
        samples.forEachIndexed { i, sample ->
            assertEquals(sample / 32768f, out[i * 2], 0f)
            assertEquals(sample / 32768f, out[i * 2 + 1], 0f)
        }
    }

    @Test
    fun wav24BitFallsBackWithoutCorruptPcm() {
        val data = ByteArray(24) { (it * 3).toByte() }
        val file = ctx.cacheDir.resolve("wave045_24bit.wav").apply { writeBytes(wavBytes(data, 24)) }
        assertNull(WavFileReader.readRange(file, 0L, 0L))
        val decoded = decodeRangeToStereo48k(file.absolutePath, 0L, 0L, ctx)
        assertTrue(decoded == null || decoded.all { it.isFinite() && it in -1f..1f }).also { verifiedChecks += "wav24" }
    }

    @Test
    fun operatorCatalogTextSchemaAndTransientOverrideRoundTrip() {
        assertEquals(14, KinetixOperatorCatalog.coreV100.size)
        assertEquals("kinetix.text2d", TextClipHelper.TEXT2D_SCHEMA_ID)
        val manager = TransientMutationManager()
        manager.set(OverrideKey("node-1", "fontSizeSp"), 42f)
        assertEquals(42f, manager.valueOf(OverrideKey("node-1", "fontSizeSp")))
        manager.clearTarget("node-1")
        assertNull(manager.valueOf(OverrideKey("node-1", "fontSizeSp"))).also { verifiedChecks += "operator_catalog" }
        runBlocking {
            val prefs = ctx.getSharedPreferences("wave045_hw_${System.nanoTime()}", 0)
            val store = StudioPreferencesStore.create(prefs)
            store.setLargeTouchTargets(true)
            assertTrue(store.loadLargeTouchTargets()).also { verifiedChecks += "large_touch_prefs" }
        }
    }

    private fun wavBytes(
        data: ByteArray,
        bits: Int = 16,
    ): ByteArray {
        val total = 12 + 12 + 24 + 8 + data.size + 12
        val out = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray(Charsets.US_ASCII))
        out.putInt(total - 8)
        out.put("WAVE".toByteArray(Charsets.US_ASCII))
        out.put("JUNK".toByteArray(Charsets.US_ASCII))
        out.putInt(3)
        out.put(byteArrayOf(1, 2, 3, 0))
        out.put("fmt ".toByteArray(Charsets.US_ASCII))
        out.putInt(16)
        out.put(byteArrayOf(1, 0, 1, 0, 0x80.toByte(), 0xBB.toByte(), 0, 0, 0, 0x77, 1, 0, 2, 0, bits.toByte(), 0))
        out.put("data".toByteArray(Charsets.US_ASCII))
        out.putInt(data.size)
        out.put(data)
        out.put("LIST".toByteArray(Charsets.US_ASCII))
        out.putInt(4)
        out.put("INFO".toByteArray(Charsets.US_ASCII))
        return out.array()
    }

    private companion object {
        private var pss = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
