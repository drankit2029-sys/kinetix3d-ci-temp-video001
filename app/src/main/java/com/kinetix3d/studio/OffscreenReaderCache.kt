/*
 * Kinetix3D Studio — :app
 * Process-scoped offscreen export GL session (TASK-P0D PSS gate).
 *
 * Every GIF / image-sequence export used to build a fresh EGL context plus a
 * full DagRenderExecutor (kernels, atlases, FBO pool) for readback. Rebuilding
 * that per export made the warm export PSS delta exceed the 64 MB gate even
 * though the streaming GIF buffers themselves are bounded. This cache keeps a
 * single reader alive between exports, on a dedicated thread because EGL
 * contexts are thread-affine, and drops it on project/size change, memory
 * pressure or an idle timeout so the memory is not retained indefinitely.
 */

package com.kinetix3d.studio

import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.ProjectState
import com.kinetix3d.render.export.OffscreenDagFrameReader
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

class OffscreenReaderCache {
    private val executor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "kinetix-offscreen-export")
        }
    val dispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private var reader: OffscreenDagFrameReader? = null
    private var key: Key? = null
    private var idleCloseJob: Job? = null
    private var exportsInFlight = 0

    private data class Key(
        val project: ProjectState,
        val profile: DeviceCapabilityProfile,
        val width: Int,
        val height: Int,
    )

    /**
     * Returns a reader for this project/size, reusing the live one when the
     * content is identical. Must be called on [dispatcher].
     */
    fun readerFor(
        project: ProjectState?,
        profile: DeviceCapabilityProfile,
        width: Int,
        height: Int,
    ): OffscreenDagFrameReader? {
        if (project == null) return null
        idleCloseJob?.cancel()
        idleCloseJob = null
        val requested = Key(project, profile, width, height)
        reader?.let { if (key == requested) return it }
        if (reader != null && !shouldReplaceCachedReader(exportsInFlight)) {
            // A concurrent export still reads the cached GL session: hand out a
            // transient reader instead of tearing the active one down under it.
            return OffscreenDagFrameReader(project, profile, width, height)
        }
        close()
        return OffscreenDagFrameReader(project, profile, width, height).also {
            reader = it
            key = requested
        }
    }

    /** Closes a transient reader handed out while another export owned the cache. */
    fun readerFinished(reader: OffscreenDagFrameReader?) {
        if (reader != null && reader !== this.reader) runCatching { reader.close() }
    }

    /** Marks an export using the reader as running. Must be called on [dispatcher]. */
    fun exportStarted() {
        exportsInFlight++
    }

    /** Marks the export finished; schedules the idle close when none remain. */
    fun exportFinished() {
        exportsInFlight = (exportsInFlight - 1).coerceAtLeast(0)
        if (exportsInFlight == 0) scheduleIdleClose()
    }

    /** Closes the cached reader. Must be called on [dispatcher]. */
    fun close() {
        runCatching { reader?.close() }
        reader = null
        key = null
    }

    /** Drops the cached reader after [IDLE_CLOSE_MS] without a new export. */
    fun scheduleIdleClose() {
        idleCloseJob?.cancel()
        idleCloseJob =
            scope.launch {
                delay(IDLE_CLOSE_MS)
                if (exportsInFlight == 0) close()
            }
    }

    /** Fire-and-forget close for callbacks (memory pressure) off the export thread. */
    fun closeAsync() {
        runCatching {
            executor.execute {
                if (exportsInFlight > 0) {
                    // Never tear down GL state under a running export.
                    scheduleIdleClose()
                } else {
                    idleCloseJob?.cancel()
                    idleCloseJob = null
                    close()
                }
            }
        }
    }

    /** True when [reader] is the live cached reader rather than a transient one. */
    fun isCachedReader(reader: OffscreenDagFrameReader): Boolean = reader === this.reader

    /**
     * Terminates the dedicated export thread and releases its GL session.
     * Called from [KinetixApplication.onTerminate] so no thread outlives the app.
     */
    fun shutdown() {
        idleCloseJob?.cancel()
        idleCloseJob = null
        runCatching { executor.execute { close() } }
        scope.cancel()
        executor.shutdown()
    }

    private companion object {
        /** Long enough to cover back-to-back exports, short enough to release GL memory. */
        const val IDLE_CLOSE_MS: Long = 120_000L
    }
}

/**
 * Only a single in-flight export may replace/close the cached reader; a true
 * concurrent second export gets a transient reader instead.
 */
internal fun shouldReplaceCachedReader(exportsInFlight: Int): Boolean = exportsInFlight <= 1
