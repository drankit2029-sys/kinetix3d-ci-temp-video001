package com.kinetix3d.ui.workspace

import java.util.Locale

/**
 * The eight canonical workspaces that can occupy a BSP leaf.
 *
 * Pure JVM data: this file must never import `android.*`, `androidx.*` or `org.json.*`
 * so the whole BSP engine runs on a standard JVM without Robolectric.
 */
enum class WorkspacePaneType(
    val shortLabel: String,
    val displayTitle: String,
) {
    VIEWPORT("Viewport", "Live Viewport"),
    TIMELINE("Timeline", "Timeline"),
    INSPECTOR_FX("FX", "Inspector & FX"),
    MEDIA_POOL("Media", "Media Pool"),
    NODE_STUDIO("Nodes", "Node Studio"),
    CURVE_EDITOR("Curves", "Curve Editor"),
    AUDIO_MIXER("Audio", "Audio Mixer"),
    STAGE_3D_GLSL("3D/GLSL", "3D Stage & GLSL"),
}

/** Orientation of a split: [HORIZONTAL] places panes side by side, [VERTICAL] stacks them. */
enum class BspSplitAxis { HORIZONTAL, VERTICAL }

/** The seven responsive form-factor buckets the BSP presets are tuned for. */
enum class WorkspaceFormFactor {
    COMPACT_PORTRAIT,
    STANDARD_PORTRAIT,
    PHONE_LANDSCAPE,
    FOLDABLE_UNFOLDED,
    TABLET_PORTRAIT,
    TABLET_LANDSCAPE,
    DESKTOP_EXPANDED,
}

const val BSP_MAX_LEAVES = 6
const val BSP_MIN_RATIO = 0.15f
const val BSP_MAX_RATIO = 0.85f
const val BSP_PORTRAIT_MIN_RATIO = 0.30f
const val BSP_PORTRAIT_MAX_RATIO = 0.72f
const val BSP_PORTRAIT_INSPECTOR_MIN_RATIO = 0.42f
const val BSP_MIN_PANE_WIDTH_DP = 180f
const val BSP_MIN_PANE_HEIGHT_DP = 140f
const val BSP_SASH_TOUCH_DP = 32f
const val BSP_SASH_VISUAL_PILL_THICKNESS_DP = 4f
const val BSP_SASH_VISUAL_PILL_LENGTH_DP = 32f
const val BSP_MAX_CUSTOM_PRESETS_PER_FORM_FACTOR = 12
const val BSP_PRESET_NAME_MAX_CHARS = 32

/**
 * Immutable BSP workspace tree. A [Leaf] hosts exactly one [WorkspacePaneType]; a
 * [Split] divides its bounds by [ratio] along [axis] (first pane gets the ratio share).
 */
sealed interface WorkspaceBspNode {
    data class Leaf(
        val paneId: String,
        val type: WorkspacePaneType,
    ) : WorkspaceBspNode

    data class Split(
        val splitId: String,
        val axis: BspSplitAxis,
        val ratio: Float,
        val first: WorkspaceBspNode,
        val second: WorkspaceBspNode,
    ) : WorkspaceBspNode
}

/** Container size in dp used by pure bounds math (no Compose geometry dependency). */
data class BspSizeDp(
    val widthDp: Float,
    val heightDp: Float,
)

/** Axis-aligned pane bounds in dp, relative to the BSP container origin. */
data class BspPaneBounds(
    val leftDp: Float,
    val topDp: Float,
    val widthDp: Float,
    val heightDp: Float,
) {
    val rightDp: Float get() = leftDp + widthDp
    val bottomDp: Float get() = topDp + heightDp
}

/** Minimum usable pane size in dp; overridable for dense form factors. */
data class BspMinPaneDp(
    val widthDp: Float = BSP_MIN_PANE_WIDTH_DP,
    val heightDp: Float = BSP_MIN_PANE_HEIGHT_DP,
)

/** A user-saved workspace preset for one form factor. */
data class BspCustomPreset(
    val id: String,
    val name: String,
    val formFactor: WorkspaceFormFactor,
    val root: WorkspaceBspNode,
    val savedAtEpochMs: Long,
)

/**
 * Normalizes a user-typed preset name: control/newline characters become spaces,
 * whitespace runs collapse to one space, the value is trimmed, truncated to
 * [BSP_PRESET_NAME_MAX_CHARS], any trailing unpaired high surrogate is stripped,
 * the result is re-trimmed, and blank input becomes the empty string.
 */
