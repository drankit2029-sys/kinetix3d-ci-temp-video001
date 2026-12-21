/*
 * Kinetix3D Studio - core-model
 * TASK-061 WS-1: pure-JVM sub-composition surgery for PreCompClipPayload.
 */

package com.kinetix3d.model

import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap

private typealias PreCompCode = PreCompDiagnosticCode

enum class PreCompDiagnosticCode {
    EMPTY_SELECTION,
    MISSING_CLIP,
    DUPLICATE_SUBCOMP_ID,
    MISSING_TARGET_COMP,
    CYCLE_DETECTED,
    MAX_DEPTH_EXCEEDED,
    NOT_A_PRECOMP_CLIP,
    MISSING_TRACK,
    UNSUPPORTED_REMAP_UNPACK,
    UNSUPPORTED_CHILD_SPEED_RAMP_TRIM,
}

data class PreCompDiagnostic(
    val code: PreCompDiagnosticCode,
    val message: String,
    val compId: String? = null,
    val clipId: String? = null,
)

data class PreCompValidationResult(
    val diagnostics: List<PreCompDiagnostic>,
    val maxObservedDepth: Int,
) {
    val isValid: Boolean get() = diagnostics.isEmpty()
}

data class PreCompMutationResult(
    val state: ProjectState,
    val createdClipId: String? = null,
    val createdCompId: String? = null,
    val diagnostics: List<PreCompDiagnostic> = emptyList(),
) {
    val isSuccess: Boolean get() = diagnostics.isEmpty()
}

object PreCompHelper {
    const val DEFAULT_MAX_DEPTH: Int = 8

    private const val TARGET_POLY = "targetPolygonId"
    private const val OTHER_POLY = "booleanOtherPolygonId"
    private const val UNVISITED = 0
    private const val VISITING = 1
    private const val VISITED = 2

    private fun failure(
        state: ProjectState,
        code: PreCompDiagnosticCode,
        message: String,
        compId: String? = null,
        clipId: String? = null,
    ): PreCompMutationResult =
        PreCompMutationResult(state, diagnostics = listOf(PreCompDiagnostic(code, message, compId, clipId)))

    private fun collectReferencedPolygonIds(
        clip: ClipNode,
        polygons: Map<String, PolygonShape>,
    ): Set<String> {
        val pending = ArrayDeque<String>()
        val collected = LinkedHashSet<String>()

        fun seed(polygonId: String?) = polygonId?.takeIf { it.isNotBlank() }?.let { pending.addLast(it) }
        seed((clip.payload as? PolygonClipPayload)?.polygonId)
        clip.nodeGraph.nodes.values.flatMap { it.inputs.entries }.forEach { (key, input) ->
            if (key == TARGET_POLY || key == OTHER_POLY) seed((input as? NodeInput.Literal)?.value)
        }
        while (pending.isNotEmpty()) {
            val polygonId = pending.removeFirst()
            if (collected.add(polygonId)) seed(polygons[polygonId]?.booleanOtherPolygonId)
        }
        return collected
    }

    private fun ClipNode.remapPolygonReferences(polygonIdMap: Map<String, String>): ClipNode {
        if (polygonIdMap.isEmpty()) return this
        val newPayload =
            (payload as? PolygonClipPayload)?.let { p -> polygonIdMap[p.polygonId]?.let { PolygonClipPayload(it) } }
                ?: payload
        var nodes = nodeGraph.nodes
        nodeGraph.nodes.forEach { (nodeKey, node) ->
            var inputs = node.inputs
            node.inputs.forEach { (inputKey, input) ->
                if (inputKey != TARGET_POLY && inputKey != OTHER_POLY) return@forEach
                val literal = input as? NodeInput.Literal ?: return@forEach
                val mapped = polygonIdMap[literal.value] ?: return@forEach
                inputs = inputs.putting(inputKey, NodeInput.Literal(mapped))
            }
            if (inputs !== node.inputs) nodes = nodes.putting(nodeKey, node.copy(inputs = inputs))
        }
        val graph = if (nodes === nodeGraph.nodes) nodeGraph else nodeGraph.copy(nodes = nodes)
        return copy(payload = newPayload, nodeGraph = graph)
    }

    private fun shiftCurve(
        curve: KeyframeCurve<Float>,
        deltaUs: Long,
    ): KeyframeCurve<Float> = curve.copy(keyframes = curve.keyframes.map { it.copy(timeUs = it.timeUs - deltaUs) })

