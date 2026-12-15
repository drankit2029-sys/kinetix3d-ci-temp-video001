package com.kinetix3d.studio

import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.AudioClipPayload
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.ClipPayload
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.model.VideoClipPayload
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * TASK-018 WS-C pure-JVM hardening coverage for APP-01..07: export-run
 * generation gate, WAV progress guard, audio solo scoping, deep-link payload
 * validation, reader/preemption isolation counters, shareable-URI resolution
 * and SAF/custom-asset/diagnostics pruning helpers. Zero Robolectric, zero
 * unmocked android.* calls.
 */
class Task018AppHardeningTest {
    private val compSettings = CompSettings(width = 1920, height = 1080, fps = 30.0)

    private fun asset(
        id: String,
        kind: AssetKind,
    ) = MediaAssetDescriptor(
        assetId = id,
        uri = "/media/$id.bin",
        mimeType = if (kind == AssetKind.AUDIO) "audio/mpeg" else "video/mp4",
        sizeBytes = 1024L,
        kind = kind,
        durationUs = 10_000_000L,
    )

    private fun clip(
        id: String,
        trackId: String,
        assetId: String,
        payload: ClipPayload = VideoClipPayload,
    ) = ClipNode(
        clipId = id,
        trackId = trackId,
        timelineInUs = 0L,
        timelineOutUs = 1_000_000L,
        sourceInUs = 0L,
        sourceOutUs = 1_000_000L,
        assetId = assetId,
        payload = payload,
    )

    private fun project(
        clips: List<ClipNode>,
        tracks: List<TrackNode>,
        assets: List<MediaAssetDescriptor>,
    ) = ProjectState(
        projectId = "p1",
        settings = compSettings,
        compositions =
            persistentMapOf(
                "c1" to
                    CompositionGraph(
                        compositionId = "c1",
                        name = "Comp",
                        settings = compSettings,
                        clips = clips.associateBy { it.clipId }.toPersistentMap(),
                        tracks = tracks.toPersistentList(),
                    ),
            ),
        activeCompId = "c1",
        mediaPool = assets.associateBy { it.assetId }.toPersistentMap(),
    )

    // ---------------------------------------------------------------- APP-01

    @Test
    fun `export run gate invalidates prior generation`() {
        val gate = ExportRunGate()
        val first = gate.begin()
        val second = gate.begin()
        assertFalse(gate.isCurrent(first))
        assertTrue(gate.isCurrent(second))
    }

    @Test
    fun `export run gate tracks newest start id`() {
        val gate = ExportRunGate()
        gate.recordStartId(3)
        gate.recordStartId(11)
        assertEquals(11, gate.latestStartId)
    }

    // ---------------------------------------------------------------- APP-02

    @Test
    fun `wav progress guards non positive duration`() {
        assertEquals(0f, computeWavProgress(writtenFrames = 4096, durationUs = 0L))
        assertEquals(0f, computeWavProgress(writtenFrames = 4096, durationUs = -1L))
    }

    @Test
    fun `wav progress computes written fraction`() {
        // 1 s at 48 kHz == 48 000 stereo frames.
        assertEquals(0.5f, computeWavProgress(writtenFrames = 24_000, durationUs = 1_000_000L))
        assertEquals(0.25f, computeWavProgress(writtenFrames = 12_000, durationUs = 1_000_000L))
    }

    @Test
    fun `wav progress caps and never returns infinity`() {
        assertEquals(0.99f, computeWavProgress(writtenFrames = 1_000_000, durationUs = 1_000_000L))
        // 1 us is a non-zero duration but under one frame: must cap, not divide to Infinity.
        assertEquals(0.99f, computeWavProgress(writtenFrames = 1, durationUs = 1L))
    }

    // ---------------------------------------------------------------- APP-03

