/*
 * Kinetix3D Studio — :ui-studio
 * Pure-JVM binding between the curve/graph editor and the real data model:
 * editable node parameters (ParamChannel curves in the NodeGraph), clip
 * transform channels, clip audio envelopes and clip speed curves
 * (TimeRemapSpec.VelocityBezierCurve on a ClipNode).
 * Zero Compose/Android imports so this is unit-testable on the JVM.
 */

package com.kinetix3d.ui

import com.kinetix3d.model.ClipAudioSpec
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.Easing
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.KinetixOperatorSchema
import com.kinetix3d.model.KinetixPluginRegistry
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.ParamSpec
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TimeRemapSpec
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.render.ClipTransformMath
import com.kinetix3d.render.TransformCurveKeys

enum class CurveTargetKind { NODE_PARAM, TRANSFORM_CHANNEL, AUDIO_CHANNEL, SPEED_CHANNEL }

/** Canonical param keys of the two clip audio envelope channels. */
object AudioCurveKeys {
    const val VOLUME_DB = "audio.volumeDb"
    const val PAN = "audio.pan"
}

/** Canonical param key of the clip speed-ramp curve channel. */
const val SPEED_CURVE_PARAM_KEY = "timeRemap.speed"

data class CurveValueBounds(
    val min: Float,
    val max: Float,
    val unit: String = "",
)

data class CurveParamTarget(
    val nodeId: String,
    val paramKey: String,
    val label: String,
    val kind: CurveTargetKind = CurveTargetKind.NODE_PARAM,
    val bounds: CurveValueBounds = CurveValueBounds(-1f, 1f),
    val keyframeCount: Int = 0,
)

object CurveGraphBinding {
    /**
     * Every editable float parameter of every non-IO node, in graph order: the
     * union of authored [ParamChannel]s and the catalog's keyframable
     * Float/Int/Vec2/Vec3/Color4f components (so a node with even one authored
     * param never hides its remaining catalog parameters).
     */
    fun listEditableParams(
        graph: NodeGraph,
        registry: KinetixPluginRegistry = KinetixPluginRegistry.default,
    ): List<CurveParamTarget> {
        val out = mutableListOf<CurveParamTarget>()
        for (node in graph.nodes.values) {
            if (node.schemaId == NodeSchemaIds.GROUP_INPUT || node.schemaId == NodeSchemaIds.GROUP_OUTPUT) {
                continue
            }
            val schema = registry.byId(node.schemaId)
            val displayName = schema?.displayName ?: node.schemaId
            val seenKeys = mutableSetOf<String>()
            for ((key, channel) in node.params) {
                seenKeys += key
                out +=
                    CurveParamTarget(
                        nodeId = node.nodeId,
                        paramKey = key,
                        label = "$displayName · $key",
                        bounds = catalogBoundsFor(schema, key) ?: CurveValueBounds(0f, 1f),
                        keyframeCount = channel.curve?.keyframes?.size ?: 0,
                    )
            }
            schema?.params?.forEach { spec ->
                catalogChannelFields(spec).forEach { (key, bounds) ->
                    if (seenKeys.add(key)) {
                        out += CurveParamTarget(node.nodeId, key, "$displayName · $key", bounds = bounds)
                    }
                }
            }
        }
        return out
    }

    /** One catalog ParamSpec expanded into its keyframable float channels. */
    private fun catalogChannelFields(spec: ParamSpec): List<Pair<String, CurveValueBounds>> =
        when (spec) {
            is ParamSpec.FloatParam -> {
                listOf(spec.key to CurveValueBounds(spec.min, spec.max))
            }

            is ParamSpec.IntParam -> {
                listOf(spec.key to CurveValueBounds(spec.min.toFloat(), spec.max.toFloat()))
            }

            is ParamSpec.Vec2Param -> {
                listOf("${spec.key}.x" to CurveValueBounds(-2f, 2f), "${spec.key}.y" to CurveValueBounds(-2f, 2f))
            }

            is ParamSpec.Vec3Param -> {
                listOf(
                    "${spec.key}.x" to CurveValueBounds(-10f, 10f),
                    "${spec.key}.y" to CurveValueBounds(-10f, 10f),
                    "${spec.key}.z" to CurveValueBounds(-10f, 10f),
                )
            }

            is ParamSpec.Color4fParam -> {
                listOf(
                    "${spec.key}.r" to CurveValueBounds(0f, 1f),
                    "${spec.key}.g" to CurveValueBounds(0f, 1f),
                    "${spec.key}.b" to CurveValueBounds(0f, 1f),
                    "${spec.key}.a" to CurveValueBounds(0f, 1f),
                )
            }

            else -> {
                emptyList()
            }
        }

