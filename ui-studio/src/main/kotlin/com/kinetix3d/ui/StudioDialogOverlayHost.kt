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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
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
import com.kinetix3d.media.DetailedCacheStats
import com.kinetix3d.media.ExtractAudioResult
import com.kinetix3d.media.ProxyDecisionPolicy
import com.kinetix3d.media.ScheduledClip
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
import com.kinetix3d.ui.theme.StudioBottomSheet
import com.kinetix3d.ui.theme.StudioDialog
import com.kinetix3d.ui.theme.StudioIcons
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

internal fun glslParamChannels(
    name: String,
    values: FloatArray,
): Map<String, ParamChannel> {
    fun v(i: Int): Float = values.getOrElse(i) { 0f }
    return when (values.size) {
        1 -> {
            mapOf(name to ParamChannel.constant(v(0)))
        }

        2 -> {
            mapOf(name to ParamChannel.constant(v(0), v(1)))
        }

        3 -> {
            mapOf(name to ParamChannel.constant(v(0), v(1)), "$name.z" to ParamChannel.constant(v(2)))
        }

        else -> {
            mapOf(
                name to ParamChannel.constant(v(0), v(1)),
                "$name.z" to ParamChannel.constant(v(2)),
                "$name.w" to ParamChannel.constant(v(3)),
            )
        }
    }
}

internal fun glslParamOverrides(
    nodeId: String,
    name: String,
    values: FloatArray,
): Map<OverrideKey, Float> {
    fun v(i: Int): Float = values.getOrElse(i) { 0f }
    return when (values.size) {
        1 -> {
            mapOf(OverrideKey(nodeId, name) to v(0))
        }

        2 -> {
            mapOf(OverrideKey(nodeId, name) to v(0), OverrideKey(nodeId, "$name.y") to v(1))
        }

        3 -> {
            mapOf(
                OverrideKey(nodeId, name) to v(0),
                OverrideKey(nodeId, "$name.y") to v(1),
                OverrideKey(nodeId, "$name.z") to v(2),
            )
        }

        else -> {
            mapOf(
                OverrideKey(nodeId, name) to v(0),
                OverrideKey(nodeId, "$name.y") to v(1),
                OverrideKey(nodeId, "$name.z") to v(2),
                OverrideKey(nodeId, "$name.w") to v(3),
            )
        }
    }
}

