/*
 * Kinetix3D Studio — engine-render
 * Phase 7A pure-JVM GLB (binary glTF) validator. No android.*, no Filament.
 *
 * UGC DoS ceilings: `0x46546C67` magic, glTF version 2, <= 15 MB,
 * <= 100_000 vertices, <= 100_000 triangles, <= 2048x2048 embedded textures,
 * <= 16 meshes / 16 materials, and no external or traversal URIs.
 */

package com.kinetix3d.render.stage3d

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Result of validating a GLB blob. */
data class GlbValidation(
    val ok: Boolean,
    val errors: List<String>,
    val version: Int,
    val totalBytes: Int,
    val vertexCount: Long,
    val triangleCount: Long = 0L,
    val meshCount: Int = 0,
    val materialCount: Int = 0,
    val maxTextureDimension: Int = 0,
)

object GlbValidator {
    /** GLB magic `0x46546C67` = ASCII "glTF". */
    const val GLB_MAGIC: Int = 0x46546C67

    /** GLB chunk type JSON = `0x4E4F534A`. */
    const val CHUNK_JSON: Int = 0x4E4F534A

    /** GLB chunk type BIN = `0x004E4942`. */
    const val CHUNK_BIN: Int = 0x004E4942

    /** Required glTF version. */
    const val REQUIRED_VERSION: Int = 2

    /** Max GLB size: 15 MB. */
    const val MAX_BYTES: Int = 15 * 1024 * 1024

    /** Max total vertices. */
    const val MAX_VERTICES: Long = 100_000L

    /** Max total triangles summed across every mesh primitive. */
    const val MAX_TRIANGLES: Long = 100_000L

    /** Max width/height of any embedded texture. */
    const val MAX_TEXTURE_DIMENSION: Int = 2048

    /** Max meshes in the document. */
    const val MAX_MESHES: Int = 16

    /** Max materials in the document. */
    const val MAX_MATERIALS: Int = 16

    /** Validate a full GLB blob. */
    fun validate(bytes: ByteArray): GlbValidation {
        val errors = ArrayList<String>()
        val total = bytes.size
        if (total < 12) {
            return GlbValidation(false, listOf("GLB too small: $total bytes (< 12-byte header)"), 0, total, 0L)
        }
        if (total > MAX_BYTES) {
            errors.add("GLB size $total bytes exceeds max $MAX_BYTES (15 MB)")
        }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buf.getInt(0)
        if (magic != GLB_MAGIC) {
            errors.add("bad magic 0x${Integer.toHexString(magic)}; expected 0x46546C67 'glTF'")
        }
        val version = buf.getInt(4)
        if (version != REQUIRED_VERSION) {
            errors.add("glTF version $version; required $REQUIRED_VERSION")
        }
        val declaredLength = buf.getInt(8).toLong() and 0xFFFFFFFFL
        if (declaredLength > total.toLong()) {
            errors.add("declared length $declaredLength exceeds actual $total")
        }

        // Walk chunks with strict overflow checks (UGC: hostile lengths must never wrap).
        var json: String? = null
        var binStart = -1
        var binEnd = -1
        var offset = 12
        var chunkIndex = 0
        while (offset < total) {
            if (offset + 8 > total) {
                // Tolerate pure zero padding after the last chunk only.
                val trailingJunk = (offset until total).any { bytes[it].toInt() != 0 }
                if (trailingJunk) errors.add("truncated chunk header at offset $offset")
                break
            }
            val chunkLength = buf.getInt(offset).toLong() and 0xFFFFFFFFL
            val chunkType = buf.getInt(offset + 4)
            val dataStart = offset.toLong() + 8L
            val dataEnd = dataStart + chunkLength
            if (dataEnd > total.toLong()) {
                errors.add("chunk length $chunkLength at offset $offset overflows GLB size $total")
                break
            }
            if (chunkLength % 4L != 0L) {
                errors.add("chunk length $chunkLength at offset $offset is not 4-byte aligned")
            }
            when (chunkType) {
                CHUNK_JSON -> {
                    if (chunkIndex != 0) errors.add("JSON chunk must be the first GLB chunk")
                    if (json != null) {
                        errors.add("duplicate JSON chunk")
                    } else {
                        json = String(bytes, dataStart.toInt(), chunkLength.toInt(), Charsets.UTF_8)
                    }
                }

                CHUNK_BIN -> {
                    if (binStart >= 0) {
                        errors.add("duplicate BIN chunk")
                    } else {
                        binStart = dataStart.toInt()
                        binEnd = dataEnd.toInt()
                    }
                }

                else -> {
                    // Unknown chunk types are ignored per the GLB spec.
                }
            }
            offset = dataEnd.toInt()
            chunkIndex++
        }

        if (json == null) errors.add("missing JSON chunk (0x4E4F534A)")
        var stats = JsonStats()
        if (json != null) {
            val root = MiniJson.parse(json)
            if (root == null) {
                errors.add("malformed JSON chunk")
            } else {
                stats = validateJsonRoot(root, bytes, binStart, binEnd, errors)
            }
        }
        if (stats.vertexCount > MAX_VERTICES) {
            errors.add("vertex count ${stats.vertexCount} exceeds max $MAX_VERTICES")
        }
        return GlbValidation(
            ok = errors.isEmpty(),
            errors = errors,
            version = version,
            totalBytes = total,
            vertexCount = stats.vertexCount,
            triangleCount = stats.triangleCount,
            meshCount = stats.meshCount,
            materialCount = stats.materialCount,
            maxTextureDimension = stats.maxTextureDimension,
        )
    }

