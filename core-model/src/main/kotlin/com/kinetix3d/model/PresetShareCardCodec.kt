/*
 * Kinetix3D Studio — core-model
 * Free viral QR preset share cards. Compact ProtoBuf payload, raw DEFLATE,
 * CRC32 integrity, Base64URL transport, 600-char payload ceiling, 8 KB
 * decompression ceiling. Pure JVM. Zero kotlinx-serialization-json.
 */

package com.kinetix3d.model

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater

/** One compact operator node inside a [PresetShareCardPayload]. */
@Serializable
data class CompactNodeEntry(
    val schemaId: String,
    val modeId: String? = null,
    val params: Map<String, Float> = emptyMap(),
)

/** Shareable preset card payload (ProtoBuf-serializable, compressed, Base64URL-wrapped). */
@Serializable
data class PresetShareCardPayload(
    val version: Int = PresetShareCardCodec.CURRENT_VERSION,
    val title: String,
    val creatorHandle: String,
    val remixedFrom: String? = null,
    val nodes: List<CompactNodeEntry>,
)

@OptIn(ExperimentalSerializationApi::class)
object PresetShareCardCodec {
    /** Current share-card payload version. */
    const val CURRENT_VERSION: Int = 1

    /** Hard ceiling on Base64URL payload length for crisp QR scanning. */
    const val MAX_PAYLOAD_BYTES: Int = 600

    /** 8 KB zip-bomb ceiling on Inflater output. */
    const val MAX_DECOMPRESSED_BYTES: Int = 8192

    /** HTTPS landing-page prefix. */
    const val HTTPS_PREFIX: String = "https://kx3d.app/p/v1/"

    /** App-scheme prefix. */
    const val SCHEME_PREFIX: String = "kinetix3d://p/v1/"

    /** Encoded payload -> Base64URL share payload. */
    fun encodePayload(payload: PresetShareCardPayload): Result<String> =
        runCatching {
            val safePayload = validateAndSanitize(payload)
            val protobuf = ProtoBuf.encodeToByteArray(PresetShareCardPayload.serializer(), safePayload)
            val crc32 = crc32(protobuf)
            val compressed = deflateBestCompression(protobuf)
            val envelope = ByteArray(1 + 4 + compressed.size)
            envelope[0] = CURRENT_VERSION.toByte()
            writeIntLe(envelope, 1, crc32)
            compressed.copyInto(envelope, 5)
            val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(envelope)
            require(encoded.length <= MAX_PAYLOAD_BYTES) {
                "Encoded share payload exceeds $MAX_PAYLOAD_BYTES bytes (${encoded.length})"
            }
            encoded
        }

    /** [encodePayload] prefixed with [HTTPS_PREFIX] or [SCHEME_PREFIX]. */
    fun encodeUrl(
        payload: PresetShareCardPayload,
        useAppScheme: Boolean = false,
    ): Result<String> =
        encodePayload(payload).map { encoded ->
            (if (useAppScheme) SCHEME_PREFIX else HTTPS_PREFIX) + encoded
        }

    /** Strip share prefixes, verify envelope + CRC32 + size ceilings, decode ProtoBuf. */
    fun decode(urlOrPayload: String): Result<PresetShareCardPayload> =
        runCatching {
            val trimmed = urlOrPayload.trim()
            require(trimmed.isNotBlank()) { "Share payload is blank" }
            val payloadB64 =
                when {
                    trimmed.startsWith(HTTPS_PREFIX) -> trimmed.removePrefix(HTTPS_PREFIX)
                    trimmed.startsWith(SCHEME_PREFIX) -> trimmed.removePrefix(SCHEME_PREFIX)
                    else -> trimmed
                }
            require(payloadB64.isNotBlank()) { "Share payload is blank" }
            require(payloadB64.length <= MAX_PAYLOAD_BYTES) {
                "Share payload exceeds $MAX_PAYLOAD_BYTES bytes (${payloadB64.length})"
            }

            val envelope = Base64.getUrlDecoder().decode(payloadB64)
            require(envelope.size > 5) { "Share payload envelope too short" }
            val version = envelope[0].toInt() and 0xFF
            require(version == CURRENT_VERSION) { "Unsupported share payload version $version" }
            val expectedCrc = readIntLe(envelope, 1)
            val compressed = envelope.copyOfRange(5, envelope.size)

            val protobuf = inflateBounded(compressed, MAX_DECOMPRESSED_BYTES)
            val actualCrc = crc32(protobuf)
            require(actualCrc == expectedCrc) { "Share payload CRC32 checksum mismatch" }

            val decoded = ProtoBuf.decodeFromByteArray(PresetShareCardPayload.serializer(), protobuf)
            validateAndSanitize(decoded)
        }

