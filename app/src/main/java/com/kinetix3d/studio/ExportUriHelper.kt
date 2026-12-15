/*
 * Kinetix3D Studio — app
 * Export URI plumbing: explicit MIME types for ACTION_VIEW / ACTION_SEND and
 * FileProvider wrapping for legacy file:// export URIs (API 26–28).
 */

package com.kinetix3d.studio

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.util.Locale

object ExportUriHelper {
    /**
     * Pure-JVM MIME inference from the URI path (query/fragment stripped, case-insensitive).
     * Unknown extensions fall back to * / * so the chooser still offers every handler.
     */
    fun inferMimeType(uriString: String): String {
        val path = uriString.substringBefore('?').substringBefore('#')
        val extension = path.substringAfterLast('.', "").lowercase(Locale.US)
        return when (extension) {
            "mp4" -> "video/mp4"
            "wav" -> "audio/wav"
            "gif" -> "image/gif"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "zip" -> "application/zip"
            else -> "*/*"
        }
    }

    /** True for legacy file:// URIs that must be wrapped in FileProvider before sharing. */
    fun isFileUri(uriString: String): Boolean = uriString.trim().startsWith("file:", ignoreCase = true)

    /**
     * Pure share-URI decision used by [resolveShareableUri]: non-file URIs pass
     * through unchanged, file:// URIs must be wrapped by [wrapFile] and yield
     * null when wrapping fails — a raw file:// URI is never shareable on API 24+.
     */
    fun resolveShareableUriString(
        rawUri: String,
        wrapFile: (File) -> String?,
    ): String? {
        if (!isFileUri(rawUri)) return rawUri
        val path = rawUri.trim().substringAfter(':', "").removePrefix("//")
        if (path.isBlank()) return null
        return wrapFile(File(path))
    }

    /**
     * Passes content:// URIs through unchanged and wraps file:// URIs with the
     * app FileProvider. Returns null when wrapping is impossible so callers can
     * never expose a raw file:// URI (FileUriExposedException on API 24+).
     */
    fun resolveShareableUri(
        context: Context,
        rawUri: String,
    ): Uri? =
        resolveShareableUriString(rawUri) { file ->
            runCatching {
                FileProvider
                    .getUriForFile(context, "${context.packageName}.fileprovider", file)
                    .toString()
            }.getOrNull()
        }?.let(Uri::parse)

    /**
     * Resolve the real MIME type: ContentResolver.getType on the resolved
     * content:// URI first (extensionless MediaStore URIs), falling back to
     * path inference (TASK-P0D §3.5).
     */
    fun resolveMimeType(
        context: Context,
        rawUri: String,
        resolvedUri: Uri? = null,
    ): String {
        val queryUri = resolvedUri ?: runCatching { Uri.parse(rawUri) }.getOrNull()
        val resolved =
            queryUri?.let { uri -> runCatching { context.contentResolver.getType(uri) }.getOrNull() }
        return resolved?.takeIf { it.isNotBlank() } ?: inferMimeType(resolvedUri?.toString() ?: rawUri)
    }

    /** ACTION_VIEW intent with an explicit MIME type and read grant; null when the URI is unshareable. */
    fun buildViewIntent(
        context: Context,
        rawUri: String,
    ): Intent? {
        val uri = resolveShareableUri(context, rawUri) ?: return null
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, resolveMimeType(context, rawUri, uri))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** ACTION_SEND intent with an explicit MIME type, stream extra, ClipData and read grant. */
    fun buildShareIntent(
        context: Context,
        rawUri: String,
    ): Intent? {
        val uri = resolveShareableUri(context, rawUri) ?: return null
        return Intent(Intent.ACTION_SEND).apply {
            type = resolveMimeType(context, rawUri, uri)
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
