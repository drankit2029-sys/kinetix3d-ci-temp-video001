/*
 * Kinetix3D Studio — :ui-studio
 * Side-panel tab bodies extracted from StudioSidePanelHost: media pool slot,
 * audio mixer tab, media tab, export tab and device/recovery tab.
 */

package com.kinetix3d.ui.inspector

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.media.ProxyDecisionPolicy
import com.kinetix3d.media.ScheduledClip
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.DirtyRenderLock
import com.kinetix3d.model.displayName
import com.kinetix3d.ui.AudioMixerDeck
import com.kinetix3d.ui.DeviceRecoveryPanel
import com.kinetix3d.ui.ExportActionLeaf
import com.kinetix3d.ui.ExportRequest
import com.kinetix3d.ui.ExportSettingsPanel
import com.kinetix3d.ui.ExportState
import com.kinetix3d.ui.MediaPoolPanel
import com.kinetix3d.ui.PermissionCompactStatusRow
import com.kinetix3d.ui.PermissionSnapshot
import com.kinetix3d.ui.ProfileSummary
import com.kinetix3d.ui.RecoverySummary
import com.kinetix3d.ui.StudioSectionTitle
import com.kinetix3d.ui.TextClipFactory
import com.kinetix3d.ui.TimelineClipUi
import com.kinetix3d.ui.audioMixerUpdateClipAudio
import com.kinetix3d.ui.audioMixerUpdateMaster
import com.kinetix3d.ui.audioMixerUpdateTrack
import com.kinetix3d.ui.probeRustAbi
import com.kinetix3d.ui.resolveFxTargetClipId
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.studioModules
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.StudioCard
import com.kinetix3d.ui.theme.StudioIcons
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
internal fun StudioMediaPoolSlot(
    modifier: Modifier,
    holder: StudioStateHolder,
    minTouchTarget: Dp,
) {
    val colors = LocalKinetixColors.current
    val media = holder.mediaImport
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StudioCard {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StudioSectionTitle("Media Pool", modifier = Modifier.weight(1f))
                ObsidianIconButton(
                    icon = StudioIcons.Add,
                    contentDescription = "Import media",
                    onClick = { media.launchImport() },
                    minTouchTarget = minTouchTarget,
                    tint = colors.accentPrimary,
                )
                ObsidianIconButton(
                    icon = StudioIcons.Filmstrip,
                    contentDescription = "Open media pool",
                    onClick = { holder.showMediaState.value = true },
                    minTouchTarget = minTouchTarget,
                )
            }
            TextButton(
                onClick = { TextClipFactory.appendTextClip(holder, holder.playheadUsState.longValue) },
                modifier = Modifier.fillMaxWidth().defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            ) { Text("+ Add Text Clip", color = colors.accentPrimary) }
            val poolItems =
                holder.timeline.demoState.mediaPool.values
                    .take(8)
                    .toList()
            if (poolItems.isEmpty()) {
                Text("No media imported", color = colors.inkSecondary, fontSize = 12.sp)
            } else {
                poolItems.forEach { asset ->
                    val displayLabel = asset.displayName().substringBeforeLast('.')
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics(mergeDescendants = true) {}
                            .clickable(role = Role.Button, onClickLabel = "Preview $displayLabel") {
                                media.selectAssetForPreview(asset, persistToPrefs = true, persistToStore = true)
                            }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = displayLabel,
                            color = colors.inkPrimary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        ObsidianPillBadge(text = asset.kind.name.lowercase(Locale.US))
                    }
                }
            }
        }
    }
}