    /**
     * Validate a standalone glTF JSON document (the non-GLB loader path) with the
     * same UGC ceilings. Embedded textures must resolve through `data:` URIs or
     * bufferViews backed by an external buffer (rejected: only self-contained
     * documents are accepted).
     */
    fun validateJson(jsonBytes: ByteArray): GlbValidation {
        val errors = ArrayList<String>()
        val total = jsonBytes.size
        if (total > MAX_BYTES) {
            errors.add("glTF JSON size $total bytes exceeds max $MAX_BYTES (15 MB)")
        }
        val root = MiniJson.parse(String(jsonBytes, Charsets.UTF_8))
        val version =
            if (root == null) {
                errors.add("malformed glTF JSON")
                0
            } else {
                assetVersion(root)?.substringBefore('.')?.toIntOrNull() ?: REQUIRED_VERSION
            }
        var stats = JsonStats()
        if (root != null) {
            stats = validateJsonRoot(root, bytes = null, binStart = -1, binEnd = -1, errors = errors)
        }
        if (stats.vertexCount > MAX_VERTICES) {
            errors.add("vertex count ${stats.vertexCount} exceeds max $MAX_VERTICES")
        }
        return GlbValidation(
            ok = errors.isEmpty(),
            errors = errors,
            version = version,
            totalBytes = total,
            vertexCount = stats.vertexCount,
            triangleCount = stats.triangleCount,
            meshCount = stats.meshCount,
            materialCount = stats.materialCount,
            maxTextureDimension = stats.maxTextureDimension,
        )
    }

    private class JsonStats(
        var vertexCount: Long = 0L,
        var triangleCount: Long = 0L,
        var meshCount: Int = 0,
        var materialCount: Int = 0,
        var maxTextureDimension: Int = 0,
    )

    private fun assetVersion(root: MiniJson.J): String? {
        val asset = (root as? MiniJson.Obj)?.fields?.get("asset") as? MiniJson.Obj ?: return null
        return (asset.fields["version"] as? MiniJson.Str)?.value
    }

