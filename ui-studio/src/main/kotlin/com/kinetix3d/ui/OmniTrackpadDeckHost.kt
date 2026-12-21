/*
 * Kinetix3D Studio — :ui-studio
 * OmniTrackpad host + Stage 3D camera snapshot helpers extracted from
 * StudioSidePanelHost.kt. Commits route through the atomic
 * commitClipNodeGraphAndTransform transaction (1 Undo + 1 Persist).
 */

package com.kinetix3d.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.kinetix3d.media.ScheduledClip
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.PolygonShape
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.workspace.WorkspacePaneType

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
    var remaining: Map<OverrideKey, Float> = committed.asMap().filterValues { it.isFinite() }
    var updatedGraph = graph
    if (stageNode != null && cameraEntries.isNotEmpty() && commitClipId.isNotEmpty()) {
        var params = stageNode.params
        for (e in cameraEntries) {
            if (!e.value.isFinite()) continue
            val v = if (e.key.propertyPath == "fov") e.value.coerceIn(15f, 120f) else e.value
            params = params.putting(e.key.propertyPath, ParamChannel.constant(v))
        }
        if (params != stageNode.params) {
            updatedGraph = graph.copy(nodes = graph.nodes.putting(stageNode.nodeId, stageNode.copy(params = params)))
        }
        val cameraKeySet = cameraEntries.map { it.key }.toSet()
        remaining = remaining.filterKeys { it !in cameraKeySet }.filterValues { it.isFinite() }
    }
    if (commitClipId.isNotEmpty() && (remaining.isNotEmpty() || updatedGraph != graph)) {
        // One gesture = exactly one atomic Undo/Persist entry (graph + transform).
        val committedAtomically =
            holder.timeline.commitClipNodeGraphAndTransform(
                clipId = commitClipId,
                graph = updatedGraph,
                overrides = TransientOverrideMap.of(remaining.filterValues { it.isFinite() }),
                clipLocalTimeUs = clipLocalTimeUsFor(holder, commitClipId),
                label = "stage3d camera saved",
            )
        if (committedAtomically && commitClipId == holder.selectedClipIdState.value) {
            syncNodeGraphFromClip(holder.nodeGraph, updatedGraph)
        }
    }
    holder.nodeGraph.transientMutationManager.clearAll()
    holder.renderViewState.value?.setTransientOverrides(TransientOverrideMap.EMPTY)
}

/** Clamps a clip-local playhead into `[0, durationUs]`; negative/zero durations collapse to 0. */
internal fun clampClipPlayheadUs(
    playheadUs: Long,
    durationUs: Long,
): Long = playheadUs.coerceIn(0L, durationUs.coerceAtLeast(0L))

/**
 * Applies one cumulative pen nudge to [polygon]'s vertex [vertexIndex] with finite guards on
 * the delta, the captured vertex and the feather; returns null when the index is out of range.
 */
internal fun nudgePenVertexShape(
    polygon: PolygonShape,
    vertexIndex: Int,
    dx: Float,
    dy: Float,
    feather: Float,
): PolygonShape? {
    val v = polygon.vertices.getOrNull(vertexIndex) ?: return null
    val safeDx = if (dx.isFinite()) dx else 0f
    val safeDy = if (dy.isFinite()) dy else 0f
    val safeX = if (v.x.isFinite()) v.x else 0f
    val safeY = if (v.y.isFinite()) v.y else 0f
    val safeFeather =
        (if (feather.isFinite()) feather else polygon.feather.takeIf { it.isFinite() } ?: 0f).coerceIn(0f, 0.12f)
    val verts = polygon.vertices.toMutableList()
    verts[vertexIndex] = v.copy(x = (safeX + safeDx).coerceIn(0f, 1f), y = (safeY + safeDy).coerceIn(0f, 1f))
    return polygon.copy(vertices = verts, feather = safeFeather)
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
    // Strict mask ownership: only the active clip's own target polygon may drive the pen.
    val polygonShape =
        (polygonNode?.inputs?.get("targetPolygonId") as? NodeInput.Literal)?.value?.let { comp.polygons[it] }
    val hasPolygon = polygonShape != null
    val fillScale =
        clipNode
            ?.assetId
            ?.let { holder.timeline.demoState.mediaPool[it] }
            ?.let { asset ->
                if (asset.width > 0 && asset.height > 0 && comp.settings.width > 0 && comp.settings.height > 0) {
                    val rotated = asset.rotationDegrees % 180 != 0
                    val mediaW = if (rotated) asset.height else asset.width
                    val mediaH = if (rotated) asset.width else asset.height
                    val compAspect = comp.settings.width.toFloat() / comp.settings.height.toFloat()
                    val mediaAspect = mediaW.toFloat() / mediaH.toFloat()
                    val rawFill = maxOf(compAspect / mediaAspect, mediaAspect / compAspect)
                    if (rawFill.isFinite()) rawFill.coerceIn(1f, 4f) else 1f
                } else {
                    1f
                }
            } ?: 1f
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
            if (c != null) {
                clampClipPlayheadUs(holder.playheadUsState.longValue - c.timelineInUs, c.durationUs)
            } else {
                holder.playheadUsState.longValue.coerceAtLeast(0L)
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
        initialPenFeather = (polygonShape?.feather?.takeIf { it.isFinite() } ?: 0f).coerceIn(0f, 0.12f),
        fillScale = fillScale,
        onPenVertexNudge = { dx, dy, feather, commit ->
            // Re-read the latest polygon state so rapid back-to-back nudges before
            // recomposition never overwrite against a stale closure-captured shape.
            val livePolygons =
                holder.timeline.demoState
                    .activeComposition()
                    .polygons
            val livePolygon = polygonShape?.let { livePolygons[it.polygonId] ?: it }
            if (clipId.isNotEmpty() && livePolygon != null) {
                if (holder.timeline.isClipOnLockedTrack(clipId)) {
                    if (commit) holder.postStatusBanner("Unlock track to edit")
                } else {
                    val idx = holder.selectedPenVertexIndexState.value ?: 0
                    val updated = nudgePenVertexShape(livePolygon, idx, dx, dy, feather)
                    if (updated != null) {
                        if (commit) {
                            holder.timeline.commitPolygonContour(clipId, updated)
                            val committedPolygons =
                                holder.timeline.demoState
                                    .activeComposition()
                                    .polygons
                            holder.renderViewState.value?.setPolygons(committedPolygons)
                        } else {
                            val previewPolygons = livePolygons.putting(updated.polygonId, updated)
                            holder.renderViewState.value?.setPolygons(previewPolygons)
                        }
                    }
                }
            }
        },
        onOpenMask = {
            holder.showTrackpadSheetState.value = false
            holder.sidePanelTabState.intValue = MASK_TAB
            holder.bspController.focusOrSwapWorkspacePane(WorkspacePaneType.INSPECTOR_FX)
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
        onSeekPlayhead = { localUs ->
            val c =
                holder.timeline.demoState
                    .activeComposition()
                    .clips[clipId]
            holder.playheadUsState.longValue =
                if (c != null) {
                    c.timelineInUs + clampClipPlayheadUs(localUs, c.durationUs)
                } else {
                    localUs.coerceAtLeast(0L)
                }
        },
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
