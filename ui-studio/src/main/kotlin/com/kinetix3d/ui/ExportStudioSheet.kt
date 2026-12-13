/*
 * Kinetix3D Studio — :ui-studio
 * Obsidian export configurator sheet: format / resolution / FPS / rate-control
 * segmented bars, bitrate slider, live file-size estimate, Low-RAM safe mode,
 * thermal banner and Export / Cancel / Open / Share actions.
 *
 * exportStateFlow is collected STRICTLY at the leaf (status pill, thermal
 * banner, action row) so progress ticks never recompose the configurator root.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.media.ThermalLevel
import com.kinetix3d.media.ThermalThrottlePolicy
import com.kinetix3d.platform.api.ThermalStatus
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioBottomSheet
import com.kinetix3d.ui.theme.StudioCard
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.studioSurfaceClickable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.roundToInt

/** Assumed AAC audio bitrate for size estimates. */
const val EXPORT_AUDIO_BIT_RATE = 192_000

@Composable
fun ExportStudioSheet(
    exportStateFlow: StateFlow<ExportState>,
    onExport: (ExportRequest) -> Unit,
    onCancel: () -> Unit,
    onOpen: (String) -> Unit = {},
    onShare: (String) -> Unit = {},
    onDismiss: () -> Unit = {},
    modifier: Modifier = Modifier,
    visible: Boolean = true,
    sheetHosted: Boolean = true,
    layoutMode: StudioLayoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
    projectId: String? = null,
    sourcePath: String = "",
    effects: List<String> = emptyList(),
    durationUs: Long = 60_000_000L,
    width: Int = 1920,
    height: Int = 1080,
    fps: Double = 30.0,
    bitRate: Int = 12_000_000,
    isTier3: Boolean = false,
    inPointUs: Long = 0L,
    outPointUs: Long = 0L,
    aspectPreset: CanvasAspectPreset = CanvasAspectPreset.RATIO_16_9,
    availableBytes: Long = Long.MAX_VALUE,
    thermalStatusFlow: StateFlow<ThermalStatus>? = null,
    thermalOverrideForDebugState: State<String?>? = null,
) {
    val colors = LocalKinetixColors.current
    val touchTarget = Stage3DViewportMath.touchTarget(layoutMode, 0)
    val primaryTarget = maxOf(touchTarget, 48.dp)
    // Root collects ONLY the running flag so progress ticks never recompose it (TASK-P0D §3.5).
    val isExportRunning by
        remember(exportStateFlow) {
            exportStateFlow.map { it is ExportState.Running }.distinctUntilChanged()
        }.collectAsState(initial = false)

    var categoryIndex by remember { mutableIntStateOf(0) }
    var subFormatIndex by remember { mutableIntStateOf(0) }
    val resolutionPresets = remember(aspectPreset) { exportResolutionPresetsFor(aspectPreset) }
    var resolutionIndex by remember {
        mutableIntStateOf(
            resolutionPresets
                .indexOfFirst { it.width == width && it.height == height }
                .coerceAtLeast(1),
        )
    }
    LaunchedEffect(visible, aspectPreset, width, height) {
        if (visible) {
            val idx = resolutionPresets.indexOfFirst { it.width == width && it.height == height }
            if (idx >= 0) resolutionIndex = idx
        }
    }
    var fpsIndex by remember {
        mutableIntStateOf(ExportFpsPresets.indexOfFirst { it == fps.roundToInt() }.coerceAtLeast(1))
    }
    var rateControlIndex by remember { mutableIntStateOf(0) }
    var bitRateMbps by remember { mutableFloatStateOf((bitRate / 1_000_000f).coerceIn(2f, 60f)) }
    var lowRamMode by remember { mutableStateOf(isTier3) }
    var rangeIndex by remember { mutableIntStateOf(0) }

    val rangeValid = outPointUs > inPointUs
    val inOutEnabled = rangeIndex == 1 && rangeValid
    val format =
        when (categoryIndex) {
            0 -> {
                listOf(
                    ExportFormat.MP4_H264,
                    ExportFormat.MP4_HEVC,
                    ExportFormat.MP4_AV1,
                )[subFormatIndex.coerceIn(0, 2)]
            }

            1 -> {
                if (subFormatIndex == 0) ExportFormat.IMAGE_SEQUENCE_PNG else ExportFormat.IMAGE_SEQUENCE_WEBP
            }

            2 -> {
                ExportFormat.GIF
            }

            else -> {
                ExportFormat.WAV_STEM
            }
        }
    val webpLossless = categoryIndex == 1 && subFormatIndex == 2
    val resolution = resolutionPresets[resolutionIndex.coerceIn(0, resolutionPresets.lastIndex)]
    val selectedFps = ExportFpsPresets[fpsIndex.coerceIn(0, ExportFpsPresets.lastIndex)]
    val rateControl = RateControlMode.entries[rateControlIndex.coerceIn(0, RateControlMode.entries.lastIndex)]
    val requestedBitRate = (bitRateMbps * 1_000_000f).roundToInt()
    val ramMb = if (isTier3) 2_048 else 8_192
    val safeCap =
        recommendSafeExportCap(
            ramMb = ramMb,
            requestedWidth = resolution.width,
            requestedHeight = resolution.height,
            requestedFps = selectedFps,
            requestedBitRate = requestedBitRate,
            format = format,
        )
    val isAudio = format.isAudioOnly
    val effectiveWidth =
        if (isAudio) {
            0
        } else if (lowRamMode) {
            safeCap.maxWidth
        } else {
            resolution.width
        }
    val effectiveHeight =
        if (isAudio) {
            0
        } else if (lowRamMode) {
            safeCap.maxHeight
        } else {
            resolution.height
        }
    val effectiveFps = if (lowRamMode) safeCap.maxFps else selectedFps
    val effectiveBitRate = if (lowRamMode) safeCap.maxBitRate else requestedBitRate
    val exportDurationUs = if (inOutEnabled) (outPointUs - inPointUs) else durationUs
    val exportStartUs = if (inOutEnabled) inPointUs else 0L
    val estimateBytes =
        estimateFileSizeBytes(
            durationUs = exportDurationUs,
            videoBitRate = effectiveBitRate,
            audioBitRate = if (isAudio) WAV_48K_STEREO_16BIT_RATE.toInt() else EXPORT_AUDIO_BIT_RATE,
            format = format,
            width = effectiveWidth,
            height = effectiveHeight,
            fps = effectiveFps.toDouble(),
        )
    val spaceOk = availableBytes == Long.MAX_VALUE || hasEnoughExportSpace(availableBytes, estimateBytes)
    val request =
        ExportRequest(
            sourcePath = sourcePath,
            startUs = exportStartUs,
            durationUs = exportDurationUs,
            width = effectiveWidth,
            height = effectiveHeight,
            fps = effectiveFps.toDouble(),
            effects = effects,
            bitRate = effectiveBitRate,
            format = format,
            rateControl = rateControl,
            includeAudio = format.supportsAudio,
            lowRamMode = lowRamMode,
            projectId = projectId,
            inOutRangeEnabled = inOutEnabled,
            webpLossless = webpLossless,
        )
    val tier3Risk =
        !lowRamMode && isTier3 && (resolution.width > TIER3_MAX_WIDTH || selectedFps > TIER3_MAX_FPS)

    val content: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThermalWarningBanner(
                exportStateFlow = exportStateFlow,
                thermalStatusFlow = thermalStatusFlow,
                thermalOverrideForDebugState = thermalOverrideForDebugState,
            )
            StudioCard {
                SectionHeader("FORMAT")
                ObsidianSegmentedBar(
                    items = listOf("Video", "Sequence", "GIF", "Audio"),
                    selectedIndex = categoryIndex,
                    onSelect = {
                        categoryIndex = it
                        subFormatIndex = 0
                    },
                    modifier = Modifier.fillMaxWidth(),
                    minTouchTarget = touchTarget,
                )
                when (categoryIndex) {
                    0 -> {
                        ObsidianSegmentedBar(
                            items = listOf("H.264", "H.265", "AV1"),
                            selectedIndex = subFormatIndex,
                            onSelect = { subFormatIndex = it },
                            modifier = Modifier.fillMaxWidth(),
                            minTouchTarget = touchTarget,
                        )
                    }

                    1 -> {
                        ObsidianSegmentedBar(
                            items = listOf("PNG ZIP", "WebP Lossy", "WebP Lossless"),
                            selectedIndex = subFormatIndex,
                            onSelect = { subFormatIndex = it },
                            modifier = Modifier.fillMaxWidth(),
                            minTouchTarget = touchTarget,
                        )
                    }

                    2 -> {
                        ObsidianPillBadge(text = "GIF89A", statusColor = colors.accentPrimary)
                    }

                    else -> {
                        ObsidianPillBadge(text = "WAV 48 KHZ", statusColor = colors.accentPrimary)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ObsidianPillBadge(text = format.defaultLabel(), statusColor = colors.accentPrimary)
                    ObsidianPillBadge(text = "RATE ${rateControl.name}", statusColor = colors.inkMuted)
                    if (!isAudio) {
                        ObsidianPillBadge(
                            text = "${resolution.width}×${resolution.height}",
                            statusColor = colors.inkMuted,
                        )
                    }
                }
            }

            StudioCard {
                SectionHeader("RANGE")
                ObsidianSegmentedBar(
                    items = listOf("Full Timeline", "In–Out Range"),
                    selectedIndex = if (inOutEnabled) 1 else 0,
                    onSelect = { idx ->
                        // Guarded: range stays Full Timeline when markers are unset/invalid.
                        rangeIndex = if (idx == 1 && rangeValid) 1 else 0
                    },
                    modifier = Modifier.fillMaxWidth(),
                    minTouchTarget = touchTarget,
                )
                if (!rangeValid) {
                    Text(
                        text = "Set In/Out markers on timeline to enable range export",
                        color = colors.inkSecondary,
                        fontSize = 10.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (!isAudio) {
                StudioCard {
                    SectionHeader("RESOLUTION · FRAME RATE")
                    ObsidianSegmentedBar(
                        items = resolutionPresets.map { it.label },
                        selectedIndex = resolutionIndex,
                        onSelect = { resolutionIndex = it },
                        modifier = Modifier.fillMaxWidth(),
                        minTouchTarget = touchTarget,
                        equalWeight = true,
                    )
                    ObsidianSegmentedBar(
                        items = ExportFpsPresets.map { "$it fps" },
                        selectedIndex = fpsIndex,
                        onSelect = { fpsIndex = it },
                        modifier = Modifier.fillMaxWidth(),
                        minTouchTarget = touchTarget,
                    )
                    if (format.isVideoFormat) {
                        ObsidianSegmentedBar(
                            items = RateControlMode.entries.map { it.name },
                            selectedIndex = rateControlIndex,
                            onSelect = { rateControlIndex = it },
                            modifier = Modifier.fillMaxWidth(),
                            minTouchTarget = touchTarget,
                        )
                    }
                }
            }

            if (!isAudio && format.isVideoFormat) {
                StudioCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SectionHeader("BITRATE")
                        Spacer(Modifier.weight(1f))
                        ObsidianPillBadge(text = "${bitRateMbps.roundToInt()} Mbps")
                    }
                    ObsidianValueSlider(
                        value = bitRateMbps,
                        valueRange = 2f..60f,
                        onValueChange = { bitRateMbps = it },
                        minTouchTarget = touchTarget,
                    )
                }
            } else if (isAudio) {
                StudioCard {
                    SectionHeader("AUDIO")
                    ObsidianPillBadge(text = "WAV 48 KHZ STEREO", statusColor = colors.accentPrimary)
                }
            }

            if (!isAudio) {
                StudioCard {
                    ObsidianToggleRow(
                        label = "Low-RAM safe mode",
                        checked = lowRamMode,
                        onCheckedChange = { lowRamMode = it },
                        supporting =
                            if (lowRamMode) {
                                "Capped ${safeCap.maxWidth}×${safeCap.maxHeight} · ${safeCap.maxFps} fps"
                            } else {
                                "Full selected quality"
                            },
                        minTouchTarget = touchTarget,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ObsidianPillBadge(
                            text = "EST ${formatFileSize(estimateBytes)}",
                            statusColor = colors.accentPrimary,
                        )
                        if (tier3Risk) {
                            ObsidianPillBadge(text = "TIER-3 RISK", statusColor = colors.semanticWarn)
                        }
                    }
                }
            } else {
                StudioCard {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ObsidianPillBadge(
                            text = "EST ${formatFileSize(estimateBytes)}",
                            statusColor = colors.accentPrimary,
                        )
                    }
                }
            }

            if (!spaceOk) {
                StudioCard {
                    Text(
                        text =
                            "Not enough space: need ${formatFileSize(
                                estimateBytes,
                            )} · free ${formatFileSize(availableBytes)}",
                        color = colors.semanticDanger,
                        fontSize = 11.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    )
                }
            }

            StudioCard {
                ExportStatusLeaf(exportStateFlow = exportStateFlow)
            }

            ExportCompletionCardLeaf(
                exportStateFlow = exportStateFlow,
                request = request,
                formatLabel = "${exportFormatLabel(format)} $effectiveWidth×$effectiveHeight",
                onRetry = { onExport(request) },
                onOpen = onOpen,
                onShare = onShare,
                onDone = onDismiss,
                minTouchTarget = primaryTarget,
            )
        }
    }

    val sheetContent: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 560.dp)
                        .verticalScroll(rememberScrollState()),
            ) {
                content()
            }
            // Sticky bottom action bar: always visible at 320x568 / landscape.
            ExportActionRow(
                exportStateFlow = exportStateFlow,
                request = request,
                onExport = onExport,
                onCancel = onCancel,
                onOpen = onOpen,
                onShare = onShare,
                onDismiss = onDismiss,
                enabled = spaceOk,
                minTouchTarget = primaryTarget,
            )
        }
    }

    if (sheetHosted) {
        StudioBottomSheet(
            show = visible,
            onDismiss = { if (!isExportRunning) onDismiss() },
            title = "Export Studio",
            sheetGesturesEnabled = !isExportRunning,
            shouldDismissOnBackPress = !isExportRunning,
        ) {
            Box(modifier = modifier) { sheetContent() }
        }
    } else {
        if (!visible) return
        Column(
            modifier =
                modifier
                    .fillMaxWidth()
                    .background(colors.surfaceChrome)
                    .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Export Studio", color = colors.inkPrimary, fontWeight = FontWeight.SemiBold)
            sheetContent()
            Spacer(Modifier.height(8.dp))
        }
    }
}

