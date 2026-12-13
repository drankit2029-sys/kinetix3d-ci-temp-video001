/*
 * Kinetix3D Studio — :ui-studio
 * Obsidian NLE **PresetPackageManager**: preset browser / importer / exporter
 * backed directly by 5A's [PresetBundleCodec] and [BuiltInTransitions.all]
 * (iterated dynamically; never hardcoded transition titles).
 *
 * - Pure callbacks: onApplyPreset: (PresetBundle) -> Unit,
 *   onExportPresetBytes: (PresetBundle, ByteArray) -> Unit,
 *   onRequestImportBytes: () -> Unit. Zero Android Activity coupling.
 * - Clean inline Obsidian error banners when PresetBundleCodec.decode(bytes)
 *   returns failure (corrupt CRC32, oversize > 4 MB, unknown schema, or cycle).
 *
 * Obsidian NLE only; zero stock M3 Card/AlertDialog/ModalBottomSheet/FilterChip.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.BuiltInTransitions
import com.kinetix3d.model.PresetBundle
import com.kinetix3d.model.PresetBundleCodec
import com.kinetix3d.model.PresetKind
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.StudioCard
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens

// ----------------------------------------------------------------------
// Pure helpers (pure-JVM testable)
// ----------------------------------------------------------------------

/** Result of importing a preset bundle. */
sealed interface PresetImportResult {
    /** Decoded + validated bundle. */
    data class Success(
        val bundle: PresetBundle,
    ) : PresetImportResult

    /** Clean inline error (corrupt CRC32, oversize > 4 MB, unknown schema, cycle, …). */
    data class Error(
        val message: String,
        val cause: Throwable? = null,
    ) : PresetImportResult
}

/** Max import size surfaced in errors. */
val PRESET_MAX_IMPORT_BYTES: Int get() = PresetBundleCodec.MAX_BUNDLE_BYTES

/**
 * Decode + validate [bytes] via [PresetBundleCodec.decode]; never throws.
 * Failure -> [PresetImportResult.Error] with clean message.
 */
fun decodePresetBundle(bytes: ByteArray): PresetImportResult =
    PresetBundleCodec.decode(bytes).fold(
        onSuccess = { PresetImportResult.Success(it) },
        onFailure = { error -> PresetImportResult.Error(presetErrorMessage(error, bytes.size), error) },
    )

/** Clean human-readable error for a failed decode. */
fun presetErrorMessage(
    error: Throwable,
    byteCount: Int? = null,
): String {
    val raw = error.message.orEmpty()
    val lower = raw.lowercase()
    val sizeNote = byteCount?.let { " ($it bytes)" }.orEmpty()
    return when {
        lower.contains("exceeds 4 mb") || (byteCount != null && byteCount > PresetBundleCodec.MAX_BUNDLE_BYTES) -> {
            "Preset is oversize$sizeNote — 4 MB maximum"
        }

        lower.contains("checksum") || lower.contains("crc") -> {
            "Preset is corrupt (CRC32 checksum mismatch)"
        }

        lower.contains("cycle") || lower.contains("feedback loop") -> {
            "Preset graph contains a cycle"
        }

        lower.contains("unknown operator schema") || lower.contains("unknown schema") -> {
            "Preset references an unknown operator schema"
        }

        lower.contains("not a kprs") || lower.contains("truncated") || lower.contains("payload length") ||
            lower.contains("well-formed") -> {
            "Preset file is corrupt or not a KPRS bundle"
        }

        lower.contains("schemaversion") || lower.contains("schema version") -> {
            "Unsupported preset schema version"
        }

        raw.isNotBlank() -> {
            "Preset could not be imported: $raw"
        }

        else -> {
            "Preset could not be imported$sizeNote"
        }
    }
}

/** Encode [bundle] for export via [PresetBundleCodec]. */
fun encodePresetBundle(bundle: PresetBundle): ByteArray = PresetBundleCodec.encode(bundle)

/** Built-in transitions, iterated dynamically (never hardcoded titles). */
fun builtInTransitionPresets(): List<PresetBundle> = BuiltInTransitions.all

/** Display label for a preset kind. */
fun presetKindLabel(kind: PresetKind): String =
    when (kind) {
        PresetKind.RACK -> "Rack"
        PresetKind.NODE_GRAPH -> "Node Graph"
        PresetKind.TRANSITION -> "Transition"
    }

// ----------------------------------------------------------------------
// UI
// ----------------------------------------------------------------------

/**
 * Obsidian preset browser / importer / exporter.
 *
 * @param builtInPresets defaults to [BuiltInTransitions.all] (dynamic)
 * @param userPresets additional user/imported presets
 * @param onApplyPreset (PresetBundle) -> Unit
 * @param onExportPresetBytes (PresetBundle, encoded KPRS bytes) -> Unit
 * @param onRequestImportBytes request host to supply bytes (zero Activity coupling)
 * @param pendingImportBytes host-supplied bytes after [onRequestImportBytes]; decoded here
 */
