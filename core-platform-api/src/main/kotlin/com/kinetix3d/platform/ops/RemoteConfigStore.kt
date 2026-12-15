/*
 * Kinetix3D Studio — core-platform-api
 * Persistence for the verified signed kill switch (Phase 7A ops).
 *
 * Deliberately takes a [File] instead of an Android Context so the whole
 * store is exercisable from pure-JVM tests; KinetixApplication passes
 * `File(noBackupFilesDir, "remote_config.json")`.
 */

package com.kinetix3d.platform.ops

import com.kinetix3d.model.RemoteKillSwitchConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Future network seam: no network call or permission is wired in Phase 7A. */
fun interface RemoteConfigFetcher {
    suspend fun fetchLatest(): ByteArray?
}

/**
 * Atomically persists verified remote_config.json payloads and exposes the
 * currently applied kill switch as a [StateFlow].
 *
 * Every failure is fail-open: a missing, corrupt or expired cache resolves to
 * [RemoteKillSwitchConfig.DEFAULT] and never throws into the caller.
 *
 * The constructor performs no I/O: the anti-rollback high-water mark is read
 * lazily by [loadCached] / [ingestSignedJson], which callers must invoke from a
 * background dispatcher (KinetixApplication uses `withContext(Dispatchers.IO)`).
 */
class RemoteConfigStore(
    private val file: File,
    private val verifier: RemoteConfigVerifier = RemoteConfigVerifier(),
) {
    private val lock = Any()
    private val watermarkFile = File(file.parentFile, "${file.name}.watermark")
    private val mutableConfig = MutableStateFlow(RemoteKillSwitchConfig.DEFAULT)

    private var watermarkLoaded = false
    private var highWaterVersion = 0

    /** Currently applied config; starts at the fail-open default. */
    val config: StateFlow<RemoteKillSwitchConfig> = mutableConfig.asStateFlow()

    /**
     * Loads and verifies the cached payload at [nowEpochSec]. Returns DEFAULT
     * and resets the applied flow on missing/corrupt/expired/rejected cache;
     * the persisted high-water version keeps anti-rollback across the reset.
     */
    fun loadCached(nowEpochSec: Long): RemoteKillSwitchConfig =
        synchronized(lock) {
            ensureWatermarkLoaded()
            val bytes = runCatching { file.takeIf { it.isFile }?.readBytes() }.getOrNull()
            if (bytes == null) {
                mutableConfig.value = RemoteKillSwitchConfig.DEFAULT
                return@synchronized RemoteKillSwitchConfig.DEFAULT
            }
            when (val result = verifier.verify(bytes, nowEpochSec, versionFloor())) {
                is VerifyResult.Valid -> {
                    mutableConfig.value = result.config
                    advanceHighWater(result.config.configVersion)
                    result.config
                }

                is VerifyResult.Expired -> {
                    advanceHighWater(result.configVersion)
                    mutableConfig.value = RemoteKillSwitchConfig.DEFAULT
                    RemoteKillSwitchConfig.DEFAULT
                }

                is VerifyResult.Rejected -> {
                    mutableConfig.value = RemoteKillSwitchConfig.DEFAULT
                    RemoteKillSwitchConfig.DEFAULT
                }
            }
        }

    /**
     * Verifies [rawBytes] against the applied/high-water config version and
     * persists them atomically on success. A failed persist is reported as
     * [VerifyResult.Rejected] and leaves the applied config untouched.
     */
    fun ingestSignedJson(
        rawBytes: ByteArray,
        nowEpochSec: Long,
    ): VerifyResult =
        synchronized(lock) {
            ensureWatermarkLoaded()
            when (val result = verifier.verify(rawBytes, nowEpochSec, versionFloor())) {
                is VerifyResult.Valid -> {
                    val failure = persistAtomically(rawBytes)
                    if (failure != null) {
                        return@synchronized VerifyResult.Rejected(
                            "persistence failed: ${failure.message ?: failure.javaClass.simpleName}",
                        )
                    }
                    mutableConfig.value = result.config
                    advanceHighWater(result.config.configVersion)
                    result
                }

                is VerifyResult.Expired -> {
                    advanceHighWater(result.configVersion)
                    result
                }

                is VerifyResult.Rejected -> {
                    result
                }
            }
        }

    private fun versionFloor(): Int = maxOf(mutableConfig.value.configVersion, highWaterVersion)

    /** One lazy read under [lock]; never called from the constructor. */
    private fun ensureWatermarkLoaded() {
        if (watermarkLoaded) return
        watermarkLoaded = true
        highWaterVersion =
            runCatching {
                watermarkFile
                    .takeIf { it.isFile }
                    ?.readText()
                    ?.trim()
                    ?.toIntOrNull()
            }.getOrNull() ?: 0
    }

    private fun advanceHighWater(version: Int) {
        if (version <= highWaterVersion) return
        highWaterVersion = version
        runCatching { writeAtomically(watermarkFile, "$version\n".toByteArray(Charsets.UTF_8)) }
    }

    private fun persistAtomically(bytes: ByteArray): Throwable? =
        runCatching { writeAtomically(file, bytes) }.exceptionOrNull()

    private fun writeAtomically(
        target: File,
        bytes: ByteArray,
    ) {
        val parent = target.parentFile
        parent?.mkdirs()
        val tmp = File.createTempFile("kinetix-${target.name}.", ".tmp", parent)
        try {
            FileOutputStream(tmp).use { output ->
                output.write(bytes)
                output.flush()
                output.fd.sync()
            }
            moveAtomically(tmp, target)
        } finally {
            tmp.delete()
        }
    }

    private fun moveAtomically(
        source: File,
        target: File,
    ) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (unsupported: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
