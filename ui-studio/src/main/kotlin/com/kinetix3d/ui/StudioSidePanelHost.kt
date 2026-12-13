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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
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
import com.kinetix3d.ai.AiBackendBridge
import com.kinetix3d.ai.CornerPinCurves
import com.kinetix3d.ai.KmatMatteCodec
import com.kinetix3d.ai.LumaFrameBuffer
import com.kinetix3d.ai.PlanarHomographyTracker
import com.kinetix3d.ai.PlanarQuad
import com.kinetix3d.ai.PlanarTrackSample
import com.kinetix3d.ai.PyramidalLkOpticalFlowTracker
import com.kinetix3d.ai.TrackPoint
import com.kinetix3d.ai.VideoFrameSampler
import com.kinetix3d.evaluator.KeyframeEvaluator
import com.kinetix3d.media.AudioTrackExtractor
import com.kinetix3d.media.ExtractAudioResult
import com.kinetix3d.media.ProxyDecisionPolicy
import com.kinetix3d.media.ScheduledClip
import com.kinetix3d.model.AudioBusSpec
import com.kinetix3d.model.AudioClipPayload
import com.kinetix3d.model.BuiltInTransitions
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
import com.kinetix3d.model.TrackType
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.model.VideoClipPayload
import com.kinetix3d.model.displayName
import com.kinetix3d.platform.api.PlatformApi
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
import com.kinetix3d.ui.theme.StudioCapsuleSlider
import com.kinetix3d.ui.theme.StudioCard
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.StudioSliderTouchBox
import com.kinetix3d.ui.theme.studioSurfaceClickable
import com.kinetix3d.ui.theme.studioTactilePressScale
import com.kinetix3d.ui.workspace.WorkspacePaneType
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.roundToInt

internal fun probeRustAbi(): String =
    try {
        "abi v${com.kinetix3d.media.KinetixAudioNative.abiVersion()}"
    } catch (t: Throwable) {
        "unavailable (${t.javaClass.simpleName})"
    }

internal val studioModules =
    listOf(
        StudioModule(com.kinetix3d.platform.ModuleInfo.NAME, "Version-adaptive OS APIs · first-boot profiler"),
        StudioModule(com.kinetix3d.model.ModuleInfo.NAME, "ProjectState · NodeGraph · SQLite WAL"),
        StudioModule(com.kinetix3d.evaluator.ModuleInfo.NAME, "Bezier/spring solvers · ArcLengthLUT · expressions"),
        StudioModule(
            com.kinetix3d.media.ModuleInfo.NAME,
            "Decoder pool · All-I proxy worker · Rust audio (cpal/AAudio)",
        ),
        StudioModule(com.kinetix3d.render.ModuleInfo.NAME, "GLES 3.2 DAG · DoD FBO pool · tile-bucket render"),
        StudioModule(com.kinetix3d.ai.ModuleInfo.NAME, "Offline NPU AI: SAM 2 · DepthAnything · Whisper"),
        StudioModule(ModuleInfo.NAME, "Adaptive studio UI · timeline · OmniTrackpad"),
    )

// ---------------------------------------------------------------------------
// Small shared UI atoms
// ---------------------------------------------------------------------------

internal data class StudioModule(
    val name: String,
    val description: String,
)

internal fun HardwareTier.displayName(): String =
    when (this) {
        HardwareTier.TIER_1 -> "TIER 1 · flagship"
        HardwareTier.TIER_2 -> "TIER 2 · mainstream"
        HardwareTier.TIER_3 -> "TIER 3 · low-RAM"
    }

internal fun DeviceCapabilityProfile.capabilityLine(): String =
    buildString {
        append(maxHwDecoders)
        append(" hw decoders · ")
        append(if (supportsRgba16f) "RGBA16F" else "RGBA8 only")
        append(if (supportsAhbZeroCopy) " · AHB zero-copy" else " · FBO-copy fallback")
        append(" · max ")
        append(maxTextureSize)
        append("px")
    }

@Composable
internal fun ModuleRow(module: StudioModule) {
    val colors = LocalKinetixColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(colors.accentPrimary),
        )
        Column {
            Text(
                text = module.name,
                color = colors.inkPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = module.description,
                color = colors.inkSecondary,
                fontSize = 11.sp,
                lineHeight = 14.sp,
            )
        }
    }
}

@Composable
internal fun ProfileSummary(profile: DeviceCapabilityProfile?) {
    val colors = LocalKinetixColors.current
    if (profile == null) {
        StatusLine("probing hardware…", colors.inkSecondary)
        return
    }
    StatusLine(
        "${profile.tier.displayName()} · ${profile.safeVramBudgetMb} MB VRAM",
        colors.accentPrimary,
    )
    StatusLine(profile.capabilityLine(), colors.inkPrimary)
    profile.glRenderer?.let { renderer -> StatusLine("GL: $renderer", colors.inkSecondary) }
    if (profile.approximate) {
        StatusLine("conservative estimate — first-boot probe not finalized", colors.semanticWarn)
    }
}

@Composable
internal fun RecoverySummary(inspection: DirtyRenderLock.Inspection?) {
    val colors = LocalKinetixColors.current
    if (inspection == null) {
        StatusLine("checking render guard…", colors.inkSecondary)
        return
    }
    when (inspection.state) {
        DirtyRenderLock.State.MISSING -> {
            StatusLine("render guard pristine (no frame written yet)", colors.inkSecondary)
        }

        DirtyRenderLock.State.CLEAN -> {
            StatusLine("render guard clean · last swap completed", colors.accentPrimary)
        }

        DirtyRenderLock.State.CORRUPT -> {
            StatusLine("torn guard record ignored · normal boot", colors.inkSecondary)
        }

        DirtyRenderLock.State.ACTIVE_RECORD -> {
            StatusLine(
                "SAFE RECOVERY ARMED · interrupted frame ${inspection.generation} " +
                    "(node ${inspection.nodeIdHash.toString(16)})",
                colors.semanticWarn,
            )
        }
    }
}

/**
 * Phase 6D export action leaf: collects [exportStateFlow] here so progress ticks
 * never recompose the studio root.
 */
@Composable
internal fun ExportActionLeaf(
    exportStateFlow: StateFlow<ExportState>,
    minTouchTarget: Dp,
    exportLabel: String,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onCancelExport: () -> Unit,
    onOpenExport: (String) -> Unit,
) {
    val state by exportStateFlow.collectAsState()
    val running = state is ExportState.Running
    val colors = LocalKinetixColors.current
    val progress =
        when (state) {
            is ExportState.Running -> (state as ExportState.Running).progress
            is ExportState.Success -> 1f
            else -> 0f
        }
    val status =
        when (state) {
            ExportState.Idle -> null
            is ExportState.Running -> "exporting…"
            is ExportState.Success -> "exported ${(state as ExportState.Success).frames} frames"
            is ExportState.Failure -> "export failed: ${(state as ExportState.Failure).message}"
            ExportState.Cancelled -> "export cancelled"
        }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onExport,
                enabled = !running,
                modifier = Modifier.heightIn(min = minTouchTarget),
            ) {
                Text(if (running) "Exporting…" else exportLabel)
            }
            TextButton(
                onClick = onImport,
                modifier = Modifier.heightIn(min = minTouchTarget),
            ) { Text("Import") }
            val successUri = (state as? ExportState.Success)?.uri
            if (successUri != null) {
                TextButton(onClick = { onOpenExport(successUri) }) { Text("Open") }
            }
            if (running) {
                TextButton(onClick = onCancelExport) { Text("Cancel") }
            }
        }
        if (status != null) {
            Text(status, color = colors.inkSecondary, fontSize = 11.sp)
        }
        if (running) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
internal fun StudioBottomSheetHost(
    holder: StudioStateHolder,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    PortraitBottomSheetHost(
        show = holder.showPortraitSheetState.value,
        onDismiss = { holder.showPortraitSheetState.value = false },
        title = "Inspector / FX / Media / Export / Device / Audio",
        content = content,
    )
}

internal data class Stage3dCameraSnapshot(
    val nodeId: String?,
    val yaw: Float = 0f,
    val pitch: Float = 0f,
    val fov: Float = 60f,
)

internal fun resolveStage3dCamera(graph: NodeGraph): Stage3dCameraSnapshot {
    val node =
        graph.nodes.values.firstOrNull { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID }
            ?: return Stage3dCameraSnapshot(null)

    fun param(
        key: String,
        default: Float,
    ): Float = node.params[key]?.value?.takeIf { it.isFinite() } ?: default
    return Stage3dCameraSnapshot(
        nodeId = node.nodeId,
        yaw = param("orbitYaw", 0f),
        pitch = param("orbitPitch", 0f),
        fov = param("fov", 60f).coerceIn(15f, 120f),
    )
}

internal fun clipLocalTimeUsFor(
    holder: StudioStateHolder,
    clipId: String,
): Long {
    val clip =
        holder.timeline.demoState
            .activeComposition()
            .clips[clipId] ?: return 0L
    return (holder.playheadUsState.longValue - clip.timelineInUs).coerceIn(0L, clip.durationUs)
}

internal fun handleOmniTrackpadCommit(
    holder: StudioStateHolder,
    committed: TransientOverrideMap,
    effectiveNodeGraph: NodeGraph,
    activeClipProvider: () -> ScheduledClip?,
) {
    if (committed.isEmpty) return
    val commitClipId = holder.selectedClipIdState.value ?: activeClipProvider()?.clipId ?: ""
    val clipNode =
        holder.timeline.demoState
            .activeComposition()
            .clips[commitClipId]
    val graph = clipNode?.nodeGraph ?: effectiveNodeGraph
    val stageNode = graph.nodes.values.firstOrNull { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID }
    val cameraKeys = setOf("orbitYaw", "orbitPitch", "fov")
    val cameraEntries =
        if (stageNode != null) {
            committed.asMap().entries.filter {
                it.key.propertyPath in cameraKeys && it.key.targetId == stageNode.nodeId
            }
        } else {
            emptyList()
        }
    var remaining: Map<OverrideKey, Float> = committed.asMap()
    if (stageNode != null && cameraEntries.isNotEmpty() && commitClipId.isNotEmpty()) {
        var params = stageNode.params
        for (e in cameraEntries) {
            val v = if (e.key.propertyPath == "fov") e.value.coerceIn(15f, 120f) else e.value
            params =
                params.putting(
                    e.key.propertyPath,
                    com.kinetix3d.model.ParamChannel
                        .constant(v),
                )
        }
        val updatedGraph = graph.copy(nodes = graph.nodes.putting(stageNode.nodeId, stageNode.copy(params = params)))
        holder.timeline.updateClipNodeGraph(commitClipId, updatedGraph, "stage3d camera saved")
        if (commitClipId == holder.selectedClipIdState.value) {
            syncNodeGraphFromClip(holder.nodeGraph, updatedGraph)
        }
        val cameraKeySet = cameraEntries.map { it.key }.toSet()
        remaining = remaining.filterKeys { it !in cameraKeySet }
    }
    if (remaining.isNotEmpty() && commitClipId.isNotEmpty()) {
        val clipLocal = clipLocalTimeUsFor(holder, commitClipId)
        holder.timeline.updateClipTransform(commitClipId, TransientOverrideMap.of(remaining), clipLocal)
    }
    holder.nodeGraph.transientMutationManager.clearAll()
    holder.renderViewState.value?.setTransientOverrides(TransientOverrideMap.EMPTY)
}

