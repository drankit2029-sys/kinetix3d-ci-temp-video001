/*
 * Kinetix3D Studio - core-evaluator
 * TASK-061 WS-1: cycle-safe, depth-bounded flattening evaluator for nested pre-compositions.
 */

package com.kinetix3d.evaluator

import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.PreCompClipPayload
import com.kinetix3d.model.PreCompHelper
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TimeRemapSpec

/** One flattened leaf clip sample in painter's order. */
data class FlattenedClipSample(
    val clipId: String,
    val compId: String,
    val compPath: List<String>,
    val trackIndex: Int,
    val nestingDepth: Int,
    val localTimeUs: Long,
    val sourceTimeUs: Long,
    val effectiveOpacity: Float,
    val collapseTransformations: Boolean,
    val zOrderKey: Long,
    val clip: ClipNode,
)

/** Flattened frame: ordered samples plus cycle/depth and budget truncation flags. */
data class PreCompFrameSnapshot(
    val samples: List<FlattenedClipSample>,
    val truncatedByCycleOrDepth: Boolean,
    val truncatedByBudget: Boolean = false,
    val maxDepthReached: Int,
)

/** Pure-JVM flattening evaluator shared by preview and export. */
object PreCompEvaluator {
    const val DEFAULT_MAX_DEPTH: Int = PreCompHelper.DEFAULT_MAX_DEPTH
    const val DEFAULT_MAX_EVALUATED_SAMPLES: Int = 2_048

    private const val MAX_INTEGRATOR_CACHE_ENTRIES: Int = 8
    private const val MAX_SAMPLES_LIMIT: Int = 8_192

