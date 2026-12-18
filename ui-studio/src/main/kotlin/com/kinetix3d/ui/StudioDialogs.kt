/*
 * Kinetix3D Studio — :ui-studio
 * Extracted Obsidian sheets/panels/dialogs from KinetixStudioApp.kt: side panel,
 * portrait bottom sheet, timeline deck, compact bottom dock, media-pool column,
 * and every modal dialog (shortcuts, markers, media, tags, projects, EQ, settings).
 */

package com.kinetix3d.ui

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.kinetix3d.evaluator.KeyframeEvaluator
import com.kinetix3d.media.AudioTrackExtractor
import com.kinetix3d.media.ExtractAudioResult
import com.kinetix3d.media.ProxyDecisionPolicy
import com.kinetix3d.media.ScheduledClip
import com.kinetix3d.media.WaveformGenerator
import com.kinetix3d.model.AudioBusSpec
import com.kinetix3d.model.AudioClipPayload
import com.kinetix3d.model.ClipAudioSpec
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CurveClipboardKind
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.DirtyRenderLock
import com.kinetix3d.model.ExtractedAudioProjectHelper
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.HardwareTier
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeGraphTopologyHelper
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.ProjectEditor
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.StudioClipboardHelper
import com.kinetix3d.model.TextClipPayload
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.model.VideoClipPayload
import com.kinetix3d.model.displayName
import com.kinetix3d.platform.api.ThermalStatus
import com.kinetix3d.platform.project.ProjectSummary
import com.kinetix3d.render.KinetixRenderView
import com.kinetix3d.render.LoupeSpec
import com.kinetix3d.render.RenderStats
import com.kinetix3d.render.demoClipGraph
import com.kinetix3d.render.demoCompositeGraph
import com.kinetix3d.render.demoEffectsGraph
import com.kinetix3d.render.demoKernelGraph
import com.kinetix3d.render.glsl.BuiltinGlslRecipes
import com.kinetix3d.render.glsl.GlslSandboxValidator
import com.kinetix3d.render.glsl.GlslValidationResult
import com.kinetix3d.ui.state.NodeGraphCoordinator
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioDialog
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioThemeId
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun SectionLabel(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        color = LocalKinetixColors.current.inkSecondary,
        fontSize = 11.sp,
        modifier = modifier,
    )
}

@Composable
internal fun StatusLine(
    text: String,
    color: Color,
) {
    Text(
        text = text,
        color = color,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    )
}

// TASK-023 TOUCH-01: shared >= 48.dp touch-target floor for every dialog action.
private val DialogMinTouchModifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)

@Composable
internal fun EqRow(
    label: String,
    valueDb: Float,
    onChange: (Float) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f))
        TextButton(
            onClick = { onChange((valueDb - 1f).coerceIn(-12f, 12f)) },
            modifier = DialogMinTouchModifier.semantics { contentDescription = "Decrease $label" },
        ) {
            Text("−")
        }
        Text(
            text = if (valueDb > 0f) "+${valueDb.toInt()} dB" else "${valueDb.toInt()} dB",
            modifier = Modifier.width(64.dp),
            textAlign = TextAlign.Center,
        )
        TextButton(
            onClick = { onChange((valueDb + 1f).coerceIn(-12f, 12f)) },
            modifier = DialogMinTouchModifier.semantics { contentDescription = "Increase $label" },
        ) {
            Text("+")
        }
    }
}

// ---------------------------------------------------------------------------
// Shell slots
// ---------------------------------------------------------------------------

// side-panel tabs (FX | Media | Export | Device | Trackpad | Curve)
internal const val TRACKPAD_TAB = 4
internal const val CURVE_TAB = 5
internal const val MASK_TAB = 6
internal const val AUDIO_TAB = 7
internal const val STAGE_3D_GLSL_TAB = 8

// COMPACT_PORTRAIT lower deck (Timeline | Trackpad | Curve | Mask | FX | Audio)
internal const val LOWER_DECK_TIMELINE = 0
internal const val LOWER_DECK_TRACKPAD = 1
internal const val LOWER_DECK_CURVE = 2
internal const val LOWER_DECK_MASK = 3
internal const val LOWER_DECK_FX = 4
internal const val LOWER_DECK_AUDIO = 5

internal data class SidePanelTabSpec(
    val tabIds: List<Int>,
    val tabTitles: List<String>,
)

internal fun resolveSidePanelTabs(showDeckTabs: Boolean): SidePanelTabSpec =
    if (showDeckTabs) {
        SidePanelTabSpec(
            tabIds = listOf(0, 1, 2, 3, TRACKPAD_TAB, CURVE_TAB, MASK_TAB, AUDIO_TAB),
            tabTitles = listOf("FX", "Media", "Export", "Device", "Trackpad", "Curve", "Mask", "Audio"),
        )
    } else {
        SidePanelTabSpec(
            tabIds = listOf(0, 1, 2, 3, AUDIO_TAB),
            tabTitles = listOf("FX", "Media", "Export", "Device", "Audio"),
        )
    }

