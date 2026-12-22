package com.kinetix3d.ui.inspector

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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.kinetix3d.ai.AiModelKind
import com.kinetix3d.ai.ModelPackStatus
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioCard
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioSurfaceClickable
import com.kinetix3d.ui.theme.studioTimecodeStyle
import com.kinetix3d.ui.theme.studioTouchTarget
import java.util.Locale

/**
 * TASK-063 WS-2: standalone Obsidian/Studio panel for the offline AI model pack manager.
 * Model packs are local .kmodel/.tflite files only; this panel never triggers a network load.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OfflineAiModelsPanel(
    state: OfflineAiModelsUiState,
    onSelectKind: (AiModelKind) -> Unit,
    onLoadLocalPack: (AiModelKind) -> Unit,
    onRequestRemove: (AiModelKind) -> Unit,
    onConfirmRemove: () -> Unit,
    onCancelRemove: () -> Unit,
    onDismissError: () -> Unit,
    enableScroll: Boolean = true,
    applyImePadding: Boolean = true,
    reserveBottomNavInset: Boolean = false,
    applyDisplayCutoutPadding: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .then(if (applyDisplayCutoutPadding) Modifier.displayCutoutPadding() else Modifier)
                .then(if (applyImePadding) Modifier.imePadding() else Modifier)
                .then(if (reserveBottomNavInset) Modifier.navigationBarsPadding() else Modifier),
        contentAlignment = Alignment.TopCenter,
    ) {
        StudioCard(
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth().testTag("offline_ai_models_panel"),
            containerColor = LocalKinetixColors.current.surfaceElevated,
            contentPadding = PaddingValues(12.dp),
        ) {
            BoxWithConstraints {
                val fontScale = LocalDensity.current.fontScale
                val stackActions =
                    maxWidth <= 320.dp ||
                        (maxWidth <= 380.dp && fontScale >= 1.15f) ||
                        (maxWidth <= 420.dp && fontScale >= 1.3f) ||
                        (maxWidth <= 560.dp && fontScale >= 1.5f)
                Column(
                    modifier = if (enableScroll) Modifier.verticalScroll(rememberScrollState()) else Modifier,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PanelHeader(state)
                    KindSelector(state = state, onSelectKind = onSelectKind)
                    DetailCard(state)
                    state.errorMessage?.let { Banner(it, isError = true, onDismissError = onDismissError) }
                    state.statusMessage?.let { Banner(it, isError = false, onDismissError = onDismissError) }
                    Actions(
                        state = state,
                        stackActions = stackActions,
                        onLoadLocalPack = onLoadLocalPack,
                        onRequestRemove = onRequestRemove,
                        onConfirmRemove = onConfirmRemove,
                        onCancelRemove = onCancelRemove,
                    )
                }
            }
        }
    }
}

@Composable
private fun PanelHeader(state: OfflineAiModelsUiState) {
    val colors = LocalKinetixColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = StudioIcons.Layers,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = colors.accentPrimary,
        )
        Text(
            text = "Offline AI Models",
            color = colors.inkPrimary,
            style = MaterialTheme.typography.titleMedium,
            softWrap = true,
            maxLines = Int.MAX_VALUE,
        )
    }
    val badgeShape = RoundedCornerShape(StudioShapeTokens.radiusPill)
    Row(
        modifier =
            Modifier
                .testTag("ai_models_offline_badge")
                .clip(badgeShape)
                .background(colors.semanticSuccess.copy(alpha = 0.14f), badgeShape)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = StudioIcons.Lock,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = colors.semanticSuccess,
        )
        Text(
            text = "100% Offline • Local .kmodel/.tflite",
            color = colors.semanticSuccess,
            style = MaterialTheme.typography.labelMedium,
            softWrap = true,
            maxLines = Int.MAX_VALUE,
        )
    }
    Text(
        text = summaryBannerText(state),
        color = colors.inkSecondary,
        style = MaterialTheme.typography.bodySmall,
        softWrap = true,
        maxLines = Int.MAX_VALUE,
        modifier = Modifier.fillMaxWidth().testTag("ai_models_summary"),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KindSelector(
    state: OfflineAiModelsUiState,
    onSelectKind: (AiModelKind) -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        AiModelKind.entries.forEach { kind ->
            ModelKindChip(
                kind = kind,
                status = state.rows.firstOrNull { it.kind == kind }?.status ?: ModelPackStatus.NOT_INSTALLED,
                isSelected = state.selectedKind == kind,
                onClick = { onSelectKind(kind) },
            )
        }
    }
}

@Composable
private fun ModelKindChip(
    kind: AiModelKind,
    status: ModelPackStatus,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    val touchTarget = studioTouchTarget(compactDp = 32.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val shape = RoundedCornerShape(StudioShapeTokens.radiusPill)
    val borderColor = if (isFocused || isSelected) colors.accentPrimary else colors.inkMuted.copy(alpha = 0.75f)
    Box(
        modifier =
            Modifier
                .defaultMinSize(minWidth = touchTarget, minHeight = touchTarget)
                .clip(shape)
                .background(if (isSelected) colors.accentSoft else colors.surfaceControl, shape)
                .border(if (isFocused) 1.5.dp else 1.dp, borderColor, shape)
                .testTag("ai_model_chip_${kind.name.lowercase(Locale.ROOT)}")
                .focusable()
                .selectable(
                    selected = isSelected,
                    interactionSource = interactionSource,
                    indication = ripple(bounded = true),
                    role = Role.RadioButton,
                    onClick = onClick,
                ).semantics(mergeDescendants = true) {
                    val selection = if (isSelected) "Selected" else "Not selected"
                    stateDescription = "$selection, ${modelPackStatusLabel(status)}"
                }.padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = kind.displayName,
            color = if (isSelected) colors.inkPrimary else colors.inkSecondary,
            style = MaterialTheme.typography.labelMedium,
            softWrap = true,
            maxLines = Int.MAX_VALUE,
            modifier = Modifier.testTag("ai_model_chip_label_${kind.name.lowercase(Locale.ROOT)}"),
        )
    }
}

@Composable
private fun DetailCard(state: OfflineAiModelsUiState) {
    val colors = LocalKinetixColors.current
    val row = state.selectedRow
    val shape = RoundedCornerShape(StudioShapeTokens.radiusMd)
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("ai_models_detail_card")
                .clip(shape)
                .background(colors.surfaceControl, shape)
                .border(1.dp, colors.inkMuted.copy(alpha = 0.75f), shape)
                .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = row.kind.displayName,
            color = colors.inkPrimary,
            style = MaterialTheme.typography.bodyMedium,
            softWrap = true,
            maxLines = Int.MAX_VALUE,
            modifier = Modifier.fillMaxWidth().testTag("ai_models_detail_kind"),
        )
        Text(
            text = modelPackStatusLabel(row.status),
            color =
                when (row.status) {
                    ModelPackStatus.NOT_INSTALLED -> colors.inkSecondary
                    ModelPackStatus.VALIDATING -> colors.semanticWarn
                    ModelPackStatus.INSTALLED -> colors.semanticSuccess
                    ModelPackStatus.INVALID -> colors.semanticDanger
                },
            style = MaterialTheme.typography.labelMedium,
            softWrap = true,
            maxLines = Int.MAX_VALUE,
            modifier = Modifier.fillMaxWidth().testTag("ai_models_detail_status"),
        )
        if (row.status == ModelPackStatus.INSTALLED) {
            DetailValue("Pack", row.installedPackId, "ai_models_detail_pack_id")
            DetailValue("File", row.installedFileName, "ai_models_detail_file_name")
            DetailValue("Size", formatPackSize(row.sizeBytes), "ai_models_detail_size")
            DetailValue("Backend", backendLabel(row.activeBackend), "ai_models_detail_backend")
            DetailValue("SHA-256", row.shortSha256, "ai_models_detail_sha", monospace = true)
        }
    }
}

@Composable
private fun DetailValue(
    label: String,
    value: String?,
    tag: String,
    monospace: Boolean = false,
) {
    if (value.isNullOrBlank()) return
    val colors = LocalKinetixColors.current
    val style = if (monospace) studioTimecodeStyle(colors.inkSecondary) else MaterialTheme.typography.bodySmall
    Text(
        text = "$label: $value",
        color = colors.inkSecondary,
        style = style,
        softWrap = true,
        maxLines = Int.MAX_VALUE,
        modifier = Modifier.fillMaxWidth().testTag(tag),
    )
}

@Composable
private fun Banner(
    message: String,
    isError: Boolean,
    onDismissError: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    val shape = RoundedCornerShape(StudioShapeTokens.radiusMd)
    val containerColor = if (isError) colors.semanticDanger.copy(alpha = 0.14f) else colors.surfaceControl
    val borderModifier =
        if (isError) {
            Modifier
        } else {
            Modifier.border(1.dp, colors.inkMuted.copy(alpha = 0.75f), shape)
        }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(if (isError) "ai_models_error_banner" else "ai_models_status_banner")
                .clip(shape)
                .background(containerColor, shape)
                .then(borderModifier)
                .semantics { liveRegion = if (isError) LiveRegionMode.Assertive else LiveRegionMode.Polite }
                .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (isError) StudioIcons.Warning else StudioIcons.Info,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = if (isError) colors.semanticDanger else colors.semanticSuccess,
        )
        Text(
            text = message,
            color = if (isError) colors.semanticDanger else colors.inkPrimary,
            style = MaterialTheme.typography.bodySmall,
            softWrap = true,
            maxLines = Int.MAX_VALUE,
            modifier =
                Modifier
                    .weight(1f)
                    .testTag(if (isError) "ai_models_error_text" else "ai_models_status_text"),
        )
        if (isError) DismissErrorButton(onDismissError)
    }
}

@Composable
private fun DismissErrorButton(onDismissError: () -> Unit) {
    val colors = LocalKinetixColors.current
    val touchTarget = studioTouchTarget(compactDp = 32.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    Box(
        modifier =
            Modifier
                .testTag("ai_models_dismiss_error_button")
                .studioSurfaceClickable(
                    shape = RoundedCornerShape(StudioShapeTokens.radiusMd),
                    minTouchW = touchTarget,
                    minTouchH = touchTarget,
                    role = Role.Button,
                    interactionSource = interactionSource,
                    borderWidth = if (isFocused) 1.5.dp else 0.dp,
                    borderColor = if (isFocused) colors.accentPrimary else Color.Transparent,
                    onClick = onDismissError,
                ).semantics { contentDescription = "Dismiss error" },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = StudioIcons.Close,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = colors.semanticDanger,
        )
    }
}

@Composable
private fun Actions(
    state: OfflineAiModelsUiState,
    stackActions: Boolean,
    onLoadLocalPack: (AiModelKind) -> Unit,
    onRequestRemove: (AiModelKind) -> Unit,
    onConfirmRemove: () -> Unit,
    onCancelRemove: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    val removeEnabled = state.selectedRow.status == ModelPackStatus.INSTALLED && !state.isBusy
    ActionPair(
        stackActions = stackActions,
        first = { slot ->
            ActionButton(
                label = "Load Local Pack",
                tag = "ai_models_load_button",
                onClick = { onLoadLocalPack(state.selectedKind) },
                modifier = slot,
                enabled = !state.isBusy,
                containerColor = if (state.isBusy) colors.surfaceControl else colors.accentPrimary,
                contentColor = if (state.isBusy) colors.inkMuted else colors.onAccent,
                stackActions = stackActions,
            )
        },
        second = { slot ->
            ActionButton(
                label = "Remove Pack",
                tag = "ai_models_remove_button",
                onClick = { onRequestRemove(state.selectedKind) },
                modifier = slot,
                enabled = removeEnabled,
                containerColor = colors.surfaceControl,
                contentColor = if (removeEnabled) colors.inkPrimary else colors.inkMuted,
                borderColor = if (removeEnabled) colors.inkMuted.copy(alpha = 0.75f) else Color.Transparent,
                stackActions = stackActions,
            )
        },
    )
    if (state.pendingRemoveKind != null) {
        Text(
            text = "Confirm pack removal?",
            color = colors.inkPrimary,
            style = MaterialTheme.typography.bodySmall,
            softWrap = true,
            maxLines = Int.MAX_VALUE,
            modifier =
                Modifier
                    .testTag("ai_models_confirm_prompt")
                    .semantics { liveRegion = LiveRegionMode.Polite },
        )
        ActionPair(
            stackActions = stackActions,
            first = { slot ->
                ActionButton(
                    label = "Confirm Remove",
                    tag = "ai_models_confirm_remove_button",
                    onClick = onConfirmRemove,
                    modifier = slot,
                    containerColor = colors.semanticDanger,
                    contentColor = colors.onAccent,
                    stackActions = stackActions,
                )
            },
            second = { slot ->
                ActionButton(
                    label = "Cancel",
                    tag = "ai_models_cancel_remove_button",
                    onClick = onCancelRemove,
                    modifier = slot,
                    containerColor = colors.surfaceControl,
                    contentColor = colors.inkPrimary,
                    borderColor = colors.inkMuted.copy(alpha = 0.75f),
                    stackActions = stackActions,
                )
            },
        )
    }
}

@Composable
private fun ActionPair(
    stackActions: Boolean,
    first: @Composable (Modifier) -> Unit,
    second: @Composable (Modifier) -> Unit,
) {
    if (stackActions) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            first(Modifier.fillMaxWidth())
            second(Modifier.fillMaxWidth())
        }
    } else {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            first(Modifier.weight(1f))
            second(Modifier.weight(1f))
        }
    }
}

@Composable
private fun ActionButton(
    label: String,
    tag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color,
    contentColor: Color,
    stackActions: Boolean,
    borderColor: Color = Color.Transparent,
) {
    val colors = LocalKinetixColors.current
    val touchTarget = studioTouchTarget(compactDp = 32.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val borderWidth =
        when {
            isFocused -> 1.5.dp
            borderColor != Color.Transparent -> 1.dp
            else -> 0.dp
        }
    Box(
        modifier =
            modifier
                .testTag(tag)
                .focusable()
                .studioSurfaceClickable(
                    shape = RoundedCornerShape(StudioShapeTokens.radiusMd),
                    containerColor = containerColor,
                    borderWidth = borderWidth,
                    borderColor = if (isFocused) colors.accentPrimary else borderColor,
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
        Text(
            text = label,
            color = contentColor,
            style = MaterialTheme.typography.labelLarge,
            softWrap = true,
            maxLines = if (stackActions) Int.MAX_VALUE else 1,
        )
    }
}
