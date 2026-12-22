// Kinetix3D Studio - core-model - TASK-062 WS-1: LAN peer pairing, chunked transfer and loopback transport.

package com.kinetix3d.model

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.CRC32

const val PROTOCOL_VERSION: Int = 1
const val MAX_CHUNK_BYTES: Int = 32 * 1024
const val MAX_CHUNKS_PER_TRANSFER: Int = 256
const val MAX_FRAME_BYTES: Int = 40 * 1024
const val PAIRING_CODE_LENGTH: Int = 6
private const val FRAME_HEADER_BYTES = 16
private const val ROLE_CHALLENGE = "CHALLENGE"
private const val ROLE_ACCEPT = "ACCEPT"
private val FRAME_MAGIC = byteArrayOf(0x4B, 0x4C, 0x41, 0x4E)
private val NONCE_HEX_PATTERN = Regex("^(?:[0-9a-f]{2}){16,64}$")
private val HASH_HEX_PATTERN = Regex("^[0-9a-f]{64}$")

@Serializable
data class PeerIdentity(
    val peerId: String,
    val displayName: String,
    val protocolVersion: Int = PROTOCOL_VERSION,
) {
    init {
        require(peerId.isNotBlank() && displayName.isNotBlank()) { "peerId and displayName must not be blank" }
    }
}

@Serializable
sealed interface LanSyncFrame {
    @Serializable
    data class Hello(
        val sender: PeerIdentity,
        val sessionNonceHex: String,
        val baseStateHashHex: String,
    ) : LanSyncFrame

    @Serializable
    data class PairChallenge(
        val responderPeerId: String,
        val challengeNonceHex: String,
        val pairingProofHex: String,
    ) : LanSyncFrame

    @Serializable
    data class PairAccept(
        val sender: PeerIdentity,
        val pairingProofHex: String,
    ) : LanSyncFrame

    @Serializable
    data class PairReject(
        val reason: String,
    ) : LanSyncFrame

    @Serializable
    data class BundleOffer(
        val transferId: String,
        val projectId: String,
        val baseStateHashHex: String,
        val targetStateHashHex: String,
        val totalWireBytes: Int,
        val chunkSizeBytes: Int,
        val totalChunks: Int,
        val bundleSha256Hex: String,
    ) : LanSyncFrame

    @Serializable
    data class ChunkRequest(
        val transferId: String,
        val missingChunkIndices: List<Int>,
    ) : LanSyncFrame

    @Serializable
    data class BundleChunk(
        val transferId: String,
        val chunkIndex: Int,
        val totalChunks: Int,
        val crc32: Int,
        val data: ByteArray,
    ) : LanSyncFrame {
        override fun equals(other: Any?): Boolean =
            other is BundleChunk &&
                transferId == other.transferId &&
                chunkIndex == other.chunkIndex &&
                totalChunks == other.totalChunks &&
                crc32 == other.crc32 &&
                data.contentEquals(other.data)

        override fun hashCode(): Int =
            listOf(transferId, chunkIndex, totalChunks, crc32).hashCode() * 31 + data.contentHashCode()
    }

    @Serializable
    data class BundleAck(
        val transferId: String,
        val receivedChunks: Int,
        val complete: Boolean,
        val verifiedSha256Hex: String? = null,
    ) : LanSyncFrame

    @Serializable
    data class TransferAbort(
        val transferId: String,
        val reason: String,
    ) : LanSyncFrame
}

fun isValidPairingCode(code: String): Boolean = code.length == PAIRING_CODE_LENGTH && code.all { it in '0'..'9' }

fun isValidNonceHex(nonceHex: String): Boolean = NONCE_HEX_PATTERN.matches(nonceHex)

fun computePairingProofHex(
    pairingCode: String,
    sessionNonceHex: String,
    challengeNonceHex: String,
    peerId: String,
    role: String,
): String = computePairingProof(pairingCode, sessionNonceHex, challengeNonceHex, peerId, role).toHex()

fun verifyPairingProof(
    pairingCode: String,
    sessionNonceHex: String,
    challengeNonceHex: String,
    peerId: String,
    role: String,
    candidateProofHex: String,
): Boolean {
    val roleValid = role == ROLE_CHALLENGE || role == ROLE_ACCEPT
    if (!isValidPairingCode(pairingCode) || peerId.isBlank() || !roleValid) return false
    if (!isValidNonceHex(sessionNonceHex) || !isValidNonceHex(challengeNonceHex)) return false
    val candidate = hexToBytesOrNull(candidateProofHex)?.takeIf { it.size == 32 } ?: return false
    val expected = computePairingProof(pairingCode, sessionNonceHex, challengeNonceHex, peerId, role)
    return MessageDigest.isEqual(expected, candidate)
}

