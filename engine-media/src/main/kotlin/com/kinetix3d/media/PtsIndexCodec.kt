/*
 * Kinetix3D Studio — :engine-media
 * Compact little-endian binary `.ptsidx` sidecar for VFR video keyframe/PTS
 * indexes. Layout (mirrors ProjectFileCodec conventions):
 *
 *   magic       4 bytes ASCII "KPTX" (0x4B,0x50,0x54,0x58)
 *   version     2-byte Short LE (VERSION = 1)
 *   crc32       4-byte Int LE — CRC32 over all bytes following crc32
 *               (durationUs + sampleCount + syncCount + syncPtsUs)
 *   durationUs  8-byte Long LE (>= 0)
 *   sampleCount 4-byte Int LE (>= 0)
 *   syncCount   4-byte Int LE (syncPtsUs.size, 0..MAX_SYNC_COUNT)
 *   syncPtsUs   syncCount * 8 bytes sorted Long LE microsecond timestamps
 *
 * HEADER_BYTES = 26. Pure JVM; no Android dependencies.
 */

package com.kinetix3d.media

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32

/**
 * VFR keyframe index for one media source. [syncPtsUs] holds sorted ascending
 * microsecond timestamps of sync (keyframe) samples.
 */
data class PtsIndex(
    val durationUs: Long,
    val sampleCount: Int,
    val syncPtsUs: LongArray,
) {
    /** Content equality for [syncPtsUs] (array-aware replacement for referential equals). */
    fun contentEquals(other: PtsIndex): Boolean =
        durationUs == other.durationUs &&
            sampleCount == other.sampleCount &&
            syncPtsUs.contentEquals(other.syncPtsUs)

    /** Content hash for [syncPtsUs] (array-aware replacement for referential hashCode). */
    fun contentHashCode(): Int {
        var result = durationUs.hashCode()
        result = 31 * result + sampleCount
        result = 31 * result + syncPtsUs.contentHashCode()
        return result
    }

    override fun equals(other: Any?): Boolean = other is PtsIndex && contentEquals(other)

    override fun hashCode(): Int = contentHashCode()

    override fun toString(): String =
        "PtsIndex(durationUs=$durationUs, sampleCount=$sampleCount, syncPtsUs=${syncPtsUs.contentToString()})"
}

object PtsIndexCodec {
    /** "KPTX" magic bytes. */
    val MAGIC: ByteArray = byteArrayOf(0x4B, 0x50, 0x54, 0x58)

    const val VERSION: Int = 1

    /** magic(4) + version(2) + crc32(4) + durationUs(8) + sampleCount(4) + syncCount(4). */
    const val HEADER_BYTES: Int = 26

    /** Byte offset of crc32; CRC32 covers every byte strictly after this field. */
    private const val CRC_OFFSET: Int = 10

    /** Defensive ceiling on syncCount before allocating the output array. */
    const val MAX_SYNC_COUNT: Int = 1_000_000

    /** Encode [index]; syncPtsUs is sorted ascending in the output; CRC32 protects the payload. */
    fun encode(index: PtsIndex): ByteArray {
        require(index.durationUs >= 0L) { "durationUs must be >= 0, got ${index.durationUs}" }
        require(index.sampleCount >= 0) { "sampleCount must be >= 0, got ${index.sampleCount}" }
        require(index.syncPtsUs.size <= MAX_SYNC_COUNT) {
            "syncCount ${index.syncPtsUs.size} exceeds maximum $MAX_SYNC_COUNT"
        }
        val sorted = index.syncPtsUs.copyOf()
        sorted.sort()
        val payloadLen = 8 + 4 + 4 + sorted.size * 8
        val buffer = ByteBuffer.allocate(HEADER_BYTES + sorted.size * 8).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(MAGIC)
        buffer.putShort(VERSION.toShort())
        val crcPos = buffer.position()
        buffer.putInt(0) // crc32 placeholder, patched below
        buffer.putLong(index.durationUs)
        buffer.putInt(index.sampleCount)
        buffer.putInt(sorted.size)
        for (pts in sorted) buffer.putLong(pts)
        val crc = CRC32()
        crc.update(buffer.array(), CRC_OFFSET, payloadLen)
        buffer.putInt(crcPos, crc.value.toInt())
        return buffer.array()
    }

