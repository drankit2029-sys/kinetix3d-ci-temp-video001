/*
 * Kinetix3D Studio — :ui-studio
 * Folded 3D Stage / Particles / GLSL inspector section: compact inline
 * sub-switcher, track-lock guarded 3D & particle inspectors and the built-in
 * GLSL recipe list with a single-Undo "Apply to Graph" commit.
 */

package com.kinetix3d.ui.inspector

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.media.ScheduledClip
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeGraphTopologyHelper
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.render.glsl.BuiltinGlslRecipes
import com.kinetix3d.ui.Particles3DPhysicsPanel
import com.kinetix3d.ui.Stage3DAndParticlesGraphBinding
import com.kinetix3d.ui.Stage3DInspectorPanel
import com.kinetix3d.ui.StudioLayoutMode
import com.kinetix3d.ui.clipLocalTimeUsFor
import com.kinetix3d.ui.resolveFxTargetClipId
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioTouchTarget
import java.io.File

/** Sub-tab labels of the folded 3D / Particles / GLSL section. */
internal val Stage3dSubTabLabels = listOf("3D Stage", "Particles", "GLSL")

/**
 * Folded 3D Stage / Particles / GLSL section. Every mutating path is
 * track-lock guarded; all commits are single-Undo timeline transactions.
 */
@Composable
internal fun Stage3dParticlesGlslSection(
    holder: StudioStateHolder,
    effectiveNodeGraph: NodeGraph,
    layoutMode: StudioLayoutMode,
    isTier3: Boolean,
    activeClipProvider: () -> ScheduledClip?,
    modifier: Modifier = Modifier,
    minTouchTarget: Dp = 44.dp,
) {
    val colors = LocalKinetixColors.current
    val effectiveMinTouchTarget = studioTouchTarget(minTouchTarget)
    val nodeGraph = holder.nodeGraph
    val media = holder.mediaImport
    val density = LocalDensity.current
    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    val targetClipId =
        resolveFxTargetClipId(holder.timeline.demoState, holder.selectedClipIdState.value, activeClipProvider())
    val isLocked = targetClipId?.let { holder.timeline.isClipOnLockedTrack(it) } == true
    val lockedAttempt: () -> Unit = { holder.postStatusBanner("Unlock track to edit") }
    val stage3dInitial =
        remember(effectiveNodeGraph) { Stage3DAndParticlesGraphBinding.readStage3DState(effectiveNodeGraph) }
    val particles3dInitial =
        remember(effectiveNodeGraph) { Stage3DAndParticlesGraphBinding.readParticles3DState(effectiveNodeGraph) }
    val bottomInset =
        if (WindowInsets.navigationBars.getBottom(density) > 0) {
            Modifier.windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
        } else {
            Modifier
        }
    Column(
        modifier = modifier.fillMaxWidth().padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Stage3dSubTabSwitcher(
            selectedIndex = tabIndex.coerceIn(0, 2),
            minTouchTarget = effectiveMinTouchTarget,
            onSelect = { tabIndex = it.coerceIn(0, 2) },
        )
        if (isLocked) {
            InspectorLockedTrackBanner()
        }
        when (tabIndex.coerceIn(0, 2)) {
            0 -> {
                Stage3dContentSection(holder, effectiveNodeGraph, layoutMode, isTier3, isLocked, lockedAttempt)
            }

            1 -> {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 16.dp)
                        .then(bottomInset),
                ) {
                    Particles3DPhysicsPanel(
                        initial = particles3dInitial,
                        layoutMode = layoutMode,
                        isTier3 = isTier3,
                        isLocked = isLocked,
                        onLockedAttempt = lockedAttempt,
                        onStateChange = { next ->
                            val nodeId =
                                Stage3DAndParticlesGraphBinding.findParticles3DNodeId(effectiveNodeGraph)
                                    ?: "particles3d-preview"
                            nodeGraph.transientMutationManager.setBatch(
                                Stage3DAndParticlesGraphBinding.buildParticles3DOverrides(nodeId, next, isTier3),
                            )
                            holder.renderViewState.value?.setTransientOverrides(
                                nodeGraph.transientMutationManager.snapshot(),
                            )
                        },
                        onStateCommit = { next ->
                            holder.commitClipNodeGraph(targetClipId, effectiveNodeGraph, "particles3d saved") { base ->
                                Stage3DAndParticlesGraphBinding.upsertParticles3DNode(base, next, isTier3)
                            }
                            nodeGraph.transientMutationManager.clearAll()
                            holder.renderViewState.value?.setTransientOverrides(TransientOverrideMap.EMPTY)
                        },
                    )
                }
            }

            else -> {
                GlslRecipeList(
                    holder = holder,
                    effectiveNodeGraph = effectiveNodeGraph,
                    targetClipId = targetClipId,
                    isLocked = isLocked,
                    onLockedAttempt = lockedAttempt,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp).then(bottomInset),
                )
            }
        }
    }
}