internal fun resolveEffectiveSidePanelTab(
    requestedTabId: Int,
    showDeckTabs: Boolean,
): Pair<Int, Int> {
    val spec = resolveSidePanelTabs(showDeckTabs)
    val selectedIndex = spec.tabIds.indexOf(requestedTabId).coerceAtLeast(0)
    return selectedIndex to spec.tabIds[selectedIndex]
}

internal fun usesOuterSidePanelScroll(effectiveTab: Int): Boolean = effectiveTab <= 3 || effectiveTab == AUDIO_TAB

/**
 * TASK-013B: compact 3-tab bar for the INSPECTOR_FX BSP pane (FX & Color | 3D / GLSL | Mask).
 */
internal fun resolveCompactFxSidePanelTabs(): SidePanelTabSpec =
    SidePanelTabSpec(
        tabIds = listOf(0, STAGE_3D_GLSL_TAB, MASK_TAB),
        tabTitles = listOf("FX & Color", "3D / GLSL", "Mask"),
    )

internal const val KEY_SEEK_STEP_US = 500_000L

internal val MEDIA_BINS = listOf("default", "b-roll", "music", "titles")

// ---------------------------------------------------------------------------
// TASK-009A §2.2: per-clip FX ownership helpers (shared by every FX authoring surface)
// ---------------------------------------------------------------------------

/** Resolves the real FX target: never an audio clip (an A1 selection falls back to the active video clip). */
internal fun resolveFxTargetClipId(
    state: ProjectState,
    selectedClipId: String?,
    activeClip: ScheduledClip?,
): String? {
    val clips = state.activeComposition().clips
    val selected = selectedClipId?.let(clips::get)
    if (selected != null && selected.payload !is AudioClipPayload) return selected.clipId
    return activeClip
        ?.clipId
        ?.let(clips::get)
        ?.takeIf { it.payload !is AudioClipPayload }
        ?.clipId
}

/** Apply a track transform to the active composition (undo via timeline.applyEdit). */
internal fun audioMixerUpdateTrack(
    state: ProjectState,
    trackId: String,
    transform: (TrackNode) -> TrackNode,
): ProjectState {
    val comp = state.activeComposition()
    val updatedTracks = comp.tracks.map { if (it.trackId == trackId) transform(it) else it }
    val updatedComp = comp.copy(tracks = persistentListOf(*updatedTracks.toTypedArray()))
    return state.copy(compositions = state.compositions.putting(comp.compositionId, updatedComp))
}

/** Apply a clip-audio transform via withAudio (TASK-P0D §1.5 schema rule). */
internal fun audioMixerUpdateClipAudio(
    state: ProjectState,
    clipId: String,
    spec: ClipAudioSpec,
): ProjectState {
    val comp = state.activeComposition()
    val clip = comp.clips[clipId] ?: return state
    val updated = clip.withAudio { spec }
    val updatedComp = comp.copy(clips = comp.clips.putting(clipId, updated))
    return state.copy(compositions = state.compositions.putting(comp.compositionId, updatedComp))
}

/** Apply a master-bus transform. */
internal fun audioMixerUpdateMaster(
    state: ProjectState,
    bus: AudioBusSpec,
): ProjectState {
    val comp = state.activeComposition()
    val updatedComp = comp.copy(masterAudio = bus)
    return state.copy(compositions = state.compositions.putting(comp.compositionId, updatedComp))
}

/** Rebuilds the FX-Rack demo graph exactly as the old inline root `when` did. */
internal fun buildFxRackGraph(
    effects: List<String>,
    compositeBlendMode: Int,
): NodeGraph =
    when {
        effects.isEmpty() -> demoClipGraph()
        effects == listOf("color") -> demoEffectsGraph()
        effects == listOf("composite") -> demoCompositeGraph(compositeBlendMode.toFloat())
        else -> demoKernelGraph(effects)
    }

