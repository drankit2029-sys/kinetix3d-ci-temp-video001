/*
 * Kinetix3D Studio — :ui-studio
 * Text-clip creation/commit glue: wraps TextClipHelper and commits through
 * TimelineEditCoordinator (1 Undo step + immediate persist), zero edits to
 * TimelineEditCoordinator.kt.
 */

package com.kinetix3d.ui

import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.TextClipHelper
import com.kinetix3d.model.TextSource
import com.kinetix3d.ui.state.StudioStateHolder

object TextClipFactory {
    /**
     * Creates a text clip at [playheadUs] via [TextClipHelper.createTextClip],
     * commits it (1 Undo step + persist), selects it and syncs the node graph.
     */
    fun appendTextClip(
        holder: StudioStateHolder,
        playheadUs: Long,
        text: String = "Title",
    ): String {
        val (updated, clipId) = TextClipHelper.createTextClip(holder.timeline.demoState, playheadUs, text)
        holder.timeline.applyEdit(updated)
        holder.timeline.onPersist(updated, "Text clip added")
        holder.timeline.selectedClipIdState.value = clipId
        syncNodeGraphFromClip(holder.nodeGraph, updated.activeComposition().clips[clipId]?.nodeGraph)
        return clipId
    }
}

/** Atomically updates a clip's TextSource + kinetix.text2d inputs (1 Undo step). */
internal fun commitTextSource(
    holder: StudioStateHolder,
    clipId: String,
    transform: (TextSource) -> TextSource,
    status: String = "Text updated",
) {
    if (holder.timeline.isClipOnLockedTrack(clipId)) {
        holder.postStatusBanner("Unlock track to edit")
        return
    }
    val updated = TextClipHelper.updateTextSource(holder.timeline.demoState, clipId, transform)
    holder.timeline.applyEdit(updated)
    holder.timeline.onPersist(updated, status)
    val updatedGraph = updated.activeComposition().clips[clipId]?.nodeGraph
    syncNodeGraphFromClip(holder.nodeGraph, updatedGraph)
    val textNode = updatedGraph?.nodes?.values?.firstOrNull { it.schemaId == TextClipHelper.TEXT2D_SCHEMA_ID }
    if (textNode != null) holder.nodeGraph.transientMutationManager.clearTarget(textNode.nodeId)
    holder.renderViewState.value?.setTransientOverrides(
        holder.nodeGraph.transientMutationManager.snapshot(),
    )
}

/** Commits param channels on [clipId]'s kinetix.text2d node (1 Undo step). */
internal fun commitTextNodeChannels(
    holder: StudioStateHolder,
    clipId: String,
    channels: Map<String, ParamChannel>,
    status: String = "Text updated",
) {
    if (holder.timeline.isClipOnLockedTrack(clipId)) {
        holder.postStatusBanner("Unlock track to edit")
        return
    }
    val clip =
        holder.timeline.demoState
            .activeComposition()
            .clips[clipId] ?: return
    val textNode =
        clip.nodeGraph.nodes.values
            .firstOrNull { it.schemaId == TextClipHelper.TEXT2D_SCHEMA_ID } ?: return
    var params = textNode.params
    channels.forEach { (key, channel) -> params = params.put(key, channel) }
    val updatedNode: GraphNode = textNode.copy(params = params)
    val updatedGraph = clip.nodeGraph.copy(nodes = clip.nodeGraph.nodes.put(textNode.nodeId, updatedNode))
    holder.nodeGraph.nodeStudioGraphState.value = updatedGraph
    holder.timeline.updateClipNodeGraph(clipId, updatedGraph, status)
}