    private fun ClipNode.shiftClipLocalKeyframes(deltaUs: Long): ClipNode {
        if (deltaUs <= 0L) return this
        val cs = transform.curves.mapValues { (_, curve) -> shiftCurve(curve, deltaUs) }
        var nodes = nodeGraph.nodes
        nodeGraph.nodes.forEach { (nodeKey, node) ->
            var params = node.params
            node.params.forEach { (paramKey, channel) ->
                val curve = channel.curve ?: return@forEach
                params = params.putting(paramKey, channel.copy(curve = shiftCurve(curve, deltaUs)))
            }
            if (params !== node.params) nodes = nodes.putting(nodeKey, node.copy(params = params))
        }
        val mixed =
            audio.copy(
                volumeCurve = audio.volumeCurve?.let { shiftCurve(it, deltaUs) },
                panCurve = audio.panCurve?.let { shiftCurve(it, deltaUs) },
            )
        return copy(transform = transform.copy(curves = cs), nodeGraph = nodeGraph.copy(nodes = nodes), audio = mixed)
    }

    private fun allocateUniqueId(
        base: String,
        prefix: String,
        used: MutableSet<String>,
    ): String {
        if (base !in used) {
            used += base
            return base
        }
        var candidate = "${prefix}_$base"
        var counter = 2
        while (candidate in used) candidate = "${prefix}_${base}_${counter++}"
        used += candidate
        return candidate
    }

    /** Trims a child's source range to the parent pre-comp window without Long wrap-around. */
    private fun trimChildSource(
        child: ClipNode,
        headTrimUs: Long,
        tailTrimUs: Long,
        clampedSpanUs: Long,
    ): ClipNode {
        val sourceSpan = (child.sourceOutUs - child.sourceInUs).coerceAtLeast(0L)
        val rate =
            (child.timeRemap as? TimeRemapSpec.ConstantRate)?.rate?.takeIf { it.isFinite() && it > 0f }?.toDouble()
                ?: 1.0
        val headDelta = (headTrimUs.toDouble() * rate).toLong().coerceIn(0L, sourceSpan)
        val endDelta = ((headTrimUs.toDouble() + clampedSpanUs.toDouble()) * rate).toLong().coerceIn(0L, sourceSpan)
        if (!child.reversed) {
            val newIn = child.sourceInUs + headDelta
            val newOut = if (tailTrimUs == 0L) child.sourceOutUs else (child.sourceInUs + endDelta).coerceAtLeast(newIn)
            return child.copy(sourceInUs = newIn, sourceOutUs = newOut)
        }
        val newOut = child.sourceOutUs - headDelta
        val newIn = if (tailTrimUs == 0L) child.sourceInUs else (child.sourceOutUs - endDelta).coerceAtMost(newOut)
        return child.copy(sourceInUs = newIn, sourceOutUs = newOut)
    }

    /** Maps CompositionGraph integrity strings onto structured diagnostics. */
    private fun integrityDiagnostics(
        errors: List<String>,
        compId: String,
    ): List<PreCompDiagnostic> =
        errors.map { message ->
            val lower = message.lowercase()
            val code =
                when {
                    "cycle" in lower -> PreCompCode.CYCLE_DETECTED
                    "track" in lower -> PreCompCode.MISSING_TRACK
                    else -> PreCompCode.MISSING_CLIP
                }
            PreCompDiagnostic(code, message, compId)
        }