    private fun validateJsonRoot(
        root: MiniJson.J,
        bytes: ByteArray?,
        binStart: Int,
        binEnd: Int,
        errors: MutableList<String>,
    ): JsonStats {
        val stats = JsonStats()
        val obj = root as? MiniJson.Obj
        if (obj == null) {
            errors.add("glTF JSON root must be an object")
            return stats
        }
        val declared = assetVersion(root)
        if (declared != null && declared.substringBefore('.').toIntOrNull() != REQUIRED_VERSION) {
            errors.add("glTF version $declared; required $REQUIRED_VERSION")
        }

        val buffers = (obj.fields["buffers"] as? MiniJson.Arr)?.items.orEmpty()
        buffers.forEachIndexed { index, item ->
            val uri = ((item as? MiniJson.Obj)?.fields?.get("uri") as? MiniJson.Str)?.value
            if (uri != null) checkUri(uri, "buffers[$index].uri", errors)
        }
        val images = (obj.fields["images"] as? MiniJson.Arr)?.items.orEmpty()
        images.forEachIndexed { index, item ->
            val image = item as? MiniJson.Obj ?: return@forEachIndexed
            val uri = (image.fields["uri"] as? MiniJson.Str)?.value
            if (uri != null) {
                checkUri(uri, "images[$index].uri", errors)
                if (uri.startsWith("data:")) {
                    // Embedded data: URIs bypass bufferViews; decode (bounded) and
                    // validate the image dimensions like a BIN-backed image.
                    val decoded = decodeDataUriBytes(uri, MAX_BYTES)
                    val dims = decoded?.let { imageDimensions(it, 0, it.size) }
                    if (dims == null) {
                        errors.add("images[$index].uri: unsupported or malformed embedded image")
                    } else {
                        stats.maxTextureDimension = maxOf(stats.maxTextureDimension, dims.first, dims.second)
                    }
                }
            } else {
                val viewIndex = (image.fields["bufferView"] as? MiniJson.Num)?.value?.toInt()
                if (viewIndex != null) {
                    val dim = textureDimension(obj, viewIndex, bytes, binStart, binEnd, errors)
                    if (dim > stats.maxTextureDimension) stats.maxTextureDimension = dim
                }
            }
        }
        if (stats.maxTextureDimension > MAX_TEXTURE_DIMENSION) {
            errors.add(
                "texture dimension ${stats.maxTextureDimension} exceeds max $MAX_TEXTURE_DIMENSION",
            )
        }

        val meshes = (obj.fields["meshes"] as? MiniJson.Arr)?.items.orEmpty()
        stats.meshCount = meshes.size
        if (meshes.size > MAX_MESHES) {
            errors.add("mesh count ${meshes.size} exceeds max $MAX_MESHES")
        }
        val materials = (obj.fields["materials"] as? MiniJson.Arr)?.items.orEmpty()
        stats.materialCount = materials.size
        if (materials.size > MAX_MATERIALS) {
            errors.add("material count ${materials.size} exceeds max $MAX_MATERIALS")
        }
        val accessors = (obj.fields["accessors"] as? MiniJson.Arr)?.items.orEmpty()
        val accessorCounts =
            accessors.mapIndexed { index, accessor ->
                val raw =
                    ((accessor as? MiniJson.Obj)?.fields?.get("count") as? MiniJson.Num)?.value
                        ?: return@mapIndexed 0L
                if (!raw.isFinite() || raw < 0.0 || raw > Long.MAX_VALUE.toDouble() ||
                    raw != kotlin.math.floor(raw)
                ) {
                    errors.add("accessors[$index].count is invalid: $raw")
                    0L
                } else {
                    raw.toLong()
                }
            }
        // Existing semantics: vertex count = max count among VEC3 accessors.
        var maxVec3 = 0L
        accessors.forEachIndexed { index, accessor ->
            val acc = accessor as? MiniJson.Obj ?: return@forEachIndexed
            val type = (acc.fields["type"] as? MiniJson.Str)?.value
            if (type == "VEC3") maxVec3 = maxOf(maxVec3, accessorCounts.getOrElse(index) { 0L })
        }
        stats.vertexCount = maxVec3

        var triangles = 0L
        meshes.forEach { mesh ->
            val primitives = ((mesh as? MiniJson.Obj)?.fields?.get("primitives") as? MiniJson.Arr)?.items
            primitives.orEmpty().forEach { primitive ->
                val prim = primitive as? MiniJson.Obj ?: return@forEach
                val indices = (prim.fields["indices"] as? MiniJson.Num)?.value?.toInt()
                if (indices != null) {
                    if (indices !in accessorCounts.indices) {
                        errors.add("primitive.indices references missing accessor $indices")
                    } else {
                        triangles = saturatingAdd(triangles, accessorCounts[indices] / 3L)
                    }
                } else {
                    val attributes = prim.fields["attributes"] as? MiniJson.Obj
                    val position = (attributes?.fields?.get("POSITION") as? MiniJson.Num)?.value?.toInt()
                    if (position != null) {
                        if (position !in accessorCounts.indices) {
                            errors.add("primitive POSITION references missing accessor $position")
                        } else {
                            triangles = saturatingAdd(triangles, accessorCounts[position] / 3L)
                        }
                    }
                }
            }
        }
        stats.triangleCount = triangles
        if (triangles > MAX_TRIANGLES) {
            errors.add("triangle count $triangles exceeds max $MAX_TRIANGLES")
        }
        return stats
    }

