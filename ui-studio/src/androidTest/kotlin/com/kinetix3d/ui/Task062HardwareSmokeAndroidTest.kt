package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.DeltaDiagnosticCode
import com.kinetix3d.model.DeltaException
import com.kinetix3d.model.KprojDeltaBundleCodec
import com.kinetix3d.model.LanPeerSyncSession
import com.kinetix3d.model.LoopbackFaultConfig
import com.kinetix3d.model.LoopbackPeerSyncTransport
import com.kinetix3d.model.PeerIdentity
import com.kinetix3d.model.ProjectFileCodec
import com.kinetix3d.model.TimelineMarker
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.round

@RunWith(AndroidJUnit4::class)
class Task062HardwareSmokeAndroidTest {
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
                val j = JSONObject().put("status", if (hasFailure || verifiedChecks.size < 4) "FAIL" else "PASS")
                j.put("sdk_int", Build.VERSION.SDK_INT).put("pss_mb", round(pss / 1024.0 * 10.0) / 10.0)
                j.put("verified_checks", JSONArray(verifiedChecks.toList()))
                val dir = ctx.filesDir.resolve("wave_062_out").apply { mkdirs() }
                dir.resolve("wave_metrics.json").writeText(j.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun baseAndTarget(): Pair<com.kinetix3d.model.ProjectState, com.kinetix3d.model.ProjectState> {
        val base = demoProjectState()
        val target =
            base.copy(
                settings = base.settings.copy(fps = 24.0),
                markers = persistentListOf(TimelineMarker("m1", 500_000L, "Beat")),
            )
        return base to target
    }

    private fun deltaCode(result: Result<*>): DeltaDiagnosticCode? =
        ((result.exceptionOrNull() as? DeltaException)?.code)

    @Test
    fun kproj_delta_diff_encode_decode_apply() {
        val (base, target) = baseAndTarget()
        val delta = KprojDeltaBundleCodec.diff(base, target)
        assertTrue(!delta.isNoOp)
        assertTrue(delta.changedEntityCount > 0)
        val wire = KprojDeltaBundleCodec.encode(delta)
        val decoded = KprojDeltaBundleCodec.decode(wire).getOrThrow()
        val applied = KprojDeltaBundleCodec.applyDelta(base, decoded).getOrThrow()
        assertEquals(target, applied)
        assertTrue(wire.size < ProjectFileCodec.encode(target).size)
        verifiedChecks += "kproj_delta_diff_encode_decode_apply"
    }

    @Test
    fun kproj_delta_corruption_and_zip_guard() {
        val (base, target) = baseAndTarget()
        val wire = KprojDeltaBundleCodec.encode(KprojDeltaBundleCodec.diff(base, target))
        val corrupted = wire.copyOf()
        corrupted[corrupted.size - 1] = (corrupted[corrupted.size - 1].toInt() xor 0xFF).toByte()
        assertEquals(DeltaDiagnosticCode.CRC_MISMATCH, deltaCode(KprojDeltaBundleCodec.decode(corrupted)))
        val oversized = ByteArray(KprojDeltaBundleCodec.MAX_DELTA_WIRE_BYTES + 1)
        assertEquals(DeltaDiagnosticCode.SIZE_LIMIT_EXCEEDED, deltaCode(KprojDeltaBundleCodec.decode(oversized)))
        verifiedChecks += "kproj_delta_corruption_and_zip_guard"
    }

    @Test
    fun lan_loopback_sync_with_fault_recovery() {
        val base = demoProjectState()
        val target =
            base.copy(
                markers =
                    persistentListOf(
                        TimelineMarker("big", 250_000L, "abcdefghijklmnopqrstuvwxyz0123456789".repeat(3_100)),
                    ),
            )
        // Uncompressed wire (~110 KB) forces a multi-chunk transfer so the
        // deterministic drop + reversed-order faults actually exercise retries.
        val wire = KprojDeltaBundleCodec.encode(KprojDeltaBundleCodec.diff(base, target), compress = false)
        assertTrue(wire.size > 98_304)
        val baseHash = KprojDeltaBundleCodec.canonicalProjectHashHex(base)
        val targetHash = KprojDeltaBundleCodec.canonicalProjectHashHex(target)
        val transport =
            LoopbackPeerSyncTransport(
                LoopbackFaultConfig(dropEveryNth = 4, reverseChunkOrder = true),
            )
        val sender = PeerIdentity("sender", "Sender")
        val receiver = PeerIdentity("receiver", "Receiver")
        runBlocking {
            val receiving =
                async(Dispatchers.Default) {
                    LanPeerSyncSession.receiveDeltaBundle(
                        receiver = receiver,
                        pairingCode = "123456",
                        expectedBaseStateHashHex = baseHash,
                        transport = transport,
                        challengeNonceProvider = { "ab".repeat(16) },
                    )
                }
            val sent =
                LanPeerSyncSession.sendDeltaBundle(
                    sender = sender,
                    receiver = receiver,
                    pairingCode = "123456",
                    sessionNonceHex = "cd".repeat(16),
                    baseStateHashHex = baseHash,
                    targetStateHashHex = targetHash,
                    wireBytes = wire,
                    transport = transport,
                    transferId = "transfer-1",
                )
            assertTrue(sent.toString(), sent.isSuccess)
            val received = receiving.await()
            assertTrue(received.toString(), received.isSuccess)
            val decoded = KprojDeltaBundleCodec.decode(received.getOrThrow()).getOrThrow()
            assertEquals(target, KprojDeltaBundleCodec.applyDelta(base, decoded).getOrThrow())
        }
        verifiedChecks += "lan_loopback_sync_with_fault_recovery"
    }

    @Test
    fun hw_smoke_pss_within_budget() {
        val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        assertTrue(info.totalPss in 1 until 389120)
        assertTrue(Build.VERSION.SDK_INT >= 26)
        verifiedChecks += "hw_smoke_pss_within_budget"
    }

    private companion object {
        private var pss = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