@Composable
internal fun OmniTrackpadDeckHost(
    modifier: Modifier,
    holder: StudioStateHolder,
    effectiveNodeGraph: NodeGraph,
    activeClipProvider: () -> ScheduledClip?,
    layoutMode: StudioLayoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
) {
    val clipId = holder.selectedClipIdState.value ?: activeClipProvider()?.clipId ?: ""
    val comp = holder.timeline.demoState.activeComposition()
    val clipNode = comp.clips[clipId]
    val activeTransform = clipNode?.transform ?: TransformBlock()
    val graphForCamera = clipNode?.nodeGraph ?: effectiveNodeGraph
    val camera = resolveStage3dCamera(graphForCamera)
    val polygonNode = graphForCamera.nodes.values.firstOrNull { it.schemaId == "kinetix.polygon" }
    val polygonShape =
        (polygonNode?.inputs?.get("targetPolygonId") as? NodeInput.Literal)?.value?.let { comp.polygons[it] }
            ?: comp.polygons.values.firstOrNull()
    val hasPolygon = polygonShape != null
    OmniTrackpadDeck(
        modifier = modifier,
        targetId = clipId,
        transientMutationManager = holder.nodeGraph.transientMutationManager,
        initialTransform = activeTransform,
        playheadUsProvider = {
            val c =
                holder.timeline.demoState
                    .activeComposition()
                    .clips[clipId]
            if (c !=
                null
            ) {
                (holder.playheadUsState.longValue - c.timelineInUs).coerceIn(0L, c.durationUs)
            } else {
                holder.playheadUsState.longValue
            }
        },
        stage3DNodeId = camera.nodeId,
        cameraOrbitYaw = camera.yaw,
        cameraOrbitPitch = camera.pitch,
        cameraFov = camera.fov,
        uniformScaleLock = holder.uniformScaleLockState.value,
        onToggleUniformScaleLock = { holder.uniformScaleLockState.value = !holder.uniformScaleLockState.value },
        onModeChanged = { holder.activeTrackpadModeState.value = it },
        hasActivePolygon = hasPolygon,
        onPenVertexNudge = { dx, dy, feather, commit ->
            if (clipId.isNotEmpty() && polygonShape != null) {
                val idx = holder.selectedPenVertexIndexState.value ?: 0
                val verts = polygonShape.vertices.toMutableList()
                if (idx in verts.indices) {
                    val v = verts[idx]
                    verts[idx] = v.copy(x = v.x + dx, y = v.y + dy)
                    val updated = polygonShape.copy(vertices = verts, feather = feather.coerceIn(0f, 0.12f))
                    if (commit) {
                        holder.timeline.commitPolygonContour(clipId, updated)
                        holder.renderViewState.value?.setPolygons(emptyMap())
                    } else {
                        holder.renderViewState.value?.setPolygons(mapOf(updated.polygonId to updated))
                    }
                }
            }
        },
        onOpenMask = {
            when (layoutMode) {
                StudioLayoutMode.COMPACT_PORTRAIT -> {
                    holder.lowerDeckTabState.intValue = LOWER_DECK_MASK
                }

                StudioLayoutMode.COMPACT_LANDSCAPE -> {
                    holder.sidePanelTabState.intValue = MASK_TAB
                    holder.showLandscapeFxDrawerState.value = true
                }

                else -> {
                    holder.sidePanelTabState.intValue = MASK_TAB
                }
            }
        },
        onToggleTransformKeyframe = { channel, value, timeUs ->
            if (clipId.isNotEmpty()) {
                holder.timeline.toggleTransformKeyframe(
                    clipId,
                    channel,
                    timeUs,
                    value,
                    clipNode?.durationUs ?: 1_000_000L,
                )
            }
        },
        onSeekPlayhead = { holder.playheadUsState.longValue = it },
        clipDurationUs = clipNode?.durationUs ?: 1_000_000L,
        onFlipH = { if (clipId.isNotEmpty()) holder.timeline.toggleTransformFlip(clipId, true) },
        onFlipV = { if (clipId.isNotEmpty()) holder.timeline.toggleTransformFlip(clipId, false) },
        onCycleEdge = { if (clipId.isNotEmpty()) holder.timeline.cycleTransformEdgeMode(clipId) },
        onCommitOverrides = { committed ->
            handleOmniTrackpadCommit(holder, committed, effectiveNodeGraph, activeClipProvider)
        },
        onTransientOverridesChanged = {
            holder.renderViewState.value?.setTransientOverrides(holder.nodeGraph.transientMutationManager.snapshot())
        },
        onAxisLockChanged = { holder.previewAxisLockState.value = it },
        onTextInputOrModalActiveChange = { holder.precisionPillActiveState.value = it },
    )
}

@Composable
internal fun MaskInspectorHost(
    modifier: Modifier,
    holder: StudioStateHolder,
    effectiveNodeGraph: NodeGraph,
    activeClipProvider: () -> ScheduledClip?,
    layoutMode: StudioLayoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
) {
    val clipId = holder.selectedClipIdState.value ?: activeClipProvider()?.clipId ?: ""
    val comp = holder.timeline.demoState.activeComposition()
    val clipNode = comp.clips[clipId]
    val graph = clipNode?.nodeGraph ?: effectiveNodeGraph
    val polygonNode = graph.nodes.values.firstOrNull { it.schemaId == "kinetix.polygon" }
    val shape =
        (polygonNode?.inputs?.get("targetPolygonId") as? NodeInput.Literal)?.value?.let { comp.polygons[it] }
            ?: comp.polygons.values.firstOrNull()
    val mode = polygonNode?.modeId ?: "mask"
    val invert = (polygonNode?.params?.get("invert")?.value ?: 0f) >= 0.5f

    fun afterMaskCommit() {
        holder.renderViewState.value?.setPolygons(emptyMap())
        val updatedClip =
            holder.timeline.demoState
                .activeComposition()
                .clips[clipId]
        if (updatedClip != null && clipId == holder.selectedClipIdState.value) {
            syncNodeGraphFromClip(holder.nodeGraph, updatedClip.nodeGraph)
        }
    }
    MaskInspectorDeck(
        modifier = modifier,
        clipId = clipId,
        currentShape = shape,
        currentMode = mode,
        currentInvert = invert,
        onPreset = { preset, modeId, feather, inv ->
            if (clipId.isNotEmpty()) {
                holder.timeline.applyClipMaskPreset(clipId, preset, modeId, feather, inv)
                afterMaskCommit()
            }
        },
        onFeatherChange = { feather, commit ->
            val current = shape
            if (current != null) {
                if (commit) {
                    if (clipId.isNotEmpty()) {
                        holder.timeline.applyClipMaskPreset(clipId, current, mode, feather, invert)
                        afterMaskCommit()
                    }
                } else {
                    holder.renderViewState.value?.setPolygons(
                        mapOf(current.polygonId to current.copy(feather = feather.coerceAtLeast(0f))),
                    )
                }
            }
        },
        onOpacityChange = { opacity, commit ->
            val current = shape
            if (current != null && clipId.isNotEmpty()) {
                if (commit) {
                    holder.timeline.applyClipMaskPreset(
                        clipId,
                        current.copy(opacity = opacity.coerceIn(0f, 1f)),
                        mode,
                        current.feather,
                        invert,
                    )
                    afterMaskCommit()
                } else {
                    holder.renderViewState.value?.setPolygons(
                        mapOf(current.polygonId to current.copy(opacity = opacity.coerceIn(0f, 1f))),
                    )
                }
            }
        },
        onInvertToggle = { inv ->
            val current =
                shape ?: com.kinetix3d.model.ParametricPolygons
                    .ellipse("mask-1")
            if (clipId.isNotEmpty()) {
                holder.timeline.applyClipMaskPreset(clipId, current, mode, current.feather, inv)
                afterMaskCommit()
            }
        },
        onModeChange = { newMode ->
            val current =
                shape ?: com.kinetix3d.model.ParametricPolygons
                    .ellipse("mask-1")
            if (clipId.isNotEmpty()) {
                holder.timeline.applyClipMaskPreset(clipId, current, newMode, current.feather, invert)
                afterMaskCommit()
            }
        },
        onClearMask = {
            if (clipId.isNotEmpty()) {
                holder.timeline.clearClipMask(clipId)
                afterMaskCommit()
            }
        },
        onOpenPen = {
            holder.showLandscapeFxDrawerState.value = false
            holder.viewportOverlayModeState.value = ViewportOverlayMode.POLYGON_PEN
        },
    )
}

/**
 * TASK-012A: pure-JVM audio-reactive preset mutators plus the shared
 * corner-pin / keyer upserts used by AI tracking and Auto Cutout. Every
 * mutator upserts only its own schemaId node (idempotent multi-mutator
 * composition) and seeds [demoClipGraph] for empty graphs.
 */
object AudioReactivePresets {
    const val BASS_PULSE: String = "bass_pulse"
    const val BEAT_SHAKE: String = "beat_shake"
    const val HIGHS_GLOW: String = "highs_glow"

    val presetIds: List<String> = listOf(BASS_PULSE, BEAT_SHAKE, HIGHS_GLOW)

    fun expressionFor(presetId: String): String? =
        when (presetId) {
            BASS_PULSE -> "0.1 + audioBand(\"bass\") * 0.45"
            BEAT_SHAKE -> "wiggle(6, 0.04) * audioBand(\"bass\")"
            HIGHS_GLOW -> "0.2 + audioBand(\"high\") * 1.4"
            else -> null
        }

    fun applyPreset(
        graph: NodeGraph,
        presetId: String,
    ): NodeGraph =
        when (presetId) {
            BASS_PULSE -> {
                upsertOperator(
                    graph = graph,
                    schemaId = "kinetix.optics",
                    modeId = "barrel",
                    nodeId = "audio_preset_optics",
                    params = mapOf("strength" to ParamChannel.driven(expressionFor(BASS_PULSE).orEmpty())),
                )
            }

            BEAT_SHAKE -> {
                upsertOperator(
                    graph = graph,
                    schemaId = "kinetix.oscillate",
                    modeId = "oscillate",
                    nodeId = "audio_preset_oscillate",
                    params =
                        mapOf("amplitude" to ParamChannel.driven(expressionFor(BEAT_SHAKE).orEmpty())),
                )
            }

            HIGHS_GLOW -> {
                upsertOperator(
                    graph = graph,
                    schemaId = "kinetix.glow",
                    modeId = null,
                    nodeId = "audio_preset_glow",
                    params =
                        mapOf("intensity" to ParamChannel.driven(expressionFor(HIGHS_GLOW).orEmpty())),
                )
            }

            else -> {
                graph
            }
        }