/** Maps a clip NodeGraph back to FX-Rack chips (and composite blend mode when present). */
internal fun extractFxRackSelection(graph: NodeGraph): Pair<List<String>, Int?> {
    val effectNodes =
        graph.nodes.values.filter {
            it.schemaId != NodeSchemaIds.GROUP_INPUT && it.schemaId != NodeSchemaIds.GROUP_OUTPUT
        }
    if (effectNodes.any { it.schemaId == "kinetix.composite" }) {
        val blendMode =
            effectNodes
                .firstOrNull { it.schemaId == "kinetix.composite" }
                ?.params
                ?.get("blendMode")
                ?.value
        return listOf("composite") to blendMode?.roundToInt()
    }
    if (graph.nodes.containsKey("color") &&
        graph.nodes.containsKey("blur") &&
        graph.nodes.containsKey("glow")
    ) {
        return listOf("color") to null
    }
    val keyBySchema =
        mapOf(
            "kinetix.warp" to "warp",
            "kinetix.glitch" to "glitch",
            "kinetix.vectorify" to "vectorify",
            "kinetix.keyer" to "keyer",
            "kinetix.oscillate" to "oscillate",
            "kinetix.optics" to "optics",
            "kinetix.layer-style" to "style",
            "kinetix.corner-pin" to "corner",
        )
    val matchedKeys = effectNodes.mapNotNull { keyBySchema[it.schemaId] }
    return if (matchedKeys.isNotEmpty() && matchedKeys.size == effectNodes.size) {
        matchedKeys to null
    } else {
        // Custom Node Studio / GLSL / Stage3D graph: no FX-Rack representation.
        emptyList<String>() to null
    }
}

/** Syncs FX-Rack chips + Node Studio graph from a clip's graph (null/empty graph clears both). */
internal fun syncNodeGraphFromClip(
    nodeGraph: NodeGraphCoordinator,
    clipGraph: NodeGraph?,
) {
    val activeGraph = clipGraph?.takeIf { StudioClipboardHelper.countEffects(it) > 0 }
    val (fxIds, blendMode) = activeGraph?.let(::extractFxRackSelection) ?: (emptyList<String>() to null)
    nodeGraph.selectedEffectsState.value = fxIds
    if (blendMode != null) nodeGraph.compositeBlendModeState.intValue = blendMode
    if (activeGraph == null) nodeGraph.compositeBlendModeState.intValue = 0
    nodeGraph.nodeStudioGraphState.value = activeGraph
    nodeGraph.transientMutationManager.clearAll()
    nodeGraph.glslCompileErrorState.value = null
    val selected = nodeGraph.selectedNodeStudioIdState.value
    if (selected != null && activeGraph?.nodes?.containsKey(selected) != true) {
        nodeGraph.selectedNodeStudioIdState.value = null
    }
}

/**
 * TASK-009A §1.4: one shared real-audio-extraction launcher for the Extract pill
 * and the hardware Key.D shortcut. Must be handed the ROOT app scope so a
 * workspace swap never cancels an in-flight extraction.
 */
@Suppress("LongMethod")
internal fun launchAudioExtraction(
    holder: StudioStateHolder,
    context: Context,
    scope: CoroutineScope,
    clipId: String,
) {
    if (holder.isExtractingAudioState.value) return
    val clipNode =
        holder.timeline.demoState
            .activeComposition()
            .clips[clipId] ?: return
    if (clipNode.payload !is VideoClipPayload) return
    if (ExtractedAudioProjectHelper.hasExtractedAudio(holder.timeline.demoState, clipId)) {
        holder.postStatusBanner("Audio already extracted")
        return
    }
    val sourceUri =
        clipNode.assetId?.let {
            holder.timeline.demoState.mediaPool[it]
                ?.uri
        }
            ?: holder.mediaImport.activeMediaPathState.value
    if (sourceUri.isNullOrBlank()) {
        holder.postStatusBanner("No media file to extract")
        return
    }
    holder.isExtractingAudioState.value = true
    scope.launch {
        try {
            val res =
                AudioTrackExtractor.extractToWav(
                    context = context,
                    sourceUriOrPath = sourceUri,
                    clipId = clipId,
                    sourceInUs = clipNode.sourceInUs,
                    durationUs = (clipNode.sourceOutUs - clipNode.sourceInUs).takeIf { it > 0L } ?: clipNode.durationUs,
                )
            when (res) {
                is ExtractAudioResult.Success -> {
                    val attached =
                        holder.timeline.attachExtractedAudio(
                            clipId,
                            res.outputFile.absolutePath,
                            res.outputFile.length(),
                            res.durationUs,
                        )
                    if (!attached) {
                        // Zero orphan WAVs.
                        res.outputFile.delete()
                        Log.w("KinetixAudio", "extract status=attach_failed clipId=$clipId wav=${res.outputFile.name}")
                        Log.i("KinetixWorkflow", "event=audio_extract status=attach_failed clipId=$clipId")
                        holder.postStatusBanner("Could not attach extracted audio")
                    } else {
                        Log.i(
                            "KinetixAudio",
                            "extract status=success clipId=$clipId wav=${res.outputFile.name} " +
                                "bytes=${res.outputFile.length()} durationUs=${res.durationUs}",
                        )
                        Log.i(
                            "KinetixWorkflow",
                            "event=audio_extract status=success clipId=$clipId wav=${res.outputFile.name} " +
                                "bytes=${res.outputFile.length()} durationUs=${res.durationUs}",
                        )
                        runCatching {
                            withContext(Dispatchers.IO) {
                                val peaksDir = java.io.File(context.cacheDir, "peaks")
                                WaveformGenerator.generateOrLoadPyramidCached(
                                    path = res.outputFile.absolutePath,
                                    fastFingerprint = null,
                                    cacheDir = peaksDir,
                                    context = context,
                                    cacheManager = holder.mediaImport.proxyCacheManager(),
                                )
                            }
                        }
                        holder.postStatusBanner("Audio extracted")
                    }
                }

                ExtractAudioResult.NoAudioTrack -> {
                    Log.i("KinetixAudio", "extract status=no_audio clipId=$clipId")
                    Log.i("KinetixWorkflow", "event=audio_extract status=no_audio clipId=$clipId")
                    holder.postStatusBanner("No audio track in clip")
                }

                is ExtractAudioResult.Failure -> {
                    Log.w("KinetixAudio", "extract status=error clipId=$clipId reason=${res.reason}")
                    Log.i("KinetixWorkflow", "event=audio_extract status=error clipId=$clipId reason=${res.reason}")
                    holder.postStatusBanner(res.reason)
                }
            }
        } finally {
            holder.isExtractingAudioState.value = false
        }
    }
}

