package com.kinetix3d.ui

import com.kinetix3d.ui.sync.AndroidNsdPeerDiscovery
import com.kinetix3d.ui.sync.DiscoveredLanPeer
import com.kinetix3d.ui.sync.MulticastLockHandle
import com.kinetix3d.ui.sync.NsdBackend
import com.kinetix3d.ui.sync.NsdEvents
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.Executor
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** TASK-062B WS-2: AndroidNsdPeerDiscovery lifecycle, filtering and resolve serialization. */
class AndroidNsdPeerDiscoveryTest {
    private class FakeNsdBackend(
        private val failDiscovery: Boolean = false,
        private val log: MutableList<String> = mutableListOf(),
    ) : NsdBackend {
        var events: NsdEvents? = null
        var serviceType: String? = null
        val infoEvents = linkedMapOf<String, NsdEvents>()
        val unregistered = mutableListOf<String>()
        val resolves = mutableListOf<String>()
        val pendingResolves = mutableListOf<(InetAddress, Int) -> Unit>()
        var resolveInFlight = 0
        var maxResolveInFlight = 0

        override fun bind(events: NsdEvents) {
            this.events = events
        }

        override fun discoverServices(serviceType: String) {
            if (failDiscovery) error("NSD unavailable")
            log += "nsd.discover"
            this.serviceType = serviceType
        }

        override fun registerServiceInfoCallback(serviceName: String) {
            infoEvents[serviceName] = events ?: error("bind must run first")
        }

        override fun unregisterServiceInfoCallback(serviceName: String) {
            unregistered += serviceName
            infoEvents.remove(serviceName)
        }

        override fun resolveService(serviceName: String) {
            resolves += serviceName
            resolveInFlight++
            maxResolveInFlight = maxOf(maxResolveInFlight, resolveInFlight)
            pendingResolves += { host, port ->
                resolveInFlight--
                events?.onServiceInfo(serviceName, listOf(host), port)
            }
        }
    }

    private class FakeMulticastLock(
        private val log: MutableList<String>? = null,
    ) : MulticastLockHandle {
        var acquires = 0
        var releases = 0
        private var held = false

        override fun acquire() {
            acquires++
            held = true
            log?.add("lock.acquire")
        }

        override fun release() {
            releases++
            held = false
            log?.add("lock.release")
        }

        override val isHeld: Boolean get() = held
    }

    private fun discovery(
        backend: FakeNsdBackend = FakeNsdBackend(),
        lock: FakeMulticastLock = FakeMulticastLock(),
        sdkInt: Int = 34,
        changes: MutableList<List<DiscoveredLanPeer>> = mutableListOf(),
        errors: MutableList<String> = mutableListOf(),
    ): AndroidNsdPeerDiscovery =
        AndroidNsdPeerDiscovery(
            backend,
            lock,
            sdkInt,
            Executor { it.run() },
            { changes += it },
            { reason, _ -> errors += reason },
        )

    private fun serviceInfo(
        backend: FakeNsdBackend,
        name: String,
        host: String,
        port: Int,
    ) {
        backend.events!!.onServiceFound(name)
        backend.infoEvents.getValue(name).onServiceInfo(name, listOf(InetAddress.getByName(host)), port)
    }

    @Test
    fun `start discovery acquires the multicast lock first`() {
        val log = mutableListOf<String>()
        val backend = FakeNsdBackend(log = log)
        val lock = FakeMulticastLock(log)
        val discovery = discovery(backend = backend, lock = lock)
        discovery.startDiscovery()
        assertEquals(listOf("lock.acquire", "nsd.discover"), log)
        assertEquals(AndroidNsdPeerDiscovery.SERVICE_TYPE, backend.serviceType)
        discovery.close()
    }

    @Test
    fun `stop and double close release the lock once`() {
        val lock = FakeMulticastLock()
        val discovery = discovery(lock = lock)
        discovery.startDiscovery()
        discovery.stopDiscovery()
        discovery.close()
        discovery.close()
        assertEquals(1, lock.acquires)
        assertEquals(1, lock.releases)
        assertFalse(lock.isHeld)
    }

    @Test
    fun `start failure releases the lock and reports`() {
        val errors = mutableListOf<String>()
        val lock = FakeMulticastLock()
        val discovery = discovery(backend = FakeNsdBackend(failDiscovery = true), lock = lock, errors = errors)
        discovery.startDiscovery()
        assertEquals(1, lock.acquires)
        assertEquals(1, lock.releases)
        assertTrue(errors.single().contains("failed to start"))
        discovery.close()
    }