fun sanitizeBspPresetName(raw: String): String {
    val builder = StringBuilder(raw.length)
    var pendingSpace = false
    for (char in raw) {
        val normalized = if (char.isISOControl()) ' ' else char
        if (normalized.isWhitespace()) {
            pendingSpace = builder.isNotEmpty()
        } else {
            if (pendingSpace) builder.append(' ')
            pendingSpace = false
            builder.append(normalized)
        }
    }
    var result = builder.toString().take(BSP_PRESET_NAME_MAX_CHARS)
    if (result.isNotEmpty() && result.last().isHighSurrogate()) {
        result = result.dropLast(1)
    }
    result = result.trimEnd()
    return if (result.isBlank()) "" else result
}

/** Classifies a window size in dp into one of the seven [WorkspaceFormFactor] buckets. */
fun classifyWorkspaceFormFactor(
    widthDp: Int,
    heightDp: Int,
): WorkspaceFormFactor {
    val width = widthDp.coerceAtLeast(0)
    val height = heightDp.coerceAtLeast(0)
    if (width >= 1440 && width >= height) return WorkspaceFormFactor.DESKTOP_EXPANDED
    if (width > height && height < 500) return WorkspaceFormFactor.PHONE_LANDSCAPE
    if (width > height && width >= 840) return WorkspaceFormFactor.TABLET_LANDSCAPE
    val aspect = maxOf(width, height).toFloat() / minOf(width, height).coerceAtLeast(1)
    if (width in 600..839 && height >= 500 && aspect <= 1.28f) return WorkspaceFormFactor.FOLDABLE_UNFOLDED
    if (width > height) {
        return if (width >= 600) WorkspaceFormFactor.TABLET_LANDSCAPE else WorkspaceFormFactor.PHONE_LANDSCAPE
    }
    if (width >= 600 && height >= width) return WorkspaceFormFactor.TABLET_PORTRAIT
    if (width < 400 || height < 520) return WorkspaceFormFactor.COMPACT_PORTRAIT
    return WorkspaceFormFactor.STANDARD_PORTRAIT
}

/** Number of leaves (visible panes) in this tree. */
fun WorkspaceBspNode.leafCount(): Int =
    when (this) {
        is WorkspaceBspNode.Leaf -> 1
        is WorkspaceBspNode.Split -> first.leafCount() + second.leafCount()
    }

/** All leaves in deterministic depth-first order (first before second). */
fun WorkspaceBspNode.allLeaves(): List<WorkspaceBspNode.Leaf> =
    when (this) {
        is WorkspaceBspNode.Leaf -> listOf(this)
        is WorkspaceBspNode.Split -> first.allLeaves() + second.allLeaves()
    }

/** Finds a leaf by its stable pane id. */
fun WorkspaceBspNode.findLeaf(paneId: String): WorkspaceBspNode.Leaf? =
    when (this) {
        is WorkspaceBspNode.Leaf -> if (this.paneId == paneId) this else null
        is WorkspaceBspNode.Split -> first.findLeaf(paneId) ?: second.findLeaf(paneId)
    }

/** Finds a split by its stable split id. */
fun WorkspaceBspNode.findSplit(splitId: String): WorkspaceBspNode.Split? =
    when (this) {
        is WorkspaceBspNode.Leaf -> {
            null
        }

        is WorkspaceBspNode.Split -> {
            if (this.splitId == splitId) this else first.findSplit(splitId) ?: second.findSplit(splitId)
        }
    }

/** Pane ids of every VIEWPORT leaf, in depth-first order. */
fun WorkspaceBspNode.findViewportPaneIds(): List<String> =
    allLeaves().filter { it.type == WorkspacePaneType.VIEWPORT }.map { it.paneId }

/**
 * Computes non-overlapping dp bounds for every leaf. Each split reserves
 * [sashGutterDp] between its two children and divides the remainder by its ratio.
 */
fun WorkspaceBspNode.computeLeafBounds(
    containerSizeDp: BspSizeDp,
    sashGutterDp: Float = BSP_SASH_TOUCH_DP,
): Map<String, BspPaneBounds> {
    val bounds = LinkedHashMap<String, BspPaneBounds>()
    placeBounds(
        node = this,
        left = 0f,
        top = 0f,
        width = containerSizeDp.widthDp.coerceAtLeast(0f),
        height = containerSizeDp.heightDp.coerceAtLeast(0f),
        sashGutter = sashGutterDp.coerceAtLeast(0f),
        out = bounds,
    )
    return bounds
}

