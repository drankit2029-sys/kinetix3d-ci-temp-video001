/*
 * Kinetix3D Studio — :ui-studio
 * Export owner: export sizing/bitrate state, ExportRequest assembly, export
 * dispatch callbacks, low-RAM direct-export flag and the corrupt-project
 * recovery banner produced by ProjectStore.loadResult().
 */

package com.kinetix3d.ui.state

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import com.kinetix3d.model.ProjectFileCodec
import com.kinetix3d.model.ProjectState
import com.kinetix3d.platform.project.LoadResult
import com.kinetix3d.platform.project.ProjectStore
import com.kinetix3d.ui.ExportFormat
import com.kinetix3d.ui.ExportRequest
import com.kinetix3d.ui.isAudioOnly
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicLong

/** Atomic .kproj.bin publication: unique temp file, fsync, then ATOMIC_MOVE onto the destination. */
object ExportSnapshotPublishPolicy {
    fun writeSnapshotAtomically(
        snapshotFile: File,
        bytes: ByteArray,
    ) {
        val parentDir = (snapshotFile.absoluteFile.parentFile ?: File(".")).also { it.mkdirs() }
        val tmpFile = Files.createTempFile(parentDir.toPath(), "kinetix-${snapshotFile.name}.", ".tmp").toFile()
        try {
            FileOutputStream(tmpFile).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            val source = tmpFile.toPath()
            val destination = snapshotFile.toPath()
            try {
                Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
        }
    }
}

/**
 * Restore-policy shared by [ExportCoordinator.restoreProject]: cancellation and
 * [Error]s always propagate; only recoverable [Exception]s map to [onException].
 */
object ExportRestorePolicy {
    inline fun <T> recover(
        load: () -> T,
        onException: (Exception) -> T,
    ): T =
        try {
            load()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Error) {
            throw e
        } catch (e: Exception) {
            onException(e)
        }

    fun failureMessage(e: Exception): String = "restore failed: ${e.message ?: e::class.simpleName}"
}

@Stable
class ExportCoordinator {
    val exportBitRateState = mutableIntStateOf(12_000_000)
    val exportWidthState = mutableIntStateOf(1920)
    val exportHeightState = mutableIntStateOf(1080)
    val showExportSheetState = mutableStateOf(false)
    val lowRamDirectExportActiveState = mutableStateOf(false)
    val corruptProjectNoticeState = mutableStateOf<String?>(null)

    // ---- Snapshot handoff providers installed by the composition (TASK-P0D §3.1) ----
    var snapshotContextProvider: (() -> Context?)? = null
    var snapshotProjectProvider: (() -> ProjectState?)? = null
    var snapshotStoreProvider: (() -> ProjectStore?)? = null

    // ---- Dispatch callbacks installed by the composition ----
    var onExport: (ExportRequest) -> Unit = {}
    var onCancelExport: () -> Unit = {}
    var onOpenExport: (String) -> Unit = {}
    var onShareExport: (String) -> Unit = {}

    // TASK-026 §3.2: serializes snapshot writes and makes every run's filename unique.
    private val snapshotMutex = Mutex()
    private val snapshotSeq = AtomicLong(0L)

    /** Assemble the canonical export request (keeps call sites consistent). */
    fun buildExportRequest(
        sourcePath: String,
        startUs: Long,
        durationUs: Long,
        width: Int,
        height: Int,
        fps: Double,
        effects: List<String>,
        overlayPath: String? = null,
        overlayPtsOffsetUs: Long = 0L,
        bitRate: Int = exportBitRateState.intValue,
        format: ExportFormat = ExportFormat.MP4_H264,
        projectId: String? = null,
    ): ExportRequest {
        val audioOnly = format.isAudioOnly
        return ExportRequest(
            sourcePath = sourcePath,
            startUs = startUs,
            durationUs = durationUs.coerceAtLeast(1L),
            width = if (audioOnly) 0 else (width.coerceAtLeast(2) / 2) * 2,
            height = if (audioOnly) 0 else (height.coerceAtLeast(2) / 2) * 2,
            fps = if (fps.isFinite() && fps > 0.0) fps.coerceIn(1.0, 240.0) else 30.0,
            effects = effects,
            overlayPath = overlayPath,
            overlayPtsOffsetUs = overlayPtsOffsetUs,
            bitRate = bitRate.coerceAtLeast(100_000),
            format = format,
            projectId = projectId,
        )
    }

