package com.kinetix3d.ui.inspector

import androidx.compose.runtime.Immutable
import com.kinetix3d.ai.AiModelKind
import com.kinetix3d.ai.InstalledModelPack
import com.kinetix3d.ai.ModelPackStatus
import com.kinetix3d.platform.api.PreferredNpuBackend
import java.util.Locale

private const val BYTES_PER_KB = 1024.0
private const val BYTES_PER_MB = 1024.0 * 1024.0
private const val SHORT_SHA_LENGTH = 8

/**
 * TASK-063 WS-2: one [AiModelKind] row rendered by OfflineAiModelsPanel. Every field is already
 * a display-ready value so the panel never renders a raw enum name.
 */
@Immutable
data class ModelPackRowUi(
    val kind: AiModelKind,
    val status: ModelPackStatus,
    val installedPackId: String? = null,
    val installedFileName: String? = null,
    val sizeBytes: Long = 0L,
    val activeBackend: PreferredNpuBackend = PreferredNpuBackend.XNNPACK_CPU,
    val shortSha256: String? = null,
)

/** Immutable snapshot rendered by OfflineAiModelsPanel; the reducers below produce new copies. */
@Immutable
data class OfflineAiModelsUiState(
    val selectedKind: AiModelKind = AiModelKind.SAM2,
    val rows: List<ModelPackRowUi> = AiModelKind.entries.map { ModelPackRowUi(it, ModelPackStatus.NOT_INSTALLED) },
    val pendingRemoveKind: AiModelKind? = null,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
    val isBusy: Boolean = false,
) {
    /** Row backing [selectedKind], synthesized when the snapshot is missing that kind. */
    val selectedRow: ModelPackRowUi
        get() =
            rows.firstOrNull { it.kind == selectedKind }
                ?: ModelPackRowUi(selectedKind, ModelPackStatus.NOT_INSTALLED)

    /** Number of model kinds with a verified installed pack. */
    val installedCount: Int
        get() = rows.count { it.status == ModelPackStatus.INSTALLED }
}

/** Deterministic binary pack size: "0 B", "N B", "X.X KB" or "X.X MB" (negatives clamp to 0 B). */
fun formatPackSize(bytes: Long): String {
    val clamped = bytes.coerceAtLeast(0L)
    return when {
        clamped < 1024L -> "$clamped B"
        clamped < 1024L * 1024L -> String.format(Locale.ROOT, "%.1f KB", clamped / BYTES_PER_KB)
        else -> String.format(Locale.ROOT, "%.1f MB", clamped / BYTES_PER_MB)
    }
}

/** Friendly status label; raw enum names never reach the UI. */
fun modelPackStatusLabel(status: ModelPackStatus): String =
    when (status) {
        ModelPackStatus.NOT_INSTALLED -> "Not installed"
        ModelPackStatus.VALIDATING -> "Validating"
        ModelPackStatus.INSTALLED -> "Installed"
        ModelPackStatus.INVALID -> "Invalid pack"
    }

/** Friendly NPU backend label; raw enum names never reach the UI. */
fun backendLabel(backend: PreferredNpuBackend): String =
    when (backend) {
        PreferredNpuBackend.QNN_HTP -> "Qualcomm HTP"
        PreferredNpuBackend.NEUROPILOT -> "MediaTek APU"
        PreferredNpuBackend.TENSOR_TPU -> "Tensor TPU"
        PreferredNpuBackend.OPENCL_GPU -> "OpenCL GPU"
        PreferredNpuBackend.XNNPACK_CPU -> "XNNPACK CPU"
    }

/** One-line summary under the offline badge, e.g. "2 of 4 model packs installed offline". */
fun summaryBannerText(state: OfflineAiModelsUiState): String =
    "${state.installedCount} of ${state.rows.size} model packs installed offline"

/** Selects [kind] and clears a pending removal armed on the kind being left behind. */
fun onSelectKind(
    state: OfflineAiModelsUiState,
    kind: AiModelKind,
): OfflineAiModelsUiState {
    val switching = kind != state.selectedKind
    val pending =
        if (switching && state.pendingRemoveKind == state.selectedKind) {
            null
        } else {
            state.pendingRemoveKind
        }
    return state.copy(selectedKind = kind, pendingRemoveKind = pending)
}

/** Marks [kind] as validating, clears stale errors and busy-locks the actions. */
fun onImportStarted(
    state: OfflineAiModelsUiState,
    kind: AiModelKind,
): OfflineAiModelsUiState =
    state
        .withRowStatus(kind, ModelPackStatus.VALIDATING)
        .copy(errorMessage = null, isBusy = true)

/** Applies a verified import ([installedPack]) or an [error] to [kind], always clearing busy. */
fun onImportResult(
    state: OfflineAiModelsUiState,
    kind: AiModelKind,
    installedPack: InstalledModelPack?,
    error: String?,
): OfflineAiModelsUiState {
    val updated =
        if (installedPack != null) {
            state
                .withRow(installedRowUi(kind, installedPack))
                .copy(statusMessage = "Installed ${installedPack.manifest.fileName}")
        } else {
            state.withRowStatus(kind, ModelPackStatus.INVALID)
        }
    return updated.copy(isBusy = false, errorMessage = error)
}

/** Arms the two-tap removal confirmation only when [kind] is installed. */
fun onRequestRemove(
    state: OfflineAiModelsUiState,
    kind: AiModelKind,
): OfflineAiModelsUiState =
    if (state.rows.firstOrNull { it.kind == kind }?.status == ModelPackStatus.INSTALLED) {
        state.copy(pendingRemoveKind = kind)
    } else {
        state
    }

/** Confirms the armed removal, resetting the row and posting a polite status message. */
fun onConfirmRemove(state: OfflineAiModelsUiState): OfflineAiModelsUiState {
    val kind = state.pendingRemoveKind ?: return state
    return state
        .withRow(ModelPackRowUi(kind, ModelPackStatus.NOT_INSTALLED))
        .copy(pendingRemoveKind = null, statusMessage = "Removed ${kind.displayName} pack")
}

/** Disarms the two-tap removal confirmation. */
fun onCancelRemove(state: OfflineAiModelsUiState): OfflineAiModelsUiState = state.copy(pendingRemoveKind = null)

/** Clears the assertive error banner. */
fun onDismissError(state: OfflineAiModelsUiState): OfflineAiModelsUiState = state.copy(errorMessage = null)

private fun OfflineAiModelsUiState.withRow(row: ModelPackRowUi): OfflineAiModelsUiState =
    copy(rows = rows.map { if (it.kind == row.kind) row else it })

private fun OfflineAiModelsUiState.withRowStatus(
    kind: AiModelKind,
    status: ModelPackStatus,
): OfflineAiModelsUiState = copy(rows = rows.map { if (it.kind == kind) it.copy(status = status) else it })

private fun installedRowUi(
    kind: AiModelKind,
    pack: InstalledModelPack,
): ModelPackRowUi =
    ModelPackRowUi(
        kind = kind,
        status = ModelPackStatus.INSTALLED,
        installedPackId = pack.manifest.packId,
        installedFileName = pack.manifest.fileName,
        sizeBytes = pack.manifest.sizeBytes,
        activeBackend = pack.activeBackend,
        shortSha256 = pack.manifest.sha256Hex.take(SHORT_SHA_LENGTH),
    )
