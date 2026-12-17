/*
 * Kinetix3D Studio — core-platform-api
 * Durable project store: atomic `.kproj` snapshots plus WAL replay. The store
 * keeps the snapshot small and lets the journal carry the newest edits, so a
 * crash between saves still recovers the last trim.
 */

package com.kinetix3d.platform.project

import android.content.Context
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.ProjectFileCodec
import com.kinetix3d.model.ProjectMutationCodec
import com.kinetix3d.model.ProjectReducer
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.WalJournal
import com.kinetix3d.platform.wal.AndroidWalJournal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * Rejects [projectId] values that could escape the project directory or collide
 * with snapshot side files: blank, NUL, path separators, `..`, a leading `.`,
 * more than 128 chars, or characters outside `[A-Za-z0-9._-]`.
 */
internal fun validateProjectId(projectId: String) {
    require(projectId.isNotBlank()) { "projectId must not be blank" }
    require(projectId.length <= 128) { "projectId must be at most 128 chars: ${projectId.length}" }
    require(!projectId.contains('\u0000')) { "projectId must not contain NUL" }
    require(!projectId.startsWith('.')) { "projectId must not start with '.'" }
    require(!projectId.contains("..")) { "projectId must not contain '..'" }
    require(!projectId.contains('/') && !projectId.contains('\\')) {
        "projectId must not contain path separators: $projectId"
    }
    require(projectId.all { it.isAllowedProjectIdChar() }) {
        "projectId contains unsupported characters: $projectId"
    }
}

private fun Char.isAllowedProjectIdChar(): Boolean =
    this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9' || this == '.' || this == '_' || this == '-'

class ProjectStore(
    private val directory: File,
    private val wal: WalJournal,
    private val projectId: String,
) : AutoCloseable {
    private val mutex = Mutex()

    init {
        validateProjectId(projectId)
        // Defense-in-depth: a sanitized id must still resolve inside the project directory.
        val projectRoot = directory.canonicalPath.trimEnd(File.separatorChar) + File.separator
        require(File(directory, "$projectId.kproj").canonicalPath.startsWith(projectRoot)) {
            "projectId resolves outside the project directory: $projectId"
        }
    }

    private val projectFile = File(directory, "$projectId.kproj")
    private val tempFile = File(directory, "$projectId.kproj.tmp")

    @Volatile
    private var lastSaveNanos = 0L

    suspend fun load(): ProjectState? =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (!projectFile.isFile) return@withLock null
                ProjectFileCodec.decode(projectFile.readBytes())
            }
        }

    /**
     * Typed recovery API. Keeps [load] intact. On `.kproj` deserialization
     * failure, renames the corrupt file to `<name>.kproj.corrupt` (never
     * silently overwriting it) and returns [LoadResult.Corrupt].
     */
    suspend fun loadResult(): LoadResult =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (!projectFile.isFile) return@withLock LoadResult.NotFound
                ProjectStoreLoadPolicy.executeLoad(
                    load = { LoadResult.Loaded(ProjectFileCodec.decode(projectFile.readBytes())) },
                    onCorrupt = { t ->
                        val backupFile = File(directory, projectFile.name + ".corrupt")
                        renameCorruptAside(projectFile, backupFile)
                        LoadResult.Corrupt(backupFile, t)
                    },
                )
            }
        }

    suspend fun save(state: ProjectState): File =
        withContext(Dispatchers.IO) {
            mutex.withLock { saveLocked(state) }
        }

    /**
     * Appends the clip update to the WAL immediately and refreshes the snapshot
     * at most once per [SAVE_THROTTLE_NANOS] while a trim drag is in flight.
     * When a snapshot is written it is also marked applied and checkpointed so
     * the journal cannot grow without bound.
     */
    suspend fun recordClipUpdate(
        state: ProjectState,
        clip: ClipNode,
    ): Long =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val seq = wal.append(ProjectMutationCodec.updateClip(state.activeCompId, clip))
                val now = System.nanoTime()
                if (now - lastSaveNanos >= SAVE_THROTTLE_NANOS) {
                    lastSaveNanos = now
                    saveLocked(state)
                    wal.markApplied(seq)
                    wal.checkpoint(KEEP_LAST)
                }
                seq
            }
        }

    /** Records both halves of a split (left update + right add) and saves. */
    suspend fun recordClipSplit(
        state: ProjectState,
        left: ClipNode,
        right: ClipNode,
    ): Long =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val compositionId = state.activeCompId
                wal.append(ProjectMutationCodec.updateClip(compositionId, left))
                val seq = wal.append(ProjectMutationCodec.addClip(compositionId, right))
                saveLocked(state)
                wal.markApplied(seq)
                wal.checkpoint(KEEP_LAST)
                seq
            }
        }

    suspend fun recordClipDelete(
        state: ProjectState,
        clipId: String,
    ): Long =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val seq = wal.append(ProjectMutationCodec.removeClip(state.activeCompId, clipId))
                saveLocked(state)
                wal.markApplied(seq)
                wal.checkpoint(KEEP_LAST)
                seq
            }
        }

    /** Records a full-state checkpoint (undo/redo, bulk edits) and saves it. */
    suspend fun recordSnapshot(state: ProjectState): Long =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val seq = wal.append(ProjectMutationCodec.replaceState(state))
                saveLocked(state)
                wal.markApplied(seq)
                wal.checkpoint(KEEP_LAST)
                seq
            }
        }

    /** Replays journal rows newer than the last applied sequence, then checkpoints. */
    suspend fun recover(base: ProjectState): ProjectState =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val from = wal.lastAppliedSeq()
                val records = wal.readRecordsFrom(from)
                if (records.isEmpty()) return@withLock base
                val recovered = records.fold(base) { state, record -> ProjectReducer.apply(state, record.mutation) }
                saveLocked(recovered)
                wal.markApplied(records.last().seqId)
                wal.checkpoint(KEEP_LAST)
                recovered
            }
        }

    override fun close() {
        (wal as? AutoCloseable)?.close()
    }

    /** Caller already holds [mutex]: encode, fsync and atomically publish one snapshot. */
    private fun saveLocked(state: ProjectState): File {
        directory.mkdirs()
        val bytes = ProjectFileCodec.encode(state)
        try {
            FileOutputStream(tempFile).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            publish(tempFile, projectFile)
        } finally {
            runCatching { if (tempFile.exists()) tempFile.delete() }
        }
        return projectFile
    }

    private fun renameCorruptAside(
        source: File,
        backup: File,
    ) {
        // Preserve corrupt bytes by renaming; never silently destroy `source`.
        // If a previous `<name>.kproj.corrupt` exists, keep it aside, not clobbered.
        runCatching { ProjectStoreAtomicPolicy.renameCorruptAside(source, backup) }
    }

    private fun publish(
        source: File,
        target: File,
    ) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            replaceWithBackup(source, target)
        }
        syncParentDirectory(target)
    }

    companion object {
        private const val SAVE_THROTTLE_NANOS = 500_000_000L
        private const val KEEP_LAST = 64

        fun create(
            context: Context,
            projectId: String,
        ): ProjectStore {
            validateProjectId(projectId)
            return ProjectStore(
                directory = File(context.filesDir, "projects"),
                wal = AndroidWalJournal(context, projectId),
                projectId = projectId,
            )
        }
    }
}