    /** Point track: uniform dx/dy animated curves on every corner-pin channel. */
    fun upsertCornerPinTranslation(
        graph: NodeGraph,
        dxCurve: KeyframeCurve<Float>,
        dyCurve: KeyframeCurve<Float>,
    ): NodeGraph {
        val params = mutableMapOf<String, ParamChannel>()
        for (key in listOf("topLeft", "topRight", "bottomRight", "bottomLeft")) {
            params[key] = ParamChannel.animated(dxCurve)
            params["$key.y"] = ParamChannel.animated(dyCurve)
        }
        return upsertOperator(
            graph = graph,
            schemaId = "kinetix.corner-pin",
            modeId = "corner_pin",
            nodeId = "ai-corner-pin",
            params = params,
        )
    }

    /** Planar track: eight baked corner-pin curves onto their GL channels. */
    fun upsertCornerPinPlanar(
        graph: NodeGraph,
        curves: CornerPinCurves,
    ): NodeGraph =
        upsertOperator(
            graph = graph,
            schemaId = "kinetix.corner-pin",
            modeId = "corner_pin",
            nodeId = "ai-corner-pin",
            params =
                mapOf(
                    "topLeft" to ParamChannel.animated(curves.tlX),
                    "topLeft.y" to ParamChannel.animated(curves.tlY),
                    "topRight" to ParamChannel.animated(curves.trX),
                    "topRight.y" to ParamChannel.animated(curves.trY),
                    "bottomRight" to ParamChannel.animated(curves.brX),
                    "bottomRight.y" to ParamChannel.animated(curves.brY),
                    "bottomLeft" to ParamChannel.animated(curves.blX),
                    "bottomLeft.y" to ParamChannel.animated(curves.blY),
                ),
        )

    /** Auto Cutout: keyer with matte sidecar input and zero tolerance/despill. */
    fun upsertKeyerMatte(
        graph: NodeGraph,
        mattePath: String,
    ): NodeGraph =
        upsertOperator(
            graph = graph,
            schemaId = "kinetix.keyer",
            modeId = null,
            nodeId = "ai-keyer-matte",
            params =
                mapOf(
                    "tolerance" to ParamChannel.constant(0f),
                    "despill" to ParamChannel.constant(0f),
                ),
            inputs = mapOf("mattePath" to NodeInput.Literal(mattePath)),
        )

    /**
     * Generic schema upsert: updates the existing node for [schemaId] in
     * place, or auto-splices a new one before GROUP_OUTPUT. Unrelated nodes,
     * params and inputs are never clobbered.
     */
    fun upsertOperator(
        graph: NodeGraph,
        schemaId: String,
        modeId: String?,
        nodeId: String,
        params: Map<String, ParamChannel>,
        inputs: Map<String, NodeInput> = emptyMap(),
    ): NodeGraph {
        val safeGraph = if (graph.nodes.containsKey(graph.outputNodeId)) graph else demoClipGraph()
        val existing = safeGraph.nodes.values.firstOrNull { it.schemaId == schemaId }
        if (existing != null) {
            var mergedParams = existing.params
            params.forEach { (key, channel) -> mergedParams = mergedParams.putting(key, channel) }
            var mergedInputs = existing.inputs
            inputs.forEach { (key, input) -> mergedInputs = mergedInputs.putting(key, input) }
            val updated =
                existing.copy(
                    params = mergedParams,
                    inputs = mergedInputs,
                    modeId = modeId ?: existing.modeId,
                )
            return safeGraph.copy(nodes = safeGraph.nodes.putting(existing.nodeId, updated))
        }
        val spliced =
            NodeGraphTopologyHelper.insertOperatorAutoSplice(
                graph = safeGraph,
                schemaId = schemaId,
                modeId = modeId,
                newNodeId = nodeId,
            )
        val created = spliced.nodes[nodeId] ?: return safeGraph
        var mergedParams = created.params
        params.forEach { (key, channel) -> mergedParams = mergedParams.putting(key, channel) }
        var mergedInputs = created.inputs
        inputs.forEach { (key, input) -> mergedInputs = mergedInputs.putting(key, input) }
        val updated =
            created.copy(
                params = mergedParams,
                inputs = mergedInputs,
                modeId = modeId ?: created.modeId,
            )
        return spliced.copy(nodes = spliced.nodes.putting(nodeId, updated))
    }
}

/** Seeds [demoClipGraph] only for empty / output-less clip graphs. */
internal fun seededClipGraph(graph: NodeGraph): NodeGraph =
    if (graph.nodes.isEmpty() || !graph.nodes.containsKey(graph.outputNodeId)) {
        demoClipGraph()
    } else {
        graph
    }

/** Resolves the AI target clip (selected video clip, else first video clip). */
internal fun resolveAiTargetClipId(holder: StudioStateHolder): String? {
    val clips =
        holder.timeline.demoState
            .activeComposition()
            .clips
    val selected = holder.selectedClipIdState.value?.let { clips[it] }
    if (selected != null && selected.payload !is AudioClipPayload) return selected.clipId
    return clips.values.firstOrNull { it.payload !is AudioClipPayload }?.clipId
}

private fun aiSourcePathForClip(
    holder: StudioStateHolder,
    clipId: String,
): String? {
    val clip =
        holder.timeline.demoState
            .activeComposition()
            .clips[clipId] ?: return null
    return clip.assetId?.let {
        holder.timeline.demoState.mediaPool[it]
            ?.uri
    }
        ?: holder.mediaImport.activeMediaPathState.value
}

/**
 * TASK-012A: shared motion-tracking job (point / planar) on the root media
 * scope. Samples luma on IO, tracks on Default, and commits onto a freshly
 * re-read clip graph on Main — concurrent edits are never overwritten and a
 * deleted target clip skips the mutation cleanly.
 */
internal fun launchMotionTracking(
    holder: StudioStateHolder,
    context: Context,
    targetClipId: String,
    mode: String,
) {
    val sourcePath = aiSourcePathForClip(holder, targetClipId)
    if (sourcePath.isNullOrBlank()) {
        holder.trackingStatusMessageState.value = "Select a video clip first"
        holder.postStatusBanner("Select a video clip first")
        return
    }
    val clipAtLaunch =
        holder.timeline.demoState
            .activeComposition()
            .clips[targetClipId] ?: return
    val compWidth = holder.timeline.demoState.settings.width
    val compHeight = holder.timeline.demoState.settings.height
    val sampleStartUs = clipAtLaunch.sourceInUs
    val sampleEndUs =
        if (clipAtLaunch.sourceOutUs > clipAtLaunch.sourceInUs) {
            clipAtLaunch.sourceOutUs
        } else {
            clipAtLaunch.sourceInUs + clipAtLaunch.durationUs
        }
    lateinit var currentJob: Job
    currentJob =
        holder.mediaImport.scope.launch(start = CoroutineStart.LAZY) {
            holder.isTrackingMotionState.value = true
            holder.trackingProgressState.floatValue = 0f
            holder.trackingStatusMessageState.value = "Tracking motion\u2026"
            try {
                val frames = mutableListOf<LumaFrameBuffer>()
                val times = mutableListOf<Long>()
                withContext(Dispatchers.IO) {
                    VideoFrameSampler().sampleLumaSequence(
                        context = context.applicationContext,
                        sourcePath = sourcePath,
                        startUs = sampleStartUs,
                        endUs = sampleEndUs.coerceAtLeast(sampleStartUs),
                        maxFrames = 45,
                    ) { timeUs, frame, index, total ->
                        frames += frame
                        times += timeUs
                        holder.trackingProgressState.floatValue =
                            if (total > 0) (index + 1).toFloat() / total.toFloat() else 0f
                    }
                }
                if (frames.size < 2) {
                    withContext(Dispatchers.Main) {
                        holder.trackingStatusMessageState.value =
                            "Unable to decode enough video frames for tracking"
                        holder.postStatusBanner("Unable to decode enough video frames for tracking")
                    }
                    return@launch
                }
                val baked =
                    withContext(Dispatchers.Default) {
                        if (mode == "planar") {
                            val tracker = PlanarHomographyTracker()
                            val quad = PlanarQuad(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)
                            val tracked = tracker.trackSequence(frames.toList(), quad, times.toList())
                            val samples =
                                listOf(
                                    PlanarTrackSample(
                                        timeUs = times.first(),
                                        quad = quad,
                                        homography3x3 = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f),
                                        confidence = 1f,
                                    ),
                                ) + tracked
                            val curves = tracker.bakeCornerPinCurves(samples, compWidth, compHeight)
                            Pair<Int, (NodeGraph) -> NodeGraph>(curves.tlX.keyframes.size) { base ->
                                AudioReactivePresets.upsertCornerPinPlanar(base, curves)
                            }
                        } else {
                            val tracker = PyramidalLkOpticalFlowTracker()
                            val track =
                                tracker.trackSequence(
                                    frames.toList(),
                                    TrackPoint(0.5f, 0.5f),
                                    times.toList(),
                                )
                            val curves =
                                tracker.bakeCornerPinTranslationCurves(track, compWidth, compHeight)
                            Pair<Int, (NodeGraph) -> NodeGraph>(curves.first.keyframes.size) { base ->
                                AudioReactivePresets.upsertCornerPinTranslation(
                                    base,
                                    curves.first,
                                    curves.second,
                                )
                            }
                        }
                    }
                withContext(Dispatchers.Main) {
                    val liveClip =
                        holder.timeline.demoState
                            .activeComposition()
                            .clips[targetClipId]
                            ?: return@withContext
                    val freshBase = seededClipGraph(liveClip.nodeGraph)
                    holder.commitClipNodeGraph(
                        clipId = targetClipId,
                        baseGraph = freshBase,
                        label = if (mode == "planar") "motion track planar" else "motion track point",
                    ) { base ->
                        baked.second(base)
                    }
                    holder.trackingStatusMessageState.value = "Motion tracked"
                    holder.postStatusBanner("Motion tracked")
                    runCatching {
                        Log.i(
                            "KinetixWorkflow",
                            "event=motion_track mode=$mode keyframes=${baked.first}",
                        )
                    }
                }
            } catch (ce: CancellationException) {
                if (holder.motionTrackJob === currentJob) {
                    holder.trackingStatusMessageState.value = "Tracking cancelled"
                }
                throw ce
            } finally {
                if (holder.motionTrackJob === currentJob) {
                    holder.isTrackingMotionState.value = false
                    holder.trackingProgressState.floatValue = 0f
                    holder.motionTrackJob = null
                }
            }
        }
    holder.motionTrackJob = currentJob
    currentJob.start()
}