    /** Moves [clipIds] into a new sub-composition, leaving one spanning pre-comp clip behind. */
    fun createPreCompFromClips(
        state: ProjectState,
        clipIds: Set<String>,
        subCompId: String,
        subCompName: String,
        collapseTransformations: Boolean = false,
        preCompClipId: String = "precomp_$subCompId",
        maxDepth: Int = DEFAULT_MAX_DEPTH,
    ): PreCompMutationResult {
        val pc = state.activeComposition()
        if (subCompId.isBlank()) return failure(state, PreCompCode.MISSING_TARGET_COMP, "Blank subCompId")
        if (preCompClipId.isBlank()) return failure(state, PreCompCode.MISSING_CLIP, "Blank preCompClipId")
        if (subCompId in
            state.compositions
        ) {
            return failure(state, PreCompCode.DUPLICATE_SUBCOMP_ID, "Exists", subCompId)
        }
        if (clipIds.isEmpty()) return failure(state, PreCompCode.EMPTY_SELECTION, "Empty selection")
        val selected = clipIds.mapNotNull { pc.clips[it] }
        if (selected.size !=
            clipIds.size
        ) {
            return failure(state, PreCompCode.MISSING_CLIP, "Missing clips", pc.compositionId)
        }
        if (preCompClipId in
            pc.clips.keys - clipIds
        ) {
            return failure(state, PreCompCode.DUPLICATE_SUBCOMP_ID, "Id collision")
        }
        val trackIds = pc.tracks.map { it.trackId }.toSet()
        val badTrack = selected.firstOrNull { it.trackId !in trackIds }
        if (badTrack !=
            null
        ) {
            return failure(state, PreCompCode.MISSING_TRACK, "Track missing", clipId = badTrack.clipId)
        }
        val minInUs = selected.minOf { it.timelineInUs }
        val maxOutUs = selected.maxOf { it.timelineOutUs }
        val spanUs = maxOutUs - minInUs
        if (spanUs <= 0L) return failure(state, PreCompCode.EMPTY_SELECTION, "Empty span")

        val selectedTracks = selected.map { it.trackId }.toSet()
        val keptTracks = pc.tracks.filter { it.trackId in selectedTracks }
        val subTracks =
            keptTracks
                .map { t -> if (t.parentFolderId in selectedTracks) t else t.copy(parentFolderId = null) }
                .toPersistentList()
        val anchorTrackId = keptTracks.first().trackId
        val movedClips =
            selected.map { c ->
                c.copy(
                    timelineInUs = c.timelineInUs - minInUs,
                    timelineOutUs = c.timelineOutUs - minInUs,
                    parentClipId = c.parentClipId?.takeIf { it in clipIds },
                    matteSourceClipId = c.matteSourceClipId?.takeIf { it in clipIds },
                )
            }
        val subPolygonIds = selected.flatMap { collectReferencedPolygonIds(it, pc.polygons) }.toSet()
        val subPolygons = pc.polygons.filterKeys { it in subPolygonIds }.toPersistentMap()
        val remainingClips =
            pc.clips
                .filterKeys { it !in clipIds }
                .mapValues { (_, c) ->
                    val parent = c.parentClipId?.takeIf { it !in clipIds }
                    val matte = c.matteSourceClipId?.takeIf { it !in clipIds }
                    c.copy(parentClipId = parent, matteSourceClipId = matte)
                }.toPersistentMap()
        val remainingPolygonIds =
            remainingClips.values.flatMap { collectReferencedPolygonIds(it, pc.polygons) }.toSet()
        val parentPolygons = pc.polygons.filterKeys { it in remainingPolygonIds }.toPersistentMap()
        val touchesSelection = { t: CutTransition -> t.outgoingClipId in clipIds || t.incomingClipId in clipIds }
        val subTransitions = pc.transitions.filter(touchesSelection).toPersistentList()
        val parentTransitions = pc.transitions.filterNot(touchesSelection).toPersistentList()
        val preCompClip =
            ClipNode(
                clipId = preCompClipId,
                trackId = anchorTrackId,
                timelineInUs = minInUs,
                timelineOutUs = maxOutUs,
                sourceInUs = 0L,
                sourceOutUs = spanUs,
                payload = PreCompClipPayload(subCompId, collapseTransformations),
            )
        val parentComp =
            pc.copy(
                clips = remainingClips.putting(preCompClipId, preCompClip),
                transitions = parentTransitions,
                polygons = parentPolygons,
            )
        val subComp =
            CompositionGraph(
                compositionId = subCompId,
                name = subCompName.ifBlank { subCompId },
                settings = pc.settings,
                clips = movedClips.associateBy { it.clipId }.toPersistentMap(),
                tracks = subTracks,
                transitions = subTransitions,
                polygons = subPolygons,
            )
        val comps = state.compositions.putting(subCompId, subComp).putting(pc.compositionId, parentComp)
        val nextState = state.copy(compositions = comps)
        val diagnostics =
            listOf(subComp, parentComp).flatMap { integrityDiagnostics(it.validateIntegrity(), it.compositionId) } +
                validatePreCompGraph(nextState, maxDepth).diagnostics
        if (diagnostics.isNotEmpty()) return PreCompMutationResult(state, diagnostics = diagnostics)
        return PreCompMutationResult(nextState, createdClipId = preCompClipId, createdCompId = subCompId)
    }

