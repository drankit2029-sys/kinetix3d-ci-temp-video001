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
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.BuiltInTransitions
import com.kinetix3d.model.PresetBundle
import com.kinetix3d.model.PresetBundleCodec
import com.kinetix3d.model.PresetKind
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioCard
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import kotlinx.coroutines.delay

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
    var selectedKindIndex by rememberSaveable { mutableIntStateOf(0) }
    var appliedFeedback by remember { mutableStateOf<String?>(null) }
    var appliedNonce by remember { mutableIntStateOf(0) }
    var duplicateNotice by remember { mutableStateOf<String?>(null) }
    var duplicateNonce by remember { mutableIntStateOf(0) }
    AutoClearFeedback(appliedFeedback, appliedNonce) { appliedFeedback = null }
    AutoClearFeedback(duplicateNotice, duplicateNonce) { duplicateNotice = null }
    DisposableEffect(Unit) {
        onDispose {
            appliedFeedback = null
            duplicateNotice = null
        }
    }

    LaunchedEffect(pendingImportBytes) {
        val bytes = pendingImportBytes ?: return@LaunchedEffect
        if (bytes === lastProcessedImport) return@LaunchedEffect
        lastProcessedImport = bytes
        when (val result = decodePresetBundle(bytes)) {
            is PresetImportResult.Success -> {
                val bundle = result.bundle
                val isDuplicate = imported.any { it == bundle } || userPresets.any { it == bundle }
                if (isDuplicate) {
                    duplicateNotice = "Preset ${bundle.name} already imported"
                    duplicateNonce++
                } else {
                    imported = imported + bundle
                }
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
            Text(title, color = LocalKinetixColors.current.inkPrimary, style = MaterialTheme.typography.titleMedium)
            ObsidianIconButton(
                icon = PresetImportIcon,
                contentDescription = "Import preset",
                onClick = {
                    importError = null
                    onRequestImportBytes()
                },
                minTouchTarget = 48.dp,
                tint = LocalKinetixColors.current.accentPrimary,
            )
        }

        ObsidianSegmentedBar(
            items = listOf("All", "Rack", "Node Graph", "Transition"),
            selectedIndex = selectedKindIndex,
            onSelect = { selectedKindIndex = it },
            modifier = Modifier.fillMaxWidth(),
            minTouchTarget = 48.dp,
        )

        importError?.let { message -> ObsidianErrorBanner(message = message, onDismiss = { importError = null }) }
        appliedFeedback?.let { LiveRegionText("Applied $it", LocalKinetixColors.current.accentPrimary) }
        duplicateNotice?.let { LiveRegionText(it, LocalKinetixColors.current.semanticWarn) }

        val selectedKind = PresetKind.entries.getOrNull(selectedKindIndex - 1)
        val allUserPresets = userPresets + imported
        val filteredBuiltIns = builtInPresets.filter { selectedKind == null || it.kind == selectedKind }
        val filteredUserPresets = allUserPresets.filter { selectedKind == null || it.kind == selectedKind }
        val hasAnyPresets = builtInPresets.isNotEmpty() || allUserPresets.isNotEmpty()
        val applyPreset: (PresetBundle) -> Unit = { preset ->
            onApplyPreset(preset)
            appliedFeedback = preset.name
            appliedNonce++
        }

        val emptyMessage =
            when {
                !hasAnyPresets -> "No presets yet. Import a .kpreset file to get started."
                filteredBuiltIns.isEmpty() && filteredUserPresets.isEmpty() -> "No presets match this filter."
                else -> null
            }
        emptyMessage?.let {
            Text(it, color = LocalKinetixColors.current.inkMuted, style = MaterialTheme.typography.bodySmall)
        }
        listOf("Built-in" to filteredBuiltIns, "My Presets" to filteredUserPresets).forEach { (label, presets) ->
            if (presets.isEmpty()) return@forEach
            PresetSectionHeader(label)
            presets.forEach { PresetRow(it, applyPreset, onExportPresetBytes) }
        }
    }
}

