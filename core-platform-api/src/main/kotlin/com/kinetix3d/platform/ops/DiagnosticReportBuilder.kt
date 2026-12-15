/*
 * Kinetix3D Studio — core-platform-api
 * PII-redacted diagnostic report zip (Phase 7A ops).
 *
 * Writes five PII-redacted UTF-8 entries atomically
 * (<outputFile>.tmp → fd.sync() → rename) so a first-run invocation before
 * any export directory exists never fails with FileNotFoundException.
 */

package com.kinetix3d.platform.ops

import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.DirtyRenderLock
import com.kinetix3d.model.GpuCodecQuirks
import com.kinetix3d.model.RemoteKillSwitchConfig
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object DiagnosticReportBuilder {
    const val ENTRY_DEVICE_PROFILE = "device_profile.txt"
    const val ENTRY_QUIRKS = "quirks.txt"
    const val ENTRY_REMOTE_CONFIG = "remote_config.txt"
    const val ENTRY_DIRTY_RENDER_LOCK = "dirty_render_lock.txt"
    const val ENTRY_RING_BUFFER = "ring_buffer.log"

    fun buildZip(
        outputFile: File,
        profile: DeviceCapabilityProfile,
        quirks: GpuCodecQuirks,
        remoteConfig: RemoteKillSwitchConfig,
        renderGuard: DirtyRenderLock.Inspection?,
        events: List<DiagnosticEvent>,
        appVersionName: String,
        appVersionCode: Int,
    ): File {
        outputFile.absoluteFile.parentFile?.mkdirs()
        val parent = outputFile.absoluteFile.parentFile
        val tmp = File.createTempFile("kinetix-${outputFile.name}.", ".tmp", parent)
        var success = false
        try {
            val entries =
                linkedMapOf(
                    ENTRY_DEVICE_PROFILE to deviceProfileText(profile, appVersionName, appVersionCode),
                    ENTRY_QUIRKS to quirksText(quirks),
                    ENTRY_REMOTE_CONFIG to remoteConfigText(remoteConfig),
                    ENTRY_DIRTY_RENDER_LOCK to dirtyRenderLockText(renderGuard),
                    ENTRY_RING_BUFFER to ringBufferText(events),
                )
            FileOutputStream(tmp).use { fos ->
                val zip = ZipOutputStream(BufferedOutputStream(fos))
                try {
                    for ((name, raw) in entries) {
                        zip.putNextEntry(ZipEntry(name))
                        zip.write(DiagnosticPiiRedactor.redact(raw).toByteArray(Charsets.UTF_8))
                        zip.closeEntry()
                    }
                    zip.finish()
                    zip.flush()
                    fos.fd.sync()
                } finally {
                    zip.close()
                }
            }
            try {
                Files.move(
                    tmp.toPath(),
                    outputFile.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (atomicMoveFailure: IOException) {
                Files.move(
                    tmp.toPath(),
                    outputFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
            success = true
            return outputFile
        } finally {
            if (!success) tmp.delete()
        }
    }

    private fun deviceProfileText(
        profile: DeviceCapabilityProfile,
        appVersionName: String,
        appVersionCode: Int,
    ): String =
        buildString {
            appendLine("app.versionName=$appVersionName")
            appendLine("app.versionCode=$appVersionCode")
            appendLine("device.tier=${profile.tier}")
            appendLine("device.maxHwDecoders=${profile.maxHwDecoders}")
            appendLine("device.supportsRgba16f=${profile.supportsRgba16f}")
            appendLine("device.supportsAhbZeroCopy=${profile.supportsAhbZeroCopy}")
            appendLine("device.maxTextureSize=${profile.maxTextureSize}")
            appendLine("device.safeVramBudgetMb=${profile.safeVramBudgetMb}")
            appendLine("device.gles=${profile.glesMajor}.${profile.glesMinor}")
            appendLine("device.largeMemoryClassMb=${profile.largeMemoryClassMb}")
            appendLine("device.approximate=${profile.approximate}")
            appendLine("device.glRenderer=${profile.glRenderer ?: "unknown"}")
            appendLine("device.decodeMatrix=${profile.decodeMatrix.entries.joinToString(",")}")
            appendLine("device.encodeMatrix=${profile.encodeMatrix.entries.joinToString(",")}")
        }

    private fun quirksText(quirks: GpuCodecQuirks): String =
        buildString {
            appendLine("quirks.forceSdrToneMap=${quirks.forceSdrToneMap}")
            appendLine("quirks.disableEgl15Sync=${quirks.disableEgl15Sync}")
            appendLine("quirks.maxHwDecodersOverride=${quirks.maxHwDecodersOverride ?: "none"}")
            appendLine("quirks.forceHighpFragment=${quirks.forceHighpFragment}")
            appendLine("quirks.disableFilament3d=${quirks.disableFilament3d}")
            appendLine("quirks.disableGlslSandbox=${quirks.disableGlslSandbox}")
            appendLine("quirks.disableProxyWorker=${quirks.disableProxyWorker}")
            appendLine("quirks.matchedRules=${quirks.matchedRules.joinToString(",")}")
        }

    private fun remoteConfigText(config: RemoteKillSwitchConfig): String =
        buildString {
            appendLine("remote.configVersion=${config.configVersion}")
            appendLine("remote.expiresAtEpochSec=${config.expiresAtEpochSec}")
            appendLine("remote.disableFilament3d=${config.disableFilament3d}")
            appendLine("remote.disableGlslSandbox=${config.disableGlslSandbox}")
            appendLine("remote.disableProxyWorker=${config.disableProxyWorker}")
            appendLine("remote.disableHdrToneMap=${config.disableHdrToneMap}")
            appendLine("remote.disableEgl15Sync=${config.disableEgl15Sync}")
            appendLine("remote.maxHwDecodersOverride=${config.maxHwDecodersOverride ?: "none"}")
            appendLine("remote.minSupportedVersionCode=${config.minSupportedVersionCode}")
        }

    private fun dirtyRenderLockText(inspection: DirtyRenderLock.Inspection?): String =
        if (inspection == null) {
            "lock=none\n"
        } else {
            buildString {
                appendLine("lock.state=${inspection.state}")
                appendLine("lock.generation=${inspection.generation}")
                appendLine("lock.nodeIdHash=${inspection.nodeIdHash}")
                appendLine("lock.requiresRecovery=${inspection.requiresRecovery}")
            }
        }

    private fun ringBufferText(events: List<DiagnosticEvent>): String =
        events.joinToString(separator = "\n", postfix = if (events.isEmpty()) "" else "\n") { event ->
            "${event.epochMs} [${event.level}] ${event.tag}: ${event.message}"
        }
}
