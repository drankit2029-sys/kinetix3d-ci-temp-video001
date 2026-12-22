/*
 * Kinetix3D Studio - core-model
 * TASK-062 WS-1: deterministic `.kproj-delta` container ("KDLT") plus lossless
 * structural diff/patch over ProjectState & CompositionGraph. Pure Kotlin/JVM.
 */

package com.kinetix3d.model

import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

private const val INFLATE_BUFFER_BYTES = 8 * 1024
private val SHA256_HEX_PATTERN = Regex("^[0-9a-f]{64}$")
private val COMPONENT_PATTERN = Regex("^component(\\d+)$")

enum class DeltaDiagnosticCode {
    INVALID_MAGIC,
    UNSUPPORTED_VERSION,
    INVALID_FORMAT,
    TRUNCATED,
    SIZE_LIMIT_EXCEEDED,
    LENGTH_MISMATCH,
    CRC_MISMATCH,
    DECOMPRESS_FAILED,
    PROTO_DECODE_FAILED,
    PROJECT_ID_MISMATCH,
    BASE_HASH_MISMATCH,
    TARGET_HASH_MISMATCH,
    INVALID_NUMERIC_VALUE,
    INTEGRITY_ERROR,
}

data class DeltaException(
    val code: DeltaDiagnosticCode,
    override val message: String,
    override val cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

/** Lossless in-place delta for one [CompositionGraph]; maps are patched, ordered lists replaced wholesale. */
@Serializable
data class CompositionDelta(
    val compositionId: String,
    val updatedName: String? = null,
    val updatedSettings: CompSettings? = null,
    val updatedMasterAudio: AudioBusSpec? = null,
    val workAreaInUsChanged: Boolean = false,
    val workAreaInUs: Long? = null,
    val workAreaOutUsChanged: Boolean = false,
    val workAreaOutUs: Long? = null,
    val upsertClips: List<ClipNode> = emptyList(),
    val removedClipIds: List<String> = emptyList(),
    val tracksChanged: Boolean = false,
    val updatedTracks: List<TrackNode> = emptyList(),
    val transitionsChanged: Boolean = false,
    val updatedTransitions: List<CutTransition> = emptyList(),
    val upsertPolygons: List<PolygonShape> = emptyList(),
    val removedPolygonIds: List<String> = emptyList(),
)

/** Complete delta from [baseStateHashHex] to [targetStateHashHex] for one project. */
@Serializable
data class KprojDeltaBundle(
    val schemaVersion: Int = KprojDeltaBundleCodec.CURRENT_VERSION,
    val projectId: String,
    val baseStateHashHex: String,
    val targetStateHashHex: String,
    val updatedSettings: CompSettings? = null,
    val updatedActiveCompId: String? = null,
    val addedCompositions: List<CompositionGraph> = emptyList(),
    val removedCompIds: List<String> = emptyList(),
    val updatedCompositions: List<CompositionDelta> = emptyList(),
    val upsertMedia: List<MediaAssetDescriptor> = emptyList(),
    val removedMediaIds: List<String> = emptyList(),
    val markersChanged: Boolean = false,
    val updatedMarkers: List<TimelineMarker> = emptyList(),
) {
    val isNoOp: Boolean
        get() = changedEntityCount == 0

    val changedEntityCount: Int
        get() {
            var count = 0
            if (updatedSettings != null) count += 1
            if (updatedActiveCompId != null) count += 1
            count += addedCompositions.size + removedCompIds.size + updatedCompositions.size
            count += upsertMedia.size + removedMediaIds.size
            if (markersChanged) count += updatedMarkers.size.coerceAtLeast(1)
            for (compositionDelta in updatedCompositions) {
                count += compositionDelta.upsertClips.size + compositionDelta.removedClipIds.size
                count += compositionDelta.upsertPolygons.size + compositionDelta.removedPolygonIds.size
                if (compositionDelta.tracksChanged) count += compositionDelta.updatedTracks.size
                if (compositionDelta.transitionsChanged) count += compositionDelta.updatedTransitions.size
            }
            return count
        }
}

@OptIn(ExperimentalSerializationApi::class)
object KprojDeltaBundleCodec {
    /** ASCII "KDLT". */
    val MAGIC_BYTES: ByteArray = byteArrayOf(0x4B, 0x44, 0x4C, 0x54)

    const val CURRENT_VERSION: Int = 1

    const val FLAG_DEFLATE_COMPRESSED: Int = 1 shl 0

    /** magic(4) + schemaVersion(4) + flags(4) + uncompressedLength(4) + payloadLength(4) + crc32(4). */
    const val HEADER_BYTES: Int = 24

    /** Wire ceiling: 8 MiB. */
    const val MAX_DELTA_WIRE_BYTES: Int = 8 * 1024 * 1024

    /** Zip-bomb ceiling for decompression: 16 MiB. */
    const val MAX_UNCOMPRESSED_DELTA_BYTES: Int = 16 * 1024 * 1024

    /** Skip Deflate below this raw payload size so headers do not bloat micro-deltas. */
    const val MIN_DEFLATE_COMPRESS_BYTES: Int = 128

    fun canonicalProjectHash(state: ProjectState): ByteArray =
        MessageDigest
            .getInstance("SHA-256")
            .digest(ProtoBuf.encodeToByteArray(ProjectState.serializer(), canonicalizeNumeric(state)))

    fun canonicalProjectHashHex(state: ProjectState): String = canonicalProjectHash(state).toHex()

    /** Rebuilds [state] with every map in sorted key order and every Float/Double normalized. */
    fun canonicalizeNumeric(state: ProjectState): ProjectState = normalizeValue(state) as ProjectState

    fun diff(
        base: ProjectState,
        target: ProjectState,
    ): KprojDeltaBundle {
        if (base.projectId != target.projectId) throw projectIdMismatch(base.projectId, target.projectId)
        enforceStateKeyInvariants(base)
        enforceStateKeyInvariants(target)
        val addedIds = (target.compositions.keys - base.compositions.keys).sorted()
        val removedIds = (base.compositions.keys - target.compositions.keys).sorted()
        val sharedIds = (base.compositions.keys intersect target.compositions.keys).sorted()
        val updated =
            sharedIds.mapNotNull { id ->
                val before = base.compositions.getValue(id)
                val after = target.compositions.getValue(id)
                if (before == after) null else diffComposition(before, after)
            }
        val upsertMedia =
            target.mediaPool.keys.sorted().mapNotNull { id ->
                val asset = target.mediaPool.getValue(id)
                asset.takeIf { base.mediaPool[id] != it }
            }
        val removedMediaIds = (base.mediaPool.keys - target.mediaPool.keys).sorted()
        val markersChanged = base.markers != target.markers
        return KprojDeltaBundle(
            projectId = base.projectId,
            baseStateHashHex = canonicalProjectHashHex(base),
            targetStateHashHex = canonicalProjectHashHex(target),
            updatedSettings = target.settings.takeIf { it != base.settings },
            updatedActiveCompId = target.activeCompId.takeIf { it != base.activeCompId },
            addedCompositions = addedIds.map { target.compositions.getValue(it) },
            removedCompIds = removedIds,
            updatedCompositions = updated,
            upsertMedia = upsertMedia,
            removedMediaIds = removedMediaIds,
            markersChanged = markersChanged,
            updatedMarkers = if (markersChanged) target.markers else emptyList(),
        )
    }

    private fun diffComposition(
        base: CompositionGraph,
        target: CompositionGraph,
    ): CompositionDelta {
        val upsertClips =
            target.clips.keys.sorted().mapNotNull { id ->
                target.clips.getValue(id).takeIf { base.clips[id] != it }
            }
        val removedClipIds = (base.clips.keys - target.clips.keys).sorted()
        val upsertPolygons =
            target.polygons.keys.sorted().mapNotNull { id ->
                target.polygons.getValue(id).takeIf { base.polygons[id] != it }
            }
        val removedPolygonIds = (base.polygons.keys - target.polygons.keys).sorted()
        val tracksChanged = base.tracks != target.tracks
        val transitionsChanged = base.transitions != target.transitions
        return CompositionDelta(
            compositionId = base.compositionId,
            updatedName = target.name.takeIf { it != base.name },
            updatedSettings = target.settings.takeIf { it != base.settings },
            updatedMasterAudio = target.masterAudio.takeIf { it != base.masterAudio },
            workAreaInUsChanged = base.workAreaInUs != target.workAreaInUs,
            workAreaInUs = target.workAreaInUs,
            workAreaOutUsChanged = base.workAreaOutUs != target.workAreaOutUs,
            workAreaOutUs = target.workAreaOutUs,
            upsertClips = upsertClips,
            removedClipIds = removedClipIds,
            tracksChanged = tracksChanged,
            updatedTracks = if (tracksChanged) target.tracks else emptyList(),
            transitionsChanged = transitionsChanged,
            updatedTransitions = if (transitionsChanged) target.transitions else emptyList(),
            upsertPolygons = upsertPolygons,
            removedPolygonIds = removedPolygonIds,
        )
    }

    fun applyDelta(
        base: ProjectState,
        delta: KprojDeltaBundle,
        validateIntegrity: Boolean = true,
    ): Result<ProjectState> =
        runCatching {
            if (delta.schemaVersion != CURRENT_VERSION) badVersion(delta.schemaVersion)
            if (delta.projectId != base.projectId) throw projectIdMismatch(base.projectId, delta.projectId)
            if (base.mediaPool.any { (key, asset) -> key != asset.assetId }) throw integrity("mediaPool key mismatch")
            structuralViolation(base, delta)?.let { throw it }
            val declaredBaseHash = hexToBytesOrNull(delta.baseStateHashHex) ?: badFormat("Bad baseStateHashHex")
            val baseHash = canonicalProjectHash(base)
            if (!MessageDigest.isEqual(declaredBaseHash, baseHash)) badHash(DeltaDiagnosticCode.BASE_HASH_MISMATCH)
            val next =
                try {
                    patchState(base, delta)
                } catch (e: IllegalArgumentException) {
                    throw integrity(e)
                }
            if (next.compositions.values.any { !it.hasValidPolygonKeys() }) throw integrity("Polygon key")
            if (next.mediaPool.any { (key, asset) -> key != asset.assetId }) throw integrity("mediaPool key mismatch")
            if (validateIntegrity) validateNextState(next)
            val canonicalNext = canonicalizeNumeric(next)
            val declaredTarget = hexToBytesOrNull(delta.targetStateHashHex) ?: badFormat("Bad targetStateHashHex")
            val targetHash = canonicalProjectHash(canonicalNext)
            if (!MessageDigest.isEqual(declaredTarget, targetHash)) badHash(DeltaDiagnosticCode.TARGET_HASH_MISMATCH)
            canonicalNext
        }

    private fun patchState(
        base: ProjectState,
        delta: KprojDeltaBundle,
    ): ProjectState {
        val compositions = LinkedHashMap(base.compositions)
        delta.removedCompIds.forEach { compositions.remove(it) }
        delta.addedCompositions.forEach { compositions[it.compositionId] = it }
        delta.updatedCompositions.forEach { compDelta ->
            val previous = base.compositions.getValue(compDelta.compositionId)
            compositions[compDelta.compositionId] = applyCompositionDelta(previous, compDelta)
        }
        val mediaPool = LinkedHashMap(base.mediaPool)
        delta.removedMediaIds.forEach { mediaPool.remove(it) }
        delta.upsertMedia.forEach { mediaPool[it.assetId] = it }
        val markers = if (delta.markersChanged) delta.updatedMarkers.toPersistentList() else base.markers
        return ProjectState(
            projectId = base.projectId,
            settings = delta.updatedSettings ?: base.settings,
            compositions = compositions.toPersistentMap(),
            activeCompId = delta.updatedActiveCompId ?: base.activeCompId,
            mediaPool = mediaPool.toPersistentMap(),
            markers = markers,
        )
    }

    private fun applyCompositionDelta(
        base: CompositionGraph,
        delta: CompositionDelta,
    ): CompositionGraph {
        val clips = LinkedHashMap(base.clips)
        delta.removedClipIds.forEach { clips.remove(it) }
        delta.upsertClips.forEach { clips[it.clipId] = it }
        val polygons = LinkedHashMap(base.polygons)
        delta.removedPolygonIds.forEach { polygons.remove(it) }
        delta.upsertPolygons.forEach { polygons[it.polygonId] = it }
        return base.copy(
            name = delta.updatedName ?: base.name,
            settings = delta.updatedSettings ?: base.settings,
            masterAudio = delta.updatedMasterAudio ?: base.masterAudio,
            workAreaInUs = if (delta.workAreaInUsChanged) delta.workAreaInUs else base.workAreaInUs,
            workAreaOutUs = if (delta.workAreaOutUsChanged) delta.workAreaOutUs else base.workAreaOutUs,
            clips = clips.toPersistentMap(),
            tracks = if (delta.tracksChanged) delta.updatedTracks.toPersistentList() else base.tracks,
            transitions =
                if (delta.transitionsChanged) delta.updatedTransitions.toPersistentList() else base.transitions,
            polygons = polygons.toPersistentMap(),
        )
    }

    private fun validateNextState(state: ProjectState) {
        for (comp in state.compositions.values) {
            val errors = comp.validateIntegrity()
            if (errors.isNotEmpty()) throw integrity(errors.first())
        }
        val markerIds = state.markers.map { it.markerId }
        if (markerIds.size != markerIds.toSet().size) throw integrity("Duplicate markerId")
        if (state.activeCompId !in state.compositions) throw integrity("Missing activeCompId")
    }

    private fun structuralViolation(
        base: ProjectState,
        delta: KprojDeltaBundle,
    ): DeltaException? {
        val addedCompIds = delta.addedCompositions.map { it.compositionId }
        val updatedCompIds = delta.updatedCompositions.map { it.compositionId }
        if (addedCompIds.hasDuplicates() || delta.removedCompIds.hasDuplicates()) return integrity("Duplicate comp id")
        if (updatedCompIds.hasDuplicates()) return integrity("Duplicate updated comp id")
        if (addedCompIds.any { it in updatedCompIds || it in delta.removedCompIds }) return integrity("Overlap comp")
        if (updatedCompIds.any { it in delta.removedCompIds }) return integrity("Overlapping updated comp ids")
        if (addedCompIds.any { it in base.compositions }) return integrity("Added comp already exists")
        if (updatedCompIds.any { it !in base.compositions }) return integrity("Updated comp is missing")
        if (base.activeCompId in delta.removedCompIds && delta.updatedActiveCompId == null) {
            return integrity("Cannot remove active comp without a replacement")
        }
        if (delta.upsertMedia.map { it.assetId }.hasDuplicates()) return integrity("Duplicate media id")
        if (delta.removedMediaIds.hasDuplicates()) return integrity("Duplicate removed media id")
        if (delta.upsertMedia.any { it.assetId in delta.removedMediaIds }) return integrity("Overlapping media ids")
        if (delta.markersChanged && delta.updatedMarkers.map { it.markerId }.hasDuplicates()) {
            return integrity("Duplicate markerId in delta")
        }
        for (compDelta in delta.updatedCompositions) {
            if (compositionDeltaViolation(compDelta)) return integrity("Bad comp delta '${compDelta.compositionId}'")
        }
        return null
    }

    private fun compositionDeltaViolation(delta: CompositionDelta): Boolean {
        val clipUpserts = delta.upsertClips.map { it.clipId }
        val polygonUpserts = delta.upsertPolygons.map { it.polygonId }
        return clipUpserts.hasDuplicates() ||
            delta.removedClipIds.hasDuplicates() ||
            delta.updatedTracks.map { it.trackId }.hasDuplicates() ||
            delta.updatedTransitions.map { it.transitionId }.hasDuplicates() ||
            polygonUpserts.hasDuplicates() ||
            delta.removedPolygonIds.hasDuplicates() ||
            clipUpserts.any { it in delta.removedClipIds } ||
            polygonUpserts.any { it in delta.removedPolygonIds }
    }

    private fun enforceStateKeyInvariants(state: ProjectState) {
        state.mediaPool.forEach { (key, asset) ->
            if (key != asset.assetId) throw integrity("mediaPool key '$key' != assetId '${asset.assetId}'")
        }
        state.compositions.values.forEach { comp ->
            comp.polygons.forEach { (key, polygon) ->
                if (key != polygon.polygonId) throw integrity("polygon key '$key' != polygonId '${polygon.polygonId}'")
            }
        }
        val markerIds = state.markers.map { it.markerId }
        if (markerIds.size != markerIds.toSet().size) throw integrity("Duplicate markerId in project markers")
    }

    fun encode(
        bundle: KprojDeltaBundle,
        compress: Boolean = true,
    ): ByteArray {
        val normalized = normalizeValue(bundle) as KprojDeltaBundle
        val rawBytes = ProtoBuf.encodeToByteArray(KprojDeltaBundle.serializer(), normalized)
        if (rawBytes.size > MAX_UNCOMPRESSED_DELTA_BYTES) throw sizeLimit("Raw delta too large")
        val deflated = if (compress && rawBytes.size >= MIN_DEFLATE_COMPRESS_BYTES) deflate(rawBytes) else null
        val payload = deflated?.takeIf { it.size < rawBytes.size } ?: rawBytes
        val flags = if (payload === rawBytes) 0 else FLAG_DEFLATE_COMPRESSED
        if (HEADER_BYTES + payload.size > MAX_DELTA_WIRE_BYTES) throw sizeLimit("Wire delta too large")
        val buffer = ByteBuffer.allocate(HEADER_BYTES + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(MAGIC_BYTES)
        buffer.putInt(CURRENT_VERSION)
        buffer.putInt(flags)
        buffer.putInt(rawBytes.size)
        buffer.putInt(payload.size)
        buffer.putInt(crc32(payload))
        buffer.put(payload)
        return buffer.array()
    }

    fun decode(bytes: ByteArray): Result<KprojDeltaBundle> =
        runCatching {
            if (bytes.size > MAX_DELTA_WIRE_BYTES) throw sizeLimit("Wire delta too large")
            if (bytes.size < HEADER_BYTES) throw DeltaException(DeltaDiagnosticCode.TRUNCATED, "Delta is truncated")
            if (!bytes.copyOfRange(0, MAGIC_BYTES.size).contentEquals(MAGIC_BYTES)) {
                throw DeltaException(DeltaDiagnosticCode.INVALID_MAGIC, "Bad magic")
            }
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            buffer.position(MAGIC_BYTES.size)
            val envelopeVersion = buffer.int
            if (envelopeVersion != CURRENT_VERSION) badVersion(envelopeVersion)
            val flags = buffer.int
            if ((flags and FLAG_DEFLATE_COMPRESSED.inv()) != 0) badFormat("Reserved flags")
            val uncompressedLength = buffer.int
            if (uncompressedLength !in 0..MAX_UNCOMPRESSED_DELTA_BYTES) throw sizeLimit("Bad uncompressed length")
            val payloadLength = buffer.int
            if (payloadLength != bytes.size - HEADER_BYTES) lengthMismatch("Payload length mismatch")
            val expectedCrc = buffer.int
            val payload = bytes.copyOfRange(HEADER_BYTES, bytes.size)
            if (crc32(payload) != expectedCrc) throw DeltaException(DeltaDiagnosticCode.CRC_MISMATCH, "Bad CRC")
            val compressed = (flags and FLAG_DEFLATE_COMPRESSED) != 0
            if (!compressed && uncompressedLength != payloadLength) lengthMismatch("Uncompressed length mismatch")
            val rawBytes = if (compressed) inflate(payload, uncompressedLength) else payload
            val bundle =
                try {
                    ProtoBuf.decodeFromByteArray(KprojDeltaBundle.serializer(), rawBytes)
                } catch (e: IllegalArgumentException) {
                    throw DeltaException(DeltaDiagnosticCode.PROTO_DECODE_FAILED, "Malformed payload", e)
                }
            if (bundle.schemaVersion != envelopeVersion) badVersion(bundle.schemaVersion)
            val hashesValid = isSha256Hex(bundle.baseStateHashHex) && isSha256Hex(bundle.targetStateHashHex)
            if (!hashesValid) badFormat("Bad state hash hex")
            normalizeValue(bundle) as KprojDeltaBundle
        }

    /** Bounded inflate: never writes more than [expectedLength] (or the global ceiling) and rejects trailing bytes. */
    private fun inflate(
        payload: ByteArray,
        expectedLength: Int,
    ): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(payload)
            val output = ByteArrayOutputStream(expectedLength.coerceAtLeast(1))
            val buffer = ByteArray(INFLATE_BUFFER_BYTES)
            val limit = minOf(expectedLength, MAX_UNCOMPRESSED_DELTA_BYTES)
            while (!inflater.finished()) {
                val read =
                    try {
                        inflater.inflate(buffer)
                    } catch (e: DataFormatException) {
                        throw decompressFailed(e)
                    }
                if (read == 0 && (inflater.finished() || inflater.needsInput() || inflater.needsDictionary())) break
                if (read > 0) output.write(buffer, 0, read)
                if (output.size() > limit) throw sizeLimit("Inflated delta exceeds $limit bytes")
            }
            if (!inflater.finished()) throw decompressFailed(null)
            if (output.size() != expectedLength) lengthMismatch("Inflated length mismatch")
            if (inflater.remaining != 0) lengthMismatch("Trailing unconsumed deflate bytes")
            return output.toByteArray()
        } finally {
            inflater.end()
        }
    }

    private fun deflate(input: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        try {
            deflater.setInput(input)
            deflater.finish()
            val output = ByteArrayOutputStream(input.size.coerceAtLeast(64))
            val buffer = ByteArray(INFLATE_BUFFER_BYTES)
            while (!deflater.finished()) {
                output.write(buffer, 0, deflater.deflate(buffer))
            }
            return output.toByteArray()
        } finally {
            deflater.end()
        }
    }

    // Walks every field of the project/delta tree: sorts map entries, folds -0.0 into +0.0, rejects NaN/Infinity.
    private fun normalizeValue(value: Any?): Any? =
        when (value) {
            null -> null
            is Float -> value.fin()
            is Double -> value.fin()
            is String, is Boolean, is Number, is Char, is Enum<*> -> value
            is PersistentMap<*, *> -> normalizePersistentMap(value)
            is PersistentList<*> -> value.map { normalizeValue(it) }.toPersistentList()
            is Map<*, *> -> normalizeMap(value)
            is List<*> -> value.map { normalizeValue(it) }
            else -> reconstruct(value)
        }

    private fun normalizePersistentMap(map: PersistentMap<*, *>): PersistentMap<*, *> =
        sortedEntries(map).fold(persistentMapOf<Any?, Any?>()) { acc, (key, item) -> acc.put(key, item) }

    private fun normalizeMap(map: Map<*, *>): Map<*, *> = sortedEntries(map).toMap(LinkedHashMap())

    private fun sortedEntries(map: Map<*, *>): List<Pair<Any?, Any?>> =
        map.entries.map { (key, item) -> key to normalizeValue(item) }.sortedBy { it.first.toString() }

    private fun reconstruct(value: Any): Any {
        val components =
            value.javaClass.methods
                .mapNotNull { method ->
                    COMPONENT_PATTERN.matchEntire(method.name)?.let { match -> method to match.groupValues[1].toInt() }
                }.sortedBy { it.second }
        if (components.isEmpty()) return value
        val copy =
            value.javaClass.methods
                .firstOrNull { it.name == "copy" && it.parameterCount == components.size }
                ?: return value
        val args = components.map { (method, _) -> normalizeValue(method.invoke(value)) }.toTypedArray()
        return copy.invoke(value, *args)
    }

    private fun Float.fin(): Float = if (isFinite()) (if (this == 0f) 0f else this) else numericViolation(this)

    private fun Double.fin(): Double = if (isFinite()) (if (this == 0.0) 0.0 else this) else numericViolation(this)

    private fun numericViolation(value: Any?): Nothing =
        throw DeltaException(DeltaDiagnosticCode.INVALID_NUMERIC_VALUE, "Non-finite numeric value: $value")

    private fun List<String>.hasDuplicates(): Boolean = size != toSet().size

    private fun CompositionGraph.hasValidPolygonKeys(): Boolean = polygons.all { it.key == it.value.polygonId }

    private fun isSha256Hex(value: String): Boolean = SHA256_HEX_PATTERN.matches(value)

    private fun crc32(payload: ByteArray): Int = CRC32().apply { update(payload) }.value.toInt()

    private fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private fun hexToBytesOrNull(hex: String): ByteArray? {
        if (!SHA256_HEX_PATTERN.matches(hex)) return null
        return ByteArray(hex.length / 2) { index ->
            ((Character.digit(hex[index * 2], 16) shl 4) or Character.digit(hex[index * 2 + 1], 16)).toByte()
        }
    }

    private fun projectIdMismatch(
        expected: String,
        actual: String,
    ): DeltaException =
        DeltaException(DeltaDiagnosticCode.PROJECT_ID_MISMATCH, "Project id mismatch: '$expected' != '$actual'")

    private fun sizeLimit(message: String): DeltaException =
        DeltaException(DeltaDiagnosticCode.SIZE_LIMIT_EXCEEDED, message)

    private fun integrity(message: String): DeltaException =
        DeltaException(DeltaDiagnosticCode.INTEGRITY_ERROR, message)

    private fun integrity(cause: IllegalArgumentException): DeltaException =
        DeltaException(DeltaDiagnosticCode.INTEGRITY_ERROR, cause.message ?: "State integrity error", cause)

    private fun badFormat(message: String): Nothing = throw DeltaException(DeltaDiagnosticCode.INVALID_FORMAT, message)

    private fun badVersion(actual: Int): Nothing =
        throw DeltaException(DeltaDiagnosticCode.UNSUPPORTED_VERSION, "Unsupported version $actual")

    private fun lengthMismatch(message: String): Nothing =
        throw DeltaException(DeltaDiagnosticCode.LENGTH_MISMATCH, message)

    private fun badHash(code: DeltaDiagnosticCode): Nothing = throw DeltaException(code, "State hash mismatch")

    private fun decompressFailed(cause: Throwable?): DeltaException =
        DeltaException(DeltaDiagnosticCode.DECOMPRESS_FAILED, "Deflate payload failed", cause)
}
