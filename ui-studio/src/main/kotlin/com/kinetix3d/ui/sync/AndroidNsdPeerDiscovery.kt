package com.kinetix3d.ui.sync

import android.annotation.SuppressLint
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import java.io.Closeable
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

@Immutable
data class DiscoveredLanPeer(
    val peerId: String,
    val displayName: String,
    val host: InetAddress,
    val port: Int,
    val paired: Boolean = false,
) {
    fun toPeerSummary(): PeerSummary =
        PeerSummary(peerId, displayName, paired, AndroidNsdPeerDiscovery.TRANSPORT_LABEL_LAN_WIFI)
}

internal interface NsdEvents {
    fun onServiceFound(serviceName: String) = Unit

    fun onServiceInfo(
        serviceName: String,
        hostAddresses: List<InetAddress>,
        port: Int,
    ) = Unit

    fun onServiceLost(serviceName: String) = Unit

    fun onFailure(
        reason: String,
        errorCode: Int,
    ) = Unit
}

/** Thin testable seam over the NsdManager calls used by [AndroidNsdPeerDiscovery]. */
internal interface NsdBackend {
    fun bind(events: NsdEvents) = Unit

    fun discoverServices(serviceType: String) = Unit

    fun stopServiceDiscovery() = Unit

    fun registerServiceInfoCallback(serviceName: String) = Unit

    fun unregisterServiceInfoCallback(serviceName: String) = Unit

    fun resolveService(serviceName: String) = Unit

    fun registerService(
        serviceName: String,
        serviceType: String,
        port: Int,
        peerId: String?,
    ) = Unit

    fun unregisterService() = Unit
}

internal interface MulticastLockHandle {
    fun acquire() = Unit

    fun release() = Unit

    val isHeld: Boolean get() = false
}