/**
 * TASK-012A: shared Auto Cutout job on the root media scope. Decodes one RGB
 * frame on IO, estimates the matte off-main, writes the .kmat sidecar
 * atomically on IO, then upserts kinetix.keyer onto a fresh clip graph.
 * Prior .kmat files are retained (undo snapshots may reference them); only
 * unreferenced mattes are swept on project load/restore elsewhere.
 */
internal fun launchAutoCutout(
    holder: StudioStateHolder,
    context: Context,
    targetClipId: String,
    platformApi: PlatformApi?,
) {
    val sourcePath = aiSourcePathForClip(holder, targetClipId)
    if (sourcePath.isNullOrBlank()) {
        holder.matteStatusMessageState.value = "Select a video clip first"
        holder.postStatusBanner("Select a video clip first")
        return
    }
    val clipAtLaunch =
        holder.timeline.demoState
            .activeComposition()
            .clips[targetClipId] ?: return
    val sampleTimeUs =
        clipAtLaunch.sourceInUs + (clipAtLaunch.durationUs / 2L).coerceIn(0L, 1_000_000L)
    lateinit var currentJob: Job
    currentJob =
        holder.mediaImport.scope.launch(start = CoroutineStart.LAZY) {
            holder.isGeneratingMatteState.value = true
            holder.matteStatusMessageState.value = "Generating cutout\u2026"
            try {
                val frame =
                    withContext(Dispatchers.IO) {
                        VideoFrameSampler().sampleRgbFrame(
                            context = context.applicationContext,
                            sourcePath = sourcePath,
                            timeUs = sampleTimeUs,
                        )
                    }
                if (frame == null) {
                    withContext(Dispatchers.Main) {
                        holder.matteStatusMessageState.value = "Unable to decode video frame for cutout"
                        holder.postStatusBanner("Unable to decode video frame for cutout")
                    }
                    return@launch
                }
                val result =
                    withContext(Dispatchers.Default) {
                        AiBackendBridge(platformApi?.npuAiInference).estimateSubjectMatte(frame)
                    }
                if (result.foregroundCoverage == 0f) {
                    withContext(Dispatchers.Main) {
                        holder.matteStatusMessageState.value = "No distinct foreground subject detected"
                        holder.postStatusBanner("No distinct foreground subject detected")
                    }
                    return@launch
                }
                val mattePath =
                    withContext(Dispatchers.IO) {
                        val encoded =
                            KmatMatteCodec.encode(result.width, result.height, result.alphaBytes)
                        val sha8 =
                            MessageDigest
                                .getInstance("SHA-256")
                                .digest(encoded)
                                .joinToString("") { "%02x".format(it) }
                                .take(8)
                        val safeClipId = targetClipId.replace(Regex("[^A-Za-z0-9_-]"), "_")
                        val dir = File(context.applicationContext.filesDir, "mattes")
                        dir.mkdirs()
                        val destFile = File(dir, "${safeClipId}_$sha8.kmat")
                        val tmpFile = File(dir, "${safeClipId}_$sha8.kmat.tmp")
                        tmpFile.writeBytes(encoded)
                        if (destFile.isFile) destFile.delete()
                        if (!tmpFile.renameTo(destFile)) {
                            tmpFile.copyTo(destFile, overwrite = true)
                            tmpFile.delete()
                        }
                        destFile.absolutePath
                    }
                withContext(Dispatchers.Main) {
                    val liveClip =
                        holder.timeline.demoState
                            .activeComposition()
                            .clips[targetClipId]
                            ?: return@withContext
                    val freshBase = seededClipGraph(liveClip.nodeGraph)
                    holder.commitClipNodeGraph(
                        clipId = targetClipId,
                        baseGraph = freshBase,
                        label = "subject matte",
                    ) { base ->
                        AudioReactivePresets.upsertKeyerMatte(base, mattePath)
                    }
                    holder.activeMattePathState.value = mattePath
                    holder.matteStatusMessageState.value = "Subject cutout ready"
                    holder.postStatusBanner("Subject cutout ready")
                    runCatching {
                        Log.i(
                            "KinetixWorkflow",
                            "event=subject_matte coverage=${result.foregroundCoverage} " +
                                "backend=${result.backendUsed}",
                        )
                    }
                }
            } catch (ce: CancellationException) {
                if (holder.matteGenJob === currentJob) {
                    holder.matteStatusMessageState.value = "Cutout cancelled"
                }
                throw ce
            } finally {
                if (holder.matteGenJob === currentJob) {
                    holder.isGeneratingMatteState.value = false
                    holder.matteGenJob = null
                }
            }
        }
    holder.matteGenJob = currentJob
    currentJob.start()
}

@Composable
private fun TimingChip(
    label: String,
    active: Boolean,
    contentDescription: String,
    stateDescription: String,
    onClick: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    Box(
        modifier =
            Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                .background(
                    if (active) colors.accentPrimary else colors.surfaceElevated,
                    RoundedCornerShape(StudioShapeTokens.radiusSm),
                ).clickable(role = Role.Button, onClick = onClick)
                .semantics {
                    this.contentDescription = contentDescription
                    selected = active
                    this.stateDescription = stateDescription
                }.padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (active) {
                Icon(
                    imageVector = StudioIcons.Check,
                    contentDescription = null,
                    tint = colors.onAccent,
                    modifier = Modifier.size(12.dp),
                )
            }
            Text(
                text = label,
                color = if (active) colors.onAccent else colors.inkPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                softWrap = true,
            )
        }
    }
}

