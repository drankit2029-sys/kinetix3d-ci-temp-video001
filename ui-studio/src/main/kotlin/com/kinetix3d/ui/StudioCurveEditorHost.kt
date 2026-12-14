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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.kinetix3d.evaluator.KeyframeEvaluator
import com.kinetix3d.media.AudioTrackExtractor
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
import com.kinetix3d.ui.state.FilmstripLruCache
import com.kinetix3d.ui.state.NodeGraphCoordinator
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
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

/**
 * Shared curve-editor host for both curve call sites (tablet side panel and
 * phone lower deck). VALUE mode drives live redraws through a transient
 * override and commits the real ParamChannel curve once on release; VELOCITY
 * mode holds drags in a local draft and commits the clip speed curve once.
 */
@Composable
internal fun StudioCurveEditorHost(
    modifier: Modifier,
    holder: StudioStateHolder,
    effectiveNodeGraph: NodeGraph,
    activeClipProvider: () -> ScheduledClip?,
) {
    val mode = holder.graphEditorModeState.value
    val selectedParam = holder.selectedCurveParamState.value
    val paramOptions =
        remember(effectiveNodeGraph, holder.selectedClipIdState.value ?: activeClipProvider()?.clipId) {
            val cid = holder.selectedClipIdState.value ?: activeClipProvider()?.clipId ?: ""
            (if (cid.isNotEmpty()) CurveGraphBinding.listTransformTargets(cid) else emptyList()) +
                CurveGraphBinding.listEditableParams(effectiveNodeGraph)
        }
    val clipId = holder.selectedClipIdState.value ?: activeClipProvider()?.clipId ?: ""
    val clip =
        holder.timeline.demoState
            .activeComposition()
            .clips[clipId]
    val clipDurationUs = clip?.durationUs ?: 1_000_000L
    // TASK-009A §2.2: a stale parameter (e.g. after Copy/Paste FX replaced the graph)
    // must render the honest empty state instead of a flat dummy curve.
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
                    effectiveNodeGraph.nodes.containsKey(param.nodeId)
                }
            }
        }
    LaunchedEffect(effectiveNodeGraph, clip?.clipId, selectedParam) {
        if (selectedParam != null && validSelectedParam == null) {
            holder.selectedCurveParamState.value = null
        }
    }
    var selectedSegmentIndex by remember(validSelectedParam, clip?.clipId, mode) { mutableIntStateOf(0) }
    var selectedKeyIndex by remember(validSelectedParam, clip?.clipId, mode) { mutableIntStateOf(0) }
    val currentKind =
        if (mode == GraphEditorMode.VALUE) CurveClipboardKind.VALUE else CurveClipboardKind.VELOCITY

    // Live-drag drafts: VALUE mirrors the transient override preview, VELOCITY
    // holds edits locally so applyEdit never fires per Move frame.
    var draftValueCurve by remember(validSelectedParam, clip?.clipId) { mutableStateOf<KeyframeCurve<Float>?>(null) }
    var draftSpeedCurve by remember(clip?.clipId, clip?.timeRemap) {
        mutableStateOf<KeyframeCurve<Float>?>(null)
    }
    // Live easing preview (spring XY drags): shapes the displayed curve only;
    // the graph/speed commit fires once on release via onEasingCommit below.
    var draftEasing by remember(validSelectedParam, clip?.clipId) {
        mutableStateOf<com.kinetix3d.model.Easing?>(null)
    }

    val resolvedValueCurve =
        when (validSelectedParam?.kind) {
            CurveTargetKind.TRANSFORM_CHANNEL -> {
                CurveGraphBinding.resolveTransformCurve(
                    transform = clip?.transform ?: TransformBlock(),
                    channelKey = validSelectedParam.paramKey,
                    clipDurationUs = clipDurationUs,
                )
            }

            CurveTargetKind.NODE_PARAM -> {
                CurveGraphBinding.resolveValueCurve(effectiveNodeGraph, validSelectedParam, clipDurationUs)
            }

            null -> {
                KeyframeCurve(
                    listOf(
                        Keyframe(0L, 0f, com.kinetix3d.model.Easing.Linear),
                        Keyframe(clipDurationUs.coerceAtLeast(1_000_000L), 0f, com.kinetix3d.model.Easing.Linear),
                    ),
                )
            }
        }
    val resolvedSpeedCurve =
        clip?.let { CurveGraphBinding.resolveSpeedCurve(it) }
            ?: KeyframeCurve(
                listOf(
                    Keyframe(0L, 1f, com.kinetix3d.model.Easing.Linear),
                    Keyframe(1_000_000L, 1f, com.kinetix3d.model.Easing.Linear),
                ),
            )
    val displayCurve =
        if (mode == GraphEditorMode.VELOCITY) {
            draftSpeedCurve ?: resolvedSpeedCurve
        } else {
            draftValueCurve ?: resolvedValueCurve
        }
    val clampedSegmentIndex = selectedSegmentIndex.coerceIn(0, (displayCurve.keyframes.lastIndex - 1).coerceAtLeast(0))
    val previewCurve =
        draftEasing?.let { CurveGraphBinding.applyEasingToSegment(displayCurve, clampedSegmentIndex, it) }
            ?: displayCurve
    val canCopyCurve = clip != null && (mode == GraphEditorMode.VELOCITY || validSelectedParam != null)
    val canPasteCurve = holder.copiedCurveState.value?.kind == currentKind && canCopyCurve

    DualModeGraphEditor(
        modifier = modifier,
        mode = mode,
        onModeChange = { nextMode ->
            holder.graphEditorModeState.value = nextMode
            val nextKind =
                if (nextMode == GraphEditorMode.VALUE) CurveClipboardKind.VALUE else CurveClipboardKind.VELOCITY
            val nextCanCopy = clip != null && (nextMode == GraphEditorMode.VELOCITY || validSelectedParam != null)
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
                val param = validSelectedParam
                if (param != null) {
                    val clipLocalPtsUs =
                        clip?.let { (holder.playheadUsState.longValue - it.timelineInUs).coerceIn(0L, it.durationUs) }
                            ?: 0L
                    val evaluated = KeyframeEvaluator.evaluateFloat(updated, clipLocalPtsUs)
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
                    holder.timeline.updateClipSpeedCurve(targetClip.clipId, finalCurve)
                }
                draftSpeedCurve = null
            } else {
                val param = validSelectedParam
                if (param != null) {
                    when (param.kind) {
                        CurveTargetKind.TRANSFORM_CHANNEL -> {
                            holder.timeline.updateClipTransformCurve(param.nodeId, param.paramKey, finalCurve)
                        }

                        CurveTargetKind.NODE_PARAM -> {
                            val updatedGraph = CurveGraphBinding.commitValueCurve(effectiveNodeGraph, param, finalCurve)
                            holder.nodeGraph.applyPreset(updatedGraph)
                            resolveFxTargetClipId(
                                holder.timeline.demoState,
                                holder.selectedClipIdState.value,
                                activeClipProvider(),
                            )?.let { fxTargetId ->
                                holder.timeline.updateClipNodeGraph(fxTargetId, updatedGraph, "Value curve saved")
                            }
                        }
                    }
                    runCatching {
                        Log.i(
                            "KinetixWorkflow",
                            "event=curve_commit clipId=${param.nodeId} channel=${param.paramKey} source=$source",
                        )
                    }
                }
                draftValueCurve = null
                holder.nodeGraph.transientMutationManager.clearAll()
                holder.renderViewState.value?.setTransientOverrides(TransientOverrideMap.EMPTY)
            }
            draftEasing = null
        },
        easing =
            if (displayCurve.keyframes.size >=
                2
            ) {
                displayCurve.segmentEasing(clampedSegmentIndex)
            } else {
                com.kinetix3d.model.Easing.Linear
            },
        onEasingChanged = { easing ->
            // Live preview only (e.g. spring XY drags): shape the displayed
            // curve via draftEasing; never touch the graph or undo stack here.
            draftEasing = easing
        },
        onEasingCommit = { easing ->
            if (mode == GraphEditorMode.VELOCITY) {
                val targetClip = clip
                val finalCurve =
                    CurveGraphBinding.applyEasingToCurve(draftSpeedCurve ?: resolvedSpeedCurve, easing)
                if (targetClip != null) {
                    holder.timeline.updateClipSpeedCurve(targetClip.clipId, finalCurve)
                }
                draftSpeedCurve = null
            } else {
                val param = validSelectedParam
                if (param != null) {
                    val finalCurve =
                        CurveGraphBinding.applyEasingToCurve(draftValueCurve ?: resolvedValueCurve, easing)
                    val updatedGraph = CurveGraphBinding.commitValueCurve(effectiveNodeGraph, param, finalCurve)
                    holder.nodeGraph.applyPreset(updatedGraph)
                    resolveFxTargetClipId(
                        holder.timeline.demoState,
                        holder.selectedClipIdState.value,
                        activeClipProvider(),
                    )?.let { fxTargetId ->
                        holder.timeline.updateClipNodeGraph(fxTargetId, updatedGraph, "Value curve saved")
                    }
                }
                draftValueCurve = null
                holder.nodeGraph.transientMutationManager.clearAll()
                holder.renderViewState.value?.setTransientOverrides(TransientOverrideMap.EMPTY)
            }
            draftEasing = null
        },
        playheadUsProvider = {
            val c = clip
            if (c != null) (holder.playheadUsState.longValue - c.timelineInUs).coerceIn(0L, c.durationUs) else 0L
        },
        clipDurationUs = clipDurationUs,
        valueBounds = validSelectedParam?.bounds ?: CurveValueBounds(-1f, 1f),
        selectedKeyIndex = selectedKeyIndex,
        selectedSegmentIndex = clampedSegmentIndex,
        onSelectKey = { selectedKeyIndex = it },
        onSelectSegment = { selectedSegmentIndex = it },
        onSegmentEasingCommit = { segIdx, easing ->
            val baseCurve =
                draftValueCurve ?: (if (mode == GraphEditorMode.VELOCITY) resolvedSpeedCurve else resolvedValueCurve)
            val finalCurve = CurveGraphBinding.applyEasingToSegment(baseCurve, segIdx, easing)
            if (mode == GraphEditorMode.VELOCITY) {
                clip?.let { holder.timeline.updateClipSpeedCurve(it.clipId, finalCurve) }
                draftSpeedCurve = null
            } else {
                val param = validSelectedParam
                if (param != null) {
                    when (param.kind) {
                        CurveTargetKind.TRANSFORM_CHANNEL -> {
                            holder.timeline.updateClipTransformCurve(param.nodeId, param.paramKey, finalCurve)
                        }

                        CurveTargetKind.NODE_PARAM -> {
                            val updatedGraph = CurveGraphBinding.commitValueCurve(effectiveNodeGraph, param, finalCurve)
                            holder.nodeGraph.applyPreset(updatedGraph)
                            resolveFxTargetClipId(
                                holder.timeline.demoState,
                                holder.selectedClipIdState.value,
                                activeClipProvider(),
                            )?.let { fxId ->
                                holder.timeline.updateClipNodeGraph(fxId, updatedGraph, "Value curve saved")
                            }
                        }
                    }
                    runCatching {
                        Log.i(
                            "KinetixWorkflow",
                            "event=curve_commit clipId=${param.nodeId} channel=${param.paramKey} source=preset",
                        )
                    }
                }
                draftValueCurve = null
                holder.nodeGraph.transientMutationManager.clearAll()
                holder.renderViewState.value?.setTransientOverrides(TransientOverrideMap.EMPTY)
            }
            draftEasing = null
        },
        onApplyEasingToAll = { easing ->
            val baseCurve =
                draftValueCurve ?: (if (mode == GraphEditorMode.VELOCITY) resolvedSpeedCurve else resolvedValueCurve)
            val finalCurve = CurveGraphBinding.applyEasingToCurve(baseCurve, easing)
            if (mode == GraphEditorMode.VELOCITY) {
                clip?.let { holder.timeline.updateClipSpeedCurve(it.clipId, finalCurve) }
                draftSpeedCurve = null
            } else {
                val param = validSelectedParam
                if (param != null) {
                    when (param.kind) {
                        CurveTargetKind.TRANSFORM_CHANNEL -> {
                            holder.timeline.updateClipTransformCurve(param.nodeId, param.paramKey, finalCurve)
                        }

                        CurveTargetKind.NODE_PARAM -> {
                            val updatedGraph = CurveGraphBinding.commitValueCurve(effectiveNodeGraph, param, finalCurve)
                            holder.nodeGraph.applyPreset(updatedGraph)
                            resolveFxTargetClipId(
                                holder.timeline.demoState,
                                holder.selectedClipIdState.value,
                                activeClipProvider(),
                            )?.let { fxId ->
                                holder.timeline.updateClipNodeGraph(fxId, updatedGraph, "Value curve saved")
                            }
                        }
                    }
                    runCatching {
                        Log.i(
                            "KinetixWorkflow",
                            "event=curve_commit clipId=${param.nodeId} channel=${param.paramKey} source=preset",
                        )
                    }
                }
                draftValueCurve = null
                holder.nodeGraph.transientMutationManager.clearAll()
                holder.renderViewState.value?.setTransientOverrides(TransientOverrideMap.EMPTY)
            }
            draftEasing = null
        },
        onScrubPlayhead = { newClipLocal ->
            val c = clip
            if (c !=
                null
            ) {
                holder.playheadUsState.longValue =
                    (c.timelineInUs + newClipLocal).coerceIn(c.timelineInUs, c.timelineInUs + c.durationUs)
            }
        },
        onSeekPlayhead = { newClipLocal ->
            val c = clip
            if (c !=
                null
            ) {
                holder.playheadUsState.longValue =
                    (c.timelineInUs + newClipLocal).coerceIn(c.timelineInUs, c.timelineInUs + c.durationUs)
            }
        },
        paramOptions = paramOptions,
        selectedParam = validSelectedParam,
        onSelectParam = { holder.selectedCurveParamState.value = it },
        onCopyCurve = {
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
            val targetClipId =
                if (mode == GraphEditorMode.VALUE) {
                    resolveFxTargetClipId(
                        holder.timeline.demoState,
                        holder.selectedClipIdState.value,
                        activeClipProvider(),
                    )
                } else {
                    clip?.clipId
                }
            if (targetClipId != null) {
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
                    if (mode == GraphEditorMode.VELOCITY) {
                        holder.timeline.updateClipSpeedCurve(targetClipId, pasted)
                    } else {
                        val param = validSelectedParam
                        if (param != null) {
                            when (param.kind) {
                                CurveTargetKind.TRANSFORM_CHANNEL -> {
                                    holder.timeline.updateClipTransformCurve(param.nodeId, param.paramKey, pasted)
                                    runCatching {
                                        Log.i(
                                            "KinetixWorkflow",
                                            "event=curve_commit clipId=${param.nodeId} channel=${param.paramKey} source=paste",
                                        )
                                    }
                                }

                                CurveTargetKind.NODE_PARAM -> {
                                    val updatedGraph =
                                        CurveGraphBinding.commitValueCurve(
                                            effectiveNodeGraph,
                                            param,
                                            pasted,
                                        )
                                    holder.nodeGraph.applyPreset(updatedGraph)
                                    holder.timeline.updateClipNodeGraph(
                                        targetClipId,
                                        updatedGraph,
                                        "Value curve pasted",
                                    )
                                }
                            }
                        }
                    }
                    val easings = pasted.keyframes.joinToString(",") { it.easing::class.simpleName.orEmpty() }
                    runCatching {
                        Log.i(
                            "KinetixWorkflow",
                            "event=paste_curve kind=$currentKind targetClipId=$targetClipId " +
                                "targetDurationUs=$targetDurationUs keyCount=${pasted.keyframes.size} " +
                                "minTimeUs=${pasted.keyframes.first().timeUs} " +
                                "maxTimeUs=${pasted.keyframes.last().timeUs} " +
                                "easings=$easings",
                        )
                    }
                    holder.postStatusBanner("Pasted curve")
                }
            }
        },
        canCopyCurve = canCopyCurve,
        canPasteCurve = canPasteCurve,
        onResetSpeedToConstant =
            if (mode == GraphEditorMode.VELOCITY && clip != null) {
                {
                    draftSpeedCurve = null
                    draftEasing = null
                    holder.timeline.resetClipSpeedToConstant(clip.clipId, 1f)
                }
            } else {
                null
            },
        emptyMessage =
            when {
                mode == GraphEditorMode.VALUE && paramOptions.isEmpty() -> {
                    "Add an FX to animate value curves."
                }

                mode == GraphEditorMode.VALUE && validSelectedParam == null -> {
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
    // TASK-008A §3: the Timeline is the permanent full-height default (no
    // [Timeline | Trackpad | Curve] segmented bar, no blank void below the
    // tabs). Transform/Curve open warm-mounted CONTEXTUAL panes (placement-
    // phase parked offscreen while inactive) over it from the selected
    // clip's action bar; "Done" returns to the full-height Timeline.
    // PlaybackClock stays hoisted, so opening a pane never halts playback.
    // DebugAutomationConfig.openTrackpad/openGraphEditor still set
    // lowerDeckTabState directly (preserved hooks).
    val activeTab = holder.lowerDeckTabState.intValue
    val trackpadClipId = holder.selectedClipIdState.value ?: activeClipProvider()?.clipId ?: ""
    val selectedClipNode =
        holder.timeline.demoState
            .activeComposition()
            .clips[trackpadClipId]
    val trackpadTransform = selectedClipNode?.transform ?: TransformBlock()
    val contextualClipName =
        selectedClipNode?.assetId?.let {
            holder.timeline.demoState.mediaPool[it]
                ?.displayName()
        }
            ?: selectedClipNode?.clipId
            ?: "clip"
    Box(modifier) {
        // Permanent full-height Timeline at (0, 0): ruler + track headers +
        // clips + playhead always visible by default, never occluded by a
        // hidden sibling (inactive panes are parked at y = 100_000, z -1).
        Box(Modifier.fillMaxSize()) {
            timelinePanel(Modifier.fillMaxSize())
        }
        // Contextual Transform (OmniTrackpadDeck), warm-mounted offscreen.
        val trackpadActive = activeTab == LOWER_DECK_TRACKPAD
        Box(
            Modifier
                .fillMaxSize()
                .zIndex(if (trackpadActive) 10f else -1f)
                .layout { measurable, constraints ->
                    val p = measurable.measure(constraints)
                    layout(p.width, p.height) {
                        p.placeRelative(0, if (trackpadActive) 0 else 100_000)
                    }
                }.background(LocalKinetixColors.current.canvas),
        ) {
            Column(Modifier.fillMaxSize()) {
                LowerDeckContextualHeader(
                    title = "Transform · $contextualClipName",
                    onDone = { holder.lowerDeckTabState.intValue = LOWER_DECK_TIMELINE },
                    onReset = {
                        val resetClipId = holder.selectedClipIdState.value ?: activeClipProvider()?.clipId ?: ""
                        holder.nodeGraph.transientMutationManager.clearAll()
                        holder.renderViewState.value?.setTransientOverrides(TransientOverrideMap.EMPTY)
                        holder.previewAxisLockState.value = AxisLock.NONE
                        if (resetClipId.isNotEmpty()) {
                            holder.timeline.resetClipTransform(resetClipId)
                        }
                    },
                )
                OmniTrackpadDeckHost(
                    modifier = Modifier.fillMaxWidth().weight(1f).padding(8.dp),
                    holder = holder,
                    effectiveNodeGraph = effectiveNodeGraph,
                    activeClipProvider = activeClipProvider,
                    layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                )
            }
        }
        // Contextual Curve (StudioCurveEditorHost), warm-mounted offscreen.
        val curveActive = activeTab == LOWER_DECK_CURVE
        Box(
            Modifier
                .fillMaxSize()
                .zIndex(if (curveActive) 10f else -1f)
                .layout { measurable, constraints ->
                    val p = measurable.measure(constraints)
                    layout(p.width, p.height) {
                        p.placeRelative(0, if (curveActive) 0 else 100_000)
                    }
                }.background(LocalKinetixColors.current.canvas),
        ) {
            Column(Modifier.fillMaxSize()) {
                LowerDeckContextualHeader(
                    title = "Curve · $contextualClipName",
                    onDone = { holder.lowerDeckTabState.intValue = LOWER_DECK_TIMELINE },
                )
                StudioCurveEditorHost(
                    modifier = Modifier.fillMaxWidth().weight(1f).padding(8.dp),
                    holder = holder,
                    effectiveNodeGraph = effectiveNodeGraph,
                    activeClipProvider = activeClipProvider,
                )
            }
        }
        // Contextual Mask (MaskInspectorDeck), warm-mounted offscreen.
        val maskActive = activeTab == LOWER_DECK_MASK
        Box(
            Modifier
                .fillMaxSize()
                .zIndex(if (maskActive) 10f else -1f)
                .layout { measurable, constraints ->
                    val pp = measurable.measure(constraints)
                    layout(pp.width, pp.height) {
                        pp.placeRelative(0, if (maskActive) 0 else 100_000)
                    }
                }.background(LocalKinetixColors.current.canvas),
        ) {
            Column(Modifier.fillMaxSize()) {
                LowerDeckContextualHeader(
                    title = "Mask · $contextualClipName",
                    onDone = { holder.lowerDeckTabState.intValue = LOWER_DECK_TIMELINE },
                )
                MaskInspectorHost(
                    modifier = Modifier.fillMaxWidth().weight(1f).padding(8.dp),
                    holder = holder,
                    effectiveNodeGraph = effectiveNodeGraph,
                    activeClipProvider = activeClipProvider,
                    layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                )
            }
        }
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
        audioPositionUs = audioPositionUsProvider,
        selectedClipId = holder.selectedClipIdState.value,
        onSelectClip = { id ->
            holder.selectedClipIdState.value = id
            if (id == null) {
                // Deterministic deselection evidence (never fires on cold start).
                runCatching { Log.i("KinetixWorkflow", "event=clip_select selectedClipId=null") }
            }
        },
        onTrimClip = { id, start, end ->
            val existing = timeline.demoState.activeComposition().clips[id]
            if (holder.rippleModeState.value && existing != null && start == existing.timelineInUs &&
                end != existing.timelineOutUs
            ) {
                timeline.demoState = ProjectEditor.rippleTrimOut(timeline.demoState, id, end)
            } else {
                timeline.demoState = timeline.demoState.trimClip(id, start, end)
            }
        },
        onTrimStart = { timeline.trimBefore = timeline.demoState },
        onTrimEnd = {
            timeline.commitGesture(timeline.trimBefore, timeline.demoState, null)
            timeline.trimBefore = null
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
                val peers =
                    updated
                        .activeComposition()
                        .clips.values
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
                TimelineDragBounds(target.timelineInUs, target.timelineOutUs, peers)
            } else {
                null
            }
        },
        previewMoveToTrackBounds = { clipId, targetTrackId, newStartUs ->
            resolveMoveToTrackBounds(
                before = timeline.demoState,
                clipId = clipId,
                targetTrackId = targetTrackId,
                newStartUs = newStartUs,
            )
        },
        overlapCountProvider = { timeline.overlapCount() },
        undoStackDepthProvider = { timeline.undoStackDepth },
        onSlipClip = { id, delta -> timeline.slipClip(id, delta) },
        onSlideClip = { id, delta -> timeline.slideClip(id, delta) },
        onSplitClip = { id -> timeline.splitClip(id, holder.playheadUsState.longValue) },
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
        onMoveClipStart = { timeline.moveBefore = timeline.demoState },
        onMoveClip = { id, startUs ->
            timeline.demoState = ProjectEditor.moveClip(timeline.demoState, id, startUs)
        },
        onMoveClipEnd = { id, startUs ->
            val before = timeline.moveBefore
            val updated = ProjectEditor.moveClip(timeline.demoState, id, startUs)
            timeline.commitGesture(before, updated, "moved")
            timeline.moveBefore = null
        },
        thumbnails = thumbnails,
        waveforms = waveforms,
        markers = timeline.demoState.markers,
        compactChrome = compactChrome,
        minTouchTarget = minTouchTarget,
        focusMode = focusMode,
        onToggleFocusMode = onToggleFocusMode,
        beatMarkersUs = holder.beatMarkersUsState.value,
        showBeatMarkers = holder.showBeatMarkersState.value,
        beatSnapEnabled = holder.beatSnapEnabledState.value,
        layoutMode = layoutMode,
        formFactor = formFactor,
        // Portrait renders StudioContextualClipBar in BspWorkspaceShell: skip the
        // duplicate inline action bar and reclaim ~72.dp of track height.
        showInlineSelectionBar = layoutMode != StudioLayoutMode.COMPACT_PORTRAIT,
        filmstripCache = filmstripCache,
        filmstripRevisionProvider = filmstripRevisionProvider,
        clipSourcePaths = clipSourcePaths,
        onOpenTransform = {
            when (layoutMode) {
                StudioLayoutMode.COMPACT_PORTRAIT -> {
                    holder.lowerDeckTabState.intValue = LOWER_DECK_TRACKPAD
                }

                StudioLayoutMode.COMPACT_LANDSCAPE -> {
                    holder.sidePanelTabState.intValue = TRACKPAD_TAB
                    holder.showLandscapeFxDrawerState.value = true
                }

                else -> {
                    holder.sidePanelTabState.intValue = TRACKPAD_TAB
                }
            }
        },
        onOpenCurve = {
            when (layoutMode) {
                StudioLayoutMode.COMPACT_PORTRAIT -> {
                    holder.lowerDeckTabState.intValue = LOWER_DECK_CURVE
                }

                StudioLayoutMode.COMPACT_LANDSCAPE -> {
                    holder.sidePanelTabState.intValue = CURVE_TAB
                    holder.showLandscapeFxDrawerState.value = true
                }

                else -> {
                    holder.sidePanelTabState.intValue = CURVE_TAB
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
        onAddTrack = { timeline.addTrack(it) },
        rippleMode = holder.rippleModeState.value,
        onToggleRippleMode = { holder.rippleModeState.value = !holder.rippleModeState.value },
        syncLock = holder.syncLockState.value,
        onToggleSyncLock = { holder.syncLockState.value = !holder.syncLockState.value },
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
