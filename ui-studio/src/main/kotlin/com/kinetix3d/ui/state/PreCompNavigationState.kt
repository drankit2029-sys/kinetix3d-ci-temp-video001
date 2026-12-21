package com.kinetix3d.ui.state

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.kinetix3d.model.PreCompHelper
import com.kinetix3d.model.ProjectState

/** TASK-061 WS-2: one immutable entry in the pre-composition breadcrumb stack. */
@Immutable
data class PreCompCrumb(
    val compId: String,
    val label: String,
)

/** TASK-061 WS-2: outcome of attempting to descend into a nested sub-composition. */
enum class PreCompNavResult {
    ENTERED,
    ALREADY_IN_STACK_CYCLE,
    MAX_DEPTH_EXCEEDED,
    MISSING_COMP,
}

/**
 * TASK-061 WS-2: snapshot-backed breadcrumb stack for nested pre-composition navigation.
 *
 * The stack always contains at least the root composition. Mutations are written through
 * [mutableStateOf] so Compose observes them directly, and every entry keeps the composition
 * name in sync with the project via [reconcileWithProject].
 */
class PreCompNavigationState(
    rootCompId: String,
    rootLabel: String = rootCompId,
) {
    private var stack by mutableStateOf(listOf(PreCompCrumb(rootCompId, rootLabel)))

    val entries: List<PreCompCrumb> get() = stack

    val currentCompId: String get() = stack.last().compId

    val isNested: Boolean get() = stack.size > 1

    val depth: Int get() = (stack.size - 1).coerceAtLeast(0)

    fun enterSubComp(
        targetCompId: String,
        targetLabel: String,
        knownCompIds: Set<String>,
        maxDepth: Int = PreCompHelper.DEFAULT_MAX_DEPTH,
    ): PreCompNavResult {
        if (targetCompId.isBlank() || targetCompId !in knownCompIds) {
            return PreCompNavResult.MISSING_COMP
        }
        if (stack.any { it.compId == targetCompId }) {
            return PreCompNavResult.ALREADY_IN_STACK_CYCLE
        }
        if (depth >= maxDepth) {
            return PreCompNavResult.MAX_DEPTH_EXCEEDED
        }
        stack = stack + PreCompCrumb(targetCompId, targetLabel.ifBlank { targetCompId })
        return PreCompNavResult.ENTERED
    }

    fun popToParent(): Boolean {
        if (stack.size <= 1) return false
        stack = stack.dropLast(1)
        return true
    }

    fun jumpToIndex(index: Int): Boolean {
        if (index !in 0 until stack.lastIndex) return false
        stack = stack.take(index + 1)
        return true
    }

    fun resetToRoot(
        rootCompId: String,
        rootLabel: String = rootCompId,
    ) {
        stack = listOf(PreCompCrumb(rootCompId, rootLabel))
    }

    fun reconcileWithProject(state: ProjectState) {
        val retained = stack.takeWhile { it.compId in state.compositions }
        stack =
            if (retained.isEmpty()) {
                val activeId = state.activeCompId
                val activeLabel = state.compositions[activeId]?.name?.ifBlank { activeId } ?: activeId
                listOf(PreCompCrumb(activeId, activeLabel))
            } else {
                retained.map { crumb ->
                    val label = state.compositions[crumb.compId]?.name?.ifBlank { crumb.compId } ?: crumb.compId
                    crumb.copy(label = label)
                }
            }
    }
}
