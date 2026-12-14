/*
 * Kinetix3D Studio — :ui-studio
 * Timeline edit owner: ProjectState plus bounded undo/redo and the TASK-006F
 * V1 rebinding policy.
 */

package com.kinetix3d.ui.state

import android.util.Log
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import com.kinetix3d.media.AudioDuckingRole
import com.kinetix3d.media.ClipAudioDuckingConfig
import com.kinetix3d.media.FadeCurveType
import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.BlendMode
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.CopiedFxStack
import com.kinetix3d.model.CutTransition
import com.kinetix3d.model.ExtractedAudioProjectHelper
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.MIN_CLIP_DURATION_US
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.PolygonShape
import com.kinetix3d.model.PresetBundle
import com.kinetix3d.model.ProjectEditor
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.StudioClipboardHelper
import com.kinetix3d.model.TrackType
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.model.TransformEdgeMode
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.render.BlendModeMapper
import com.kinetix3d.render.ClipTimeRemapEvaluator
import com.kinetix3d.render.ClipTransformMath
import com.kinetix3d.ui.CurveGraphBinding
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
import kotlin.math.abs

/**
 * TASK-012B WS-C lockstep undo entry: the timeline state and the sidecar
 * [ClipAudioDuckingConfig] map are captured and restored together so Undo/Redo
 * never desynchronises ducking metadata from the clips it belongs to.
 */
data class TimelineUndoEntry(
    val state: ProjectState,
    val duckingByClipId: Map<String, ClipAudioDuckingConfig>,
)

