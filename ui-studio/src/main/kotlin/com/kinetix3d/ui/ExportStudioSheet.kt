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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.media.ThermalLevel
import com.kinetix3d.media.ThermalThrottlePolicy
import com.kinetix3d.platform.api.ThermalStatus
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioBottomSheet
import com.kinetix3d.ui.theme.StudioCapsuleSlider
import com.kinetix3d.ui.theme.StudioCard
import com.kinetix3d.ui.theme.StudioDialog
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioSurfaceClickable
import com.kinetix3d.ui.theme.studioTouchTarget
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.roundToInt

/** Assumed AAC audio bitrate for size estimates. */
const val EXPORT_AUDIO_BIT_RATE = 192_000

/**
 * TASK-026 §3.1: compact landscape (or any short screen) gets a taller export sheet so the
 * sticky action row is never starved; aligned with StudioComponents.kt's 0.30f..0.75f clamp.
 */
internal fun computeExportSheetMaxHeightFraction(
    layoutMode: StudioLayoutMode,
    screenHeightDp: Int,
): Float =
    if (layoutMode == StudioLayoutMode.COMPACT_LANDSCAPE || screenHeightDp < 480) {
        0.75f
    } else {
        0.55f
    }

/** S001-15: non-finite/out-of-range fps must never reach preset lookup or the export request. */
private fun safeFpsInt(fps: Double): Int =
    (if (fps.isFinite() && fps > 0.0) fps else 30.0).coerceIn(1.0, 240.0).roundToInt()

/** S001-15: clamps an Int bitrate to the 2..60 Mbps slider domain (12 Mbps fallback). */
private fun safeMbps(bitRate: Int): Float = if (bitRate > 0) (bitRate / 1_000_000f).coerceIn(2f, 60f) else 12f

/** S001-15: clamps a Float Mbps value to the slider domain, replacing NaN/Inf with 12 Mbps. */
private fun safeMbpsFloat(mbps: Float): Float = if (mbps.isFinite()) mbps.coerceIn(2f, 60f) else 12f

