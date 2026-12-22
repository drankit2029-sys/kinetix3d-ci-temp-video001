// Kinetix3D Studio - ui-studio - TASK-062B WS-1: JVM TCP transport tests over real loopback sockets.

package com.kinetix3d.ui

import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.KprojDeltaBundleCodec
import com.kinetix3d.model.LanPeerSyncSession
import com.kinetix3d.model.LanSyncFrame
import com.kinetix3d.model.PeerIdentity
import com.kinetix3d.model.ProjectState
import com.kinetix3d.ui.sync.PeerEndpoint
import com.kinetix3d.ui.sync.TcpPeerSyncTransport
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** TASK-062B WS-1: 16 JUnit 4 JVM tests for [TcpPeerSyncTransport] over real 127.0.0.1 ephemeral ports. */
class TcpPeerSyncTransportTest {
    private val settings = CompSettings(width = 1920, height = 1080, fps = 30.0)
    private val sender = PeerIdentity("peer-sender", "Sender")
    private val receiver = PeerIdentity("peer-receiver", "Receiver")
    private val sessionNonce = "00112233445566778899aabbccddeeff"
    private val challengeNonce = "ffeeddccbbaa99887766554433221100"

    private fun loopback(): InetAddress = InetAddress.getLoopbackAddress()

    private fun newTransport(
        localPeerId: String,
        maxQueuedFramesPerPeer: Int = TcpPeerSyncTransport.DEFAULT_MAX_QUEUED_FRAMES_PER_PEER,
        onFrameError: (remoteLabel: String, cause: Throwable) -> Unit = { _, _ -> },
    ): TcpPeerSyncTransport =
        TcpPeerSyncTransport(
            localPeerId = localPeerId,
            bindHost = loopback(),
            port = 0,
            maxQueuedFramesPerPeer = maxQueuedFramesPerPeer,
            onFrameError = onFrameError,
        )

    private fun payload(
        size: Int,
        seed: Int = 0,
    ): ByteArray = ByteArray(size) { index -> ((index + seed) and 0xFF).toByte() }

    private fun lengthPrefixed(payload: ByteArray): ByteArray =
        byteArrayOf(
            (payload.size and 0xFF).toByte(),
            ((payload.size ushr 8) and 0xFF).toByte(),
            ((payload.size ushr 16) and 0xFF).toByte(),
            ((payload.size ushr 24) and 0xFF).toByte(),
        ) + payload

    private fun writeLengthPrefixed(
        out: OutputStream,
        payload: ByteArray,
    ) {
        out.write(lengthPrefixed(payload))
        out.flush()
    }

    private fun writeRawHeader(
        out: OutputStream,
        length: Int,
    ) {
        val header =
            byteArrayOf(
                (length and 0xFF).toByte(),
                ((length ushr 8) and 0xFF).toByte(),
                ((length ushr 16) and 0xFF).toByte(),
                ((length ushr 24) and 0xFF).toByte(),
            )
        out.write(header)
        out.flush()
    }

    private fun connectRaw(transport: TcpPeerSyncTransport): Socket =
        Socket(loopback(), transport.localPort).apply { soTimeout = SOCKET_TIMEOUT_MS }

    private fun assertPeerClosed(raw: Socket) {
        val next =
            try {
                raw.getInputStream().read()
            } catch (timeout: SocketTimeoutException) {
                throw AssertionError("Peer socket did not close within the timeout", timeout)
            } catch (_: IOException) {
                -1
            }
        assertTrue(next < 0, "Expected closed peer socket, read=$next")
    }

    private fun project(compName: String): ProjectState =
        ProjectState(
            projectId = "task062b",
            settings = settings,
            compositions = persistentMapOf("compA" to CompositionGraph("compA", compName, settings)),
            activeCompId = "compA",
        )

    private fun runTcpSync(
        base: ProjectState,
        target: ProjectState,
        senderCode: String = "123456",
        receiverCode: String = "123456",
    ): Pair<Result<LanSyncFrame.BundleAck>, Result<ByteArray>> =
        runBlocking {
            val delta = KprojDeltaBundleCodec.diff(base, target)
            val wireBytes = KprojDeltaBundleCodec.encode(delta)
            val senderTransport = newTransport(sender.peerId)
            val receiverTransport = newTransport(receiver.peerId)
            try {
                senderTransport.start()
                receiverTransport.start()
                senderTransport.registerPeer(receiver.peerId, PeerEndpoint(loopback(), receiverTransport.localPort))
                receiverTransport.registerPeer(sender.peerId, PeerEndpoint(loopback(), senderTransport.localPort))
                val sendJob =
                    async(Dispatchers.Default) {
                        withTimeout(SESSION_TIMEOUT_MS) {
                            LanPeerSyncSession.sendDeltaBundle(
                                sender = sender,
                                receiver = receiver,
                                pairingCode = senderCode,
                                sessionNonceHex = sessionNonce,
                                baseStateHashHex = delta.baseStateHashHex,
                                targetStateHashHex = delta.targetStateHashHex,
                                wireBytes = wireBytes,
                                transport = senderTransport,
                                transferId = "transfer-1",
                            )
                        }
                    }
                val receiveJob =
                    async(Dispatchers.Default) {
                        withTimeout(SESSION_TIMEOUT_MS) {
                            LanPeerSyncSession.receiveDeltaBundle(
                                receiver = receiver,
                                pairingCode = receiverCode,
                                expectedBaseStateHashHex = delta.baseStateHashHex,
                                transport = receiverTransport,
                                challengeNonceProvider = { challengeNonce },
                            )
                        }
                    }
                sendJob.await() to receiveJob.await()
            } finally {
                senderTransport.close()
                receiverTransport.close()
            }
        }

