/*
 * Kinetix3D Studio — :ui-studio
 * Live GLSL editor host: debounced off-main validation, @param preservation,
 * validation-gated apply and a track-lock-guarded single-Undo commit path.
 */

package com.kinetix3d.ui.inspector

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import com.kinetix3d.media.ScheduledClip
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.render.glsl.BuiltinGlslRecipes
import com.kinetix3d.render.glsl.GlslParam
import com.kinetix3d.render.glsl.GlslSandboxValidator
import com.kinetix3d.render.glsl.GlslValidationResult
import com.kinetix3d.ui.GlslCompileErrorUi
import com.kinetix3d.ui.GlslParamUi
import com.kinetix3d.ui.GlslRecipeUi
import com.kinetix3d.ui.GlslValidationUi
import com.kinetix3d.ui.LiveGlslEditorSheet
import com.kinetix3d.ui.StudioLayoutMode
import com.kinetix3d.ui.clipLocalTimeUsFor
import com.kinetix3d.ui.resolveFxTargetClipId
import com.kinetix3d.ui.state.NodeGraphCoordinator
import com.kinetix3d.ui.state.StudioStateHolder

/** Apply is gated strictly on a valid draft (an error blocks the graph mutation). */
internal fun glslApplyEnabled(validation: GlslValidationUi): Boolean = validation.error == null