    private fun checkUri(
        uri: String,
        where: String,
        errors: MutableList<String>,
    ) {
        val lower = uri.lowercase()
        val external =
            uri.contains("../") || uri.contains("..\\") ||
                lower.startsWith("http://") || lower.startsWith("https://") ||
                lower.startsWith("file://") || lower.startsWith("content://") ||
                lower.startsWith("ftp://")
        if (external) {
            errors.add("$where: external or traversal URI is not allowed: $uri")
        } else if (!uri.startsWith("data:")) {
            errors.add("$where: unsupported URI (only data: URIs are allowed): $uri")
        }
    }

    /** Resolve an image bufferView and parse its embedded PNG/JPEG/WebP dimensions. */
    private fun textureDimension(
        root: MiniJson.Obj,
        viewIndex: Int,
        bytes: ByteArray?,
        binStart: Int,
        binEnd: Int,
        errors: MutableList<String>,
    ): Int {
        val views = (root.fields["bufferViews"] as? MiniJson.Arr)?.items.orEmpty()
        val view = views.getOrNull(viewIndex) as? MiniJson.Obj
        if (view == null) {
            errors.add("images bufferView $viewIndex is missing")
            return 0
        }

        fun num(key: String): Long = ((view.fields[key] as? MiniJson.Num)?.value?.toLong() ?: 0L)
        val bufferIndex = num("buffer")
        val byteOffset = num("byteOffset")
        val byteLength = num("byteLength")
        if (bufferIndex != 0L) {
            errors.add("images bufferView $viewIndex references non-BIN buffer $bufferIndex")
            return 0
        }
        if (bytes == null || binStart < 0) {
            errors.add("images bufferView $viewIndex requires a BIN chunk")
            return 0
        }
        val binLength = (binEnd - binStart).toLong()
        if (byteOffset < 0L || byteLength < 0L || byteOffset > binLength || byteLength > binLength - byteOffset) {
            errors.add("images bufferView $viewIndex is out of BIN chunk bounds")
            return 0
        }
        val start = binStart + byteOffset.toInt()
        val length = byteLength.toInt()
        val dims = imageDimensions(bytes, start, length)
        if (dims == null) {
            errors.add("images bufferView $viewIndex: unsupported or malformed embedded image")
            return 0
        }
        return maxOf(dims.first, dims.second)
    }