    /** Unpacks [preCompClipId] into the active composition, trimming children to its window. */
    fun unPreComp(
        state: ProjectState,
        preCompClipId: String,
        pruneOrphanSubComp: Boolean = true,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
    ): PreCompMutationResult {
        val pc = state.activeComposition()
        val preCompClip =
            pc.clips[preCompClipId]
                ?: return failure(state, PreCompCode.MISSING_CLIP, "Missing", clipId = preCompClipId)
        val payload =
            preCompClip.payload as? PreCompClipPayload
                ?: return failure(state, PreCompCode.NOT_A_PRECOMP_CLIP, "Not pre-comp")
        val remap = preCompClip.timeRemap
        if (preCompClip.reversed || preCompClip.sourceOutUs <= preCompClip.sourceInUs ||
            remap !is TimeRemapSpec.ConstantRate || remap.rate != 1f
        ) {
            return failure(
                state,
                PreCompCode.UNSUPPORTED_REMAP_UNPACK,
                "Unsupported remap",
                pc.compositionId,
                preCompClipId,
            )
        }
        val targetCompId = payload.targetCompId
        val target =
            state.compositions[targetCompId] ?: return failure(state, PreCompCode.MISSING_TARGET_COMP, "Target missing")
        val offsetUs = preCompClip.timelineInUs - preCompClip.sourceInUs
        val (windowStart, windowEnd) = preCompClip.timelineInUs to preCompClip.timelineOutUs

        val usedTrackIds = pc.tracks.map { it.trackId }.toMutableSet()
        val trackIdMap = LinkedHashMap<String, String>()
        for (childTrack in target.tracks) {
            val reusable = pc.tracks.firstOrNull { it.trackId == childTrack.trackId && it.type == childTrack.type }
            trackIdMap[childTrack.trackId] =
                reusable?.trackId ?: allocateUniqueId(childTrack.trackId, preCompClipId, usedTrackIds)
        }
        val resultingTrackIds = pc.tracks.map { it.trackId }.toSet() + trackIdMap.values
        var parentTracks = pc.tracks
        for (childTrack in target.tracks) {
            val mappedId = trackIdMap.getValue(childTrack.trackId)
            if (pc.tracks.any { it.trackId == mappedId }) continue
            val folder = childTrack.parentFolderId?.let { trackIdMap[it] }?.takeIf { it in resultingTrackIds }
            parentTracks = parentTracks.adding(childTrack.copy(trackId = mappedId, parentFolderId = folder))
        }

        val usedClipIds =
            pc.clips.keys
                .filter { it != preCompClipId }
                .toMutableSet()
        val childIdMap = LinkedHashMap<String, String>()
        val survivors = mutableListOf<ClipNode>()
        for (child in target.clips.values) {
            val shiftedStart = child.timelineInUs + offsetUs
            val shiftedEnd = child.timelineOutUs + offsetUs
            val clampedIn = maxOf(shiftedStart, windowStart)
            val clampedOut = minOf(shiftedEnd, windowEnd)
            if (clampedOut <= clampedIn) continue
            val headTrim = (clampedIn - shiftedStart).coerceAtLeast(0L)
            val tailTrim = (shiftedEnd - clampedOut).coerceAtLeast(0L)
            val clampedSpan = (clampedOut - clampedIn).coerceAtLeast(0L)
            if (child.timeRemap is TimeRemapSpec.VelocityBezierCurve && (headTrim > 0L || tailTrim > 0L)) {
                return failure(
                    state,
                    PreCompCode.UNSUPPORTED_CHILD_SPEED_RAMP_TRIM,
                    "Partial trim",
                    clipId = child.clipId,
                )
            }
            val trimmed =
                if (child.timeRemap is TimeRemapSpec.ConstantRate) {
                    trimChildSource(child, headTrim, tailTrim, clampedSpan)
                } else {
                    child
                }
            val newClipId = allocateUniqueId(child.clipId, preCompClipId, usedClipIds)
            childIdMap[child.clipId] = newClipId
            var unpacked = trimmed.copy(clipId = newClipId, timelineInUs = clampedIn, timelineOutUs = clampedOut)
            if (headTrim > 0L) unpacked = unpacked.shiftClipLocalKeyframes(headTrim)
            survivors += unpacked
        }
        val badTrack = survivors.firstOrNull { it.trackId !in trackIdMap }
        if (badTrack != null) {
            return failure(state, PreCompCode.MISSING_TRACK, "Unknown child track", targetCompId, badTrack.clipId)
        }

        val survivingTransitions =
            pc.transitions.filterNot { it.outgoingClipId == preCompClipId || it.incomingClipId == preCompClipId }
        val usedTransitionIds = survivingTransitions.map { it.transitionId }.toMutableSet()
        val migratedTransitions = mutableListOf<CutTransition>()
        for (t in target.transitions) {
            val outgoing = childIdMap[t.outgoingClipId] ?: continue
            val incoming = childIdMap[t.incomingClipId] ?: continue
            migratedTransitions +=
                t.copy(
                    transitionId = allocateUniqueId(t.transitionId, preCompClipId, usedTransitionIds),
                    outgoingClipId = outgoing,
                    incomingClipId = incoming,
                )
        }

        val usedPolygonIds = pc.polygons.keys.toMutableSet()
        val referencedPolygonIds = LinkedHashSet<String>()
        survivors.forEach { referencedPolygonIds += collectReferencedPolygonIds(it, target.polygons) }
        val polygonIdMap = LinkedHashMap<String, String>()
        for (id in referencedPolygonIds.sorted()) {
            if (id in target.polygons) polygonIdMap[id] = allocateUniqueId(id, preCompClipId, usedPolygonIds)
        }
        var parentPolygons = pc.polygons
        for (polygonId in referencedPolygonIds) {
            val shape = target.polygons[polygonId] ?: continue
            val mappedId = polygonIdMap[polygonId] ?: polygonId
            val other = shape.booleanOtherPolygonId?.let { polygonIdMap[it] ?: it }
            parentPolygons =
                parentPolygons.putting(mappedId, shape.copy(polygonId = mappedId, booleanOtherPolygonId = other))
        }

        var parentClips = pc.clips.removing(preCompClipId)
        for (child in survivors) {
            val remapped =
                child
                    .copy(
                        trackId = trackIdMap.getValue(child.trackId),
                        parentClipId = child.parentClipId?.let { childIdMap[it] },
                        matteSourceClipId = child.matteSourceClipId?.let { childIdMap[it] },
                    ).remapPolygonReferences(polygonIdMap)
            parentClips = parentClips.putting(remapped.clipId, remapped)
        }
        val parentComp =
            pc.copy(
                clips = parentClips,
                tracks = parentTracks,
                transitions = survivingTransitions.toPersistentList().addingAll(migratedTransitions),
                polygons = parentPolygons,
            )
        var nextState = state.copy(compositions = state.compositions.putting(pc.compositionId, parentComp))
        val canPrune = pruneOrphanSubComp && targetCompId != state.activeCompId
        if (canPrune && countPreCompReferences(nextState, targetCompId) == 0) {
            nextState = nextState.copy(compositions = nextState.compositions.removing(targetCompId))
        }
        val diagnostics =
            integrityDiagnostics(parentComp.validateIntegrity(), pc.compositionId) +
                validatePreCompGraph(nextState, maxDepth).diagnostics
        if (diagnostics.isNotEmpty()) return PreCompMutationResult(state, diagnostics = diagnostics)
        return PreCompMutationResult(nextState)
    }

