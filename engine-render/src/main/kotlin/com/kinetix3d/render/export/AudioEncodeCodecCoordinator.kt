package com.kinetix3d.render.export

/**
 * Serializes codec release against encode workers: released exactly once, only after every
 * worker exited. Gating on [activeWorkers] (never `Thread.isAlive`) closes the check-then-act
 * race between a worker's last use and `cancel()`. Pure JVM so it is directly stress-testable.
 */
internal class AudioEncodeCodecCoordinator(
    private val releaseAction: () -> Unit,
) {
    private val lock = Any()
    private var activeWorkers = 0
    private var releaseOnWorkerExit = false
    private var codecReleased = false

    fun onWorkerEnter() {
        synchronized(lock) { activeWorkers++ }
    }

    fun onWorkerExit() {
        val shouldRelease =
            synchronized(lock) {
                activeWorkers--
                if (releaseOnWorkerExit && activeWorkers == 0 && !codecReleased) {
                    codecReleased = true
                    true
                } else {
                    false
                }
            }
        if (shouldRelease) releaseAction()
    }

    fun launchWorker(
        name: String,
        block: () -> Unit,
    ): Thread {
        val thread =
            Thread({
                try {
                    block()
                } finally {
                    onWorkerExit()
                }
            }, name)
        onWorkerEnter()
        try {
            thread.start()
        } catch (t: Throwable) {
            onWorkerExit()
            throw t
        }
        return thread
    }

    fun requestReleaseAfterJoin() {
        val shouldRelease =
            synchronized(lock) {
                if (codecReleased) {
                    false
                } else if (activeWorkers > 0) {
                    releaseOnWorkerExit = true
                    false
                } else {
                    codecReleased = true
                    true
                }
            }
        if (shouldRelease) releaseAction()
    }

    fun cancelAndAwait(
        t1: Thread?,
        t2: Thread?,
        timeoutMs: Long,
    ) {
        t1?.interrupt()
        t2?.interrupt()
        var interrupted = false
        try {
            t1?.join(timeoutMs)
        } catch (_: InterruptedException) {
            interrupted = true
        }
        try {
            t2?.join(timeoutMs)
        } catch (_: InterruptedException) {
            interrupted = true
        }
        if (interrupted) Thread.currentThread().interrupt()
        requestReleaseAfterJoin()
    }
}