    /** Decode and fully validate [bytes]; throws [IllegalArgumentException] on any corruption. */
    fun decode(bytes: ByteArray): PtsIndex {
        require(bytes.size >= HEADER_BYTES) { "Truncated .ptsidx: ${bytes.size} bytes < $HEADER_BYTES" }
        require(bytes[0] == MAGIC[0] && bytes[1] == MAGIC[1] && bytes[2] == MAGIC[2] && bytes[3] == MAGIC[3]) {
            "Not a .ptsidx file (bad magic)"
        }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.position(4)
        val version = buffer.short.toInt()
        require(version == VERSION) { "Unsupported .ptsidx version $version" }
        val expectedCrc = buffer.int
        val durationUs = buffer.long
        require(durationUs >= 0L) { "durationUs must be >= 0, got $durationUs" }
        val sampleCount = buffer.int
        require(sampleCount >= 0) { "sampleCount must be >= 0, got $sampleCount" }
        val syncCount = buffer.int
        require(syncCount in 0..MAX_SYNC_COUNT) { "syncCount $syncCount out of range 0..$MAX_SYNC_COUNT" }
        // Exact-length check in Long arithmetic BEFORE allocating the output array.
        val expectedSize = HEADER_BYTES.toLong() + syncCount.toLong() * 8L
        require(bytes.size.toLong() == expectedSize) {
            "Length mismatch: got ${bytes.size} bytes, expected $expectedSize for syncCount=$syncCount"
        }
        val actualCrc = CRC32().apply { update(bytes, CRC_OFFSET, bytes.size - CRC_OFFSET) }.value.toInt()
        require(actualCrc == expectedCrc) { "CRC32 mismatch" }
        val sync = LongArray(syncCount)
        for (i in 0 until syncCount) sync[i] = buffer.long
        for (i in 1 until syncCount) {
            require(sync[i] >= sync[i - 1]) { "syncPtsUs not non-decreasing at index $i" }
        }
        return PtsIndex(durationUs = durationUs, sampleCount = sampleCount, syncPtsUs = sync)
    }

    /**
     * Write [index] atomically to [file]: creates parent dirs, writes a unique
     * temp file, fsyncs, then moves ATOMIC_MOVE + REPLACE_EXISTING (falling back
     * only when atomic moves are unsupported); the temp file is deleted in
     * `finally` on error.
     */
    fun writeAtomic(
        file: File,
        index: PtsIndex,
    ): File {
        val parentDir = file.absoluteFile.parentFile ?: File(".")
        parentDir.mkdirs()
        val bytes = encode(index)
        val tmp = Files.createTempFile(parentDir.toPath(), "kinetix-${file.name}.", ".tmp").toFile()
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            try {
                Files.move(
                    tmp.toPath(),
                    file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }
        return file
    }

    /** Read [file], returning null when missing or corrupt. */
    fun readOrNull(file: File): PtsIndex? {
        return try {
            if (!file.isFile) return null
            decode(file.readBytes())
        } catch (e: IllegalArgumentException) {
            null
        } catch (e: IOException) {
            null
        } catch (e: SecurityException) {
            null
        }
    }
}

/** O(log N) lookup over sorted sync timestamps. */
object PtsIndexLookup {
    /**
     * Greatest syncPts <= targetPtsUs. Edge cases: empty array -> 0L;
     * target < first -> first; target >= last -> last; exact match -> target.
     */
    fun nearestSyncBefore(
        syncPtsUs: LongArray,
        targetPtsUs: Long,
    ): Long {
        if (syncPtsUs.isEmpty()) return 0L
        if (targetPtsUs < syncPtsUs.first()) return syncPtsUs.first()
        if (targetPtsUs >= syncPtsUs.last()) return syncPtsUs.last()
        var lo = 0
        var hi = syncPtsUs.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (syncPtsUs[mid] <= targetPtsUs) lo = mid + 1 else hi = mid - 1
        }
        return syncPtsUs[hi]
    }

    /** Overload operating on a decoded [PtsIndex]. */
    fun nearestSyncBefore(
        index: PtsIndex,
        targetPtsUs: Long,
    ): Long = nearestSyncBefore(index.syncPtsUs, targetPtsUs)
}