    /** Flips [PreCompClipPayload.collapseTransformations] on a pre-comp clip. */
    fun toggleCollapseTransformations(
        state: ProjectState,
        preCompClipId: String,
    ): PreCompMutationResult {
        val comp = state.activeComposition()
        val clip =
            comp.clips[preCompClipId]
                ?: return failure(state, PreCompCode.MISSING_CLIP, "Clip missing", comp.compositionId, preCompClipId)
        val payload =
            clip.payload as? PreCompClipPayload
                ?: return failure(
                    state,
                    PreCompCode.NOT_A_PRECOMP_CLIP,
                    "Not a pre-comp",
                    comp.compositionId,
                    preCompClipId,
                )
        val updated = clip.copy(payload = payload.copy(collapseTransformations = !payload.collapseTransformations))
        val updatedComp = comp.copy(clips = comp.clips.putting(preCompClipId, updated))
        return PreCompMutationResult(
            state.copy(compositions = state.compositions.putting(comp.compositionId, updatedComp)),
        )
    }

    /** Switches the active composition, rejecting unknown IDs. */
    fun setActiveComposition(
        state: ProjectState,
        compId: String,
    ): PreCompMutationResult =
        if (compId in state.compositions) {
            PreCompMutationResult(state.copy(activeCompId = compId))
        } else {
            failure(state, PreCompCode.MISSING_TARGET_COMP, "Composition missing", compId)
        }