@Composable
internal fun StudioOverlaySheets(
    holder: StudioStateHolder,
    exportStateFlow: StateFlow<ExportState>,
    layoutMode: StudioLayoutMode,
    activeSourcePathProvider: () -> String?,
    rangeDurationUs: Long,
    effectiveNodeGraph: NodeGraph,
    deviceProfile: DeviceCapabilityProfile?,
    activeClipProvider: () -> ScheduledClip? = { null },
    thermalStatusFlow: StateFlow<ThermalStatus>? = null,
    onExportWithFlush: ((ExportRequest) -> Unit)? = null,
) {
    val timeline = holder.timeline
    val nodeGraph = holder.nodeGraph
    val export = holder.export
    val media = holder.mediaImport
    val densityPxValue = LocalDensity.current.density

    // Phase 5D Layer-1 sheet: operator deep search (onTextInputOrModalActiveChange ->
    // hasModalDialog + isTextInputFocused so hardware Space/J/K/L never fire while searching).
    OperatorDeepSearchSheet(
        searchIndex = nodeGraph.operatorSearchIndex,
        visible = holder.showOperatorSearchState.value,
        onInsertOperator = { schemaId, modeId ->
            val newNodeId =
                nodeGraph.insertOperatorNode(
                    effectiveNodeGraph,
                    schemaId,
                    modeId,
                    densityPx = densityPxValue,
                )
            nodeGraph.selectedNodeStudioIdState.value = newNodeId
            resolveFxTargetClipId(
                holder.timeline.demoState,
                holder.selectedClipIdState.value,
                activeClipProvider(),
            )?.let { id ->
                nodeGraph.nodeStudioGraphState.value?.let { g ->
                    timeline.updateClipNodeGraph(id, g, "Node graph saved")
                }
            }
            holder.showOperatorSearchState.value = false
        },
        onDismiss = { holder.showOperatorSearchState.value = false },
        onTextInputOrModalActiveChange = { active ->
            holder.operatorSearchActiveState.value = active
        },
    )

    // Phase 6D: Export Studio sheet (collects exportStateFlow only in its leaves).
    // TASK-P0D §3.5: same snapshot-flush dispatchExport pipeline as Tab 2 quick export;
    // sheet stays open across Running -> Success (completion card), dismiss guarded inside.
    val exportSheetContext = LocalContext.current
    val exportAvailableBytes by
        produceState<Long?>(initialValue = null, exportSheetContext, export.showExportSheetState.value) {
            if (export.showExportSheetState.value) {
                value =
                    withContext(Dispatchers.IO) {
                        runCatching { android.os.StatFs(exportSheetContext.cacheDir.path).availableBytes }
                            .getOrDefault(Long.MAX_VALUE)
                    }
            }
        }
    val compForExport = timeline.demoState.activeComposition()
    ExportStudioSheet(
        exportStateFlow = exportStateFlow,
        onExport = { request ->
            export.snapshotContextProvider = { exportSheetContext }
            export.snapshotProjectProvider = { timeline.demoState }
            if (request.lowRamMode) export.lowRamDirectExportActiveState.value = true
            onExportWithFlush?.invoke(request) ?: export.dispatchExport(request)
        },
        onCancel = { export.onCancelExport() },
        onOpen = { uri -> export.onOpenExport(uri) },
        onShare = { uri -> export.onShareExport(uri) },
        onDismiss = { export.showExportSheetState.value = false },
        visible = export.showExportSheetState.value,
        layoutMode = layoutMode,
        projectId = timeline.demoState.projectId,
        sourcePath = activeSourcePathProvider().orEmpty(),
        effects = nodeGraph.selectedEffectsState.value,
        durationUs = rangeDurationUs,
        width = export.exportWidthState.intValue,
        height = export.exportHeightState.intValue,
        fps = timeline.demoState.settings.fps,
        bitRate = export.exportBitRateState.intValue,
        isTier3 = deviceProfile?.tier == HardwareTier.TIER_3,
        inPointUs = compForExport.workAreaInUs ?: holder.inPointUsState.longValue,
        outPointUs = compForExport.workAreaOutUs ?: holder.outPointUsState.longValue,
        aspectPreset =
            CanvasAspectPreset.fromDimensions(
                export.exportWidthState.intValue,
                export.exportHeightState.intValue,
            ),
        availableBytes = exportAvailableBytes ?: Long.MAX_VALUE,
        thermalStatusFlow = thermalStatusFlow,
        thermalOverrideForDebugState = holder.thermalOverrideForDebugState,
    )

    // Phase 6D: live GLSL editor sheet.
    LiveGlslEditorSheet(
        source = nodeGraph.glslDraftState.value,
        onSourceChange = { nodeGraph.glslDraftState.value = it },
        onApply = { source ->
            nodeGraph.applyGlslSource(effectiveNodeGraph, source)
            resolveFxTargetClipId(
                holder.timeline.demoState,
                holder.selectedClipIdState.value,
                activeClipProvider(),
            )?.let { id ->
                nodeGraph.nodeStudioGraphState.value?.let { g ->
                    timeline.updateClipNodeGraph(id, g, "Node graph saved")
                }
            }
        },
        onReset = { nodeGraph.glslDraftState.value = NodeGraphCoordinator.DEFAULT_GLSL_SNIPPET },
        onDismiss = { nodeGraph.showGlslEditorState.value = false },
        onTextInputOrModalActiveChange = { nodeGraph.glslEditorActiveState.value = it },
        visible = nodeGraph.showGlslEditorState.value,
        compileError = nodeGraph.glslCompileErrorState.value,
        layoutMode = layoutMode,
        recipes = BuiltinGlslRecipes.ALL.map { GlslRecipeUi(it.id, it.name, it.source) },
        validateGlsl = { src ->
            when (val result = GlslSandboxValidator.validate(src)) {
                is GlslValidationResult.Valid -> {
                    GlslValidationUi(
                        error = null,
                        params =
                            result.params.map {
                                GlslParamUi(it.name, it.glslType, it.defaultValue, it.min, it.max)
                            },
                    )
                }

                is GlslValidationResult.Invalid -> {
                    GlslValidationUi(
                        error =
                            result.errors.firstOrNull()?.let {
                                GlslCompileErrorUi(it.line, it.message)
                            },
                        params =
                            GlslSandboxValidator.extractParamAnnotations(src).map {
                                GlslParamUi(it.name, it.glslType, it.defaultValue, it.min, it.max)
                            },
                    )
                }
            }
        },
        onParamPreview = { name, values ->
            val glslNodeId =
                effectiveNodeGraph.nodes.values
                    .firstOrNull { it.schemaId == Stage3DAndSimSchemas.GLSL_SANDBOX_ID }
                    ?.nodeId
            if (glslNodeId != null) {
                nodeGraph.transientMutationManager.setBatch(
                    glslParamOverrides(glslNodeId, name, values),
                )
                holder.renderViewState.value?.setTransientOverrides(
                    nodeGraph.transientMutationManager.snapshot(),
                )
            }
        },
        onParamCommit = { name, values ->
            val glslNodeId =
                effectiveNodeGraph.nodes.values
                    .firstOrNull { it.schemaId == Stage3DAndSimSchemas.GLSL_SANDBOX_ID }
                    ?.nodeId
            if (glslNodeId != null) {
                nodeGraph.updateNodeParams(
                    effectiveNodeGraph,
                    glslNodeId,
                    glslParamChannels(name, values),
                )
                resolveFxTargetClipId(
                    holder.timeline.demoState,
                    holder.selectedClipIdState.value,
                    activeClipProvider(),
                )?.let { id ->
                    nodeGraph.nodeStudioGraphState.value?.let { g ->
                        timeline.updateClipNodeGraph(id, g, "GLSL param updated")
                    }
                }
                nodeGraph.transientMutationManager.clearAll()
                holder.renderViewState.value?.setTransientOverrides(TransientOverrideMap.EMPTY)
            }
        },
    )

    // TASK-013B §4.2: on-demand OmniTrackpad sheet. Mounted directly inside the
    // StudioBottomSheet ColumnScope (no outer verticalScroll) so OmniTrackpadDeck's
    // internal verticalScroll stays the sole vertical scroller.
    StudioBottomSheet(
        show = holder.showTrackpadSheetState.value,
        onDismiss = { holder.showTrackpadSheetState.value = false },
        title = "OmniTrackpad",
        sheetGesturesEnabled = false,
        maxHeightFraction = if (layoutMode == StudioLayoutMode.COMPACT_LANDSCAPE) 0.62f else 0.75f,
    ) {
        OmniTrackpadDeckHost(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
            holder = holder,
            effectiveNodeGraph = effectiveNodeGraph,
            activeClipProvider = activeClipProvider,
            layoutMode = layoutMode,
        )
    }
}

