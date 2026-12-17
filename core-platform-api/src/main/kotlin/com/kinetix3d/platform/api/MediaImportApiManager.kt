// Kinetix3D Studio - core-platform-api: SAF import + positioned-read fingerprint.

package com.kinetix3d.platform.api

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.FileDescriptor
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest

interface MediaImportApiManager {
    suspend fun openFileDescriptor(uri: Uri): ParcelFileDescriptor

    fun computeFastAssetFingerprint(
        fd: FileDescriptor,
        size: Long,
    ): String
}

enum class ImportSource {
    USER_PICKER,
    SHARE_INTENT,
    RELINK,
}

/**
 * Shared import contract handed to every engine module. The [descriptor] is owned
 * by the caller and must be closed; engines must only use positioned reads on it.
 */
data class ImportedAssetHandle(
    val uri: Uri,
    val descriptor: ParcelFileDescriptor,
    val sha256Header: String?,
    val mimeType: String,
    val sizeBytes: Long,
    val source: ImportSource,
)

/**
 * SAF-backed import manager: fingerprint = SHA-256(size + first/middle/last 64 KiB
 * windows via [Os.pread], which never advances the shared f_pos; `dup()` is banned
 * because POSIX dup shares f_pos). Files <= 192 KiB hash whole. Heuristic, not a
 * content-addressable hash.
 */