// ---------------------------------------------------------------------------
// Dialog host
// ---------------------------------------------------------------------------

@Composable
internal fun StudioDialogHost(
    holder: StudioStateHolder,
    projects: List<ProjectSummary>,
    exportStateFlow: StateFlow<ExportState>,
    layoutMode: StudioLayoutMode,
    activeSourcePathProvider: () -> String?,
    rangeDurationUs: Long,
    effectiveNodeGraph: NodeGraph,
    deviceProfile: DeviceCapabilityProfile?,
    // TASK-009A §2.2: active playhead clip for FX target resolution (never read in composition).
    activeClipProvider: () -> ScheduledClip? = { null },
    onShareDiagnostics: () -> Unit = {},
    // TASK-008C §4.1: defaulted permission plumbing (100% source-compatible).
    permissionGuideState: State<PermissionGuideState>? = null,
    permissionSnapshotState: State<PermissionSnapshot>? = null,
    onAllowPermission: (PermissionKind) -> Unit = {},
    onOpenAppSettings: () -> Unit = {},
    onDismissPermissionGuide: (PermissionKind, Boolean) -> Unit = { _, _ -> },
    onRequestPermission: (PermissionKind) -> Unit = {},
    thermalStatusFlow: StateFlow<ThermalStatus>? = null,
    archiveTransferStatusState: State<String?>? = null,
    archiveErrorMessageState: State<String?>? = null,
    missingArchiveMediaIdsState: State<List<String>>? = null,
    onCancelArchiveTransfer: () -> Unit = {},
    onDismissArchiveError: () -> Unit = {},
    onDismissMissingArchiveMedia: () -> Unit = {},
    onOpenMediaPoolForRelink: () -> Unit = {},
    onExportProjectArchive: () -> Unit = {},
    onImportProjectArchive: () -> Unit = {},
    onExportWithFlush: ((ExportRequest) -> Unit)? = null,
    // TASK-012C §1.5: appearance plumbing (defaulted, 100% source-compatible).
    themeId: StudioThemeId = StudioThemeId.OBSIDIAN_PRO,
    onSelectTheme: (StudioThemeId) -> Unit = {},
    reduceMotionOverride: Boolean? = null,
    onSetReduceMotionOverride: (Boolean?) -> Unit = {},
    largeTouchTargets: Boolean = false,
    onSetLargeTouchTargets: (Boolean) -> Unit = {},
) {
    val timeline = holder.timeline
    val export = holder.export
    val media = holder.mediaImport
    val nodeGraph = holder.nodeGraph
    val settings = timeline.demoState.settings
    val modalScope = rememberCoroutineScope()

    holder.showShortcutsState.value.let { show ->
        if (show) {
            StudioDialog(
                onDismissRequest = { holder.showShortcutsState.value = false },
                title = { Text("Keyboard shortcuts") },
                text = {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(
                            "Space — play / pause",
                            "J — step back 1 frame (paused)",
                            "K — pause",
                            "L — play; press again to step forward 1 frame",
                            "← / → — step 1 frame when paused, seek 0.5s when playing",
                            "Ctrl+← / → (Cmd+← / →) — seek 0.5s",
                            "Home — seek to start",
                            "M — add marker at playhead",
                            "B / Ctrl+B — razor split at playhead (Shift+B splits all)",
                            "C — cycle selected clip",
                            "S — split selected clip",
                            "Shift+S — split all tracks",
                            "Del / Backspace — delete clip (ripple if Ripple is on)",
                            "R — ripple trim out 0.5s",
                            "D — extract audio",
                            ", / . — slip source −/+0.5s",
                            "; / ' — slide clip −/+0.5s",
                            "Shift+← / → — move clip 0.5s",
                            "I / O — set in / out point",
                            "Ctrl+Z / Cmd+Z — undo; Ctrl+Shift+Z / Cmd+Shift+Z / Ctrl+Y — redo",
                        ).forEach { line ->
                            Text(line, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = { holder.showShortcutsState.value = false },
                        modifier = DialogMinTouchModifier,
                    ) {
                        Text("Close")
                    }
                },
            )
        }
    }
    if (holder.showMarkersState.value) {
        StudioDialog(
            onDismissRequest = { holder.showMarkersState.value = false },
            title = { Text("Markers") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (timeline.demoState.markers.isEmpty()) {
                        Text(
                            "No markers yet. Use Add Marker at the playhead.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    timeline.demoState.markers.forEach { marker ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${formatSeconds(marker.ptsUs)} ${marker.label}".trim(),
                                modifier = Modifier.weight(1f),
                            )
                            val markerName = marker.label.ifBlank { formatSeconds(marker.ptsUs) }
                            TextButton(
                                onClick = { timeline.removeMarker(marker.markerId) },
                                modifier =
                                    DialogMinTouchModifier.semantics {
                                        contentDescription = "Delete marker $markerName"
                                    },
                            ) {
                                Text("Delete")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { holder.showMarkersState.value = false },
                    modifier = DialogMinTouchModifier,
                ) {
                    Text("Close")
                }
            },
        )
    }
    if (holder.showMediaState.value) {
        StudioDialog(
            onDismissRequest = { holder.showMediaState.value = false },
            title = { Text("Media pool") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (timeline.demoState.mediaPool.isEmpty()) {
                        Text(
                            "Import a video or image to add it to the pool.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    timeline.demoState.mediaPool.values
                        .groupBy { it.binId }
                        .toSortedMap()
                        .forEach { (bin, assets) ->
                            Text(
                                bin.uppercase(),
                                color = MaterialTheme.colorScheme.primary,
                                fontSize = 11.sp,
                            )
                            assets.forEach { asset ->
                                Column(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .clickable(role = Role.Button) {
                                                media.selectAssetForPreview(
                                                    asset,
                                                    persistToPrefs = true,
                                                    persistToStore = true,
                                                )
                                                holder.showMediaState.value = false
                                            },
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(asset.displayName(), maxLines = 1)
                                            Text(
                                                "${asset.kind} · ${asset.width}×${asset.height}",
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                fontSize = 11.sp,
                                            )
                                        }
                                        Text(
                                            "${asset.sizeBytes / 1024} KB",
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            fontSize = 11.sp,
                                        )
                                        TextButton(
                                            onClick = { timeline.removeAsset(asset.assetId) },
                                            modifier =
                                                DialogMinTouchModifier.semantics {
                                                    contentDescription = "Delete media ${asset.displayName()}"
                                                },
                                        ) {
                                            Text("Delete")
                                        }
                                    }
                                    Row(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState()),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        TextButton(
                                            onClick = {
                                                timeline.addAssetToTimeline(
                                                    asset,
                                                    holder.playheadUsState.longValue,
                                                )
                                            },
                                            modifier =
                                                DialogMinTouchModifier.semantics {
                                                    contentDescription = "Add ${asset.displayName()} to timeline"
                                                },
                                        ) {
                                            Text("Add")
                                        }
                                        TextButton(
                                            onClick = {
                                                val next =
                                                    MEDIA_BINS[
                                                        (MEDIA_BINS.indexOf(asset.binId) + 1)
                                                            .mod(MEDIA_BINS.size),
                                                    ]
                                                val updated =
                                                    ProjectEditor.setAssetBin(
                                                        timeline.demoState,
                                                        asset.assetId,
                                                        next,
                                                    )
                                                if (updated != timeline.demoState) {
                                                    timeline.applyEdit(updated)
                                                    timeline.onPersist(updated, "bin updated")
                                                }
                                            },
                                            modifier =
                                                DialogMinTouchModifier.semantics {
                                                    contentDescription =
                                                        "Change bin for ${asset.displayName()}, current ${asset.binId}"
                                                },
                                        ) {
                                            Text("Bin: ${asset.binId}")
                                        }
                                        TextButton(
                                            onClick = {
                                                holder.tagAssetIdState.value = asset.assetId
                                                holder.tagTextState.value = ""
                                            },
                                            modifier =
                                                DialogMinTouchModifier.semantics {
                                                    contentDescription = "Manage tags for ${asset.displayName()}"
                                                },
                                        ) {
                                            Text("Tag")
                                        }
                                        asset.tags.forEach { tag ->
                                            Text(
                                                "#$tag",
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                fontSize = 11.sp,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        media.launchImport()
                        holder.showMediaState.value = false
                    },
                    modifier = DialogMinTouchModifier,
                ) {
                    Text("Import")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { holder.showMediaState.value = false },
                    modifier = DialogMinTouchModifier,
                ) {
                    Text("Close")
                }
            },
        )
    }
    val tagAsset = holder.tagAssetIdState.value?.let { timeline.demoState.mediaPool[it] }
    if (tagAsset != null) {
        DisposableEffect(tagAsset.assetId) {
            onDispose { holder.textInputFocusedRawState.value = false }
        }
        StudioDialog(
            onDismissRequest = { holder.tagAssetIdState.value = null },
            title = { Text("Tags · ${tagAsset.kind}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = holder.tagTextState.value,
                        onValueChange = { holder.tagTextState.value = it },
                        label = { Text("New tag") },
                        singleLine = true,
                        modifier =
                            Modifier.onFocusChanged {
                                holder.textInputFocusedRawState.value = it.isFocused
                            },
                    )
                    tagAsset.tags.forEach { tag ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("#$tag", modifier = Modifier.weight(1f))
                            TextButton(
                                onClick = {
                                    val updated =
                                        ProjectEditor.removeAssetTag(
                                            timeline.demoState,
                                            tagAsset.assetId,
                                            tag,
                                        )
                                    if (updated != timeline.demoState) {
                                        timeline.applyEdit(updated)
                                        timeline.onPersist(updated, "tag removed")
                                    }
                                },
                                modifier =
                                    DialogMinTouchModifier.semantics {
                                        contentDescription = "Remove tag $tag from ${tagAsset.displayName()}"
                                    },
                            ) {
                                Text("Remove")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val updated =
                            ProjectEditor.addAssetTag(
                                timeline.demoState,
                                tagAsset.assetId,
                                holder.tagTextState.value,
                            )
                        if (updated != timeline.demoState) {
                            timeline.applyEdit(updated)
                            timeline.onPersist(updated, "tag added")
                        }
                        holder.tagTextState.value = ""
                    },
                    modifier = DialogMinTouchModifier,
                ) {
                    Text("Add")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { holder.tagAssetIdState.value = null },
                    modifier = DialogMinTouchModifier,
                ) {
                    Text("Close")
                }
            },
        )
    }
    if (holder.showProjectsState.value) {
        StudioDialog(
            onDismissRequest = { holder.showProjectsState.value = false },
            title = { Text("Projects") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = {
                            holder.showProjectsState.value = false
                            onExportProjectArchive()
                        },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics(mergeDescendants = true) {
                                    contentDescription = "Export project archive .kproj.zip"
                                }.testTag("btn_export_kproj_zip"),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = LocalKinetixColors.current.surfaceElevated,
                                contentColor = LocalKinetixColors.current.accentPrimary,
                            ),
                    ) {
                        Text("Export .kproj.zip")
                    }
                    Button(
                        onClick = {
                            holder.showProjectsState.value = false
                            onImportProjectArchive()
                        },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics(mergeDescendants = true) {
                                    contentDescription = "Import project archive .kproj.zip"
                                }.testTag("btn_import_kproj_zip"),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = LocalKinetixColors.current.surfaceElevated,
                                contentColor = LocalKinetixColors.current.accentPrimary,
                            ),
                    ) {
                        Text("Import .kproj.zip")
                    }
                    if (projects.isEmpty()) {
                        Text(
                            "No saved projects yet.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    projects.forEach { project ->
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clickable(role = Role.Button) {
                                        holder.onOpenProject(project.projectId)
                                        holder.showProjectsState.value = false
                                    }.padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(project.displayName, modifier = Modifier.weight(1f))
                            Text(
                                "${project.sizeBytes / 1024} KB",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 11.sp,
                            )
                        }
                    }
                    Button(
                        onClick = {
                            holder.showProjectsState.value = false
                            modalScope.launch {
                                withFrameNanos { }
                                holder.showStarterTemplatesState.value = true
                            }
                        },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = LocalKinetixColors.current.surfaceElevated,
                                contentColor = LocalKinetixColors.current.accentPrimary,
                            ),
                    ) {
                        Text("Starter Templates")
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        holder.onNewProject()
                        holder.showProjectsState.value = false
                    },
                    modifier = DialogMinTouchModifier,
                ) {
                    Text("New Project")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { holder.showProjectsState.value = false },
                    modifier = DialogMinTouchModifier,
                ) {
                    Text("Close")
                }
            },
        )
    }
    if (holder.showEqState.value) {
        val compNow = holder.timeline.demoState.activeComposition()
        AudioMixerSheet(
            visible = true,
            onDismiss = { holder.showEqState.value = false },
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
                holder.timeline.applyEdit(
                    audioMixerUpdateClipAudio(holder.timeline.demoState, clipId, spec),
                )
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
            minTouchTarget = 48.dp,
            clipDuckingByClipId = holder.timeline.clipDuckingByClipIdState.value,
            onClipDuckingChange = { id, cfg ->
                holder.timeline.setClipAudioDucking(id, cfg.fadeCurve, cfg.duckingRole, cfg.duckGainDb)
            },
            onReset = {
                holder.eqLowDbState.value = 0f
                holder.eqMidDbState.value = 0f
                holder.eqHighDbState.value = 0f
                holder.timeline.applyEdit(
                    audioMixerUpdateMaster(
                        holder.timeline.demoState,
                        compNow.masterAudio.copy(eqLowDb = 0f, eqMidDb = 0f, eqHighDb = 0f),
                    ),
                )
            },
        )
    }
    if (holder.showSettingsState.value) {
        StudioDialog(
            onDismissRequest = { holder.showSettingsState.value = false },
            title = { Text("Project settings") },
            text = {
                // StudioDialog's body already owns the capped vertical scroll;
                // nesting another verticalScroll here crashes on measure.
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AppearanceSettingsCard(
                        themeId = themeId,
                        onSelectTheme = onSelectTheme,
                        reduceMotionOverride = reduceMotionOverride,
                        onSetReduceMotionOverride = onSetReduceMotionOverride,
                        largeTouchTargets = largeTouchTargets,
                        onSetLargeTouchTargets = onSetLargeTouchTargets,
                    )
                    ProxyCacheSettingsCard(holder = holder)
                    Text(
                        "Resolution",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                    )
                    listOf(1920 to 1080, 3840 to 2160).forEach { (width, height) ->
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .selectable(
                                        selected = settings.width == width && settings.height == height,
                                        onClick = { timeline.applySettings(width, height, settings.fps) },
                                        role = Role.RadioButton,
                                    ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = settings.width == width && settings.height == height,
                                onClick = null,
                            )
                            Text("$width×$height")
                        }
                    }
                    Text(
                        "Frame rate",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                    )
                    listOf(30.0, 60.0).forEach { fps ->
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .selectable(
                                        selected = settings.fps == fps,
                                        onClick = { timeline.applySettings(settings.width, settings.height, fps) },
                                        role = Role.RadioButton,
                                    ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = settings.fps == fps,
                                onClick = null,
                            )
                            Text("${fps.toInt()} fps")
                        }
                    }
                    Text(
                        "Export resolution",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                    )
                    listOf(1920 to 1080, 3840 to 2160).forEach { (width, height) ->
                        val supported = width < 3840 || holder.canExport4k
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .selectable(
                                        selected =
                                            export.exportWidthState.intValue == width &&
                                                export.exportHeightState.intValue == height,
                                        enabled = supported,
                                        onClick = {
                                            export.exportWidthState.intValue = width
                                            export.exportHeightState.intValue = height
                                        },
                                        role = Role.RadioButton,
                                    ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected =
                                    export.exportWidthState.intValue == width &&
                                        export.exportHeightState.intValue == height,
                                onClick = null,
                                enabled = supported,
                            )
                            Text(
                                "$width×$height",
                                color =
                                    if (supported) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                            )
                        }
                    }
                    if (!holder.canExport4k) {
                        Text(
                            "4K encoding is not supported on this device; 1080p is selected.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp,
                        )
                    }
                    Text(
                        "Export bitrate",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                    )
                    listOf(6_000_000, 12_000_000, 24_000_000).forEach { rate ->
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .selectable(
                                        selected = export.exportBitRateState.intValue == rate,
                                        onClick = { export.exportBitRateState.intValue = rate },
                                        role = Role.RadioButton,
                                    ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = export.exportBitRateState.intValue == rate,
                                onClick = null,
                            )
                            Text("${rate / 1_000_000} Mbps")
                        }
                    }
                    Button(
                        onClick = { onShareDiagnostics() },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = LocalKinetixColors.current.surfaceElevated,
                                contentColor = LocalKinetixColors.current.accentPrimary,
                            ),
                    ) {
                        Text("Share Diagnostics")
                    }
                    Button(
                        onClick = {
                            holder.showSettingsState.value = false
                            holder.showPrivacySheetState.value = true
                        },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = LocalKinetixColors.current.surfaceElevated,
                                contentColor = LocalKinetixColors.current.accentPrimary,
                            ),
                    ) {
                        Text("Privacy & Data Safety")
                    }
                    // TASK-008C §4.3: dedicated Permissions & Restrictions hub entry.
                    Button(
                        onClick = {
                            holder.showSettingsState.value = false
                            holder.showPermissionsHubState.value = true
                        },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = LocalKinetixColors.current.surfaceElevated,
                                contentColor = LocalKinetixColors.current.accentPrimary,
                            ),
                    ) {
                        Text("Permissions & Restrictions")
                    }
                    Button(
                        onClick = {
                            holder.showSettingsState.value = false
                            holder.showOssLicensesState.value = true
                        },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = LocalKinetixColors.current.surfaceElevated,
                                contentColor = LocalKinetixColors.current.accentPrimary,
                            ),
                    ) {
                        Text("Open Source Licenses")
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { holder.showSettingsState.value = false },
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Text("Done")
                }
            },
        )
    }
    if (holder.showOssLicensesState.value) {
        val ossContext = LocalContext.current
        var noticesText by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(ossContext) {
            noticesText =
                runCatching {
                    withContext(Dispatchers.IO) {
                        ossContext.assets
                            .open("OSS_NOTICES.txt")
                            .bufferedReader()
                            .use { it.readText() }
                    }
                }.getOrElse { "Unable to load open source license notices." }
        }
        StudioDialog(
            onDismissRequest = { holder.showOssLicensesState.value = false },
            title = { Text("Open Source Licenses") },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (noticesText == null) {
                        Text("Loading open source licenses...")
                    } else {
                        Text(
                            noticesText!!,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { holder.showOssLicensesState.value = false },
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Text("Done")
                }
            },
        )
    }
    PermissionsHubDialog(
        holder = holder,
        permissionSnapshotState = permissionSnapshotState,
        deviceProfile = deviceProfile,
        onRequestPermission = onRequestPermission,
        onOpenAppSettings = onOpenAppSettings,
    )
    // Non-destructive corrupt-project recovery banner.
    holder.export.corruptProjectNoticeState.value?.let { notice ->
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(top = 56.dp, start = 12.dp, end = 12.dp)
                    .background(LocalKinetixColors.current.surfaceElevated, RoundedCornerShape(10.dp))
                    .border(1.dp, LocalKinetixColors.current.semanticWarn, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                notice,
                color = LocalKinetixColors.current.inkPrimary,
                fontSize = 11.sp,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = { holder.export.corruptProjectNoticeState.value = null },
                modifier = DialogMinTouchModifier,
            ) { Text("Dismiss") }
        }
    }
    // Phase 5D preset manager: KPRS .kpreset SAF import/export + all 8 BuiltInTransitions.all.
    PresetManagerOverlayHost(
        layoutMode = layoutMode,
        show = nodeGraph.showPresetManagerState.value,
        onDismiss = { nodeGraph.showPresetManagerState.value = false },
        holder = holder,
        nodeGraph = nodeGraph,
        activeClipProvider = activeClipProvider,
    )
    PresetShareCardSheet(
        visible = holder.showPresetShareSheetState.value,
        graph = effectiveNodeGraph,
        pluginRegistry = nodeGraph.pluginRegistry,
        onDismiss = { holder.showPresetShareSheetState.value = false },
        onImportPayload = { payload ->
            val lockTarget =
                resolveFxTargetClipId(
                    holder.timeline.demoState,
                    holder.selectedClipIdState.value,
                    activeClipProvider(),
                )
            if (lockTarget != null && holder.timeline.isClipOnLockedTrack(lockTarget)) {
                holder.postStatusBanner("Unlock track to edit")
            } else {
                val importedGraph = PresetShareCardUiHelper.toNodeGraph(payload)
                nodeGraph.applyPreset(importedGraph)
                holder.resyncSelectionAndTransientState(importedGraph)
                lockTarget?.let { clipId ->
                    holder.timeline.updateClipNodeGraph(clipId, importedGraph, "Preset applied")
                }
                holder.showPresetShareSheetState.value = false
            }
        },
        onTextInputOrModalActiveChange = { active ->
            holder.textInputFocusedRawState.value = active
        },
    )
    PrivacyComplianceSheet(
        visible = holder.showPrivacySheetState.value,
        onDismiss = { holder.showPrivacySheetState.value = false },
        onShareDiagnostics = onShareDiagnostics,
    )
    // TASK-007I-E §1: StarterTemplateGallerySheet is mounted as a
    // zero-recomposition leaf directly in KinetixStudioApp's root Box
    // (visibleState passed by reference), NOT here — reading
    // holder.showStarterTemplatesState.value in this host would recompose
    // the whole dialog host on every open/close.
    ArchiveTransferDialogs(
        archiveTransferStatusState = archiveTransferStatusState,
        archiveErrorMessageState = archiveErrorMessageState,
        missingArchiveMediaIdsState = missingArchiveMediaIdsState,
        onCancelArchiveTransfer = onCancelArchiveTransfer,
        onDismissArchiveError = onDismissArchiveError,
        onDismissMissingArchiveMedia = onDismissMissingArchiveMedia,
        onOpenMediaPoolForRelink = onOpenMediaPoolForRelink,
    )
    StudioOverlaySheets(
        holder = holder,
        exportStateFlow = exportStateFlow,
        layoutMode = layoutMode,
        activeSourcePathProvider = activeSourcePathProvider,
        rangeDurationUs = rangeDurationUs,
        effectiveNodeGraph = effectiveNodeGraph,
        deviceProfile = deviceProfile,
        activeClipProvider = activeClipProvider,
        thermalStatusFlow = thermalStatusFlow,
        onExportWithFlush = onExportWithFlush,
    )
}
