package com.kinetix3d.ui.sync

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioCard
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioSurfaceClickable
import com.kinetix3d.ui.theme.studioTimecodeStyle
import com.kinetix3d.ui.theme.studioTouchTarget

private enum class SyncTone {
    PRIMARY,
    SECONDARY,
    DANGER,
    WARN,
}

@Composable
fun LanSyncAndDeltaPanel(
    state: LanSyncUiState,
    onPairingCodeChange: (String) -> Unit,
    onSelectPeer: (String) -> Unit,
    onStartPairing: () -> Unit,
    onSendDelta: () -> Unit,
    onGenerateDelta: () -> Unit,
    onDisconnectPeer: () -> Unit,
    onResetPairing: () -> Unit,
    enableScroll: Boolean = true,
    applyImePadding: Boolean = true,
    reserveBottomNavInset: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .then(if (applyImePadding) Modifier.imePadding() else Modifier)
                .then(if (reserveBottomNavInset) Modifier.navigationBarsPadding() else Modifier),
        contentAlignment = Alignment.TopCenter,
    ) {
        StudioCard(
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth().testTag("lan_sync_panel"),
            containerColor = LocalKinetixColors.current.surfaceElevated,
            contentPadding = PaddingValues(12.dp),
        ) {
            BoxWithConstraints {
                val fontScale = LocalDensity.current.fontScale
                val stackActions =
                    maxWidth <= 320.dp ||
                        (maxWidth <= 380.dp && fontScale >= 1.15f) ||
                        (maxWidth <= 560.dp && fontScale >= 1.5f)
                Column(
                    modifier = if (enableScroll) Modifier.verticalScroll(rememberScrollState()) else Modifier,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SyncBody(state, stackActions, onPairingCodeChange, onSelectPeer, onStartPairing)
                    SyncBanners(state.phase, state.statusMessage, state.errorMessage)
                    SyncActions(state, stackActions, onSendDelta, onGenerateDelta, onDisconnectPeer, onResetPairing)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SyncBody(
    state: LanSyncUiState,
    stackActions: Boolean,
    onPairingCodeChange: (String) -> Unit,
    onSelectPeer: (String) -> Unit,
    onStartPairing: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    val ink = colors.inkSecondary
    val body = MaterialTheme.typography.bodySmall
    val pill = RoundedCornerShape(StudioShapeTokens.radiusPill)
    val rowShape = RoundedCornerShape(StudioShapeTokens.radiusMd)
    val hairline = colors.inkMuted.copy(alpha = 0.75f)
    val mono = studioTimecodeStyle(colors.inkSecondary)
    val canStartPairing =
        state.pairingCode.length == 6 &&
            state.activePeer != null &&
            state.phase != LanSyncUiPhase.TRANSFERRING
    val phaseContainer =
        when (state.phase) {
            LanSyncUiPhase.IDLE -> colors.surfaceControl
            LanSyncUiPhase.PAIRING, LanSyncUiPhase.OFFER_PENDING -> colors.semanticWarn
            LanSyncUiPhase.TRANSFERRING -> colors.accentPrimary
            LanSyncUiPhase.COMPLETED -> colors.semanticSuccess
            LanSyncUiPhase.ERROR -> colors.semanticDanger
        }
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(StudioIcons.Loop, null, Modifier.size(16.dp), tint = colors.accentPrimary)
        Text("LAN Sync & Delta", color = colors.inkPrimary, style = MaterialTheme.typography.titleMedium)
        Surface(color = phaseContainer, shape = pill) {
            Text(
                state.phase.label,
                color = if (state.phase == LanSyncUiPhase.IDLE) colors.inkSecondary else colors.onAccent,
                style = MaterialTheme.typography.labelMedium,
                modifier =
                    Modifier
                        .testTag("lan_sync_phase_badge")
                        .padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
    }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("lan_sync_transport_note")
                .background(colors.surfaceControl, rowShape)
                .border(1.dp, hairline, rowShape)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(StudioIcons.Info, null, Modifier.size(14.dp), tint = colors.inkSecondary)
        Text(state.manifestPermissionNote, color = colors.inkSecondary, style = body)
    }
    state.deltaSummary?.let { summary ->
        val savedPercent = deltaReductionPercent(summary.fullProjectBytes, summary.deltaWireBytes)
        val deltaSize = formatByteSize(summary.deltaWireBytes)
        val fullSize = formatByteSize(summary.fullProjectBytes)
        val savingsColor = if (savedPercent > 0) colors.semanticSuccess else colors.inkSecondary
        val entityText = if (summary.isNoOp) "No changes" else "${summary.changedEntityCount} entities changed"
        Surface(
            color = colors.surfaceElevated,
            shape = rowShape,
            border = BorderStroke(1.dp, hairline),
            modifier = Modifier.fillMaxWidth().testTag("lan_sync_delta_summary"),
        ) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(formatShortHash(summary.baseHashHex), color = colors.inkSecondary, style = mono)
                    Text("→", style = mono)
                    Text(formatShortHash(summary.targetHashHex), color = colors.inkSecondary, style = mono)
                }
                Text("$deltaSize vs $fullSize full", color = colors.inkSecondary, style = body)
                Text("Saved $savedPercent%", color = savingsColor, style = body)
                Text(entityText, color = colors.inkPrimary, style = body)
            }
        }
    }
    FlowRow(
        Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        state.peers.forEach { peer ->
            val selected = peer.peerId == state.activePeerId
            val touchTarget = studioTouchTarget(compactDp = 32.dp)
            Box(
                modifier =
                    Modifier
                        .defaultMinSize(minWidth = touchTarget, minHeight = touchTarget)
                        .clip(pill)
                        .background(if (selected) colors.accentSoft else colors.surfaceControl, pill)
                        .border(1.dp, if (selected) colors.accentPrimary else hairline, pill)
                        .testTag("lan_sync_peer_${peer.peerId}")
                        .selectable(selected = selected, role = Role.RadioButton) { onSelectPeer(peer.peerId) }
                        .semantics {
                            val pairing = if (peer.paired) "Paired" else "Unpaired"
                            val selection = if (selected) "Selected" else "Not selected"
                            stateDescription = "$selection, $pairing"
                        }.padding(horizontal = 10.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(peer.displayName, color = if (selected) colors.inkPrimary else colors.inkSecondary, style = body)
            }
        }
    }
    Text("6-digit pairing code", color = ink, modifier = Modifier.semantics { hideFromAccessibility() })
    ActionPair(
        stackActions = stackActions,
        first = { slot ->
            PairingCodeField(state.pairingCode, canStartPairing, onPairingCodeChange, onStartPairing, slot)
        },
        second = { slot ->
            SyncActionButton("Pair", "lan_sync_pair_button", onStartPairing, slot, canStartPairing, SyncTone.PRIMARY)
        },
    )
    if (state.phase == LanSyncUiPhase.TRANSFERRING || state.totalChunks > 0) {
        LinearProgressIndicator(
            progress = { state.transferFraction },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("lan_sync_progress_bar")
                    .semantics {
                        progressBarRangeInfo = ProgressBarRangeInfo(state.transferFraction, 0f..1f)
                    },
        )
        Text("${state.chunksCompleted} / ${state.totalChunks} chunks", color = colors.inkSecondary, style = mono)
    }
}

@Composable
private fun PairingCodeField(
    pairingCode: String,
    canStartPairing: Boolean,
    onPairingCodeChange: (String) -> Unit,
    onStartPairing: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val submit = {
        if (canStartPairing) {
            focusManager.clearFocus()
            keyboardController?.hide()
            onStartPairing()
        }
    }
    Column(modifier = modifier) {
        OutlinedTextField(
            value = pairingCode,
            onValueChange = { onPairingCodeChange(sanitizePairingCodeInput(it)) },
            singleLine = true,
            textStyle = studioTimecodeStyle(colors.inkPrimary),
            placeholder = { Text("000000", color = colors.inkMuted) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("lan_sync_pairing_code_input")
                    .semantics { contentDescription = "6-digit pairing code" },
            colors =
                OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.inkPrimary,
                    unfocusedTextColor = colors.inkPrimary,
                    unfocusedBorderColor = colors.inkMuted.copy(alpha = 0.75f),
                    focusedBorderColor = colors.accentPrimary,
                    cursorColor = colors.accentPrimary,
                    unfocusedContainerColor = colors.surfaceControl,
                    focusedContainerColor = colors.surfaceControl,
                ),
        )
        if (!canStartPairing && pairingCode.isNotEmpty()) {
            Text("Select a peer and enter 6 digits", color = colors.inkMuted)
        }
    }
}

@Composable
private fun SyncBanners(
    phase: LanSyncUiPhase,
    statusMessage: String?,
    errorMessage: String?,
) {
    if (errorMessage == null && statusMessage == null) return
    val colors = LocalKinetixColors.current
    val shape = RoundedCornerShape(StudioShapeTokens.radiusMd)
    val hairline = colors.inkMuted.copy(alpha = 0.75f)
    val isError = errorMessage != null
    val completed = phase == LanSyncUiPhase.COMPLETED
    Surface(
        color =
            when {
                isError -> colors.semanticDanger.copy(alpha = 0.14f)
                completed -> colors.semanticSuccess.copy(alpha = 0.14f)
                else -> colors.surfaceControl
            },
        shape = shape,
        border = if (completed || isError) null else BorderStroke(1.dp, hairline),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(if (isError) "lan_sync_error_banner" else "lan_sync_status_banner")
                .semantics {
                    liveRegion = if (isError) LiveRegionMode.Assertive else LiveRegionMode.Polite
                },
    ) {
        Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (isError) {
                Icon(StudioIcons.Warning, null, Modifier.size(14.dp), tint = colors.semanticDanger)
            }
            Text(
                errorMessage ?: statusMessage ?: "",
                color = if (isError) colors.semanticDanger else colors.inkPrimary,
                modifier = if (isError) Modifier.testTag("lan_sync_error_text") else Modifier,
            )
        }
    }
}

@Composable
private fun SyncActions(
    state: LanSyncUiState,
    stackActions: Boolean,
    onSendDelta: () -> Unit,
    onGenerateDelta: () -> Unit,
    onDisconnectPeer: () -> Unit,
    onResetPairing: () -> Unit,
) {
    var armed by remember { mutableStateOf("") }
    LaunchedEffect(state.activePeerId, state.activePeer != null, state.phase) { armed = "" }
    val disarm = { armed = "" }
    val armDisconnect = { armed = "disconnect" }
    val canSend = state.canSendDelta
    ActionPair(
        stackActions = stackActions,
        first = { slot ->
            SyncActionButton("Diff Delta", "lan_sync_generate_delta_button", onGenerateDelta, slot)
        },
        second = { slot ->
            SyncActionButton("Send Delta", "lan_sync_send_delta_button", onSendDelta, slot, canSend, SyncTone.PRIMARY)
        },
    )
    ActionPair(
        stackActions = stackActions,
        first = { slot ->
            SyncActionButton("Disconnect", "lan_sync_disconnect_button", armDisconnect, slot, state.activePeer != null)
        },
        second = { slot ->
            SyncActionButton("Reset Pairing", "lan_sync_reset_pairing_button", { armed = "reset" }, slot)
        },
    )
    if (armed.isNotEmpty()) {
        val disconnect = armed == "disconnect"
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .semantics {
                        liveRegion = LiveRegionMode.Polite
                        contentDescription = if (disconnect) "Confirm disconnect?" else "Confirm pairing reset?"
                    },
        ) {
            ActionPair(
                stackActions = stackActions,
                first = { slot ->
                    SyncActionButton(
                        if (disconnect) "Confirm Disconnect" else "Confirm Reset",
                        if (disconnect) "lan_sync_disconnect_confirm_button" else "lan_sync_reset_confirm_button",
                        {
                            armed = ""
                            if (disconnect) onDisconnectPeer() else onResetPairing()
                        },
                        slot,
                        tone = if (disconnect) SyncTone.DANGER else SyncTone.WARN,
                    )
                },
                second = { slot ->
                    SyncActionButton(
                        "Cancel",
                        if (disconnect) "lan_sync_disconnect_cancel_button" else "lan_sync_reset_cancel_button",
                        disarm,
                        slot,
                    )
                },
            )
        }
    }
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
private fun SyncActionButton(
    label: String,
    tag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tone: SyncTone = SyncTone.SECONDARY,
) {
    val colors = LocalKinetixColors.current
    val touchTarget = studioTouchTarget(compactDp = 32.dp)
    val shape = RoundedCornerShape(StudioShapeTokens.radiusMd)
    val (container, content) =
        when {
            !enabled -> colors.surfaceControl to colors.inkMuted
            tone == SyncTone.PRIMARY -> colors.accentPrimary to colors.onAccent
            tone == SyncTone.DANGER -> colors.semanticDanger to colors.onAccent
            tone == SyncTone.WARN -> colors.semanticWarn to colors.onAccent
            else -> colors.surfaceControl to colors.inkPrimary
        }
    Box(
        modifier =
            modifier
                .testTag(tag)
                .studioSurfaceClickable(
                    shape = shape,
                    containerColor = container,
                    borderWidth = if (enabled && tone == SyncTone.SECONDARY) 1.dp else 0.dp,
                    borderColor = colors.inkMuted.copy(alpha = 0.75f),
                    minTouchW = touchTarget,
                    minTouchH = touchTarget,
                    enabled = enabled,
                    role = Role.Button,
                    innerH = 10.dp,
                    innerV = 4.dp,
                    onClick = onClick,
                ),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = content, style = MaterialTheme.typography.labelLarge, maxLines = 2)
    }
}