class AndroidMediaImportApiManager(
    context: Context,
) : MediaImportApiManager {
    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver

    // Ownership transfers to the caller; closing here would break the import stream.
    @SuppressLint("Recycle")
    override suspend fun openFileDescriptor(uri: Uri): ParcelFileDescriptor =
        withContext(Dispatchers.IO) {
            requireReadableUri(uri)
            val pfd =
                resolver.openFileDescriptor(uri, "r")
                    ?: throw FileNotFoundException("Unable to open a read descriptor for $uri")
            useOrCloseOnFailure(pfd) {
                currentCoroutineContext().ensureActive()
                it
            }
        }

    override fun computeFastAssetFingerprint(
        fd: FileDescriptor,
        size: Long,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        // Spec: [FileByteSize (8 bytes) + First 64 KiB + Middle 64 KiB + Last 64 KiB].
        // The size prefix distinguishes different files whose sampled windows match.
        digest.update(
            ByteBuffer.allocate(Long.SIZE_BYTES).putLong(size).array(),
        )
        if (size <= 0L) return digest.digest().toHexString()

        // Small files are hashed whole in one pass. Three independent 64 KiB
        // windows would otherwise overlap for anything ≤ 192 KiB.
        if (size <= SINGLE_PASS_LIMIT_BYTES) {
            val length = size.toInt()
            val buffer = ByteBuffer.allocate(length)
            val read = readFully(fd, buffer, 0L, length)
            if (read > 0) digest.update(buffer.array(), 0, read)
            return digest.digest().toHexString()
        }

        val window = FINGERPRINT_WINDOW_BYTES
        val offsets = longArrayOf(0L, (size - window) / 2L, size - window).distinct()
        val buffer = ByteBuffer.allocate(window)
        for (offset in offsets) {
            buffer.clear()
            val read = readFully(fd, buffer, offset, window)
            digest.update(buffer.array(), 0, read)
        }
        return digest.digest().toHexString()
    }

    /** Positioned reads until [length] bytes or EOF; returns the bytes read. */
    private fun readFully(
        fd: FileDescriptor,
        buffer: ByteBuffer,
        offset: Long,
        length: Int,
    ): Int {
        var total = 0
        while (total < length) {
            val read =
                try {
                    Os.pread(fd, buffer, offset + total)
                } catch (e: ErrnoException) {
                    if (e.errno == OsConstants.ESPIPE) throw NonSeekableDescriptorException(e)
                    throw IOException("Positioned read failed at offset ${offset + total}", e)
                }
            if (read <= 0) break
            total += read
        }
        return total
    }

    /** Resolves MIME/size, opens the descriptor, fingerprints it; caller owns it. */
    suspend fun inspectAsset(
        uri: Uri,
        source: ImportSource,
    ): ImportedAssetHandle =
        withContext(Dispatchers.IO) {
            requireReadableUri(uri)
            val mimeType = resolver.getType(uri) ?: DEFAULT_MIME_TYPE
            val sizeBytes = resolveSize(uri)
            val descriptor = openFileDescriptor(uri)
            useOrCloseOnFailure(descriptor) { pfd ->
                val header =
                    if (sizeBytes > 0L) {
                        try {
                            computeFastAssetFingerprint(pfd.fileDescriptor, sizeBytes)
                        } catch (_: NonSeekableDescriptorException) {
                            // Stream-only pipe/socket descriptors cannot be positionally read.
                            null
                        }
                    } else {
                        null
                    }
                currentCoroutineContext().ensureActive()
                ImportedAssetHandle(
                    uri = uri,
                    descriptor = pfd,
                    sha256Header = header,
                    mimeType = mimeType,
                    sizeBytes = sizeBytes,
                    source = source,
                )
            }
        }

    private fun resolveSize(uri: Uri): Long =
        resolveAssetSize(
            openAfdLength = {
                resolver.openAssetFileDescriptor(uri, "r")?.use { afd -> afd.length }
            },
            queryOpenableSize = {
                resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIndex >= 0 && cursor.moveToFirst() && !cursor.isNull(sizeIndex)) {
                        cursor.getLong(sizeIndex)
                    } else {
                        null
                    }
                }
            },
        )

    /** SAF URIs must resolve through ContentResolver; raw file paths belong to the relink flow. */
    private fun requireReadableUri(uri: Uri) {
        if (uri.scheme?.lowercase() !in setOf("content", "android.resource")) {
            throw SecurityException("Unsupported URI scheme for media import: ${uri.scheme}")
        }
    }

    private fun ByteArray.toHexString(): String {
        val result = StringBuilder(size * 2)
        for (byte in this) {
            val value = byte.toInt() and 0xFF
            result.append(HEX_DIGITS[value ushr 4])
            result.append(HEX_DIGITS[value and 0x0F])
        }
        return result.toString()
    }

    private companion object {
        const val FINGERPRINT_WINDOW_BYTES = 64 * 1024
        const val SINGLE_PASS_LIMIT_BYTES = 3L * FINGERPRINT_WINDOW_BYTES
        const val DEFAULT_MIME_TYPE = "application/octet-stream"
        val HEX_DIGITS = "0123456789abcdef".toCharArray()
    }
}

/** Runs [block] on [resource], closing it on any throw (incl. cancellation). */
internal inline fun <T : AutoCloseable, R> useOrCloseOnFailure(
    resource: T,
    block: (T) -> R,
): R =
    try {
        block(resource)
    } catch (t: Throwable) {
        runCatching { resource.close() }
        throw t
    }

/**
 * Pure-JVM SAF size resolution: descriptor length first, then OpenableColumns.SIZE,
 * else -1 (UNKNOWN_SIZE). Stream-only providers may throw; cancellation propagates.
 */
fun resolveAssetSize(
    openAfdLength: () -> Long?,
    queryOpenableSize: () -> Long?,
): Long {
    val afdLength =
        try {
            openAfdLength()
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (e::class.java.name == "kotlinx.coroutines.CancellationException") throw e
            null
        }
    if (afdLength != null && afdLength >= 0L) return afdLength
    val queried =
        try {
            queryOpenableSize()
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (e::class.java.name == "kotlinx.coroutines.CancellationException") throw e
            null
        }
    if (queried != null && queried >= 0L) return queried
    return -1L
}

/** A SAF descriptor backed by a pipe/socket cannot serve positioned reads. */
internal class NonSeekableDescriptorException(
    cause: Throwable,
) : IOException("SAF descriptor is not seekable", cause)