@OptIn(ExperimentalLayoutApi::class)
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
    val screenHeightDp = LocalConfiguration.current.screenHeightDp
    val phoneLayout =
        layoutMode == StudioLayoutMode.COMPACT_PORTRAIT || layoutMode == StudioLayoutMode.COMPACT_LANDSCAPE
    // Root collects ONLY the running flag so progress ticks never recompose it (TASK-P0D §3.5).
    val isExportRunning by
        remember(exportStateFlow) {
            exportStateFlow.map { it is ExportState.Running }.distinctUntilChanged()
        }.collectAsState(initial = false)

    var categoryIndex by rememberSaveable(projectId, sourcePath) { mutableIntStateOf(0) }
    var subFormatIndex by rememberSaveable(projectId, sourcePath) { mutableIntStateOf(0) }
    val resolutionPresets = remember(aspectPreset) { exportResolutionPresetsFor(aspectPreset) }
    var resolutionIndex by rememberSaveable(projectId, sourcePath) {
        mutableIntStateOf(
            resolutionPresets
                .indexOfFirst { it.width == width && it.height == height }
                .let { if (it >= 0) it else 1 },
        )
    }
    var fpsIndex by rememberSaveable(projectId, sourcePath) {
        mutableIntStateOf(ExportFpsPresets.indexOfFirst { it == safeFpsInt(fps) }.let { if (it >= 0) it else 1 })
    }
    var rateControlIndex by rememberSaveable(projectId, sourcePath) { mutableIntStateOf(0) }
    var bitRateMbps by rememberSaveable(projectId, sourcePath) { mutableFloatStateOf(safeMbps(bitRate)) }
    var lowRamMode by rememberSaveable(projectId, sourcePath) { mutableStateOf(isTier3) }
    var rangeIndex by rememberSaveable(projectId, sourcePath) { mutableIntStateOf(0) }
    // TASK-048 §4.2: the last quick preset applied; any manual control edit clears it.
    var activePreset by rememberSaveable(projectId, sourcePath) { mutableStateOf<ExportDeliveryPreset?>(null) }
    // S001-14: sync bookkeeping is saveable too, so rotation (same sync key, already visible) keeps
    // user edits while a genuine re-open or project switch still re-syncs prop-backed defaults.
    var lastSyncedKey by rememberSaveable(projectId, sourcePath) { mutableStateOf<String?>(null) }
    var wasVisible by rememberSaveable(projectId, sourcePath) { mutableStateOf(false) }
    // TASK-026 §3.1: re-sync every prop-backed selection when the sheet re-opens (or the project /
    // aspect changes) so stale format/rate/range choices never bleed across projects, while user
    // edits made during an open session are preserved (none of these keys change on edit).
    LaunchedEffect(
        visible,
        projectId,
        sourcePath,
        aspectPreset,
        width,
        height,
        fps,
        bitRate,
        isTier3,
        inPointUs,
        outPointUs,
    ) {
        if (!visible) {
            wasVisible = false
            return@LaunchedEffect
        }
        // Task026ExportAndMediaHardeningTest.kt:174: an invalidated range always drops to Full
        // Timeline while visible, before the sync-key gate can skip the update.
        if (outPointUs <= inPointUs && rangeIndex == 1) rangeIndex = 0
        val syncKey = "$projectId|$sourcePath|$aspectPreset|$width|$height|${safeFpsInt(fps)}|$bitRate|$isTier3"
        if (!wasVisible || lastSyncedKey != syncKey) {
            val resolutionIdx = resolutionPresets.indexOfFirst { it.width == width && it.height == height }
            resolutionIndex = if (resolutionIdx >= 0) resolutionIdx else 1
            val fpsIdx = ExportFpsPresets.indexOfFirst { it == safeFpsInt(fps) }
            fpsIndex = if (fpsIdx >= 0) fpsIdx else 1
            bitRateMbps = safeMbps(bitRate)
            lowRamMode = isTier3
            rangeIndex = if (outPointUs > inPointUs && rangeIndex == 1) 1 else 0
            activePreset = null
        }
        wasVisible = true
        lastSyncedKey = syncKey
    }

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
    val requestedBitRate = (safeMbpsFloat(bitRateMbps) * 1_000_000f).roundToInt()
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
                SectionHeader("QUICK PRESETS")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    ExportDeliveryPreset.entries.forEach { preset ->
                        ExportPresetChip(
                            preset = preset,
                            selected = activePreset == preset,
                            minTouchTarget = studioTouchTarget(touchTarget),
                            onClick = {
                                val resolved =
                                    resolveExportDeliveryPreset(
                                        preset = preset,
                                        aspectPreset = aspectPreset,
                                        isTier3 = isTier3,
                                        lowRamMode = lowRamMode,
                                    )
                                categoryIndex = resolved.categoryIndex
                                subFormatIndex = resolved.subFormatIndex
                                resolutionIndex = resolved.resolutionIndex
                                fpsIndex = resolved.fpsIndex
                                rateControlIndex = resolved.rateControlIndex
                                bitRateMbps = resolved.bitRateMbps
                                activePreset = preset
                            },
                        )
                    }
                }

                ObsidianSegmentedBar(
                    items = listOf("Video", "Sequence", "GIF", "Audio"),
                    selectedIndex = categoryIndex,
                    onSelect = {
                        categoryIndex = it
                        subFormatIndex = 0
                        activePreset = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    minTouchTarget = touchTarget,
                )
                when (categoryIndex) {
                    0 -> {
                        ObsidianSegmentedBar(
                            items = listOf("H.264", "H.265", "AV1"),
                            selectedIndex = subFormatIndex,
                            onSelect = {
                                subFormatIndex = it
                                activePreset = null
                            },
                            modifier = Modifier.fillMaxWidth(),
                            minTouchTarget = touchTarget,
                        )
                    }

                    1 -> {
                        ObsidianSegmentedBar(
                            items = listOf("PNG ZIP", "WebP Lossy", "WebP Lossless"),
                            selectedIndex = subFormatIndex,
                            onSelect = {
                                subFormatIndex = it
                                activePreset = null
                            },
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
                    if (format.isVideoFormat) {
                        ObsidianPillBadge(text = "RATE ${rateControl.name}", statusColor = colors.inkMuted)
                    }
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
                        onSelect = {
                            resolutionIndex = it
                            activePreset = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        minTouchTarget = touchTarget,
                        equalWeight = true,
                    )
                    ObsidianSegmentedBar(
                        items = ExportFpsPresets.map { "$it fps" },
                        selectedIndex = fpsIndex,
                        onSelect = {
                            fpsIndex = it
                            activePreset = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        minTouchTarget = touchTarget,
                    )
                    if (format.isVideoFormat) {
                        ObsidianSegmentedBar(
                            items = RateControlMode.entries.map { it.name },
                            selectedIndex = rateControlIndex,
                            onSelect = {
                                rateControlIndex = it
                                activePreset = null
                            },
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
                        ObsidianPillBadge(text = "${safeMbpsFloat(bitRateMbps).roundToInt()} Mbps")
                    }
                    StudioCapsuleSlider(
                        label = "Bitrate",
                        value = safeMbpsFloat(bitRateMbps),
                        valueRange = 2f..60f,
                        formattedValue = "${safeMbpsFloat(bitRateMbps).roundToInt()} Mbps",
                        onValueChange = {
                            bitRateMbps = it
                            activePreset = null
                        },
                        onValueChangeFinished = {},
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
                        minTouchTarget = primaryTarget,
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
                        // TASK-026 §3.1: weight(fill = false) lets the scroll box shrink so the
                        // sticky action row is always measured on short (landscape) screens.
                        .weight(1f, fill = false)
                        .heightIn(
                            max =
                                if (phoneLayout) {
                                    minOf(400.dp, (screenHeightDp * 0.46f).dp)
                                } else {
                                    minOf(320.dp, (screenHeightDp * 0.40f).dp)
                                },
                        ).verticalScroll(rememberScrollState()),
            ) {
                content()
            }
            // Sticky bottom action bar: always visible at 320x568 / landscape.
            ExportActionRow(
                exportStateFlow = exportStateFlow,
                request = request,
                onExport = onExport,
                onCancel = onCancel,
                enabled = spaceOk,
                minTouchTarget = primaryTarget,
            )
        }
    }

    if (sheetHosted) {
        if (phoneLayout) {
            StudioBottomSheet(
                show = visible,
                onDismiss = { if (!isExportRunning) onDismiss() },
                title = "Export Studio",
                sheetGesturesEnabled = !isExportRunning,
                shouldDismissOnBackPress = !isExportRunning,
                maxHeightFraction = computeExportSheetMaxHeightFraction(layoutMode, screenHeightDp),
            ) {
                Box(modifier = modifier) { sheetContent() }
            }
        } else if (visible) {
            StudioDialog(
                onDismissRequest = { if (!isExportRunning) onDismiss() },
                title = { Text("Export Studio") },
                text = {
                    Box(modifier = modifier.fillMaxWidth()) { sheetContent() }
                },
                confirmButton = {
                    TextButton(onClick = onDismiss, enabled = !isExportRunning) { Text("Close") }
                },
            )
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

/** TASK-048 §4.2: one-tap delivery preset chip (44.dp compact / 48.dp opt-in). */
@Composable
private fun ExportPresetChip(
    preset: ExportDeliveryPreset,
    selected: Boolean,
    minTouchTarget: Dp,
    onClick: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    val shape = RoundedCornerShape(StudioShapeTokens.radiusMd)
    Box(
        modifier =
            Modifier
                .defaultMinSize(minHeight = minTouchTarget)
                .studioSurfaceClickable(
                    shape = shape,
                    containerColor = if (selected) colors.accentPrimary else colors.surfaceControl,
                    borderWidth = 1.dp,
                    borderColor = if (selected) colors.accentPrimary else colors.dividerHairline,
                    role = Role.Button,
                    onClick = onClick,
                ).semantics {
                    this.selected = selected
                    role = Role.Button
                }.testTag("export_preset_${preset.name.lowercase()}")
                .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = preset.label,
            color = if (selected) colors.onAccent else colors.inkPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ObsidianToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    minTouchTarget: Dp = 48.dp,
) {
    val colors = LocalKinetixColors.current
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = minTouchTarget)
                .studioSurfaceClickable(
                    shape = RoundedCornerShape(StudioShapeTokens.radiusMd),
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
    minTouchTarget: Dp = 48.dp,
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
                    shape = RoundedCornerShape(StudioShapeTokens.radiusMd),
                    containerColor = background,
                    borderWidth = 0.dp,
                    borderColor =
                        when {
                            danger && enabled -> colors.semanticDanger
                            accent && enabled -> colors.accentPrimary
                            else -> Color.Transparent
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
                .background(colors.semanticWarn.copy(alpha = 0.14f), RoundedCornerShape(StudioShapeTokens.radiusMd))
                .border(1.dp, colors.semanticWarn, RoundedCornerShape(StudioShapeTokens.radiusMd))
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
                // S001-15: NaN progress would crash both the percent text and fillMaxWidth.
                val safeProgress = if (current.progress.isFinite()) current.progress.coerceIn(0f, 1f) else 0f
                val percent = (safeProgress * 100f).roundToInt()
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
                        .background(colors.dividerHairline, RoundedCornerShape(StudioShapeTokens.radiusSm)),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(safeProgress)
                            .height(3.dp)
                            .background(colors.accentPrimary, RoundedCornerShape(StudioShapeTokens.radiusSm)),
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
    enabled: Boolean = true,
    minTouchTarget: Dp,
) {
    val state by exportStateFlow.collectAsState()
    val running = state is ExportState.Running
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
                            .background(
                                colors.semanticDanger.copy(alpha = 0.16f),
                                RoundedCornerShape(StudioShapeTokens.radiusMd),
                            ).padding(horizontal = 8.dp, vertical = 6.dp),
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