/** Compact 3-chip sub-switcher with >= 44.dp targets and literal content testTags. */
@Composable
private fun Stage3dSubTabSwitcher(
    selectedIndex: Int,
    minTouchTarget: Dp = 44.dp,
    onSelect: (Int) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Stage3dSubTabChip(
            "3D Stage",
            selectedIndex == 0,
            Modifier.weight(1f).testTag("stage3d_subtab_3d"),
            minTouchTarget,
        ) {
            onSelect(0)
        }
        Stage3dSubTabChip(
            "Particles",
            selectedIndex == 1,
            Modifier.weight(1f).testTag("stage3d_subtab_particles"),
            minTouchTarget,
        ) { onSelect(1) }
        Stage3dSubTabChip(
            "GLSL",
            selectedIndex == 2,
            Modifier.weight(1f).testTag("stage3d_subtab_glsl"),
            minTouchTarget,
        ) {
            onSelect(2)
        }
    }
}

@Composable
private fun Stage3dSubTabChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    minTouchTarget: Dp = 44.dp,
    onClick: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    Row(
        modifier =
            modifier
                .defaultMinSize(minWidth = minTouchTarget, minHeight = minTouchTarget)
                .background(
                    if (selected) colors.accentSoft else colors.surfaceControl,
                    RoundedCornerShape(StudioShapeTokens.radiusSm),
                ).clickable(role = Role.Tab, onClickLabel = "Switch to $label", onClick = onClick)
                .semantics(mergeDescendants = true) {
                    this.selected = selected
                    contentDescription = label
                }.padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = if (selected) colors.accentPrimary else colors.inkSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Built-in GLSL recipe browser with a validation-gated, single-Undo apply. */
@Composable
private fun GlslRecipeList(
    holder: StudioStateHolder,
    effectiveNodeGraph: NodeGraph,
    targetClipId: String?,
    isLocked: Boolean,
    onLockedAttempt: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    val selectedSource = holder.nodeGraph.glslDraftState.value
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "GLSL RECIPES",
            color = colors.inkSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.semantics { heading() },
        )
        BuiltinGlslRecipes.ALL.forEach { recipe ->
            val selected = selectedSource == recipe.source
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("glsl_recipe_item_${recipe.id}")
                        .defaultMinSize(minHeight = 48.dp)
                        .background(
                            if (selected) colors.surfaceControl else colors.surfaceChrome,
                            RoundedCornerShape(StudioShapeTokens.radiusSm),
                        ).semantics(mergeDescendants = true) {
                            this.selected = selected
                            contentDescription = "GLSL recipe ${recipe.name}"
                        }.clickable(role = Role.Button, onClickLabel = "Select GLSL recipe ${recipe.name}") {
                            holder.nodeGraph.glslDraftState.value = recipe.source
                        }.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = recipe.name,
                    color = if (selected) colors.accentPrimary else colors.inkPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = recipe.license,
                    color = colors.inkMuted,
                    fontSize = 10.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            text = "Apply to Graph",
            color = colors.accentPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier =
                Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .background(colors.surfaceControl, RoundedCornerShape(StudioShapeTokens.radiusSm))
                    .clickable(role = Role.Button, onClickLabel = "Apply GLSL recipe") {
                        if (isLocked) {
                            onLockedAttempt()
                        } else {
                            val source = holder.nodeGraph.glslDraftState.value
                            holder.commitClipNodeGraph(
                                targetClipId,
                                effectiveNodeGraph,
                                "GLSL recipe applied",
                            ) { base ->
                                upsertGlslSandbox(base, source)
                            }
                        }
                    }.padding(horizontal = 12.dp, vertical = 10.dp)
                    .testTag("glsl_recipe_apply_button"),
        )
        Text(
            text = "Open Live GLSL Editor",
            color = colors.inkPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier =
                Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .background(colors.surfaceControl, RoundedCornerShape(StudioShapeTokens.radiusSm))
                    .clickable(role = Role.Button, onClickLabel = "Open live GLSL editor") {
                        holder.nodeGraph.showGlslEditorState.value = true
                    }.padding(horizontal = 12.dp, vertical = 10.dp)
                    .testTag("glsl_recipe_open_editor_button"),
        )
    }
}