    @Test
    fun frameLengthPrefixRoundtripLittleEndian() {
        val transport = newTransport("peer-local")
        try {
            runBlocking {
                transport.start()
                val frames = listOf(payload(16, 1), payload(32, 2), payload(24, 3))
                connectRaw(transport).use { raw ->
                    val out = raw.getOutputStream()
                    frames.forEach { frame -> writeLengthPrefixed(out, frame) }
                }
                frames.forEach { frame -> assertContentEquals(frame, transport.receive("peer-local", WAIT_TIMEOUT_MS)) }
            }
        } finally {
            transport.close()
        }
    }

    @Test
    fun endToEndLanSyncSessionRoundtripOverLoopbackTcp() {
        val base = project("Base")
        val target = project("Target")
        val (sendResult, receiveResult) = runTcpSync(base, target)
        assertTrue(sendResult.isSuccess)
        assertTrue(receiveResult.isSuccess)
        val delta = KprojDeltaBundleCodec.decode(receiveResult.getOrThrow()).getOrThrow()
        assertEquals(target, KprojDeltaBundleCodec.applyDelta(base, delta).getOrThrow())
    }

    @Test
    fun wrongPairingCodeRejectedOverTcp() {
        val (sendResult, receiveResult) =
            runTcpSync(
                base = project("Base"),
                target = project("Target"),
                senderCode = "111111",
                receiverCode = "222222",
            )
        assertTrue(sendResult.isFailure)
        assertTrue(receiveResult.isFailure)
    }

    @Test
    fun oversizedFrameHeaderRejectedAndClosesSocket() {
        val errors = LinkedBlockingQueue<Throwable>()
        val transport = newTransport("peer-local") { _, cause -> errors.add(cause) }
        try {
            runBlocking { transport.start() }
            connectRaw(transport).use { raw ->
                writeRawHeader(raw.getOutputStream(), TcpPeerSyncTransport.MAX_FRAME_BYTES + 1)
                val cause = assertNotNull(errors.poll(CALLBACK_WAIT_SECONDS, TimeUnit.SECONDS))
                assertTrue(cause is IOException)
                assertPeerClosed(raw)
            }
        } finally {
            transport.close()
        }
    }

    @Test
    fun undersizedFrameHeaderRejectedAndClosesSocket() {
        val errors = LinkedBlockingQueue<Throwable>()
        val transport = newTransport("peer-local") { _, cause -> errors.add(cause) }
        try {
            runBlocking { transport.start() }
            for (length in listOf(0, TcpPeerSyncTransport.MIN_FRAME_BYTES - 1)) {
                connectRaw(transport).use { raw ->
                    writeRawHeader(raw.getOutputStream(), length)
                    val cause = assertNotNull(errors.poll(CALLBACK_WAIT_SECONDS, TimeUnit.SECONDS))
                    assertEquals("Invalid TCP frame length: $length", cause.message)
                    assertPeerClosed(raw)
                }
            }
        } finally {
            transport.close()
        }
    }

    @Test
    fun truncatedHeaderEofClosesCleanly() {
        val errors = LinkedBlockingQueue<Throwable>()
        val transport = newTransport("peer-local") { _, cause -> errors.add(cause) }
        try {
            runBlocking { transport.start() }
            connectRaw(transport).use { raw ->
                raw.getOutputStream().apply {
                    write(byteArrayOf(0x01, 0x02))
                    flush()
                }
            }
            val cause = assertNotNull(errors.poll(CALLBACK_WAIT_SECONDS, TimeUnit.SECONDS))
            assertTrue(cause is EOFException)
        } finally {
            transport.close()
        }
    }

    @Test
    fun truncatedPayloadEofClosesCleanly() {
        val errors = LinkedBlockingQueue<Throwable>()
        val transport = newTransport("peer-local") { _, cause -> errors.add(cause) }
        try {
            runBlocking { transport.start() }
            connectRaw(transport).use { raw ->
                raw.getOutputStream().apply {
                    writeRawHeader(this, 64)
                    write(payload(20, 5))
                    flush()
                }
            }
            val cause = assertNotNull(errors.poll(CALLBACK_WAIT_SECONDS, TimeUnit.SECONDS))
            assertTrue(cause is EOFException)
        } finally {
            transport.close()
        }
    }