    private fun catalogBoundsFor(
        schema: KinetixOperatorSchema?,
        paramKey: String,
    ): CurveValueBounds? {
        val baseKey = paramKey.substringBefore('.')
        val spec = schema?.params?.firstOrNull { it.key == paramKey || it.key == baseKey } ?: return null
        return catalogChannelFields(spec).firstOrNull { it.first == paramKey }?.second
            ?: catalogChannelFields(spec).firstOrNull()?.second
    }

    /**
     * The authored curve for [target] when it has at least one keyframe,
     * otherwise a flat two-keyframe curve seeded from the channel's static
     * value (or its catalog default, else 0).
     */
    fun resolveValueCurve(
        graph: NodeGraph,
        target: CurveParamTarget,
        clipDurationUs: Long,
        registry: KinetixPluginRegistry = KinetixPluginRegistry.default,
    ): KeyframeCurve<Float> {
        val node = graph.nodes[target.nodeId]
        val channel = node?.params?.get(target.paramKey)
        val curve = channel?.curve
        if (curve != null && curve.keyframes.isNotEmpty()) return curve
        val staticVal = channel?.value ?: catalogFloatDefault(node?.schemaId, target.paramKey, registry) ?: 0f
        return flatCurve(staticVal, clipDurationUs)
    }

    /**
     * The speed-multiplier curve for [clip]: the authored velocity curve when
     * active, otherwise a flat curve synthesised from the constant rate.
     */
    fun resolveSpeedCurve(clip: ClipNode): KeyframeCurve<Float> =
        when (val remap = clip.timeRemap) {
            is TimeRemapSpec.VelocityBezierCurve -> {
                if (remap.curve.keyframes.isNotEmpty()) {
                    remap.curve
                } else {
                    val rate =
                        remap.curve.keyframes
                            .firstOrNull()
                            ?.value
                            ?.let { sanitizeRate(it) } ?: 1f
                    flatSpeedCurve(rate, clip.durationUs)
                }
            }

            is TimeRemapSpec.ConstantRate -> {
                flatSpeedCurve(sanitizeRate(remap.rate), clip.durationUs)
            }
        }

    fun listTransformTargets(clipId: String): List<CurveParamTarget> =
        listOf(
            transformTarget(clipId, TransformCurveKeys.POS_X, "Position X", -1f, 1f),
            transformTarget(clipId, TransformCurveKeys.POS_Y, "Position Y", -1f, 1f),
            transformTarget(clipId, TransformCurveKeys.SCALE_X, "Scale X", 0.05f, 4f, "×"),
            transformTarget(clipId, TransformCurveKeys.SCALE_Y, "Scale Y", 0.05f, 4f, "×"),
            transformTarget(clipId, TransformCurveKeys.ROTATION_DEG, "Rotation", -360f, 360f, "°"),
            transformTarget(clipId, TransformCurveKeys.ANCHOR_X, "Anchor X", -0.5f, 0.5f),
            transformTarget(clipId, TransformCurveKeys.ANCHOR_Y, "Anchor Y", -0.5f, 0.5f),
            transformTarget(clipId, TransformCurveKeys.OPACITY, "Opacity", 0f, 1f, "%"),
        )

    private fun transformTarget(
        clipId: String,
        key: String,
        label: String,
        min: Float,
        max: Float,
        unit: String = "",
    ): CurveParamTarget =
        CurveParamTarget(clipId, key, label, CurveTargetKind.TRANSFORM_CHANNEL, CurveValueBounds(min, max, unit))