    /**
     * Build a share card from active operator nodes in [graph], in topological
     * order when acyclic. Group input/output and disabled nodes are skipped.
     * Params are static [ParamChannel.value] reads; curves/expressions are not
     * evaluated. [creatorHandle] and [remixedFrom] are sanitized.
     */
    fun fromNodeGraph(
        title: String,
        creatorHandle: String,
        graph: NodeGraph,
        remixedFrom: String? = null,
    ): PresetShareCardPayload =
        PresetShareCardPayload(
            version = CURRENT_VERSION,
            title = title,
            creatorHandle = sanitizeHandle(creatorHandle),
            remixedFrom = remixedFrom?.let { sanitizeHandle(it) }?.ifEmpty { null },
            nodes = activeOperatorEntries(graph),
        )

    /**
     * Trim, drop whitespace/control chars, restrict body to `[A-Za-z0-9._-]`,
     * keep at most 32 body chars, and normalize a leading `@`. Returns `""`
     * when no usable handle body remains.
     */
    fun sanitizeHandle(raw: String): String {
        val trimmed = raw.trim()
        val withoutLeadingAt =
            if (trimmed.startsWith("@")) {
                trimmed.drop(1)
            } else {
                trimmed
            }
        val body =
            withoutLeadingAt
                .filter { ch -> ch.isValidHandleBodyChar() }
                .take(32)
        return if (body.isEmpty()) "" else "@$body"
    }

    private fun Char.isValidHandleBodyChar(): Boolean =
        this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9' || this == '.' || this == '_' || this == '-'

    private fun validateAndSanitize(payload: PresetShareCardPayload): PresetShareCardPayload {
        require(payload.title.trim().isNotEmpty()) { "title must not be blank" }
        require(payload.creatorHandle.trim().isNotEmpty()) { "creatorHandle must not be blank" }
        val creatorHandle = sanitizeHandle(payload.creatorHandle)
        require(creatorHandle.isNotEmpty()) { "creatorHandle has no usable handle characters" }
        val remixedFrom =
            payload.remixedFrom?.let { raw ->
                val sanitized = sanitizeHandle(raw)
                require(sanitized.isNotEmpty()) { "remixedFrom has no usable handle characters" }
                sanitized
            }
        require(payload.nodes.isNotEmpty()) { "nodes must not be empty" }
        payload.nodes.forEach { node ->
            require(node.schemaId.trim().isNotEmpty()) { "node schemaId must not be blank" }
        }
        return payload.copy(
            title = payload.title,
            creatorHandle = creatorHandle,
            remixedFrom = remixedFrom,
            nodes = payload.nodes,
        )
    }

    private fun activeOperatorEntries(graph: NodeGraph): List<CompactNodeEntry> {
        val ordered =
            when (val sorted = graph.topoSort()) {
                is TopoSortResult.Success -> sorted.order.mapNotNull { graph.nodes[it] }
                else -> graph.nodes.values.toList()
            }
        return ordered
            .filter { node ->
                node.enabled != false &&
                    node.schemaId != NodeSchemaIds.GROUP_INPUT &&
                    node.schemaId != NodeSchemaIds.GROUP_OUTPUT
            }.map { node ->
                CompactNodeEntry(
                    schemaId = node.schemaId,
                    modeId = node.modeId,
                    params = node.params.mapValues { it.value.value },
                )
            }
    }

    private fun crc32(payload: ByteArray): Int = CRC32().apply { update(payload) }.value.toInt()