private fun ExportFormat.defaultLabel(): String =
    when (this) {
        ExportFormat.IMAGE_SEQUENCE_PNG, ExportFormat.IMAGE_SEQUENCE_WEBP -> "SEQUENCE"
        ExportFormat.WAV_STEM -> "AUDIO STEM"
        else -> "VIDEO"
    }

@Composable
private fun SectionHeader(text: String) {
    val colors = LocalKinetixColors.current
    Text(
        text = text,
        color = colors.inkSecondary,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.8.sp,
    )
}

@Composable
private fun ObsidianToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    minTouchTarget: Dp = 44.dp,
) {
    val colors = LocalKinetixColors.current
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = minTouchTarget)
                .studioSurfaceClickable(
                    shape = RoundedCornerShape(8.dp),
                    role = Role.Switch,
                    onClick = { onCheckedChange(!checked) },
                ).padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, color = colors.inkPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            if (supporting != null) {
                Text(text = supporting, color = colors.inkSecondary, fontSize = 10.sp, maxLines = 1)
            }
        }
        ObsidianPillBadge(
            text = if (checked) "ON" else "OFF",
            statusColor = if (checked) colors.accentPrimary else colors.inkMuted,
        )
    }
}

@Composable
private fun ObsidianActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accent: Boolean = false,
    danger: Boolean = false,
    minTouchTarget: Dp = 44.dp,
) {
    val colors = LocalKinetixColors.current
    val background =
        when {
            !enabled -> colors.surfaceElevated
            danger -> colors.semanticDanger
            accent -> colors.accentPrimary
            else -> colors.surfaceControl
        }
    val foreground =
        when {
            !enabled -> colors.inkMuted
            danger -> colors.onAccent
            accent -> colors.onAccent
            else -> colors.inkPrimary
        }
    Box(
        modifier =
            modifier
                .defaultMinSize(minHeight = minTouchTarget)
                .studioSurfaceClickable(
                    shape = RoundedCornerShape(8.dp),
                    containerColor = background,
                    borderWidth = 1.dp,
                    borderColor =
                        when {
                            danger && enabled -> colors.semanticDanger
                            accent && enabled -> colors.accentPrimary
                            else -> colors.dividerHairline
                        },
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick,
                ).padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = foreground,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Draggable Obsidian slider. Uses one awaitEachGesture so a simple press jumps
 * to the value and a drag tracks it; every change is consumed so the parent
 * bottom sheet never steals the gesture.
 */
@Composable
private fun ObsidianValueSlider(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    minTouchTarget: Dp = 44.dp,
) {
    val colors = LocalKinetixColors.current
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    BoxWithConstraints(
        modifier =
            modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = minTouchTarget)
                .pointerInput(valueRange) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)

                        fun emit(x: Float) {
                            val widthPx = size.width.coerceAtLeast(1).toFloat()
                            val raw = valueRange.start + (x / widthPx).coerceIn(0f, 1f) * span
                            onValueChange(raw.coerceIn(valueRange.start, valueRange.endInclusive))
                        }
                        emit(down.position.x)
                        down.consume()
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull() ?: break
                            if (!change.pressed) break
                            emit(change.position.x)
                            change.consume()
                        }
                    }
                },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(4.dp)
                .background(colors.dividerHairline, RoundedCornerShape(2.dp)),
        )
        Box(
            Modifier
                .fillMaxWidth(fraction)
                .height(4.dp)
                .background(colors.accentPrimary, RoundedCornerShape(2.dp)),
        )
        Box(
            Modifier
                .offset {
                    IntOffset(
                        x = (maxWidth.toPx() * fraction - 7.dp.toPx()).roundToInt(),
                        y = 0,
                    )
                }.size(14.dp)
                .background(colors.accentPrimary, CircleShape),
        )
    }
}