private fun placeBounds(
    node: WorkspaceBspNode,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    sashGutter: Float,
    out: MutableMap<String, BspPaneBounds>,
) {
    when (node) {
        is WorkspaceBspNode.Leaf -> {
            out[node.paneId] =
                BspPaneBounds(
                    leftDp = left,
                    topDp = top,
                    widthDp = width.coerceAtLeast(0f),
                    heightDp = height.coerceAtLeast(0f),
                )
        }

        is WorkspaceBspNode.Split -> {
            val ratio = if (node.ratio.isFinite()) node.ratio.coerceIn(BSP_MIN_RATIO, BSP_MAX_RATIO) else 0.5f
            when (node.axis) {
                BspSplitAxis.HORIZONTAL -> {
                    val available = (width - sashGutter).coerceAtLeast(0f)
                    val firstWidth = available * ratio
                    placeBounds(node.first, left, top, firstWidth, height, sashGutter, out)
                    placeBounds(
                        node.second,
                        left + firstWidth + sashGutter,
                        top,
                        available - firstWidth,
                        height,
                        sashGutter,
                        out,
                    )
                }

                BspSplitAxis.VERTICAL -> {
                    val available = (height - sashGutter).coerceAtLeast(0f)
                    val firstHeight = available * ratio
                    placeBounds(node.first, left, top, width, firstHeight, sashGutter, out)
                    placeBounds(
                        node.second,
                        left,
                        top + firstHeight + sashGutter,
                        width,
                        available - firstHeight,
                        sashGutter,
                        out,
                    )
                }
            }
        }
    }
}

/**
 * Clamps a requested split ratio to the form-factor window and the minimum pane size.
 *
 * Portrait root splits stay inside [BSP_PORTRAIT_MIN_RATIO]..[BSP_PORTRAIT_MAX_RATIO]
 * (raised to [BSP_PORTRAIT_INSPECTOR_MIN_RATIO] when the inspector is active). When a
 * tight container makes the minimum-size bound cross the maximum, the midpoint of the
 * two bounds is used instead of calling `coerceIn` on an empty range.
 */
fun WorkspaceBspNode.clampRatioForBounds(
    splitId: String,
    requestedRatio: Float,
    containerSizeDp: BspSizeDp? = null,
    minPaneDp: BspMinPaneDp = BspMinPaneDp(),
    formFactor: WorkspaceFormFactor? = null,
    inspectorActive: Boolean = false,
): Float {
    val safeRequested = if (requestedRatio.isFinite()) requestedRatio else 0.5f
    val split = findSplit(splitId) ?: return safeRequested.coerceIn(BSP_MIN_RATIO, BSP_MAX_RATIO)
    var lowerBound = BSP_MIN_RATIO
    var upperBound = BSP_MAX_RATIO
    val portrait =
        formFactor == WorkspaceFormFactor.COMPACT_PORTRAIT ||
            formFactor == WorkspaceFormFactor.STANDARD_PORTRAIT
    if (portrait && this is WorkspaceBspNode.Split && this.splitId == splitId) {
        lowerBound = if (inspectorActive) BSP_PORTRAIT_INSPECTOR_MIN_RATIO else BSP_PORTRAIT_MIN_RATIO
        upperBound = BSP_PORTRAIT_MAX_RATIO
    }
    if (containerSizeDp != null) {
        val axisSize =
            when (split.axis) {
                BspSplitAxis.HORIZONTAL -> containerSizeDp.widthDp
                BspSplitAxis.VERTICAL -> containerSizeDp.heightDp
            }.coerceAtLeast(0f)
        val minPaneSize =
            when (split.axis) {
                BspSplitAxis.HORIZONTAL -> minPaneDp.widthDp
                BspSplitAxis.VERTICAL -> minPaneDp.heightDp
            }.coerceAtLeast(0f)
        val availableDp = (axisSize - BSP_SASH_TOUCH_DP).coerceAtLeast(1f)
        val minBound = (minPaneSize / availableDp).coerceIn(0f, 1f)
        val maxBound = (1f - minBound).coerceIn(0f, 1f)
        lowerBound = maxOf(lowerBound, minBound)
        upperBound = minOf(upperBound, maxBound)
    }
    if (lowerBound > upperBound) {
        return ((lowerBound + upperBound) / 2f).coerceIn(BSP_MIN_RATIO, BSP_MAX_RATIO)
    }
    return safeRequested.coerceIn(lowerBound, upperBound)
}