/** Param name -> channel map for a GLSL `@param` of 1..4 float components. */
internal fun glslParamChannels(
    name: String,
    values: FloatArray,
): Map<String, ParamChannel> {
    fun v(i: Int): Float = values.getOrElse(i) { 0f }.takeIf { it.isFinite() } ?: 0f
    return when (values.size) {
        0 -> {
            emptyMap()
        }

        1 -> {
            mapOf(name to ParamChannel.constant(v(0)))
        }

        2 -> {
            mapOf(name to ParamChannel.constant(v(0), v(1)))
        }

        3 -> {
            mapOf(
                name to ParamChannel.constant(v(0), v(1)),
                "$name.z" to ParamChannel.constant(v(2)),
            )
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

/** Param name -> transient override map for live `@param` previews. */
internal fun glslParamOverrides(
    nodeId: String,
    name: String,
    values: FloatArray,
): Map<OverrideKey, Float> {
    if (values.isEmpty()) return emptyMap()

    fun v(i: Int): Float = values.getOrElse(i) { 0f }.takeIf { it.isFinite() } ?: 0f
    val keys = listOf(name, "$name.y", "$name.z", "$name.w")
    return keys.take(values.size.coerceIn(1, 4)).mapIndexed { i, key -> OverrideKey(nodeId, key) to v(i) }.toMap()
}

/**
 * Clamps one validator param into a renderable [GlslParamUi]: non-finite bounds fall back to
 * 0f/1f, inverted bounds swap deterministically, and every default component is normalized
 * (-0.0f -> 0.0f), clamped into the sanitized range, or replaced by the minimum when non-finite.
 */
internal fun sanitizeGlslParam(param: GlslParam): GlslParamUi {
    val rawMin = param.min.takeIf { it.isFinite() } ?: 0f
    val rawMax = param.max.takeIf { it.isFinite() } ?: 1f
    val (safeMin, safeMax) =
        (if (rawMin <= rawMax) rawMin to rawMax else rawMax to rawMin)
            .let { (lo, hi) ->
                (if (lo == 0f) 0f else lo) to (if (hi == 0f) 0f else hi)
            }
    val safeDefault =
        param.defaultValue.map { raw ->
            val v = if (raw == 0f) 0f else raw
            if (v.isFinite()) v.coerceIn(safeMin, safeMax) else safeMin
        }
    return GlslParamUi(param.name, param.glslType, safeDefault, safeMin, safeMax)
}

/** Maps validator output into the sheet UI model, sanitizing every exposed param. */
internal fun glslValidationUiFor(src: String): GlslValidationUi =
    when (val result = GlslSandboxValidator.validate(src)) {
        is GlslValidationResult.Valid -> {
            GlslValidationUi(
                error = null,
                params = result.params.map { sanitizeGlslParam(it) },
            )
        }

        is GlslValidationResult.Invalid -> {
            GlslValidationUi(
                error = result.errors.firstOrNull()?.let { GlslCompileErrorUi(it.line, it.message) },
                params = GlslSandboxValidator.extractParamAnnotations(src).map { sanitizeGlslParam(it) },
            )
        }
    }

/** Merges GLSL `@param` channels into [graph]'s sandbox node (upserting it when absent). */
internal fun upsertGlslParamChannels(
    graph: NodeGraph,
    source: String,
    name: String,
    values: FloatArray,
    playheadUs: Long? = null,
): NodeGraph {
    val withNode = upsertGlslSandbox(graph, source)
    val node = withNode.nodes.values.firstOrNull { it.schemaId == Stage3DAndSimSchemas.GLSL_SANDBOX_ID } ?: return graph
    val params =
        NodeGraphCoordinator.mergeParamsPreservingAutomation(
            currentParams = node.params,
            params = glslParamChannels(name, values),
            playheadUs = playheadUs,
        )
    return withNode.copy(nodes = withNode.nodes.putting(node.nodeId, node.copy(params = params)))
}

/**
 * Hosts the live GLSL editor sheet. Apply is validation-gated and commits the
 * sandbox source through one track-lock-guarded Undo transaction; a `@param`
 * release on a valid draft auto-upserts the sandbox node + channels atomically.
 *
 * Touch targets: all chrome is delegated to [LiveGlslEditorSheet] and this host
 * neither reads nor overrides `LocalLargeTouchTargets` (the existing
 * `testTagsAsResourceId` wrapper stays intact). Propagating the opt-in target
 * inside the sheet - including its hardcoded `GLSL_ACTION_MIN_TARGET` for
 * Reset/Apply - is tracked for a future wave that owns LiveGlslEditorSheet.kt.
 */
@Composable
internal fun GlslEditorHost(
    holder: StudioStateHolder,
    effectiveNodeGraph: NodeGraph,
    layoutMode: StudioLayoutMode,
    activeClipProvider: () -> ScheduledClip?,
    onTextInputOrModalActiveChange: (Boolean) -> Unit = {},
) {
    val nodeGraph = holder.nodeGraph
    val targetClipId =
        resolveFxTargetClipId(
            holder.timeline.demoState,
            holder.selectedClipIdState.value,
            activeClipProvider(),
        )
    val isLocked = targetClipId?.let { holder.timeline.isClipOnLockedTrack(it) } == true
    val lockedAttempt: () -> Unit = { holder.postStatusBanner("Unlock track to edit") }
    Box(modifier = Modifier.fillMaxWidth().semantics { testTagsAsResourceId = true }) {
        LiveGlslEditorSheet(
            source = nodeGraph.glslDraftState.value,
            onSourceChange = { nodeGraph.glslDraftState.value = it },
            onApply = { source ->
                if (isLocked) {
                    lockedAttempt()
                } else {
                    holder.commitClipNodeGraph(targetClipId, effectiveNodeGraph, "Node graph saved") { base ->
                        upsertGlslSandbox(base, source)
                    }
                }
            },
            onReset = { nodeGraph.glslDraftState.value = NodeGraphCoordinator.DEFAULT_GLSL_SNIPPET },
            onDismiss = { nodeGraph.showGlslEditorState.value = false },
            onTextInputOrModalActiveChange = { active ->
                nodeGraph.glslEditorActiveState.value = active
                onTextInputOrModalActiveChange(active)
            },
            visible = nodeGraph.showGlslEditorState.value,
            compileError = nodeGraph.glslCompileErrorState.value,
            layoutMode = layoutMode,
            recipes = BuiltinGlslRecipes.ALL.map { GlslRecipeUi(it.id, it.name, it.source) },
            validateGlsl = ::glslValidationUiFor,
            onParamPreview = { name, values ->
                val glslNodeId =
                    effectiveNodeGraph.nodes.values
                        .firstOrNull { it.schemaId == Stage3DAndSimSchemas.GLSL_SANDBOX_ID }
                        ?.nodeId
                if (glslNodeId != null) {
                    nodeGraph.transientMutationManager.setBatch(glslParamOverrides(glslNodeId, name, values))
                    holder.renderViewState.value?.setTransientOverrides(
                        nodeGraph.transientMutationManager.snapshot(),
                    )
                }
            },
            onParamCommit = { name, values ->
                if (values.isEmpty()) {
                    // No components: clear any stale preview instead of emitting a 4-component
                    // constant map (mirrors handleOmniTrackpadCommit's transient cleanup) and
                    // never create a no-op Undo entry.
                    nodeGraph.transientMutationManager.clearAll()
                    holder.renderViewState.value?.setTransientOverrides(TransientOverrideMap.EMPTY)
                    return@LiveGlslEditorSheet
                }
                if (isLocked) {
                    lockedAttempt()
                } else if (!nodeGraph.isGlslValid(nodeGraph.glslDraftState.value)) {
                    holder.postStatusBanner("Fix GLSL errors before applying")
                } else {
                    holder.commitClipNodeGraph(targetClipId, effectiveNodeGraph, "GLSL param updated") { base ->
                        upsertGlslParamChannels(
                            graph = base,
                            source = nodeGraph.glslDraftState.value,
                            name = name,
                            values = values,
                            playheadUs = clipLocalTimeUsFor(holder, targetClipId.orEmpty()),
                        )
                    }
                    nodeGraph.transientMutationManager.clearAll()
                    holder.renderViewState.value?.setTransientOverrides(TransientOverrideMap.EMPTY)
                }
            },
        )
    }
}