fun randomNonceHex(byteLength: Int = 16): String {
    require(byteLength in 16..64) { "Nonce byteLength must be in 16..64: $byteLength" }
    val bytes = ByteArray(byteLength)
    SecureRandom().nextBytes(bytes)
    return bytes.toHex()
}

private fun computePairingProof(
    pairingCode: String,
    sessionNonceHex: String,
    challengeNonceHex: String,
    peerId: String,
    role: String,
): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    listOf("K3D_LAN_PAIR_V1", role, pairingCode, sessionNonceHex, challengeNonceHex, peerId).forEach {
        digest.updateLengthPrefixed(it)
    }
    return digest.digest()
}

private fun MessageDigest.updateLengthPrefixed(field: String) {
    val bytes = field.toByteArray(Charsets.UTF_8)
    val length = ByteBuffer.allocate(Int.SIZE_BYTES).putInt(bytes.size).array()
    update(length)
    update(bytes)
}

fun encodeFrame(frame: LanSyncFrame): ByteArray {
    val payload = ProtoBuf.encodeToByteArray(LanSyncFrame.serializer(), frame)
    require(payload.size <= MAX_FRAME_BYTES - FRAME_HEADER_BYTES) { "LAN frame payload too large" }
    val buffer = ByteBuffer.allocate(FRAME_HEADER_BYTES + payload.size).order(ByteOrder.LITTLE_ENDIAN)
    buffer.put(FRAME_MAGIC)
    buffer.putInt(PROTOCOL_VERSION)
    buffer.putInt(payload.size)
    buffer.putInt(crc32(payload))
    buffer.put(payload)
    return buffer.array()
}

fun decodeFrame(bytes: ByteArray): Result<LanSyncFrame> =
    runCatching {
        require(bytes.size in FRAME_HEADER_BYTES..MAX_FRAME_BYTES) { "LAN frame size out of range" }
        require(bytes.copyOfRange(0, FRAME_MAGIC.size).contentEquals(FRAME_MAGIC)) { "Not a KLAN frame" }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.position(FRAME_MAGIC.size)
        require(buffer.int == PROTOCOL_VERSION) { "Unsupported LAN protocol version" }
        val payloadLength = buffer.int
        require(payloadLength == bytes.size - FRAME_HEADER_BYTES) { "LAN frame payload length mismatch" }
        val expectedCrc = buffer.int
        val payload = bytes.copyOfRange(FRAME_HEADER_BYTES, bytes.size)
        require(crc32(payload) == expectedCrc) { "LAN frame checksum mismatch" }
        ProtoBuf.decodeFromByteArray(LanSyncFrame.serializer(), payload)
    }

fun splitIntoChunks(
    transferId: String,
    wireBytes: ByteArray,
    chunkSizeBytes: Int = MAX_CHUNK_BYTES,
): List<LanSyncFrame.BundleChunk> {
    require(transferId.isNotBlank() && transferId.length in 1..128) { "Invalid transferId" }
    require(wireBytes.size in 1..KprojDeltaBundleCodec.MAX_DELTA_WIRE_BYTES) { "Invalid wire byte count" }
    require(chunkSizeBytes in 1..MAX_CHUNK_BYTES) { "Invalid chunk size: $chunkSizeBytes" }
    val totalChunks = (wireBytes.size + chunkSizeBytes - 1) / chunkSizeBytes
    require(totalChunks <= MAX_CHUNKS_PER_TRANSFER) { "Too many chunks: $totalChunks" }
    return (0 until totalChunks).map { index ->
        val start = index * chunkSizeBytes
        val data = wireBytes.copyOfRange(start, minOf(start + chunkSizeBytes, wireBytes.size))
        LanSyncFrame.BundleChunk(transferId, index, totalChunks, crc32(data), data)
    }
}

