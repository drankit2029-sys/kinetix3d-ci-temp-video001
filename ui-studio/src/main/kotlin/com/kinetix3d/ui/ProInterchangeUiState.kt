package com.kinetix3d.ui

import androidx.compose.runtime.Immutable
import com.kinetix3d.model.InterchangeDiagnostic
import com.kinetix3d.model.InterchangeExportResult
import com.kinetix3d.model.InterchangeFormat
import com.kinetix3d.model.InterchangeImportResult
import java.util.Locale

/** TASK-064 WS-2: which side of the editorial interchange the panel is driving. */
enum class InterchangeDirection {
    EXPORT,
    IMPORT,
}

/** TASK-064 WS-2: compact counts shared by the export result and the import preview. */
@Immutable
data class InterchangeSummaryMetrics(
    val trackCount: Int = 0,
    val clipCount: Int = 0,
    val transitionCount: Int = 0,
    val markerCount: Int = 0,
    val assetCount: Int = 0,
    val warningCount: Int = 0,
    val errorCount: Int = 0,
    val byteSize: Int = 0,
)

/** TASK-064 WS-2: immutable snapshot rendered by [ProInterchangePanel]. */
@Immutable
data class ProInterchangeUiState(
    val selectedFormat: InterchangeFormat = InterchangeFormat.OTIO,
    val direction: InterchangeDirection = InterchangeDirection.EXPORT,
    val includeMarkers: Boolean = true,
    val includeTransitions: Boolean = true,
    val activeSequenceName: String = "",
    val lastExportedFileName: String? = null,
    val previewedImportFileName: String? = null,
    val metrics: InterchangeSummaryMetrics = InterchangeSummaryMetrics(),
    val diagnostics: List<InterchangeDiagnostic> = emptyList(),
    val pendingApplyImport: Boolean = false,
    val isBusy: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

fun onSelectFormat(
    state: ProInterchangeUiState,
    format: InterchangeFormat,
): ProInterchangeUiState = state.copy(selectedFormat = format, pendingApplyImport = false)

fun onSelectDirection(
    state: ProInterchangeUiState,
    direction: InterchangeDirection,
): ProInterchangeUiState = state.copy(direction = direction, pendingApplyImport = false, errorMessage = null)

fun onToggleIncludeMarkers(
    state: ProInterchangeUiState,
    enabled: Boolean,
): ProInterchangeUiState = state.copy(includeMarkers = enabled)

fun onToggleIncludeTransitions(
    state: ProInterchangeUiState,
    enabled: Boolean,
): ProInterchangeUiState = state.copy(includeTransitions = enabled)

fun onExportCompleted(
    state: ProInterchangeUiState,
    fileName: String,
    result: InterchangeExportResult,
): ProInterchangeUiState {
    val errors = result.diagnostics.count { it.code.isFatal }
    return state.copy(
        lastExportedFileName = fileName,
        metrics =
            InterchangeSummaryMetrics(
                trackCount = result.trackCount,
                clipCount = result.clipCount,
                transitionCount = result.transitionCount,
                markerCount = result.markerCount,
                assetCount = result.assetCount,
                warningCount = result.diagnostics.size - errors,
                errorCount = errors,
                byteSize = result.byteSize,
            ),
        diagnostics = result.diagnostics,
        pendingApplyImport = false,
        isBusy = false,
        statusMessage = "Exported $fileName",
        errorMessage = result.diagnostics.firstOrNull { it.code.isFatal }?.message,
    )
}

fun onImportPreviewed(
    state: ProInterchangeUiState,
    fileName: String,
    result: InterchangeImportResult,
): ProInterchangeUiState {
    val errors = result.diagnostics.count { it.code.isFatal }
    val composition = result.composition
    return state.copy(
        selectedFormat = result.detectedFormat ?: state.selectedFormat,
        previewedImportFileName = fileName,
        metrics =
            InterchangeSummaryMetrics(
                trackCount = composition?.tracks?.size ?: 0,
                clipCount = composition?.clips?.size ?: 0,
                transitionCount = composition?.transitions?.size ?: 0,
                markerCount = result.markers.size,
                assetCount = result.mediaPool.size,
                warningCount = result.diagnostics.size - errors,
                errorCount = errors,
            ),
        diagnostics = result.diagnostics,
        pendingApplyImport = false,
        isBusy = false,
        statusMessage = "Import preview ready: $fileName",
        errorMessage = result.diagnostics.firstOrNull { it.code.isFatal }?.message,
    )
}

fun onRequestApplyImport(state: ProInterchangeUiState): ProInterchangeUiState =
    state.copy(
        pendingApplyImport = state.previewedImportFileName != null && state.metrics.errorCount == 0,
    )

fun onConfirmApplyImport(state: ProInterchangeUiState): ProInterchangeUiState =
    state.copy(
        pendingApplyImport = false,
        statusMessage =
            state.previewedImportFileName?.let { fileName ->
                "Applied $fileName to the timeline."
            } ?: "Import applied to the timeline.",
    )

fun onCancelApplyImport(state: ProInterchangeUiState): ProInterchangeUiState = state.copy(pendingApplyImport = false)

fun onDismissError(state: ProInterchangeUiState): ProInterchangeUiState = state.copy(errorMessage = null)

/** Human-readable byte size; negative input clamps to "0 B" and Locale.US keeps the decimal dot stable. */
fun formatInterchangeBytes(bytes: Int): String {
    val clamped = bytes.coerceAtLeast(0).toLong()
    return when {
        clamped < BYTES_PER_KB -> "$clamped B"
        clamped < BYTES_PER_MB -> String.format(Locale.US, "%.1f KB", clamped / BYTES_PER_KB.toDouble())
        else -> String.format(Locale.US, "%.1f MB", clamped / BYTES_PER_MB.toDouble())
    }
}

/** Friendly format label; raw enum names never reach the UI. */
fun interchangeFormatLabel(format: InterchangeFormat): String =
    when (format) {
        InterchangeFormat.OTIO -> "OpenTimelineIO (.otio)"
        InterchangeFormat.FCPXML_1_10 -> "FCPXML 1.10"
        InterchangeFormat.FCPXML_1_11 -> "FCPXML 1.11 (Resolve)"
    }

/** Human-readable warning/error roll-up; raw enum names never reach the UI. */
fun interchangeDiagnosticSummary(diagnostics: List<InterchangeDiagnostic>): String {
    if (diagnostics.isEmpty()) return "No diagnostics"
    val errors = diagnostics.count { it.code.isFatal }
    val warnings = diagnostics.size - errors
    val parts = mutableListOf<String>()
    if (errors > 0) parts += if (errors == 1) "1 error" else "$errors errors"
    if (warnings > 0) parts += if (warnings == 1) "1 warning" else "$warnings warnings"
    return parts.joinToString(", ")
}

private const val BYTES_PER_KB = 1024L

private const val BYTES_PER_MB = 1024L * 1024L
