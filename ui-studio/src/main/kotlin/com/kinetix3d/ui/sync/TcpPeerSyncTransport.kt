// Kinetix3D Studio - ui-studio - TASK-062B WS-1: TCP peer sync transport for local Wi-Fi/LAN P2P.

package com.kinetix3d.ui.sync

import com.kinetix3d.model.PeerSyncTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/** TASK-062B WS-1: a validated LAN TCP endpoint for an outbound peer connection. */
data class PeerEndpoint(
    val host: InetAddress,
    val port: Int,
) {
    init {
        LanAddressPolicy.requireAllowedLanAddress(host, "Peer endpoint")
        require(port in 1..65535) { "Invalid peer port: $port" }
    }
}

/**
 * TASK-062B WS-1: [PeerSyncTransport] over length-prefixed TCP sockets for local Wi-Fi/LAN P2P.
 *
 * Every socket address passes [LanAddressPolicy], inbound frames land in a bounded mailbox keyed by
 * [localPeerId] (matching [com.kinetix3d.model.LanPeerSyncSession], whose receive path passes the local
 * peer id), and [close] releases all sockets and streams deterministically.
 *
 * Pairing security: TASK-062's 6-digit PIN + SHA-256 pairing proof is retained as the plug-in wire
 * contract. Exposing sessions on untrusted shared Wi-Fi requires a follow-up SPAKE2 / TLS-PSK
 * upgrade with exponential backoff; this transport only guarantees that peers are on the local LAN.
 */