    /** Direct child pre-comp edges of [compId], sorted deterministically. */
    private fun preCompChildren(
        state: ProjectState,
        compId: String,
    ): List<Pair<String, String>> =
        state.compositions[compId]
            ?.clips
            ?.values
            ?.mapNotNull { c ->
                val target = (c.payload as? PreCompClipPayload)?.targetCompId ?: return@mapNotNull null
                target to c.clipId
            }?.sortedWith(compareBy({ it.first }, { it.second }))
            .orEmpty()

    /** Deterministic 3-color DFS detecting cycles, dangling targets and over-depth nesting. */
    fun validatePreCompGraph(
        state: ProjectState,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
    ): PreCompValidationResult {
        val safeMaxDepth = maxDepth.coerceAtLeast(1)
        val diagnostics = mutableListOf<PreCompDiagnostic>()
        val colors = mutableMapOf<String, Int>()
        val subtreeDepth = mutableMapOf<String, Int>()
        var maxObservedDepth = 0

        fun dfs(
            compId: String,
            depth: Int,
        ) {
            colors[compId] = VISITING
            if (depth > maxObservedDepth) maxObservedDepth = depth
            var deepestChild = 0
            for ((childId, clipId) in preCompChildren(state, compId)) {
                when (colors[childId] ?: UNVISITED) {
                    VISITING -> {
                        diagnostics +=
                            PreCompDiagnostic(PreCompCode.CYCLE_DETECTED, "Cycle -> $childId", compId, clipId)
                    }

                    VISITED -> {
                        val childDepth = subtreeDepth[childId] ?: 0
                        val totalDepth = depth + 1 + childDepth
                        if (totalDepth > maxObservedDepth) maxObservedDepth = totalDepth
                        if (totalDepth > safeMaxDepth) {
                            diagnostics +=
                                PreCompDiagnostic(PreCompCode.MAX_DEPTH_EXCEEDED, "Depth $totalDepth", compId, clipId)
                        }
                        if (1 + childDepth > deepestChild) deepestChild = 1 + childDepth
                    }

                    else -> {
                        if (childId !in state.compositions) {
                            diagnostics +=
                                PreCompDiagnostic(PreCompCode.MISSING_TARGET_COMP, "Target missing", compId, clipId)
                            continue
                        }
                        if (depth + 1 > safeMaxDepth) {
                            if (depth + 1 > maxObservedDepth) maxObservedDepth = depth + 1
                            diagnostics +=
                                PreCompDiagnostic(PreCompCode.MAX_DEPTH_EXCEEDED, "Depth ${depth + 1}", compId, clipId)
                        }
                        dfs(childId, depth + 1)
                        val childDepth = subtreeDepth[childId] ?: 0
                        if (depth + 1 + childDepth > maxObservedDepth) maxObservedDepth = depth + 1 + childDepth
                        if (1 + childDepth > deepestChild) deepestChild = 1 + childDepth
                    }
                }
            }
            colors[compId] = VISITED
            subtreeDepth[compId] = deepestChild
        }

        for (root in state.compositions.keys.sorted()) {
            if ((colors[root] ?: UNVISITED) == UNVISITED) dfs(root, 0)
        }
        return PreCompValidationResult(diagnostics, maxObservedDepth)
    }

    /** Counts clips across every composition whose payload targets [targetCompId]. */
    fun countPreCompReferences(
        state: ProjectState,
        targetCompId: String,
    ): Int =
        state.compositions.values.sumOf { comp ->
            comp.clips.values.count { c -> (c.payload as? PreCompClipPayload)?.targetCompId == targetCompId }
        }

    /** Exact nesting depth of [compId] (0 for a leaf), bounded and cycle-safe. */
    fun computeMaxSubCompDepth(
        state: ProjectState,
        compId: String,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
    ): Int {
        if (compId !in state.compositions) return 0
        val safeMaxDepth = maxDepth.coerceAtLeast(0)

        fun walk(
            currentId: String,
            depth: Int,
            path: Set<String>,
        ): Int {
            if (depth >= safeMaxDepth) return depth
            var deepest = depth
            for ((childId, _) in preCompChildren(state, currentId)) {
                if (childId in path || childId !in state.compositions) continue
                val childDepth = walk(childId, depth + 1, path + childId)
                if (childDepth > deepest) deepest = childDepth
            }
            return deepest
        }
        return walk(compId, 0, setOf(compId))
    }
}