class ChunkReassembler(
    val transferId: String,
    val totalWireBytes: Int,
    val totalChunks: Int,
    val expectedSha256Hex: String,
) {
    init {
        require(transferId.isNotBlank() && transferId.length in 1..128) { "Invalid transferId" }
        require(totalWireBytes in 1..KprojDeltaBundleCodec.MAX_DELTA_WIRE_BYTES) { "Invalid totalWireBytes" }
        require(totalChunks in 1..MAX_CHUNKS_PER_TRANSFER) { "Invalid totalChunks" }
        require(HASH_HEX_PATTERN.matches(expectedSha256Hex)) { "Invalid expectedSha256Hex" }
    }

    private val received = LinkedHashMap<Int, ByteArray>()
    private var receivedBytes = 0

    val receivedCount: Int get() = received.size
    val isComplete: Boolean get() = received.size == totalChunks

    fun ingest(chunk: LanSyncFrame.BundleChunk): Boolean {
        if (chunk.transferId != transferId || chunk.chunkIndex !in 0 until totalChunks) return false
        if (chunk.totalChunks != totalChunks) return false
        if (chunk.data.size !in 1..MAX_CHUNK_BYTES || crc32(chunk.data) != chunk.crc32) return false
        if (chunk.chunkIndex in received) return true
        if (chunk.data.size > totalWireBytes - receivedBytes) return false
        received[chunk.chunkIndex] = chunk.data
        receivedBytes += chunk.data.size
        return true
    }

    fun missingChunkIndices(): List<Int> = (0 until totalChunks).filter { it !in received }

    fun assemble(): Result<ByteArray> =
        runCatching {
            check(isComplete) { "Transfer $transferId is incomplete" }
            val assembled = ByteArray(totalWireBytes)
            var offset = 0
            for (index in 0 until totalChunks) {
                val data = received.getValue(index)
                data.copyInto(assembled, offset)
                offset += data.size
            }
            require(offset == totalWireBytes) { "Transfer byte count mismatch" }
            val digest = MessageDigest.getInstance("SHA-256").digest(assembled)
            require(MessageDigest.isEqual(digest, hexToBytesOrNull(expectedSha256Hex))) { "SHA-256 mismatch" }
            assembled
        }
}

interface PeerSyncTransport {
    suspend fun send(
        toPeerId: String,
        frameBytes: ByteArray,
    )

    suspend fun receive(
        peerId: String,
        timeoutMs: Long = 5_000L,
    ): ByteArray?
}

data class LoopbackFaultConfig(
    val dropEveryNth: Int = 0,
    val duplicateEveryNth: Int = 0,
    val corruptCrcEveryNth: Int = 0,
    val reverseChunkOrder: Boolean = false,
)

class LoopbackPeerSyncTransport(
    private val faultConfig: LoopbackFaultConfig = LoopbackFaultConfig(),
) : PeerSyncTransport {
    private val lock = Any()
    private val mailboxes = LinkedHashMap<String, ArrayDeque<ByteArray>>()
    private var deliveryCount = 0
    private val bufferedChunks = LinkedHashMap<Pair<String, String>, MutableList<ByteArray>>()
    private val initialBatchFlushed = HashSet<Pair<String, String>>()

    override suspend fun send(
        toPeerId: String,
        frameBytes: ByteArray,
    ) {
        val chunk = decodeFrame(frameBytes).getOrNull() as? LanSyncFrame.BundleChunk
        synchronized(lock) {
            if (chunk == null) {
                mailboxLocked(toPeerId).addLast(frameBytes.copyOf())
            } else {
                val key = toPeerId to chunk.transferId
                if (faultConfig.reverseChunkOrder && key !in initialBatchFlushed) {
                    bufferedChunks.getOrPut(key) { mutableListOf() }.add(frameBytes.copyOf())
                    if (chunk.chunkIndex == chunk.totalChunks - 1) flushLocked(toPeerId, key)
                } else {
                    deliverChunkLocked(toPeerId, frameBytes)
                }
            }
        }
    }

    override suspend fun receive(
        peerId: String,
        timeoutMs: Long,
    ): ByteArray? =
        withTimeoutOrNull(timeoutMs) {
            var next = takeLocked(peerId)
            while (next == null) {
                delay(5L)
                next = takeLocked(peerId)
            }
            next
        }

    private fun mailboxLocked(peerId: String): ArrayDeque<ByteArray> = mailboxes.getOrPut(peerId) { ArrayDeque() }

    private fun takeLocked(peerId: String): ByteArray? = synchronized(lock) { mailboxes[peerId]?.removeFirstOrNull() }

    private fun flushLocked(
        toPeerId: String,
        key: Pair<String, String>,
    ) {
        initialBatchFlushed.add(key)
        val buffered = bufferedChunks.remove(key).orEmpty()
        for (frame in buffered.asReversed()) deliverChunkLocked(toPeerId, frame)
    }

    private fun deliverChunkLocked(
        toPeerId: String,
        frameBytes: ByteArray,
    ) {
        deliveryCount += 1
        if (faultConfig.dropEveryNth > 0 && deliveryCount % faultConfig.dropEveryNth == 0) return
        val corrupt = faultConfig.corruptCrcEveryNth > 0 && deliveryCount % faultConfig.corruptCrcEveryNth == 0
        mailboxLocked(toPeerId).addLast(if (corrupt) corruptFrame(frameBytes) else frameBytes.copyOf())
        if (faultConfig.duplicateEveryNth > 0 && deliveryCount % faultConfig.duplicateEveryNth == 0) {
            mailboxLocked(toPeerId).addLast(frameBytes.copyOf())
        }
    }

    private fun corruptFrame(frameBytes: ByteArray): ByteArray =
        frameBytes.copyOf().also { it[FRAME_HEADER_BYTES - 1] = (it[FRAME_HEADER_BYTES - 1].toInt() xor 0xFF).toByte() }
}

