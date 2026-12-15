/*
 * Kinetix3D Studio — core-model
 * `.krack` / `.knode` / `.ktrans` container:
 *   magic "KPRS" (4B) + schemaVersion (4B LE) + payloadLength (4B LE) + CRC32 (4B LE) + ProtoBuf payload.
 * ProtoBuf-only. Zero kotlinx-serialization-json. Pure JVM. Mirrors [ProjectFileCodec].
 */

package com.kinetix3d.model

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

@OptIn(ExperimentalSerializationApi::class)
object PresetBundleCodec {
    /** ASCII "KPRS". */
    val MAGIC_BYTES: ByteArray = byteArrayOf(0x4B, 0x50, 0x52, 0x53)

    const val CURRENT_VERSION: Int = PresetBundle.CURRENT_VERSION

    /** magic(4) + schemaVersion(4) + payloadLength(4) + crc32(4). */
    const val HEADER_BYTES: Int = 16

    /** Total container size ceiling: 4 MB. */
    const val MAX_BUNDLE_BYTES: Int = 4 * 1024 * 1024

    /** Thumbnail ceiling: 256 KB. */
    const val MAX_THUMBNAIL_BYTES: Int = 256 * 1024

    /** Node-count bound. */
    const val MAX_NODES: Int = 10_000

    /** Per-node param-count bound. */
    const val MAX_PARAMS_PER_NODE: Int = 512

    /** Per-node input-count bound. */
    const val MAX_INPUTS_PER_NODE: Int = 64

    /** Whole-graph param-count bound. */
    const val MAX_TOTAL_PARAMS: Int = 100_000

    /** File extension (no dot) for [kind]. */
    fun fileExtension(kind: PresetKind): String = kind.fileExtension()

    /** Inverse of [fileExtension]; null if unknown. */
    fun kindForExtension(extension: String): PresetKind? =
        when (extension.removePrefix(".").lowercase()) {
            "krack" -> PresetKind.RACK
            "knode" -> PresetKind.NODE_GRAPH
            "ktrans" -> PresetKind.TRANSITION
            else -> null
        }

    /** Serialize [bundle] to the binary envelope. */
    fun encode(bundle: PresetBundle): ByteArray {
        val payload = ProtoBuf.encodeToByteArray(PresetBundle.serializer(), bundle)
        val buffer =
            ByteBuffer
                .allocate(HEADER_BYTES + payload.size)
                .order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(MAGIC_BYTES)
        buffer.putInt(bundle.schemaVersion)
        buffer.putInt(payload.size)
        buffer.putInt(crc32(payload))
        buffer.put(payload)
        return buffer.array()
    }

    /**
     * Parse and fully validate a bundle:
     *  - total size <= [MAX_BUNDLE_BYTES];
     *  - magic header;
     *  - envelope schemaVersion in `1..[CURRENT_VERSION]`, matching payload schemaVersion;
     *  - payloadLength consistency;
     *  - CRC32 match;
     *  - ProtoBuf well-formedness;
     *  - bundle schemaVersion in `1..[CURRENT_VERSION]`;
     *  - thumbnailWebp size <= [MAX_THUMBNAIL_BYTES];
     *  - node/param count bounds ([MAX_NODES]/[MAX_PARAMS_PER_NODE]/[MAX_INPUTS_PER_NODE]/[MAX_TOTAL_PARAMS]);
     *  - FULL-GRAPH DFS acyclicity (catches cycles in disconnected subgraphs [NodeGraph.topoSort] skips);
     *  - no dangling node references;
     *  - every node.schemaId present in [registry].
     */
    fun decode(
        bytes: ByteArray,
        registry: KinetixPluginRegistry = KinetixPluginRegistry.default,
    ): Result<PresetBundle> =
        runCatching {
            require(bytes.size <= MAX_BUNDLE_BYTES) { "Preset bundle exceeds 4 MB (${bytes.size} bytes)" }
            require(bytes.size >= HEADER_BYTES) { "Preset bundle is truncated" }

            require(
                bytes[0] == MAGIC_BYTES[0] &&
                    bytes[1] == MAGIC_BYTES[1] &&
                    bytes[2] == MAGIC_BYTES[2] &&
                    bytes[3] == MAGIC_BYTES[3],
            ) { "Not a KPRS preset bundle" }

            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            buffer.position(4)
            val envelopeVersion = buffer.int
            require(envelopeVersion in 1..CURRENT_VERSION) { "Unsupported preset schemaVersion $envelopeVersion" }
            val payloadLength = buffer.int
            require(
                payloadLength >= 0 && payloadLength == bytes.size - HEADER_BYTES,
            ) { "Preset payload length mismatch" }
            val expectedCrc = buffer.int
            val payload = ByteArray(payloadLength)
            buffer.get(payload)
            val actualCrc = crc32(payload)
            require(actualCrc == expectedCrc) { "Preset checksum mismatch" }

            val bundle = ProtoBuf.decodeFromByteArray(PresetBundle.serializer(), payload)
            validate(bundle, envelopeVersion, registry)
            bundle
        }