/** True when [paneId] exists and the tree still has room for another leaf. */
fun WorkspaceBspNode.canSplitPane(
    paneId: String,
    maxLeaves: Int = BSP_MAX_LEAVES,
): Boolean = leafCount() < maxLeaves && findLeaf(paneId) != null

/**
 * Replaces [paneId] with a split of the original leaf and a new sibling leaf.
 * Splitting VIEWPORT or TIMELINE defaults the sibling to INSPECTOR_FX; other pane
 * types default the sibling to VIEWPORT. Generated ids are collision-free
 * (`pane-N` / `split-N`) and deterministic.
 */
fun WorkspaceBspNode.splitPane(
    paneId: String,
    axis: BspSplitAxis = BspSplitAxis.VERTICAL,
    newType: WorkspacePaneType? = null,
    newPaneId: String? = null,
    newSplitId: String? = null,
    ratio: Float = 0.5f,
): WorkspaceBspNode {
    val target = findLeaf(paneId) ?: return this
    if (!canSplitPane(paneId)) return this
    val takenIds = allLeaves().map { it.paneId }.toSet() + allSplitIds()
    val siblingType = newType ?: defaultSplitSiblingType(target.type)
    val resolvedPaneId = newPaneId?.takeIf { it.isNotBlank() && it !in takenIds } ?: nextUniqueId("pane", takenIds)
    val resolvedSplitId = newSplitId?.takeIf { it.isNotBlank() && it !in takenIds } ?: nextUniqueId("split", takenIds)
    val safeRatio = if (ratio.isFinite()) ratio.coerceIn(BSP_MIN_RATIO, BSP_MAX_RATIO) else 0.5f
    return replaceLeaf(paneId) { leaf ->
        WorkspaceBspNode.Split(
            splitId = resolvedSplitId,
            axis = axis,
            ratio = safeRatio,
            first = leaf,
            second = WorkspaceBspNode.Leaf(resolvedPaneId, siblingType),
        )
    }
}

/** Removes [paneId] and collapses its parent split into the surviving sibling. */
fun WorkspaceBspNode.joinPane(paneId: String): WorkspaceBspNode {
    val outcome = joinWalk(this, paneId)
    return if (outcome is JoinOutcome.Replaced) outcome.node else this
}

/** Re-types [paneId] while preserving its stable pane id. */
fun WorkspaceBspNode.swapPaneType(
    paneId: String,
    newType: WorkspacePaneType,
): WorkspaceBspNode =
    when (this) {
        is WorkspaceBspNode.Leaf -> {
            if (this.paneId == paneId) copy(type = newType) else this
        }

        is WorkspaceBspNode.Split -> {
            copy(
                first = first.swapPaneType(paneId, newType),
                second = second.swapPaneType(paneId, newType),
            )
        }
    }

/** Updates one split ratio, clamping non-finite input to 0.5 and the rest to the global window. */
fun WorkspaceBspNode.updateSplitRatio(
    splitId: String,
    ratio: Float,
): WorkspaceBspNode {
    val safeRatio = if (ratio.isFinite()) ratio.coerceIn(BSP_MIN_RATIO, BSP_MAX_RATIO) else 0.5f
    return when (this) {
        is WorkspaceBspNode.Leaf -> {
            this
        }

        is WorkspaceBspNode.Split -> {
            if (this.splitId == splitId) {
                copy(ratio = safeRatio)
            } else {
                copy(
                    first = first.updateSplitRatio(splitId, ratio),
                    second = second.updateSplitRatio(splitId, ratio),
                )
            }
        }
    }
}

/**
 * Returns a structurally valid tree: ratios finite and inside the global window,
 * ids unique and non-blank, and at most [maxLeaves] leaves (extra subtrees dropped).
 */
fun WorkspaceBspNode.validateAndNormalize(maxLeaves: Int = BSP_MAX_LEAVES): WorkspaceBspNode {
    val effectiveMax = maxLeaves.coerceAtLeast(1)
    val normalized =
        normalizeNode(
            node = this,
            remainingLeaves = effectiveMax,
            takenPaneIds = mutableSetOf(),
            takenSplitIds = mutableSetOf(),
        )
    return normalized ?: WorkspaceBspNode.Leaf("pane-1", WorkspacePaneType.VIEWPORT)
}