    @Test
    fun `soloing video track keeps audio tracks audible`() {
        val project =
            project(
                clips =
                    listOf(
                        clip("v1", "V1", "a-v1"),
                        clip("a1", "A1", "a-a1", payload = AudioClipPayload),
                    ),
                tracks =
                    listOf(
                        TrackNode(trackId = "V1", type = TrackType.VIDEO, isSolo = true),
                        TrackNode(trackId = "A1", type = TrackType.AUDIO),
                    ),
                assets = listOf(asset("a-v1", AssetKind.VIDEO), asset("a-a1", AssetKind.AUDIO)),
            )
        val audio = ExportProjectPlanBuilder.audioClipsFromProject(project, "/fallback.mp4", 0L, 1_000_000L)
        assertEquals(listOf("a1"), audio.map { it.clipId })
    }

    @Test
    fun `muted audio track never falls back to source`() {
        val project =
            project(
                clips = listOf(clip("a1", "A1", "a-a1", payload = AudioClipPayload)),
                tracks = listOf(TrackNode(trackId = "A1", type = TrackType.AUDIO, isMuted = true)),
                assets = listOf(asset("a-a1", AssetKind.AUDIO)),
            )
        val audio = ExportProjectPlanBuilder.audioClipsFromProject(project, "/fallback.mp4", 0L, 1_000_000L)
        assertTrue(audio.isEmpty(), "muted project must not un-mute via fallback: $audio")
    }

    // ---------------------------------------------------------------- APP-04

    @Test
    fun `deep link rejects traversal and separators`() {
        val prefix = DeepLinkUriSanitizer.SCHEME_PREFIX
        assertNull(DeepLinkUriSanitizer.sanitize(prefix + "../secret", isLaunchedFromHistory = false))
        assertNull(DeepLinkUriSanitizer.sanitize(prefix + "a/./b", isLaunchedFromHistory = false))
        assertNull(DeepLinkUriSanitizer.sanitize(prefix + "a/..", isLaunchedFromHistory = false))
        assertNull(DeepLinkUriSanitizer.sanitize(prefix + "a\\b", isLaunchedFromHistory = false))
        assertNull(DeepLinkUriSanitizer.sanitize(prefix + "a?b", isLaunchedFromHistory = false))
        assertNull(DeepLinkUriSanitizer.sanitize(prefix + "a#b", isLaunchedFromHistory = false))
    }

    @Test
    fun `deep link rejects whitespace control and blank payloads`() {
        val prefix = DeepLinkUriSanitizer.HTTPS_PREFIX
        assertNull(DeepLinkUriSanitizer.sanitize(prefix + "   ", isLaunchedFromHistory = false))
        assertNull(DeepLinkUriSanitizer.sanitize(prefix + "a b", isLaunchedFromHistory = false))
        assertNull(DeepLinkUriSanitizer.sanitize(prefix + "a\tb", isLaunchedFromHistory = false))
        assertNull(DeepLinkUriSanitizer.sanitize(prefix + "a\u0001b", isLaunchedFromHistory = false))
        assertNull(DeepLinkUriSanitizer.sanitize(prefix + "a\u007Fb", isLaunchedFromHistory = false))
        assertEquals(prefix + "preset-1", DeepLinkUriSanitizer.sanitize(prefix + "preset-1", false))
    }

    // ---------------------------------------------------------------- APP-05

    @Test
    fun `preemption counter stays active until last release`() {
        val counter = ExportPreemptionCounter()
        assertEquals(1, counter.acquire())
        assertEquals(2, counter.acquire())
        assertEquals(1, counter.release())
        assertTrue(counter.isActive())
        assertEquals(0, counter.release())
        assertFalse(counter.isActive())
        assertEquals(0, counter.release())
    }