class AndroidNsdPeerDiscovery internal constructor(
    private val nsdBackend: NsdBackend,
    private val multicastLock: MulticastLockHandle,
    private val sdkInt: Int,
    private val mainExecutor: Executor,
    private val onPeersChanged: (List<DiscoveredLanPeer>) -> Unit,
    private val onError: (reason: String, cause: Throwable?) -> Unit = { _, _ -> },
) : Closeable,
    NsdEvents {
    private val lock = Any()
    private val closed = AtomicBoolean(false)
    private val peers = LinkedHashMap<String, DiscoveredLanPeer>()
    private val activeServices = LinkedHashSet<String>()
    private val activeCallbacks = LinkedHashSet<String>()
    private val queue = ArrayDeque<String>()
    private var inFlight = false
    private var discoveryStarted = false

    fun startDiscovery() {
        synchronized(lock) {
            if (closed.get() || discoveryStarted) return
            discoveryStarted = true
        }
        nsdBackend.bind(this)
        runCatching {
            multicastLock.acquire()
            nsdBackend.discoverServices(SERVICE_TYPE)
        }.onFailure {
            synchronized(lock) { discoveryStarted = false }
            if (multicastLock.isHeld) runCatching { multicastLock.release() }
            onError("NSD discovery failed to start", it)
        }
    }

    fun stopDiscovery() {
        val started = synchronized(lock) { discoveryStarted.also { discoveryStarted = false } }
        if (!started) return
        safeTeardown { nsdBackend.stopServiceDiscovery() }
        unregisterActiveCallbacks()
        if (multicastLock.isHeld) runCatching { multicastLock.release() }
    }

    fun startAdvertising(
        localPeerId: String,
        displayName: String,
        port: Int,
    ) {
        if (closed.get()) return
        if (port !in 1..65535) return onError("Invalid LAN advertising port: $port", null)
        nsdBackend.bind(this)
        nsdBackend.registerService(sanitizeServiceName(displayName), SERVICE_TYPE, port, localPeerId)
    }

    fun stopAdvertising() {
        safeTeardown { nsdBackend.unregisterService() }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        stopDiscovery()
        stopAdvertising()
        if (multicastLock.isHeld) runCatching { multicastLock.release() }
        synchronized(lock) {
            peers.clear()
            queue.clear()
        }
    }

    override fun onServiceFound(serviceName: String) {
        if (closed.get()) return
        if (serviceName.isBlank()) return onError("Ignored NSD service with blank name", null)
        if (!synchronized(lock) { activeServices.add(serviceName) }) return
        if (sdkInt < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return enqueueResolve(serviceName)
        synchronized(lock) { activeCallbacks.add(serviceName) }
        nsdBackend.registerServiceInfoCallback(serviceName)
    }

    override fun onServiceLost(serviceName: String) {
        synchronized(lock) {
            activeServices.remove(serviceName)
            if (activeCallbacks.remove(serviceName)) {
                safeTeardown { nsdBackend.unregisterServiceInfoCallback(serviceName) }
            }
            if (peers.remove(serviceName) != null) publishPeers()
        }
    }

    override fun onServiceInfo(
        serviceName: String,
        hostAddresses: List<InetAddress>,
        port: Int,
    ) {
        if (closed.get() || !synchronized(lock) { serviceName in activeServices }) return
        val allowed =
            hostAddresses.mapNotNull { address ->
                runCatching { LanAddressPolicy.requireAllowedLanAddress(address, "NSD $serviceName") }
                    .onFailure { onError(it.message ?: "Rejected non-LAN address", it) }
                    .getOrNull()
            }
        val host =
            allowed.firstOrNull { it is Inet4Address }
                ?: allowed.firstOrNull { it is Inet6Address && LanAddressPolicy.isIpv6UniqueLocal(it) }
                ?: allowed.firstOrNull {
                    it is Inet6Address && it.isLinkLocalAddress && (it.scopeId != 0 || it.scopedInterface != null)
                }
        if (port !in 1..65535) {
            onError("Skipped $serviceName: invalid port $port", null)
        } else if (host != null) {
            upsertPeer(DiscoveredLanPeer(serviceName, serviceName, host, port))
        }
        if (sdkInt < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) resolveNext()
    }

    override fun onFailure(
        reason: String,
        errorCode: Int,
    ) {
        onError("$reason: $errorCode", null)
        if (sdkInt < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) resolveNext()
    }

    private fun upsertPeer(peer: DiscoveredLanPeer) {
        val stored =
            synchronized(lock) {
                (peer.peerId in peers || peers.size < MAX_DISCOVERED_PEERS).also {
                    if (it) peers[peer.peerId] = peer
                }
            }
        if (!stored) return onError("Ignored ${peer.peerId}: $MAX_DISCOVERED_PEERS peer cap reached", null)
        publishPeers()
    }

    private fun publishPeers() {
        mainExecutor.execute { onPeersChanged(synchronized(lock) { peers.values.toList() }) }
    }

    private fun enqueueResolve(serviceName: String) {
        synchronized(lock) {
            queue.addLast(serviceName)
            if (inFlight) return
            inFlight = true
        }
        resolveNext()
    }

    private fun resolveNext() {
        val serviceName = synchronized(lock) { nextResolve() } ?: return
        nsdBackend.resolveService(serviceName)
    }

    private fun nextResolve(): String? = queue.removeFirstOrNull().also { if (it == null) inFlight = false }

    private fun unregisterActiveCallbacks() {
        val callbacks =
            synchronized(lock) {
                activeServices.clear()
                activeCallbacks.toList().also { activeCallbacks.clear() }
            }
        callbacks.forEach { safeTeardown { nsdBackend.unregisterServiceInfoCallback(it) } }
    }

    private fun safeTeardown(block: () -> Unit) {
        runCatching(block).onFailure {
            if (it !is IllegalArgumentException) onError("NSD teardown failed", it)
        }
    }

    companion object {
        const val SERVICE_TYPE: String = "_kinetix3d._tcp."
        const val MULTICAST_LOCK_TAG: String = "Kinetix3D:LanPeerDiscovery"
        const val TRANSPORT_LABEL_LAN_WIFI: String = "LAN Wi-Fi"
        const val MAX_DISCOVERED_PEERS: Int = 32

        fun create(
            context: Context,
            onPeersChanged: (List<DiscoveredLanPeer>) -> Unit,
            onError: (reason: String, cause: Throwable?) -> Unit = { _, _ -> },
        ): AndroidNsdPeerDiscovery {
            val appContext = context.applicationContext
            val nsdManager = appContext.getSystemService(NsdManager::class.java)
            val wifiManager = appContext.getSystemService(WifiManager::class.java)
            val mainExecutor = ContextCompat.getMainExecutor(appContext)
            if (nsdManager == null || wifiManager == null) onError("NSD or Wi-Fi service unavailable", null)
            return AndroidNsdPeerDiscovery(
                nsdManager?.let { NsdManagerBackend(it, mainExecutor) } ?: NoOpPlatform,
                wifiManager?.let { WifiMulticastLockHandle(it.createMulticastLock(MULTICAST_LOCK_TAG)) }
                    ?: NoOpPlatform,
                Build.VERSION.SDK_INT,
                mainExecutor,
                onPeersChanged,
                onError,
            )
        }
    }
}

private class WifiMulticastLockHandle(
    rawLock: WifiManager.MulticastLock,
) : MulticastLockHandle {
    private val lock = rawLock.also { it.setReferenceCounted(false) }

    override fun acquire() = lock.acquire()

    override fun release() = lock.release()

    override val isHeld: Boolean get() = lock.isHeld
}

private object NoOpPlatform : NsdBackend, MulticastLockHandle

@SuppressLint("NewApi")
private class NsdManagerBackend(
    private val nsdManager: NsdManager,
    private val mainExecutor: Executor,
) : NsdBackend,
    NsdManager.DiscoveryListener {
    private val discovered = mutableMapOf<String, NsdServiceInfo>()
    private val infoCallbacks = mutableMapOf<String, NsdManager.ServiceInfoCallback>()
    private var events: NsdEvents = object : NsdEvents {}

    override fun bind(events: NsdEvents) {
        this.events = events
    }

    override fun discoverServices(serviceType: String) {
        nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, this)
    }

    override fun stopServiceDiscovery() = nsdManager.stopServiceDiscovery(this)

    override fun onDiscoveryStarted(regType: String) = Unit

    override fun onServiceFound(service: NsdServiceInfo) {
        discovered[service.serviceName] = service
        events.onServiceFound(service.serviceName)
    }

    override fun onServiceLost(service: NsdServiceInfo) {
        discovered.remove(service.serviceName)
        events.onServiceLost(service.serviceName)
    }

    override fun onDiscoveryStopped(serviceType: String) = Unit

    override fun onStartDiscoveryFailed(
        serviceType: String,
        errorCode: Int,
    ) = events.onFailure("NSD discovery start failed", errorCode)

    override fun onStopDiscoveryFailed(
        serviceType: String,
        errorCode: Int,
    ) = events.onFailure("NSD discovery stop failed", errorCode)

    override fun registerServiceInfoCallback(serviceName: String) {
        val serviceInfo = discovered[serviceName] ?: return
        val callback =
            object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) =
                    events.onFailure("NSD service info registration failed", errorCode)

                override fun onServiceUpdated(serviceInfo: NsdServiceInfo) =
                    events.onServiceInfo(serviceName, serviceInfo.hostAddresses, serviceInfo.port)

                override fun onServiceLost() = events.onServiceLost(serviceName)

                override fun onServiceInfoCallbackUnregistered() = Unit
            }
        infoCallbacks[serviceName] = callback
        nsdManager.registerServiceInfoCallback(serviceInfo, mainExecutor, callback)
    }

    override fun unregisterServiceInfoCallback(serviceName: String) {
        infoCallbacks.remove(serviceName)?.let { nsdManager.unregisterServiceInfoCallback(it) }
    }

    @Suppress("DEPRECATION")
    override fun resolveService(serviceName: String) {
        val serviceInfo = discovered[serviceName] ?: return
        nsdManager.resolveService(
            serviceInfo,
            object : NsdManager.ResolveListener {
                override fun onResolveFailed(
                    serviceInfo: NsdServiceInfo,
                    errorCode: Int,
                ) = events.onFailure("NSD resolve failed", errorCode)

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val host = serviceInfo.host ?: return events.onFailure("NSD resolve returned no host", 0)
                    events.onServiceInfo(serviceName, listOf(host), serviceInfo.port)
                }
            },
        )
    }

    private var registrationListener: NsdManager.RegistrationListener? = null

    override fun registerService(
        name: String,
        type: String,
        port: Int,
        peerId: String?,
    ) {
        val serviceInfo =
            NsdServiceInfo().apply {
                serviceName = name
                serviceType = type
                this.port = port
                peerId?.let { setAttribute("peerId", truncateUtf8(it, 255).toByteArray(Charsets.UTF_8)) }
            }
        val listener =
            object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) = Unit

                override fun onRegistrationFailed(
                    serviceInfo: NsdServiceInfo,
                    errorCode: Int,
                ) = events.onFailure("NSD registration failed", errorCode)

                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit

                override fun onUnregistrationFailed(
                    serviceInfo: NsdServiceInfo,
                    errorCode: Int,
                ) = events.onFailure("NSD unregistration failed", errorCode)
            }
        registrationListener = listener
        nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    override fun unregisterService() {
        registrationListener?.let { nsdManager.unregisterService(it) }
    }
}

private fun sanitizeServiceName(displayName: String): String =
    truncateUtf8(displayName.trim(), 63).ifEmpty { "Kinetix3D Peer" }

private fun truncateUtf8(
    value: String,
    maxBytes: Int,
): String {
    val bytes = value.toByteArray(Charsets.UTF_8)
    if (bytes.size <= maxBytes) return value
    return String(bytes, 0, maxBytes, Charsets.UTF_8).trimEnd('\uFFFD')
}
