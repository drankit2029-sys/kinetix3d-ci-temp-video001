/*
 * Kinetix3D Studio — :ui-studio
 * 3D Stage inspector content extracted from Stage3dParticlesGlslSection.kt:
 * transient preview overrides during drag, single-Undo commits on release and
 * clip-local camera keyframes.
 */

package com.kinetix3d.ui.inspector

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.ui.Stage3DAndParticlesGraphBinding
import com.kinetix3d.ui.Stage3DInspectorPanel
import com.kinetix3d.ui.StudioLayoutMode
import com.kinetix3d.ui.resolveFxTargetClipId
import com.kinetix3d.ui.state.StudioStateHolder

@Composable
internal fun Stage3dContentSection(
    holder: StudioStateHolder,
    effectiveNodeGraph: NodeGraph,
    layoutMode: StudioLayoutMode,
    isTier3: Boolean,
    isLocked: Boolean,
    lockedAttempt: () -> Unit,
) {
    val nodeGraph = holder.nodeGraph
    val media = holder.mediaImport
    val stage3dInitial =
        remember(effectiveNodeGraph) { Stage3DAndParticlesGraphBinding.readStage3DState(effectiveNodeGraph) }
    val targetClipId =
        resolveFxTargetClipId(holder.timeline.demoState, holder.selectedClipIdState.value, null)

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 16.dp),
    ) {
        Stage3DInspectorPanel(
            initial = stage3dInitial,
            layoutMode = layoutMode,
            isTier3 = isTier3,
            isLocked = isLocked,
            onLockedAttempt = lockedAttempt,
            onStateChange = { next ->
                val nodeId =
                    Stage3DAndParticlesGraphBinding.findStage3DNodeId(effectiveNodeGraph)
                        ?: "stage3d-preview"
                nodeGraph.transientMutationManager.setBatch(
                    Stage3DAndParticlesGraphBinding.buildStage3DOverrides(nodeId, next, isTier3),
                )
                holder.renderViewState.value?.setTransientOverrides(
                    nodeGraph.transientMutationManager.snapshot(),
                )
            },
            onStateCommit = { next ->
                holder.commitClipNodeGraph(targetClipId, effectiveNodeGraph, "stage3d saved") { base ->
                    Stage3DAndParticlesGraphBinding.upsertStage3DNode(base, next, isTier3)
                }
                nodeGraph.transientMutationManager.clearAll()
                holder.renderViewState.value?.setTransientOverrides(TransientOverrideMap.EMPTY)
            },
            onImportGlb = { media.launchGlbImport() },
            onRemoveGlb =
                if (Stage3DAndParticlesGraphBinding.readStage3DModelUri(effectiveNodeGraph) != null) {
                    {
                        holder.commitClipNodeGraph(
                            targetClipId,
                            effectiveNodeGraph,
                            "stage3d glb removed",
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
            loadedModelName = stage3dModelName(holder, effectiveNodeGraph),
            onDismissGlbError = { media.glbErrorState.value = null },
            onKeyCamera = {
                if (isLocked) {
                    lockedAttempt()
                } else {
                    keyStage3dCamera(holder, effectiveNodeGraph, targetClipId)
                }
            },
            hasCameraKeyframes = hasStage3dCameraKeyframes(effectiveNodeGraph),
        )
    }
}
