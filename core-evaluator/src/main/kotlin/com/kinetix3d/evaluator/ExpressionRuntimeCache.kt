package com.kinetix3d.evaluator

import java.util.Locale
import kotlin.math.E
import kotlin.math.PI
import kotlin.math.floor

/**
 * Allocation-free reusable [ExpressionContext] for the DAG render hot loop.
 * Single instance lives on [NodePassContext]; fields are overwritten per param
 * evaluation with zero per-frame allocations.
 */
class DagExpressionContext : ExpressionContext {
    var timeSeconds: Float = 0f
    var frameRate: Float = 30f
    var baseValue: Float = 0f
    var audioBass: Float = 0f
    var audioMid: Float = 0f
    var audioHigh: Float = 0f
    var audioRms: Float = 0f

    fun update(
        timeSeconds: Float,
        baseValue: Float,
        audioBass: Float = this.audioBass,
        audioMid: Float = this.audioMid,
        audioHigh: Float = this.audioHigh,
        audioRms: Float = this.audioRms,
        frameRate: Float = this.frameRate,
    ): DagExpressionContext {
        this.timeSeconds = if (timeSeconds.isFinite()) timeSeconds else 0f
        this.baseValue = if (baseValue.isFinite()) baseValue else 0f
        this.audioBass = if (audioBass.isFinite()) audioBass.coerceIn(0f, 1f) else 0f
        this.audioMid = if (audioMid.isFinite()) audioMid.coerceIn(0f, 1f) else 0f
        this.audioHigh = if (audioHigh.isFinite()) audioHigh.coerceIn(0f, 1f) else 0f
        this.audioRms = if (audioRms.isFinite()) audioRms.coerceIn(0f, 1f) else 0f
        this.frameRate = if (frameRate.isFinite() && frameRate > 0f) frameRate else 30f
        return this
    }

    override fun loadVariable(name: String): Float? =
        when (name) {
            "time" -> timeSeconds
            "value" -> baseValue
            "frame" -> floor(timeSeconds * frameRate)
            "frameRate" -> frameRate
            "pi", "PI" -> PI.toFloat()
            "e" -> E.toFloat()
            else -> null
        }

    override fun callFunction(call: ExpressionCall): Float? {
        if (!call.hasTextArguments()) {
            val intrinsic = ExpressionMath.evaluate(call.functionName, call.numericView(), call.argumentCount)
            if (intrinsic != null) return intrinsic
        }
        return when (call.functionName) {
            "wiggle" -> evalWiggle(call)
            "audioBand" -> evalAudioBand(if (call.argumentCount > 0) call.text(0) else null)
            else -> null
        }
    }

    private fun evalAudioBand(band: String?): Float =
        when (band?.lowercase(Locale.ROOT)) {
            "bass", "kick", "low" -> audioBass
            "mid", "mids", "snare" -> audioMid
            "high", "highs", "treble", "hat" -> audioHigh
            "rms", "full", "all", "" -> audioRms
            else -> audioRms
        }

    private fun evalWiggle(call: ExpressionCall): Float = ExpressionNoise.evaluateWiggle(timeSeconds, call)
}

/**
 * Thread-safe bounded LRU cache (`MAX_ENTRIES = 64`) of compiled [ExpressionBytecodeVm]
 * programs. Caches compile failures as sentinel entries so broken user expressions never
 * re-parse every frame.
 */
class ExpressionRuntimeCache(
    val maxEntries: Int = MAX_ENTRIES,
) {
    init {
        require(maxEntries >= 0) { "maxEntries must be >= 0, got $maxEntries" }
    }

    private sealed interface CacheEntry {
        data class Valid(
            val compiled: CompiledExpression,
        ) : CacheEntry

        data object Invalid : CacheEntry
    }

    private val lock = Any()
    private val lru =
        object : LinkedHashMap<String, CacheEntry>(minOf(maxEntries, 64) + 1, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean =
                size > maxEntries
        }

    fun size(): Int = synchronized(lock) { lru.size }

    fun clear() = synchronized(lock) { lru.clear() }

    fun evaluateOrFallback(
        expression: String,
        context: ExpressionContext,
        fallback: Float,
    ): Float {
        val trimmed = expression.trim()
        if (trimmed.isEmpty()) return fallback
        val entry =
            synchronized(lock) {
                lru[trimmed] ?: run {
                    val built =
                        try {
                            CacheEntry.Valid(ExpressionBytecodeVm.compile(trimmed))
                        } catch (_: Exception) {
                            CacheEntry.Invalid
                        }
                    lru[trimmed] = built
                    built
                }
            }
        val compiled = (entry as? CacheEntry.Valid)?.compiled ?: return fallback
        val result =
            try {
                compiled.evaluate(context)
            } catch (_: Exception) {
                return fallback
            }
        return if (result.isFinite()) result else fallback
    }

    companion object {
        const val MAX_ENTRIES: Int = 64
        val shared: ExpressionRuntimeCache = ExpressionRuntimeCache()
    }
}
