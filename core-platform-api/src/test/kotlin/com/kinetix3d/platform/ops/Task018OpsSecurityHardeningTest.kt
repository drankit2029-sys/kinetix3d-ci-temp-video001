package com.kinetix3d.platform.ops

import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.GpuCodecQuirks
import com.kinetix3d.model.RemoteKillSwitchConfig
import java.io.File
import java.nio.file.Files
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * TASK-018 WS-B: OPS-01..04 hardening. Pure-JVM only: real java.io.File and
 * java.util.zip temp directories, no android.* types.
 */
class Task018OpsSecurityHardeningTest {
    private val primary = newP256KeyPair()
    private val verifier =
        RemoteConfigVerifier(publicKeys = mapOf(PRIMARY_KEY_ID to spkiB64(primary)))

    // ---- helpers ---------------------------------------------------------

    private fun newP256KeyPair(): KeyPair =
        KeyPairGenerator
            .getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()

    private fun spkiB64(keyPair: KeyPair): String = Base64.getEncoder().encodeToString(keyPair.public.encoded)

    private fun payloadJson(
        configVersion: Int = 1,
        expiresAtEpochSec: Long = Long.MAX_VALUE,
        maxHwDecodersOverride: Int? = null,
        includeExpires: Boolean = true,
        minSupportedVersionCode: Int? = null,
    ): String =
        buildString {
            append("{")
            append("\"configVersion\":$configVersion")
            if (includeExpires) append(",\"expiresAtEpochSec\":$expiresAtEpochSec")
            if (maxHwDecodersOverride != null) append(",\"maxHwDecodersOverride\":$maxHwDecodersOverride")
            if (minSupportedVersionCode != null) append(",\"minSupportedVersionCode\":$minSupportedVersionCode")
            append("}")
        }

    private fun envelope(
        payload: String,
        keyId: String = PRIMARY_KEY_ID,
        signingKey: PrivateKey = primary.private,
    ): ByteArray = envelopeForPayloadBytes(payload.toByteArray(Charsets.UTF_8), keyId, signingKey)

    private fun envelopeForPayloadBytes(
        payloadBytes: ByteArray,
        keyId: String = PRIMARY_KEY_ID,
        signingKey: PrivateKey = primary.private,
    ): ByteArray {
        val payloadB64 = Base64.getEncoder().encodeToString(payloadBytes)
        val signature =
            Signature
                .getInstance("SHA256withECDSA")
                .run {
                    initSign(signingKey)
                    update(payloadB64.toByteArray(Charsets.UTF_8))
                    sign()
                }
        val signatureB64 = Base64.getEncoder().encodeToString(signature)
        return """{"keyId":"$keyId","signatureB64":"$signatureB64","payloadB64":"$payloadB64"}"""
            .toByteArray(Charsets.UTF_8)
    }