@Composable
internal fun AudioTabContent(
    holder: StudioStateHolder,
    minTouchTarget: Dp,
    activeClipProvider: () -> ScheduledClip?,
    beatDetectionScope: CoroutineScope? = null,
) {
    val compNow = holder.timeline.demoState.activeComposition()
    AudioMixerDeck(
        tracks = compNow.tracks.toList(),
        masterAudio = compNow.masterAudio,
        selectedClip =
            holder.selectedClipIdState.value?.let { compNow.clips[it] }
                ?: activeClipProvider()?.let { compNow.clips[it.clipId] }
                ?: compNow.clips.values.firstOrNull { it.sourceOutUs > it.sourceInUs }
                ?: compNow.clips.values.firstOrNull(),
        onTrackMutedChange = { trackId, muted ->
            holder.timeline.applyEdit(
                audioMixerUpdateTrack(holder.timeline.demoState, trackId) { it.copy(isMuted = muted) },
            )
        },
        onTrackSoloChange = { trackId, solo ->
            holder.timeline.applyEdit(
                audioMixerUpdateTrack(holder.timeline.demoState, trackId) { it.copy(isSolo = solo) },
            )
        },
        onTrackBusChange = { trackId, bus ->
            holder.timeline.applyEdit(
                audioMixerUpdateTrack(holder.timeline.demoState, trackId) { it.copy(audioBus = bus) },
            )
        },
        onClipAudioChange = { clipId, spec ->
            holder.timeline.applyEdit(audioMixerUpdateClipAudio(holder.timeline.demoState, clipId, spec))
        },
        onMasterChange = { bus ->
            holder.timeline.applyEdit(audioMixerUpdateMaster(holder.timeline.demoState, bus))
            holder.eqLowDbState.value = bus.eqLowDb
            holder.eqMidDbState.value = bus.eqMidDb
            holder.eqHighDbState.value = bus.eqHighDb
        },
        vuSnapshot =
            holder.playback.timelineAudioState.value
                ?.vuSnapshot,
        minTouchTarget = minTouchTarget,
        clipDuckingByClipId = holder.timeline.clipDuckingByClipIdState.value,
        onClipDuckingChange = { id, cfg ->
            holder.timeline.setClipAudioDucking(id, cfg.fadeCurve, cfg.duckingRole, cfg.duckGainDb)
        },
    )
    BeatDetectionCard(holder = holder, beatDetectionScope = beatDetectionScope)
    AudioReactiveCard(
        holder = holder,
        fxClipId =
            resolveFxTargetClipId(
                holder.timeline.demoState,
                holder.selectedClipIdState.value,
                activeClipProvider(),
            ),
        beatDetectionScope = beatDetectionScope,
        showDetectBeatsCta = false,
    )
}

@Composable
internal fun MediaTabContent(
    holder: StudioStateHolder,
    activeClipProvider: () -> ScheduledClip?,
    beatDetectionScope: CoroutineScope? = null,
) {
    val media = holder.mediaImport
    MediaPoolPanel(
        assets =
            holder.timeline.demoState.mediaPool.values
                .toList(),
    )
    TextButton(
        onClick = { media.launchImport() },
        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
    ) { Text("Import") }
    TextButton(
        onClick = { holder.showMediaState.value = true },
        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
    ) { Text("Open Media Pool") }
    TextButton(
        onClick = { TextClipFactory.appendTextClip(holder, holder.playheadUsState.longValue) },
        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
    ) {
        Text("+ Add Text Clip")
    }
    BeatDetectionCard(holder = holder, beatDetectionScope = beatDetectionScope)
    AudioReactiveCard(
        holder = holder,
        fxClipId =
            resolveFxTargetClipId(
                holder.timeline.demoState,
                holder.selectedClipIdState.value,
                activeClipProvider(),
            ),
        beatDetectionScope = beatDetectionScope,
        showDetectBeatsCta = false,
    )
}