@Composable
fun PresetPackageManager(
    onApplyPreset: (PresetBundle) -> Unit,
    onExportPresetBytes: (PresetBundle, ByteArray) -> Unit,
    onRequestImportBytes: () -> Unit,
    modifier: Modifier = Modifier,
    builtInPresets: List<PresetBundle> = builtInTransitionPresets(),
    userPresets: List<PresetBundle> = emptyList(),
    pendingImportBytes: ByteArray? = null,
    title: String = "Presets",
) {
    var importError by remember { mutableStateOf<String?>(null) }
    var imported by remember { mutableStateOf<List<PresetBundle>>(emptyList()) }
    var lastProcessedImport by remember { mutableStateOf<ByteArray?>(null) }

    // decode host-supplied import bytes; surface inline Obsidian error banner on failure
    LaunchedEffect(pendingImportBytes) {
        val bytes = pendingImportBytes ?: return@LaunchedEffect
        if (bytes === lastProcessedImport) return@LaunchedEffect
        lastProcessedImport = bytes
        when (val result = decodePresetBundle(bytes)) {
            is PresetImportResult.Success -> {
                imported = imported + result.bundle
                importError = null
            }

            is PresetImportResult.Error -> {
                importError = result.message
            }
        }
    }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                title,
                color = LocalKinetixColors.current.inkPrimary,
                style = MaterialTheme.typography.titleMedium,
            )
            ObsidianIconButton(
                icon = PresetImportIcon,
                contentDescription = "Import preset",
                onClick = {
                    importError = null
                    onRequestImportBytes()
                },
                minTouchTarget = 44.dp,
                tint = LocalKinetixColors.current.accentPrimary,
            )
        }

        // inline Obsidian error banner
        importError?.let { message -> ObsidianErrorBanner(message = message, onDismiss = { importError = null }) }

        if (builtInPresets.isEmpty() && userPresets.isEmpty() && imported.isEmpty()) {
            Text(
                text = "No presets yet. Import a .kpreset file to get started.",
                color = LocalKinetixColors.current.inkMuted,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(vertical = 12.dp),
            )
        }
        if (builtInPresets.isNotEmpty()) {
            PresetSectionHeader("Built-in")
            builtInPresets.forEach { preset ->
                PresetRow(preset = preset, onApplyPreset = onApplyPreset, onExportPresetBytes = onExportPresetBytes)
            }
        }

        if (userPresets.isNotEmpty() || imported.isNotEmpty()) {
            PresetSectionHeader("My Presets")
            (userPresets + imported).forEach { preset ->
                PresetRow(preset = preset, onApplyPreset = onApplyPreset, onExportPresetBytes = onExportPresetBytes)
            }
        }
    }
}

@Composable
private fun PresetSectionHeader(label: String) {
    Text(
        text = label,
        color = LocalKinetixColors.current.inkSecondary,
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun PresetRow(
    preset: PresetBundle,
    onApplyPreset: (PresetBundle) -> Unit,
    onExportPresetBytes: (PresetBundle, ByteArray) -> Unit,
) {
    StudioCard(modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 44.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = preset.name,
                    color = LocalKinetixColors.current.inkPrimary,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${preset.graph.nodes.size} node(s)",
                    color = LocalKinetixColors.current.inkMuted,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                )
            }
            ObsidianPillBadge(text = presetKindLabel(preset.kind))
            ObsidianIconButton(
                icon = StudioIcons.Check,
                contentDescription = "Apply preset ${preset.name}",
                onClick = { onApplyPreset(preset) },
                minTouchTarget = 44.dp,
                tint = LocalKinetixColors.current.accentPrimary,
            )
            ObsidianIconButton(
                icon = StudioIcons.ExportShare,
                contentDescription = "Export preset ${preset.name}",
                onClick = { onExportPresetBytes(preset, encodePresetBundle(preset)) },
                minTouchTarget = 44.dp,
                tint = LocalKinetixColors.current.inkPrimary,
            )
        }
    }
}

/** Clean inline Obsidian error banner. */
@Composable
fun ObsidianErrorBanner(
    message: String,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .background(
                    LocalKinetixColors.current.semanticDanger.copy(alpha = 0.14f),
                    RoundedCornerShape(StudioShapeTokens.radiusMd),
                ).padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = StudioIcons.Warning,
            contentDescription = null,
            tint = LocalKinetixColors.current.semanticDanger,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = message,
            color = LocalKinetixColors.current.inkPrimary,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
        if (onDismiss != null) {
            ObsidianIconButton(
                icon = StudioIcons.Close,
                contentDescription = "Dismiss error",
                onClick = onDismiss,
                minTouchTarget = 44.dp,
                tint = LocalKinetixColors.current.inkSecondary,
            )
        }
    }
}

/** Custom zero-dependency import icon (no material-icons-extended). */
val PresetImportIcon: ImageVector by lazy {
    ImageVector
        .Builder(
            name = "PresetImport",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(fill = SolidColor(Color.White)) {
                // down-arrow into tray
                moveTo(12f, 3f)
                lineTo(12f, 13f)
                lineTo(8.5f, 9.5f)
                lineTo(7f, 11f)
                lineTo(12f, 16f)
                lineTo(17f, 11f)
                lineTo(15.5f, 9.5f)
                lineTo(13f, 13f)
                lineTo(13f, 3f)
                close()
                moveTo(4f, 17f)
                lineTo(4f, 21f)
                lineTo(20f, 21f)
                lineTo(20f, 17f)
                lineTo(18f, 17f)
                lineTo(18f, 19f)
                lineTo(6f, 19f)
                lineTo(6f, 17f)
                close()
            }
        }.build()
}