    /** (width, height) from PNG IHDR / JPEG SOF0-SOF2 / WebP VP8, VP8L, VP8X. */
    private fun imageDimensions(
        data: ByteArray,
        start: Int,
        length: Int,
    ): Pair<Int, Int>? {
        val end = start + length
        if (start < 0 || end > data.size) return null
        val dims =
            if (length >= 24 &&
                u8(data, start) == 0x89 &&
                u8(data, start + 1) == 0x50 &&
                u8(data, start + 2) == 0x4E &&
                u8(data, start + 3) == 0x47 &&
                u8(data, start + 12) == 0x49 &&
                u8(data, start + 13) == 0x48 &&
                u8(data, start + 14) == 0x44 &&
                u8(data, start + 15) == 0x52
            ) {
                // PNG IHDR width/height are unsigned 32-bit big-endian; reject
                // zero and anything that cannot fit a positive Int.
                val w = be32(data, start + 16).toLong() and 0xFFFFFFFFL
                val h = be32(data, start + 20).toLong() and 0xFFFFFFFFL
                if (w <= 0L || h <= 0L || w > Int.MAX_VALUE.toLong() || h > Int.MAX_VALUE.toLong()) {
                    null
                } else {
                    Pair(w.toInt(), h.toInt())
                }
            } else if (length >= 4 && u8(data, start) == 0xFF && u8(data, start + 1) == 0xD8) {
                // JPEG: FF D8 ... SOF0/SOF2 segment.
                jpegDimensions(data, start, end)
            } else if (length >= 20 &&
                u8(data, start) == 'R'.code &&
                u8(data, start + 1) == 'I'.code &&
                u8(data, start + 2) == 'F'.code &&
                u8(data, start + 3) == 'F'.code &&
                u8(data, start + 8) == 'W'.code &&
                u8(data, start + 9) == 'E'.code &&
                u8(data, start + 10) == 'B'.code &&
                u8(data, start + 11) == 'P'.code
            ) {
                // WebP: RIFF....WEBP.
                webpDimensions(data, start, end)
            } else {
                null
            }
        return dims?.takeIf { it.first > 0 && it.second > 0 }
    }

    private fun jpegDimensions(
        data: ByteArray,
        start: Int,
        end: Int,
    ): Pair<Int, Int>? {
        var pos = start + 2
        while (pos + 4 <= end) {
            if (u8(data, pos) != 0xFF) {
                pos++
                continue
            }
            val marker = u8(data, pos + 1)
            if (marker == 0xFF) {
                pos++
                continue
            }
            if (marker == 0xD8 || marker == 0xD9 || marker == 0x01 || marker in 0xD0..0xD7) {
                pos += 2
                continue
            }
            val segLen = be16(data, pos + 2)
            if (segLen < 2 || pos + 2 + segLen > end) return null
            val isSof = marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC
            if (isSof && pos + 9 <= end) {
                return Pair(be16(data, pos + 7), be16(data, pos + 5))
            }
            pos += 2 + segLen
        }
        return null
    }

    private fun webpDimensions(
        data: ByteArray,
        start: Int,
        end: Int,
    ): Pair<Int, Int>? {
        val fourcc =
            String(
                charArrayOf(
                    data[start + 12].toInt().toChar(),
                    data[start + 13].toInt().toChar(),
                    data[start + 14].toInt().toChar(),
                    data[start + 15].toInt().toChar(),
                ),
            )
        val payload = start + 20
        return when (fourcc) {
            "VP8 " -> {
                if (payload + 10 > end) return null
                Pair(le16(data, payload + 6) and 0x3FFF, le16(data, payload + 8) and 0x3FFF)
            }

            "VP8L" -> {
                if (payload + 5 > end || u8(data, payload) != 0x2F) return null
                val b = le32(data, payload + 1)
                val w = (b and 0x3FFF) + 1
                val h = ((b ushr 14) and 0x3FFF) + 1
                Pair(w, h)
            }

            "VP8X" -> {
                if (payload + 10 > end) return null
                val w = le24(data, payload + 4) + 1
                val h = le24(data, payload + 7) + 1
                Pair(w, h)
            }

            else -> {
                null
            }
        }
    }

    /** Saturating Long addition so hostile accessor counts cannot wrap triangles. */
    private fun saturatingAdd(
        a: Long,
        b: Long,
    ): Long = if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b