    private fun writeIntLe(
        target: ByteArray,
        offset: Int,
        value: Int,
    ) {
        target[offset] = (value and 0xFF).toByte()
        target[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        target[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        target[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun readIntLe(
        source: ByteArray,
        offset: Int,
    ): Int =
        (source[offset].toInt() and 0xFF) or
            ((source[offset + 1].toInt() and 0xFF) shl 8) or
            ((source[offset + 2].toInt() and 0xFF) shl 16) or
            ((source[offset + 3].toInt() and 0xFF) shl 24)

    private fun deflateBestCompression(input: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        try {
            deflater.setInput(input)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n > 0) out.write(buf, 0, n)
            }
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    /** Bounded 1024-byte-chunk inflate; rejects zip bombs + truncated streams. */
    private fun inflateBounded(
        compressed: ByteArray,
        maxDecompressed: Int,
    ): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(compressed)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            while (!inflater.finished()) {
                if (inflater.needsDictionary()) throw IllegalArgumentException("Compressed stream needs dictionary")
                if (inflater.needsInput()) throw IllegalArgumentException("Compressed stream truncated")
                val n = inflater.inflate(buf)
                if (n > 0) {
                    if (out.size() + n > maxDecompressed) {
                        throw IllegalArgumentException("Decompressed payload exceeds $maxDecompressed bytes")
                    }
                    out.write(buf, 0, n)
                } else if (inflater.finished()) {
                    break
                } else if (inflater.needsInput()) {
                    throw IllegalArgumentException("Compressed stream truncated")
                } else if (inflater.needsDictionary()) {
                    throw IllegalArgumentException("Compressed stream needs dictionary")
                } else {
                    throw IllegalArgumentException("Compressed stream did not terminate cleanly")
                }
            }
            if (!inflater.finished()) throw IllegalArgumentException("Compressed stream did not terminate cleanly")
            return out.toByteArray()
        } catch (e: java.util.zip.DataFormatException) {
            throw IllegalArgumentException("Invalid compressed payload", e)
        } finally {
            inflater.end()
        }
    }
}

/** Clean multi-line shareable breakdown of a [NodeGraph]'s active operator chain. */
object NodeBreakdownFormatter {
    fun format(
        graph: NodeGraph,
        title: String = "",
        creatorHandle: String? = null,
        remixedFrom: String? = null,
        registry: KinetixPluginRegistry = KinetixPluginRegistry.default,
    ): String {
        val lines = mutableListOf<String>()
        val safeTitle = title.trim().ifEmpty { "Untitled" }
        lines += "Title: $safeTitle"
        val handle =
            creatorHandle
                ?.takeIf { it.isNotBlank() }
                ?.let(PresetShareCardCodec::sanitizeHandle)
                ?.ifEmpty { null }
        if (handle != null) lines += "By $handle"
        val remixed =
            remixedFrom
                ?.takeIf { it.isNotBlank() }
                ?.let(PresetShareCardCodec::sanitizeHandle)
                ?.ifEmpty { null }
        if (remixed != null) lines += "Remixed from $remixed"

        // Reuse codec extraction (topological, disabled/group filtering, static params).
        val payload =
            PresetShareCardCodec.fromNodeGraph(
                title = safeTitle,
                creatorHandle = handle ?: "@anonymous",
                graph = graph,
                remixedFrom = remixedFrom,
            )
        // fromNodeGraph re-sanitizes; use its node extraction result.
        val nodes = payload.nodes

        if (nodes.isNotEmpty()) lines += ""
        nodes.forEachIndexed { index, node ->
            val displayName = registry.byId(node.schemaId)?.displayName ?: node.schemaId
            lines += "${index + 1}. $displayName"
            node.params.toSortedMap().forEach { (key, value) ->
                lines += "   $key=${formatFloatUs(value)}"
            }
        }
        return lines.joinToString("\n")
    }

    private fun formatFloatUs(value: Float): String {
        if (value.isNaN()) return "NaN"
        if (value.isInfinite()) return if (value > 0f) "Infinity" else "-Infinity"
        val raw = String.format(Locale.US, "%.6f", value)
        if (!raw.contains('.')) return raw
        val trimmed = raw.trimEnd('0').trimEnd('.')
        return if (trimmed == "-0") "0" else trimmed
    }
}