    /** Transform channels annotated with their authored keyframe counts. */
    fun listTransformTargets(
        clipId: String,
        transform: TransformBlock,
    ): List<CurveParamTarget> =
        listTransformTargets(clipId).map { target ->
            target.copy(keyframeCount = transform.curves[target.paramKey]?.keyframes?.size ?: 0)
        }

    /** Audio envelope channels (Volume dB + Pan) with their keyframe counts. */
    fun listAudioTargets(clip: ClipNode): List<CurveParamTarget> =
        listOf(
            CurveParamTarget(
                nodeId = clip.clipId,
                paramKey = AudioCurveKeys.VOLUME_DB,
                label = "Audio · Volume",
                kind = CurveTargetKind.AUDIO_CHANNEL,
                bounds = CurveValueBounds(-96f, 12f, "dB"),
                keyframeCount =
                    clip.audio.volumeCurve
                        ?.keyframes
                        ?.size ?: 0,
            ),
            CurveParamTarget(
                nodeId = clip.clipId,
                paramKey = AudioCurveKeys.PAN,
                label = "Audio · Pan",
                kind = CurveTargetKind.AUDIO_CHANNEL,
                bounds = CurveValueBounds(-1f, 1f),
                keyframeCount =
                    clip.audio.panCurve
                        ?.keyframes
                        ?.size ?: 0,
            ),
        )

    /** Speed-ramp channel with its keyframe count. */
    fun listSpeedTarget(clip: ClipNode): CurveParamTarget =
        CurveParamTarget(
            nodeId = clip.clipId,
            paramKey = SPEED_CURVE_PARAM_KEY,
            label = "Speed · Rate",
            kind = CurveTargetKind.SPEED_CHANNEL,
            bounds = CurveValueBounds(0.1f, 4f, "×"),
            keyframeCount = (clip.timeRemap as? TimeRemapSpec.VelocityBezierCurve)?.curve?.keyframes?.size ?: 0,
        )

    /** Transform + node graph + audio + speed, keyframed channels stably sorted first. */
    fun listAllClipTargets(
        clip: ClipNode?,
        graph: NodeGraph?,
        keyframedOnly: Boolean = false,
        registry: KinetixPluginRegistry = KinetixPluginRegistry.default,
    ): List<CurveParamTarget> {
        val targets =
            buildList {
                if (clip != null) {
                    addAll(listTransformTargets(clip.clipId, clip.transform))
                }
                if (graph != null) {
                    addAll(listEditableParams(graph, registry))
                }
                if (clip != null) {
                    addAll(listAudioTargets(clip))
                    add(listSpeedTarget(clip))
                }
            }
        val filtered = if (keyframedOnly) targets.filter { it.keyframeCount >= 1 } else targets
        return filtered.sortedByDescending { it.keyframeCount >= 1 }
    }

    /**
     * Keeps an explicit user selection (even a 0-keyframe chip) alive,
     * refreshing its keyframe count; otherwise auto-selects the first
     * keyframed channel (or the first channel) on clip switch / stale target.
     */
    fun resolveAutoSelectedTarget(
        targets: List<CurveParamTarget>,
        current: CurveParamTarget?,
        isClipSwitch: Boolean = false,
    ): CurveParamTarget? {
        if (!isClipSwitch && current != null) {
            val matched =
                targets.firstOrNull {
                    it.kind == current.kind && it.nodeId == current.nodeId && it.paramKey == current.paramKey
                }
            if (matched != null) return matched
        }
        return targets.firstOrNull { it.keyframeCount >= 1 } ?: targets.firstOrNull()
    }

    fun formatParamChipLabel(target: CurveParamTarget): String =
        if (target.keyframeCount >= 1) "${target.label} (${target.keyframeCount})" else target.label

    fun overrideKeyFor(param: CurveParamTarget): OverrideKey =
        when (param.kind) {
            CurveTargetKind.TRANSFORM_CHANNEL -> {
                OverrideKey(
                    param.nodeId,
                    TransformCurveKeys.toOverridePropertyPath(param.paramKey) ?: param.paramKey,
                )
            }

            CurveTargetKind.NODE_PARAM -> {
                OverrideKey(param.nodeId, param.paramKey)
            }

            CurveTargetKind.AUDIO_CHANNEL -> {
                OverrideKey(param.nodeId, param.paramKey)
            }

            CurveTargetKind.SPEED_CHANNEL -> {
                OverrideKey(param.nodeId, SPEED_CURVE_PARAM_KEY)
            }
        }

