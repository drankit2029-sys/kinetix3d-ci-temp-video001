/*
 * Kinetix3D Studio — :core-platform-api
 * `.kproj.zip` portable project archive. Zero new dependencies:
 * java.util.zip + pure-Kotlin JSON escaping + com.kinetix3d.model.ProjectFileCodec.
 *
 * Archive layout:
 *   manifest.json  flat JSON {schemaVersion,projectId,assetCount,totalBytes,includeMedia}
 *   project.kproj  exact ProjectFileCodec.encode(projectState) bytes
 *   media/<assetId>.<ext>  (when includeMedia; sorted deterministically by assetId)
 *   assets/<customKey>.<ext>  (stream export only; NodeInput.Literal `.glb`/`.cube`
 *                             custom assets keyed by PortableProjectArchive.customAssetKey)
 *
 * Export writes <outputZip>.tmp + fd.sync + atomic move/rename fallback.
 * Import enforces Zip-Slip guards, MAX_ENTRIES, MAX_UNCOMPRESSED_BYTES,
 * MAX_PROJECT_KPROJ_BYTES, deletes partial extraction on any error.
 *
 * The file APIs ([PortableProjectArchive.exportArchive] /
 * [PortableProjectArchive.importArchive]) are preserved verbatim. The stream
 * APIs ([PortableProjectArchive.exportArchiveToStream] /
 * [PortableProjectArchive.importArchiveFromStream]) add 16 KB chunked,
 * cancellation-safe streaming (caller-owned streams are never closed),
 * `.glb`/`.cube` bundling + literal rebinding across every composition's
 * clips and transitions, and `missingMediaAssetIds` reporting. The SAF
 * bridges ([PortableProjectArchive.exportArchiveToUri] /
 * [PortableProjectArchive.importArchiveFromUri]) layer `content://`
 * resolver access on top, truncating overwritten documents with mode `"wt"`
 * and syncing the file descriptor before returning.
 */

package com.kinetix3d.platform.project

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.webkit.MimeTypeMap
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.ProjectFileCodec
import com.kinetix3d.model.ProjectState
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.CancellationException
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Result of [PortableProjectArchive.exportArchive]. */
data class ExportArchiveResult(
    val archiveFile: File,
    val assetCount: Int,
    val totalUncompressedBytes: Long,
)

/** Result of [PortableProjectArchive.importArchive]. */
data class ImportArchiveResult(
    val projectState: ProjectState,
    val extractedMediaByAssetId: Map<String, File>,
    val targetProjectDir: File,
    val extractedCustomAssetsByKey: Map<String, File> = emptyMap(),
    val missingMediaAssetIds: List<String> = emptyList(),
)

/** Summary of [PortableProjectArchive.exportArchiveToStream] / SAF export. */
data class ExportArchiveSummary(
    val assetCount: Int,
    val customAssetCount: Int,
    val totalUncompressedBytes: Long,
)

/**
 * Re-openable byte source for archive export. The stream APIs open each
 * source exactly once per export; [extension] decides the zip entry suffix
 * (leading `.` optional, case-insensitive, blank falls back to `"bin"`) and
 * [declaredSizeBytes] (when known) feeds the manifest + fail-fast size check.
 */
interface ArchiveStreamSource {
    val extension: String
    val declaredSizeBytes: Long?
        get() = null

    fun openInputStream(): InputStream
}

/** [ArchiveStreamSource] backed by a plain [File]. */
class FileArchiveStreamSource(
    private val file: File,
) : ArchiveStreamSource {
    override val extension: String
        get() = file.extension.lowercase().ifBlank { "bin" }

    override val declaredSizeBytes: Long
        get() = file.length()

    override fun openInputStream(): InputStream = FileInputStream(file)
}

/**
 * [ArchiveStreamSource] backed by a SAF `content://` [uri]. The extension is
 * derived from `OpenableColumns.DISPLAY_NAME` when it carries one, else from
 * the resolver MIME type via [MimeTypeMap], else `"bin"` — numeric SAF
 * document ids expose neither a name suffix nor a path extension. The
 * declared size comes from [android.content.resolver.AssetFileDescriptor]
 * length (null when unknown).
 */
class UriArchiveStreamSource(
    context: Context,
    private val uri: Uri,
) : ArchiveStreamSource {
    private val resolver: ContentResolver = context.applicationContext.contentResolver

    override val extension: String by lazy { deriveExtension() }

    override val declaredSizeBytes: Long? by lazy {
        val afdLength =
            runCatching { resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull()
        val columnSize =
            runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
                }
            }.getOrNull()
        ArchiveUriReadabilityPolicy.resolveDeclaredSizeBytes(afdLength, columnSize)
    }

    override fun openInputStream(): InputStream =
        resolver.openInputStream(uri) ?: throw IOException("Unable to open stream for $uri")

    private fun deriveExtension(): String {
        val displayName =
            runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            }.getOrNull()
        val fromName = displayName?.substringAfterLast('.', "")?.lowercase()?.sanitizeExtension()
        if (!fromName.isNullOrBlank()) return fromName
        val mime = runCatching { resolver.getType(uri) }.getOrNull()
        val fromMime =
            mime?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }?.lowercase()?.sanitizeExtension()
        return if (!fromMime.isNullOrBlank()) fromMime else "bin"
    }
}

private fun String.sanitizeExtension(): String =
    trim()
        .trimStart('.')
        .lowercase()
        .filter { it.isLetterOrDigit() }

/**
 * Pure-Kotlin SAF policy for archive URIs (TASK-034 §2.5). Stream-only SAF
 * providers expose no AssetFileDescriptor, so readability and declared size
 * must fall back to the open stream / OpenableColumns instead of reporting
 * the archive as unreadable or sizeless.
 */