@Composable
internal fun StudioSidePanel(
    modifier: Modifier,
    showDeckTabs: Boolean,
    compactFxTabs: Boolean = false,
    holder: StudioStateHolder,
    layoutMode: StudioLayoutMode,
    deviceProfile: DeviceCapabilityProfile?,
    renderGuard: DirtyRenderLock.Inspection?,
    exportStateFlow: StateFlow<ExportState>,
    minTouchTarget: Dp,
    activeClipProvider: () -> ScheduledClip?,
    rangeStartUs: Long,
    rangeEndUs: Long,
    rangeDurationUs: Long,
    originalSourcePathProvider: () -> String?,
    activeSourcePathProvider: () -> String?,
    overlaySourcePathProvider: () -> String?,
    overlayClipProvider: () -> TimelineClipUi?,
    effectiveNodeGraph: NodeGraph = holder.nodeGraph.nodeStudioGraphState.value ?: demoClipGraph(),
    // TASK-008C §4.1: defaulted permission plumbing (100% source-compatible).
    permissionGuideState: State<PermissionGuideState>? = null,
    permissionSnapshotState: State<PermissionSnapshot>? = null,
    onAllowPermission: (PermissionKind) -> Unit = {},
    onOpenAppSettings: () -> Unit = {},
    onDismissPermissionGuide: (PermissionKind, Boolean) -> Unit = { _, _ -> },
    onRequestPermission: (PermissionKind) -> Unit = {},
    beatDetectionScope: CoroutineScope? = null,
    platformApi: PlatformApi? = null,
    onExportWithFlush: ((ExportRequest) -> Unit)? = null,
    timingCardExpandedState: MutableState<Boolean>? = null,
) {
    val colors = LocalKinetixColors.current
    val timeline = holder.timeline
    val nodeGraph = holder.nodeGraph
    val export = holder.export
    val media = holder.mediaImport
    val renderView = holder.renderViewState.value
    val selectedEffects = nodeGraph.selectedEffectsState.value
    val isTier3 = deviceProfile?.tier == HardwareTier.TIER_3
    val stage3dInitial =
        remember(effectiveNodeGraph) { Stage3DAndParticlesGraphBinding.readStage3DState(effectiveNodeGraph) }
    val particles3dInitial =
        remember(effectiveNodeGraph) { Stage3DAndParticlesGraphBinding.readParticles3DState(effectiveNodeGraph) }
    // Bidirectional tabIds mapping: MASK_TAB=6 and AUDIO_TAB=7 never alias TRACKPAD_TAB=4.
    val tabSpec = resolveSidePanelTabs(showDeckTabs)
    val (selectedTabIndex, effectiveTab) =
        resolveEffectiveSidePanelTab(holder.sidePanelTabState.intValue, showDeckTabs)
    // Snapshot providers for export dispatch (installed here, flushed in ExportCoordinator).
    val snapshotContext = LocalContext.current
    SideEffect {
        export.snapshotContextProvider = { snapshotContext }
        export.snapshotProjectProvider = { holder.timeline.demoState }
    }
    Column(
        modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (layoutMode == StudioLayoutMode.COMPACT_LANDSCAPE) {
            // PHONE_LANDSCAPE: 2 rows of 4 tabs need 194.dp > the 168.dp usable width at the
            // 180.dp sash clamp and ~116.dp of vertical height. A single intrinsic-width row of
            // FX | Pad/Trackpad | Mask fits in ~152.dp at 1.3x font scale.
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val compactTrackpadLabel =
                    if (LocalDensity.current.fontScale >= 1.3f || maxWidth < 210.dp) "Pad" else "Trackpad"
                val subsetTabIds = listOf(0, TRACKPAD_TAB, MASK_TAB)
                val subsetTitles = listOf("FX", compactTrackpadLabel, "Mask")
                val currentTab = holder.sidePanelTabState.intValue
                // Auto-coerce non-subset tabs (Media/Export/Device/Audio) cleanly to FX; a
                // CURVE_TAB deep-link from "Pane menu" -> Curve Editor is preserved.
                if (currentTab !in subsetTabIds && currentTab != CURVE_TAB) {
                    SideEffect { holder.sidePanelTabState.intValue = 0 }
                }
                ObsidianSegmentedBar(
                    items = subsetTitles,
                    selectedIndex = subsetTabIds.indexOf(currentTab),
                    onSelect = { idx -> holder.sidePanelTabState.intValue = subsetTabIds[idx] },
                    minTouchTarget = minTouchTarget.coerceAtLeast(36.dp),
                    modifier = Modifier.fillMaxWidth(),
                    equalWeight = false,
                    itemContentDescriptions = listOf(null, "Trackpad", null),
                )
            }
        } else if (compactFxTabs) {
            // TASK-012D: INSPECTOR_FX BSP pane renders one compact 3-tab bar
            // (FX & Color | Trackpad | Mask), reclaiming ~68.dp above the fold.
            val compactSpec = resolveCompactFxSidePanelTabs()
            val currentTab = holder.sidePanelTabState.intValue
            ObsidianSegmentedBar(
                items = compactSpec.tabTitles,
                selectedIndex = compactSpec.tabIds.indexOf(currentTab),
                onSelect = { idx -> holder.sidePanelTabState.intValue = compactSpec.tabIds[idx] },
                minTouchTarget = minTouchTarget.coerceAtLeast(36.dp),
                modifier = Modifier.fillMaxWidth(),
                equalWeight = true,
                itemContentDescriptions = listOf("FX & Color", "Trackpad", "Mask"),
            )
        } else {
            // 8 deck tabs in a ~280.dp rail overflow a single scrollable row (last tab
            // clipped at the edge); two equal-weight rows of 4 keep every label visible.
            val tabRows =
                if (tabSpec.tabTitles.size > 5) {
                    tabSpec.tabTitles.chunked(4)
                } else {
                    listOf(tabSpec.tabTitles)
                }
            tabRows.forEachIndexed { rowIndex, rowTitles ->
                val rowStart = rowIndex * 4
                ObsidianSegmentedBar(
                    items = rowTitles,
                    selectedIndex =
                        if (selectedTabIndex in rowStart until rowStart + rowTitles.size) {
                            selectedTabIndex - rowStart
                        } else {
                            -1
                        },
                    onSelect = { idx -> holder.sidePanelTabState.intValue = tabSpec.tabIds[rowStart + idx] },
                    minTouchTarget = minTouchTarget.coerceAtLeast(44.dp),
                    modifier = Modifier.fillMaxWidth(),
                    equalWeight = true,
                )
            }
        }
        if (usesOuterSidePanelScroll(effectiveTab)) {
            // .verticalScroll applied inside ONLY tabs 0..3 (FX, Media, Export, Device)
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (effectiveTab) {
                    0 -> {
                        val fxClipId =
                            resolveFxTargetClipId(
                                holder.timeline.demoState,
                                holder.selectedClipIdState.value,
                                activeClipProvider(),
                            )
                        val fxClip =
                            fxClipId?.let {
                                holder.timeline.demoState
                                    .activeComposition()
                                    .clips[it]
                            }
                        val fxTextSource = (fxClip?.payload as? TextClipPayload)?.textSource
                        if (fxTextSource != null && fxClipId != null) {
                            TextInspectorPanel(holder, fxClipId, fxTextSource)
                        }
                        ClipFxStackPanel(
                            holder = holder,
                            effectiveNodeGraph = effectiveNodeGraph,
                            activeClipProvider = activeClipProvider,
                            textInspectorMounted = fxTextSource != null,
                            onAddEffectClick = { holder.showOperatorSearchState.value = true },
                        )
                        // Phase 6D: 3D stage + physics inspectors (host already scrolls).
                        // FIX-004: live preview upserts the node once (no undo entry)
                        // and pushes transient overrides; release commits exactly one
                        // undo + persist entry via updateClipNodeGraph.
                        Stage3DInspectorPanel(
                            initial = stage3dInitial,
                            layoutMode = layoutMode,
                            isTier3 = isTier3,
                            onStateChange = { next ->
                                val working =
                                    if (effectiveNodeGraph.nodes.values.none {
                                            it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID
                                        }
                                    ) {
                                        val upserted =
                                            Stage3DAndParticlesGraphBinding.upsertStage3DNode(
                                                effectiveNodeGraph,
                                                next,
                                                isTier3,
                                            )
                                        nodeGraph.mutateGraph(effectiveNodeGraph) { upserted }
                                        upserted
                                    } else {
                                        effectiveNodeGraph
                                    }
                                val nodeId = Stage3DAndParticlesGraphBinding.findStage3DNodeId(working)
                                nodeGraph.transientMutationManager.setBatch(
                                    Stage3DAndParticlesGraphBinding.buildStage3DOverrides(nodeId, next, isTier3),
                                )
                                holder.renderViewState.value?.setTransientOverrides(
                                    nodeGraph.transientMutationManager.snapshot(),
                                )
                            },
                            onStateCommit = { next ->
                                val updated =
                                    Stage3DAndParticlesGraphBinding.upsertStage3DNode(
                                        effectiveNodeGraph,
                                        next,
                                        isTier3,
                                    )
                                nodeGraph.mutateGraph(effectiveNodeGraph) { updated }
                                resolveFxTargetClipId(
                                    holder.timeline.demoState,
                                    holder.selectedClipIdState.value,
                                    activeClipProvider(),
                                )?.let { clipId ->
                                    holder.timeline.updateClipNodeGraph(clipId, updated, "stage3d saved")
                                }
                                nodeGraph.transientMutationManager.clearAll()
                                holder.renderViewState.value?.setTransientOverrides(TransientOverrideMap.EMPTY)
                            },
                            onImportGlb = { media.launchGlbImport() },
                            onRemoveGlb =
                                if (Stage3DAndParticlesGraphBinding.readStage3DModelUri(effectiveNodeGraph) != null) {
                                    {
                                        val targetClipId =
                                            resolveFxTargetClipId(
                                                holder.timeline.demoState,
                                                holder.selectedClipIdState.value,
                                                activeClipProvider(),
                                            )
                                        holder.commitClipNodeGraph(
                                            clipId = targetClipId,
                                            baseGraph = effectiveNodeGraph,
                                            label = "stage3d glb removed",
                                        ) { base ->
                                            Stage3DAndParticlesGraphBinding.setStage3DModelUri(
                                                base,
                                                null,
                                                isTier3,
                                            )
                                        }
                                        media.importedGlbUriState.value = null
                                        media.glbErrorState.value = null
                                    }
                                } else {
                                    null
                                },
                            glbError = media.glbErrorState.value,
                            loadedModelName =
                                Stage3DAndParticlesGraphBinding.readStage3DModelUri(effectiveNodeGraph)?.let { uri ->
                                    holder.timeline.demoState.mediaPool.values
                                        .firstOrNull { it.uri == uri }
                                        ?.name
                                        ?.takeIf { it.isNotBlank() }
                                        ?: File(uri).name
                                },
                            onDismissGlbError = { media.glbErrorState.value = null },
                            onKeyCamera = {
                                val stage3dNodeId =
                                    effectiveNodeGraph.nodes.values
                                        .firstOrNull { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID }
                                        ?.nodeId
                                val overrides = nodeGraph.transientMutationManager.snapshot()

                                fun liveOverride(
                                    key: String,
                                    fallback: Float,
                                ): Float =
                                    stage3dNodeId?.let { overrides[OverrideKey(it, key)] }
                                        ?: overrides[OverrideKey("stage3d-preview", key)]
                                        ?: fallback
                                val stageState = Stage3DAndParticlesGraphBinding.readStage3DState(effectiveNodeGraph)
                                val updated =
                                    Stage3DAndParticlesGraphBinding.addStage3DCameraKeyframe(
                                        graph = effectiveNodeGraph,
                                        ptsUs = holder.playheadUsState.longValue,
                                        orbitYawDeg = liveOverride("orbitYaw", 0f),
                                        orbitPitchDeg = liveOverride("orbitPitch", 0f),
                                        dolly = liveOverride("dolly", 1f),
                                        fovDeg = liveOverride("fov", stageState.fovDeg),
                                    )
                                nodeGraph.mutateGraph(effectiveNodeGraph) { updated }
                                resolveFxTargetClipId(
                                    holder.timeline.demoState,
                                    holder.selectedClipIdState.value,
                                    activeClipProvider(),
                                )?.let { clipId ->
                                    holder.timeline.updateClipNodeGraph(clipId, updated, "camera keyframed")
                                }
                                listOfNotNull(stage3dNodeId, "stage3d-preview").forEach { id ->
                                    listOf("orbitYaw", "orbitPitch", "dolly", "fov").forEach { key ->
                                        nodeGraph.transientMutationManager.clear(OverrideKey(id, key))
                                    }
                                }
                                holder.renderViewState.value?.setTransientOverrides(
                                    nodeGraph.transientMutationManager.snapshot(),
                                )
                            },
                            hasCameraKeyframes =
                                effectiveNodeGraph.nodes.values
                                    .firstOrNull { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID }
                                    ?.params
                                    ?.let { p ->
                                        listOf("orbitYaw", "orbitPitch", "dolly", "fov")
                                            .any { k -> p[k]?.curve?.keyframes?.isNotEmpty() == true }
                                    } == true,
                        )
                        ColorLookRow(
                            activeLook = detectActiveColorLookPreset(effectiveNodeGraph),
                            onSelect = { spec ->
                                val clipId =
                                    resolveFxTargetClipId(
                                        holder.timeline.demoState,
                                        holder.selectedClipIdState.value,
                                        activeClipProvider(),
                                    )
                                holder.commitClipNodeGraph(
                                    clipId = clipId,
                                    baseGraph = effectiveNodeGraph,
                                    label = "color look: ${spec.label}",
                                ) { base -> applyColorLook(base, spec) }
                            },
                            onUndo = { holder.timeline.undo() },
                        )
                        AiTrackingCutoutCard(
                            holder = holder,
                            fxClipId = fxClipId,
                            platformApi = platformApi,
                        )
                        AudioReactiveCard(
                            holder = holder,
                            fxClipId = fxClipId,
                            beatDetectionScope = beatDetectionScope,
                            showDetectBeatsCta = true,
                        )
                        val timingCardExpanded = timingCardExpandedState ?: remember { mutableStateOf(false) }
                        val timingCompNow = holder.timeline.demoState.activeComposition()
                        val timingTargetClipId =
                            resolveFxTargetClipId(
                                holder.timeline.demoState,
                                holder.selectedClipIdState.value,
                                activeClipProvider(),
                            ) ?: timingCompNow.clips.values
                                .firstOrNull { it.payload !is AudioClipPayload }
                                ?.clipId
                        val timingTargetClip = timingTargetClipId?.let { timingCompNow.clips[it] }
                        val timingIsFreeze = timingTargetClip?.let { it.sourceOutUs <= it.sourceInUs } == true
                        val timingAdjacentPair =
                            timingCompNow.tracks
                                .firstOrNull { it.type == TrackType.VIDEO }
                                ?.let { track ->
                                    timingCompNow.clips.values
                                        .filter { it.trackId == track.trackId && it.payload !is AudioClipPayload }
                                        .sortedBy { it.timelineInUs }
                                }?.zipWithNext()
                                ?.firstOrNull {
                                    kotlin.math.abs(it.second.timelineInUs - it.first.timelineOutUs) <= 50_000L
                                }
                        val timingTransition =
                            timingCompNow.transitions.firstOrNull {
                                it.outgoingClipId == timingTargetClipId || it.incomingClipId == timingTargetClipId
                            }
                        val timingTransitionName =
                            timingTransition?.let { tr ->
                                BuiltInTransitions.all.firstOrNull { it.graph == tr.nodeGraph }?.name ?: "Transition"
                            } ?: "None"
                        val timingSummary =
                            "${if (timingTargetClip?.reversed == true) "REV" else "Normal"} · $timingTransitionName"
                        StudioCard {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .studioSurfaceClickable(
                                            shape = RoundedCornerShape(StudioShapeTokens.radiusSm),
                                            minTouchH = 48.dp,
                                            role = Role.Button,
                                        ) {
                                            timingCardExpanded.value = !timingCardExpanded.value
                                        }.semantics {
                                            contentDescription = "Clip timing and transition: $timingSummary"
                                            stateDescription =
                                                if (timingCardExpanded.value) "Expanded" else "Collapsed"
                                        },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "Clip Timing & Transition: $timingSummary",
                                    color = colors.inkPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(
                                    imageVector = StudioIcons.ChevronDown,
                                    contentDescription = null,
                                    tint = colors.accentPrimary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            if (timingCardExpanded.value) {
                                if (timingTargetClipId == null) {
                                    Text(
                                        text = "Import or select a video clip to configure timing & transitions",
                                        color = colors.inkSecondary,
                                        fontSize = 11.sp,
                                        maxLines = 3,
                                    )
                                }
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    TimingChip(
                                        label = "Reverse",
                                        active = timingTargetClip?.reversed == true,
                                        contentDescription = "Reverse clip playback",
                                        stateDescription = if (timingTargetClip?.reversed == true) "On" else "Off",
                                        onClick = {
                                            val clipId = timingTargetClipId
                                            if (clipId == null) {
                                                holder.postStatusBanner("Select a video clip first")
                                            } else {
                                                holder.timeline.toggleReverseClip(clipId)
                                            }
                                        },
                                    )
                                    TimingChip(
                                        label = "Freeze Frame",
                                        active = timingIsFreeze,
                                        contentDescription = "Insert freeze frame",
                                        stateDescription = if (timingIsFreeze) "Active freeze frame" else "Ready",
                                        onClick = {
                                            val clipId = timingTargetClipId
                                            if (clipId == null) {
                                                holder.postStatusBanner("Select a video clip first")
                                            } else {
                                                holder.timeline.insertFreezeFrame(
                                                    clipId,
                                                    holder.playheadUsState.longValue,
                                                )
                                            }
                                        },
                                    )
                                }
                                if (timingAdjacentPair == null) {
                                    Text(
                                        text = "Place two adjacent video clips to add a transition",
                                        color = colors.inkSecondary,
                                        fontSize = 11.sp,
                                        maxLines = 3,
                                    )
                                }
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    BuiltInTransitions.all.forEach { preset ->
                                        val pairSel = timingAdjacentPair
                                        val isSelected =
                                            pairSel != null &&
                                                timingTransition?.outgoingClipId == pairSel.first.clipId &&
                                                timingTransition?.incomingClipId == pairSel.second.clipId &&
                                                timingTransition?.nodeGraph == preset.graph
                                        TimingChip(
                                            label = preset.name,
                                            active = isSelected,
                                            contentDescription = "Transition: ${preset.name}",
                                            stateDescription = if (isSelected) "Selected" else "Not selected",
                                            onClick = {
                                                val pair = timingAdjacentPair
                                                if (pair == null) {
                                                    holder.postStatusBanner(
                                                        "Place two adjacent video clips to add a transition",
                                                    )
                                                } else {
                                                    holder.timeline.applyCutTransition(
                                                        pair.first.clipId,
                                                        pair.second.clipId,
                                                        preset,
                                                    )
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                        Particles3DPhysicsPanel(
                            initial = particles3dInitial,
                            layoutMode = layoutMode,
                            isTier3 = isTier3,
                            onStateChange = { next ->
                                val working =
                                    if (effectiveNodeGraph.nodes.values.none {
                                            it.schemaId == Stage3DAndSimSchemas.PARTICLES3D_ID
                                        }
                                    ) {
                                        val upserted =
                                            Stage3DAndParticlesGraphBinding.upsertParticles3DNode(
                                                effectiveNodeGraph,
                                                next,
                                                isTier3,
                                            )
                                        nodeGraph.mutateGraph(effectiveNodeGraph) { upserted }
                                        upserted
                                    } else {
                                        effectiveNodeGraph
                                    }
                                val nodeId = Stage3DAndParticlesGraphBinding.findParticles3DNodeId(working)
                                nodeGraph.transientMutationManager.setBatch(
                                    Stage3DAndParticlesGraphBinding.buildParticles3DOverrides(nodeId, next, isTier3),
                                )
                                holder.renderViewState.value?.setTransientOverrides(
                                    nodeGraph.transientMutationManager.snapshot(),
                                )
                            },
                            onStateCommit = { next ->
                                val updated =
                                    Stage3DAndParticlesGraphBinding.upsertParticles3DNode(
                                        effectiveNodeGraph,
                                        next,
                                        isTier3,
                                    )
                                nodeGraph.mutateGraph(effectiveNodeGraph) { updated }
                                resolveFxTargetClipId(
                                    holder.timeline.demoState,
                                    holder.selectedClipIdState.value,
                                    activeClipProvider(),
                                )?.let { clipId ->
                                    holder.timeline.updateClipNodeGraph(clipId, updated, "particles3d saved")
                                }
                                nodeGraph.transientMutationManager.clearAll()
                                holder.renderViewState.value?.setTransientOverrides(TransientOverrideMap.EMPTY)
                            },
                        )
                    }

                    AUDIO_TAB -> {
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
                                    audioMixerUpdateTrack(
                                        holder.timeline.demoState,
                                        trackId,
                                    ) { it.copy(isMuted = muted) },
                                )
                            },
                            onTrackSoloChange = { trackId, solo ->
                                holder.timeline.applyEdit(
                                    audioMixerUpdateTrack(
                                        holder.timeline.demoState,
                                        trackId,
                                    ) { it.copy(isSolo = solo) },
                                )
                            },
                            onTrackBusChange = { trackId, bus ->
                                holder.timeline.applyEdit(
                                    audioMixerUpdateTrack(
                                        holder.timeline.demoState,
                                        trackId,
                                    ) { it.copy(audioBus = bus) },
                                )
                            },
                            onClipAudioChange = { clipId, spec ->
                                holder.timeline.applyEdit(
                                    audioMixerUpdateClipAudio(holder.timeline.demoState, clipId, spec),
                                )
                            },
                            onMasterChange = { bus ->
                                holder.timeline.applyEdit(
                                    audioMixerUpdateMaster(holder.timeline.demoState, bus),
                                )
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

                    1 -> {
                        MediaPoolPanel(
                            assets =
                                timeline.demoState.mediaPool.values
                                    .toList(),
                        )
                        TextButton(onClick = { media.launchImport() }) { Text("Import") }
                        TextButton(onClick = { holder.showMediaState.value = true }) { Text("Open Media Pool") }
                        TextButton(
                            onClick = {
                                TextClipFactory.appendTextClip(holder, holder.playheadUsState.longValue)
                            },
                        ) { Text("+ Add Text Clip") }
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

                    2 -> {
                        ExportSettingsPanel(minTouchTarget = minTouchTarget)
                        Text(
                            "hardware H.264 · " +
                                "${export.exportWidthState.intValue}×${export.exportHeightState.intValue}" +
                                " · ${export.exportBitRateState.intValue / 1_000_000} Mbps",
                            color = colors.inkSecondary,
                            fontSize = 11.sp,
                        )
                        val startQuickExport: () -> Unit = {
                            val path =
                                ProxyDecisionPolicy.exportSource(
                                    originalSourcePathProvider().orEmpty(),
                                    activeSourcePathProvider(),
                                )
                            val isImage =
                                path.endsWith(".png", true) ||
                                    path.endsWith(".jpg", true) ||
                                    path.endsWith(".jpeg", true)
                            if (path.isNotBlank() && !isImage) {
                                val quickExportRequest =
                                    export.buildExportRequest(
                                        sourcePath = path,
                                        startUs = rangeStartUs,
                                        durationUs = rangeEndUs - rangeStartUs,
                                        width = export.exportWidthState.intValue,
                                        height = export.exportHeightState.intValue,
                                        fps = timeline.demoState.settings.fps,
                                        effects = selectedEffects,
                                        overlayPath =
                                            if (selectedEffects == listOf("composite")) {
                                                overlaySourcePathProvider()
                                            } else {
                                                null
                                            },
                                        overlayPtsOffsetUs =
                                            if (selectedEffects == listOf("composite")) {
                                                overlayClipProvider()?.let { it.sourceInUs - it.startUs } ?: 0L
                                            } else {
                                                0L
                                            },
                                        bitRate = export.exportBitRateState.intValue,
                                        projectId = timeline.demoState.projectId,
                                    )
                                onExportWithFlush?.invoke(quickExportRequest)
                                    ?: export.dispatchExport(quickExportRequest)
                            }
                        }
                        ExportActionLeaf(
                            exportStateFlow = exportStateFlow,
                            minTouchTarget = minTouchTarget,
                            exportLabel =
                                "Export ${String.format(
                                    Locale.US,
                                    "%.1fs",
                                    rangeDurationUs / 1_000_000.0,
                                )}",
                            onExport = startQuickExport,
                            onImport = { media.launchImport() },
                            onCancelExport = { export.onCancelExport() },
                            onOpenExport = { uri -> export.onOpenExport(uri) },
                        )
                        TextButton(onClick = { export.showExportSheetState.value = true }) {
                            Text("Open Export Studio", fontSize = 11.sp)
                        }
                    }

                    3 -> {
                        DeviceRecoveryPanel {
                            ProfileSummary(profile = deviceProfile)
                            RecoverySummary(inspection = renderGuard)
                            studioModules.forEach { module ->
                                Text(
                                    "${module.name}: ${module.description}",
                                    color = colors.inkSecondary,
                                    fontSize = 11.sp,
                                )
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
                        // TASK-008C §4.3: compact live status row + hub entry.
                        PermissionCompactStatusRow(
                            snapshot = permissionSnapshotState?.value ?: PermissionSnapshot.allGranted(),
                        )
                        Button(
                            onClick = { holder.showPermissionsHubState.value = true },
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp),
                            colors =
                                ButtonDefaults.buttonColors(
                                    containerColor = colors.surfaceElevated,
                                    contentColor = colors.accentPrimary,
                                ),
                        ) {
                            Text("Manage Permissions & Restrictions", fontSize = 12.sp)
                        }
                    }
                }
                StudioSectionTitle("Tools")
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextButton(
                        onClick = { timeline.addMarker(holder.playheadUsState.longValue) },
                    ) { Text("Add Marker", fontSize = 11.sp) }
                    TextButton(
                        onClick = { holder.showMarkersState.value = true },
                    ) { Text("Markers", fontSize = 11.sp) }
                    TextButton(
                        onClick = { holder.showShortcutsState.value = true },
                    ) { Text("Keys", fontSize = 11.sp) }
                    TextButton(
                        onClick = {
                            if (!holder.bspController.togglePortraitBottomPane(WorkspacePaneType.AUDIO_MIXER)) {
                                holder.bspController.focusOrSwapWorkspacePane(WorkspacePaneType.AUDIO_MIXER)
                            }
                        },
                    ) { Text("EQ", fontSize = 11.sp) }
                    TextButton(
                        onClick = {
                            timeline.addOverlay(
                                holder.playheadUsState.longValue,
                                media.activeMediaPathState.value,
                            )
                        },
                    ) { Text("Add Overlay", fontSize = 11.sp) }
                    TextButton(
                        onClick = { holder.inPointUsState.longValue = holder.playheadUsState.longValue },
                    ) { Text("Set In", fontSize = 11.sp) }
                    TextButton(
                        onClick = { holder.outPointUsState.longValue = holder.playheadUsState.longValue },
                    ) { Text("Set Out", fontSize = 11.sp) }
                    TextButton(
                        onClick = { timeline.splitAll(holder.playheadUsState.longValue) },
                    ) { Text("Split All", fontSize = 11.sp) }
                    TextButton(
                        onClick = { timeline.undo() },
                        enabled = timeline.canUndo,
                    ) { Text("Undo", fontSize = 11.sp) }
                    TextButton(
                        onClick = { timeline.redo() },
                        enabled = timeline.canRedo,
                    ) { Text("Redo", fontSize = 11.sp) }
                }
            }
        } else {
            // Trackpad / Curve: non-scrollable, weight(1f); never inside a modal bottom sheet
            when (effectiveTab) {
                TRACKPAD_TAB -> {
                    val clipId = holder.selectedClipIdState.value ?: activeClipProvider()?.clipId ?: ""
                    val activeTransform =
                        holder.timeline.demoState
                            .activeComposition()
                            .clips[clipId]
                            ?.transform ?: TransformBlock()
                    OmniTrackpadDeckHost(
                        modifier = Modifier.weight(1f),
                        holder = holder,
                        effectiveNodeGraph = effectiveNodeGraph,
                        activeClipProvider = activeClipProvider,
                        layoutMode = layoutMode,
                    )
                }

                CURVE_TAB -> {
                    StudioCurveEditorHost(
                        modifier = Modifier.weight(1f),
                        holder = holder,
                        effectiveNodeGraph = effectiveNodeGraph,
                        activeClipProvider = activeClipProvider,
                    )
                }

                MASK_TAB -> {
                    MaskInspectorHost(
                        modifier = Modifier.weight(1f),
                        holder = holder,
                        effectiveNodeGraph = effectiveNodeGraph,
                        activeClipProvider = activeClipProvider,
                        layoutMode = layoutMode,
                    )
                }

                else -> {}
            }
        }
    }
}

@Composable
internal fun StudioBottomDock(
    modifier: Modifier,
    holder: StudioStateHolder,
    activeClipProvider: () -> ScheduledClip?,
    minTouchTarget: Dp = 48.dp,
) {
    val colors = LocalKinetixColors.current
    val timeline = holder.timeline
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        @Composable
        fun DockAction(
            label: String,
            icon: androidx.compose.ui.graphics.vector.ImageVector,
            onClick: () -> Unit,
        ) {
            val dockInteractionSource = remember { MutableInteractionSource() }
            Column(
                modifier =
                    Modifier
                        .studioTactilePressScale(dockInteractionSource)
                        .studioSurfaceClickable(
                            shape = RoundedCornerShape(StudioShapeTokens.radiusMd),
                            minTouchW = minTouchTarget,
                            minTouchH = minTouchTarget,
                            role = Role.Button,
                            interactionSource = dockInteractionSource,
                            onClick = onClick,
                        ).padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = colors.inkSecondary,
                    modifier = Modifier.size(18.dp),
                )
                // COMPACT_PORTRAIT @ 1.5x collapses cleanly to icon-only (the Icon keeps the
                // contentDescription so TalkBack still announces the action).
                if (!(minTouchTarget <= 36.dp && LocalDensity.current.fontScale >= 1.5f)) {
                    Text(
                        text = label,
                        color = colors.inkSecondary,
                        fontSize = 9.sp,
                        maxLines = 1,
                    )
                }
            }
        }

        var showAddChooser by remember { mutableStateOf(false) }
        Box {
            DockAction("Add", StudioIcons.Filmstrip) {
                showAddChooser = true
            }
            DropdownMenu(
                expanded = showAddChooser,
                onDismissRequest = { showAddChooser = false },
                modifier =
                    Modifier
                        .widthIn(min = 180.dp, max = 240.dp)
                        .background(colors.surfaceElevated),
            ) {
                DropdownMenuItem(
                    text = { Text("Add Media", color = colors.inkPrimary) },
                    onClick = {
                        showAddChooser = false
                        holder.bspController.togglePortraitBottomPane(WorkspacePaneType.MEDIA_POOL)
                    },
                )
                DropdownMenuItem(
                    text = { Text("+ Add Text", color = colors.accentPrimary) },
                    onClick = {
                        showAddChooser = false
                        TextClipFactory.appendTextClip(holder, holder.playheadUsState.longValue)
                    },
                )
            }
        }
        DockAction("Split", StudioIcons.Scissors) {
            holder.selectedClipIdState.value?.let { timeline.splitClip(it, holder.playheadUsState.longValue) }
                ?: activeClipProvider()?.clipId?.let { timeline.splitClip(it, holder.playheadUsState.longValue) }
                ?: timeline.splitAll(holder.playheadUsState.longValue)
        }
        DockAction("Marker", StudioIcons.MarkerFlag) {
            timeline.addMarker(holder.playheadUsState.longValue)
        }
        DockAction("FX", StudioIcons.Sliders) {
            holder.sidePanelTabState.intValue = 0
            holder.bspController.togglePortraitBottomPane(WorkspacePaneType.INSPECTOR_FX)
        }
        DockAction("Audio", StudioIcons.DetachAudio) {
            holder.bspController.togglePortraitBottomPane(WorkspacePaneType.AUDIO_MIXER)
        }
    }
}

@Composable
internal fun StudioMediaPoolSlot(
    modifier: Modifier,
    holder: StudioStateHolder,
    minTouchTarget: Dp,
) {
    val colors = LocalKinetixColors.current
    val media = holder.mediaImport
    Column(modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                onClick = {
                    TextClipFactory.appendTextClip(holder, holder.playheadUsState.longValue)
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("+ Add Text Clip", color = colors.accentPrimary) }
            val poolItems =
                holder.timeline.demoState.mediaPool.values
                    .take(8)
                    .toList()
            if (poolItems.isEmpty()) {
                Text("No media imported", color = colors.inkSecondary, fontSize = 12.sp)
            } else {
                poolItems.forEach { asset ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                media.selectAssetForPreview(
                                    asset,
                                    persistToPrefs = true,
                                    persistToStore = true,
                                )
                            }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = asset.displayName().substringBeforeLast('.'),
                            color = colors.inkPrimary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        ObsidianPillBadge(
                            text = asset.kind.name.lowercase(Locale.US),
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BeatDetectionCard(
    holder: StudioStateHolder,
    beatDetectionScope: CoroutineScope? = null,
) {
    val colors = LocalKinetixColors.current
    val fallbackScope = rememberCoroutineScope()
    val effectiveScope = beatDetectionScope ?: fallbackScope
    val context = LocalContext.current
    val isDetecting = holder.isDetectingBeatsState.value
    val bpm = holder.detectedBpmState.value
    val tnumStyle = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Beat Detection",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.sp,
        )
        Button(
            onClick = { holder.launchBeatDetection(effectiveScope, context) },
            enabled = !isDetecting,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics(mergeDescendants = true) { contentDescription = "Detect audio beats" }
                    .testTag("btn_detect_beats"),
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = colors.surfaceElevated,
                    contentColor = colors.accentPrimary,
                ),
        ) {
            Text(
                when {
                    isDetecting -> "Detecting\u2026"
                    bpm > 0f -> "Detect Beats (${bpm.toInt()} BPM)"
                    else -> "Detect Beats"
                },
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                style = tnumStyle,
            )
        }
        if (isDetecting) {
            Button(
                onClick = { holder.cancelBeatDetection() },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics(mergeDescendants = true) { contentDescription = "Cancel beat detection" }
                        .testTag("btn_cancel_beat_detect"),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = colors.surfaceElevated,
                        contentColor = colors.accentPrimary,
                    ),
            ) {
                Text(
                    "Cancel",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        StudioCapsuleSlider(
            label = "Beat sensitivity",
            value = holder.beatSensitivityState.floatValue,
            valueRange = 0f..1f,
            formattedValue = "${(holder.beatSensitivityState.floatValue * 100).toInt()}%",
            onValueChange = { holder.beatSensitivityState.floatValue = it },
            onValueChangeFinished = {},
            modifier = Modifier.fillMaxWidth().testTag("slider_beat_sensitivity"),
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val showBeats = holder.showBeatMarkersState.value
            Button(
                onClick = { holder.showBeatMarkersState.value = !showBeats },
                modifier =
                    Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics(mergeDescendants = true) {
                            role = Role.Checkbox
                            toggleableState = ToggleableState(showBeats)
                            stateDescription = if (showBeats) "Shown" else "Hidden"
                        }.testTag("chip_toggle_beat_markers"),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = colors.surfaceElevated,
                        contentColor = colors.accentPrimary,
                    ),
            ) {
                Text(
                    if (showBeats) "Beats Shown" else "Beats Hidden",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val snapEnabled = holder.beatSnapEnabledState.value
            Button(
                onClick = { holder.beatSnapEnabledState.value = !snapEnabled },
                modifier =
                    Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics(mergeDescendants = true) {
                            role = Role.Checkbox
                            toggleableState = ToggleableState(snapEnabled)
                            stateDescription = if (snapEnabled) "Enabled" else "Disabled"
                        }.testTag("chip_toggle_beat_snap"),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = colors.surfaceElevated,
                        contentColor = colors.accentPrimary,
                    ),
            ) {
                Text(
                    "Snap to Beats",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Button(
                onClick = {
                    holder.beatMarkersUsState.value = emptyList()
                    holder.detectedBpmState.value = 0f
                    holder.beatDetectStatusMessageState.value = "Beats cleared"
                    holder.audioBandsState.value = null
                },
                modifier =
                    Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics(mergeDescendants = true) { contentDescription = "Clear beats" }
                        .testTag("chip_clear_beats"),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = colors.surfaceElevated,
                        contentColor = colors.accentPrimary,
                    ),
            ) {
                Text(
                    "Clear Beats",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val statusMessage = holder.beatDetectStatusMessageState.value
        if (statusMessage.isNotEmpty()) {
            Text(
                statusMessage,
                fontSize = 11.sp,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

@Composable
private fun AiCardActionButton(
    label: String,
    testTag: String,
    contentDescription: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier =
            Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .semantics(mergeDescendants = true) { this.contentDescription = contentDescription }
                .testTag(testTag),
        colors =
            ButtonDefaults.buttonColors(
                containerColor = colors.surfaceElevated,
                contentColor = colors.accentPrimary,
            ),
    ) {
        Text(
            label,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** TASK-012A: AI motion tracking + offline subject cutout card (Tab 0: FX). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AiTrackingCutoutCard(
    holder: StudioStateHolder,
    fxClipId: String?,
    platformApi: PlatformApi? = null,
) {
    val colors = LocalKinetixColors.current
    val context = LocalContext.current
    val isTracking = holder.isTrackingMotionState.value
    val isGeneratingMatte = holder.isGeneratingMatteState.value
    val aiBusy = isTracking || isGeneratingMatte
    val hasClip = fxClipId != null
    StudioCard {
        Text(
            "AI Tracking & Cutout",
            color = colors.inkPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
        )
        if (!hasClip) {
            Text(
                "Select a video clip first",
                color = colors.inkSecondary,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AiCardActionButton(
                label = "Track Point",
                testTag = "ai_track_point",
                contentDescription = "Track point motion",
                enabled = hasClip && !aiBusy,
                onClick = { fxClipId?.let { launchMotionTracking(holder, context, it, "point") } },
            )
            AiCardActionButton(
                label = "Track Planar",
                testTag = "ai_track_planar",
                contentDescription = "Track planar surface",
                enabled = hasClip && !aiBusy,
                onClick = { fxClipId?.let { launchMotionTracking(holder, context, it, "planar") } },
            )
            AiCardActionButton(
                label = "Auto Cutout",
                testTag = "ai_auto_cutout",
                contentDescription = "Auto subject cutout",
                enabled = hasClip && !aiBusy,
                onClick = { fxClipId?.let { launchAutoCutout(holder, context, it, platformApi) } },
            )
            if (aiBusy) {
                AiCardActionButton(
                    label = "Cancel",
                    testTag = "ai_cancel_job",
                    contentDescription = "Cancel AI job",
                    enabled = true,
                    onClick = { holder.cancelAiJobs() },
                )
            }
        }
        if (aiBusy) {
            if (isTracking) {
                LinearProgressIndicator(
                    progress = { holder.trackingProgressState.floatValue.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
        holder.trackingStatusMessageState.value?.takeIf { it.isNotBlank() }?.let { message ->
            Text(
                message,
                color = colors.inkSecondary,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        holder.matteStatusMessageState.value?.takeIf { it.isNotBlank() }?.let { message ->
            Text(
                message,
                color = colors.inkSecondary,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

/** TASK-012A: audio-reactive preset card (Tab 0: FX + below BeatDetectionCard elsewhere). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AudioReactiveCard(
    holder: StudioStateHolder,
    fxClipId: String?,
    beatDetectionScope: CoroutineScope? = null,
    showDetectBeatsCta: Boolean = true,
) {
    val colors = LocalKinetixColors.current
    val context = LocalContext.current
    val hasClip = fxClipId != null
    val bands = holder.audioBandsState.value
    StudioCard {
        Text(
            "Audio Reactive",
            color = colors.inkPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
        )
        if (!hasClip) {
            Text(
                "Select a video clip first",
                color = colors.inkSecondary,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AiCardActionButton(
                label = "Bass Pulse",
                testTag = "audio_preset_bass_pulse",
                contentDescription = "Apply Bass Pulse audio reactive preset",
                enabled = hasClip,
                onClick = { applyAudioPreset(holder, fxClipId, AudioReactivePresets.BASS_PULSE) },
            )
            AiCardActionButton(
                label = "Beat Shake",
                testTag = "audio_preset_beat_shake",
                contentDescription = "Apply Beat Shake audio reactive preset",
                enabled = hasClip,
                onClick = { applyAudioPreset(holder, fxClipId, AudioReactivePresets.BEAT_SHAKE) },
            )
            AiCardActionButton(
                label = "Highs Glow",
                testTag = "audio_preset_highs_glow",
                contentDescription = "Apply Highs Glow audio reactive preset",
                enabled = hasClip,
                onClick = { applyAudioPreset(holder, fxClipId, AudioReactivePresets.HIGHS_GLOW) },
            )
        }
        if (showDetectBeatsCta && bands == null) {
            Text(
                "Detect Beats first for live audio reactivity",
                color = colors.inkSecondary,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val isDetecting = holder.isDetectingBeatsState.value
            Button(
                onClick = {
                    holder.launchBeatDetection(
                        beatDetectionScope ?: holder.mediaImport.scope,
                        context,
                    )
                },
                enabled = !isDetecting,
                modifier =
                    Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics(mergeDescendants = true) {
                            contentDescription =
                                if (isDetecting) "Detecting audio beats" else "Detect audio beats"
                        }.testTag("audio_reactive_detect_beats"),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = colors.surfaceElevated,
                        contentColor = colors.accentPrimary,
                    ),
            ) {
                Text(
                    if (isDetecting) "Detecting\u2026" else "Detect Beats",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else if (!showDetectBeatsCta && bands == null) {
            Text(
                "Run Detect Beats above to bind audio bands",
                color = colors.inkSecondary,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Applies an audio preset and logs only after a clip graph commit succeeds. */
internal fun applyAudioPreset(
    holder: StudioStateHolder,
    fxClipId: String?,
    presetId: String,
) {
    val targetId = fxClipId ?: return
    val liveClip =
        holder.timeline.demoState
            .activeComposition()
            .clips[targetId] ?: return
    val freshBase = seededClipGraph(liveClip.nodeGraph)
    holder.commitClipNodeGraph(
        clipId = targetId,
        baseGraph = freshBase,
        label = "audio preset $presetId",
    ) { base ->
        AudioReactivePresets.applyPreset(base, presetId)
    }
    if (holder.timeline.demoState
            .activeComposition()
            .clips
            .containsKey(targetId)
    ) {
        runCatching {
            Log.i("KinetixWorkflow", "event=audio_preset name=$presetId")
        }
    }
}

/** TASK-012C Color Look presets (bound to verified kinetix.color-suite / kinetix.glow schemas). */
private data class ColorLookSpec(
    val label: String,
    val exposure: Float,
    val contrast: Float,
    val saturation: Float,
    val temperature: Float,
    val tint: Float,
    val halation: Boolean = false,
)

private val COLOR_LOOK_SPECS =
    listOf(
        ColorLookSpec("Cine Dusk", -0.15f, 1.18f, 0.92f, -0.22f, 0.08f),
        ColorLookSpec("Halation", 0.05f, 1.12f, 1.06f, 0.24f, 0.04f, halation = true),
        ColorLookSpec("Arctic", 0.12f, 1.15f, 0.82f, -0.45f, -0.06f),
        ColorLookSpec("Noir 35", -0.10f, 1.45f, 0f, 0f, 0f),
    )

private fun applyColorLook(
    base: NodeGraph,
    spec: ColorLookSpec,
): NodeGraph {
    var graph =
        AudioReactivePresets.upsertOperator(
            graph = base,
            schemaId = "kinetix.color-suite",
            modeId = "cdl",
            nodeId = "color_look_suite",
            params =
                mapOf(
                    "exposure" to ParamChannel.constant(spec.exposure),
                    "contrast" to ParamChannel.constant(spec.contrast),
                    "saturation" to ParamChannel.constant(spec.saturation),
                    "temperature" to ParamChannel.constant(spec.temperature),
                    "tint" to ParamChannel.constant(spec.tint),
                ),
        )
    if (spec.halation) {
        graph =
            AudioReactivePresets.upsertOperator(
                graph = graph,
                schemaId = "kinetix.glow",
                modeId = "film_halation",
                nodeId = "color_look_halation",
                params =
                    mapOf(
                        "threshold" to ParamChannel.constant(0.72f),
                        "intensity" to ParamChannel.constant(1.35f),
                        "radius" to ParamChannel.constant(0.06f),
                    ),
            )
    }
    return graph
}

/**
 * Matches the existing color-suite node parameters (and film-halation glow) within
 * 0.02f epsilon so the Color Look ring and the Viewport HUD badge agree.
 */
internal fun detectActiveColorLookPreset(graph: NodeGraph?): String? {
    if (graph == null) return null
    val nodes = graph.nodes.values
    val suite = nodes.firstOrNull { it.schemaId == "kinetix.color-suite" } ?: return null

    fun param(key: String): Float? = suite.params[key]?.value
    val exposure = param("exposure") ?: return null
    val contrast = param("contrast") ?: return null
    val saturation = param("saturation") ?: return null
    val temperature = param("temperature") ?: return null
    val tint = param("tint") ?: return null
    val halation = nodes.any { it.schemaId == "kinetix.glow" && it.modeId == "film_halation" }
    val eps = 0.02f
    return COLOR_LOOK_SPECS
        .firstOrNull { spec ->
            spec.halation == halation &&
                kotlin.math.abs(exposure - spec.exposure) <= eps &&
                kotlin.math.abs(contrast - spec.contrast) <= eps &&
                kotlin.math.abs(saturation - spec.saturation) <= eps &&
                kotlin.math.abs(temperature - spec.temperature) <= eps &&
                kotlin.math.abs(tint - spec.tint) <= eps
        }?.label
}

@Composable
private fun ColorLookRow(
    activeLook: String?,
    onSelect: (ColorLookSpec) -> Unit,
    onUndo: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    val cardShape = RoundedCornerShape(StudioShapeTokens.radiusSm)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "Color Look",
            color = colors.inkSecondary,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
        )
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(COLOR_LOOK_SPECS, key = { it.label }) { spec ->
                val selected = spec.label == activeLook
                Box(
                    modifier =
                        Modifier
                            .widthIn(min = 64.dp)
                            .clip(cardShape)
                            .background(if (selected) colors.accentSoft else colors.surfaceControl)
                            .semantics {
                                contentDescription = "Color look: ${spec.label}"
                                this.selected = selected
                                stateDescription = if (selected) "Selected" else "Not selected"
                            }.clickable(role = Role.Button) { onSelect(spec) }
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = spec.label,
                        color = if (selected) colors.accentPrimary else colors.inkPrimary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                    )
                }
            }
            item {
                Box(
                    modifier =
                        Modifier
                            .widthIn(min = 64.dp)
                            .clip(cardShape)
                            .background(colors.surfaceControl)
                            .clickable(role = Role.Button) { onUndo() }
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Undo",
                        color = colors.inkSecondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