private fun normalizeNode(
    node: WorkspaceBspNode,
    remainingLeaves: Int,
    takenPaneIds: MutableSet<String>,
    takenSplitIds: MutableSet<String>,
): WorkspaceBspNode? {
    if (remainingLeaves <= 0) return null
    return when (node) {
        is WorkspaceBspNode.Leaf -> {
            val baseId = node.paneId.trim().ifEmpty { "pane-${node.type.name.lowercase(Locale.US)}" }
            val paneId = uniqueNormalizedId(baseId, takenPaneIds)
            takenPaneIds += paneId
            WorkspaceBspNode.Leaf(paneId, node.type)
        }

        is WorkspaceBspNode.Split -> {
            val ratio = if (node.ratio.isFinite()) node.ratio.coerceIn(BSP_MIN_RATIO, BSP_MAX_RATIO) else 0.5f
            val first = normalizeNode(node.first, remainingLeaves, takenPaneIds, takenSplitIds)
            val firstLeaves = first?.leafCount() ?: 0
            val second =
                if (remainingLeaves - firstLeaves > 0) {
                    normalizeNode(node.second, remainingLeaves - firstLeaves, takenPaneIds, takenSplitIds)
                } else {
                    null
                }
            when {
                first == null -> {
                    second
                }

                second == null -> {
                    first
                }

                else -> {
                    val baseId = node.splitId.trim().ifEmpty { "split-1" }
                    val splitId = uniqueNormalizedId(baseId, takenSplitIds)
                    takenSplitIds += splitId
                    WorkspaceBspNode.Split(splitId, node.axis, ratio, first, second)
                }
            }
        }
    }
}

private fun uniqueNormalizedId(
    base: String,
    taken: MutableSet<String>,
): String {
    if (base !in taken) return base
    var suffix = 2
    while ("$base-$suffix" in taken) suffix++
    return "$base-$suffix"
}

private fun WorkspaceBspNode.allSplitIds(): Set<String> =
    when (this) {
        is WorkspaceBspNode.Leaf -> emptySet()
        is WorkspaceBspNode.Split -> setOf(splitId) + first.allSplitIds() + second.allSplitIds()
    }

private fun nextUniqueId(
    prefix: String,
    taken: Set<String>,
): String {
    var index = 1
    while ("$prefix-$index" in taken) index++
    return "$prefix-$index"
}

private fun defaultSplitSiblingType(type: WorkspacePaneType): WorkspacePaneType =
    when (type) {
        WorkspacePaneType.VIEWPORT,
        WorkspacePaneType.TIMELINE,
        -> WorkspacePaneType.INSPECTOR_FX

        else -> WorkspacePaneType.VIEWPORT
    }

private fun WorkspaceBspNode.replaceLeaf(
    paneId: String,
    replacement: (WorkspaceBspNode.Leaf) -> WorkspaceBspNode,
): WorkspaceBspNode =
    when (this) {
        is WorkspaceBspNode.Leaf -> {
            if (this.paneId == paneId) replacement(this) else this
        }

        is WorkspaceBspNode.Split -> {
            copy(
                first = first.replaceLeaf(paneId, replacement),
                second = second.replaceLeaf(paneId, replacement),
            )
        }
    }

private sealed interface JoinOutcome {
    data class Replaced(
        val node: WorkspaceBspNode,
    ) : JoinOutcome

    data object Unchanged : JoinOutcome
}

private fun joinWalk(
    node: WorkspaceBspNode,
    paneId: String,
): JoinOutcome =
    when (node) {
        is WorkspaceBspNode.Leaf -> {
            JoinOutcome.Unchanged
        }

        is WorkspaceBspNode.Split -> {
            val first = node.first
            val second = node.second
            when {
                first is WorkspaceBspNode.Leaf && first.paneId == paneId -> {
                    JoinOutcome.Replaced(second)
                }

                second is WorkspaceBspNode.Leaf && second.paneId == paneId -> {
                    JoinOutcome.Replaced(first)
                }

                else -> {
                    val firstOutcome = joinWalk(first, paneId)
                    if (firstOutcome is JoinOutcome.Replaced) {
                        JoinOutcome.Replaced(node.copy(first = firstOutcome.node))
                    } else {
                        val secondOutcome = joinWalk(second, paneId)
                        if (secondOutcome is JoinOutcome.Replaced) {
                            JoinOutcome.Replaced(node.copy(second = secondOutcome.node))
                        } else {
                            JoinOutcome.Unchanged
                        }
                    }
                }
            }
        }
    }
