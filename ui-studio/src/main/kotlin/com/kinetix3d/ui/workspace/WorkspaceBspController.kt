/*
 * Kinetix3D Studio — :ui-studio
 * TASK-012D §2.2.1: @Stable BSP workspace controller.
 *
 * Owns the per-form-factor BSP tree, the single-SurfaceView viewport arbiter,
 * the Portrait bottom-pane switcher and the zero-recomp sash ratio state. All
 * disk IO is delegated through callbacks; this class never touches the main
 * thread file system and never reads Compose state from the app root scope.
 */

package com.kinetix3d.ui.workspace

import android.util.Log
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import java.util.Locale

/**
 * @Stable controller for the multipurpose BSP workspace.
 *
 * [rootState] is only read inside leaf compositions (BspWorkspaceShell /
 * BspSplitLayout measure policy), never from KinetixStudioApp's root body.
 * Sash drags mutate [sashRatioState] float values exclusively, so dragging a
 * sash performs zero composition (KinetixRecomp == 0).
 */
@Stable
class WorkspaceBspController(
    initialFormFactor: WorkspaceFormFactor = WorkspaceFormFactor.STANDARD_PORTRAIT,
) {
    val formFactorState: MutableState<WorkspaceFormFactor> = mutableStateOf(initialFormFactor)
    val rootState: MutableState<WorkspaceBspNode> = mutableStateOf(defaultWorkspaceBspTree(initialFormFactor))
    val activeViewportPaneIdState: MutableState<String?> =
        mutableStateOf(defaultWorkspaceBspTree(initialFormFactor).findViewportPaneIds().firstOrNull())
    val focusedPaneIdState: MutableState<String?> =
        mutableStateOf(defaultWorkspaceBspTree(initialFormFactor).allLeaves().firstOrNull()?.paneId)
    val maximizedPaneIdState: MutableState<String?> = mutableStateOf(null)
    val splitModeActiveState: MutableState<Boolean> = mutableStateOf(false)
    val mergePreviewTargetState: MutableState<BspMergePreviewTarget?> = mutableStateOf(null)
    var priorPortraitBottomPaneType: WorkspacePaneType = WorkspacePaneType.TIMELINE

    // ---- Per-form-factor in-memory caches (only written when hydrated) ----
    private val cachedTreesByFormFactor: MutableMap<WorkspaceFormFactor, WorkspaceBspNode> = mutableMapOf()
    private val cachedPresetsByFormFactor: MutableMap<WorkspaceFormFactor, List<BspCustomPreset>> = mutableMapOf()
    private val hydratedLayoutFormFactors: MutableSet<WorkspaceFormFactor> = mutableSetOf()
    private val hydratedPresetFormFactors: MutableSet<WorkspaceFormFactor> = mutableSetOf()

    // ---- Monotonic race guards (incremented on every local mutation / unhydrated switch) ----
    private val layoutLoadEpoch: MutableMap<WorkspaceFormFactor, Long> = mutableMapOf()
    private val presetLoadEpoch: MutableMap<WorkspaceFormFactor, Long> = mutableMapOf()

    // ---- Zero-recomp per-split sash ratio state ----
    private val sashRatioStates: MutableMap<String, MutableFloatState> = mutableMapOf()

    // ---- User-saved presets ----
    val customPresetsState: MutableState<List<BspCustomPreset>> = mutableStateOf(emptyList())

    // ---- Composition-injected side effects ----
    var onPersist: ((WorkspaceFormFactor, WorkspaceBspNode) -> Unit)? = null
    var onPersistCustomPresets: ((WorkspaceFormFactor, List<BspCustomPreset>) -> Unit)? = null
    var onWorkspaceModeSync: (() -> Unit)? = null
    var onPreviewVisibilityChanged: ((Boolean) -> Unit)? = null

    init {
        syncSashRatioStates()
    }

    // ---- Hydration / epoch accessors ----

    fun isLayoutHydrated(formFactor: WorkspaceFormFactor): Boolean = formFactor in hydratedLayoutFormFactors

    fun isPresetsHydrated(formFactor: WorkspaceFormFactor): Boolean = formFactor in hydratedPresetFormFactors

    fun currentLayoutLoadEpoch(formFactor: WorkspaceFormFactor): Long = layoutLoadEpoch[formFactor] ?: 0L

    fun currentPresetLoadEpoch(formFactor: WorkspaceFormFactor): Long = presetLoadEpoch[formFactor] ?: 0L

    private fun bumpLayoutEpoch(formFactor: WorkspaceFormFactor) {
        layoutLoadEpoch[formFactor] = currentLayoutLoadEpoch(formFactor) + 1L
    }

    private fun bumpPresetEpoch(formFactor: WorkspaceFormFactor) {
        presetLoadEpoch[formFactor] = currentPresetLoadEpoch(formFactor) + 1L
    }

    // ---- Zero-recomp sash ratio state ----

    fun sashRatioState(
        splitId: String,
        fallbackRatio: Float,
    ): MutableFloatState =
        sashRatioStates.getOrPut(splitId) {
            mutableFloatStateOf(if (fallbackRatio.isFinite()) fallbackRatio else 0.5f)
        }

    /** Mutates ONLY the sash float state (KinetixRecomp == 0) using live drag range [0.08f..0.92f]. */
    fun updateLiveSashRatio(
        splitId: String,
        newRatio: Float,
        @Suppress("UNUSED_PARAMETER") containerSizeDp: BspSizeDp? = null,
    ) {
        val split = rootState.value.findSplit(splitId) ?: return
        sashRatioState(splitId, split.ratio).floatValue = clampLiveSashDragRatio(newRatio)
    }

    /** Commits the live sash ratio to [rootState], logs telemetry and persists on IO. */
    fun commitSashRatio(
        splitId: String,
        containerSizeDp: BspSizeDp? = null,
    ) {
        val root = rootState.value
        val split = root.findSplit(splitId) ?: return
        val live = sashRatioState(splitId, split.ratio).floatValue
        val clamped =
            root.clampRatioForBounds(
                splitId = splitId,
                requestedRatio = live,
                containerSizeDp = containerSizeDp,
                formFactor = formFactorState.value,
                inspectorActive = isInspectorActive(),
            )
        sashRatioState(splitId, clamped).floatValue = clamped
        if (clamped == split.ratio) return
        rootState.value = root.updateSplitRatio(splitId, clamped)
        markLayoutMutated()
        logBsp("event=ratio splitId=$splitId ratio=${formatRatio(clamped)}")
        persistLayout()
    }

    /** Double-tap reset: restores the canonical preset ratio for [splitId]. */
    fun resetSplitRatio(splitId: String): Boolean {
        val root = rootState.value
        val presetSplit = defaultWorkspaceBspTree(formFactorState.value).findSplit(splitId) ?: return false
        val split = root.findSplit(splitId) ?: return false
        if (split.ratio == presetSplit.ratio) return false
        rootState.value = root.updateSplitRatio(splitId, presetSplit.ratio)
        sashRatioState(splitId, presetSplit.ratio).floatValue = presetSplit.ratio
        markLayoutMutated()
        logBsp(
            "event=ratio splitId=$splitId ratio=${formatRatio(presetSplit.ratio)} reset=true",
        )
        persistLayout()
        return true
    }

    // ---- Tree operations ----

    fun splitPane(
        paneId: String,
        axis: BspSplitAxis = BspSplitAxis.VERTICAL,
        newType: WorkspacePaneType? = null,
        ratio: Float = 0.5f,
    ): Boolean {
        val before = rootState.value
        if (!before.canSplitPane(paneId)) return false
        val after = before.splitPane(paneId = paneId, axis = axis, newType = newType, ratio = ratio)
        if (after == before) return false
        splitModeActiveState.value = false
        val newLeaf =
            after.allLeaves().firstOrNull { leaf -> before.findLeaf(leaf.paneId) == null }
        rootState.value = after
        newLeaf?.let {
            focusedPaneIdState.value = it.paneId
            if (it.type == WorkspacePaneType.VIEWPORT) activeViewportPaneIdState.value = it.paneId
        }
        syncSashRatioStates()
        markLayoutMutated()
        logBsp("event=split paneId=$paneId axis=${axis.name} ratio=${formatRatio(ratio)} leaves=${after.leafCount()}")
        persistLayout()
        return true
    }

    fun enterSplitMode(): Boolean {
        if (rootState.value.leafCount() >= BSP_MAX_LEAVES) return false
        maximizedPaneIdState.value = null
        mergePreviewTargetState.value = null
        splitModeActiveState.value = true
        logBsp("event=split_mode active=true leaves=${rootState.value.leafCount()}")
        return true
    }

    fun exitSplitMode() {
        if (splitModeActiveState.value) {
            splitModeActiveState.value = false
            logBsp("event=split_mode active=false")
        }
    }

    fun updateMergePreviewTarget(target: BspMergePreviewTarget?) {
        if (mergePreviewTargetState.value != target) {
            mergePreviewTargetState.value = target
        }
    }

    /** Collapses [splitId] into its first or second child (slide-to-merge or tap-pill Merge). */
    fun mergeSplitCollapse(
        splitId: String,
        keepFirst: Boolean,
    ): Boolean {
        val before = rootState.value
        if (before.findSplit(splitId) == null) return false
        val after = before.collapseSplit(splitId, keepFirst)
        if (after == before) return false
        mergePreviewTargetState.value = null
        rootState.value = after
        maximizedPaneIdState.value = maximizedPaneIdState.value?.takeIf { after.findLeaf(it) != null }
        syncSashRatioStates()
        reconcileFocusedPane()
        reconcileActiveViewport()
        onWorkspaceModeSync?.invoke()
        markLayoutMutated()
        logBsp("event=merge splitId=$splitId keepFirst=$keepFirst leaves=${after.leafCount()}")
        persistLayout()
        return true
    }

    fun joinPane(paneId: String): Boolean {
        val before = rootState.value
        if (before.leafCount() <= 1) return false
        val after = before.joinPane(paneId)
        if (after == before) return false
        rootState.value = after
        maximizedPaneIdState.value = maximizedPaneIdState.value?.takeIf { after.findLeaf(it) != null }
        syncSashRatioStates()
        reconcileFocusedPane()
        reconcileActiveViewport()
        markLayoutMutated()
        logBsp("event=join paneId=$paneId leaves=${after.leafCount()}")
        persistLayout()
        return true
    }

    fun swapPaneType(
        paneId: String,
        newType: WorkspacePaneType,
    ): Boolean {
        val before = rootState.value
        val leaf = before.findLeaf(paneId) ?: return false
        if (leaf.type == newType) return false
        rootState.value = before.swapPaneType(paneId, newType)
        reconcileActiveViewport()
        onWorkspaceModeSync?.invoke()
        markLayoutMutated()
        logBsp("event=swap paneId=$paneId type=${newType.name}")
        persistLayout()
        return true
    }

    /**
     * Focuses an existing pane of [targetType], or retypes the focused (or first
     * non-viewport) pane when none exists. Used by wide form factors where the
     * legacy FX/Audio sheets now route into first-class BSP panes.
     */
    fun focusOrSwapWorkspacePane(targetType: WorkspacePaneType): Boolean {
        val root = rootState.value
        val existing = root.allLeaves().firstOrNull { it.type == targetType }
        if (existing != null) {
            focusedPaneIdState.value = existing.paneId
            if (targetType == WorkspacePaneType.VIEWPORT) {
                activeViewportPaneIdState.value = existing.paneId
                reconcileActiveViewport()
            }
            return true
        }
        val viewportIds = root.findViewportPaneIds()
        val focusedLeaf = focusedPaneIdState.value?.let { root.findLeaf(it) }
        val isSoleViewportFocused =
            targetType != WorkspacePaneType.VIEWPORT &&
                focusedLeaf != null &&
                focusedLeaf.type == WorkspacePaneType.VIEWPORT &&
                viewportIds.size == 1
        val secondaryNonViewport =
            (root as? WorkspaceBspNode.Split)
                ?.second
                ?.allLeaves()
                ?.firstOrNull { it.type != WorkspacePaneType.VIEWPORT }
        val anyNonViewport =
            secondaryNonViewport
                ?: root.allLeaves().firstOrNull { it.type != WorkspacePaneType.VIEWPORT }
        val target =
            when {
                isSoleViewportFocused -> anyNonViewport ?: focusedLeaf
                focusedLeaf != null -> focusedLeaf
                else -> anyNonViewport ?: root.allLeaves().firstOrNull() ?: return false
            }
        val swapped = swapPaneType(target.paneId, targetType)
        if (swapped) {
            focusedPaneIdState.value = target.paneId
        }
        return swapped
    }

    fun focusViewportPane(paneId: String): Boolean {
        if (rootState.value.findLeaf(paneId)?.type != WorkspacePaneType.VIEWPORT) return false
        activeViewportPaneIdState.value = paneId
        focusedPaneIdState.value = paneId
        reconcileActiveViewport()
        return true
    }

    fun toggleMaximizePane(paneId: String): Boolean {
        if (rootState.value.findLeaf(paneId) == null) return false
        maximizedPaneIdState.value = if (maximizedPaneIdState.value == paneId) null else paneId
        focusedPaneIdState.value = paneId
        return true
    }

    /**
     * Portrait 1-tap bottom pane switcher. Tapping the active type returns to the
     * previous pane type (TIMELINE by default); switching to an inspector-like
     * pane raises the root split ratio to >= 42% so live preview stays >= 42% tall.
     */
    fun togglePortraitBottomPane(targetType: WorkspacePaneType): Boolean {
        val root = rootState.value as? WorkspaceBspNode.Split ?: return false
        if (root.axis != BspSplitAxis.VERTICAL) return false
        val lower =
            root.second.allLeaves().firstOrNull { it.type != WorkspacePaneType.VIEWPORT }
                ?: root.second.allLeaves().firstOrNull()
                ?: return false
        if (lower.type == targetType) {
            val returnType =
                priorPortraitBottomPaneType.takeIf { it != targetType } ?: WorkspacePaneType.TIMELINE
            priorPortraitBottomPaneType = WorkspacePaneType.TIMELINE
            rootState.value = root.swapPaneType(lower.paneId, returnType)
        } else {
            priorPortraitBottomPaneType = lower.type
            rootState.value = root.swapPaneType(lower.paneId, targetType)
        }
        return finishPortraitBottomPaneSwap(root, targetType)
    }

    /**
     * Shows [targetType] in the Portrait bottom pane absolutely (debug/automation
     * intents). Same inspector ratio clamp, reconciliation and persistence side
     * effects as [togglePortraitBottomPane], but never toggles back to the prior
     * type when the pane is already showing [targetType].
     */
    fun setPortraitBottomPaneType(targetType: WorkspacePaneType): Boolean {
        val root = rootState.value as? WorkspaceBspNode.Split ?: return false
        if (root.axis != BspSplitAxis.VERTICAL) return false
        val lower =
            root.second.allLeaves().firstOrNull { it.type != WorkspacePaneType.VIEWPORT }
                ?: root.second.allLeaves().firstOrNull()
                ?: return false
        if (lower.type == targetType) return true
        priorPortraitBottomPaneType = lower.type
        rootState.value = root.swapPaneType(lower.paneId, targetType)
        return finishPortraitBottomPaneSwap(root, targetType)
    }

    private fun finishPortraitBottomPaneSwap(
        root: WorkspaceBspNode.Split,
        targetType: WorkspacePaneType,
    ): Boolean {
        if (targetType in InspectorLikePaneTypes) {
            val updated = rootState.value
            val minRatio =
                updated.clampRatioForBounds(
                    splitId = root.splitId,
                    requestedRatio = BSP_PORTRAIT_INSPECTOR_MIN_RATIO,
                    containerSizeDp = null,
                    formFactor = formFactorState.value,
                    inspectorActive = true,
                )
            val current =
                (updated.findSplit(root.splitId) ?: root).ratio
            if (current < minRatio) {
                rootState.value = updated.updateSplitRatio(root.splitId, minRatio)
                sashRatioState(root.splitId, minRatio).floatValue = minRatio
            }
        }
        syncSashRatioStates()
        reconcileFocusedPane()
        reconcileActiveViewport()
        onWorkspaceModeSync?.invoke()
        markLayoutMutated()
        logBsp("event=portrait_bottom_pane type=${targetType.name}")
        persistLayout()
        return true
    }

    // ---- Form factor switching ----

    fun onFormFactorChanged(newFormFactor: WorkspaceFormFactor) {
        val outgoing = formFactorState.value
        if (outgoing == newFormFactor) return
        if (isLayoutHydrated(outgoing)) cachedTreesByFormFactor[outgoing] = rootState.value
        if (isPresetsHydrated(outgoing)) cachedPresetsByFormFactor[outgoing] = customPresetsState.value
        formFactorState.value = newFormFactor
        rootState.value =
            if (isLayoutHydrated(newFormFactor)) {
                cachedTreesByFormFactor[newFormFactor] ?: defaultWorkspaceBspTree(newFormFactor)
            } else {
                defaultWorkspaceBspTree(newFormFactor)
            }
        customPresetsState.value =
            if (isPresetsHydrated(newFormFactor)) {
                cachedPresetsByFormFactor[newFormFactor] ?: emptyList()
            } else {
                emptyList()
            }
        maximizedPaneIdState.value = null
        splitModeActiveState.value = false
        mergePreviewTargetState.value = null
        priorPortraitBottomPaneType = WorkspacePaneType.TIMELINE
        syncSashRatioStates()
        focusedPaneIdState.value =
            rootState.value
                .allLeaves()
                .firstOrNull()
                ?.paneId
        reconcileActiveViewport()
        onWorkspaceModeSync?.invoke()
        if (!isLayoutHydrated(newFormFactor)) bumpLayoutEpoch(newFormFactor)
        if (!isPresetsHydrated(newFormFactor)) bumpPresetEpoch(newFormFactor)
    }

    // ---- IO hydration ----

    /** Applies a loaded layout; stale epochs / mismatched form factors are ignored. */
    fun applyLoadedTree(
        expectedFormFactor: WorkspaceFormFactor,
        capturedEpoch: Long,
        tree: WorkspaceBspNode,
    ): Boolean {
        if (expectedFormFactor != formFactorState.value) return false
        if (capturedEpoch != currentLayoutLoadEpoch(expectedFormFactor)) return false
        hydratedLayoutFormFactors += expectedFormFactor
        val normalized = tree.validateAndNormalize()
        cachedTreesByFormFactor[expectedFormFactor] = normalized
        rootState.value = normalized
        syncSashRatioStates()
        reconcileFocusedPane()
        reconcileActiveViewport()
        onWorkspaceModeSync?.invoke()
        return true
    }

    fun applyLoadedCustomPresets(
        expectedFormFactor: WorkspaceFormFactor,
        capturedEpoch: Long,
        presets: List<BspCustomPreset>,
    ): Boolean {
        if (expectedFormFactor != formFactorState.value) return false
        if (capturedEpoch != currentPresetLoadEpoch(expectedFormFactor)) return false
        val filtered = presets.filter { it.formFactor == expectedFormFactor }
        hydratedPresetFormFactors += expectedFormFactor
        cachedPresetsByFormFactor[expectedFormFactor] = filtered
        customPresetsState.value = filtered
        return true
    }

    fun resetLayout(): Boolean {
        val formFactor = formFactorState.value
        rootState.value = defaultWorkspaceBspTree(formFactor)
        maximizedPaneIdState.value = null
        splitModeActiveState.value = false
        mergePreviewTargetState.value = null
        priorPortraitBottomPaneType = WorkspacePaneType.TIMELINE
        syncSashRatioStates()
        focusedPaneIdState.value =
            rootState.value
                .allLeaves()
                .firstOrNull()
                ?.paneId
        reconcileActiveViewport()
        onWorkspaceModeSync?.invoke()
        markLayoutMutated()
        logBsp("event=reset formFactor=${formFactor.name}")
        persistLayout()
        return true
    }

    // ---- Custom saved presets ----

    fun saveCustomPreset(
        rawName: String,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): BspCustomPreset? {
        val name = sanitizeBspPresetName(rawName)
        if (name.isEmpty()) return null
        val formFactor = formFactorState.value
        hydratedPresetFormFactors += formFactor
        bumpPresetEpoch(formFactor)
        val current = customPresetsState.value
        val existing = current.firstOrNull { it.name.equals(name, ignoreCase = true) }
        val preset =
            if (existing != null) {
                existing.copy(
                    name = name,
                    root = rootState.value,
                    savedAtEpochMs = nowEpochMs,
                )
            } else {
                BspCustomPreset(
                    id = uniquePresetId(nowEpochMs, current),
                    name = name,
                    formFactor = formFactor,
                    root = rootState.value,
                    savedAtEpochMs = nowEpochMs,
                )
            }
        val merged = (current.filterNot { it.id == preset.id } + preset).sortedBy { it.savedAtEpochMs }
        val capped = if (merged.size > BSP_MAX_CUSTOM_PRESETS_PER_FORM_FACTOR) merged.drop(1) else merged
        customPresetsState.value = capped
        cachedPresetsByFormFactor[formFactor] = capped
        logBsp("event=preset_save name=$name formFactor=${formFactor.name}")
        onPersistCustomPresets?.invoke(formFactor, capped)
        return preset
    }

    fun applyCustomPreset(presetId: String): Boolean {
        val formFactor = formFactorState.value
        val preset =
            customPresetsState.value.firstOrNull {
                it.id == presetId || it.name.equals(presetId, ignoreCase = true)
            } ?: return false
        if (preset.formFactor != formFactor) return false
        hydratedLayoutFormFactors += formFactor
        bumpLayoutEpoch(formFactor)
        maximizedPaneIdState.value = null
        val normalized = preset.root.validateAndNormalize()
        cachedTreesByFormFactor[formFactor] = normalized
        rootState.value = normalized
        syncSashRatioStates()
        reconcileFocusedPane()
        reconcileActiveViewport()
        onWorkspaceModeSync?.invoke()
        logBsp("event=preset_apply name=${preset.name} formFactor=${formFactor.name}")
        persistLayout()
        return true
    }

    fun deleteCustomPreset(presetId: String): Boolean {
        val formFactor = formFactorState.value
        val current = customPresetsState.value
        val preset =
            current.firstOrNull {
                it.id == presetId || it.name.equals(presetId, ignoreCase = true)
            } ?: return false
        hydratedPresetFormFactors += formFactor
        bumpPresetEpoch(formFactor)
        val updated = current.filterNot { it.id == preset.id }
        customPresetsState.value = updated
        cachedPresetsByFormFactor[formFactor] = updated
        logBsp("event=preset_delete name=${preset.name} formFactor=${formFactor.name}")
        onPersistCustomPresets?.invoke(formFactor, updated)
        return true
    }

    // ---- Reconciliation ----

    /**
     * Single-SurfaceView arbiter: keeps [activeViewportPaneIdState] pointing at an
     * existing VIEWPORT leaf and mirrors preview visibility. With zero viewport
     * leaves the SurfaceView is parked at 0x0 (surfaceDestroyed == 0).
     */
    fun reconcileActiveViewport() {
        val viewportIds = rootState.value.findViewportPaneIds()
        val active = activeViewportPaneIdState.value
        if (viewportIds.isEmpty()) {
            activeViewportPaneIdState.value = null
            onPreviewVisibilityChanged?.invoke(false)
            return
        }
        if (active == null || active !in viewportIds) {
            activeViewportPaneIdState.value = viewportIds.first()
        }
        onPreviewVisibilityChanged?.invoke(true)
    }

    fun reconcileFocusedPane() {
        val focused = focusedPaneIdState.value
        if (focused == null || rootState.value.findLeaf(focused) == null) {
            focusedPaneIdState.value =
                rootState.value
                    .allLeaves()
                    .firstOrNull()
                    ?.paneId
        }
    }

    // ---- Internals ----

    private fun markLayoutMutated() {
        val formFactor = formFactorState.value
        hydratedLayoutFormFactors += formFactor
        bumpLayoutEpoch(formFactor)
    }

    private fun persistLayout() {
        onPersist?.invoke(formFactorState.value, rootState.value)
    }

    private fun isInspectorActive(): Boolean {
        val lower =
            (rootState.value as? WorkspaceBspNode.Split)
                ?.second
                ?.allLeaves()
                ?.any {
                    it.type == WorkspacePaneType.INSPECTOR_FX ||
                        it.type == WorkspacePaneType.AUDIO_MIXER
                }
        return lower == true
    }

    private fun syncSashRatioStates() {
        forEachSplit(rootState.value) { split ->
            sashRatioState(split.splitId, split.ratio).floatValue = split.ratio
        }
    }

    private fun forEachSplit(
        node: WorkspaceBspNode,
        action: (WorkspaceBspNode.Split) -> Unit,
    ) {
        when (node) {
            is WorkspaceBspNode.Leaf -> {
                Unit
            }

            is WorkspaceBspNode.Split -> {
                action(node)
                forEachSplit(node.first, action)
                forEachSplit(node.second, action)
            }
        }
    }

    private fun uniquePresetId(
        nowEpochMs: Long,
        presets: List<BspCustomPreset>,
    ): String {
        val base = "preset-$nowEpochMs"
        if (presets.none { it.id == base }) return base
        var suffix = 2
        while (presets.any { it.id == "$base-$suffix" }) suffix++
        return "$base-$suffix"
    }

    private fun formatRatio(ratio: Float): String = String.format(Locale.US, "%.4f", ratio)

    private fun logBsp(message: String) {
        runCatching { Log.i("KinetixBspLayout", message) }
    }

    private companion object {
        val InspectorLikePaneTypes: Set<WorkspacePaneType> =
            setOf(
                WorkspacePaneType.INSPECTOR_FX,
                WorkspacePaneType.AUDIO_MIXER,
            )
    }
}