    /**
     * Flush a binary ProtoBuf project snapshot (ProjectFileCodec.encode) to
     * cacheDir and return a copy of [request] carrying its path, or the
     * original request when no snapshot providers are installed. Disk I/O runs
     * on [Dispatchers.IO] (StrictMode-safe); a failed snapshot never drops the
     * export request.
     */
    suspend fun withProjectSnapshot(request: ExportRequest): ExportRequest {
        val context = snapshotContextProvider?.invoke() ?: return request
        val state = snapshotProjectProvider?.invoke() ?: return request
        val safeProjectId = state.projectId.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "project" }
        return withContext(Dispatchers.IO) {
            snapshotMutex.withLock {
                // TASK-026 §3.2: unique per-run name so overlapping exports never delete or
                // overwrite the snapshot another run is still decoding.
                val uniqueName =
                    "export_snapshot_${safeProjectId}_${System.currentTimeMillis()}_${snapshotSeq.incrementAndGet()}"
                val snapshotFile = File(context.cacheDir, "$uniqueName.kproj.bin")
                try {
                    ExportSnapshotPublishPolicy.writeSnapshotAtomically(snapshotFile, ProjectFileCodec.encode(state))
                    request.copy(projectSnapshotPath = snapshotFile.absolutePath)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    runCatching { Log.w("ExportCoordinator", "Snapshot publish failed: ${t.message}") }
                    request
                }
            }
        }
    }

    /** Dispatch one assembled request (with snapshot handoff) to the host service. */
    suspend fun dispatchExport(request: ExportRequest) {
        val snappedRequest = withProjectSnapshot(request)
        withContext(Dispatchers.Main) { onExport(snappedRequest) }
    }

    /** Safe 1080p fallback when the device cannot encode 4K, preserving the project aspect ratio. */
    fun clampTo1080p() {
        val w = exportWidthState.intValue
        val h = exportHeightState.intValue
        if (w <= 0 || h <= 0) {
            exportWidthState.intValue = 1920
            exportHeightState.intValue = 1080
            return
        }
        val portrait = h > w
        val maxW = if (portrait) 1080 else 1920
        val maxH = if (portrait) 1920 else 1080
        // Never upscale; fit inside the capped box and round down to even integers.
        val scale = minOf(1.0, maxW.toDouble() / w, maxH.toDouble() / h)
        exportWidthState.intValue = ((w * scale).toInt() and 1.inv()).coerceAtLeast(2)
        exportHeightState.intValue = ((h * scale).toInt() and 1.inv()).coerceAtLeast(2)
    }

    /**
     * Load (or initialize) the project from [store], hydrating proxy paths and the
     * corrupt-project recovery banner. Returns the persistence status message.
     * Cancellation and [Error]s propagate; only recoverable [Exception]s fall back.
     */
    suspend fun restoreProject(
        store: ProjectStore,
        timeline: TimelineEditCoordinator,
        media: MediaImportCoordinator,
    ): String {
        val result =
            ExportRestorePolicy.recover({ store.loadResult() }) { e ->
                return ExportRestorePolicy.failureMessage(e)
            }
        return when (result) {
            LoadResult.NotFound -> {
                ExportRestorePolicy.recover<Unit>({ store.save(timeline.demoState) }) { }
                // Best-effort initial save: a recoverable IO failure keeps the demo state.
                "new project saved"
            }

            is LoadResult.Corrupt -> {
                // Non-destructive recovery: the corrupt file was renamed aside, never overwritten.
                corruptProjectNoticeState.value =
                    "Project file was corrupt. A backup was kept as ${result.backupFile.name}."
                "corrupt project recovered"
            }

            is LoadResult.Loaded -> {
                val recovered = ExportRestorePolicy.recover({ store.recover(result.state) }) { result.state }
                // Device-proven race: this load suspends on IO while the debug
                // automation / first user edits apply to demoState; assigning
                // the recovered state unconditionally afterwards silently
                // wiped those early edits (burst exports then mixed only the
                // silent V2 clip). Apply the restore only when nothing has
                // replaced demoState since holder creation.
                val applyRecovered = !timeline.hasMovedBeyondCreationState
                if (applyRecovered) {
                    timeline.demoState = recovered
                }
                val hydrated =
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        recovered.mediaPool.values
                            .mapNotNull { asset ->
                                val p = asset.proxyUri
                                if (p != null && java.io.File(p).isFile) asset.uri to p else null
                            }.toMap()
                    }
                if (hydrated.isNotEmpty()) {
                    media.proxyBySourceState.value = media.proxyBySourceState.value + hydrated
                }
                if (applyRecovered) {
                    "restored ${recovered.projectId}"
                } else {
                    "restore skipped (early edits already applied)"
                }
            }
        }
    }
}