    private fun withTempDir(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("kinetix-task018-ops").toFile()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun assertRejected(
        result: VerifyResult,
        fragment: String? = null,
    ): VerifyResult.Rejected {
        val rejected = assertIs<VerifyResult.Rejected>(result)
        if (fragment != null) assertTrue(rejected.reason.contains(fragment), rejected.reason)
        return rejected
    }

    private fun buildReport(output: File) {
        DiagnosticReportBuilder.buildZip(
            outputFile = output,
            profile = DeviceCapabilityProfile.tier2Default(),
            quirks = GpuCodecQuirks(),
            remoteConfig = RemoteKillSwitchConfig.DEFAULT,
            renderGuard = null,
            events = emptyList(),
            appVersionName = "1.0.0",
            appVersionCode = 1,
        )
    }

    // ---- OPS-01: RemoteConfigStore --------------------------------------

    @Test
    fun remoteConfigStoreConstructorPerformsNoDiskIo() {
        withTempDir { dir ->
            val file = File(dir, "missing/remote_config.json")
            val store = RemoteConfigStore(file, verifier)
            assertEquals(RemoteKillSwitchConfig.DEFAULT, store.config.value)
            assertFalse(file.parentFile?.exists() ?: false)
        }
    }

    @Test
    fun remoteConfigStoreExpiryResetKeepsPersistedHighWaterVersion() {
        withTempDir { dir ->
            val file = File(dir, "remote_config.json")
            val first = RemoteConfigStore(file, verifier)
            val ingested =
                first.ingestSignedJson(
                    envelope(payloadJson(configVersion = 5, expiresAtEpochSec = 100)),
                    nowEpochSec = 50,
                )
            assertIs<VerifyResult.Valid>(ingested)
            assertEquals(5, first.config.value.configVersion)

            // Expired cached payload: applied config resets, watermark survives.
            file.writeBytes(envelope(payloadJson(configVersion = 5, expiresAtEpochSec = 100)))
            val reloaded = RemoteConfigStore(file, verifier)
            assertEquals(RemoteKillSwitchConfig.DEFAULT, reloaded.loadCached(nowEpochSec = 101))
            assertEquals(RemoteKillSwitchConfig.DEFAULT, reloaded.config.value)

            assertRejected(
                reloaded.ingestSignedJson(envelope(payloadJson(configVersion = 4)), nowEpochSec = 50),
                "rollback",
            )
        }
    }

    @Test
    fun remoteConfigStorePersistFailureRejectsWithoutApplyingConfig() {
        withTempDir { dir ->
            val blocker = File(dir, "blocker")
            blocker.writeText("not a directory")
            val store = RemoteConfigStore(File(blocker, "remote_config.json"), verifier)
            val result = store.ingestSignedJson(envelope(payloadJson(configVersion = 3)), nowEpochSec = 100)
            assertRejected(result, "persistence failed")
            assertEquals(RemoteKillSwitchConfig.DEFAULT, store.config.value)
        }
    }

    @Test
    fun remoteConfigStoreIgnoresLegacyDeterministicTempFile() {
        withTempDir { dir ->
            val file = File(dir, "remote_config.json")
            val legacy = File(dir, "remote_config.json.tmp")
            legacy.writeText("stale")
            val store = RemoteConfigStore(file, verifier)
            assertIs<VerifyResult.Valid>(
                store.ingestSignedJson(envelope(payloadJson(configVersion = 2)), nowEpochSec = 100),
            )
            assertTrue(file.isFile)
            assertEquals("stale", legacy.readText())
            assertEquals(listOf(legacy), dir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") })
        }
    }

    // ---- OPS-02: RemoteConfigVerifier -----------------------------------

    @Test
    fun remoteConfigVerifierRejectsMissingOrNonPositiveExpiry() {
        assertRejected(verifier.verify(envelope(payloadJson(includeExpires = false)), 100), "expiresAtEpochSec")
        assertRejected(verifier.verify(envelope(payloadJson(expiresAtEpochSec = 0)), 100), "expiresAtEpochSec")
        assertRejected(verifier.verify(envelope(payloadJson(expiresAtEpochSec = -5)), 100), "expiresAtEpochSec")
    }

    @Test
    fun remoteConfigVerifierAcceptsExplicitLongMaxExpiry() {
        val result = verifier.verify(envelope(payloadJson(expiresAtEpochSec = Long.MAX_VALUE)), 100)
        assertIs<VerifyResult.Valid>(result)
    }

    @Test
    fun remoteConfigVerifierRejectsOutOfRangeNumericFields() {
        assertRejected(verifier.verify(envelope(payloadJson(maxHwDecodersOverride = 0)), 100), "maxHwDecodersOverride")
        assertRejected(verifier.verify(envelope(payloadJson(maxHwDecodersOverride = -5)), 100), "maxHwDecodersOverride")
        assertIs<VerifyResult.Valid>(verifier.verify(envelope(payloadJson(maxHwDecodersOverride = 1)), 100))
        assertRejected(verifier.verify(envelope(payloadJson(configVersion = -1)), 100), "configVersion")
        assertRejected(
            verifier.verify(envelope(payloadJson(minSupportedVersionCode = 0)), 100),
            "minSupportedVersionCode",
        )
    }

    @Test
    fun remoteConfigVerifierRejectsMalformedUtf8() {
        val malformed = byteArrayOf('{'.code.toByte(), 0xC3.toByte(), 0x28, '}'.code.toByte())
        assertRejected(verifier.verify(malformed, 100), "UTF-8")
        assertRejected(verifier.verify(envelopeForPayloadBytes(malformed), 100), "UTF-8")
    }

    // ---- OPS-03: DiagnosticPiiRedactor ----------------------------------

    @Test
    fun piiRedactorScrubsSpacedAndNonAsciiPaths() {
        val redacted = DiagnosticPiiRedactor.redact("open /storage/emulated/0/My Movies/Кинетикс финал.mp4 now")
        assertFalse(redacted.contains("My Movies"))
        assertFalse(redacted.contains("Кинетикс"))
        assertFalse(redacted.contains("/storage/"))
        assertTrue(redacted.contains("<REDACTED_PATH>"))
        assertTrue(redacted.endsWith(" now"))
    }

    @Test
    fun piiRedactorScrubsExpandedExtensionsAndRoots() {
        val input =
            "/emulated/0/DCIM/shot.heic /emulated/0/Music/song.mp3 /emulated/0/Download/bundle.zip " +
                "/emulated/0/LUT/grade.cube raw.webm voice.m4a pod.aac photo.jpeg anim.webp trailer.webm"
        val redacted = DiagnosticPiiRedactor.redact(input)
        listOf(
            "shot.heic",
            "song.mp3",
            "bundle.zip",
            "grade.cube",
            "raw.webm",
            "voice.m4a",
            "pod.aac",
            "photo.jpeg",
            "anim.webp",
            "trailer.webm",
        ).forEach { assertFalse(redacted.contains(it), "leaked $it") }
        assertFalse(redacted.contains("/emulated/"))
    }

    @Test
    fun piiRedactorScrubsIpv6AndBase64UrlSecrets() {
        val base64Url = "AbCdEf0123456789_-AbCdEf0123456789"
        val redacted = DiagnosticPiiRedactor.redact("peer 2001:db8::1 and fe80::abcd:1 via $base64Url token")
        assertFalse(redacted.contains("2001:db8::1"))
        assertFalse(redacted.contains("fe80::abcd:1"))
        assertFalse(redacted.contains(base64Url))
        assertTrue(redacted.contains("<REDACTED_IP>"))
        assertTrue(redacted.contains("<REDACTED_TOKEN>"))
    }

    @Test
    fun piiRedactorScrubsAuthSchemesAndQuerySecrets() {
        val input =
            "authorization: bearer abc123.def; BASIC dXNlcjpwYXNz; " +
                "GET /v1?token=supersecret&api_key=deadbeef&keep=ok token=spacedsecret"
        val redacted = DiagnosticPiiRedactor.redact(input)
        assertFalse(redacted.contains("abc123.def"))
        assertFalse(redacted.contains("dXNlcjpwYXNz"))
        assertFalse(redacted.contains("supersecret"))
        assertFalse(redacted.contains("deadbeef"))
        assertFalse(redacted.contains("spacedsecret"))
        assertTrue(redacted.contains("?token=<REDACTED_TOKEN>"))
        assertTrue(redacted.contains("&api_key=<REDACTED_TOKEN>"))
        assertTrue(redacted.contains("token=<REDACTED_TOKEN>"))
        assertTrue(redacted.contains("keep=ok"))
    }

    // ---- OPS-04: DiagnosticReportBuilder --------------------------------

    @Test
    fun diagnosticReportBuilderPreservesLegacyTmpAndUsesUniqueTemp() {
        withTempDir { dir ->
            val output = File(dir, "kinetix-diag-1.zip")
            val legacy = File(dir, "kinetix-diag-1.zip.tmp")
            legacy.writeText("stale")
            buildReport(output)
            assertTrue(output.isFile)
            assertEquals("stale", legacy.readText())
            assertEquals(listOf(legacy), dir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") })
            ZipFile(output).use { archive -> assertEquals(5, archive.size()) }
        }
    }

    @Test
    fun diagnosticReportBuilderReplacesExistingOutputAtomically() {
        withTempDir { dir ->
            val output = File(dir, "report.zip")
            output.writeText("previous")
            buildReport(output)
            ZipFile(output).use { archive -> assertEquals(5, archive.size()) }
            assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
        }
    }
}
