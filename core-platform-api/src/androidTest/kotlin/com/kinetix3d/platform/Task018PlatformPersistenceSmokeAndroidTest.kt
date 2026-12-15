package com.kinetix3d.platform

import android.database.sqlite.SQLiteDatabase
import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.GpuCodecQuirks
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.ProjectMutationCodec
import com.kinetix3d.model.ProjectReducer
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.RemoteKillSwitchConfig
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.platform.ops.DiagnosticPiiRedactor
import com.kinetix3d.platform.ops.DiagnosticReportBuilder
import com.kinetix3d.platform.ops.PRIMARY_KEY_ID
import com.kinetix3d.platform.ops.RemoteConfigStore
import com.kinetix3d.platform.ops.RemoteConfigVerifier
import com.kinetix3d.platform.ops.VerifyResult
import com.kinetix3d.platform.project.FileArchiveStreamSource
import com.kinetix3d.platform.project.PortableProjectArchive
import com.kinetix3d.platform.project.ProjectStore
import com.kinetix3d.platform.wal.AndroidWalJournal
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.zip.ZipFile

/**
 * TASK-018 WS-D on-device smoke: real Android SQLite WAL, [ProjectStore] crash
 * replay, [PortableProjectArchive] file/stream round trips, signed
 * [RemoteConfigStore] ingest/expiry/rollback, and PII-redacted
 * [DiagnosticReportBuilder]. Metrics land in
 * `files/task018_out/task018_metrics.json` for the host-side AVD/burst gates.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class Task018PlatformPersistenceSmokeAndroidTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val settings = CompSettings(width = 1920, height = 1080, fps = 30.0)

    @After
    fun emitMetrics() {
        peakPssKb = maxOf(peakPssKb, Debug.getPss().toLong())
        val outDir = File(context.filesDir, "task018_out").apply { mkdirs() }
        val fields =
            linkedMapOf<String, Any>(
                "wal_journal_mode" to walJournalMode,
                "wal_records_replayed" to walRecordsReplayed,
                "project_roundtrip_ok" to projectRoundtripOk,
                "project_recovered_out_us" to projectRecoveredOutUs,
                "archive_media_bytes" to archiveMediaBytes,
                "archive_stream_roundtrip_ok" to archiveStreamRoundtripOk,
                "remote_config_version" to remoteConfigVersion,
                "remote_config_expired_reset" to remoteConfigExpiredReset,
                "pii_path_redacted" to piiPathRedacted,
                "pii_email_redacted" to piiEmailRedacted,
                "report_zip_entries" to reportZipEntries,
                "peak_pss_kb" to peakPssKb,
            )
        val json =
            fields.entries.joinToString(",\n", prefix = "{\n", postfix = "\n}") { (key, value) ->
                val text = value.toString().replace("\\", "\\\\").replace("\"", "\\\"")
                val rendered = if (value is String) "\"$text\"" else text
                "  \"$key\": $rendered"
            }
        File(outDir, "task018_metrics.json").writeText(json + "\n")
        val smoke =
            linkedMapOf(
                "wal_ok" to walJournalMode.equals("wal", ignoreCase = true),
                "project_store_ok" to projectRoundtripOk,
                "archive_ok" to archiveStreamRoundtripOk,
                "remote_config_ok" to (remoteConfigVersion == 7 && remoteConfigExpiredReset),
                "diagnostic_zip_ok" to (reportZipEntries == 5),
                "peak_pss_kb" to peakPssKb,
            )
        val smokeJson = smoke.entries.joinToString(",", "{", "}") { "\"${it.key}\":${it.value}" }
        Log.i("TASK018_SMOKE", "TASK018_SMOKE_METRICS $smokeJson")
    }

    @Test
    fun s1_real_android_sqlite_wal_append_checkpoint_reopen() =
        runBlocking {
            File(context.filesDir, "wal").deleteRecursively()
            val clip = ClipNode(clipId = "clip-1", trackId = "V1", timelineInUs = 0L, timelineOutUs = 1_000_000L)
            var seq1 = 0L
            var seq2 = 0L
            val first = AndroidWalJournal(context, "task018-wal")
            try {
                seq1 = first.append(ProjectMutationCodec.updateClip("main", clip))
                seq2 = first.append(ProjectMutationCodec.updateClip("main", clip.copy(timelineOutUs = 2_000_000L)))
                assertTrue("sequence ids must increase: $seq1 -> $seq2", seq2 > seq1)
                first.markApplied(seq1)
                first.checkpoint(keepLast = 1)
                assertEquals(seq1, first.lastAppliedSeq())
                val survivors = first.readRecordsFrom(0)
                assertEquals("checkpoint must keep the newest row", 1, survivors.size)
                assertEquals(seq2, survivors.single().seqId)
            } finally {
                first.close()
            }
            val reopened = AndroidWalJournal(context, "task018-wal")
            try {
                val persisted = reopened.readRecordsFrom(0)
                walRecordsReplayed = persisted.size
                assertEquals(seq2, persisted.single().seqId)
                assertEquals(seq2 + 1L, reopened.append(ProjectMutationCodec.updateClip("main", clip)))
            } finally {
                reopened.close()
            }
            val walDir = File(context.filesDir, "wal")
            val dbFile = walDir.listFiles().orEmpty().first { it.isFile && it.name.endsWith(".db") }
            val db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            try {
                walJournalMode =
                    db.rawQuery("PRAGMA journal_mode", null).use { c ->
                        if (c.moveToFirst()) c.getString(0) else "?"
                    }
            } finally {
                db.close()
            }
            assertEquals("wal", walJournalMode.lowercase())
        }

    @Test
    fun s2_project_store_replays_unapplied_wal_after_crash() =
        runBlocking {
            File(context.filesDir, "wal").deleteRecursively()
            val dir = File(context.filesDir, "task018_projects").apply { deleteRecursively() }
            val base = baseState()
            val wal = AndroidWalJournal(context, "task018-store")
            val store = ProjectStore(dir, wal, "smoke")
            try {
                store.save(base)
                val comp = base.activeComposition()
                val updatedClip = comp.clips.getValue("clip-1").copy(timelineOutUs = 1_500_000L)
                val updated = ProjectReducer.apply(base, ProjectMutationCodec.updateClip("main", updatedClip))
                store.recordClipUpdate(updated, updatedClip)
                // Crash between WAL append and snapshot publish: the row stays unapplied.
                wal.append(
                    ProjectMutationCodec.updateClip("main", updatedClip.copy(timelineOutUs = 2_500_000L)),
                )
            } finally {
                store.close()
            }
            val reopened = ProjectStore(dir, AndroidWalJournal(context, "task018-store"), "smoke")
            try {
                val loaded = reopened.load()
                assertNotNull("snapshot missing after recordClipUpdate", loaded)
                val recovered = reopened.recover(loaded!!)
                val recoveredClip = recovered.activeComposition().clips.getValue("clip-1")
                projectRecoveredOutUs = recoveredClip.timelineOutUs
                assertEquals(2_500_000L, projectRecoveredOutUs)
                assertEquals("recover must publish the replayed snapshot", recovered, reopened.load())
                projectRoundtripOk = true
            } finally {
                reopened.close()
            }
        }

    @Test
    fun s3_portable_archive_file_and_stream_roundtrip() {
        val dir = File(context.filesDir, "task018_archive")
        dir.deleteRecursively()
        dir.mkdirs()
        val media = File(dir, "clip.mp4").apply { writeBytes(ByteArray(4096) { (it % 251).toByte() }) }
        val descriptor =
            MediaAssetDescriptor(
                assetId = "asset.1",
                uri = "content://device/original",
                mimeType = "video/mp4",
                sizeBytes = media.length(),
                kind = AssetKind.VIDEO,
                proxyUri = "file:///stale/proxy.mp4",
            )
        val state = baseState().copy(mediaPool = persistentMapOf(descriptor.assetId to descriptor))
        val zip = File(dir, "project.kproj.zip")
        val exported = PortableProjectArchive.exportArchive(state, mapOf(descriptor.assetId to media), zip)
        assertEquals(1, exported.assetCount)
        assertTrue(zip.isFile)
        val imported = PortableProjectArchive.importArchive(zip, File(dir, "imported"))
        val extracted = imported.extractedMediaByAssetId.getValue("asset.1")
        assertTrue("extracted media bytes differ", media.readBytes().contentEquals(extracted.readBytes()))
        archiveMediaBytes = extracted.length()
        val rebound = imported.projectState.mediaPool.getValue("asset.1")
        assertNull("stale proxyUri must be cleared", rebound.proxyUri)
        val streamed = ByteArrayOutputStream()
        val summary =
            PortableProjectArchive.exportArchiveToStream(
                state,
                mapOf("asset.1" to FileArchiveStreamSource(media)),
                streamed,
            )
        assertEquals(1, summary.assetCount)
        val streamImported =
            PortableProjectArchive.importArchiveFromStream(
                ByteArrayInputStream(streamed.toByteArray()),
                File(dir, "imported_stream"),
            )
        archiveStreamRoundtripOk =
            streamImported.extractedMediaByAssetId
                .getValue("asset.1")
                .readBytes()
                .contentEquals(media.readBytes())
        assertTrue("stream import bytes differ", archiveStreamRoundtripOk)
    }

    @Test
    fun s4_remote_config_store_signed_ingest_expiry_and_rollback() {
        val keyPair = newP256KeyPair()
        val verifier = RemoteConfigVerifier(mapOf(PRIMARY_KEY_ID to spkiB64(keyPair)))
        val file = File(context.filesDir, "task018_remote/remote_config.json")
        file.parentFile?.mkdirs()
        file.delete()
        val store = RemoteConfigStore(file, verifier)
        val ingested =
            store.ingestSignedJson(
                envelope(keyPair, payloadJson(configVersion = 7, expiresAtEpochSec = 1_000L)),
                nowEpochSec = 500L,
            )
        assertTrue("expected Valid, got $ingested", ingested is VerifyResult.Valid)
        remoteConfigVersion = store.config.value.configVersion
        assertEquals(7, remoteConfigVersion)
        assertTrue("signed payload not persisted", file.isFile)
        val reloaded = RemoteConfigStore(file, verifier)
        assertEquals(RemoteKillSwitchConfig.DEFAULT, reloaded.loadCached(nowEpochSec = 1_001L))
        remoteConfigExpiredReset = reloaded.config.value == RemoteKillSwitchConfig.DEFAULT
        assertTrue("expired cache must reset the applied config", remoteConfigExpiredReset)
        val rollback =
            reloaded.ingestSignedJson(
                envelope(keyPair, payloadJson(configVersion = 6, expiresAtEpochSec = Long.MAX_VALUE)),
                nowEpochSec = 500L,
            )
        assertTrue("expected rollback rejection, got $rollback", rollback is VerifyResult.Rejected)
    }

    @Test
    fun s5_pii_redaction_and_diagnostic_report_zip() {
        val raw =
            "open /storage/emulated/0/My Movies/Кинетикс финал.mp4 from dev@example.com " +
                "at 10.1.2.3 token=supersecret"
        val redacted = DiagnosticPiiRedactor.redact(raw)
        piiPathRedacted =
            !redacted.contains("My Movies") && !redacted.contains("/storage/") &&
            redacted.contains("<REDACTED_PATH>")
        piiEmailRedacted = !redacted.contains("dev@example.com") && redacted.contains("<REDACTED_EMAIL>")
        assertTrue("spaced/non-ASCII path leaked: $redacted", piiPathRedacted)
        assertTrue("e-mail leaked: $redacted", piiEmailRedacted)
        assertFalse("IPv4 leaked: $redacted", redacted.contains("10.1.2.3"))
        assertFalse("query secret leaked: $redacted", redacted.contains("supersecret"))
        val diagDir = File(context.filesDir, "task018_diag").apply { mkdirs() }
        val out = File(diagDir, "kinetix-diag-smoke.zip").apply { delete() }
        DiagnosticReportBuilder.buildZip(
            outputFile = out,
            profile = DeviceCapabilityProfile.tier2Default(),
            quirks = GpuCodecQuirks(),
            remoteConfig = RemoteKillSwitchConfig.DEFAULT,
            renderGuard = null,
            events = emptyList(),
            appVersionName = "1.0.0",
            appVersionCode = 1,
        )
        ZipFile(out).use { reportZipEntries = it.size() }
        assertEquals(5, reportZipEntries)
        assertTrue(
            "temp file leaked",
            out.parentFile
                .listFiles()
                .orEmpty()
                .none { it.name.endsWith(".tmp") },
        )
    }

    @Test
    fun s6_project_store_rejects_path_traversal_id() =
        runBlocking {
            val wal = AndroidWalJournal(context, "task018-invalid")
            try {
                var rejected = false
                try {
                    ProjectStore(File(context.filesDir, "task018_invalid"), wal, "../evil")
                } catch (_: IllegalArgumentException) {
                    rejected = true
                }
                assertTrue("path-traversal projectId must be rejected", rejected)
            } finally {
                wal.close()
            }
        }

    private fun baseState(): ProjectState {
        val clip = ClipNode(clipId = "clip-1", trackId = "V1", timelineInUs = 0L, timelineOutUs = 2_000_000L)
        val composition =
            CompositionGraph(
                compositionId = "main",
                name = "Main",
                settings = settings,
                clips = persistentMapOf(clip.clipId to clip),
                tracks = persistentListOf(TrackNode("V1", TrackType.VIDEO)),
            )
        return ProjectState(
            projectId = "smoke",
            settings = settings,
            compositions = persistentMapOf("main" to composition),
            activeCompId = "main",
        )
    }

    private fun newP256KeyPair(): KeyPair =
        KeyPairGenerator
            .getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()

    private fun spkiB64(keyPair: KeyPair): String = Base64.getEncoder().encodeToString(keyPair.public.encoded)

    private fun payloadJson(
        configVersion: Int,
        expiresAtEpochSec: Long,
    ): String = "{\"configVersion\":$configVersion,\"expiresAtEpochSec\":$expiresAtEpochSec}"

    private fun envelope(
        keyPair: KeyPair,
        payload: String,
    ): ByteArray {
        val payloadB64 = Base64.getEncoder().encodeToString(payload.toByteArray(Charsets.UTF_8))
        val signature =
            Signature
                .getInstance("SHA256withECDSA")
                .run {
                    initSign(keyPair.private as PrivateKey)
                    update(payloadB64.toByteArray(Charsets.UTF_8))
                    sign()
                }
        val signatureB64 = Base64.getEncoder().encodeToString(signature)
        return """{"keyId":"$PRIMARY_KEY_ID","signatureB64":"$signatureB64","payloadB64":"$payloadB64"}"""
            .toByteArray(Charsets.UTF_8)
    }

    private companion object {
        private var walJournalMode = "unknown"
        private var walRecordsReplayed = 0
        private var projectRoundtripOk = false
        private var projectRecoveredOutUs = 0L
        private var archiveMediaBytes = 0L
        private var archiveStreamRoundtripOk = false
        private var remoteConfigVersion = 0
        private var remoteConfigExpiredReset = false
        private var piiPathRedacted = false
        private var piiEmailRedacted = false
        private var reportZipEntries = 0
        private var peakPssKb = 0L
    }
}