    /** Re-run structural validation on an already-decoded [bundle]. */
    fun validate(
        bundle: PresetBundle,
        envelopeVersion: Int = bundle.schemaVersion,
        registry: KinetixPluginRegistry = KinetixPluginRegistry.default,
    ) {
        require(
            bundle.schemaVersion in 1..CURRENT_VERSION,
        ) { "Unsupported preset schemaVersion ${bundle.schemaVersion}" }
        require(envelopeVersion in 1..CURRENT_VERSION) { "Unsupported preset schemaVersion $envelopeVersion" }
        require(bundle.schemaVersion == envelopeVersion) {
            "Envelope schemaVersion ($envelopeVersion) does not match payload schemaVersion (${bundle.schemaVersion})"
        }

        val thumb = bundle.thumbnailWebp
        require(thumb == null || thumb.size <= MAX_THUMBNAIL_BYTES) { "Thumbnail exceeds 256 KB" }

        val graph = bundle.graph
        require(graph.nodes.size <= MAX_NODES) { "Node count exceeds $MAX_NODES" }
        var totalParams = 0
        graph.nodes.forEach { (key, node) ->
            require(key == node.nodeId) { "Node map key '$key' does not match nodeId '${node.nodeId}'" }
            require(
                node.params.size <= MAX_PARAMS_PER_NODE,
            ) { "Param count exceeds $MAX_PARAMS_PER_NODE on '${node.nodeId}'" }
            require(
                node.inputs.size <= MAX_INPUTS_PER_NODE,
            ) { "Input count exceeds $MAX_INPUTS_PER_NODE on '${node.nodeId}'" }
            totalParams += node.params.size
            require(totalParams <= MAX_TOTAL_PARAMS) { "Total param count exceeds $MAX_TOTAL_PARAMS" }
            require(
                registry.byId(node.schemaId) != null,
            ) { "Unknown operator schema id '${node.schemaId}'" }
        }

        // Dangling references.
        val nodeIds = graph.nodes.keys
        graph.nodes.forEach { (_, node) ->
            node.inputs.values.filterIsInstance<NodeInput.FromNode>().forEach { input ->
                require(input.nodeId in nodeIds) { "Node '${node.nodeId}' references missing node '${input.nodeId}'" }
            }
        }

        // Full-graph DFS acyclicity — including disconnected subgraphs NodeGraph.topoSort() skips.
        require(!hasCycle(graph)) { "Preset graph contains a cycle" }
    }

    /** Iterative three-color DFS over EVERY node (connected or disconnected). */
    fun hasCycle(graph: NodeGraph): Boolean {
        val adjacency: Map<String, List<String>> =
            graph.nodes.mapValues { (_, node) ->
                node.inputs.values
                    .filterIsInstance<NodeInput.FromNode>()
                    .map { it.nodeId }
                    .filter { it in graph.nodes }
            }
        val state = HashMap<String, Int>() // 0/absent=unvisited, 1=in-stack, 2=done

        for (start in graph.nodes.keys.sorted()) {
            if (state[start] == 2 || state[start] == 1) continue
            // iterative DFS with explicit stack of (node, nextChildIndex)
            val stack = ArrayDeque<Frame>()
            state[start] = 1
            stack.addLast(Frame(start, adjacency[start].orEmpty(), 0))
            while (stack.isNotEmpty()) {
                val frame = stack.removeLast()
                if (frame.nextIndex < frame.children.size) {
                    val child = frame.children[frame.nextIndex]
                    frame.nextIndex++
                    stack.addLast(frame)
                    when (state[child]) {
                        1 -> {
                            return true
                        }

                        // back edge -> cycle
                        null, 0 -> {
                            state[child] = 1
                            stack.addLast(Frame(child, adjacency[child].orEmpty(), 0))
                        }

                        else -> {
                            Unit
                        } // already done
                    }
                } else {
                    state[frame.nodeId] = 2
                }
            }
        }
        return false
    }

    private class Frame(
        val nodeId: String,
        val children: List<String>,
        var nextIndex: Int,
    )

    private fun crc32(payload: ByteArray): Int = CRC32().apply { update(payload) }.value.toInt()
}
