/*
 * Kinetix3D Studio — :ui-studio
 * Extracted 3D / GLSL Inspector sub-tab: 3D Stage | Particles | GLSL segmented
 * bar hosting the 3D stage inspector, the particles/physics inspector and the
 * inline GLSL recipe pane with its Live GLSL Editor launcher. Each sub-tab owns
 * exactly one vertical scroller.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.media.ScheduledClip
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import java.io.File

/**
 * TASK-013B §4.1: consolidated 3D / GLSL Inspector sub-tab. The host resolves
 * STAGE_3D_GLSL_TAB = 8 to this tab; each sub-tab keeps a single vertical
 * scroller so nested same-axis scroll never fights touch gestures.
 */
@Composable
internal fun Stage3dGlslInspectorTab(
    modifier: Modifier,
    holder: StudioStateHolder,
    effectiveNodeGraph: NodeGraph,
    layoutMode: StudioLayoutMode,
    isTier3: Boolean,
    activeClipProvider: () -> ScheduledClip?,
    onGraphChanged: () -> Unit = {},
) {
    val nodeGraph = holder.nodeGraph
    val media = holder.mediaImport
    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    val stage3dInitial =
        remember(effectiveNodeGraph) { Stage3DAndParticlesGraphBinding.readStage3DState(effectiveNodeGraph) }
    val particles3dInitial =
        remember(effectiveNodeGraph) { Stage3DAndParticlesGraphBinding.readParticles3DState(effectiveNodeGraph) }
    Column(
        modifier = modifier.fillMaxSize().padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ObsidianSegmentedBar(
            items = listOf("3D Stage", "Particles", "GLSL"),
            selectedIndex = clampStage3dGlslTab(tabIndex),
            onSelect = { tabIndex = clampStage3dGlslTab(it) },
            modifier = Modifier.fillMaxWidth(),
            minTouchTarget = 36.dp,
            equalWeight = true,
        )
        when (clampStage3dGlslTab(tabIndex)) {
            0 -> {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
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
                }
            }

            1 -> {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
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
            }

            else -> {
                GlslRecipePane(
                    holder = holder,
                    effectiveNodeGraph = effectiveNodeGraph,
                    onGraphChanged = onGraphChanged,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
            }
        }
    }
}

private data class InspectorGlslRecipe(
    val name: String,
    val source: String,
)

private val InlineGlslRecipes: List<InspectorGlslRecipe> =
    listOf(
        InspectorGlslRecipe("Passthrough", "vec4 kinetix(vec4 c) { return c; }"),
        InspectorGlslRecipe("Invert", "vec4 kinetix(vec4 c) { return vec4(1.0 - c.rgb, c.a); }"),
        InspectorGlslRecipe(
            "Vignette",
            "vec4 kinetix(vec4 c) { vec2 p = c.xy - 0.5; return c * smoothstep(0.75, 0.2, length(p)); }",
        ),
    )

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GlslRecipePane(
    holder: StudioStateHolder,
    effectiveNodeGraph: NodeGraph,
    onGraphChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "GLSL RECIPES",
            color = colors.inkSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
        InlineGlslRecipes.forEach { recipe ->
            val selected = holder.nodeGraph.glslDraftState.value == recipe.source
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .background(
                            if (selected) colors.surfaceControl else colors.surfaceChrome,
                            RoundedCornerShape(StudioShapeTokens.radiusSm),
                        ).clickable(role = Role.Button) {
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
                )
                Spacer(Modifier.weight(1f))
                if (selected) {
                    Icon(
                        imageVector = StudioIcons.Check,
                        contentDescription = "Selected",
                        tint = colors.accentPrimary,
                        modifier = Modifier.width(16.dp).height(16.dp),
                    )
                }
            }
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Apply to Graph",
                color = colors.accentPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .background(colors.surfaceControl, RoundedCornerShape(StudioShapeTokens.radiusSm))
                        .clickable(role = Role.Button) {
                            holder.nodeGraph.applyGlslSource(effectiveNodeGraph, holder.nodeGraph.glslDraftState.value)
                            onGraphChanged()
                        }.padding(horizontal = 12.dp, vertical = 10.dp),
            )
            Text(
                text = "Open Live GLSL Editor",
                color = colors.inkPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .background(colors.surfaceControl, RoundedCornerShape(StudioShapeTokens.radiusSm))
                        .clickable(role = Role.Button) {
                            holder.nodeGraph.showGlslEditorState.value = true
                        }.padding(horizontal = 12.dp, vertical = 10.dp),
            )
        }
    }
}