    fun resolveTransformCurve(
        transform: TransformBlock,
        channelKey: String,
        clipDurationUs: Long,
    ): KeyframeCurve<Float> {
        val existing = transform.curves[channelKey]
        if (existing != null && existing.keyframes.isNotEmpty()) return existing
        val staticVal =
            when (channelKey) {
                TransformCurveKeys.POS_X -> transform.position.x
                TransformCurveKeys.POS_Y -> transform.position.y
                TransformCurveKeys.SCALE_X -> transform.scale.x
                TransformCurveKeys.SCALE_Y -> transform.scale.y
                TransformCurveKeys.ROTATION_DEG -> ClipTransformMath.extractRotationZDeg(transform.rotation)
                TransformCurveKeys.ANCHOR_X -> transform.anchor.x
                TransformCurveKeys.ANCHOR_Y -> transform.anchor.y
                TransformCurveKeys.OPACITY -> transform.opacity
                else -> 0f
            }
        return flatCurve(staticVal, clipDurationUs)
    }

    /** The audio envelope for [channelKey], seeded from the static value. */
    fun resolveAudioCurve(
        audio: ClipAudioSpec,
        channelKey: String,
        clipDurationUs: Long,
    ): KeyframeCurve<Float> {
        val curve: KeyframeCurve<Float>?
        val staticVal: Float
        when (channelKey) {
            AudioCurveKeys.VOLUME_DB -> {
                curve = audio.volumeCurve
                staticVal = audio.volumeDb
            }

            AudioCurveKeys.PAN -> {
                curve = audio.panCurve
                staticVal = audio.pan
            }

            else -> {
                curve = null
                staticVal = 0f
            }
        }
        if (curve != null && curve.keyframes.isNotEmpty()) return curve
        return flatCurve(staticVal, clipDurationUs)
    }

    fun commitAudioCurve(
        state: ProjectState,
        clipId: String,
        channelKey: String,
        curve: KeyframeCurve<Float>,
    ): ProjectState =
        updateClip(state, clipId) { clip ->
            when (channelKey) {
                AudioCurveKeys.VOLUME_DB -> clip.copy(audio = clip.audio.copy(volumeCurve = curve))
                AudioCurveKeys.PAN -> clip.copy(audio = clip.audio.copy(panCurve = curve))
                else -> clip
            }
        }

    fun commitTransformCurve(
        state: ProjectState,
        clipId: String,
        channelKey: String,
        curve: KeyframeCurve<Float>,
    ): ProjectState =
        updateClip(state, clipId) { clip ->
            clip.copy(transform = clip.transform.copy(curves = clip.transform.curves + (channelKey to curve)))
        }

    fun applyEasingToSegment(
        curve: KeyframeCurve<Float>,
        segmentIndex: Int,
        easing: Easing,
    ): KeyframeCurve<Float> {
        if (segmentIndex !in curve.keyframes.indices || curve.keyframes.size < 2) return curve
        val keys = curve.keyframes.toMutableList()
        keys[segmentIndex] = keys[segmentIndex].copy(easing = easing)
        if (segmentIndex == keys.lastIndex - 1 && easing == Easing.Linear) {
            keys[keys.lastIndex] = keys[keys.lastIndex].copy(easing = Easing.Linear)
        }
        return curve.copy(keyframes = keys)
    }

    /** Returns a copy of [curve] with every keyframe carrying [easing]. */
    fun applyEasingToCurve(
        curve: KeyframeCurve<Float>,
        easing: Easing,
    ): KeyframeCurve<Float> = curve.copy(keyframes = curve.keyframes.map { it.copy(easing = easing) })

    /**
     * The easing shaping the curve: the first segment's easing when the curve
     * has at least two keyframes, else the sole keyframe's easing, else Linear.
     */
    fun activeEasingOf(curve: KeyframeCurve<Float>): Easing {
        if (curve.keyframes.size >= 2) return curve.segmentEasing(0)
        return curve.keyframes.firstOrNull()?.easing ?: Easing.Linear
    }

