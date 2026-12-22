package com.kinetix3d.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.InterchangeDiagnostic
import com.kinetix3d.model.InterchangeFormat
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.LocalReduceMotion
import com.kinetix3d.ui.theme.StudioCard
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioSurfaceClickable
import com.kinetix3d.ui.theme.studioTimecodeStyle
import com.kinetix3d.ui.theme.studioTouchTarget
import java.util.Locale

/** TASK-064 WS-2: standalone Obsidian/Studio panel for local editorial interchange (.otio / .fcpxml). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProInterchangePanel(
    state: ProInterchangeUiState,
    onSelectFormat: (InterchangeFormat) -> Unit,
    onSelectDirection: (InterchangeDirection) -> Unit,
    onToggleIncludeMarkers: (Boolean) -> Unit,
    onToggleIncludeTransitions: (Boolean) -> Unit,
    onExportSequence: () -> Unit,
    onPickImportFile: () -> Unit,
    onRequestApplyImport: () -> Unit,
    onConfirmApplyImport: () -> Unit,
    onCancelApplyImport: () -> Unit,
    onCopySummary: () -> Unit,
    onDismissError: () -> Unit,
    onCancelOperation: () -> Unit = {},
    enableScroll: Boolean = true,
    sheetHosted: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    val barInsets = if (sheetHosted) Modifier else Modifier.statusBarsPadding().navigationBarsPadding()
    Box(
        modifier = modifier.then(barInsets).displayCutoutPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            val fontScale = LocalDensity.current.fontScale
            val stackActions = maxWidth < 360.dp || (fontScale >= 1.3f && maxWidth < 560.dp)
            StudioCard(
                modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth().testTag("pro_interchange_panel"),
                containerColor = colors.surfaceElevated,
                contentPadding = PaddingValues(12.dp),
            ) {
                Column(
                    modifier = if (enableScroll) Modifier.verticalScroll(rememberScrollState()) else Modifier,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OfflineBadge()
                    SelectorSection(state, onSelectFormat, onSelectDirection)
                    OptionRow(
                        "Include Markers",
                        "interchange_toggle_markers",
                        state.includeMarkers,
                        !state.isBusy,
                        onToggleIncludeMarkers,
                    )
                    OptionRow(
                        "Include Transitions",
                        "interchange_toggle_transitions",
                        state.includeTransitions,
                        !state.isBusy,
                        onToggleIncludeTransitions,
                    )
                    SummaryCard(state)
                    if (state.pendingApplyImport) {
                        PanelText(
                            "Replace timeline with imported sequence?",
                            colors.inkPrimary,
                            Modifier
                                .fillMaxWidth()
                                .testTag("interchange_apply_prompt")
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        ActionPair(
                            stackActions = stackActions,
                            first = { slot ->
                                PanelButton(
                                    tag = "interchange_confirm_apply_button",
                                    onClick = onConfirmApplyImport,
                                    label = "Confirm Import",
                                    modifier = slot,
                                    enabled = !state.isBusy,
                                    containerColor = if (state.isBusy) colors.surfaceControl else colors.semanticWarn,
                                    contentColor = if (state.isBusy) colors.inkMuted else colors.onAccent,
                                )
                            },
                            second = { slot ->
                                PanelButton(
                                    tag = "interchange_cancel_apply_button",
                                    onClick = onCancelApplyImport,
                                    label = "Cancel",
                                    modifier = slot,
                                    enabled = !state.isBusy,
                                    borderColor = colors.inkMuted.copy(alpha = 0.75f),
                                )
                            },
                        )
                    }
                    if (state.isBusy) BusyRow(onCancelOperation)
                    Actions(
                        state,
                        stackActions,
                        onExportSequence,
                        onPickImportFile,
                        onRequestApplyImport,
                        onCopySummary,
                    )
                    state.errorMessage?.let {
                        Banner(it, isError = true, enabled = !state.isBusy, onDismiss = onDismissError)
                    }
                    state.statusMessage?.let { Banner(it, isError = false, enabled = false) }
                    DiagnosticsList(state.diagnostics)
                }
            }
        }
    }
}

@Composable
private fun OfflineBadge() {
    val colors = LocalKinetixColors.current
    val shape = RoundedCornerShape(StudioShapeTokens.radiusPill)
    Row(
        modifier =
            Modifier
                .testTag("interchange_offline_badge")
                .clip(shape)
                .background(colors.semanticSuccess.copy(alpha = 0.14f), shape)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SmallIcon(StudioIcons.Lock, colors.semanticSuccess)
        PanelText(
            "100% Offline • Local .otio / .fcpxml",
            colors.semanticSuccess,
            Modifier.testTag("interchange_offline_badge_text"),
            MaterialTheme.typography.labelMedium,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SelectorSection(
    state: ProInterchangeUiState,
    onSelectFormat: (InterchangeFormat) -> Unit,
    onSelectDirection: (InterchangeDirection) -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        InterchangeFormat.entries.forEach { format ->
            SelectionPill(
                tag = "interchange_format_${format.name.lowercase(Locale.US)}",
                label = interchangeFormatLabel(format),
                isSelected = state.selectedFormat == format,
                isBusy = state.isBusy,
                onClick = { onSelectFormat(format) },
            )
        }
    }
    Row(modifier = Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SelectionPill(
            tag = "interchange_dir_export",
            label = "Export",
            isSelected = state.direction == InterchangeDirection.EXPORT,
            isBusy = state.isBusy,
            onClick = { onSelectDirection(InterchangeDirection.EXPORT) },
            icon = StudioIcons.ArrowUp,
        )
        SelectionPill(
            tag = "interchange_dir_import",
            label = "Import",
            isSelected = state.direction == InterchangeDirection.IMPORT,
            isBusy = state.isBusy,
            onClick = { onSelectDirection(InterchangeDirection.IMPORT) },
            icon = StudioIcons.ArrowDown,
        )
    }
}

@Composable
private fun SelectionPill(
    tag: String,
    label: String,
    isSelected: Boolean,
    isBusy: Boolean,
    onClick: () -> Unit,
    icon: ImageVector? = null,
) {
    val colors = LocalKinetixColors.current
    val shape = RoundedCornerShape(StudioShapeTokens.radiusPill)
    val touchTarget = studioTouchTarget(compactDp = 32.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val borderColor = if (isFocused || isSelected) colors.accentPrimary else colors.inkMuted.copy(alpha = 0.75f)
    val tint = if (isSelected) colors.inkPrimary else colors.inkSecondary
    Box(
        modifier =
            Modifier
                .testTag(tag)
                .defaultMinSize(minWidth = touchTarget, minHeight = touchTarget)
                .clip(shape)
                .background(if (isSelected) colors.accentSoft else colors.surfaceControl, shape)
                .graphicsLayer { alpha = if (isBusy) 0.45f else 1f }
                .border(if (isFocused) 1.5.dp else 1.dp, borderColor, shape)
                .focusable(interactionSource = interactionSource)
                .selectable(
                    selected = isSelected,
                    enabled = !isBusy,
                    interactionSource = interactionSource,
                    indication = ripple(bounded = true),
                    role = Role.RadioButton,
                    onClick = onClick,
                ).padding(horizontal = 12.dp, vertical = 6.dp)
                .semantics(mergeDescendants = true) {},
        contentAlignment = Alignment.Center,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            icon?.let { SmallIcon(it, tint) }
            PanelText(label, tint, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun OptionRow(
    label: String,
    tag: String,
    checked: Boolean,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val colors = LocalKinetixColors.current
    val shape = RoundedCornerShape(StudioShapeTokens.radiusMd)
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag(tag)
                .clip(shape)
                .then(if (isFocused) Modifier.border(1.5.dp, colors.accentPrimary, shape) else Modifier)
                .focusable(interactionSource = interactionSource)
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    interactionSource = interactionSource,
                    indication = ripple(bounded = true),
                    role = Role.Switch,
                    onValueChange = onToggle,
                ).semantics(mergeDescendants = true) {}
                .padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PanelText(label, colors.inkPrimary, Modifier.weight(1f))
        InterchangeSwitchTrack(checked = checked, enabled = enabled)
    }
}

@Composable
private fun InterchangeSwitchTrack(
    checked: Boolean,
    enabled: Boolean,
) {
    val colors = LocalKinetixColors.current
    val shape = RoundedCornerShape(StudioShapeTokens.radiusPill)
    Box(
        modifier =
            Modifier
                .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
                .size(width = 36.dp, height = 20.dp)
                .clip(shape)
                .background(if (checked) colors.accentPrimary else colors.surfaceControl)
                .border(1.dp, colors.inkMuted.copy(alpha = 0.75f), shape)
                .padding(2.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .size(16.dp)
                .clip(CircleShape)
                .background(if (checked) colors.onAccent else colors.inkPrimary),
        )
    }
}

@Composable
private fun SummaryCard(state: ProInterchangeUiState) {
    val colors = LocalKinetixColors.current
    val summaryName =
        (if (state.direction == InterchangeDirection.IMPORT) state.previewedImportFileName?.ifBlank { null } else null)
            ?: state.activeSequenceName.ifBlank { "Untitled Sequence" }
    val summaryTitle = state.lastExportedFileName?.let { "$summaryName\nLast export: $it" } ?: summaryName
    StudioCard(
        modifier = Modifier.fillMaxWidth().testTag("interchange_summary_card"),
        containerColor = colors.surfaceControl,
        contentPadding = PaddingValues(10.dp),
    ) {
        PanelText(
            summaryTitle,
            colors.inkPrimary,
            Modifier.fillMaxWidth().testTag("interchange_summary_name"),
            MaterialTheme.typography.titleMedium,
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            PanelText(
                "Tracks ${state.metrics.trackCount} · Clips ${state.metrics.clipCount} · " +
                    "Transitions ${state.metrics.transitionCount}",
                colors.inkSecondary,
                Modifier.fillMaxWidth().testTag("interchange_metrics_counts"),
                studioTimecodeStyle(colors.inkSecondary),
            )
            PanelText(
                "Markers ${state.metrics.markerCount} · Assets ${state.metrics.assetCount} · " +
                    "Size ${formatInterchangeBytes(state.metrics.byteSize)}",
                colors.inkSecondary,
                Modifier.fillMaxWidth().testTag("interchange_metrics_size"),
                studioTimecodeStyle(colors.inkSecondary),
            )
        }
    }
}

@Composable
private fun BusyRow(onCancelOperation: () -> Unit) {
    val colors = LocalKinetixColors.current
    Row(
        modifier = Modifier.fillMaxWidth().testTag("interchange_busy_row"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (LocalReduceMotion.current) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(colors.accentPrimary))
        } else {
            CircularProgressIndicator(Modifier.size(16.dp), color = colors.accentPrimary, strokeWidth = 2.dp)
        }
        PanelText("Processing interchange...", colors.inkSecondary, Modifier.weight(1f))
        PanelButton(
            tag = "interchange_cancel_busy_button",
            onClick = onCancelOperation,
            label = "Cancel",
        )
    }
}

@Composable
private fun Actions(
    state: ProInterchangeUiState,
    stackActions: Boolean,
    onExportSequence: () -> Unit,
    onPickImportFile: () -> Unit,
    onRequestApplyImport: () -> Unit,
    onCopySummary: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    val exportMode = state.direction == InterchangeDirection.EXPORT
    val copyEnabled = !state.isBusy && (state.lastExportedFileName != null || state.previewedImportFileName != null)
    val applyEnabled = !state.isBusy && state.previewedImportFileName != null && state.metrics.errorCount == 0
    val secondEnabled = if (exportMode) copyEnabled else applyEnabled
    ActionPair(
        stackActions = stackActions,
        first = { slot ->
            PanelButton(
                tag = if (exportMode) "interchange_export_button" else "interchange_pick_import_button",
                onClick = if (exportMode) onExportSequence else onPickImportFile,
                icon = if (exportMode) StudioIcons.ExportShare else StudioIcons.Code,
                label = if (exportMode) "Export Sequence" else "Choose Local File",
                modifier = slot,
                enabled = !state.isBusy,
                containerColor = if (state.isBusy) colors.surfaceControl else colors.accentPrimary,
                contentColor = if (state.isBusy) colors.inkMuted else colors.onAccent,
            )
        },
        second = { slot ->
            PanelButton(
                tag = if (exportMode) "interchange_copy_summary_button" else "interchange_apply_import_button",
                onClick = if (exportMode) onCopySummary else onRequestApplyImport,
                icon = if (exportMode) StudioIcons.Copy else StudioIcons.Layers,
                label = if (exportMode) "Copy Summary" else "Apply Import",
                modifier = slot,
                enabled = secondEnabled,
                contentColor = if (secondEnabled) colors.inkPrimary else colors.inkMuted,
                borderColor = if (secondEnabled) colors.inkMuted.copy(alpha = 0.75f) else Color.Transparent,
            )
        },
    )
}

@Composable
private fun ActionPair(
    stackActions: Boolean,
    first: @Composable (Modifier) -> Unit,
    second: @Composable (Modifier) -> Unit,
) {
    if (stackActions) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            first(Modifier.fillMaxWidth())
            second(Modifier.fillMaxWidth())
        }
    } else {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            first(Modifier.weight(1f))
            second(Modifier.weight(1f))
        }
    }
}

@Composable
private fun PanelButton(
    tag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color = LocalKinetixColors.current.surfaceControl,
    contentColor: Color = LocalKinetixColors.current.inkPrimary,
    borderColor: Color = Color.Transparent,
    icon: ImageVector? = null,
    label: String? = null,
) {
    val touchTarget = studioTouchTarget(compactDp = 32.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    Box(
        modifier =
            modifier
                .testTag(tag)
                .focusable(interactionSource = interactionSource)
                .studioSurfaceClickable(
                    shape = RoundedCornerShape(StudioShapeTokens.radiusMd),
                    containerColor = containerColor,
                    borderWidth = if (isFocused) 1.5.dp else 1.dp,
                    borderColor = if (isFocused) LocalKinetixColors.current.accentPrimary else borderColor,
                    minTouchW = touchTarget,
                    minTouchH = touchTarget,
                    enabled = enabled,
                    role = Role.Button,
                    interactionSource = interactionSource,
                    innerH = 12.dp,
                    innerV = 6.dp,
                    onClick = onClick,
                ),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            icon?.let { SmallIcon(it, contentColor) }
            label?.let { PanelText(it, contentColor, style = MaterialTheme.typography.labelLarge) }
        }
    }
}

@Composable
private fun Banner(
    message: String,
    isError: Boolean,
    enabled: Boolean,
    onDismiss: (() -> Unit)? = null,
) {
    val colors = LocalKinetixColors.current
    val shape = RoundedCornerShape(StudioShapeTokens.radiusMd)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(if (isError) "interchange_error_banner" else "interchange_status_banner")
                .clip(shape)
                .background(if (isError) colors.semanticDanger.copy(alpha = 0.14f) else colors.surfaceControl, shape)
                .semantics { liveRegion = if (isError) LiveRegionMode.Assertive else LiveRegionMode.Polite }
                .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SmallIcon(
            if (isError) StudioIcons.Warning else StudioIcons.Check,
            if (isError) colors.semanticDanger else colors.semanticSuccess,
        )
        PanelText(
            message,
            if (isError) colors.semanticDanger else colors.inkPrimary,
            Modifier.weight(1f).testTag(if (isError) "interchange_error_text" else "interchange_status_text"),
        )
        onDismiss?.let { dismiss ->
            PanelButton(
                tag = "interchange_dismiss_error_button",
                onClick = dismiss,
                modifier = Modifier.semantics { contentDescription = "Dismiss error" },
                enabled = enabled,
                icon = StudioIcons.Close,
                contentColor = colors.semanticDanger,
            )
        }
    }
}

@Composable
private fun DiagnosticsList(diagnostics: List<InterchangeDiagnostic>) {
    if (diagnostics.isEmpty()) return
    val colors = LocalKinetixColors.current
    Column(
        modifier = Modifier.fillMaxWidth().testTag("interchange_diagnostics_section"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        diagnostics.take(8).forEachIndexed { index, diagnostic ->
            val tint = if (diagnostic.code.isFatal) colors.semanticDanger else colors.semanticWarn
            Row(
                modifier = Modifier.fillMaxWidth().testTag("interchange_diagnostic_$index"),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.Top,
            ) {
                PanelText(
                    if (diagnostic.code.isFatal) "Error" else "Warning",
                    tint,
                    style = MaterialTheme.typography.labelMedium,
                )
                PanelText(
                    diagnostic.location?.let { "${diagnostic.message} ($it)" } ?: diagnostic.message,
                    colors.inkSecondary,
                    Modifier.weight(1f),
                )
            }
        }
        if (diagnostics.size > 8) {
            PanelText(
                "+${diagnostics.size - 8} more diagnostics",
                colors.inkSecondary,
                Modifier.testTag("interchange_diagnostics_more"),
            )
        }
    }
}

@Composable
private fun SmallIcon(
    icon: ImageVector,
    tint: Color,
) {
    Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(14.dp), tint = tint)
}

@Composable
private fun PanelText(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodySmall,
) {
    Text(
        text = text,
        color = color,
        style = style,
        softWrap = true,
        maxLines = Int.MAX_VALUE,
        modifier = modifier,
    )
}