@Composable
private fun ThermalWarningBanner(
    exportStateFlow: StateFlow<ExportState>,
    thermalStatusFlow: StateFlow<ThermalStatus>? = null,
    thermalOverrideForDebugState: State<String?>? = null,
) {
    val colors = LocalKinetixColors.current
    val state by exportStateFlow.collectAsState()
    val fallbackFlow = remember { MutableStateFlow(ThermalStatus.NONE) }
    val effectiveFlow = thermalStatusFlow ?: fallbackFlow
    val liveThermalStatus by effectiveFlow.collectAsState()
    val overrideLevel = thermalOverrideForDebugState?.value
    val effectiveThermalLevel =
        overrideLevel?.let { ThermalThrottlePolicy.fromStatusName(it) }
            ?: ThermalThrottlePolicy.fromStatusName(liveThermalStatus.name)
    val showBanner =
        ((state as? ExportState.Running)?.thermalWarning == true) ||
            effectiveThermalLevel.ordinal >= ThermalLevel.MODERATE.ordinal
    var dismissed by remember(effectiveThermalLevel, (state as? ExportState.Running) != null) {
        mutableStateOf(false)
    }
    if (!showBanner || dismissed) return
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(colors.semanticWarn.copy(alpha = 0.14f), RoundedCornerShape(8.dp))
                .border(1.dp, colors.semanticWarn, RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag("export_thermal_warning_banner"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = StudioIcons.Warning,
            contentDescription = null,
            tint = colors.semanticWarn,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = (state as? ExportState.Running)?.thermalNotice ?: "Device is throttling \u00b7 export may slow down",
            color = colors.inkPrimary,
            fontSize = 10.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        IconButton(
            onClick = { dismissed = true },
            modifier =
                Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics(mergeDescendants = true) { contentDescription = "Dismiss thermal warning" }
                    .testTag("export_thermal_banner_dismiss"),
        ) {
            Icon(
                imageVector = StudioIcons.Close,
                contentDescription = "Dismiss thermal warning",
                tint = colors.semanticWarn,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun ExportStatusLeaf(exportStateFlow: StateFlow<ExportState>) {
    val colors = LocalKinetixColors.current
    val state by exportStateFlow.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when (val current = state) {
            ExportState.Idle -> {
                ObsidianPillBadge(text = "READY", statusColor = colors.accentPrimary)
            }

            is ExportState.Running -> {
                val percent = (current.progress.coerceIn(0f, 1f) * 100f).roundToInt()
                val frames =
                    if (current.totalFrames > 0) {
                        "${current.completedFrames}/${current.totalFrames} frames"
                    } else {
                        "frame ${current.completedFrames}"
                    }
                ObsidianPillBadge(
                    text = "$percent% · $frames · ETA ${formatEta(current.etaSeconds)}",
                    statusColor = if (current.thermalWarning) colors.semanticWarn else colors.accentPrimary,
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(colors.dividerHairline, RoundedCornerShape(2.dp)),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(current.progress.coerceIn(0f, 1f))
                            .height(3.dp)
                            .background(colors.accentPrimary, RoundedCornerShape(2.dp)),
                    )
                }
            }

            is ExportState.Success -> {
                ObsidianPillBadge(text = "DONE · ${current.frames} frames", statusColor = colors.accentPrimary)
            }

            is ExportState.Failure -> {
                ObsidianPillBadge(
                    text = "FAILED · ${current.message.take(40)}",
                    statusColor = colors.semanticDanger,
                )
            }

            ExportState.Cancelled -> {
                ObsidianPillBadge(text = "CANCELLED", statusColor = colors.inkMuted)
            }
        }
    }
}

@Composable
private fun ExportActionRow(
    exportStateFlow: StateFlow<ExportState>,
    request: ExportRequest,
    onExport: (ExportRequest) -> Unit,
    onCancel: () -> Unit,
    onOpen: (String) -> Unit,
    onShare: (String) -> Unit,
    onDismiss: () -> Unit,
    enabled: Boolean = true,
    minTouchTarget: Dp,
) {
    val state by exportStateFlow.collectAsState()
    val running = state is ExportState.Running
    val successUri = (state as? ExportState.Success)?.uri
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ObsidianActionButton(
                label = "Start Export",
                onClick = { onExport(request) },
                modifier =
                    Modifier
                        .weight(1f)
                        .semantics { contentDescription = "Start Export" },
                enabled = !running && enabled,
                accent = true,
                minTouchTarget = minTouchTarget,
            )
            ObsidianActionButton(
                label = "Cancel",
                onClick = onCancel,
                modifier = Modifier.weight(1f),
                enabled = running,
                minTouchTarget = minTouchTarget,
            )
        }
        if (successUri != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ObsidianActionButton(
                    label = "Open",
                    onClick = { onOpen(successUri) },
                    modifier = Modifier.weight(1f),
                    minTouchTarget = minTouchTarget,
                )
                ObsidianActionButton(
                    label = "Share",
                    onClick = { onShare(successUri) },
                    modifier = Modifier.weight(1f),
                    minTouchTarget = minTouchTarget,
                )
                ObsidianActionButton(
                    label = "Done",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    minTouchTarget = minTouchTarget,
                )
            }
        }
    }
}

