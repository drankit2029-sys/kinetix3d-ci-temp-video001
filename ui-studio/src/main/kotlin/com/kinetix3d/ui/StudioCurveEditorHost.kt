/*
 * Kinetix3D Studio — :ui-studio
 * Extracted Obsidian sheets/panels/dialogs from KinetixStudioApp.kt: side panel,
 * portrait bottom sheet, timeline deck, compact bottom dock, media-pool column,
 * and every modal dialog (shortcuts, markers, media, tags, projects, EQ, settings).
 */

package com.kinetix3d.ui

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kinetix3d.evaluator.KeyframeEvaluator
import com.kinetix3d.media.ScheduledClip
import com.kinetix3d.model.AudioClipPayload
import com.kinetix3d.model.ClipAudioSpec
import com.kinetix3d.model.CurveClipboardKind
import com.kinetix3d.model.ExtractedAudioProjectHelper
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.ProjectEditor
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.StudioClipboardHelper
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.model.VideoClipPayload
import com.kinetix3d.render.demoClipGraph
import com.kinetix3d.ui.state.FilmstripLruCache
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.workspace.WorkspacePaneType

/**
 * Shared curve-editor host for both curve call sites (tablet side panel and
 * phone lower deck). VALUE mode drives live redraws through a transient
 * override and commits the real ParamChannel curve once on release; VELOCITY
 * mode holds drags in a local draft and commits the clip speed curve once.
 * TASK-013C D-18: enumerates every keyframable channel across Transform, FX,
 * Audio and Speed with a Keyframed Only filter and cross-tab auto-selection.
 */