/**
 * Non-atomic publish fallback: delegates to
 * [ProjectStoreAtomicPolicy.replaceWithBackup], which swaps [target] aside to
 * `.bak`, moves [source] into place, and restores `.bak` on failure so the
 * previous snapshot is never lost.
 */
internal fun replaceWithBackup(
    source: File,
    target: File,
) = ProjectStoreAtomicPolicy.replaceWithBackup(source, target)

/**
 * Load wrapper shared by [ProjectStore.loadResult]: only ordinary exceptions
 * are corruption. Cancellation and JVM errors must propagate untouched so a
 * cancelled load never renames a healthy `.kproj` aside as `.corrupt`.
 */
object ProjectStoreLoadPolicy {
    inline fun <T> executeLoad(
        load: () -> T,
        onCorrupt: (Exception) -> T,
    ): T =
        try {
            load()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Error) {
            throw e
        } catch (e: Exception) {
            onCorrupt(e)
        }
}

/**
 * Atomic publication helpers shared by [ProjectStore]: the destination is
 * never deleted before a successful move, and a failed publish restores the
 * previous snapshot instead of losing it. Pure JVM (no Android).
 */
object ProjectStoreAtomicPolicy {
    fun replaceWithBackup(
        source: File,
        target: File,
    ) {
        val backup = File(target.path + ".bak")
        var movedToBackup = false
        try {
            if (target.exists()) {
                Files.move(target.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING)
                movedToBackup = true
            }
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (t: Throwable) {
            // Only restore a backup this call actually created, so a stale
            // .bak can never resurrect data over a target that did not exist.
            if (movedToBackup && backup.exists()) {
                runCatching { Files.move(backup.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING) }
            }
            if (t is Error) throw t
            throw IllegalStateException("Failed to publish ${target.name}", t)
        }
        runCatching { backup.delete() }
    }

    fun renameCorruptAside(
        source: File,
        backup: File,
    ) {
        if (backup.exists()) {
            val preserved = File(backup.absolutePath + "." + System.currentTimeMillis())
            runCatching { Files.move(backup.toPath(), preserved.toPath(), StandardCopyOption.REPLACE_EXISTING) }
        }
        Files.move(source.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}

/** Best-effort parent-directory fsync so a completed rename survives power loss. */
internal fun syncParentDirectory(file: File) {
    runCatching {
        val parent = file.absoluteFile.parentFile ?: return@runCatching
        FileChannel.open(parent.toPath(), StandardOpenOption.READ).use { it.force(true) }
    }
}

/**
 * Typed recovery result for [ProjectStore.loadResult].
 */
sealed interface LoadResult {
    data object NotFound : LoadResult

    data class Loaded(
        val state: ProjectState,
    ) : LoadResult

    data class Corrupt(
        val backupFile: File,
        val cause: Throwable,
    ) : LoadResult
}