object LanPeerSyncSession {
    suspend fun sendDeltaBundle(
        sender: PeerIdentity,
        receiver: PeerIdentity,
        pairingCode: String,
        sessionNonceHex: String,
        baseStateHashHex: String,
        targetStateHashHex: String,
        wireBytes: ByteArray,
        transport: PeerSyncTransport,
        transferId: String,
        maxRetries: Int = 3,
    ): Result<LanSyncFrame.BundleAck> {
        val receiverId = receiver.peerId
        if (sender.protocolVersion != PROTOCOL_VERSION) return failed("Bad sender version")
        if (receiver.protocolVersion != PROTOCOL_VERSION) return failed("Bad receiver version")
        val bundle = KprojDeltaBundleCodec.decode(wireBytes).getOrElse { return Result.failure(it) }
        val chunks = splitIntoChunks(transferId, wireBytes)
        val bundleSha = sha256Hex(wireBytes)
        transport.sendFrame(receiverId, LanSyncFrame.Hello(sender, sessionNonceHex, baseStateHashHex))
        val challenge = transport.receiveFrame(sender.peerId) as? LanSyncFrame.PairChallenge ?: return failed("pair")
        val challengeNonce = challenge.challengeNonceHex
        val challengeProof = challenge.pairingProofHex
        val proofValid =
            verifyPairingProof(pairingCode, sessionNonceHex, challengeNonce, receiverId, ROLE_CHALLENGE, challengeProof)
        if (challenge.responderPeerId != receiverId || !isValidNonceHex(challengeNonce) || !proofValid) {
            transport.sendFrame(receiverId, LanSyncFrame.PairReject("Pairing proof failed"))
            return failed("Pairing proof failed")
        }
        val acceptProof =
            computePairingProofHex(pairingCode, sessionNonceHex, challengeNonce, sender.peerId, ROLE_ACCEPT)
        transport.sendFrame(receiverId, LanSyncFrame.PairAccept(sender, acceptProof))
        transport.sendFrame(
            receiverId,
            LanSyncFrame.BundleOffer(
                transferId = transferId,
                projectId = bundle.projectId,
                baseStateHashHex = baseStateHashHex,
                targetStateHashHex = targetStateHashHex,
                totalWireBytes = wireBytes.size,
                chunkSizeBytes = MAX_CHUNK_BYTES,
                totalChunks = chunks.size,
                bundleSha256Hex = bundleSha,
            ),
        )
        chunks.forEach { transport.sendFrame(receiverId, it) }
        while (true) {
            val frame = transport.receiveFrame(sender.peerId) ?: return failed("Transfer timeout")
            if (frame is LanSyncFrame.BundleAck && frame.transferId == transferId) {
                if (!frame.complete || frame.verifiedSha256Hex != bundleSha) return failed("Bad BundleAck")
                return Result.success(frame)
            }
            if (frame is LanSyncFrame.ChunkRequest && frame.transferId == transferId) {
                for (index in frame.missingChunkIndices.filter { it in chunks.indices }) {
                    transport.sendFrame(receiverId, chunks[index])
                }
            }
        }
    }