@Stable
class TimelineEditCoordinator(
    initialProject: ProjectState,
    /** Shared with [StudioStateHolder] so selection survives coordinator calls. */
    val selectedClipIdState: MutableState<String?> = mutableStateOf(null),
) {
    val demoStateState = mutableStateOf(initialProject)

    /** Holder-creation state identity; cold-start restore must not clobber edits made after it. */
    val creationState: ProjectState = initialProject

    /**
     * True once demoState has been replaced since holder creation by any path
     * (applyEdit, direct setter, proxy completion). The async store restore
     * checks this so a slow load cannot silently wipe early edits/imports
     * (device-proven: burst Launch1 V1 import wiped by a late Loaded restore,
     * leaving only the silent V2 clip for export).
     */
    val hasMovedBeyondCreationState: Boolean
        get() = demoStateState.value !== creationState

    /** Convenience accessor over [demoStateState]. */
    var demoState: ProjectState
        get() = demoStateState.value
        set(value) {
            demoStateState.value = value
        }

    val undoStack = mutableStateListOf<TimelineUndoEntry>()
    val redoStack = mutableStateListOf<TimelineUndoEntry>()

    /**
     * TASK-012B WS-C: sidecar fade-curve/sidechain metadata per clip id,
     * persisted off the canonical [ProjectState] (never mutates ProjectState.kt).
     */
    val clipDuckingByClipIdState = mutableStateOf<Map<String, ClipAudioDuckingConfig>>(emptyMap())

    /** Persistence hook installed by the composition ((state, status message) -> Unit). */
    var onPersist: (ProjectState, String) -> Unit = { _, _ -> }

    /** Persistence hook for gestures whose original code only reported failures. */
    var onPersistQuiet: (ProjectState) -> Unit = {}

    /**
     * Undo/redo restore hook (FIX-004): invoked with the restored state at the
     * end of both [undo] and [redo] so the Node Studio graph state can be
     * re-synced (including back to null for an empty restored graph).
     */
    var onUndoRedo: (ProjectState) -> Unit = {}

    /**
     * TASK-009A §2.2: clip id captured at Undo/Redo time so an immediate
     * Undo -> Redo keeps restoring the right clip's FX even though
     * [selectedClipIdState] is cleared to null by [undo].
     */
    var lastUndoRedoSelectedClipId: String? = null
        private set

    /** Clip-split persistence hook (ProjectStore.recordClipSplit). */
    var onClipSplit: (ProjectState, ClipNode, ClipNode) -> Unit = { _, _, _ -> }

    /** Clip-delete persistence hook (ProjectStore.recordClipDelete). */
    var onClipDelete: (ProjectState, String) -> Unit = { _, _ -> }

    /** In-progress gesture snapshots. */
    var trimBefore: ProjectState? = null
    var moveBefore: ProjectState? = null

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    val undoStackDepth: Int get() = undoStack.size

    fun overlapCount(): Int {
        val clips = demoState.activeComposition().clips.values
        var count = 0
        val byTrack = clips.groupBy { it.trackId }
        for ((_, trackClips) in byTrack) {
            val sorted = trackClips.sortedBy { it.timelineInUs }
            for (i in sorted.indices) {
                for (j in i + 1 until sorted.size) {
                    if (sorted[j].timelineInUs < sorted[i].timelineOutUs &&
                        sorted[i].timelineInUs < sorted[j].timelineOutUs
                    ) {
                        count++
                    } else if (sorted[j].timelineInUs >= sorted[i].timelineOutUs) {
                        break
                    }
                }
            }
        }
        return count
    }

    fun commitTrim(
        clipId: String,
        newInUs: Long,
        newOutUs: Long,
        ripple: Boolean = false,
    ) {
        val clip = demoState.activeComposition().clips[clipId] ?: return
        val onlyOutChanged = newInUs == clip.timelineInUs && newOutUs != clip.timelineOutUs
        val updated =
            if (ripple && onlyOutChanged) {
                ProjectEditor.rippleTrimOut(demoState, clipId, newOutUs)
            } else {
                ProjectEditor.trimClip(demoState, clipId, newInUs, newOutUs)
            }
        if (updated == demoState) return
        applyEdit(updated)
        onPersistQuiet(updated)
    }

    fun commitMove(
        clipId: String,
        newStartUs: Long,
        targetTrackId: String? = null,
    ) {
        val updated =
            if (targetTrackId != null) {
                ProjectEditor.moveClipToTrack(demoState, clipId, targetTrackId, newStartUs)
            } else {
                ProjectEditor.moveClip(demoState, clipId, newStartUs)
            }
        if (updated == demoState) return
        applyEdit(updated)
        onPersist(updated, "moved")
    }

    fun rippleTrimTo(
        id: String,
        newOutUs: Long,
    ) {
        val updated = ProjectEditor.rippleTrimOut(demoState, id, newOutUs)
        if (updated == demoState) return
        applyEdit(updated)
        onPersist(updated, "ripple saved")
    }

    /** Records one edit with the 50-entry undo ceiling; no-op for identical state. */
    fun applyEdit(updated: ProjectState) {
        if (updated != demoState) {
            lastUndoRedoSelectedClipId = null
            undoStack.add(TimelineUndoEntry(demoState, clipDuckingByClipIdState.value))
            if (undoStack.size > UNDO_LIMIT) undoStack.removeAt(0)
            redoStack.clear()
            demoState = updated
        }
    }

    /** Records an in-progress gesture (trim/move) before it commits. */
    fun pushUndo(before: ProjectState) {
        lastUndoRedoSelectedClipId = null
        undoStack.add(TimelineUndoEntry(before, clipDuckingByClipIdState.value))
        if (undoStack.size > UNDO_LIMIT) undoStack.removeAt(0)
        redoStack.clear()
    }

    /**
     * TASK-012B WS-C: commits sidecar ducking metadata as one lockstep Undo
     * entry. The canonical [ProjectState] is never mutated by ducking edits.
     */
    fun applyAudioDuckingEdit(
        updated: Map<String, ClipAudioDuckingConfig>,
        status: String,
    ): Boolean {
        lastUndoRedoSelectedClipId = null
        undoStack.add(TimelineUndoEntry(demoState, clipDuckingByClipIdState.value))
        if (undoStack.size > UNDO_LIMIT) undoStack.removeAt(0)
        redoStack.clear()
        clipDuckingByClipIdState.value = updated
        onPersist(demoState, status)
        return true
    }

    fun undo() {
        trimBefore = null
        moveBefore = null
        val previous = undoStack.removeLastOrNull() ?: return
        redoStack.add(TimelineUndoEntry(demoState, clipDuckingByClipIdState.value))
        demoState = previous.state
        clipDuckingByClipIdState.value = previous.duckingByClipId
        val currentSel = selectedClipIdState.value
        currentSel?.let { lastUndoRedoSelectedClipId = it }
        selectedClipIdState.value =
            if (currentSel != null && currentSel in previous.state.activeComposition().clips) {
                currentSel
            } else {
                null
            }
        onPersist(previous.state, "undo saved")
        onUndoRedo(previous.state)
    }

    fun redo() {
        trimBefore = null
        moveBefore = null
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.add(TimelineUndoEntry(demoState, clipDuckingByClipIdState.value))
        demoState = next.state
        clipDuckingByClipIdState.value = next.duckingByClipId
        val currentSel = selectedClipIdState.value
        currentSel?.let { lastUndoRedoSelectedClipId = it }
        selectedClipIdState.value =
            if (currentSel != null && currentSel in next.state.activeComposition().clips) {
                currentSel
            } else {
                null
            }
        onPersist(next.state, "redo saved")
        onUndoRedo(next.state)
    }

    // ---------------- TASK-012B WS-C atomic 1-Undo creator mutators ----------------

    /** Flips [clipId]'s reverse playback flag in one Undo entry. */
    fun toggleReverseClip(clipId: String): Boolean {
        val composition = demoState.activeComposition()
        val clip = composition.clips[clipId] ?: return false
        val updatedClip = clip.copy(reversed = !clip.reversed)
        val updated = replaceClip(composition, updatedClip)
        applyEdit(updated)
        onPersist(updated, if (updatedClip.reversed) "clip reversed" else "clip forward")
        return true
    }

    /**
     * Inserts a freeze frame of [freezeDurationUs] at [playheadUs] in one atomic
     * Undo commit, rippling downstream clips and retargeting the outgoing
     * [CutTransition]. Boundary rules keep every created [ClipNode] strictly
     * non-empty (`timelineOutUs > timelineInUs`, ProjectState.kt:517) and the
     * freeze source range degenerate-but-valid (sourceInUs == sourceOutUs,
     * ProjectState.kt:519). Returns the inserted freeze clip, or null when the
     * clip is missing / the duration is non-positive.
     */
    fun insertFreezeFrame(
        clipId: String,
        playheadUs: Long,
        freezeDurationUs: Long = 1_500_000L,
    ): ClipNode? {
        if (freezeDurationUs <= 0L) return null
        val composition = demoState.activeComposition()
        val clip = composition.clips[clipId] ?: return null
        val splitPtsUs =
            when {
                playheadUs !in clip.timelineInUs..clip.timelineOutUs -> {
                    (clip.timelineInUs + clip.timelineOutUs) / 2L
                }

                clip.durationUs >= 2L * MIN_CLIP_DURATION_US -> {
                    playheadUs.coerceIn(
                        clip.timelineInUs + MIN_CLIP_DURATION_US,
                        clip.timelineOutUs - MIN_CLIP_DURATION_US,
                    )
                }

                else -> {
                    playheadUs
                }
            }
        val freezeSourceUs =
            ClipTimeRemapEvaluator
                .evaluateSourcePtsUs(clip, splitPtsUs)
                .coerceIn(clip.sourceInUs, clip.sourceOutUs)
        val hasLeft = splitPtsUs > clip.timelineInUs
        val hasRight = splitPtsUs < clip.timelineOutUs
        val freezeClipId = uniqueClipId(composition, "$clipId-freeze")
        val rightClipId = if (hasRight) uniqueClipId(composition, "$clipId-b") else null
        var clips = composition.clips
        if (hasLeft) {
            // Forward playback: the left half keeps [sourceIn, freezeSource].
            // Reversed playback walks the source backwards, so the left half is
            // the later source span [freezeSource, sourceOut] and the right half
            // is [sourceIn, freezeSource] -- no frame jump at the split.
            clips =
                clips.putting(
                    clipId,
                    if (clip.reversed) {
                        clip.copy(timelineOutUs = splitPtsUs, sourceInUs = freezeSourceUs)
                    } else {
                        clip.copy(timelineOutUs = splitPtsUs, sourceOutUs = freezeSourceUs)
                    },
                )
        } else {
            clips = clips.remove(clipId)
        }
        val freeze =
            clip.copy(
                clipId = freezeClipId,
                timelineInUs = splitPtsUs,
                timelineOutUs = splitPtsUs + freezeDurationUs,
                sourceInUs = freezeSourceUs,
                sourceOutUs = freezeSourceUs,
            )
        clips = clips.putting(freezeClipId, freeze)
        if (rightClipId != null) {
            clips =
                clips.putting(
                    rightClipId,
                    if (clip.reversed) {
                        clip.copy(
                            clipId = rightClipId,
                            timelineInUs = splitPtsUs + freezeDurationUs,
                            timelineOutUs = clip.timelineOutUs + freezeDurationUs,
                            sourceOutUs = freezeSourceUs,
                        )
                    } else {
                        clip.copy(
                            clipId = rightClipId,
                            timelineInUs = splitPtsUs + freezeDurationUs,
                            timelineOutUs = clip.timelineOutUs + freezeDurationUs,
                            sourceInUs = freezeSourceUs,
                        )
                    },
                )
        }
        // Ripple everything after the original clip so the freeze opens a gap
        // instead of overlapping downstream material on the same track.
        for (other in composition.clips.values) {
            if (other.clipId == clipId || other.trackId != clip.trackId) continue
            if (other.timelineInUs >= clip.timelineOutUs) {
                clips =
                    clips.putting(
                        other.clipId,
                        other.copy(
                            timelineInUs = other.timelineInUs + freezeDurationUs,
                            timelineOutUs = other.timelineOutUs + freezeDurationUs,
                        ),
                    )
            }
        }
        val retargetTo = rightClipId ?: freezeClipId
        val transitions =
            composition.transitions
                .mapNotNull { transition ->
                    if (transition.outgoingClipId != clipId) {
                        transition
                    } else if (transition.incomingClipId == retargetTo) {
                        null
                    } else {
                        transition.copy(outgoingClipId = retargetTo)
                    }
                }.toPersistentList()
        val updatedComposition = composition.copy(clips = clips, transitions = transitions)
        val updated =
            demoState.copy(
                compositions = demoState.compositions.putting(composition.compositionId, updatedComposition),
            )
        applyEdit(updated)
        onPersist(updated, "freeze frame inserted")
        return freeze
    }

    /**
     * Sets [clipId]'s [BlendMode] and mirrors the shader mode onto any
     * `kinetix.composite` node's `blendMode` param in one Undo commit.
     */
    fun setClipBlendMode(
        clipId: String,
        blendMode: BlendMode,
    ): Boolean {
        val composition = demoState.activeComposition()
        val clip = composition.clips[clipId] ?: return false
        val shaderMode = BlendModeMapper.toShaderMode(blendMode).toFloat()
        var nodes = clip.nodeGraph.nodes
        for (node in clip.nodeGraph.nodes.values) {
            if (node.schemaId == "kinetix.composite") {
                nodes =
                    nodes.putting(
                        node.nodeId,
                        node.copy(params = node.params.putting("blendMode", ParamChannel.constant(shaderMode))),
                    )
            }
        }
        val updatedClip = clip.copy(blendMode = blendMode, nodeGraph = clip.nodeGraph.copy(nodes = nodes))
        val updated = replaceClip(composition, updatedClip)
        if (updated == demoState) return false
        applyEdit(updated)
        onPersist(updated, "blend mode saved")
        return true
    }

    /**
     * Upserts a [CutTransition] between two adjacent VIDEO clips on the same
     * track in one Undo commit. Returns null when the pair is not adjacent, is
     * not on a VIDEO track, or the shorter clip is a micro-clip.
     */
    fun applyCutTransition(
        outgoingClipId: String,
        incomingClipId: String,
        preset: PresetBundle,
        durationUs: Long = 500_000L,
    ): CutTransition? {
        if (outgoingClipId == incomingClipId) return null
        val composition = demoState.activeComposition()
        val outgoing = composition.clips[outgoingClipId] ?: return null
        val incoming = composition.clips[incomingClipId] ?: return null
        if (outgoing.trackId != incoming.trackId) return null
        val track = composition.trackById(outgoing.trackId) ?: return null
        if (track.type != TrackType.VIDEO) return null
        if (abs(incoming.timelineInUs - outgoing.timelineOutUs) > ADJACENCY_TOLERANCE_US) return null
        // Both sides must keep at least MIN_CLIP_DURATION_US outside the overlap.
        val maxDur = minOf(outgoing.durationUs, incoming.durationUs) - MIN_CLIP_DURATION_US
        if (maxDur <= 0L) return null
        val transition =
            CutTransition(
                transitionId = "tr_${outgoingClipId}_$incomingClipId",
                outgoingClipId = outgoingClipId,
                incomingClipId = incomingClipId,
                durationUs = durationUs.coerceIn(1L, maxDur),
                progressCurve = KeyframeCurve.linear(),
                nodeGraph = preset.graph,
            )
        val transitions =
            (
                composition.transitions.filterNot { it.transitionId == transition.transitionId } +
                    transition
            ).toPersistentList()
        val updatedComposition = composition.copy(transitions = transitions)
        val updated =
            demoState.copy(
                compositions = demoState.compositions.putting(composition.compositionId, updatedComposition),
            )
        applyEdit(updated)
        onPersist(updated, "transition applied")
        return transition
    }

    /** Toggles [trackId]'s mute flag in one Undo commit. */
    fun toggleTrackMute(trackId: String): Boolean {
        val composition = demoState.activeComposition()
        val index = composition.tracks.indexOfFirst { it.trackId == trackId }
        if (index < 0) return false
        val track = composition.tracks[index]
        val updatedTrack = track.copy(isMuted = !track.isMuted)
        val updatedComposition = composition.copy(tracks = composition.tracks.set(index, updatedTrack))
        val updated =
            demoState.copy(
                compositions = demoState.compositions.putting(composition.compositionId, updatedComposition),
            )
        applyEdit(updated)
        onPersist(updated, if (updatedTrack.isMuted) "track muted" else "track unmuted")
        return true
    }

    /** Toggles [trackId]'s solo flag in one Undo commit. */
    fun toggleTrackSolo(trackId: String): Boolean {
        val composition = demoState.activeComposition()
        val index = composition.tracks.indexOfFirst { it.trackId == trackId }
        if (index < 0) return false
        val track = composition.tracks[index]
        val updatedTrack = track.copy(isSolo = !track.isSolo)
        val updatedComposition = composition.copy(tracks = composition.tracks.set(index, updatedTrack))
        val updated =
            demoState.copy(
                compositions = demoState.compositions.putting(composition.compositionId, updatedComposition),
            )
        applyEdit(updated)
        onPersist(updated, if (updatedTrack.isSolo) "track soloed" else "track unsoloed")
        return true
    }

    /**
     * Commits a clip's sidechain/fade-curve sidecar metadata through the
     * lockstep ducking undo stack (zero [ProjectState] mutation).
     */
    fun setClipAudioDucking(
        clipId: String,
        fadeCurve: FadeCurveType,
        duckingRole: AudioDuckingRole,
        duckGainDb: Float = -12f,
    ): Boolean {
        if (clipId.isEmpty()) return false
        if (!demoState.activeComposition().clips.containsKey(clipId)) return false
        val config =
            ClipAudioDuckingConfig(
                fadeCurve = fadeCurve,
                duckingRole = duckingRole,
                duckGainDb = if (duckGainDb.isFinite()) duckGainDb.coerceIn(-36f, 0f) else -12f,
            )
        return applyAudioDuckingEdit(
            clipDuckingByClipIdState.value + (clipId to config),
            "audio ducking saved",
        )
    }

    private fun replaceClip(
        composition: CompositionGraph,
        clip: ClipNode,
    ): ProjectState =
        demoState.copy(
            compositions =
                demoState.compositions.putting(
                    composition.compositionId,
                    composition.copy(clips = composition.clips.putting(clip.clipId, clip)),
                ),
        )

    private fun uniqueClipId(
        composition: CompositionGraph,
        base: String,
    ): String {
        if (!composition.clips.containsKey(base)) return base
        var index = 2
        while (composition.clips.containsKey("$base-$index")) index++
        return "$base-$index"
    }

    /**
     * Commits a finished inspector gesture's node graph for [clipId] (one Undo
     * entry + one persist, never per drag frame) through the timeline owner.
     */
    fun updateClipNodeGraph(
        clipId: String,
        updatedGraph: NodeGraph,
        status: String,
    ) {
        if (clipId.isEmpty()) return
        val composition = demoState.activeComposition()
        val clip = composition.clips[clipId] ?: return
        val updatedComposition =
            composition.copy(
                clips = composition.clips.putting(clipId, clip.copy(nodeGraph = updatedGraph)),
            )
        val updated =
            demoState.copy(
                compositions = demoState.compositions.putting(composition.compositionId, updatedComposition),
            )
        applyEdit(updated)
        onPersist(updated, status)
    }

    /**
     * Commits transient clip-transform overrides into [ProjectState] through
     * the undo stack (FIX-002): resolves the clip, applies
     * [ClipTransformMath.applyCommittedOverrides], and records one edit.
     */
    fun updateClipTransform(
        clipId: String,
        committed: TransientOverrideMap,
        clipLocalTimeUs: Long = 0L,
    ) {
        if (clipId.isEmpty() || committed.isEmpty) return
        val composition = demoState.activeComposition()
        val clip = composition.clips[clipId] ?: return
        val updatedTransform =
            ClipTransformMath.applyCommittedOverrides(
                clip.transform,
                committed,
                clipId,
                clipLocalTimeUs,
            )
        val updatedComposition =
            composition.copy(clips = composition.clips.putting(clipId, clip.copy(transform = updatedTransform)))
        val updated =
            demoState.copy(
                compositions = demoState.compositions.putting(composition.compositionId, updatedComposition),
            )
        applyEdit(updated)
        onPersist(updated, "clip transform saved")
        runCatching { Log.i("KinetixWorkflow", "event=transform_commit clipId=$clipId") }
    }

    fun updateClipTransformCurve(
        clipId: String,
        channelKey: String,
        curve: KeyframeCurve<Float>,
    ) {
        if (clipId.isEmpty()) return
        val updated = CurveGraphBinding.commitTransformCurve(demoState, clipId, channelKey, curve)
        if (updated == demoState) return
        applyEdit(updated)
        onPersist(updated, "transform curve saved")
    }

    fun toggleTransformKeyframe(
        clipId: String,
        channelKey: String,
        timeUs: Long,
        value: Float,
        clipDurationUs: Long,
    ) {
        val composition = demoState.activeComposition()
        val clip = composition.clips[clipId] ?: return
        val existing = clip.transform.curves[channelKey]
        val baseCurve =
            existing
                ?: KeyframeCurve(
                    listOf(
                        com.kinetix3d.model.Keyframe(0L, value, com.kinetix3d.model.Easing.Linear),
                        com.kinetix3d.model.Keyframe(
                            clipDurationUs.coerceAtLeast(1_000_000L),
                            value,
                            com.kinetix3d.model.Easing.Linear,
                        ),
                    ),
                )
        val nearIdx =
            com.kinetix3d.ui.GraphEditorMath
                .hasKeyframeNear(baseCurve, timeUs)
        val updatedCurve =
            if (nearIdx >= 0 && baseCurve.keyframes.size > 1) {
                com.kinetix3d.ui.GraphEditorMath
                    .deleteKeyframeAt(baseCurve, nearIdx)
            } else {
                com.kinetix3d.ui.GraphEditorMath
                    .addOrUpdateKeyframe(baseCurve, timeUs, value, clipDurationUs)
            }
        updateClipTransformCurve(clipId, channelKey, updatedCurve)
    }

    fun toggleTransformFlip(
        clipId: String,
        horizontal: Boolean,
    ) {
        if (clipId.isEmpty()) return
        val updated =
            ProjectEditor.updateClipTransform(demoState, clipId) { tb ->
                if (horizontal) tb.copy(flipH = !tb.flipH) else tb.copy(flipV = !tb.flipV)
            }
        if (updated == demoState) return
        applyEdit(updated)
        onPersist(updated, "flip saved")
        runCatching { Log.i("KinetixWorkflow", "event=transform_commit clipId=$clipId") }
    }

    fun cycleTransformEdgeMode(clipId: String) {
        if (clipId.isEmpty()) return
        val clip = demoState.activeComposition().clips[clipId] ?: return
        val modes = TransformEdgeMode.entries
        val next = modes[(clip.transform.edgeMode.ordinal + 1) % modes.size]
        val updated = ProjectEditor.updateClipTransform(demoState, clipId) { it.copy(edgeMode = next) }
        if (updated == demoState) return
        applyEdit(updated)
        onPersist(updated, "edge mode saved")
        runCatching { Log.i("KinetixWorkflow", "event=transform_commit clipId=$clipId") }
    }

    fun applyClipMaskPreset(
        clipId: String,
        shape: PolygonShape,
        modeId: String = "mask",
        feather: Float = shape.feather,
        invert: Boolean = false,
    ) {
        val shaped = shape.copy(feather = feather.coerceAtLeast(0f))
        commitPolygonInternal(clipId, shaped, modeId, invert, "preset")
    }

    fun commitPolygonContour(
        clipId: String,
        shape: PolygonShape,
    ): Boolean {
        if (shape.vertices.size < 2) return false
        if (shape.closed && shape.vertices.size < 3) return false
        // delegate with mode from existing polygon node if present else mask
        val existingNode =
            demoState.activeComposition().clips[clipId]?.nodeGraph?.nodes?.values?.firstOrNull {
                it.schemaId ==
                    "kinetix.polygon"
            }
        val modeId = existingNode?.modeId ?: "mask"
        val invertExisting = existingNode?.params?.get("invert")?.value ?: 0f
        return commitPolygonInternal(clipId, shape, modeId, invertExisting >= 0.5f, "pen")
    }

    fun clearClipMask(clipId: String) {
        val composition = demoState.activeComposition()
        val clip = composition.clips[clipId] ?: return
        // Remove polygon shape(s) referenced by clip's polygon node and remove node, rewiring output to input/upstream
        val polygonNode =
            clip.nodeGraph.nodes.values
                .firstOrNull { it.schemaId == "kinetix.polygon" } ?: run {
                // still clear any polygons if node absent? no-op
                return
            }
        val targetId = (polygonNode.inputs["targetPolygonId"] as? NodeInput.Literal)?.value
        val newPolygons = if (targetId != null) composition.polygons.remove(targetId) else composition.polygons
        val upstream = (polygonNode.inputs["clipSource"] as? NodeInput.FromNode)?.nodeId ?: NodeSchemaIds.GROUP_INPUT
        var newNodes = clip.nodeGraph.nodes.remove(polygonNode.nodeId)
        val output = newNodes[NodeSchemaIds.GROUP_OUTPUT]
        if (output != null) {
            newNodes =
                newNodes.putting(
                    output.nodeId,
                    output.copy(
                        inputs = output.inputs.putting("clipSource", NodeInput.FromNode(upstream)),
                    ),
                )
        }
        val updatedClip = clip.copy(nodeGraph = clip.nodeGraph.copy(nodes = newNodes))
        val updatedComp =
            composition.copy(
                clips = composition.clips.putting(clipId, updatedClip),
                polygons = newPolygons,
            )
        val updated =
            demoState.copy(
                compositions = demoState.compositions.putting(composition.compositionId, updatedComp),
            )
        applyEdit(updated)
        onPersist(updated, "mask cleared")
        runCatching { Log.i("KinetixWorkflow", "event=mask_commit clipId=$clipId action=clear") }
    }

    private fun commitPolygonInternal(
        clipId: String,
        shape: PolygonShape,
        modeId: String,
        invert: Boolean,
        action: String,
    ): Boolean {
        val composition = demoState.activeComposition()
        val clip = composition.clips[clipId] ?: return false
        val nodeId = "mask-${shape.polygonId}"
        val existingPolygonNode =
            clip.nodeGraph.nodes.values
                .firstOrNull { it.schemaId == "kinetix.polygon" }
        val effectiveNodeId = existingPolygonNode?.nodeId ?: nodeId
        val upstream =
            (existingPolygonNode?.inputs?.get("clipSource") as? NodeInput.FromNode)?.nodeId
                ?: run {
                    // find node feeding output
                    val out = clip.nodeGraph.nodes[NodeSchemaIds.GROUP_OUTPUT]
                    ((out?.inputs?.get("clipSource")) as? NodeInput.FromNode)?.nodeId ?: NodeSchemaIds.GROUP_INPUT
                }
        val polygonNode =
            GraphNode(
                nodeId = effectiveNodeId,
                schemaId = "kinetix.polygon",
                inputs =
                    (existingPolygonNode?.inputs ?: persistentMapOf())
                        .putting("clipSource", NodeInput.FromNode(upstream))
                        .putting("targetPolygonId", NodeInput.Literal(shape.polygonId)),
                modeId = modeId,
                params =
                    (existingPolygonNode?.params ?: persistentMapOf())
                        .putting("feather", ParamChannel.constant(shape.feather.coerceAtLeast(0f)))
                        .putting("invert", ParamChannel.constant(if (invert) 1f else 0f))
                        .putting("strokeWidth", ParamChannel.constant(0.01f)),
            )
        var newNodes = clip.nodeGraph.nodes.putting(effectiveNodeId, polygonNode)
        val output = clip.nodeGraph.nodes[NodeSchemaIds.GROUP_OUTPUT]
        if (output != null) {
            newNodes =
                newNodes.putting(
                    output.nodeId,
                    output.copy(
                        inputs = output.inputs.putting("clipSource", NodeInput.FromNode(effectiveNodeId)),
                    ),
                )
        }
        val updatedClip = clip.copy(nodeGraph = clip.nodeGraph.copy(nodes = newNodes))
        val updatedComp =
            composition.copy(
                clips = composition.clips.putting(clipId, updatedClip),
                polygons = composition.polygons.putting(shape.polygonId, shape),
            )
        val updated =
            demoState.copy(
                compositions = demoState.compositions.putting(composition.compositionId, updatedComp),
            )
        if (updated == demoState) return false
        applyEdit(updated)
        onPersist(updated, "mask saved")
        runCatching { Log.i("KinetixWorkflow", "event=mask_commit clipId=$clipId action=$action") }
        return true
    }

    /**
     * Commits a finished speed-curve gesture (one Undo entry + one persist per
     * gesture, never per drag frame) through [CurveGraphBinding].
     */
    fun updateClipSpeedCurve(
        clipId: String,
        curve: KeyframeCurve<Float>,
    ) {
        if (clipId.isEmpty()) return
        if (demoState.activeComposition().clips[clipId] == null) return
        val updated = CurveGraphBinding.commitSpeedCurve(demoState, clipId, curve)
        applyEdit(updated)
        onPersist(updated, "speed curve saved")
    }

    /** Resets a clip's speed curve to a constant rate; one Undo entry + persist. */
    fun resetClipSpeedToConstant(
        clipId: String,
        rate: Float = 1f,
    ) {
        if (clipId.isEmpty()) return
        if (demoState.activeComposition().clips[clipId] == null) return
        val updated = CurveGraphBinding.resetSpeedToConstant(demoState, clipId, rate)
        applyEdit(updated)
        onPersist(updated, "speed curve reset")
    }

    /** TASK-006F: rebind the active/first V1 clip to [asset]; returns (state, playhead). */
    fun rebindV1ClipForAsset(
        asset: MediaAssetDescriptor,
        playheadUs: Long,
    ): Pair<ProjectState, Long> = com.kinetix3d.ui.rebindV1ClipForAsset(demoState, asset, playheadUs)

    /** Commit a trim/move gesture: records undo, applies and persists once. */
    fun commitGesture(
        before: ProjectState?,
        updated: ProjectState,
        status: String?,
    ) {
        if (before == null || updated == before) return
        pushUndo(before)
        demoState = updated
        if (status != null) onPersist(updated, status) else onPersistQuiet(updated)
    }

    fun splitClip(
        id: String,
        playheadUs: Long,
    ) {
        val before = demoState
        val updated = ProjectEditor.splitClip(before, id, playheadUs)
        if (updated == before) return
        val newId =
            updated
                .activeComposition()
                .clips.keys
                .firstOrNull { it !in before.activeComposition().clips }
        val left = updated.activeComposition().clips[id]
        val right = newId?.let { updated.activeComposition().clips[it] }
        applyEdit(updated)
        selectedClipIdState.value = newId ?: id
        if (left != null && right != null) onClipSplit(updated, left, right)
    }

    fun splitAll(playheadUs: Long) {
        val updated = ProjectEditor.splitAll(demoState, playheadUs)
        if (updated == demoState) return
        applyEdit(updated)
        selectedClipIdState.value = null
        onPersist(updated, "split all saved")
    }

    fun rippleTrim(
        id: String,
        stepUs: Long,
    ) {
        val clip = demoState.activeComposition().clips[id] ?: return
        val updated = ProjectEditor.rippleTrimOut(demoState, id, clip.timelineOutUs - stepUs)
        if (updated == demoState) return
        applyEdit(updated)
        onPersist(updated, "ripple saved")
    }

    fun moveSelected(deltaUs: Long) {
        val id = selectedClipIdState.value ?: return
        val clip = demoState.activeComposition().clips[id] ?: return
        val updated = ProjectEditor.moveClip(demoState, id, (clip.timelineInUs + deltaUs).coerceAtLeast(0L))
        if (updated == demoState) return
        applyEdit(updated)
        onPersist(updated, "moved")
    }

    fun slipClip(
        id: String,
        deltaUs: Long,
    ) {
        val updated = ProjectEditor.slipClip(demoState, id, deltaUs)
        if (updated == demoState) return
        applyEdit(updated)
        onPersist(updated, "slipped")
    }

    fun slideClip(
        id: String,
        deltaUs: Long,
    ) {
        val updated = ProjectEditor.slideClip(demoState, id, deltaUs)
        if (updated == demoState) return
        applyEdit(updated)
        onPersist(updated, "slid")
    }

    fun detachAudio(id: String) {
        val updated = ProjectEditor.detachAudio(demoState, id)
        if (updated == demoState) return
        applyEdit(updated)
        onPersist(updated, "audio detached")
    }

    /**
     * TASK-009A §1.4: attaches a real extracted WAV as a linked audio clip in
     * one undoable edit. Returns false (no edit) when the helper is a no-op.
     */
    fun attachExtractedAudio(
        sourceClipId: String,
        wavUri: String,
        wavSizeBytes: Long,
        extractedDurationUs: Long,
    ): Boolean {
        val updated =
            ExtractedAudioProjectHelper.attachExtractedAudioClip(
                state = demoState,
                sourceClipId = sourceClipId,
                wavUri = wavUri,
                wavSizeBytes = wavSizeBytes,
                extractedDurationUs = extractedDurationUs,
            )
        if (updated == demoState) return false
        applyEdit(updated)
        onPersist(updated, "Audio extracted")
        return true
    }

    /** TASK-009A §2.2: pastes a copied FX/transform stack onto [targetClipId] in one undoable edit. */
    fun pasteFxToClip(
        targetClipId: String,
        copied: CopiedFxStack,
    ): Boolean {
        val updated = StudioClipboardHelper.pasteFxToClip(demoState, targetClipId, copied)
        if (updated == demoState) return false
        applyEdit(updated)
        onPersist(updated, "Pasted ${copied.summary}")
        return true
    }

    fun deleteClip(
        id: String,
        ripple: Boolean = false,
        syncAllTracks: Boolean = false,
    ) {
        val updated =
            if (ripple) {
                ProjectEditor.rippleDelete(demoState, id, syncAllTracks = syncAllTracks)
            } else {
                ProjectEditor.removeClip(demoState, id)
            }
        if (updated == demoState) return
        applyEdit(updated)
        selectedClipIdState.value = null
        if (ripple) {
            onPersist(updated, "ripple deleted")
        } else {
            onClipDelete(updated, id)
        }
    }

    /** Resets a clip's transform to identity [TransformBlock] in one undoable edit. */
    fun resetClipTransform(clipId: String) {
        if (clipId.isEmpty()) return
        val updated = ProjectEditor.updateClipTransform(demoState, clipId) { TransformBlock() }
        if (updated == demoState) return
        applyEdit(updated)
        onPersist(updated, "clip transform reset")
    }

    /** Cycles the selected clip through the composition's clip order. */
    fun cycleClip() {
        val composition = demoState.activeComposition()
        val ids =
            composition.tracks.flatMap { track ->
                composition.clips.values
                    .filter { it.trackId == track.trackId }
                    .sortedBy { it.timelineInUs }
                    .map { it.clipId }
            }
        if (ids.isEmpty()) return
        val index = ids.indexOf(selectedClipIdState.value)
        selectedClipIdState.value = ids[(index + 1) % ids.size]
    }

    /** Adds a marker at [playheadUs]. */
    fun addMarker(playheadUs: Long) {
        val updated = ProjectEditor.addMarker(demoState, playheadUs)
        if (updated == demoState) return
        applyEdit(updated)
        onPersist(updated, "marker added")
    }

    fun removeMarker(markerId: String) {
        val updated = ProjectEditor.removeMarker(demoState, markerId)
        if (updated == demoState) return
        applyEdit(updated)
        onPersist(updated, "marker removed")
    }

    fun removeAsset(assetId: String) {
        val updated = demoState.copy(mediaPool = demoState.mediaPool.remove(assetId))
        if (updated == demoState) return
        applyEdit(updated)
        onPersist(updated, "asset removed")
    }

    /** TASK-008A §4: appends a `V<n>`/`A<n>` track (1 undoable edit + persist). */
    fun addTrack(type: TrackType) {
        val updated = ProjectEditor.addTrack(demoState, type)
        if (updated == demoState) return
        applyEdit(updated)
        onPersist(updated, "track added")
    }

    fun addAssetToTimeline(
        asset: MediaAssetDescriptor,
        playheadUs: Long,
    ) {
        // TASK-008A §4: audio assets route to A1 (spilling A1->A2... on
        // overlap); video/image route to V1 (spilling V1->V2...). Missing
        // tracks are auto-created inside the same undoable transition.
        val isAudio = asset.kind == AssetKind.AUDIO
        val duration = if (asset.durationUs > 0L) minOf(asset.durationUs, 5_000_000L) else 3_000_000L
        val updated =
            ProjectEditor.addClipNonOverlapping(
                state = demoState,
                preferredTrackId = if (isAudio) "A1" else "V1",
                startUs = playheadUs,
                durationUs = duration,
                sourceInUs = 0L,
                assetId = asset.assetId,
                isAudio = isAudio,
            )
        if (updated == demoState) return
        applyEdit(updated)
        onPersist(updated, "asset added")
    }

    fun addOverlay(
        playheadUs: Long,
        activeMediaPath: String?,
    ) {
        val path = activeMediaPath ?: return
        val assetId =
            demoState.mediaPool.values
                .firstOrNull { it.uri == path }
                ?.assetId ?: path
        // TASK-008A §4: overlays prefer V2 and spill V2->V3... on overlap
        // (auto-creating the track in the same undoable transition).
        val updated =
            ProjectEditor.addClipNonOverlapping(
                state = demoState,
                preferredTrackId = "V2",
                startUs = playheadUs,
                durationUs = 3_000_000L,
                sourceInUs = 500_000L,
                assetId = assetId,
                isAudio = false,
            )
        if (updated == demoState) return
        applyEdit(updated)
        onPersist(updated, "overlay added")
    }

    /** Applies composition settings (resolution/fps) through the undo stack. */
    fun applySettings(
        width: Int,
        height: Int,
        fps: Double,
    ) {
        val newSettings = demoState.settings.copy(width = width, height = height, fps = fps)
        val composition = demoState.activeComposition().copy(settings = newSettings)
        val updated =
            demoState.copy(
                settings = newSettings,
                compositions = demoState.compositions.putting(composition.compositionId, composition),
            )
        applyEdit(updated)
        onPersist(updated, "settings saved")
    }

    companion object {
        const val UNDO_LIMIT = 50

        /** Max gap (us) between two clips that still counts as an adjacent cut. */
        private const val ADJACENCY_TOLERANCE_US = 50_000L
    }
}