    // Bounded LRU: 16 initial capacity avoids rehashing before 8 entries are reached.
    private val integratorCache =
        object : LinkedHashMap<KeyframeCurve<Float>, SpeedRampIntegrator>(16, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<KeyframeCurve<Float>, SpeedRampIntegrator>,
            ): Boolean = size > MAX_INTEGRATOR_CACHE_ENTRIES
        }

    private fun integratorFor(curve: KeyframeCurve<Float>): SpeedRampIntegrator {
        val cached = synchronized(integratorCache) { integratorCache[curve] }
        if (cached != null) return cached
        val created = SpeedRampIntegrator.fromCurve(curve)
        synchronized(integratorCache) { integratorCache[curve] = created }
        return created
    }

    /**
     * Maps a parent timeline timestamp inside [clip] to its source timestamp,
     * honouring ConstantRate / VelocityBezierCurve remaps and reversed playback.
     */
    fun mapClipTimeToSourceUs(
        clip: ClipNode,
        timelineUs: Long,
    ): Long {
        if (clip.sourceOutUs <= clip.sourceInUs) return clip.sourceInUs
        val durationUs = (clip.timelineOutUs - clip.timelineInUs).coerceAtLeast(1L)
        val sourceSpanUs = (clip.sourceOutUs - clip.sourceInUs).coerceAtLeast(0L)
        val mappedOffsetUs =
            when (val remap = clip.timeRemap) {
                is TimeRemapSpec.ConstantRate -> {
                    val safeRate = if (remap.rate.isFinite() && remap.rate > 0f) remap.rate.toDouble() else 1.0
                    ((timelineUs - clip.timelineInUs).coerceAtLeast(0L) * safeRate).toLong().coerceIn(0L, sourceSpanUs)
                }

                is TimeRemapSpec.VelocityBezierCurve -> {
                    val progress =
                        ((timelineUs - clip.timelineInUs).toDouble() / durationUs.toDouble())
                            .coerceIn(0.0, 1.0)
                            .toFloat()
                    val curve = remap.curve
                    if (curve.keyframes.size < 2) {
                        (progress.toDouble() * sourceSpanUs.toDouble()).toLong().coerceIn(0L, sourceSpanUs)
                    } else {
                        integratorFor(curve).sourceTimeUs(progress, sourceSpanUs).coerceIn(0L, sourceSpanUs)
                    }
                }
            }
        return if (clip.reversed) {
            (clip.sourceOutUs - mappedOffsetUs).coerceIn(clip.sourceInUs, clip.sourceOutUs)
        } else {
            (clip.sourceInUs + mappedOffsetUs).coerceIn(clip.sourceInUs, clip.sourceOutUs)
        }
    }

    private fun trackIndexOf(
        comp: CompositionGraph,
        clip: ClipNode,
    ): Int = comp.tracks.indexOfFirst { it.trackId == clip.trackId }.let { if (it >= 0) it else comp.tracks.size }

    private fun opacityAt(
        clip: ClipNode,
        localCompUs: Long,
        parentOpacity: Float,
    ): Float {
        val opacityCurve = clip.transform.curves["opacity"]?.takeIf { !it.isEmpty }
        val clipLocalPtsUs = (localCompUs - clip.timelineInUs).coerceIn(0L, clip.durationUs)
        val rawOpacity =
            opacityCurve?.let { KeyframeEvaluator.evaluateFloat(it, clipLocalPtsUs) } ?: clip.transform.opacity
        val clipOpacity =
            if (rawOpacity.isFinite()) {
                rawOpacity.coerceIn(0f, 1f)
            } else {
                clip.transform.opacity
                    .takeIf { it.isFinite() }
                    ?.coerceIn(0f, 1f)
                    ?: 1f
            }
        val combined = parentOpacity * clipOpacity
        return if (combined.isFinite()) combined.coerceIn(0f, 1f) else 0f
    }

    /**
     * Flattens every active leaf clip under [rootCompId] at [timelineUs] in
     * deterministic painter's order, never recursing through cycles or beyond
     * [maxDepth] and stopping after [maxEvaluatedSamples] visited clips.
     */
    fun evaluateAt(
        state: ProjectState,
        rootCompId: String,
        timelineUs: Long,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
        maxEvaluatedSamples: Int = DEFAULT_MAX_EVALUATED_SAMPLES,
    ): PreCompFrameSnapshot {
        if (rootCompId !in state.compositions || timelineUs < 0L) {
            return PreCompFrameSnapshot(emptyList(), truncatedByCycleOrDepth = false, maxDepthReached = 0)
        }
        val safeMaxDepth = maxDepth.coerceAtLeast(0)
        val safeMaxSamples = maxEvaluatedSamples.coerceIn(1, MAX_SAMPLES_LIMIT)
        val samples = mutableListOf<FlattenedClipSample>()
        val activeStack = LinkedHashSet<String>()
        activeStack += rootCompId
        var truncatedByCycleOrDepth = false
        var truncatedByBudget = false
        var maxDepthReached = 0
        var evaluatedCount = 0
        var nextZOrder = 0L

        fun visit(
            compId: String,
            compPath: List<String>,
            localCompUs: Long,
            depth: Int,
            parentOpacity: Float,
            parentCollapsed: Boolean,
        ) {
            maxDepthReached = maxOf(maxDepthReached, depth)
            val comp = state.compositions[compId] ?: return
            val activeClips =
                comp.clips.values
                    .filter { it.timelineInUs <= localCompUs && localCompUs < it.timelineOutUs }
                    .sortedWith(compareBy({ trackIndexOf(comp, it) }, { it.timelineInUs }, { it.clipId }))
            for (clip in activeClips) {
                if (evaluatedCount >= safeMaxSamples) {
                    truncatedByBudget = true
                    break
                }
                evaluatedCount++
                val effectiveOpacity = opacityAt(clip, localCompUs, parentOpacity)
                val payload = clip.payload
                if (payload is PreCompClipPayload) {
                    val targetCompId = payload.targetCompId
                    if (targetCompId in activeStack || depth >= safeMaxDepth || targetCompId !in state.compositions) {
                        truncatedByCycleOrDepth = true
                        continue
                    }
                    val subCompUs = mapClipTimeToSourceUs(clip, localCompUs)
                    val childCollapsed = parentCollapsed && payload.collapseTransformations
                    activeStack += targetCompId
                    visit(targetCompId, compPath + targetCompId, subCompUs, depth + 1, effectiveOpacity, childCollapsed)
                    activeStack -= targetCompId
                } else {
                    samples +=
                        FlattenedClipSample(
                            clipId = clip.clipId,
                            compId = compId,
                            compPath = compPath,
                            trackIndex = trackIndexOf(comp, clip),
                            nestingDepth = depth,
                            localTimeUs = localCompUs,
                            sourceTimeUs = mapClipTimeToSourceUs(clip, localCompUs),
                            effectiveOpacity = effectiveOpacity,
                            collapseTransformations = depth != 0 && parentCollapsed,
                            zOrderKey = nextZOrder++,
                            clip = clip,
                        )
                }
            }
        }

        visit(rootCompId, listOf(rootCompId), timelineUs, 0, 1f, true)
        return PreCompFrameSnapshot(samples, truncatedByCycleOrDepth, truncatedByBudget, maxDepthReached)
    }
}