@Composable
private fun PresetSectionHeader(label: String) {
    Text(
        text = label,
        color = LocalKinetixColors.current.inkSecondary,
        style = MaterialTheme.typography.labelMedium,
    )
}

@Composable
private fun PresetRow(
    preset: PresetBundle,
    onApplyPreset: (PresetBundle) -> Unit,
    onExportPresetBytes: (PresetBundle, ByteArray) -> Unit,
) {
    StudioCard(modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val stacked = maxWidth < 400.dp || LocalDensity.current.fontScale >= 1.5f
            val rowModifier = Modifier.fillMaxWidth()
            val rowAlignment = Alignment.CenterVertically
            val rowArrangement = Arrangement.spacedBy(8.dp)
            if (stacked) {
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = rowModifier,
                        verticalAlignment = rowAlignment,
                        horizontalArrangement = rowArrangement,
                    ) {
                        PresetName(preset, Modifier.weight(1f), maxLines = 2)
                        ObsidianPillBadge(text = presetKindLabel(preset.kind))
                    }
                    Row(
                        modifier = rowModifier,
                        verticalAlignment = rowAlignment,
                        horizontalArrangement = rowArrangement,
                    ) {
                        PresetNodeCount(preset, Modifier.weight(1f))
                        PresetRowButtons(preset, onApplyPreset, onExportPresetBytes)
                    }
                }
            } else {
                Row(modifier = rowModifier, verticalAlignment = rowAlignment, horizontalArrangement = rowArrangement) {
                    Column(modifier = Modifier.weight(1f)) {
                        PresetName(preset, Modifier, maxLines = 1)
                        PresetNodeCount(preset, Modifier)
                    }
                    ObsidianPillBadge(text = presetKindLabel(preset.kind))
                    PresetRowButtons(preset, onApplyPreset, onExportPresetBytes)
                }
            }
        }
    }
}

@Composable
private fun PresetName(
    preset: PresetBundle,
    modifier: Modifier,
    maxLines: Int,
) {
    Text(
        preset.name,
        color = LocalKinetixColors.current.inkPrimary,
        style = MaterialTheme.typography.bodyMedium,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

@Composable
private fun PresetNodeCount(
    preset: PresetBundle,
    modifier: Modifier,
) {
    Text(
        "${preset.graph.nodes.size} node(s)",
        color = LocalKinetixColors.current.inkMuted,
        style = MaterialTheme.typography.labelSmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

@Composable
private fun PresetRowButtons(
    preset: PresetBundle,
    onApplyPreset: (PresetBundle) -> Unit,
    onExportPresetBytes: (PresetBundle, ByteArray) -> Unit,
) {
    ObsidianIconButton(
        icon = StudioIcons.Check,
        contentDescription = "Apply preset ${preset.name}",
        onClick = { onApplyPreset(preset) },
        minTouchTarget = 48.dp,
        tint = LocalKinetixColors.current.accentPrimary,
    )
    ObsidianIconButton(
        icon = StudioIcons.ExportShare,
        contentDescription = "Export preset ${preset.name}",
        onClick = { onExportPresetBytes(preset, encodePresetBundle(preset)) },
        minTouchTarget = 48.dp,
        tint = LocalKinetixColors.current.inkPrimary,
    )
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
                minTouchTarget = 48.dp,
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

@Composable
private fun AutoClearFeedback(
    feedback: String?,
    nonce: Int,
    clear: () -> Unit,
) {
    LaunchedEffect(feedback, nonce) {
        if (feedback != null) {
            delay(2_000L)
            clear()
        }
    }
}

@Composable
private fun LiveRegionText(
    text: String,
    color: Color,
) {
    Text(
        text,
        color = color,
        style = MaterialTheme.typography.labelMedium,
        modifier =
            Modifier.semantics {
                liveRegion =
                    LiveRegionMode.Polite
            },
    )
}