@Composable
internal fun ExportTabContent(
    holder: StudioStateHolder,
    minTouchTarget: Dp,
    exportStateFlow: StateFlow<ExportState>,
    rangeStartUs: Long,
    rangeEndUs: Long,
    rangeDurationUs: Long,
    originalSourcePathProvider: () -> String?,
    activeSourcePathProvider: () -> String?,
    overlaySourcePathProvider: () -> String?,
    overlayClipProvider: () -> TimelineClipUi?,
    onExportWithFlush: ((ExportRequest) -> Unit)? = null,
) {
    val colors = LocalKinetixColors.current
    val timeline = holder.timeline
    val export = holder.export
    val media = holder.mediaImport
    val exportDispatchScope = rememberCoroutineScope()
    val selectedEffects = holder.nodeGraph.selectedEffectsState.value
    // Hoisted so the inline notice and the export action always agree on the source.
    val currentPath =
        ProxyDecisionPolicy.exportSource(
            originalSourcePathProvider().orEmpty(),
            activeSourcePathProvider(),
        )
    val currentPathIsImage =
        listOf(".png", ".jpg", ".jpeg", ".webp", ".heic", ".heif", ".gif").any {
            currentPath.endsWith(it, ignoreCase = true)
        }
    var exportInlineNotice by remember { mutableStateOf<String?>(null) }
    // A new source invalidates any stale "cannot export" notice.
    LaunchedEffect(currentPath) { exportInlineNotice = null }
    ExportSettingsPanel(minTouchTarget = minTouchTarget)
    Text(
        "hardware H.264 · " +
            "${export.exportWidthState.intValue}×${export.exportHeightState.intValue}" +
            " · ${export.exportBitRateState.intValue / 1_000_000} Mbps",
        color = colors.inkSecondary,
        fontSize = 11.sp,
    )
    val startQuickExport: () -> Unit = {
        if (currentPath.isBlank() || currentPathIsImage) {
            exportInlineNotice =
                if (currentPath.isBlank()) {
                    "Import a video clip to export"
                } else {
                    "Still images cannot be exported as video"
                }
        } else {
            exportInlineNotice = null
            val quickExportRequest =
                export.buildExportRequest(
                    sourcePath = currentPath,
                    startUs = rangeStartUs,
                    durationUs = rangeEndUs - rangeStartUs,
                    width = export.exportWidthState.intValue,
                    height = export.exportHeightState.intValue,
                    fps = timeline.demoState.settings.fps,
                    effects = selectedEffects,
                    overlayPath = if ("composite" in selectedEffects) overlaySourcePathProvider() else null,
                    overlayPtsOffsetUs =
                        if ("composite" in selectedEffects) {
                            overlayClipProvider()?.let { it.sourceInUs - it.startUs } ?: 0L
                        } else {
                            0L
                        },
                    bitRate = export.exportBitRateState.intValue,
                    projectId = timeline.demoState.projectId,
                )
            if (onExportWithFlush != null) {
                onExportWithFlush(quickExportRequest)
            } else {
                exportDispatchScope.launch { export.dispatchExport(quickExportRequest) }
            }
        }
    }
    ExportActionLeaf(
        exportStateFlow = exportStateFlow,
        minTouchTarget = minTouchTarget,
        exportLabel = "Export ${String.format(Locale.US, "%.1fs", rangeDurationUs / 1_000_000.0)}",
        onExport = startQuickExport,
        onImport = { media.launchImport() },
        onCancelExport = { export.onCancelExport() },
        onOpenExport = { uri -> export.onOpenExport(uri) },
    )
    exportInlineNotice?.let { notice ->
        Text(
            text = notice,
            color = colors.semanticDanger,
            fontSize = 11.sp,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        )
    }
    TextButton(
        onClick = { export.showExportSheetState.value = true },
        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
    ) {
        Text("Open Export Studio", fontSize = 11.sp)
    }
}

@Composable
internal fun DeviceTabContent(
    holder: StudioStateHolder,
    deviceProfile: DeviceCapabilityProfile?,
    renderGuard: DirtyRenderLock.Inspection?,
    permissionSnapshotState: State<PermissionSnapshot>? = null,
) {
    val colors = LocalKinetixColors.current
    DeviceRecoveryPanel {
        ProfileSummary(profile = deviceProfile)
        RecoverySummary(inspection = renderGuard)
        studioModules.forEach { module ->
            Text("${module.name}: ${module.description}", color = colors.inkSecondary, fontSize = 11.sp)
        }
    }
    Text(
        "rust audio core: ${remember { probeRustAbi() }}",
        color = colors.accentPrimary,
        fontSize = 12.sp,
    )
    Text(
        "minSdk 26 · targetSdk 37 · compileSdk 37 · RGBA16F pipeline",
        color = colors.inkSecondary,
        fontSize = 11.sp,
    )
    PermissionCompactStatusRow(snapshot = permissionSnapshotState?.value ?: PermissionSnapshot.allGranted())
    Button(
        onClick = { holder.showPermissionsHubState.value = true },
        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
        colors =
            ButtonDefaults.buttonColors(
                containerColor = colors.surfaceElevated,
                contentColor = colors.accentPrimary,
            ),
    ) {
        Text("Manage Permissions & Restrictions", fontSize = 12.sp)
    }
}
