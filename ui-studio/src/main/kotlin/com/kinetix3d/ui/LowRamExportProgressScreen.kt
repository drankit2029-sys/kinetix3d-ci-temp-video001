/*
 * Kinetix3D Studio — :ui-studio
 * Minimal Low-RAM export progress overlay.
 *
 * Deliberately animation-free: a deterministic progress bar, tabular ETA and
 * frame counter, and a >= 48.dp Cancel target. exportStateFlow is collected
 * only inside the small readout / cancel leaves.
 */

package com.kinetix3d.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.media.ThermalThrottlePolicy
import com.kinetix3d.platform.api.ThermalStatus
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioSurfaceClickable
import com.kinetix3d.ui.theme.studioTimecodeStyle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.roundToInt

/** Minimum Cancel touch target on the Low-RAM progress screen. */
val LOW_RAM_CANCEL_MIN_TARGET = 48.dp

/**
 * Full-screen progress overlay for constrained devices.
 *
 * @param exportStateFlow export state; collected in leaf composables only
 * @param onCancel cancel the running export
 * @param title headline label
 * @param projectLabel optional project/file subtitle
 * @param thermalStatusFlow live thermal status (null = no platform monitor)
 * @param thermalOverrideForDebug debug-only thermal level name override
 */
@Composable
fun LowRamExportProgressScreen(
    exportStateFlow: StateFlow<ExportState>,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = "Exporting",
    projectLabel: String? = null,
    onDone: () -> Unit = {},
    onOpen: (String) -> Unit = {},
    onShare: (String) -> Unit = {},
    onRetry: () -> Unit = {},
    thermalStatusFlow: StateFlow<ThermalStatus>? = null,
    thermalOverrideForDebug: String? = null,
) {
    val colors = LocalKinetixColors.current
    val heightDp = LocalConfiguration.current.screenHeightDp
    val outerPadding = if (heightDp < 480) 12.dp else 24.dp
    val cardPadding = if (heightDp < 480) 14.dp else 20.dp
    val cardSpacing = if (heightDp < 480) 10.dp else 14.dp
    var showCancelConfirm by rememberSaveable { mutableStateOf(false) }
    // The screen root observes only a distinct boolean, so it never recomposes on progress ticks;
    // the leaf composables below keep collecting the full exportStateFlow.
    // The initial value is read inside remember (outside composition scope) so lint's
    // StateFlowValueCalledInComposition check stays clean; the mapped StateFlow emits immediately.
    val initialRunning = remember(exportStateFlow) { exportStateFlow.value is ExportState.Running }
    val isRunning by remember(exportStateFlow) {
        exportStateFlow.map { it is ExportState.Running }.distinctUntilChanged()
    }.collectAsState(initial = initialRunning)
    LaunchedEffect(isRunning) {
        if (!isRunning) showCancelConfirm = false
    }
    LowRamExportBackGuard(
        exportStateFlow = exportStateFlow,
        onRequestCancelConfirm = { showCancelConfirm = true },
    )
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(colors.canvas)
                .testTag("low_ram_export_root")
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(outerPadding),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier =
                Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .background(colors.surfaceChrome, RoundedCornerShape(StudioShapeTokens.radiusMd))
                    .testTag("low_ram_export_card")
                    .padding(cardPadding)
                    .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(cardSpacing),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = title,
                color = colors.inkPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (projectLabel != null) {
                Text(
                    text = projectLabel,
                    color = colors.inkSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (showCancelConfirm && isRunning) {
                LowRamCancelConfirmBanner(
                    onKeepExporting = { showCancelConfirm = false },
                    onConfirmCancel = {
                        showCancelConfirm = false
                        onCancel()
                    },
                )
            }
            LowRamProgressReadout(
                exportStateFlow = exportStateFlow,
                thermalStatusFlow = thermalStatusFlow,
                thermalOverrideForDebug = thermalOverrideForDebug,
            )
            CancelExportButton(exportStateFlow = exportStateFlow, onCancel = onCancel)
            LowRamCompletionLeaf(
                exportStateFlow = exportStateFlow,
                onOpen = onOpen,
                onShare = onShare,
                onRetry = onRetry,
                onDone = onDone,
            )
        }
    }
}

/**
 * Dedicated leaf: only this node observes [exportStateFlow] for hardware back, so the
 * screen root never recomposes on progress ticks. While an export runs, back opens an
 * inline cancel confirmation instead of aborting the encode.
 */
@Composable
private fun LowRamExportBackGuard(
    exportStateFlow: StateFlow<ExportState>,
    onRequestCancelConfirm: () -> Unit,
) {
    val exportState by exportStateFlow.collectAsState()
    BackHandler(enabled = exportState is ExportState.Running) {
        onRequestCancelConfirm()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LowRamCancelConfirmBanner(
    onKeepExporting: () -> Unit,
    onConfirmCancel: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(colors.semanticWarn.copy(alpha = 0.14f))
                .border(1.dp, colors.semanticWarn, RoundedCornerShape(10.dp))
                .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "Cancel this export?",
            color = colors.inkPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            LowRamActionButton("Keep exporting", Modifier.widthIn(min = 88.dp)) { onKeepExporting() }
            LowRamActionButton("Cancel export", Modifier.widthIn(min = 88.dp), accent = true) { onConfirmCancel() }
        }
    }
}