/** Persistent completion card (leaf collector; rendered until Done). */
@Composable
private fun ExportCompletionCardLeaf(
    exportStateFlow: StateFlow<ExportState>,
    request: ExportRequest,
    formatLabel: String,
    onRetry: () -> Unit,
    onOpen: (String) -> Unit,
    onShare: (String) -> Unit,
    onDone: () -> Unit,
    minTouchTarget: Dp,
) {
    val colors = LocalKinetixColors.current
    val state by exportStateFlow.collectAsState()
    when (val current = state) {
        is ExportState.Success -> {
            StudioCard {
                SectionHeader("COMPLETE")
                Text(
                    text = formatLabel,
                    color = colors.inkPrimary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ObsidianActionButton(
                        label = "Open",
                        onClick = { onOpen(current.uri) },
                        modifier = Modifier.weight(1f),
                        minTouchTarget = minTouchTarget,
                    )
                    ObsidianActionButton(
                        label = "Share",
                        onClick = { onShare(current.uri) },
                        modifier = Modifier.weight(1f),
                        minTouchTarget = minTouchTarget,
                    )
                    ObsidianActionButton(
                        label = "Done",
                        onClick = onDone,
                        modifier = Modifier.weight(1f),
                        accent = true,
                        minTouchTarget = minTouchTarget,
                    )
                }
            }
        }

        is ExportState.Failure -> {
            StudioCard {
                SectionHeader("EXPORT FAILED")
                Text(
                    text = current.message,
                    color = colors.inkPrimary,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .background(colors.semanticDanger.copy(alpha = 0.16f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ObsidianActionButton(
                        label = "Retry",
                        onClick = onRetry,
                        modifier = Modifier.weight(1f),
                        danger = true,
                        minTouchTarget = minTouchTarget,
                    )
                    ObsidianActionButton(
                        label = "Done",
                        onClick = onDone,
                        modifier = Modifier.weight(1f),
                        minTouchTarget = minTouchTarget,
                    )
                }
            }
        }

        else -> {
            Unit
        }
    }
}