/** Pure GLSL sandbox upsert used by the recipe apply transaction. */
internal fun upsertGlslSandbox(
    graph: NodeGraph,
    source: String,
): NodeGraph {
    val existing = graph.nodes.values.firstOrNull { it.schemaId == Stage3DAndSimSchemas.GLSL_SANDBOX_ID }
    return if (existing != null) {
        graph.copy(
            nodes =
                graph.nodes.putting(
                    existing.nodeId,
                    existing.copy(
                        inputs = existing.inputs.put(Stage3DAndSimSchemas.GLSL_SOURCE_INPUT, NodeInput.Literal(source)),
                    ),
                ),
        )
    } else {
        val newNodeId = "glsl-sandbox-recipe"
        val spliced =
            NodeGraphTopologyHelper.insertOperatorAutoSplice(
                graph = graph,
                schemaId = Stage3DAndSimSchemas.GLSL_SANDBOX_ID,
                modeId = null,
                newNodeId = newNodeId,
            )
        val created = spliced.nodes[newNodeId] ?: return graph
        spliced.copy(
            nodes =
                spliced.nodes.putting(
                    newNodeId,
                    created.copy(
                        inputs = created.inputs.put(Stage3DAndSimSchemas.GLSL_SOURCE_INPUT, NodeInput.Literal(source)),
                    ),
                ),
        )
    }
}

internal fun stage3dModelName(
    holder: StudioStateHolder,
    graph: NodeGraph,
): String? =
    Stage3DAndParticlesGraphBinding.readStage3DModelUri(graph)?.let { uri ->
        holder.timeline.demoState.mediaPool.values
            .firstOrNull { it.uri == uri }
            ?.name
            ?.takeIf { it.isNotBlank() }
            ?: File(uri).name
    }

internal fun hasStage3dCameraKeyframes(graph: NodeGraph): Boolean =
    graph.nodes.values
        .firstOrNull { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID }
        ?.params
        ?.let { p ->
            listOf("orbitYaw", "orbitPitch", "dolly", "fov").any { k -> p[k]?.curve?.keyframes?.isNotEmpty() == true }
        } == true

/** NaN / ±Inf collapses to [fallback] so camera keyframes never persist non-finite values. */
private fun safeFinite(
    value: Float,
    fallback: Float,
): Float = if (value.isFinite()) value else fallback

internal fun keyStage3dCamera(
    holder: StudioStateHolder,
    effectiveNodeGraph: NodeGraph,
    targetClipId: String?,
) {
    if (targetClipId == null) {
        holder.postStatusBanner("Select a video clip first")
        return
    }
    val stage3dNodeId =
        effectiveNodeGraph.nodes.values
            .firstOrNull { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID }
            ?.nodeId
    val overrides = holder.nodeGraph.transientMutationManager.snapshot()

    fun liveOverride(
        key: String,
        fallback: Float,
    ): Float =
        stage3dNodeId?.let { overrides[OverrideKey(it, key)] }
            ?: overrides[OverrideKey("stage3d-preview", key)]
            ?: fallback
    val stageState = Stage3DAndParticlesGraphBinding.readStage3DState(effectiveNodeGraph)
    val ptsUs = clipLocalTimeUsFor(holder, targetClipId)
    holder.commitClipNodeGraph(targetClipId, effectiveNodeGraph, "camera keyframed") { base ->
        Stage3DAndParticlesGraphBinding.addStage3DCameraKeyframe(
            graph = base,
            ptsUs = ptsUs,
            orbitYawDeg = safeFinite(liveOverride("orbitYaw", 0f), 0f),
            orbitPitchDeg = safeFinite(liveOverride("orbitPitch", 0f), 0f),
            dolly = safeFinite(liveOverride("dolly", 1f), 1f),
            fovDeg = safeFinite(liveOverride("fov", stageState.fovDeg), 45f),
        )
    }
    listOfNotNull(stage3dNodeId, "stage3d-preview").forEach { id ->
        listOf("orbitYaw", "orbitPitch", "dolly", "fov").forEach { key ->
            holder.nodeGraph.transientMutationManager.clear(OverrideKey(id, key))
        }
    }
    holder.renderViewState.value?.setTransientOverrides(holder.nodeGraph.transientMutationManager.snapshot())
}