    /**
     * Decode the base64 payload of a `data:` URI, bounded to [maxBytes].
     * Returns null for a missing `,` separator, an oversized payload, or
     * malformed base64.
     */
    internal fun decodeDataUriBytes(
        uri: String,
        maxBytes: Int,
    ): ByteArray? {
        val comma = uri.indexOf(',')
        if (comma < 0) return null
        val payload = uri.substring(comma + 1)
        // 4 base64 chars carry 3 bytes; reject before allocating/decoding.
        if (payload.length.toLong() > (maxBytes.toLong() / 3L + 2L) * 4L) return null
        if (payload.isEmpty()) return ByteArray(0)
        val decoded =
            try {
                java.util.Base64
                    .getDecoder()
                    .decode(payload)
            } catch (_: IllegalArgumentException) {
                return null
            }
        if (decoded.size > maxBytes) return null
        return decoded
    }

    private fun u8(
        data: ByteArray,
        index: Int,
    ): Int = data[index].toInt() and 0xFF

    private fun be16(
        data: ByteArray,
        index: Int,
    ): Int = (u8(data, index) shl 8) or u8(data, index + 1)

    private fun be32(
        data: ByteArray,
        index: Int,
    ): Int =
        (u8(data, index) shl 24) or (u8(data, index + 1) shl 16) or
            (u8(data, index + 2) shl 8) or u8(data, index + 3)

    private fun le16(
        data: ByteArray,
        index: Int,
    ): Int = u8(data, index) or (u8(data, index + 1) shl 8)

    private fun le24(
        data: ByteArray,
        index: Int,
    ): Int = u8(data, index) or (u8(data, index + 1) shl 8) or (u8(data, index + 2) shl 16)

    private fun le32(
        data: ByteArray,
        index: Int,
    ): Int = le16(data, index) or (le16(data, index + 2) shl 16)

    /** Extract the JSON chunk text, or null. */
    fun extractJsonChunk(bytes: ByteArray): String? {
        if (bytes.size < 12) return null
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        while (offset + 8 <= bytes.size) {
            val chunkLength = buf.getInt(offset).toLong() and 0xFFFFFFFFL
            val chunkType = buf.getInt(offset + 4)
            val dataStart = offset + 8
            val dataEnd = dataStart + chunkLength
            if (dataEnd > bytes.size.toLong()) return null
            if (chunkType == CHUNK_JSON) {
                return String(bytes, dataStart, chunkLength.toInt(), Charsets.UTF_8)
            }
            offset = dataEnd.toInt()
        }
        return null
    }

    /** Count vertices = max `count` among `type == "VEC3"` accessors. */
    fun countVertices(json: String): Long {
        val root = MiniJson.parse(json) ?: return 0L
        val accessors = (root as? MiniJson.Obj)?.fields?.get("accessors") as? MiniJson.Arr ?: return 0L
        var maxVec3 = 0L
        for (acc in accessors.items) {
            val obj = acc as? MiniJson.Obj ?: continue
            val type = (obj.fields["type"] as? MiniJson.Str)?.value
            val count = (obj.fields["count"] as? MiniJson.Num)?.value?.toLong() ?: continue
            if (type == "VEC3") maxVec3 = maxOf(maxVec3, count)
        }
        return maxVec3
    }
}

/** Minimal JSON parser (no external deps; safe on untrusted input). */
internal object MiniJson {
    sealed interface J

    data class Obj(
        val fields: Map<String, J>,
    ) : J

    data class Arr(
        val items: List<J>,
    ) : J

    data class Str(
        val value: String,
    ) : J

    data class Num(
        val value: Double,
    ) : J

    data class Bool(
        val value: Boolean,
    ) : J

    data object Null : J

    fun parse(text: String): J? =
        try {
            val p = Parser(text)
            p.skipWs()
            val v = p.parseValue(0)
            p.skipWs()
            if (p.i != text.length) throw IllegalStateException("trailing token at ${p.i}")
            v
        } catch (_: Throwable) {
            null
        }