    @Test
    fun `cached reader replaced only by single export`() {
        assertTrue(shouldReplaceCachedReader(exportsInFlight = 0))
        assertTrue(shouldReplaceCachedReader(exportsInFlight = 1))
        assertFalse(shouldReplaceCachedReader(exportsInFlight = 2))
        val cache = OffscreenReaderCache()
        try {
            val profile = DeviceCapabilityProfile.tier2Default()
            val project = project(emptyList(), emptyList(), emptyList())
            val cached = assertNotNull(cache.readerFor(project, profile, 64, 64))
            assertTrue(cache.isCachedReader(cached))
            cache.exportStarted()
            cache.exportStarted()
            val transient = assertNotNull(cache.readerFor(project.copy(projectId = "p2"), profile, 64, 64))
            assertFalse(cache.isCachedReader(transient), "concurrent export must not tear down the active reader")
            assertTrue(cache.isCachedReader(cached))
            cache.readerFinished(transient)
        } finally {
            cache.shutdown()
        }
    }

    // ---------------------------------------------------------------- APP-06

    @Test
    fun `shareable uri passes content through`() {
        val content = "content://media/external/video/media/42"
        assertEquals(
            content,
            ExportUriHelper.resolveShareableUriString(content) { error("content:// must never be wrapped") },
        )
    }

    @Test
    fun `shareable uri wraps file uri`() {
        val wrapped =
            ExportUriHelper.resolveShareableUriString("file:///tmp/export.mp4") { file ->
                "content://com.kinetix3d.studio.fileprovider/export/${file.name}"
            }
        assertEquals("content://com.kinetix3d.studio.fileprovider/export/export.mp4", wrapped)
    }

    @Test
    fun `shareable uri never falls back to raw file`() {
        assertNull(ExportUriHelper.resolveShareableUriString("file:///tmp/export.mp4") { null })
        assertNull(ExportUriHelper.resolveShareableUriString("file:") { "content://unused" })
    }

    // ---------------------------------------------------------------- APP-07

    @Test
    fun `saf document deleted only when newly created empty`() {
        assertTrue(shouldDeleteSafDocument(preExistingBytes = 0L))
        assertFalse(shouldDeleteSafDocument(preExistingBytes = -1L))
        assertFalse(shouldDeleteSafDocument(preExistingBytes = 1L))
        assertFalse(shouldDeleteSafDocument(preExistingBytes = 4_096L))
    }

    @Test
    fun `custom asset detection uses suffix or resolved extension`() {
        assertTrue(isCustomAssetLiteral("/models/hero.glb", null))
        assertTrue(isCustomAssetLiteral("/luts/teal.cube", null))
        assertFalse(isCustomAssetLiteral("/video/clip.mp4", null))
        assertTrue(isCustomAssetLiteral("content://docs/1234", "glb"))
        assertTrue(isCustomAssetLiteral("content://docs/1234", "CUBE"))
        assertFalse(isCustomAssetLiteral("content://docs/1234", "mp4"))
        assertFalse(isCustomAssetLiteral("content://docs/1234", null))
    }

    @Test
    fun `prune diagnostic zips keeps newest five`() {
        val dir = Files.createTempDirectory("task018-diag").toFile()
        try {
            for (index in 1..8) {
                val zip = File(dir, "kinetix-diag-$index.zip")
                zip.writeText("diag-$index")
                assertTrue(zip.setLastModified(index * 10_000L), "mtime must be settable")
            }
            val unrelated = File(dir, "notes.txt").apply { writeText("keep") }
            pruneOldDiagnosticZips(dir)
            val remaining =
                dir
                    .listFiles()
                    .orEmpty()
                    .filter { it.name.endsWith(".zip") }
                    .map { it.name }
                    .sorted()
            assertEquals(
                listOf(
                    "kinetix-diag-4.zip",
                    "kinetix-diag-5.zip",
                    "kinetix-diag-6.zip",
                    "kinetix-diag-7.zip",
                    "kinetix-diag-8.zip",
                ),
                remaining,
            )
            assertTrue(unrelated.exists(), "non-diagnostic files must never be pruned")
        } finally {
            dir.deleteRecursively()
        }
    }
}