@Composable
internal fun StudioCurveEditorHost(
    modifier: Modifier,
    holder: StudioStateHolder,
    effectiveNodeGraph: NodeGraph,
    activeClipProvider: () -> ScheduledClip?,
    reserveBottomNavInset: Boolean = true,
) {
    val mode = holder.graphEditorModeState.value
    val clipId = holder.selectedClipIdState.value ?: activeClipProvider()?.clipId ?: ""
    val clip =
        holder.timeline.demoState
            .activeComposition()
            .clips[clipId]
    val clipDurationUs = clip?.durationUs ?: 1_000_000L
    // Audio clips only surface audio/clip channels, never borrowed video FX ones.
    val curveNodeGraph = if (clip?.payload is AudioClipPayload) null else effectiveNodeGraph
    var keyframedOnly by remember { mutableStateOf(false) }
    val allParamOptions =
        remember(clip, curveNodeGraph) {
            CurveGraphBinding.listAllClipTargets(clip, curveNodeGraph, keyframedOnly = false)
        }
    val paramOptions =
        remember(allParamOptions, keyframedOnly) {
            if (keyframedOnly) allParamOptions.filter { it.keyframeCount >= 1 } else allParamOptions
        }
    val selectedParam = holder.selectedCurveParamState.value
    val validSelectedParam =
        selectedParam?.takeIf { param ->
            when (param.kind) {
                CurveTargetKind.TRANSFORM_CHANNEL -> {
                    clip != null && param.nodeId == clip.clipId &&
                        holder.timeline.demoState
                            .activeComposition()
                            .clips
                            .containsKey(param.nodeId)
                }

                CurveTargetKind.NODE_PARAM -> {
                    curveNodeGraph != null && curveNodeGraph.nodes.containsKey(param.nodeId)
                }

                CurveTargetKind.AUDIO_CHANNEL, CurveTargetKind.SPEED_CHANNEL -> {
                    clip != null
                }
            }
        }
    // Auto-select only on clip switch / stale target; never key on selectedParam so a
    // tapped 0-keyframe chip is not snapped back to a keyframed channel.
    var lastAutoSelectedClipId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(clip?.clipId, allParamOptions) {
        val currentClipId = clip?.clipId
        val isClipSwitch = lastAutoSelectedClipId != currentClipId
        lastAutoSelectedClipId = currentClipId
        val current = holder.selectedCurveParamState.value
        val next = CurveGraphBinding.resolveAutoSelectedTarget(allParamOptions, current, isClipSwitch = isClipSwitch)
        if (next != current) {
            holder.selectedCurveParamState.value = next
        }
    }
    // Keyframed Only desync: a hidden 0-keyframe selection falls back to the first chip.
    LaunchedEffect(keyframedOnly, paramOptions) {
        if (keyframedOnly && paramOptions.isNotEmpty()) {
            val current = holder.selectedCurveParamState.value
            val stillVisible =
                current != null &&
                    paramOptions.any {
                        it.kind == current.kind && it.nodeId == current.nodeId && it.paramKey == current.paramKey
                    }
            if (!stillVisible) {
                holder.selectedCurveParamState.value = paramOptions.first()
            }
        }
    }
    val effectiveSelectedParam =
        if (keyframedOnly && validSelectedParam != null &&
            paramOptions.none {
                it.kind == validSelectedParam.kind &&
                    it.nodeId == validSelectedParam.nodeId &&
                    it.paramKey == validSelectedParam.paramKey
            }
        ) {
            paramOptions.firstOrNull()
        } else {
            validSelectedParam
        }
    val resolvedSpeedCurve =
        clip?.let { CurveGraphBinding.resolveSpeedCurve(it) }
            ?: KeyframeCurve(
                listOf(
                    Keyframe(0L, 1f, com.kinetix3d.model.Easing.Linear),
                    Keyframe(1_000_000L, 1f, com.kinetix3d.model.Easing.Linear),
                ),
            )
    val resolvedValueCurve =
        when (effectiveSelectedParam?.kind) {
            CurveTargetKind.TRANSFORM_CHANNEL -> {
                CurveGraphBinding.resolveTransformCurve(
                    transform = clip?.transform ?: TransformBlock(),
                    channelKey = effectiveSelectedParam.paramKey,
                    clipDurationUs = clipDurationUs,
                )
            }

            CurveTargetKind.NODE_PARAM -> {
                CurveGraphBinding.resolveValueCurve(
                    curveNodeGraph ?: effectiveNodeGraph,
                    effectiveSelectedParam,
                    clipDurationUs,
                )
            }

            CurveTargetKind.AUDIO_CHANNEL -> {
                CurveGraphBinding.resolveAudioCurve(
                    clip?.audio ?: ClipAudioSpec(),
                    effectiveSelectedParam.paramKey,
                    clipDurationUs,
                )
            }

            CurveTargetKind.SPEED_CHANNEL -> {
                clip?.let { CurveGraphBinding.resolveSpeedCurve(it) } ?: resolvedSpeedCurve
            }

            null -> {
                KeyframeCurve(
                    listOf(
                        Keyframe(0L, 0f, com.kinetix3d.model.Easing.Linear),
                        Keyframe(
                            clipDurationUs.coerceAtLeast(GraphEditorMath.MIN_KEYFRAME_GAP_US),
                            0f,
                            com.kinetix3d.model.Easing.Linear,
                        ),
                    ),
                )
            }
        }
    val selectedParamIdentity = effectiveSelectedParam?.let { Triple(it.kind, it.nodeId, it.paramKey) }
    var selectedSegmentIndex by remember(selectedParamIdentity, clip?.clipId, mode) { mutableIntStateOf(0) }
    var selectedKeyIndex by remember(selectedParamIdentity, clip?.clipId, mode) { mutableIntStateOf(0) }
    // Live-drag drafts: VALUE mirrors the transient override preview, VELOCITY
    // holds edits locally so applyEdit never fires per Move frame.
    var draftValueCurve by remember(selectedParamIdentity, clip?.clipId) {
        mutableStateOf<KeyframeCurve<Float>?>(null)
    }
    var draftSpeedCurve by remember(clip?.clipId, clip?.timeRemap) {
        mutableStateOf<KeyframeCurve<Float>?>(null)
    }
    var draftEasing by remember(selectedParamIdentity, clip?.clipId) {
        mutableStateOf<com.kinetix3d.model.Easing?>(null)
    }
    val isFilteredEmpty = mode == GraphEditorMode.VALUE && keyframedOnly && paramOptions.isEmpty()
    val currentKind =
        if (mode == GraphEditorMode.VALUE) CurveClipboardKind.VALUE else CurveClipboardKind.VELOCITY
    val displayCurve =
        when {
            isFilteredEmpty -> KeyframeCurve()
            mode == GraphEditorMode.VELOCITY -> draftSpeedCurve ?: resolvedSpeedCurve
            else -> draftValueCurve ?: resolvedValueCurve
        }
    val clampedSegmentIndex = selectedSegmentIndex.coerceIn(0, (displayCurve.keyframes.lastIndex - 1).coerceAtLeast(0))
    val previewCurve =
        draftEasing?.let { CurveGraphBinding.applyEasingToSegment(displayCurve, clampedSegmentIndex, it) }
            ?: displayCurve
    // CG-05: drop leaked transient overrides when the pane closes, the param
    // switches, or the editor mode changes.
    DisposableEffect(clip?.clipId, selectedParamIdentity, mode) {
        onDispose {
            holder.nodeGraph.transientMutationManager.clearAll()
            holder.renderViewState.value?.setTransientOverrides(TransientOverrideMap.EMPTY)
        }
    }
    val canCopyCurve =
        clip != null && (mode == GraphEditorMode.VELOCITY || (effectiveSelectedParam != null && !isFilteredEmpty))
    val canPasteCurve = holder.copiedCurveState.value?.kind == currentKind && canCopyCurve
    val clipLocalPlayhead: () -> Long = {
        clip?.let { (holder.playheadUsState.longValue - it.timelineInUs).coerceIn(0L, it.durationUs) } ?: 0L
    }

    fun commitSelectedValueCurve(
        param: CurveParamTarget,
        finalCurve: KeyframeCurve<Float>,
        source: String,
    ): Boolean {
        val targetId =
            if (param.kind == CurveTargetKind.NODE_PARAM) {
                resolveFxTargetClipId(holder.timeline.demoState, holder.selectedClipIdState.value, activeClipProvider())
            } else {
                param.nodeId
            }
        if (targetId == null) return false
        if (holder.timeline.isClipOnLockedTrack(targetId)) {
            holder.postStatusBanner("Unlock track to edit keyframes")
            return false
        }
        when (param.kind) {
            CurveTargetKind.TRANSFORM_CHANNEL -> {
                holder.timeline.updateClipTransformCurve(param.nodeId, param.paramKey, finalCurve)
            }

            CurveTargetKind.NODE_PARAM -> {
                val updatedGraph = CurveGraphBinding.commitValueCurve(effectiveNodeGraph, param, finalCurve)
                holder.nodeGraph.applyPreset(updatedGraph)
                holder.timeline.updateClipNodeGraph(targetId, updatedGraph, "Value curve saved")
            }

            CurveTargetKind.AUDIO_CHANNEL -> {
                holder.timeline.updateClipAudioCurve(param.nodeId, param.paramKey, finalCurve)
            }

            CurveTargetKind.SPEED_CHANNEL -> {
                holder.timeline.updateClipSpeedCurve(param.nodeId, finalCurve)
            }
        }
        runCatching {
            Log.i(
                "KinetixWorkflow",
                "event=curve_commit clipId=${param.nodeId} channel=${param.paramKey} source=$source",
            )
        }
        return true
    }

    fun commitEasing(
        easing: com.kinetix3d.model.Easing,
        source: String,
    ) {
        if (mode == GraphEditorMode.VELOCITY) {
            val targetClip = clip
            if (targetClip != null) {
                if (holder.timeline.isClipOnLockedTrack(targetClip.clipId)) {
                    holder.postStatusBanner("Unlock track to edit keyframes")
                } else {
                    holder.timeline.updateClipSpeedCurve(
                        targetClip.clipId,
                        CurveGraphBinding.applyEasingToCurve(draftSpeedCurve ?: resolvedSpeedCurve, easing),
                    )
                }
            }
            draftSpeedCurve = null
        } else {
            val param = effectiveSelectedParam
            if (param != null) {
                commitSelectedValueCurve(
                    param,
                    CurveGraphBinding.applyEasingToCurve(draftValueCurve ?: resolvedValueCurve, easing),
                    source,
                )
            }
            draftValueCurve = null
            holder.nodeGraph.transientMutationManager.clearAll()
            holder.renderViewState.value?.setTransientOverrides(TransientOverrideMap.EMPTY)
        }
        draftEasing = null
    }

    DualModeGraphEditor(
        // Keep the plot and its bottom controls clear of the gesture/home bar only
        // when this host is actually docked at the bottom edge; a non-bottom BSP
        // pane must not reserve dead nav-bar space. The testTag must stay LAST so
        // uiautomator reports the padded content bounds, not the outer node that
        // still includes the reserved inset.
        modifier =
            modifier
                .then(if (reserveBottomNavInset) Modifier.navigationBarsPadding() else Modifier)
                .padding(horizontal = 12.dp)
                .semantics { testTagsAsResourceId = true }
                .testTag("studio_curve_editor_host"),
        mode = mode,
        onModeChange = { nextMode ->
            holder.graphEditorModeState.value = nextMode
            val nextKind =
                if (nextMode == GraphEditorMode.VALUE) CurveClipboardKind.VALUE else CurveClipboardKind.VELOCITY
            val nextCanCopy =
                clip != null &&
                    (nextMode == GraphEditorMode.VELOCITY || (effectiveSelectedParam != null && !isFilteredEmpty))
            val nextCanPaste = holder.copiedCurveState.value?.kind == nextKind && nextCanCopy
            runCatching {
                Log.i(
                    "KinetixWorkflow",
                    "event=curve_mode_change mode=$nextMode canPasteCurve=$nextCanPaste " +
                        "clipboardMode=${holder.copiedCurveState.value
                            ?.kind
                            ?.name ?: "NONE"}",
                )
            }
        },
        curve = previewCurve,
        onCurveChanged = { updated ->
            if (mode == GraphEditorMode.VELOCITY) {
                draftSpeedCurve = updated
            } else {
                draftValueCurve = updated
                val param = effectiveSelectedParam
                if (param != null) {
                    val evaluated = KeyframeEvaluator.evaluateFloat(updated, clipLocalPlayhead())
                    holder.nodeGraph.transientMutationManager.set(
                        CurveGraphBinding.overrideKeyFor(param),
                        evaluated,
                    )
                    holder.renderViewState.value?.setTransientOverrides(
                        holder.nodeGraph.transientMutationManager.snapshot(),
                    )
                }
            }
        },
        onCurveCommit = { finalCurve, source ->
            if (mode == GraphEditorMode.VELOCITY) {
                val targetClip = clip
                if (targetClip != null) {
                    if (holder.timeline.isClipOnLockedTrack(targetClip.clipId)) {
                        holder.postStatusBanner("Unlock track to edit keyframes")
                    } else {
                        holder.timeline.updateClipSpeedCurve(targetClip.clipId, finalCurve)
                    }
                }
                draftSpeedCurve = null
            } else {
                val param = effectiveSelectedParam
                if (param != null) {
                    commitSelectedValueCurve(param, finalCurve, source)
                }
                draftValueCurve = null
                holder.nodeGraph.transientMutationManager.clearAll()
                holder.renderViewState.value?.setTransientOverrides(TransientOverrideMap.EMPTY)
            }
            draftEasing = null
        },
        easing = GraphEditorMath.easingForEditor(previewCurve, clampedSegmentIndex),
        onEasingChanged = { easing ->
            // Live preview only (e.g. spring XY drags): shape the displayed
            // curve via draftEasing; never touch the graph or undo stack here.
            draftEasing = easing
        },
        onEasingCommit = { easing -> commitEasing(easing, "preset") },
        playheadUsProvider = clipLocalPlayhead,
        clipDurationUs = clipDurationUs,
        valueBounds = effectiveSelectedParam?.bounds ?: CurveValueBounds(-1f, 1f),
        selectedKeyIndex = selectedKeyIndex,
        selectedSegmentIndex = clampedSegmentIndex,
        onSelectKey = { selectedKeyIndex = it },
        onSelectSegment = { selectedSegmentIndex = it },
        onSegmentEasingCommit = { segIdx, easing ->
            if (isFilteredEmpty) return@DualModeGraphEditor
            val baseCurve =
                GraphEditorMath.segmentEasingBaseCurve(
                    mode,
                    draftSpeedCurve,
                    resolvedSpeedCurve,
                    draftValueCurve,
                    resolvedValueCurve,
                )
            val finalCurve = CurveGraphBinding.applyEasingToSegment(baseCurve, segIdx, easing)
            if (mode == GraphEditorMode.VELOCITY) {
                clip?.let { target ->
                    if (holder.timeline.isClipOnLockedTrack(target.clipId)) {
                        holder.postStatusBanner("Unlock track to edit keyframes")
                    } else {
                        holder.timeline.updateClipSpeedCurve(target.clipId, finalCurve)
                    }
                }
                draftSpeedCurve = null
            } else {
                val param = effectiveSelectedParam
                if (param != null) {
                    commitSelectedValueCurve(param, finalCurve, "preset")
                }
                draftValueCurve = null
                holder.nodeGraph.transientMutationManager.clearAll()
                holder.renderViewState.value?.setTransientOverrides(TransientOverrideMap.EMPTY)
            }
            draftEasing = null
        },
        onApplyEasingToAll = { easing ->
            if (isFilteredEmpty) return@DualModeGraphEditor
            commitEasing(easing, "preset")
        },
        onScrubPlayhead = { newClipLocal ->
            val c = clip
            if (c != null) {
                holder.playheadUsState.longValue =
                    (c.timelineInUs + newClipLocal).coerceIn(c.timelineInUs, c.timelineInUs + c.durationUs)
            }
        },
        onSeekPlayhead = { newClipLocal ->
            val c = clip
            if (c != null) {
                holder.playheadUsState.longValue =
                    (c.timelineInUs + newClipLocal).coerceIn(c.timelineInUs, c.timelineInUs + c.durationUs)
            }
        },
        paramOptions = paramOptions,
        selectedParam = if (isFilteredEmpty) null else effectiveSelectedParam,
        onSelectParam = { holder.selectedCurveParamState.value = it },
        keyframedOnly = keyframedOnly,
        onToggleKeyframedOnly = { keyframedOnly = !keyframedOnly },
        canMutateKeyframes = !isFilteredEmpty,
        onCopyCurve = {
            if (isFilteredEmpty) return@DualModeGraphEditor
            if (canCopyCurve) {
                holder.copiedCurveState.value = StudioClipboardHelper.copyCurve(currentKind, previewCurve)
                runCatching {
                    Log.i(
                        "KinetixWorkflow",
                        "event=copy_curve kind=$currentKind clipId=${clip?.clipId ?: "none"} " +
                            "keyCount=${previewCurve.keyframes.size} srcDurationUs=$clipDurationUs",
                    )
                }
                holder.postStatusBanner("Copied ${if (mode == GraphEditorMode.VALUE) "value" else "speed"} curve")
            }
        },
        onPasteCurve = {
            if (isFilteredEmpty) return@DualModeGraphEditor
            val targetClipId =
                if (mode == GraphEditorMode.VALUE && effectiveSelectedParam?.kind == CurveTargetKind.NODE_PARAM) {
                    resolveFxTargetClipId(
                        holder.timeline.demoState,
                        holder.selectedClipIdState.value,
                        activeClipProvider(),
                    )
                } else {
                    clip?.clipId
                }
            if (targetClipId != null) {
                if (holder.timeline.isClipOnLockedTrack(targetClipId)) {
                    holder.postStatusBanner("Unlock track to edit keyframes")
                    return@DualModeGraphEditor
                }
                val targetDurationUs =
                    holder.timeline.demoState
                        .activeComposition()
                        .clips[targetClipId]
                        ?.durationUs
                        ?: clipDurationUs
                val pasted =
                    StudioClipboardHelper.pasteCurve(holder.copiedCurveState.value, currentKind, targetDurationUs)
                if (pasted != null) {
                    // Clear every local draft/override so the graph refreshes next frame.
                    draftValueCurve = null
                    draftSpeedCurve = null
                    draftEasing = null
                    holder.nodeGraph.transientMutationManager.clearAll()
                    holder.renderViewState.value?.setTransientOverrides(TransientOverrideMap.EMPTY)
                    val committed =
                        if (mode == GraphEditorMode.VELOCITY) {
                            holder.timeline.updateClipSpeedCurve(targetClipId, pasted)
                            true
                        } else {
                            val param = effectiveSelectedParam
                            if (param != null) commitSelectedValueCurve(param, pasted, "paste") else false
                        }
                    if (committed) {
                        val easings = pasted.keyframes.joinToString(",") { it.easing::class.simpleName.orEmpty() }
                        runCatching {
                            Log.i(
                                "KinetixWorkflow",
                                "event=paste_curve kind=$currentKind targetClipId=$targetClipId " +
                                    "targetDurationUs=$targetDurationUs keyCount=${pasted.keyframes.size} " +
                                    "minTimeUs=${pasted.keyframes.first().timeUs} " +
                                    "maxTimeUs=${pasted.keyframes.last().timeUs} easings=$easings",
                            )
                        }
                        holder.postStatusBanner("Pasted curve")
                    }
                }
            }
        },
        canCopyCurve = canCopyCurve,
        canPasteCurve = canPasteCurve,
        onResetSpeedToConstant =
            if ((
                    mode == GraphEditorMode.VELOCITY ||
                        (effectiveSelectedParam?.kind == CurveTargetKind.SPEED_CHANNEL && !isFilteredEmpty)
                ) &&
                clip != null
            ) {
                {
                    if (holder.timeline.isClipOnLockedTrack(clip.clipId)) {
                        holder.postStatusBanner("Unlock track to edit speed curve")
                        return@DualModeGraphEditor
                    }
                    draftSpeedCurve = null
                    draftValueCurve = null
                    draftEasing = null
                    holder.timeline.resetClipSpeedToConstant(clip.clipId, 1f)
                }
            } else {
                null
            },
        emptyMessage =
            when {
                isFilteredEmpty && allParamOptions.isNotEmpty() -> {
                    "No keyframes on this clip yet. Switch to All Keyframes to select a channel and add keyframes."
                }

                mode == GraphEditorMode.VALUE && paramOptions.isEmpty() -> {
                    "Add an FX to animate value curves."
                }

                mode == GraphEditorMode.VALUE && effectiveSelectedParam == null -> {
                    "Select a parameter to edit its curve."
                }

                mode == GraphEditorMode.VELOCITY && clip == null -> {
                    "Select a clip to edit its speed curve."
                }

                displayCurve.keyframes.isEmpty() -> {
                    "No keyframes on this curve yet. Tap + Key to add one."
                }

                else -> {
                    null
                }
            },
    )
}