    suspend fun receiveDeltaBundle(
        receiver: PeerIdentity,
        pairingCode: String,
        expectedBaseStateHashHex: String,
        transport: PeerSyncTransport,
        maxRetries: Int = 3,
        challengeNonceProvider: () -> String = { randomNonceHex() },
    ): Result<ByteArray> {
        if (receiver.protocolVersion != PROTOCOL_VERSION) return failed("Bad receiver version")
        val hello = transport.receiveFrame(receiver.peerId) as? LanSyncFrame.Hello ?: return failed("Hello")
        val senderId = hello.sender.peerId
        if (hello.sender.protocolVersion != PROTOCOL_VERSION) return failed("Bad sender version")
        val challengeNonce = challengeNonceProvider()
        if (!isValidNonceHex(hello.sessionNonceHex) || !isValidNonceHex(challengeNonce)) {
            return failed("Invalid nonce")
        }
        val sessionNonce = hello.sessionNonceHex
        val challengeProof =
            computePairingProofHex(pairingCode, sessionNonce, challengeNonce, receiver.peerId, ROLE_CHALLENGE)
        transport.sendFrame(senderId, LanSyncFrame.PairChallenge(receiver.peerId, challengeNonce, challengeProof))
        val accept = transport.receiveFrame(receiver.peerId) as? LanSyncFrame.PairAccept ?: return failed("Accept")
        if (accept.sender.protocolVersion != PROTOCOL_VERSION) return failed("Bad sender version")
        val peerId = accept.sender.peerId
        val acceptProof = accept.pairingProofHex
        val acceptValid =
            peerId == senderId &&
                verifyPairingProof(pairingCode, sessionNonce, challengeNonce, peerId, ROLE_ACCEPT, acceptProof)
        if (!acceptValid) return failed("Pairing proof failed")
        val offer = transport.receiveFrame(receiver.peerId) as? LanSyncFrame.BundleOffer ?: return failed("Offer")
        val offerError = validateBundleOffer(offer, expectedBaseStateHashHex)
        if (offerError != null) {
            transport.sendFrame(senderId, LanSyncFrame.TransferAbort(offer.transferId, offerError))
            return failed(offerError)
        }
        val reassembler =
            ChunkReassembler(offer.transferId, offer.totalWireBytes, offer.totalChunks, offer.bundleSha256Hex)
        while (true) {
            val frame = transport.receiveFrame(receiver.peerId, 500L)
            if (frame is LanSyncFrame.BundleChunk && frame.transferId == offer.transferId) {
                reassembler.ingest(frame)
                if (reassembler.isComplete) {
                    val assembled = reassembler.assemble().getOrElse { return Result.failure(it) }
                    val received = reassembler.receivedCount
                    val ack = LanSyncFrame.BundleAck(offer.transferId, received, true, sha256Hex(assembled))
                    transport.sendFrame(senderId, ack)
                    return Result.success(assembled)
                }
            }
            if (frame == null) {
                val missing = reassembler.missingChunkIndices()
                transport.sendFrame(senderId, LanSyncFrame.ChunkRequest(offer.transferId, missing))
            }
        }
    }

    /** Returns a human-readable reason when [offer] is inconsistent with the expected base hash, else null. */
    fun validateBundleOffer(
        offer: LanSyncFrame.BundleOffer,
        expectedBaseStateHashHex: String,
    ): String? {
        if (offer.transferId.isBlank() || offer.transferId.length > 128) return "Invalid transferId"
        if (offer.projectId.isBlank()) return "Invalid projectId"
        if (offer.totalWireBytes !in 1..KprojDeltaBundleCodec.MAX_DELTA_WIRE_BYTES) return "Invalid totalWireBytes"
        if (offer.chunkSizeBytes !in 1..MAX_CHUNK_BYTES) return "Invalid chunkSizeBytes"
        if (offer.totalChunks !in 1..MAX_CHUNKS_PER_TRANSFER) return "Invalid totalChunks"
        val expectedChunks = (offer.totalWireBytes + offer.chunkSizeBytes - 1) / offer.chunkSizeBytes
        if (offer.totalChunks != expectedChunks) return "totalChunks does not match byte count"
        if (offer.baseStateHashHex != expectedBaseStateHashHex) return "Base state hash mismatch"
        if (!isValidHashHex(offer.targetStateHashHex)) return "Invalid targetStateHashHex"
        if (!isValidHashHex(offer.bundleSha256Hex)) return "Invalid bundleSha256Hex"
        return null
    }

    private suspend fun PeerSyncTransport.sendFrame(
        toPeerId: String,
        frame: LanSyncFrame,
    ) {
        send(toPeerId, encodeFrame(frame))
    }

    private suspend fun PeerSyncTransport.receiveFrame(
        peerId: String,
        timeoutMs: Long = 5_000L,
    ): LanSyncFrame? = receive(peerId, timeoutMs)?.let { decodeFrame(it).getOrNull() }

    private fun failed(message: String): Result<Nothing> = Result.failure(IllegalArgumentException(message))
}

private fun crc32(payload: ByteArray): Int = CRC32().apply { update(payload) }.value.toInt()

private fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

private fun isValidHashHex(value: String): Boolean = HASH_HEX_PATTERN.matches(value)

private fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

private fun hexToBytesOrNull(hex: String): ByteArray? {
    if (!HASH_HEX_PATTERN.matches(hex)) return null
    return ByteArray(hex.length / 2) { index ->
        ((Character.digit(hex[index * 2], 16) shl 4) or Character.digit(hex[index * 2 + 1], 16)).toByte()
    }
}