    @Test
    fun outboundSendOversizedFrameThrowsIllegalArgument() {
        val transport = newTransport("peer-local")
        try {
            transport.registerPeer("peer-remote", PeerEndpoint(loopback(), 9))
            val oversized = ByteArray(TcpPeerSyncTransport.MAX_FRAME_BYTES + 1)
            val failure =
                assertFailsWith<IllegalArgumentException> {
                    runBlocking { transport.send("peer-remote", oversized) }
                }
            assertTrue(failure.message.orEmpty().contains("Invalid TCP frame size"))
        } finally {
            transport.close()
        }
    }

    @Test
    fun outboundSendPublicIpv4EightEightEightEightRejected() {
        assertPublicIpv4Rejected("8.8.8.8")
    }

    @Test
    fun outboundSendPublicIpv4OneOneOneOneRejected() {
        assertPublicIpv4Rejected("1.1.1.1")
    }

    @Test
    fun receiveTimesOutReturningNull() {
        val transport = newTransport("peer-local")
        try {
            runBlocking { assertNull(transport.receive("peer-local", SHORT_TIMEOUT_MS)) }
        } finally {
            transport.close()
        }
    }

    @Test
    fun boundedReceiveQueueRejectsUnboundedGrowth() {
        val queueCap = 3
        val transport = newTransport("peer-local", maxQueuedFramesPerPeer = queueCap)
        try {
            runBlocking {
                transport.start()
                connectRaw(transport).use { raw ->
                    val out = raw.getOutputStream()
                    repeat(queueCap + 3) { index -> writeLengthPrefixed(out, payload(16, index)) }
                    runCatching { raw.getInputStream().readBytes() }
                }
                var drained = 0
                repeat(queueCap) {
                    if (transport.receive("peer-local", WAIT_TIMEOUT_MS) != null) drained += 1
                }
                assertEquals(queueCap, drained)
                assertNull(transport.receive("peer-local", SHORT_TIMEOUT_MS))
            }
        } finally {
            transport.close()
        }
    }

    @Test
    fun partialTcpWritesReassembledCleanly() {
        val transport = newTransport("peer-local")
        try {
            runBlocking {
                transport.start()
                val expected = payload(20, 7)
                connectRaw(transport).use { raw ->
                    val out = raw.getOutputStream()
                    lengthPrefixed(expected).forEach { byte ->
                        out.write(byte.toInt() and 0xFF)
                        out.flush()
                        delay(1L)
                    }
                }
                assertContentEquals(expected, transport.receive("peer-local", WAIT_TIMEOUT_MS))
            }
        } finally {
            transport.close()
        }
    }

    @Test
    fun closeIsIdempotentAndReleasesServerSocket() {
        val transport = newTransport("peer-local")
        runBlocking { transport.start() }
        val port = transport.localPort
        assertTrue(port > 0)
        transport.close()
        transport.close()
        assertFailsWith<IOException> {
            Socket().use { socket -> socket.connect(InetSocketAddress(loopback(), port), 1_000) }
        }
    }

    @Test
    fun sendAfterCloseFailsFast() {
        val transport = newTransport("peer-local")
        try {
            transport.registerPeer("peer-remote", PeerEndpoint(loopback(), 9))
            transport.close()
            assertFailsWith<IOException> {
                runBlocking { transport.send("peer-remote", payload(16)) }
            }
        } finally {
            transport.close()
        }
    }

    @Test
    fun concurrentMultiFrameSequencePreservesOrder() {
        val transport = newTransport("peer-local")
        try {
            runBlocking {
                transport.start()
                val frames = (0 until 12).map { index -> payload(16, index) }
                connectRaw(transport).use { raw ->
                    val out = raw.getOutputStream()
                    frames.forEach { frame -> writeLengthPrefixed(out, frame) }
                }
                frames.forEachIndexed { index, frame ->
                    assertContentEquals(frame, transport.receive("peer-local", WAIT_TIMEOUT_MS), "frame $index")
                }
            }
        } finally {
            transport.close()
        }
    }

    private fun assertPublicIpv4Rejected(literal: String) {
        val transport = newTransport("peer-local")
        try {
            assertFailsWith<SecurityException> {
                transport.registerPeer("peer-remote", PeerEndpoint(InetAddress.getByName(literal), 9_000))
            }
        } finally {
            transport.close()
        }
    }

    companion object {
        private const val SESSION_TIMEOUT_MS = 10_000L
        private const val WAIT_TIMEOUT_MS = 2_000L
        private const val SHORT_TIMEOUT_MS = 150L
        private const val SOCKET_TIMEOUT_MS = 5_000
        private const val CALLBACK_WAIT_SECONDS = 5L
    }
}