class TcpPeerSyncTransport(
    val localPeerId: String,
    private val bindHost: InetAddress = InetAddress.getLoopbackAddress(),
    private val port: Int = 0,
    private val acceptTimeoutMs: Int = DEFAULT_SO_TIMEOUT_MS,
    private val soTimeoutMs: Int = DEFAULT_SO_TIMEOUT_MS,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val maxPeers: Int = DEFAULT_MAX_PEERS,
    private val maxQueuedFramesPerPeer: Int = DEFAULT_MAX_QUEUED_FRAMES_PER_PEER,
    private val onFrameError: (remoteLabel: String, cause: Throwable) -> Unit = { _, _ -> },
) : PeerSyncTransport,
    Closeable {
    private val closed = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleLock = Any()
    private var acceptJob: Job? = null
    private val mailboxLock = Any()
    private val inboundMailbox = ArrayDeque<ByteArray>()
    private val inboundLock = Any()
    private val inboundSockets = LinkedHashSet<Socket>()
    private val registryLock = Any()
    private val registeredPeers = LinkedHashMap<String, PeerEndpoint>()
    private val outboundSockets = LinkedHashMap<String, Socket>()
    private val writeLocks = LinkedHashMap<String, Any>()

    init {
        require(localPeerId.isNotBlank()) { "localPeerId must not be blank" }
        require(port in 0..65535) { "Invalid bind port: $port" }
        require(acceptTimeoutMs >= 0 && soTimeoutMs >= 0 && connectTimeoutMs >= 0) {
            "Socket timeouts must be non-negative"
        }
        require(maxPeers > 0) { "maxPeers must be positive: $maxPeers" }
        require(maxQueuedFramesPerPeer > 0) { "maxQueuedFramesPerPeer must be positive: $maxQueuedFramesPerPeer" }
    }

    private val serverSocket: ServerSocket = createServerSocket()

    /** Actual bound server port (resolves ephemeral port 0 to the OS-assigned port). */
    val localPort: Int get() = serverSocket.localPort

    /** Starts the single IO accept loop; idempotent until [close]. */
    suspend fun start() {
        check(!closed.get()) { "TCP peer sync transport is closed" }
        synchronized(lifecycleLock) {
            if (acceptJob == null) acceptJob = scope.launch { acceptLoop() }
        }
    }

    /** Registers an outbound peer endpoint, enforcing [maxPeers] and the LAN address policy. */
    fun registerPeer(
        remotePeerId: String,
        endpoint: PeerEndpoint,
    ) {
        require(remotePeerId.isNotBlank()) { "remotePeerId must not be blank" }
        check(!closed.get()) { "TCP peer sync transport is closed" }
        LanAddressPolicy.requireAllowedLanAddress(endpoint.host, "Peer $remotePeerId")
        synchronized(registryLock) {
            if (remotePeerId !in registeredPeers) {
                check(registeredPeers.size < maxPeers) { "Peer limit reached: $maxPeers" }
            }
            registeredPeers[remotePeerId] = endpoint
            writeLocks.getOrPut(remotePeerId) { Any() }
        }
    }

    /** Removes a peer endpoint and closes its cached outbound socket, if any. */
    fun unregisterPeer(remotePeerId: String) {
        val socket =
            synchronized(registryLock) {
                registeredPeers.remove(remotePeerId)
                writeLocks.remove(remotePeerId)
                outboundSockets.remove(remotePeerId)
            }
        socket?.let { runCatching { it.close() } }
    }

    override suspend fun send(
        toPeerId: String,
        frameBytes: ByteArray,
    ) {
        withContext(Dispatchers.IO) {
            if (closed.get()) throw IOException("TCP peer sync transport is closed")
            require(frameBytes.size in MIN_FRAME_BYTES..MAX_FRAME_BYTES) {
                "Invalid TCP frame size: ${frameBytes.size}"
            }
            val endpoint =
                synchronized(registryLock) { registeredPeers[toPeerId] }
                    ?: throw IllegalArgumentException("Unknown peer: $toPeerId")
            LanAddressPolicy.requireAllowedLanAddress(endpoint.host, "TCP peer $toPeerId")
            val socket = obtainOutboundSocket(toPeerId, endpoint)
            writeFrame(toPeerId, socket, frameBytes)
        }
    }

    override suspend fun receive(
        peerId: String,
        timeoutMs: Long,
    ): ByteArray? =
        withContext(Dispatchers.IO) {
            require(peerId == localPeerId) { "receive() is keyed by local peer id '$localPeerId', got '$peerId'" }
            withTimeoutOrNull(timeoutMs) { awaitInboundFrame() }
        }

    /** Cancels all jobs and closes every server, inbound and outbound socket; idempotent. */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        scope.cancel()
        synchronized(inboundLock) {
            inboundSockets.forEach { socket -> runCatching { socket.close() } }
            inboundSockets.clear()
        }
        val outbound =
            synchronized(registryLock) {
                val sockets = outboundSockets.values.toList()
                outboundSockets.clear()
                registeredPeers.clear()
                writeLocks.clear()
                sockets
            }
        outbound.forEach { socket -> runCatching { socket.close() } }
        runCatching { serverSocket.close() }
        synchronized(mailboxLock) { inboundMailbox.clear() }
    }

    private fun createServerSocket(): ServerSocket =
        ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(LanAddressPolicy.requireAllowedLanAddress(bindHost, "TCP bind host"), port))
            soTimeout = acceptTimeoutMs
        }

    private fun acceptLoop() {
        while (!closed.get()) {
            val socket =
                try {
                    serverSocket.accept()
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (error: IOException) {
                    if (!closed.get()) reportError("accept", error)
                    return
                }
            admitInbound(socket)
        }
    }

    private fun admitInbound(socket: Socket) {
        val label = socket.remoteSocketAddress?.toString() ?: "unknown"
        val admitted =
            runCatching {
                LanAddressPolicy.requireAllowedLanAddress(socket.inetAddress, "Inbound TCP peer")
                socket.tcpNoDelay = true
                socket.soTimeout = soTimeoutMs
                synchronized(inboundLock) {
                    if (closed.get() || inboundSockets.size >= maxPeers) {
                        false
                    } else {
                        inboundSockets.add(socket)
                        true
                    }
                }
            }.getOrElse { error ->
                reportError(label, error)
                false
            }
        if (!admitted) {
            runCatching { socket.close() }
            return
        }
        scope.launch { readInboundFrames(socket) }
    }

    private fun readInboundFrames(socket: Socket) {
        val label = socket.remoteSocketAddress?.toString() ?: "unknown"
        try {
            val input = DataInputStream(socket.getInputStream())
            while (!closed.get()) {
                val header = ByteArray(LENGTH_PREFIX_BYTES)
                if (!readFully(input, header)) return
                val length = decodeLengthPrefix(header)
                if (length !in MIN_FRAME_BYTES..MAX_FRAME_BYTES) {
                    throw IOException("Invalid TCP frame length: $length")
                }
                val payload = ByteArray(length)
                if (!readFully(input, payload)) throw EOFException("Truncated TCP frame payload")
                if (!enqueueInbound(payload)) return
            }
        } catch (error: IOException) {
            if (!closed.get()) reportError(label, error)
        } finally {
            synchronized(inboundLock) { inboundSockets.remove(socket) }
            runCatching { socket.close() }
        }
    }

    private fun readFully(
        input: DataInputStream,
        buffer: ByteArray,
    ): Boolean {
        var offset = 0
        while (offset < buffer.size) {
            if (closed.get()) throw IOException("TCP peer sync transport is closed")
            val read = readSome(input, buffer, offset) ?: continue
            if (read < 0) {
                if (offset == 0) return false
                throw EOFException("Truncated TCP frame")
            }
            offset += read
        }
        return true
    }

    private fun readSome(
        input: DataInputStream,
        buffer: ByteArray,
        offset: Int,
    ): Int? =
        try {
            input.read(buffer, offset, buffer.size - offset)
        } catch (_: SocketTimeoutException) {
            null
        }

    private fun decodeLengthPrefix(header: ByteArray): Int =
        (header[0].toInt() and 0xFF) or
            ((header[1].toInt() and 0xFF) shl 8) or
            ((header[2].toInt() and 0xFF) shl 16) or
            ((header[3].toInt() and 0xFF) shl 24)

    private fun enqueueInbound(frame: ByteArray): Boolean =
        synchronized(mailboxLock) {
            if (closed.get() || inboundMailbox.size >= maxQueuedFramesPerPeer) {
                false
            } else {
                inboundMailbox.addLast(frame)
                true
            }
        }

    private suspend fun awaitInboundFrame(): ByteArray? {
        while (true) {
            synchronized(mailboxLock) { inboundMailbox.removeFirstOrNull() }?.let { return it }
            if (closed.get()) return null
            delay(MAILBOX_POLL_INTERVAL_MS)
        }
    }

    private fun obtainOutboundSocket(
        peerId: String,
        endpoint: PeerEndpoint,
    ): Socket {
        synchronized(registryLock) {
            outboundSockets[peerId]?.let { existing ->
                if (!existing.isClosed) return existing
                outboundSockets.remove(peerId)
                runCatching { existing.close() }
            }
        }
        val socket = Socket()
        try {
            socket.reuseAddress = true
            socket.tcpNoDelay = true
            socket.soTimeout = soTimeoutMs
            socket.connect(InetSocketAddress(endpoint.host, endpoint.port), connectTimeoutMs)
            LanAddressPolicy.requireAllowedLanAddress(socket.inetAddress, "Outbound TCP peer $peerId")
        } catch (error: Throwable) {
            runCatching { socket.close() }
            throw error
        }
        synchronized(registryLock) {
            if (closed.get()) {
                runCatching { socket.close() }
                throw IOException("TCP peer sync transport is closed")
            }
            val existing = outboundSockets[peerId]
            if (existing != null && !existing.isClosed) {
                runCatching { socket.close() }
                return existing
            }
            outboundSockets[peerId] = socket
        }
        return socket
    }

    private fun writeFrame(
        peerId: String,
        socket: Socket,
        frameBytes: ByteArray,
    ) {
        val writeLock = synchronized(registryLock) { writeLocks.getOrPut(peerId) { Any() } }
        synchronized(writeLock) {
            try {
                val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                output.writeByte(frameBytes.size and 0xFF)
                output.writeByte((frameBytes.size ushr 8) and 0xFF)
                output.writeByte((frameBytes.size ushr 16) and 0xFF)
                output.writeByte((frameBytes.size ushr 24) and 0xFF)
                output.write(frameBytes)
                output.flush()
            } catch (error: IOException) {
                synchronized(registryLock) { outboundSockets.remove(peerId) }
                runCatching { socket.close() }
                throw error
            }
        }
    }

    private fun reportError(
        remoteLabel: String,
        cause: Throwable,
    ) {
        runCatching { onFrameError(remoteLabel, cause) }
    }

    companion object {
        const val MIN_FRAME_BYTES: Int = 16
        const val MAX_FRAME_BYTES: Int = com.kinetix3d.model.MAX_FRAME_BYTES
        const val DEFAULT_SO_TIMEOUT_MS: Int = 5_000
        const val DEFAULT_CONNECT_TIMEOUT_MS: Int = 3_000
        const val DEFAULT_MAX_QUEUED_FRAMES_PER_PEER: Int = 64
        const val DEFAULT_MAX_PEERS: Int = 16
        private const val LENGTH_PREFIX_BYTES = 4
        private const val MAILBOX_POLL_INTERVAL_MS = 5L
    }
}