/** Persistent completion card: Success (Open/Share/Done) or Failure (Retry/Done). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LowRamCompletionLeaf(
    exportStateFlow: StateFlow<ExportState>,
    onOpen: (String) -> Unit,
    onShare: (String) -> Unit,
    onRetry: () -> Unit,
    onDone: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    val state by exportStateFlow.collectAsState()
    when (val current = state) {
        is ExportState.Success -> {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Export complete",
                    color = colors.inkPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    LowRamActionButton("Open", Modifier.widthIn(min = 88.dp)) { onOpen(current.uri) }
                    LowRamActionButton("Share", Modifier.widthIn(min = 88.dp)) { onShare(current.uri) }
                    LowRamActionButton("Done", Modifier.widthIn(min = 88.dp), accent = true) { onDone() }
                }
            }
        }

        is ExportState.Failure -> {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = current.message,
                    color = colors.semanticDanger,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    LowRamActionButton("Retry", Modifier.widthIn(min = 88.dp), accent = true) { onRetry() }
                    LowRamActionButton("Done", Modifier.widthIn(min = 88.dp)) { onDone() }
                }
            }
        }

        else -> {
            Unit
        }
    }
}

@Composable
private fun LowRamActionButton(
    label: String,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    Box(
        modifier =
            modifier
                .defaultMinSize(minWidth = LOW_RAM_CANCEL_MIN_TARGET, minHeight = LOW_RAM_CANCEL_MIN_TARGET)
                .studioSurfaceClickable(
                    shape = RoundedCornerShape(10.dp),
                    containerColor = if (accent) colors.accentPrimary else colors.surfaceControl,
                    borderWidth = 0.dp,
                    borderColor = Color.Transparent,
                    role = Role.Button,
                    onClick = onClick,
                ).padding(horizontal = 8.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (accent) colors.onAccent else colors.inkPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            softWrap = true,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun LowRamProgressReadout(
    exportStateFlow: StateFlow<ExportState>,
    thermalStatusFlow: StateFlow<ThermalStatus>?,
    thermalOverrideForDebug: String?,
) {
    val colors = LocalKinetixColors.current
    val state by exportStateFlow.collectAsState()
    // Reactively collect thermal status in this leaf only (NONE when no monitor is wired).
    val thermalFlow = thermalStatusFlow ?: remember { MutableStateFlow(ThermalStatus.NONE) }
    val thermalStatus by thermalFlow.collectAsState()
    val thermalLevel =
        ThermalThrottlePolicy.fromStatusName(thermalOverrideForDebug ?: thermalStatus.name)
    val isThermalPaused = ThermalThrottlePolicy.profileFor(thermalLevel).shouldPauseExport
    val running = state as? ExportState.Running
    val progress =
        when {
            running != null -> if (running.progress.isFinite()) running.progress.coerceIn(0f, 1f) else 0f
            state is ExportState.Success -> 1f
            else -> 0f
        }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = "ETA", color = colors.inkSecondary, fontSize = 10.sp)
            Text(
                text = formatEta(running?.etaSeconds),
                style = studioTimecodeStyle(),
                color = colors.inkPrimary,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = "FRAMES", color = colors.inkSecondary, fontSize = 10.sp)
            Text(
                text = "${running?.completedFrames ?: 0} / ${running?.totalFrames ?: 0}",
                style = studioTimecodeStyle(),
                color = colors.inkPrimary,
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(6.dp)
                .semantics {
                    contentDescription = "Export progress"
                    progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f)
                }.background(colors.dividerHairline, RoundedCornerShape(StudioShapeTokens.radiusSm)),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(progress)
                    .height(6.dp)
                    .background(colors.accentPrimary, RoundedCornerShape(StudioShapeTokens.radiusSm)),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = statusLabel(state, isThermalPaused),
                color = if (state is ExportState.Failure) colors.semanticDanger else colors.inkSecondary,
                fontSize = 11.sp,
                modifier =
                    Modifier
                        .weight(1f, fill = false)
                        .padding(end = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (running != null) {
                Text(
                    text = "${(progress * 100f).roundToInt()}%",
                    style = studioTimecodeStyle(),
                    color = colors.accentPrimary,
                )
            }
        }
    }
}

private fun statusLabel(
    state: ExportState,
    isThermalPaused: Boolean = false,
): String =
    when (state) {
        ExportState.Idle -> {
            "Waiting for export…"
        }

        is ExportState.Running -> {
            when {
                isThermalPaused -> "Paused to cool down — resuming automatically"
                state.thermalWarning -> "Thermal throttling · export continues"
                else -> "Encoding frames…"
            }
        }

        is ExportState.Success -> {
            "Export complete · ${state.frames} frames"
        }

        is ExportState.Failure -> {
            state.message
        }

        ExportState.Cancelled -> {
            "Export cancelled"
        }
    }

@Composable
private fun CancelExportButton(
    exportStateFlow: StateFlow<ExportState>,
    onCancel: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    val state by exportStateFlow.collectAsState()
    val enabled = state is ExportState.Running || state is ExportState.Idle
    if (!enabled) return
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = LOW_RAM_CANCEL_MIN_TARGET)
                .studioSurfaceClickable(
                    shape = RoundedCornerShape(10.dp),
                    containerColor = colors.surfaceControl,
                    borderWidth = 0.dp,
                    borderColor = Color.Transparent,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onCancel,
                ).padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "Cancel",
            color = if (enabled) colors.inkPrimary else colors.inkMuted,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