    private class Parser(
        val s: String,
    ) {
        var i = 0

        fun skipWs() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        fun parseValue(depth: Int): J {
            require(depth <= 256) { "json too deep" }
            skipWs()
            if (i >= s.length) throw IllegalStateException("eof")
            return when (s[i]) {
                '{' -> {
                    parseObj(depth)
                }

                '[' -> {
                    parseArr(depth)
                }

                '"' -> {
                    Str(parseString())
                }

                't' -> {
                    expect("true")
                    Bool(true)
                }

                'f' -> {
                    expect("false")
                    Bool(false)
                }

                'n' -> {
                    expect("null")
                    Null
                }

                else -> {
                    parseNum()
                }
            }
        }

        private fun parseObj(depth: Int): Obj {
            i++ // {
            val fields = LinkedHashMap<String, J>()
            skipWs()
            if (i < s.length && s[i] == '}') {
                i++
                return Obj(fields)
            }
            while (i < s.length) {
                skipWs()
                val key = parseString()
                skipWs()
                require(i < s.length && s[i] == ':') { "expected ':'" }
                i++
                val value = parseValue(depth + 1)
                fields[key] = value
                skipWs()
                if (i < s.length && s[i] == ',') {
                    i++
                    continue
                }
                if (i < s.length && s[i] == '}') {
                    i++
                    return Obj(fields)
                }
                throw IllegalStateException("expected ',' or '}'")
            }
            throw IllegalStateException("unterminated object")
        }

        private fun parseArr(depth: Int): Arr {
            i++ // [
            val items = ArrayList<J>()
            skipWs()
            if (i < s.length && s[i] == ']') {
                i++
                return Arr(items)
            }
            while (i < s.length) {
                items.add(parseValue(depth + 1))
                skipWs()
                if (i < s.length && s[i] == ',') {
                    i++
                    continue
                }
                if (i < s.length && s[i] == ']') {
                    i++
                    return Arr(items)
                }
                throw IllegalStateException("expected ',' or ']'")
            }
            throw IllegalStateException("unterminated array")
        }

        private fun parseString(): String {
            require(i < s.length && s[i] == '"') { "expected string" }
            i++
            val sb = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                when (c) {
                    '"' -> {
                        return sb.toString()
                    }

                    '\\' -> {
                        if (i >= s.length) throw IllegalStateException("bad escape")
                        when (val e = s[i++]) {
                            '"' -> {
                                sb.append('"')
                            }

                            '\\' -> {
                                sb.append('\\')
                            }

                            '/' -> {
                                sb.append('/')
                            }

                            'b' -> {
                                sb.append('\b')
                            }

                            'f' -> {
                                sb.append('\u000C')
                            }

                            'n' -> {
                                sb.append('\n')
                            }

                            'r' -> {
                                sb.append('\r')
                            }

                            't' -> {
                                sb.append('\t')
                            }

                            'u' -> {
                                if (i + 4 > s.length) throw IllegalStateException("truncated unicode escape")
                                val hex = s.substring(i, i + 4)
                                if (!hex.all { it.isHexDigit() }) {
                                    throw IllegalStateException("invalid unicode escape")
                                }
                                sb.append(hex.toInt(16).toChar())
                                i += 4
                            }

                            else -> {
                                sb.append(e)
                            }
                        }
                    }

                    else -> {
                        sb.append(c)
                    }
                }
            }
            throw IllegalStateException("unterminated string")
        }

        private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

        private fun parseNum(): Num {
            val start = i
            if (i < s.length && (s[i] == '-' || s[i] == '+')) i++
            while (i < s.length &&
                (s[i].isDigit() || s[i] == '.' || s[i] == 'e' || s[i] == 'E' || s[i] == '+' || s[i] == '-')
            ) {
                i++
            }
            val text = s.substring(start, i)
            return Num(text.toDoubleOrNull() ?: throw IllegalStateException("bad number '$text'"))
        }

        private fun expect(word: String) {
            require(s.regionMatches(i, word, 0, word.length)) { "expected $word" }
            i += word.length
        }
    }
}