object ArchiveUriReadabilityPolicy {
    fun resolveDeclaredSizeBytes(
        afdLength: Long?,
        openableColumnSize: Long?,
    ): Long? = afdLength?.takeIf { it >= 0L } ?: openableColumnSize?.takeIf { it >= 0L }

    fun isSafUriReadable(
        afdAvailable: Boolean,
        streamAvailable: Boolean,
    ): Boolean = afdAvailable || streamAvailable
}

object PortableProjectArchive {
    const val SCHEMA_VERSION: Int = 1

    /** Max total uncompressed bytes across all entries (512 MB). */
    const val MAX_UNCOMPRESSED_BYTES: Long = 512L * 1024L * 1024L

    /** Max number of zip entries. */
    const val MAX_ENTRIES: Int = 256

    /** Max uncompressed size of project.kproj (32 MB). */
    const val MAX_PROJECT_KPROJ_BYTES: Long = 32L * 1024L * 1024L

    const val MANIFEST_ENTRY: String = "manifest.json"
    const val PROJECT_ENTRY: String = "project.kproj"
    const val MEDIA_PREFIX: String = "media/"
    const val ASSETS_PREFIX: String = "assets/"

    private const val COPY_BUFFER_BYTES: Int = 16 * 1024

    /**
     * Export [projectState] + media into `.kproj.zip` at [outputZip], atomically.
     * Rejects blank/NUL assetIds, assetIds containing `/`, `\`, `..`, missing
     * sources (when [includeMedia]), too many entries, or cumulative
     * uncompressed size > [maxUncompressedBytes].
     */
    fun exportArchive(
        projectState: ProjectState,
        mediaFilesByAssetId: Map<String, File>,
        outputZip: File,
        includeMedia: Boolean = true,
        maxUncompressedBytes: Long = MAX_UNCOMPRESSED_BYTES,
    ): ExportArchiveResult {
        outputZip.parentFile?.mkdirs()

        data class MediaItem(
            val assetId: String,
            val source: File,
            val entryName: String,
            val sizeBytes: Long,
        )

        val media = mutableListOf<MediaItem>()
        // assetId keys are always validated; sources are only read when includeMedia == true.
        for ((assetId, source) in mediaFilesByAssetId) {
            validateAssetId(assetId)
            if (includeMedia) {
                require(source.isFile) { "Media source is not a file: ${source.path} (assetId=$assetId)" }
                val ext = source.extension.lowercase().ifBlank { "bin" }
                media.add(
                    MediaItem(
                        assetId = assetId,
                        source = source,
                        entryName = "$MEDIA_PREFIX$assetId.$ext",
                        sizeBytes = source.length(),
                    ),
                )
            }
        }
        if (includeMedia) {
            media.sortBy { it.assetId }
        }

        val kprojBytes = ProjectFileCodec.encode(projectState)

        // Entry count: manifest.json + project.kproj + media entries.
        val entryCount = 2 + media.size
        require(entryCount <= MAX_ENTRIES) { "Too many zip entries: $entryCount > $MAX_ENTRIES" }

        // totalBytes in manifest = project.kproj + media (manifest itself cannot contain its own size).
        val payloadBytes = kprojBytes.size.toLong() + media.sumOf { it.sizeBytes }
        val manifestBytes =
            buildManifest(
                projectId = projectState.projectId,
                assetCount = media.size,
                totalBytes = payloadBytes,
                includeMedia = includeMedia,
            ).toByteArray(Charsets.UTF_8)

        val totalUncompressedBytes = manifestBytes.size.toLong() + payloadBytes
        require(totalUncompressedBytes <= maxUncompressedBytes) {
            "Cumulative uncompressed size $totalUncompressedBytes exceeds maxUncompressedBytes=$maxUncompressedBytes"
        }

        // Unique temp name: concurrent exports to the same output never collide.
        val tmp = File.createTempFile("kinetix-${outputZip.name}.", ".tmp", outputZip.absoluteFile.parentFile)
        var writtenUncompressedBytes = manifestBytes.size.toLong() + kprojBytes.size.toLong()
        try {
            val raw = FileOutputStream(tmp)
            val buffered = BufferedOutputStream(raw)
            val zos = ZipOutputStream(buffered)
            try {
                writeEntry(zos, MANIFEST_ENTRY, manifestBytes)
                writeEntry(zos, PROJECT_ENTRY, kprojBytes)
                for (item in media) {
                    zos.putNextEntry(ZipEntry(item.entryName))
                    FileInputStream(item.source).use { input ->
                        val buffer = ByteArray(COPY_BUFFER_BYTES)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            if (n == 0) continue
                            // Live counter: source.length() is stale if the file grows mid-copy.
                            writtenUncompressedBytes += n
                            require(writtenUncompressedBytes <= maxUncompressedBytes) {
                                "Cumulative uncompressed size $writtenUncompressedBytes exceeds " +
                                    "maxUncompressedBytes=$maxUncompressedBytes"
                            }
                            zos.write(buffer, 0, n)
                        }
                    }
                    zos.closeEntry()
                }
                zos.finish()
                zos.flush()
                buffered.flush()
                raw.fd.sync()
            } finally {
                runCatching { zos.close() }
            }
            moveAtomically(tmp, outputZip)
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }

        return ExportArchiveResult(
            archiveFile = outputZip,
            assetCount = media.size,
            totalUncompressedBytes = writtenUncompressedBytes,
        )
    }

    /**
     * Import a `.kproj.zip` from [inputZip] into [targetProjectDir].
     * Streams entries (never trusting ZipEntry.size); enforces Zip-Slip,
     * [maxEntries], [maxUncompressedBytes], [MAX_PROJECT_KPROJ_BYTES];
     * decodes project.kproj via [ProjectFileCodec]; rebinds mediaPool entries
     * whose `media/<assetId>.<ext>` was extracted (uri -> extracted path,
     * proxyUri -> null). On any error, partially extracted files are deleted.
     */
    fun importArchive(
        inputZip: File,
        targetProjectDir: File,
        maxUncompressedBytes: Long = MAX_UNCOMPRESSED_BYTES,
        maxEntries: Int = MAX_ENTRIES,
    ): ImportArchiveResult {
        val createdFiles = mutableListOf<File>()
        val createdDirs = mutableListOf<File>()
        mkdirsTracked(targetProjectDir, createdDirs)
        val baseCanonical = canonicalPathOrSecurity(targetProjectDir, targetProjectDir.path)
        val baseWithSep = baseCanonical + File.separator

        val extractedMedia = LinkedHashMap<String, File>()
        val rawMediaEntries = LinkedHashMap<String, File>()
        var entryCount = 0
        var totalRead = 0L
        var kprojFile: File? = null

        try {
            ZipInputStream(BufferedInputStream(FileInputStream(inputZip))).use { zis ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    val entry: ZipEntry = zis.nextEntry ?: break
                    entryCount++
                    if (entryCount > maxEntries) {
                        throw IllegalArgumentException("Too many zip entries: $entryCount > $maxEntries")
                    }

                    val name = entry.name
                    // ---- Zip-Slip guard (before any extraction / mkdirs / FileOutputStream) ----
                    requireSecureEntryName(name, targetProjectDir, baseCanonical, baseWithSep)
                    val target = File(targetProjectDir, name)

                    if (entry.isDirectory) {
                        mkdirsTracked(target, createdDirs)
                        zis.closeEntry()
                        continue
                    }

                    target.parentFile?.let { mkdirsTracked(it, createdDirs) }
                    createdFiles.add(target)
                    var entryBytes = 0L
                    FileOutputStream(target).use { out ->
                        while (true) {
                            val n = zis.read(buffer)
                            if (n < 0) break
                            if (n == 0) continue
                            totalRead += n.toLong()
                            if (totalRead > maxUncompressedBytes) {
                                throw IllegalArgumentException(
                                    "Zip-bomb: total decompressed bytes $totalRead > maxUncompressedBytes=$maxUncompressedBytes",
                                )
                            }
                            entryBytes += n.toLong()
                            if (name == PROJECT_ENTRY && entryBytes > MAX_PROJECT_KPROJ_BYTES) {
                                throw IllegalArgumentException(
                                    "project.kproj exceeds MAX_PROJECT_KPROJ_BYTES=$MAX_PROJECT_KPROJ_BYTES",
                                )
                            }
                            out.write(buffer, 0, n)
                        }
                        out.flush()
                    }
                    zis.closeEntry()

                    if (name == PROJECT_ENTRY) kprojFile = target
                    if (name.startsWith(MEDIA_PREFIX)) {
                        val relative = name.removePrefix(MEDIA_PREFIX)
                        if (relative.isNotEmpty() && target.isFile) rawMediaEntries[relative] = target
                    }
                }
            }

            // ---- project.kproj presence + decode ----
            val kproj = kprojFile ?: throw IllegalArgumentException("Archive is missing $PROJECT_ENTRY")
            if (!kproj.isFile) throw IllegalArgumentException("Archive is missing $PROJECT_ENTRY")
            val kprojSize = kproj.length()
            if (kprojSize > MAX_PROJECT_KPROJ_BYTES) {
                throw IllegalArgumentException("project.kproj exceeds MAX_PROJECT_KPROJ_BYTES=$MAX_PROJECT_KPROJ_BYTES")
            }
            val kprojBytes = kproj.readBytes()
            val projectState = decodeProject(kprojBytes)

            // ---- canonicalize extracted media keys (dot-containing asset IDs) ----
            val knownMediaKeys = projectState.mediaPool.keys + projectState.mediaPool.values.map { it.assetId }
            for ((relative, target) in rawMediaEntries) {
                extractedMedia[resolveArchiveEntryKey(relative, knownMediaKeys)] = target
            }

            // ---- rebind mediaPool ----
            val rebound =
                projectState.mediaPool.entries
                    .associate { (key, descriptor) ->
                        val extracted = extractedMedia[key] ?: extractedMedia[descriptor.assetId]
                        if (extracted != null) {
                            key to descriptor.copy(uri = extracted.absolutePath, proxyUri = null)
                        } else {
                            key to descriptor
                        }
                    }.toPersistentMap()

            return ImportArchiveResult(
                projectState = projectState.copy(mediaPool = rebound),
                extractedMediaByAssetId = extractedMedia,
                targetProjectDir = targetProjectDir,
            )
        } catch (t: Throwable) {
            // Delete any partially extracted files/directories written by this call before rethrowing.
            deleteCreated(createdFiles, createdDirs)
            when (t) {
                is CancellationException -> throw t
                is Error -> throw t
                is IllegalArgumentException -> throw t
                is SecurityException -> throw t
                else -> throw IllegalArgumentException("Failed to import archive ${inputZip.path}", t)
            }
        }
    }

    /**
     * Canonical key for a `NodeInput.Literal` `.glb`/`.cube` custom asset:
     * `"${compId}__${ownerId}__${nodeId}__${inputKey}"` with every character
     * outside `[A-Za-z0-9_-]` replaced by `_`. [ownerId] is the clipId for
     * clip graphs and the transitionId for transition graphs.
     */
    fun customAssetKey(
        compId: String,
        ownerId: String,
        nodeId: String,
        inputKey: String,
    ): String = "${compId}__${ownerId}__${nodeId}__$inputKey".replace(Regex("[^A-Za-z0-9_-]"), "_")

    /**
     * Resolves one extracted archive entry (path relative to `media/` or
     * `assets/`, extension included) to exactly one canonical key:
     * 1. the whole relative name when it is a [knownKeys] entry (dot-containing
     *    IDs with no extension, e.g. `clip.v1`);
     * 2. otherwise its extension-stripped stem when the stem is known
     *    (`clip.v1.mp4` -> `clip.v1`);
     * 3. otherwise the stem (or the relative name when there is no dot), preserving extra entries.
     */
    fun resolveArchiveEntryKey(
        relative: String,
        knownKeys: Set<String> = emptySet(),
    ): String {
        if (relative in knownKeys) return relative
        val stem = relative.substringBeforeLast('.', "")
        return if (stem.isNotEmpty() && stem in knownKeys) stem else stem.ifEmpty { relative }
    }

    /**
     * Stream export: writes manifest + project + media + custom assets to
     * caller-owned [outputStream] in 16 KB chunks, checking [isCancelled]
     * before every entry and every chunk. On cancellation (or a close-on-
     * cancel failure while cancelled) throws [CancellationException]; the
     * caller's stream is finished (`zos.finish()` + flush) but NEVER closed.
     * The manifest's `totalBytes` uses declared source sizes (0 when
     * undeclared); the [maxUncompressedBytes] cap is additionally enforced
     * live while copying.
     */
    fun exportArchiveToStream(
        projectState: ProjectState,
        mediaSourcesByAssetId: Map<String, ArchiveStreamSource>,
        outputStream: OutputStream,
        customAssetSources: Map<String, ArchiveStreamSource> = emptyMap(),
        includeMedia: Boolean = true,
        maxUncompressedBytes: Long = MAX_UNCOMPRESSED_BYTES,
        isCancelled: () -> Boolean = { false },
    ): ExportArchiveSummary {
        // assetId / custom keys are always validated; sources are only read when includeMedia == true.
        for (assetId in mediaSourcesByAssetId.keys) validateAssetId(assetId)
        for (key in customAssetSources.keys) validateAssetId(key)

        val mediaItems = mutableListOf<StreamEntryItem>()
        val customItems = mutableListOf<StreamEntryItem>()
        if (includeMedia) {
            for ((assetId, source) in mediaSourcesByAssetId) {
                mediaItems.add(
                    StreamEntryItem(
                        key = assetId,
                        source = source,
                        entryName = "$MEDIA_PREFIX$assetId.${source.normalizedExtension()}",
                    ),
                )
            }
            mediaItems.sortBy { it.key }
            for ((key, source) in customAssetSources) {
                customItems.add(
                    StreamEntryItem(
                        key = key,
                        source = source,
                        entryName = "$ASSETS_PREFIX$key.${source.normalizedExtension()}",
                    ),
                )
            }
            customItems.sortBy { it.key }
        }

        val kprojBytes = ProjectFileCodec.encode(projectState)

        // Entry count: manifest.json + project.kproj + media + custom entries.
        val entryCount = 2 + mediaItems.size + customItems.size
        require(entryCount <= MAX_ENTRIES) { "Too many zip entries: $entryCount > $MAX_ENTRIES" }

        // totalBytes in manifest = project.kproj + declared media/custom sizes
        // (manifest itself cannot contain its own size).
        val declaredPayloadBytes =
            kprojBytes.size.toLong() +
                mediaItems.sumOf { it.source.declaredSizeBytes ?: 0L } +
                customItems.sumOf { it.source.declaredSizeBytes ?: 0L }
        val manifestBytes =
            buildManifest(
                projectId = projectState.projectId,
                assetCount = mediaItems.size,
                totalBytes = declaredPayloadBytes,
                includeMedia = includeMedia,
            ).toByteArray(Charsets.UTF_8)

        // The fixed manifest + project entries are always checked, even when media
        // sizes are undeclared: a cap below them can never succeed.
        val fixedUncompressedBytes = manifestBytes.size.toLong() + kprojBytes.size.toLong()
        require(fixedUncompressedBytes <= maxUncompressedBytes) {
            "Cumulative uncompressed size $fixedUncompressedBytes exceeds maxUncompressedBytes=$maxUncompressedBytes"
        }
        // Fail fast before writing anything when every size is declared.
        val allDeclared =
            mediaItems.all { it.source.declaredSizeBytes != null } &&
                customItems.all { it.source.declaredSizeBytes != null }
        val declaredTotalUncompressedBytes = manifestBytes.size.toLong() + declaredPayloadBytes
        if (allDeclared) {
            require(declaredTotalUncompressedBytes <= maxUncompressedBytes) {
                "Cumulative uncompressed size $declaredTotalUncompressedBytes exceeds " +
                    "maxUncompressedBytes=$maxUncompressedBytes"
            }
        }

        var totalUncompressedBytes = fixedUncompressedBytes
        // NonClosing wrapper: zos.close() frees the native Deflater while the caller's stream stays open.
        val zos = ZipOutputStream(NonClosingOutputStream(BufferedOutputStream(outputStream)))
        try {
            checkNotCancelled(isCancelled)
            writeEntry(zos, MANIFEST_ENTRY, manifestBytes)
            checkNotCancelled(isCancelled)
            writeEntry(zos, PROJECT_ENTRY, kprojBytes)
            for (item in mediaItems + customItems) {
                checkNotCancelled(isCancelled)
                zos.putNextEntry(ZipEntry(item.entryName))
                copyStreamChunked(item.source.openInputStream(), zos, isCancelled) { n ->
                    totalUncompressedBytes += n.toLong()
                    require(totalUncompressedBytes <= maxUncompressedBytes) {
                        "Cumulative uncompressed size $totalUncompressedBytes exceeds " +
                            "maxUncompressedBytes=$maxUncompressedBytes"
                    }
                }
                zos.closeEntry()
            }
            zos.finish()
            zos.flush()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Exception) {
            if (isCancelled()) throw CancellationException("Archive export cancelled", t)
            throw t
        } finally {
            runCatching { zos.close() }
        }

        return ExportArchiveSummary(
            assetCount = mediaItems.size,
            customAssetCount = customItems.size,
            totalUncompressedBytes = totalUncompressedBytes,
        )
    }

    /**
     * Stream import from caller-owned [inputStream] (never closed here).
     * Mirrors [importArchive] guards (Zip-Slip, entry/size caps, partial-file
     * cleanup) in 16 KB chunks with [isCancelled] checks, additionally
     * extracting `assets/<key>.<ext>` custom assets, rebinding matching
     * `NodeInput.Literal` `.glb`/`.cube` values in every composition's clips
     * and transitions to the extracted absolute paths, and reporting
     * [ImportArchiveResult.missingMediaAssetIds] for pool entries that were
     * neither extracted nor readable via [uriReadable].
     */
    fun importArchiveFromStream(
        inputStream: InputStream,
        targetProjectDir: File,
        maxUncompressedBytes: Long = MAX_UNCOMPRESSED_BYTES,
        maxEntries: Int = MAX_ENTRIES,
        isCancelled: () -> Boolean = { false },
        uriReadable: (String) -> Boolean = { uri -> defaultUriReadable(uri) },
    ): ImportArchiveResult {
        val createdFiles = mutableListOf<File>()
        val createdDirs = mutableListOf<File>()
        mkdirsTracked(targetProjectDir, createdDirs)
        val baseCanonical = canonicalPathOrSecurity(targetProjectDir, targetProjectDir.path)
        val baseWithSep = baseCanonical + File.separator

        val extractedMedia = LinkedHashMap<String, File>()
        val extractedCustomAssets = LinkedHashMap<String, File>()
        val rawMediaEntries = LinkedHashMap<String, File>()
        val rawCustomAssetEntries = LinkedHashMap<String, File>()
        var entryCount = 0
        var totalRead = 0L
        var kprojFile: File? = null

        // Caller owns inputStream: NonClosingInputStream keeps it open while zis.close() frees the Inflater.
        val zis = ZipInputStream(NonClosingInputStream(BufferedInputStream(inputStream)))
        try {
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                checkNotCancelled(isCancelled)
                val entry: ZipEntry = zis.nextEntry ?: break
                entryCount++
                if (entryCount > maxEntries) {
                    throw IllegalArgumentException("Too many zip entries: $entryCount > $maxEntries")
                }

                val name = entry.name
                // ---- Zip-Slip guard (before any extraction / mkdirs / FileOutputStream) ----
                requireSecureEntryName(name, targetProjectDir, baseCanonical, baseWithSep)
                val target = File(targetProjectDir, name)

                if (entry.isDirectory) {
                    mkdirsTracked(target, createdDirs)
                    zis.closeEntry()
                    continue
                }

                target.parentFile?.let { mkdirsTracked(it, createdDirs) }
                createdFiles.add(target)
                var entryBytes = 0L
                FileOutputStream(target).use { out ->
                    while (true) {
                        checkNotCancelled(isCancelled)
                        val n = zis.read(buffer)
                        if (n < 0) break
                        if (n == 0) continue
                        totalRead += n.toLong()
                        if (totalRead > maxUncompressedBytes) {
                            throw IllegalArgumentException(
                                "Zip-bomb: total decompressed bytes $totalRead > maxUncompressedBytes=$maxUncompressedBytes",
                            )
                        }
                        entryBytes += n.toLong()
                        if (name == PROJECT_ENTRY && entryBytes > MAX_PROJECT_KPROJ_BYTES) {
                            throw IllegalArgumentException(
                                "project.kproj exceeds MAX_PROJECT_KPROJ_BYTES=$MAX_PROJECT_KPROJ_BYTES",
                            )
                        }
                        out.write(buffer, 0, n)
                    }
                    out.flush()
                }
                zis.closeEntry()

                if (name == PROJECT_ENTRY) kprojFile = target
                if (name.startsWith(MEDIA_PREFIX)) {
                    val relative = name.removePrefix(MEDIA_PREFIX)
                    if (relative.isNotEmpty() && target.isFile) rawMediaEntries[relative] = target
                }
                if (name.startsWith(ASSETS_PREFIX)) {
                    val relative = name.removePrefix(ASSETS_PREFIX)
                    if (relative.isNotEmpty() && target.isFile) rawCustomAssetEntries[relative] = target
                }
            }

            // ---- project.kproj presence + decode ----
            val kproj = kprojFile ?: throw IllegalArgumentException("Archive is missing $PROJECT_ENTRY")
            if (!kproj.isFile) throw IllegalArgumentException("Archive is missing $PROJECT_ENTRY")
            val kprojSize = kproj.length()
            if (kprojSize > MAX_PROJECT_KPROJ_BYTES) {
                throw IllegalArgumentException("project.kproj exceeds MAX_PROJECT_KPROJ_BYTES=$MAX_PROJECT_KPROJ_BYTES")
            }
            val kprojBytes = kproj.readBytes()
            val decoded = decodeProject(kprojBytes)

            // ---- canonicalize extracted keys (dot-containing IDs, one key per file) ----
            val knownMediaKeys = decoded.mediaPool.keys + decoded.mediaPool.values.map { it.assetId }
            for ((relative, target) in rawMediaEntries) {
                extractedMedia[resolveArchiveEntryKey(relative, knownMediaKeys)] = target
            }
            val knownCustomAssetKeys = customAssetKeysOf(decoded)
            for ((relative, target) in rawCustomAssetEntries) {
                extractedCustomAssets[resolveArchiveEntryKey(relative, knownCustomAssetKeys)] = target
            }

            // ---- rebind mediaPool ----
            val rebound =
                decoded.mediaPool.entries
                    .associate { (key, descriptor) ->
                        val extracted = extractedMedia[key] ?: extractedMedia[descriptor.assetId]
                        if (extracted != null) {
                            key to descriptor.copy(uri = extracted.absolutePath, proxyUri = null)
                        } else {
                            key to descriptor
                        }
                    }.toPersistentMap()

            // ---- missing media: neither extracted nor still readable ----
            val missingMediaAssetIds =
                rebound.entries
                    .filter { (key, descriptor) ->
                        val wasExtracted = key in extractedMedia || descriptor.assetId in extractedMedia
                        !wasExtracted && !uriReadable(descriptor.uri)
                    }.map { it.key }

            // ---- rebind NodeInput.Literal .glb/.cube custom assets ----
            val reboundState =
                rebindCustomLiterals(decoded.copy(mediaPool = rebound), extractedCustomAssets)

            return ImportArchiveResult(
                projectState = reboundState,
                extractedMediaByAssetId = extractedMedia,
                targetProjectDir = targetProjectDir,
                extractedCustomAssetsByKey = extractedCustomAssets,
                missingMediaAssetIds = missingMediaAssetIds,
            )
        } catch (t: Throwable) {
            // Delete any partially extracted files/directories written by this call before rethrowing.
            deleteCreated(createdFiles, createdDirs)
            if (t is CancellationException) throw t
            if (isCancelled()) throw CancellationException("Archive import cancelled", t)
            when (t) {
                is Error -> throw t
                is IllegalArgumentException -> throw t
                is SecurityException -> throw t
                else -> throw IllegalArgumentException("Failed to import archive stream", t)
            }
        } finally {
            // Frees the native Inflater; NonClosingInputStream keeps the caller's stream open.
            runCatching { zis.close() }
        }
    }

    /**
     * SAF export bridge: opens [outputUri] with mode `"wt"` (truncates an
     * overwritten document cleanly on API 29+), registers the
     * [ParcelFileDescriptor] via [onOpenCloseable] (cleared with `null` in
     * `finally`), streams via [exportArchiveToStream], then flushes and
     * `fd.sync()`s before returning.
     */
    fun exportArchiveToUri(
        context: Context,
        projectState: ProjectState,
        outputUri: Uri,
        includeMedia: Boolean = true,
        maxUncompressedBytes: Long = MAX_UNCOMPRESSED_BYTES,
        isCancelled: () -> Boolean = { false },
        onOpenCloseable: (Closeable?) -> Unit = {},
        mediaSourcesByAssetId: Map<String, ArchiveStreamSource> = emptyMap(),
        customAssetSources: Map<String, ArchiveStreamSource> = emptyMap(),
    ): ExportArchiveSummary {
        val resolver = context.contentResolver
        val pfd: ParcelFileDescriptor =
            resolver.openFileDescriptor(outputUri, "wt")
                ?: throw IOException("Unable to open output document $outputUri")
        onOpenCloseable(pfd)
        try {
            val fos = FileOutputStream(pfd.fileDescriptor)
            val bos = BufferedOutputStream(fos)
            try {
                val summary =
                    exportArchiveToStream(
                        projectState = projectState,
                        mediaSourcesByAssetId = mediaSourcesByAssetId,
                        outputStream = bos,
                        customAssetSources = customAssetSources,
                        includeMedia = includeMedia,
                        maxUncompressedBytes = maxUncompressedBytes,
                        isCancelled = isCancelled,
                    )
                bos.flush()
                fos.flush()
                fsyncOrThrow(fos.fd, outputUri)
                return summary
            } finally {
                runCatching { bos.close() }
            }
        } finally {
            runCatching { pfd.close() }
            onOpenCloseable(null)
        }
    }

    /**
     * SAF import bridge: opens [inputUri] via the content resolver, registers
     * the stream via [onOpenCloseable] (cleared with `null` in `finally`),
     * imports via [importArchiveFromStream] with a SAF-aware `uriReadable`
     * (`openAssetFileDescriptor` probe for `content://`/`file://`,
     * `File.isFile` otherwise).
     */
    fun importArchiveFromUri(
        context: Context,
        inputUri: Uri,
        targetProjectDir: File,
        maxUncompressedBytes: Long = MAX_UNCOMPRESSED_BYTES,
        maxEntries: Int = MAX_ENTRIES,
        isCancelled: () -> Boolean = { false },
        onOpenCloseable: (Closeable?) -> Unit = {},
    ): ImportArchiveResult {
        val resolver = context.contentResolver
        val inputStream: InputStream =
            resolver.openInputStream(inputUri) ?: throw IOException("Unable to open input document $inputUri")
        onOpenCloseable(inputStream)
        try {
            return importArchiveFromStream(
                inputStream = inputStream,
                targetProjectDir = targetProjectDir,
                maxUncompressedBytes = maxUncompressedBytes,
                maxEntries = maxEntries,
                isCancelled = isCancelled,
                uriReadable = safUriReadable(resolver),
            )
        } finally {
            runCatching { inputStream.close() }
            onOpenCloseable(null)
        }
    }

    // ---- internals ----------------------------------------------------------

    private fun decodeProject(kprojBytes: ByteArray): ProjectState =
        try {
            ProjectFileCodec.decode(kprojBytes)
        } catch (t: IllegalArgumentException) {
            throw IllegalArgumentException("Corrupt project.kproj", t)
        } catch (t: Exception) {
            throw IllegalArgumentException("Corrupt project.kproj", t)
        }

    /** One pending zip entry for stream export (media or custom asset). */
    private data class StreamEntryItem(
        val key: String,
        val source: ArchiveStreamSource,
        val entryName: String,
    )

    private fun ArchiveStreamSource.normalizedExtension(): String = extension.sanitizeExtension().ifBlank { "bin" }

    private fun checkNotCancelled(isCancelled: () -> Boolean) {
        if (isCancelled()) throw CancellationException("Archive stream cancelled")
    }

    /** Copy [input] to [output] in 16 KB chunks, checking cancellation before every chunk. */
    private fun copyStreamChunked(
        input: InputStream,
        output: OutputStream,
        isCancelled: () -> Boolean,
        onChunk: (Int) -> Unit,
    ) {
        input.use { src ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                checkNotCancelled(isCancelled)
                val n = src.read(buffer)
                if (n < 0) break
                if (n == 0) continue
                output.write(buffer, 0, n)
                onChunk(n)
            }
        }
    }

    /** Pure-JVM readability probe for [importArchiveFromStream]'s default `uriReadable`. */
    private fun defaultUriReadable(uri: String): Boolean =
        when {
            uri.startsWith("content://") -> false
            uri.startsWith("file://") -> File(uri.removePrefix("file://")).isFile
            else -> File(uri).isFile
        }

    /** SAF-aware readability probe: AFD or stream for `content://`/`file://`, `File.isFile` otherwise. */
    private fun safUriReadable(resolver: ContentResolver): (String) -> Boolean =
        { uri ->
            if (uri.startsWith("content://") || uri.startsWith("file://")) {
                val parsed = Uri.parse(uri)
                val afdAvailable =
                    runCatching { resolver.openAssetFileDescriptor(parsed, "r")?.use { true } ?: false }
                        .getOrDefault(false)
                val streamAvailable =
                    if (afdAvailable) {
                        false
                    } else {
                        runCatching { resolver.openInputStream(parsed)?.use { true } ?: false }.getOrDefault(false)
                    }
                ArchiveUriReadabilityPolicy.isSafUriReadable(afdAvailable, streamAvailable)
            } else {
                File(uri).isFile
            }
        }

    /**
     * Rewrite every `NodeInput.Literal` input whose [customAssetKey] was
     * extracted to the extracted file's absolute path, across all compositions'
     * clips (owner = clipId) and transitions (owner = transitionId). Matching is
     * by canonical key only (never by file extension), so extensionless
     * `content://` custom assets round-trip too. Unmatched literals are untouched.
     */
    private fun rebindCustomLiterals(
        projectState: ProjectState,
        extractedCustomAssets: Map<String, File>,
    ): ProjectState {
        if (extractedCustomAssets.isEmpty()) return projectState
        val newCompositions =
            projectState.compositions.entries
                .associate { (compId, comp) ->
                    val newClips =
                        comp.clips.entries
                            .associate { (clipId, clip) ->
                                clipId to
                                    clip.copy(
                                        nodeGraph =
                                            rewireGraphLiterals(
                                                clip.nodeGraph,
                                                compId,
                                                clipId,
                                                extractedCustomAssets,
                                            ),
                                    )
                            }.toPersistentMap()
                    val newTransitions =
                        comp.transitions
                            .map { transition ->
                                transition.copy(
                                    nodeGraph =
                                        rewireGraphLiterals(
                                            transition.nodeGraph,
                                            compId,
                                            transition.transitionId,
                                            extractedCustomAssets,
                                        ),
                                )
                            }.toPersistentList()
                    compId to comp.copy(clips = newClips, transitions = newTransitions)
                }.toPersistentMap()
        return projectState.copy(compositions = newCompositions)
    }

    /** Every canonical custom-asset key referenced by a [NodeInput.Literal] in [projectState]. */
    private fun customAssetKeysOf(projectState: ProjectState): Set<String> {
        val keys = LinkedHashSet<String>()

        fun collect(
            graph: NodeGraph,
            compId: String,
            ownerId: String,
        ) {
            for ((nodeId, node) in graph.nodes) {
                for ((inputKey, input) in node.inputs) {
                    if (input is NodeInput.Literal) keys.add(customAssetKey(compId, ownerId, nodeId, inputKey))
                }
            }
        }
        for ((compId, comp) in projectState.compositions) {
            for ((clipId, clip) in comp.clips) collect(clip.nodeGraph, compId, clipId)
            for (transition in comp.transitions) collect(transition.nodeGraph, compId, transition.transitionId)
        }
        return keys
    }

    private fun rewireGraphLiterals(
        graph: NodeGraph,
        compId: String,
        ownerId: String,
        extractedCustomAssets: Map<String, File>,
    ): NodeGraph {
        var changed = false
        val newNodes =
            graph.nodes.entries
                .associate { (nodeId, node) ->
                    val newInputs =
                        node.inputs.entries
                            .associate { (inputKey, input) ->
                                val extracted =
                                    (input as? NodeInput.Literal)
                                        ?.let {
                                            extractedCustomAssets[customAssetKey(compId, ownerId, nodeId, inputKey)]
                                        }
                                if (extracted != null) {
                                    changed = true
                                    inputKey to NodeInput.Literal(extracted.absolutePath)
                                } else {
                                    inputKey to input
                                }
                            }.toPersistentMap()
                    nodeId to node.copy(inputs = newInputs)
                }.toPersistentMap()
        return if (changed) graph.copy(nodes = newNodes) else graph
    }

    private fun validateAssetId(assetId: String) {
        require(assetId.isNotBlank()) { "assetId must not be blank" }
        require(!assetId.contains('\u0000')) { "assetId must not contain NUL" }
        require(
            !assetId.contains('/') && !assetId.contains('\\'),
        ) { "assetId must not contain path separators: $assetId" }
        require(!assetId.contains("..")) { "assetId must not contain '..': $assetId" }
    }

    /** Zip-Slip guard for a zip entry name. */
    private fun canonicalPathOrSecurity(
        f: File,
        name: String,
    ): String =
        try {
            f.canonicalPath
        } catch (e: IOException) {
            throw SecurityException("Zip-Slip: cannot canonicalize entry $name", e)
        }

    private fun requireSecureEntryName(
        name: String,
        targetProjectDir: File,
        baseCanonical: String,
        baseWithSep: String,
    ) {
        if (name.isEmpty()) throw SecurityException("Empty zip entry name")
        if (name.startsWith("/") || name.startsWith("\\")) throw SecurityException("Absolute zip entry name: $name")
        if (name.contains('\u0000')) throw SecurityException("NUL in zip entry name")
        val segments = name.split('/', '\\')
        if (segments.any { it == ".." }) throw SecurityException("Zip-Slip '..' segment in entry: $name")
        val canonical = canonicalPathOrSecurity(File(targetProjectDir, name), name)
        if (!canonical.startsWith(baseWithSep)) {
            throw SecurityException("Zip-Slip: entry escapes target dir: $name -> $canonical (base=$baseCanonical)")
        }
    }

    private fun writeEntry(
        zos: ZipOutputStream,
        name: String,
        bytes: ByteArray,
    ) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(bytes)
        zos.closeEntry()
    }

    /** `mkdirs()` that records every directory this call created (deepest first) for rollback. */
    private fun mkdirsTracked(
        directory: File,
        createdDirs: MutableList<File>,
    ) {
        if (directory.isDirectory) return
        val missing = ArrayList<File>()
        var current: File? = directory
        while (current != null && !current.exists()) {
            missing.add(current)
            current = current.parentFile
        }
        if (!directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Unable to create directory ${directory.path}")
        }
        createdDirs.addAll(missing)
    }

    /** Deletes partially extracted files, then the directories this call created (bottom-up). */
    private fun deleteCreated(
        createdFiles: List<File>,
        createdDirs: List<File>,
    ) {
        for (file in createdFiles.asReversed()) runCatching { if (file.exists()) file.delete() }
        for (dir in createdDirs.sortedByDescending { it.path.length }) {
            runCatching { if (dir.isDirectory) dir.delete() }
        }
    }

    /**
     * fsync a SAF document: only "this fd cannot be synced" errnos are ignored;
     * real write-back failures (EIO/ENOSPC/...) surface as [IOException].
     */
    private fun fsyncOrThrow(
        fd: FileDescriptor,
        uri: Uri,
    ) {
        try {
            Os.fsync(fd)
        } catch (e: ErrnoException) {
            when (e.errno) {
                OsConstants.EINVAL, OsConstants.EROFS, OsConstants.EBADF -> Unit
                else -> throw IOException("Failed to fsync $uri", e)
            }
        }
    }

    private fun moveAtomically(
        tmp: File,
        dest: File,
    ) {
        try {
            Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: AtomicMoveNotSupportedException) {
            if (!tmp.renameTo(dest)) throw IOException("Could not move ${tmp.path} to ${dest.path}", e)
        } catch (e: IOException) {
            if (!tmp.renameTo(dest)) throw IOException("Could not move ${tmp.path} to ${dest.path}", e)
        }
    }

    /** Flat JSON with proper string escaping (", \, control chars). Pure Kotlin. */
    internal fun buildManifest(
        projectId: String,
        assetCount: Int,
        totalBytes: Long,
        includeMedia: Boolean,
    ): String {
        val sb = StringBuilder(192)
        sb.append('{')
        sb.append("\"schemaVersion\":").append(SCHEMA_VERSION)
        sb.append(",\"projectId\":\"").append(jsonEscape(projectId)).append('"')
        sb.append(",\"assetCount\":").append(assetCount)
        sb.append(",\"totalBytes\":").append(totalBytes)
        sb.append(",\"includeMedia\":").append(includeMedia)
        sb.append('}')
        return sb.toString()
    }

    /** JSON string escaping: `"`, `\`, control chars (< 0x20), \n \r \t \b \f. */
    internal fun jsonEscape(value: String): String {
        val sb = StringBuilder(value.length + 16)
        for (c in value) {
            when (c) {
                '"' -> {
                    sb.append("\\\"")
                }

                '\\' -> {
                    sb.append("\\\\")
                }

                '\n' -> {
                    sb.append("\\n")
                }

                '\r' -> {
                    sb.append("\\r")
                }

                '\t' -> {
                    sb.append("\\t")
                }

                '\b' -> {
                    sb.append("\\b")
                }

                '\u000C' -> {
                    sb.append("\\f")
                }

                else -> {
                    if (c < ' ') {
                        sb.append("\\u")
                        sb.append(c.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(c)
                    }
                }
            }
        }
        return sb.toString()
    }
}

/** Forwards everything but [close]: the wrapped stream is owned by the caller. */
private class NonClosingOutputStream(
    private val delegate: OutputStream,
) : OutputStream() {
    override fun write(b: Int) = delegate.write(b)

    override fun write(
        b: ByteArray,
        off: Int,
        len: Int,
    ) = delegate.write(b, off, len)

    override fun flush() = delegate.flush()

    override fun close() {
        flush()
    }
}

/** Forwards everything but [close]: the wrapped stream is owned by the caller. */
private class NonClosingInputStream(
    private val delegate: InputStream,
) : InputStream() {
    override fun read(): Int = delegate.read()

    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int = delegate.read(b, off, len)

    override fun available(): Int = delegate.available()

    override fun close() = Unit
}