// ---------------------------------------------------------------------------
// TASK-008C §4: Permissions & Restrictions hub components
// ---------------------------------------------------------------------------

@Composable
internal fun PermissionStatusPill(
    text: String,
    color: Color,
) {
    Box(
        modifier =
            Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(color.copy(alpha = 0.16f), RoundedCornerShape(999.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
internal fun PermissionCompactStatusRow(snapshot: PermissionSnapshot) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            "Permissions",
            color = LocalKinetixColors.current.inkSecondary,
            fontSize = 11.sp,
            modifier = Modifier.weight(1f),
        )
        PermissionStatusPill(
            text =
                if (snapshot.isGranted(PermissionKind.EXPORT_NOTIFICATIONS)) {
                    "Notifications OK"
                } else {
                    "Notifications off"
                },
            color =
                if (snapshot.isGranted(PermissionKind.EXPORT_NOTIFICATIONS)) {
                    LocalKinetixColors.current.semanticSuccess
                } else {
                    LocalKinetixColors.current.semanticWarn
                },
        )
        PermissionStatusPill(
            text =
                if (snapshot.isGranted(PermissionKind.LEGACY_STORAGE)) {
                    "Storage OK"
                } else {
                    "Storage off"
                },
            color =
                if (snapshot.isGranted(PermissionKind.LEGACY_STORAGE)) {
                    LocalKinetixColors.current.semanticSuccess
                } else {
                    LocalKinetixColors.current.semanticWarn
                },
        )
    }
}

@Composable
internal fun PermissionHubStatusCard(
    title: String,
    subtitle: String,
    granted: Boolean,
    applicable: Boolean,
    onGrant: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp))
                .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            PermissionStatusPill(
                text =
                    when {
                        !applicable -> "N/A"
                        granted -> "Granted"
                        else -> "Not granted"
                    },
                color =
                    when {
                        !applicable -> LocalKinetixColors.current.inkSecondary
                        granted -> LocalKinetixColors.current.semanticSuccess
                        else -> LocalKinetixColors.current.semanticWarn
                    },
            )
        }
        Text(
            text = subtitle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.sp,
        )
        if (applicable && !granted) {
            TextButton(
                onClick = onGrant,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            ) {
                Text("Grant", color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
internal fun PermissionHubInfoCard(
    title: String,
    body: String,
    statusText: String,
    statusColor: Color,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp))
                .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            PermissionStatusPill(text = statusText, color = statusColor)
        }
        Text(
            text = body,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.sp,
        )
        if (actionLabel != null && onAction != null) {
            TextButton(
                onClick = onAction,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            ) {
                Text(actionLabel, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
internal fun PermissionsHubDialog(
    holder: StudioStateHolder,
    permissionSnapshotState: State<PermissionSnapshot>? = null,
    deviceProfile: DeviceCapabilityProfile? = null,
    onRequestPermission: (PermissionKind) -> Unit = {},
    onOpenAppSettings: () -> Unit = {},
) {
    if (holder.showPermissionsHubState.value) {
        val snapshot = permissionSnapshotState?.value ?: PermissionSnapshot.allGranted()
        val sdkInt = Build.VERSION.SDK_INT
        StudioDialog(
            onDismissRequest = { holder.showPermissionsHubState.value = false },
            title = { Text("Permissions & Restrictions") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "Export permissions",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                    )
                    PermissionHubStatusCard(
                        title = "Export Notifications",
                        subtitle =
                            if (PermissionFlowController.isNotificationsApplicable(sdkInt)) {
                                "API 33+ · export progress + completion alerts"
                            } else {
                                "Not required on this Android version"
                            },
                        granted = snapshot.isGranted(PermissionKind.EXPORT_NOTIFICATIONS),
                        applicable = snapshot.notificationsApplicable,
                        onGrant = { onRequestPermission(PermissionKind.EXPORT_NOTIFICATIONS) },
                    )
                    PermissionHubStatusCard(
                        title = "Legacy Gallery Storage",
                        subtitle =
                            if (PermissionFlowController.isLegacyStorageApplicable(sdkInt)) {
                                "API 26–28 · save exported MP4 to Gallery"
                            } else {
                                "Not required on this Android version"
                            },
                        granted = snapshot.isGranted(PermissionKind.LEGACY_STORAGE),
                        applicable = snapshot.legacyStorageApplicable,
                        onGrant = { onRequestPermission(PermissionKind.LEGACY_STORAGE) },
                    )
                    PermissionHubInfoCard(
                        title = "Photo Picker & SAF",
                        body = "Active · Zero Broad Storage Access",
                        statusText = "Active",
                        statusColor = LocalKinetixColors.current.semanticSuccess,
                    )
                    Text(
                        "Device & export restrictions",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                    )
                    PermissionHubInfoCard(
                        title = "Media processing (API 35+)",
                        body =
                            if (sdkInt >= 35) {
                                "Foreground exports use the mediaProcessing service type."
                            } else {
                                "Not applicable below Android 15."
                            },
                        statusText = if (sdkInt >= 35) "Required" else "N/A",
                        statusColor =
                            if (sdkInt >=
                                35
                            ) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                LocalKinetixColors.current.inkSecondary
                            },
                    )
                    PermissionHubInfoCard(
                        title = "Device capability profile",
                        body =
                            if (deviceProfile != null) {
                                "Tier ${deviceProfile.tier} · safe VRAM ${deviceProfile.safeVramBudgetMb} MB " +
                                    "· max HW decoders ${deviceProfile.maxHwDecoders}"
                            } else {
                                "Profile not yet probed on this device."
                            },
                        statusText = deviceProfile?.tier?.name ?: "Pending",
                        statusColor =
                            if (deviceProfile !=
                                null
                            ) {
                                LocalKinetixColors.current.semanticSuccess
                            } else {
                                LocalKinetixColors.current.inkSecondary
                            },
                    )
                    PermissionHubInfoCard(
                        title = "OEM background restrictions",
                        body =
                            "Some vendors kill background exports. If an export stops while " +
                                "Kinetix3D is backgrounded, allow unrestricted battery use.",
                        statusText = "Check",
                        statusColor = LocalKinetixColors.current.inkSecondary,
                        actionLabel = "Open App Settings",
                        onAction = onOpenAppSettings,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { holder.showPermissionsHubState.value = false }) { Text("Done") }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProxyCacheSettingsCard(holder: StudioStateHolder) {
    val media = holder.mediaImport
    var stats by remember { mutableStateOf<DetailedCacheStats?>(null) }
    var refreshNonce by remember { mutableIntStateOf(0) }
    var pendingCapBytes by remember { mutableStateOf<Long?>(null) }
    val cardScope = rememberCoroutineScope()
    LaunchedEffect(media, refreshNonce) {
        runCatching { media.cacheStats() }.onSuccess { stats = it }
    }
    val current = stats
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Proxy & Media Cache",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.sp,
        )
        if (current == null) {
            Text("Loading cache\u2026", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
        } else {
            val tnumStyle = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
            Text(
                "Total ${formatFileSize(current.totalBytes)} \u00b7 cap ${formatFileSize(current.maxBytes)}",
                fontSize = 11.sp,
                style = tnumStyle,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "Proxy ${formatFileSize(
                    current.proxyBytes,
                )} \u00b7 Waveform ${formatFileSize(current.waveformBytes)} " +
                    "\u00b7 Idx ${formatFileSize(current.ptsIdxBytes)} \u00b7 ${current.fileCount} files",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                style = tnumStyle,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val capOptions =
                listOf(
                    500L * 1024L * 1024L to "500 MB",
                    1_536L * 1024L * 1024L to "1.5 GB",
                    2L * 1024L * 1024L * 1024L to "2 GB",
                    4L * 1024L * 1024L * 1024L to "4 GB",
                    8L * 1024L * 1024L * 1024L to "8 GB",
                )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                capOptions.forEach { (bytes, label) ->
                    val isSelected = current.maxBytes == bytes || pendingCapBytes == bytes
                    Button(
                        onClick = {
                            pendingCapBytes = bytes
                            holder.postStatusBanner("Proxy cache cap updating\u2026")
                        },
                        modifier =
                            Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics(mergeDescendants = true) {
                                    role = Role.RadioButton
                                    selected = isSelected
                                    stateDescription = if (isSelected) "Selected" else "Not selected"
                                }.testTag("chip_cache_cap_${bytes / (1024L * 1024L)}"),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = LocalKinetixColors.current.surfaceElevated,
                                contentColor = LocalKinetixColors.current.accentPrimary,
                            ),
                    ) {
                        Text(
                            label,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            style = tnumStyle,
                        )
                    }
                }
            }
            LaunchedEffect(pendingCapBytes) {
                val cap = pendingCapBytes ?: return@LaunchedEffect
                runCatching { media.updateCacheCapBytes(cap) }
                    .onSuccess { updated ->
                        stats = updated
                        pendingCapBytes = null
                    }.onFailure { pendingCapBytes = null }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Button(
                    onClick = {
                        cardScope.launch {
                            runCatching { media.clearUnpinnedCache() }.onSuccess { (_, updated) ->
                                stats = updated
                            }
                            refreshNonce += 1
                        }
                    },
                    modifier =
                        Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics(mergeDescendants = true) { contentDescription = "Clear unpinned cache" }
                            .testTag("btn_clear_unpinned_cache"),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = LocalKinetixColors.current.surfaceElevated,
                            contentColor = LocalKinetixColors.current.accentPrimary,
                        ),
                ) {
                    Text("Clear Unpinned", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                }
                Button(
                    onClick = {
                        cardScope.launch {
                            runCatching { media.clearAllCache() }.onSuccess { (_, updated) ->
                                stats = updated
                            }
                            refreshNonce += 1
                        }
                    },
                    modifier =
                        Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics(mergeDescendants = true) { contentDescription = "Clear all cache" }
                            .testTag("btn_clear_all_cache"),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = LocalKinetixColors.current.surfaceElevated,
                            contentColor = LocalKinetixColors.current.accentPrimary,
                        ),
                ) {
                    Text("Clear All", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
internal fun ArchiveTransferDialogs(
    archiveTransferStatusState: State<String?>? = null,
    archiveErrorMessageState: State<String?>? = null,
    missingArchiveMediaIdsState: State<List<String>>? = null,
    onCancelArchiveTransfer: () -> Unit = {},
    onDismissArchiveError: () -> Unit = {},
    onDismissMissingArchiveMedia: () -> Unit = {},
    onOpenMediaPoolForRelink: () -> Unit = {},
) {
    val transferStatus = archiveTransferStatusState?.value
    if (!transferStatus.isNullOrBlank()) {
        StudioDialog(
            onDismissRequest = {},
            title = { Text("Project archive") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(transferStatus)
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(
                    onClick = onCancelArchiveTransfer,
                    modifier =
                        Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics(mergeDescendants = true) { contentDescription = "Cancel archive transfer" }
                            .testTag("btn_cancel_archive_transfer"),
                ) {
                    Text("Cancel", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                }
            },
        )
    }
    val archiveError = archiveErrorMessageState?.value
    if (!archiveError.isNullOrBlank()) {
        StudioDialog(
            onDismissRequest = onDismissArchiveError,
            title = { Text("Archive error") },
            text = {
                Column(modifier = Modifier.testTag("dialog_archive_error")) {
                    Text(archiveError)
                }
            },
            confirmButton = {
                Button(
                    onClick = onDismissArchiveError,
                    modifier =
                        Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics(mergeDescendants = true) { contentDescription = "Dismiss archive error" }
                            .testTag("btn_dismiss_archive_error"),
                ) {
                    Text("Dismiss", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                }
            },
        )
    }
    val missingIds = missingArchiveMediaIdsState?.value
    if (!missingIds.isNullOrEmpty()) {
        StudioDialog(
            onDismissRequest = onDismissMissingArchiveMedia,
            title = { Text("Missing media") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("Some media could not be found in this archive:")
                    missingIds.forEach { assetId ->
                        Text(
                            assetId,
                            fontSize = 11.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = onOpenMediaPoolForRelink,
                    modifier =
                        Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics(
                                mergeDescendants = true,
                            ) { contentDescription = "Open media pool to relink media" }
                            .testTag("btn_open_media_pool_relink"),
                ) {
                    Text("Open Media Pool", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                }
            },
            dismissButton = {
                Button(
                    onClick = onDismissMissingArchiveMedia,
                    modifier =
                        Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics(mergeDescendants = true) { contentDescription = "Dismiss missing media" }
                            .testTag("btn_dismiss_missing_media"),
                ) {
                    Text("Dismiss", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                }
            },
        )
    }
}

/**
 * TASK-012D §4.4: compact preset package manager. Phone form factors get a
 * height-capped StudioBottomSheet(0.55f) so the live preview stays visible;
 * tablet/desktop get the compact borderless 360.dp StudioDialog.
 */
@Composable
internal fun PresetManagerOverlayHost(
    layoutMode: StudioLayoutMode,
    show: Boolean,
    onDismiss: () -> Unit,
    holder: StudioStateHolder,
    nodeGraph: NodeGraphCoordinator,
    activeClipProvider: () -> ScheduledClip?,
) {
    if (!show) return
    val media = holder.mediaImport
    val body: @Composable (Modifier) -> Unit = { bodyModifier ->
        Column(modifier = bodyModifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PresetPackageManager(
                modifier = Modifier.fillMaxWidth(),
                builtInPresets = com.kinetix3d.model.BuiltInTransitions.all,
                pendingImportBytes = nodeGraph.pendingKpresetImportBytesState.value,
                onApplyPreset = { bundle ->
                    nodeGraph.applyPreset(bundle.graph)
                    resolveFxTargetClipId(
                        holder.timeline.demoState,
                        holder.selectedClipIdState.value,
                        activeClipProvider(),
                    )?.let { clipId ->
                        holder.timeline.updateClipNodeGraph(clipId, bundle.graph, "Preset applied")
                    }
                },
                onExportPresetBytes = { bundle, bytes ->
                    nodeGraph.kpresetExportBytesState.value = bytes
                    nodeGraph.kpresetExportNameState.value = "${bundle.name}.kpreset"
                    media.launchKpresetExport(nodeGraph.kpresetExportNameState.value)
                },
                onRequestImportBytes = { media.launchKpresetImport() },
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { holder.showPresetShareSheetState.value = true },
                    modifier =
                        Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 44.dp),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = LocalKinetixColors.current.surfaceElevated,
                            contentColor = LocalKinetixColors.current.accentPrimary,
                        ),
                ) {
                    Text("Share / Import Card")
                }
                ObsidianIconButton(
                    icon = StudioIcons.Close,
                    contentDescription = "Close presets",
                    onClick = onDismiss,
                    minTouchTarget = 48.dp,
                    tint = LocalKinetixColors.current.inkSecondary,
                )
            }
        }
    }
    if (layoutMode == StudioLayoutMode.COMPACT_PORTRAIT || layoutMode == StudioLayoutMode.COMPACT_LANDSCAPE) {
        StudioBottomSheet(
            show = true,
            onDismiss = onDismiss,
            title = "Workspace Presets",
            maxHeightFraction = 0.55f,
        ) {
            body(Modifier.fillMaxWidth())
        }
    } else {
        StudioDialog(
            onDismissRequest = onDismiss,
            title = { Text("Workspace Presets") },
            text = {
                body(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.52f).dp),
                )
            },
            confirmButton = {
                TextButton(onClick = onDismiss) { Text("Close") }
            },
        )
    }
}