@Composable
internal fun StudioTimelineDeck(
    modifier: Modifier,
    holder: StudioStateHolder,
    minTouchTarget: Dp,
    activeClipProvider: () -> ScheduledClip?,
    effectiveNodeGraph: NodeGraph = holder.nodeGraph.nodeStudioGraphState.value ?: demoClipGraph(),
    timelinePanel: @Composable (Modifier) -> Unit,
) {
    // TASK-013C D-01: the Timeline is the permanent full-height default. Curve and
    // mask now open through the BSP pane router (focusOrSwapWorkspacePane), so the
    // warm-mounted lower-deck panes are gone and the Viewport never resizes.
    Box(modifier) {
        timelinePanel(Modifier.fillMaxSize())
    }
}

/** TASK-008A §3: compact 36.dp contextual header with a >= 44.dp "Done" target. */
@Composable
internal fun LowerDeckContextualHeader(
    title: String,
    onDone: () -> Unit,
    onReset: (() -> Unit)? = null,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 36.dp)
                .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val pillShape = RoundedCornerShape(StudioShapeTokens.radiusPill)
        Text(
            text = title,
            color = LocalKinetixColors.current.inkPrimary,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (onReset != null) {
            Box(
                modifier =
                    Modifier
                        .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                        .clip(pillShape)
                        .background(LocalKinetixColors.current.surfaceControl, pillShape)
                        .semantics { contentDescription = "Reset clip transform" }
                        .clickable(role = Role.Button) { onReset() }
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Reset",
                    color = LocalKinetixColors.current.inkPrimary,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
        }
        Box(
            modifier =
                Modifier
                    .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                    .clip(pillShape)
                    .background(LocalKinetixColors.current.accentPrimary, pillShape)
                    .clickable(role = Role.Button) { onDone() }
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Done",
                color = LocalKinetixColors.current.canvas,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun StudioTimelinePanel(
    modifier: Modifier,
    holder: StudioStateHolder,
    project: TimelineProjectUi,
    thumbnails: Map<String, ImageBitmap> = emptyMap(),
    waveforms: Map<String, FloatArray>,
    compactChrome: Boolean,
    minTouchTarget: Dp,
    focusMode: StudioFocusMode,
    onToggleFocusMode: () -> Unit,
    playheadUsProvider: () -> Long,
    audioPositionUsProvider: () -> Long?,
    layoutMode: StudioLayoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
    formFactor: StudioFormFactor = StudioFormFactor.STANDARD_PORTRAIT,
    filmstripCache: FilmstripLruCache? = null,
    filmstripRevisionProvider: () -> Int = { 0 },
    clipSourcePaths: Map<String, String> = emptyMap(),
) {
    val timeline = holder.timeline
    val context = LocalContext.current
    val portraitInspector =
        formFactor == StudioFormFactor.COMPACT_PORTRAIT || formFactor == StudioFormFactor.STANDARD_PORTRAIT
    val openInspectorPill: (Int) -> Unit = { pill ->
        holder.inspectorHalfSheetTabState.intValue = pill
        if (portraitInspector) {
            holder.showInspectorHalfSheetState.value = true
        } else {
            holder.bspController.focusOrSwapWorkspacePane(WorkspacePaneType.INSPECTOR_FX)
        }
    }
    val selectedNode =
        holder.selectedClipIdState.value?.let {
            timeline.demoState.activeComposition().clips[it]
        }
    val selectedSourceUri =
        selectedNode?.assetId?.let { timeline.demoState.mediaPool[it]?.uri }
            ?: holder.mediaImport.activeMediaPathState.value
    TimelinePanel(
        project = project,
        playheadUsProvider = playheadUsProvider,
        inPointUs = holder.inPointUsState.longValue,
        outPointUs = holder.outPointUsState.longValue,
        onPlayheadChange = { pts -> holder.playback.onPlayheadChange(pts) },
        isPlaying = holder.playback.isPlayingState.value,
        onPlayingChange = { playing -> holder.playback.setPlaying(playing) },
        muted = holder.playback.mutedState.value,
        onMutedChange = { holder.playback.mutedState.value = it },
        selectedClipId = holder.selectedClipIdState.value,
        onSelectClip = { id ->
            holder.selectedClipIdState.value = id
            if (id == null) {
                // Deterministic deselection evidence (never fires on cold start).
                runCatching { Log.i("KinetixWorkflow", "event=clip_select selectedClipId=null") }
            }
        },
        onRippleTrimClip = { id, newOutUs -> timeline.rippleTrimTo(id, newOutUs) },
        onTrimCommit = { id, newInUs, newOutUs ->
            timeline.commitTrim(id, newInUs, newOutUs, ripple = holder.rippleModeState.value)
        },
        onMoveCommit = { id, newStartUs -> timeline.commitMove(id, newStartUs) },
        onMoveToTrackCommit = { id, targetTrackId, newStartUs ->
            timeline.commitMove(id, newStartUs, targetTrackId)
        },
        previewTrimBounds = { clipId, newInUs, newOutUs ->
            resolveTrimPreviewBounds(
                before = timeline.demoState,
                clipId = clipId,
                newInUs = newInUs,
                newOutUs = newOutUs,
                ripple = holder.rippleModeState.value,
            )
        },
        previewMoveBounds = { clipId, newStartUs ->
            val before = timeline.demoState
            val updated = ProjectEditor.moveClip(before, clipId, newStartUs)
            val target = updated.activeComposition().clips[clipId]
            if (target != null) {
                TimelineDragBounds(
                    target.timelineInUs,
                    target.timelineOutUs,
                    changedPeerOverrides(before, updated, clipId),
                )
            } else {
                null
            }
        },
        overlapCountProvider = { timeline.overlapCount() },
        undoStackDepthProvider = { timeline.undoStackDepth },
        onSlipClip = { id, delta -> timeline.slipClip(id, delta) },
        onSlideClip = { id, delta -> timeline.slideClip(id, delta) },
        onSplitClip = { id -> timeline.splitClip(id, holder.playheadUsState.longValue) },
        onSplitAll = { timeline.splitAll(holder.playheadUsState.longValue) },
        onAddMarker = { timeline.addMarker(holder.playheadUsState.longValue) },
        onDeleteClip = { id ->
            timeline.deleteClip(
                id,
                ripple = holder.rippleModeState.value,
                syncAllTracks = holder.syncLockState.value,
            )
            val maxUs = timeline.demoState.activeComposition().durationUs()
            if (holder.playheadUsState.longValue > maxUs) {
                holder.playback.onPlayheadChange(maxUs)
            }
        },
        onDetachAudio = { id -> timeline.detachAudio(id) },
        // TASK-009A §1.4: BOTH the pill and Key.D share the same real extraction
        // launcher; the ROOT app scope (media.scope) survives workspace swaps.
        onExtractAudio = { clipId ->
            launchAudioExtraction(holder, context, holder.mediaImport.scope, clipId)
        },
        isExtractingAudio = holder.isExtractingAudioState.value,
        canExtractAudio = selectedNode?.payload is VideoClipPayload && !selectedSourceUri.isNullOrBlank(),
        hasExtractedAudioForSelection =
            selectedNode != null &&
                ExtractedAudioProjectHelper.hasExtractedAudio(timeline.demoState, selectedNode.clipId),
        // TASK-009A §2.3: contextual per-clip FX clipboard.
        canCopyFx =
            selectedNode != null &&
                StudioClipboardHelper.copyFxFromClip(timeline.demoState, selectedNode.clipId) != null,
        copiedFxSummary = holder.copiedFxStackState.value?.summary,
        onCopyFx = { id ->
            val copied = StudioClipboardHelper.copyFxFromClip(timeline.demoState, id)
            if (copied != null) {
                holder.copiedFxStackState.value = copied
                runCatching {
                    Log.i(
                        "KinetixWorkflow",
                        "event=copy_fx clipId=$id " +
                            "fxCount=${copied.nodeGraph?.let(StudioClipboardHelper::countEffects) ?: 0} " +
                            "hasTransform=${copied.transform != null} summary=${copied.summary}",
                    )
                }
                holder.postStatusBanner("Copied ${copied.summary}")
            } else {
                holder.postStatusBanner("No FX or transform to copy")
            }
        },
        onPasteFx = { id ->
            val copied = holder.copiedFxStackState.value
            if (copied != null) {
                val pasted = holder.timeline.pasteFxToClip(id, copied)
                if (pasted) {
                    if (id == holder.selectedClipIdState.value && copied.nodeGraph != null) {
                        syncNodeGraphFromClip(holder.nodeGraph, copied.nodeGraph)
                    }
                    runCatching {
                        Log.i(
                            "KinetixWorkflow",
                            "event=paste_fx targetClipId=$id " +
                                "fxCount=${copied.nodeGraph?.let(StudioClipboardHelper::countEffects) ?: 0} " +
                                "hasTransform=${copied.transform != null} summary=${copied.summary}",
                        )
                    }
                    holder.postStatusBanner("Pasted ${copied.summary}")
                }
            }
        },
        thumbnails = thumbnails,
        waveforms = waveforms,
        markers = timeline.demoState.markers,
        compactChrome = compactChrome,
        beatMarkersUs = holder.beatMarkersUsState.value,
        showBeatMarkers = holder.showBeatMarkersState.value,
        beatSnapEnabled = holder.beatSnapEnabledState.value,
        layoutMode = layoutMode,
        formFactor = formFactor,
        showInlineSelectionBar = true,
        contextualBarMinTouchTarget = minTouchTarget.coerceAtLeast(48.dp),
        filmstripCache = filmstripCache,
        filmstripRevisionProvider = filmstripRevisionProvider,
        clipSourcePaths = clipSourcePaths,
        onOpenTransform = { openInspectorPill(1) },
        onOpenCurve = {
            holder.sidePanelTabState.intValue = CURVE_TAB
            holder.bspController.focusOrSwapWorkspacePane(WorkspacePaneType.CURVE_EDITOR)
        },
        onOpenMask = { openInspectorPill(2) },
        onOpenFx = { openInspectorPill(0) },
        onOpenColor = { openInspectorPill(2) },
        onOpenNodeStudio = { holder.bspController.focusOrSwapWorkspacePane(WorkspacePaneType.NODE_STUDIO) },
        onImportMedia = { holder.showMediaState.value = true },
        onAddTrack = { timeline.addTrack(it) },
        rippleMode = holder.rippleModeState.value,
        onToggleRippleMode = { holder.rippleModeState.value = !holder.rippleModeState.value },
        syncLock = holder.syncLockState.value,
        onToggleSyncLock = { holder.syncLockState.value = !holder.syncLockState.value },
        snapEnabled = holder.beatSnapEnabledState.value,
        onToggleSnap = { holder.beatSnapEnabledState.value = !holder.beatSnapEnabledState.value },
        loopEnabled = holder.outPointUsState.longValue > holder.inPointUsState.longValue,
        onToggleLoop = {
            if (holder.outPointUsState.longValue > holder.inPointUsState.longValue) {
                holder.inPointUsState.longValue = 0L
                holder.outPointUsState.longValue = 0L
            } else {
                holder.inPointUsState.longValue = 0L
                holder.outPointUsState.longValue = project.durationUs
            }
        },
        onToggleTrackMute = { trackId ->
            if (timeline.toggleTrackMute(trackId)) {
                val track =
                    timeline.demoState
                        .activeComposition()
                        .tracks
                        .firstOrNull { it.trackId == trackId }
                holder.postStatusBanner(if (track?.isMuted == true) "Track muted" else "Track unmuted")
            }
        },
        onToggleTrackSolo = { trackId ->
            if (timeline.toggleTrackSolo(trackId)) {
                val track =
                    timeline.demoState
                        .activeComposition()
                        .tracks
                        .firstOrNull { it.trackId == trackId }
                holder.postStatusBanner(if (track?.isSolo == true) "Track soloed" else "Track unsoloed")
            }
        },
        onToggleTrackLock = { trackId ->
            if (timeline.toggleTrackLock(trackId)) {
                holder.postStatusBanner(if (timeline.isTrackLocked(trackId)) "Track locked" else "Track unlocked")
            }
        },
        onToggleTrackShy = { trackId -> timeline.toggleTrackShy(trackId) },
        onReorderTrack = { from, to -> timeline.reorderTrack(from, to) },
        onToggleClipMute = { clipId -> timeline.toggleClipMute(clipId) },
        onCycleClipSpeed = { clipId ->
            timeline.cycleClipSpeed(clipId)?.let { rate ->
                holder.postStatusBanner("Speed ${if (rate % 1f == 0f) "${rate.toInt()}x" else "${rate}x"}")
            }
        },
        onDeleteTrack = { trackId ->
            when {
                timeline.isTrackLocked(trackId) -> {
                    holder.postStatusBanner("Unlock track to delete")
                }

                timeline.demoState
                    .activeComposition()
                    .tracks.size <= 1 -> {
                    holder.postStatusBanner("Cannot delete the last track")
                }

                timeline.deleteTrack(trackId) -> {
                    val maxUs =
                        timeline.demoState
                            .activeComposition()
                            .durationUs()
                            .coerceAtLeast(0L)
                    if (holder.playheadUsState.longValue > maxUs) {
                        holder.playback.onPlayheadChange(maxUs)
                    }
                    if (holder.outPointUsState.longValue > maxUs) {
                        val clampedIn = holder.inPointUsState.longValue.coerceIn(0L, maxUs)
                        if (maxUs <= clampedIn) {
                            holder.inPointUsState.longValue = 0L
                            holder.outPointUsState.longValue = 0L
                        } else {
                            holder.inPointUsState.longValue = clampedIn
                            holder.outPointUsState.longValue = maxUs
                        }
                    }
                    holder.postStatusBanner("Track deleted")
                }
            }
        },
        modifier = modifier.clip(RoundedCornerShape(StudioShapeTokens.radiusMd)),
    )
}

/**
 * Peer overrides for a drag preview: every other clip whose timeline span changed
 * between [before] and [updated], keyed by clip id.
 */
private fun changedPeerOverrides(
    before: ProjectState,
    updated: ProjectState,
    clipId: String,
): Map<String, Pair<Long, Long>> =
    updated
        .activeComposition()
        .clips
        .values
        .filter { it.clipId != clipId }
        .mapNotNull { c ->
            val orig = before.activeComposition().clips[c.clipId]
            if (orig != null &&
                (orig.timelineInUs != c.timelineInUs || orig.timelineOutUs != c.timelineOutUs)
            ) {
                c.clipId to (c.timelineInUs to c.timelineOutUs)
            } else {
                null
            }
        }.toMap()

/**
 * Ripple-aware trim preview mirroring [com.kinetix3d.ui.state.TimelineEditCoordinator.commitTrim]:
 * a ripple out-trim shifts downstream peers live and outward ripple-extends are no
 * longer blocked by the right neighbor.
 */
internal fun resolveTrimPreviewBounds(
    before: ProjectState,
    clipId: String,
    newInUs: Long,
    newOutUs: Long,
    ripple: Boolean,
): TimelineDragBounds? {
    val origClip = before.activeComposition().clips[clipId]
    val onlyOutChanged = origClip != null && newInUs == origClip.timelineInUs && newOutUs != origClip.timelineOutUs
    val updated =
        if (ripple && onlyOutChanged) {
            ProjectEditor.rippleTrimOut(before, clipId, newOutUs)
        } else {
            ProjectEditor.trimClip(before, clipId, newInUs, newOutUs)
        }
    val target = updated.activeComposition().clips[clipId] ?: return null
    return TimelineDragBounds(
        startUs = target.timelineInUs,
        endUs = target.timelineOutUs,
        peerOverrides = changedPeerOverrides(before, updated, clipId),
    )
}

/**
 * Collision-honest cross-track move preview: [TimelineDragBounds.targetTrackId] is the
 * clip's resolved track after [ProjectEditor.moveClipToTrack] (the source track when the
 * hovered destination is occupied, the destination when it is free), so the ghost
 * matches the commit 1:1.
 */
internal fun resolveMoveToTrackBounds(
    before: ProjectState,
    clipId: String,
    targetTrackId: String,
    newStartUs: Long,
): TimelineDragBounds? {
    val updated = ProjectEditor.moveClipToTrack(before, clipId, targetTrackId, newStartUs)
    val target = updated.activeComposition().clips[clipId] ?: return null
    return TimelineDragBounds(
        startUs = target.timelineInUs,
        endUs = target.timelineOutUs,
        peerOverrides = changedPeerOverrides(before, updated, clipId),
        targetTrackId = target.trackId,
    )
}
