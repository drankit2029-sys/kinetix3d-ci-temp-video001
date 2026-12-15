/*
 * Kinetix3D Studio — core-model
 * Transient mutation overrides: 120 Hz drags write into a lock-free atomic snapshot
 * read by the RenderThread. Zero disk I/O, zero undo-stack entries; only the commit
 * on ACTION_UP produces a Mutation for the WAL / undo stack.
 */

package com.kinetix3d.model

import java.util.concurrent.atomic.AtomicReference

data class OverrideKey(
    val targetId: String,
    val propertyPath: String,
)

/** Immutable snapshot handed to the RenderThread; never mutated in place. */
class TransientOverrideMap private constructor(
    private val values: Map<OverrideKey, Float>,
) {
    val size: Int get() = values.size

    val isEmpty: Boolean get() = values.isEmpty()

    operator fun get(key: OverrideKey): Float? = values[key]

    fun asMap(): Map<OverrideKey, Float> = values

    internal fun withValue(
        key: OverrideKey,
        value: Float,
    ): TransientOverrideMap = TransientOverrideMap(values + (key to value))

    internal fun withoutValue(key: OverrideKey): TransientOverrideMap = TransientOverrideMap(values - key)

    /** Removes every entry for [targetId]; returns this when nothing matched. */
    internal fun withoutTarget(targetId: String): TransientOverrideMap {
        if (values.keys.none { it.targetId == targetId }) return this
        val remaining = values.filterKeys { it.targetId != targetId }
        return if (remaining.isEmpty()) EMPTY else TransientOverrideMap(remaining)
    }

    /** Applies all [updates] in one snapshot (atomic multi-axis overrides). */
    internal fun withValues(updates: Map<OverrideKey, Float>): TransientOverrideMap =
        if (updates.isEmpty()) this else TransientOverrideMap(values + updates)

    /** Merges [other] over this snapshot; entries in [other] win on key collisions. */
    fun merge(other: TransientOverrideMap): TransientOverrideMap =
        when {
            other.isEmpty -> this
            isEmpty -> other
            else -> TransientOverrideMap(values + other.values)
        }

    companion object {
        val EMPTY = TransientOverrideMap(emptyMap())

        /** Builds a snapshot from [values]; non-finite values are dropped. */
        fun of(values: Map<OverrideKey, Float>): TransientOverrideMap {
            if (values.isEmpty()) return EMPTY
            val finite = values.filterValues { it.isFinite() }
            return if (finite.isEmpty()) EMPTY else TransientOverrideMap(finite)
        }
    }
}

class TransientMutationManager {
    private val current = AtomicReference(TransientOverrideMap.EMPTY)

    fun set(
        key: OverrideKey,
        value: Float,
    ) {
        if (!value.isFinite()) return
        while (true) {
            val previous = current.get()
            if (current.compareAndSet(previous, previous.withValue(key, value))) return
        }
    }

    fun set(
        targetId: String,
        propertyPath: String,
        value: Float,
    ) = set(OverrideKey(targetId, propertyPath), value)

    /**
     * Publishes several overrides in a single CAS so the RenderThread never observes
     * a torn multi-axis drag (World-Space Pivot Compensation updates anchor and
     * compensated position together).
     */
    fun setBatch(overrides: Map<OverrideKey, Float>) {
        val sanitized = overrides.filterValues { it.isFinite() }
        if (sanitized.isEmpty()) return
        while (true) {
            val previous = current.get()
            if (current.compareAndSet(previous, previous.withValues(sanitized))) return
        }
    }

    fun clear(key: OverrideKey) {
        while (true) {
            val previous = current.get()
            if (current.compareAndSet(previous, previous.withoutValue(key))) return
        }
    }

    /** Atomically removes every override for [targetId]. */
    fun clearTarget(targetId: String) {
        while (true) {
            val previous = current.get()
            val next = previous.withoutTarget(targetId)
            if (next === previous) return
            if (current.compareAndSet(previous, next)) return
        }
    }

    fun clearAll() {
        current.set(TransientOverrideMap.EMPTY)
    }

    /** Lock-free read for the RenderThread. */
    fun snapshot(): TransientOverrideMap = current.get()

    fun valueOf(key: OverrideKey): Float? = current.get()[key]

    /** Called on ACTION_UP: atomically drains the overrides for one UndoCommand + WAL append. */
    fun commit(): Map<OverrideKey, Float> = current.getAndSet(TransientOverrideMap.EMPTY).asMap()
}