    /**
     * Writes [curve] into [target]'s ParamChannel as an animated channel whose
     * static value mirrors the curve's first keyframe (DagParamResolver falls
     * back to it for empty/STATIC reads). Unknown nodes leave [graph] unchanged.
     */
    fun commitValueCurve(
        graph: NodeGraph,
        target: CurveParamTarget,
        curve: KeyframeCurve<Float>,
    ): NodeGraph {
        val node = graph.nodes[target.nodeId] ?: return graph
        val channel = ParamChannel.animated(curve).copy(value = curve.keyframes.firstOrNull()?.value ?: 0f)
        val updatedNode = node.copy(params = node.params.putting(target.paramKey, channel))
        return graph.copy(nodes = graph.nodes.putting(target.nodeId, updatedNode))
    }

    /** Replaces the clip's time remap with a velocity curve over [curve]. */
    fun commitSpeedCurve(
        state: ProjectState,
        clipId: String,
        curve: KeyframeCurve<Float>,
    ): ProjectState = updateClip(state, clipId) { it.copy(timeRemap = TimeRemapSpec.VelocityBezierCurve(curve)) }

    /** Resets the clip's time remap to a sanitised constant playback rate. */
    fun resetSpeedToConstant(
        state: ProjectState,
        clipId: String,
        rate: Float = 1f,
    ): ProjectState = updateClip(state, clipId) { it.copy(timeRemap = TimeRemapSpec.ConstantRate(sanitizeRate(rate))) }

    private fun flatCurve(
        value: Float,
        durationUs: Long,
    ): KeyframeCurve<Float> {
        val safe = if (value.isFinite()) value else 0f
        val endUs = durationUs.coerceAtLeast(GraphEditorMath.MIN_KEYFRAME_GAP_US)
        return KeyframeCurve(
            listOf(
                Keyframe(0L, safe, Easing.Linear),
                Keyframe(endUs, safe, Easing.Linear),
            ),
        )
    }

    private fun flatSpeedCurve(
        rate: Float,
        durationUs: Long,
    ): KeyframeCurve<Float> = flatCurve(sanitizeRate(rate), durationUs)

    private fun sanitizeRate(rate: Float): Float = if (rate.isFinite() && rate > 0f) rate else 1f

    private fun catalogFloatDefault(
        schemaId: String?,
        paramKey: String,
        registry: KinetixPluginRegistry = KinetixPluginRegistry.default,
    ): Float? {
        val schema = schemaId?.let { registry.byId(it) } ?: return null
        val baseKey = paramKey.substringBefore('.')
        val subKey = paramKey.substringAfter('.', missingDelimiterValue = "")
        val spec = schema.params.firstOrNull { it.key == paramKey || it.key == baseKey } ?: return null
        return when (spec) {
            is ParamSpec.FloatParam -> {
                spec.default
            }

            is ParamSpec.IntParam -> {
                spec.default.toFloat()
            }

            is ParamSpec.Vec2Param -> {
                if (subKey == "y") spec.defaultY else spec.defaultX
            }

            is ParamSpec.Vec3Param -> {
                when (subKey) {
                    "y" -> spec.defaultY
                    "z" -> spec.defaultZ
                    else -> spec.defaultX
                }
            }

            is ParamSpec.Color4fParam -> {
                when (subKey) {
                    "g" -> spec.defaultG
                    "b" -> spec.defaultB
                    "a" -> spec.defaultA
                    else -> spec.defaultR
                }
            }

            else -> {
                null
            }
        }
    }

    private fun updateClip(
        state: ProjectState,
        clipId: String,
        block: (ClipNode) -> ClipNode,
    ): ProjectState {
        val composition = state.activeComposition()
        val clip = composition.clips[clipId] ?: return state
        val updatedComposition = composition.copy(clips = composition.clips.putting(clipId, block(clip)))
        return state.copy(
            compositions = state.compositions.putting(composition.compositionId, updatedComposition),
        )
    }
}
