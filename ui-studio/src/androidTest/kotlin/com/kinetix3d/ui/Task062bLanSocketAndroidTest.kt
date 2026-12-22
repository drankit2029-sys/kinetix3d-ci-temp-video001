package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.KprojDeltaBundleCodec
import com.kinetix3d.model.LanPeerSyncSession
import com.kinetix3d.model.PeerIdentity
import com.kinetix3d.model.TimelineMarker
import com.kinetix3d.ui.sync.AndroidNsdPeerDiscovery
import com.kinetix3d.ui.sync.PeerEndpoint
import com.kinetix3d.ui.sync.TcpPeerSyncTransport
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.net.InetAddress
import kotlin.math.round

@RunWith(AndroidJUnit4::class)
class Task062bLanSocketAndroidTest {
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
                val dir = ctx.filesDir.resolve("wave_062b_out").apply { mkdirs() }
                dir.resolve("wave_metrics.json").writeText(j.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun loopback_tcp_delta_bundle_end_to_end() {
        val sender = PeerIdentity("sender", "Sender")
        val receiver = PeerIdentity("receiver", "Receiver")
        val senderTransport = TcpPeerSyncTransport(localPeerId = sender.peerId)
        val receiverTransport = TcpPeerSyncTransport(localPeerId = receiver.peerId)
        try {
            runBlocking {
                senderTransport.start()
                receiverTransport.start()
                val loopback = InetAddress.getLoopbackAddress()
                senderTransport.registerPeer(receiver.peerId, PeerEndpoint(loopback, receiverTransport.localPort))
                receiverTransport.registerPeer(sender.peerId, PeerEndpoint(loopback, senderTransport.localPort))
                val base = demoProjectState()
                val target = base.copy(markers = persistentListOf(TimelineMarker("m1", 1_000L, "Beat")))
                val wire = KprojDeltaBundleCodec.encode(KprojDeltaBundleCodec.diff(base, target))
                val baseHash = KprojDeltaBundleCodec.canonicalProjectHashHex(base)
                withTimeout(10_000L) {
                    val receiving =
                        async(Dispatchers.IO) {
                            LanPeerSyncSession.receiveDeltaBundle(
                                receiver = receiver,
                                pairingCode = "123456",
                                expectedBaseStateHashHex = baseHash,
                                transport = receiverTransport,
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
                            targetStateHashHex = KprojDeltaBundleCodec.canonicalProjectHashHex(target),
                            wireBytes = wire,
                            transport = senderTransport,
                            transferId = "transfer-1",
                        )
                    assertTrue(sent.toString(), sent.isSuccess)
                    val received = receiving.await()
                    assertTrue(received.toString(), received.isSuccess)
                    val decoded = KprojDeltaBundleCodec.decode(received.getOrThrow()).getOrThrow()
                    assertEquals(target, KprojDeltaBundleCodec.applyDelta(base, decoded).getOrThrow())
                }
            }
        } finally {
            senderTransport.close()
            receiverTransport.close()
        }
        verifiedChecks += "loopback_tcp_delta_bundle_end_to_end"
    }

    @Test
    fun tcp_rejects_public_ip_and_oversized_frame() {
        val transport = TcpPeerSyncTransport(localPeerId = "guard")
        try {
            runBlocking { transport.start() }
            var rejectedPublic = false
            try {
                transport.registerPeer("evil", PeerEndpoint(InetAddress.getByName("8.8.8.8"), 4444))
            } catch (e: SecurityException) {
                rejectedPublic = true
            }
            assertTrue(rejectedPublic)
            transport.registerPeer("ok", PeerEndpoint(InetAddress.getLoopbackAddress(), 4444))
            var rejectedOversized = false
            try {
                runBlocking { transport.send("ok", ByteArray(TcpPeerSyncTransport.MAX_FRAME_BYTES + 1)) }
            } catch (e: IllegalArgumentException) {
                rejectedOversized = true
            }
            assertTrue(rejectedOversized)
        } finally {
            transport.close()
        }
        verifiedChecks += "tcp_rejects_public_ip_and_oversized_frame"
    }

    @Test
    fun nsd_discovery_lifecycle_and_multicast_lock() {
        val discovery = AndroidNsdPeerDiscovery.create(ctx, onPeersChanged = { })
        try {
            discovery.startDiscovery()
            discovery.stopDiscovery()
            discovery.startAdvertising("smoke-peer", "Smoke Peer", 12345)
            discovery.stopAdvertising()
        } finally {
            discovery.close()
        }
        verifiedChecks += "nsd_discovery_lifecycle_and_multicast_lock"
    }

    @Test
    fun lan_socket_pss_within_budget() {
        val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        assertTrue(info.totalPss in 1 until 389120)
        assertTrue(Build.VERSION.SDK_INT >= 26)
        verifiedChecks += "lan_socket_pss_within_budget"
    }

    private companion object {
        private var pss = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