    @Test
    fun `api34 registers callbacks and picks the first allowed address`() {
        val backend = FakeNsdBackend()
        val changes = mutableListOf<List<DiscoveredLanPeer>>()
        val discovery = discovery(backend = backend, changes = changes)
        discovery.startDiscovery()
        serviceInfo(backend, "Studio Peer", "192.168.1.7", 4747)
        val peer = changes.last().single()
        assertEquals("192.168.1.7", peer.host.hostAddress)
        assertEquals(4747, peer.port)
        discovery.stopDiscovery()
        assertTrue("Studio Peer" in backend.unregistered)
        discovery.close()
    }

    @Test
    fun `api34 skips public addresses and picks an rfc1918 fallback`() {
        val backend = FakeNsdBackend()
        val changes = mutableListOf<List<DiscoveredLanPeer>>()
        val discovery = discovery(backend = backend, changes = changes)
        discovery.startDiscovery()
        backend.events!!.onServiceFound("mixed-peer")
        backend.infoEvents
            .getValue("mixed-peer")
            .onServiceInfo(
                "mixed-peer",
                listOf(InetAddress.getByName("8.8.8.8"), InetAddress.getByName("10.1.2.3")),
                5000,
            )
        val peer = changes.last().single()
        assertEquals("10.1.2.3", peer.host.hostAddress)
        discovery.close()
    }

    @Test
    fun `legacy resolve queue keeps a single resolve in flight`() {
        val backend = FakeNsdBackend()
        val discovery = discovery(backend = backend, sdkInt = 26)
        discovery.startDiscovery()
        backend.events!!.onServiceFound("peer-a")
        backend.events!!.onServiceFound("peer-b")
        assertEquals(listOf("peer-a"), backend.resolves)
        assertEquals(1, backend.maxResolveInFlight)
        backend.pendingResolves.removeFirst().invoke(InetAddress.getByName("192.168.0.2"), 4000)
        assertEquals(listOf("peer-a", "peer-b"), backend.resolves)
        backend.pendingResolves.removeFirst().invoke(InetAddress.getByName("192.168.0.3"), 4001)
        assertEquals(1, backend.maxResolveInFlight)
        discovery.close()
    }

    @Test
    fun `public address peers are filtered out`() {
        val backend = FakeNsdBackend()
        val changes = mutableListOf<List<DiscoveredLanPeer>>()
        val errors = mutableListOf<String>()
        val discovery = discovery(backend = backend, changes = changes, errors = errors)
        discovery.startDiscovery()
        serviceInfo(backend, "public-peer", "8.8.8.8", 1234)
        assertTrue(changes.isEmpty())
        assertTrue(errors.isNotEmpty())
        discovery.close()
    }

    @Test
    fun `valid peer maps to a LAN Wi-Fi peer summary`() {
        val backend = FakeNsdBackend()
        val changes = mutableListOf<List<DiscoveredLanPeer>>()
        val discovery = discovery(backend = backend, changes = changes)
        discovery.startDiscovery()
        serviceInfo(backend, "lan-peer", "192.168.1.9", 6000)
        val summary = changes.last().single().toPeerSummary()
        assertEquals("LAN Wi-Fi", summary.transportLabel)
        assertEquals("lan-peer", summary.peerId)
        discovery.close()
    }

    @Test
    fun `service lost removes the peer and notifies`() {
        val backend = FakeNsdBackend()
        val changes = mutableListOf<List<DiscoveredLanPeer>>()
        val discovery = discovery(backend = backend, changes = changes)
        discovery.startDiscovery()
        serviceInfo(backend, "lan-peer", "192.168.1.9", 6000)
        assertEquals(1, changes.size)
        backend.events!!.onServiceLost("lan-peer")
        assertTrue(changes.last().isEmpty())
        assertEquals(2, changes.size)
        discovery.close()
    }

    @Test
    fun `discovered peer count respects the cap`() {
        val backend = FakeNsdBackend()
        val changes = mutableListOf<List<DiscoveredLanPeer>>()
        val discovery = discovery(backend = backend, changes = changes)
        discovery.startDiscovery()
        repeat(AndroidNsdPeerDiscovery.MAX_DISCOVERED_PEERS + 6) { index ->
            serviceInfo(backend, "peer-$index", "192.168.1.5", 7000 + index)
        }
        assertEquals(AndroidNsdPeerDiscovery.MAX_DISCOVERED_PEERS, changes.last().size)
        discovery.close()
    }
}
