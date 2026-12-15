package com.kinetix3d.render

import com.kinetix3d.evaluator.DagExpressionContext
import com.kinetix3d.evaluator.ExpressionRuntimeCache
import com.kinetix3d.evaluator.KeyframeEvaluator
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.KinetixPluginRegistry
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.ParamChannelSource
import com.kinetix3d.model.ParamSpec
import com.kinetix3d.model.PolygonShape
import com.kinetix3d.model.TransientOverrideMap

/**
 * Pure-Kotlin parameter resolution for [DagRenderExecutor].
 *
 * Precedence (per spec 2.5 as extended for TASK-012A WS-B):
 * 1. Transient override [OverrideKey(nodeId, key)] / [OverrideKey(nodeId, "$key.y")]
 * 2. ParamChannel expression (base value is the curve value when a curve is present,
 *    else the static value; NaN/Inf/compile failures fall back to that base value)
 * 3. ParamChannel.curve evaluated at ptsUs when source is CURVE
 * 4. ParamChannel.value / valueY (or the "$key.y" companion channel, when present)
 * 5. Schema default from [registry] (component-aware for `.r/.g/.b/.a`, `.x/.y/.z`)
 * 6. Caller fallback
 *
 * Non-finite results always fall back to the schema default; range clamping is
 * opt-in ([clampToSchema]) so expression consumers keep their historical values.
 */
object DagParamResolver {
    fun resolve(
        graph: NodeGraph,
        nodeId: String,
        key: String,
        fallback: Float,
        ptsUs: Long,
        overrides: TransientOverrideMap = TransientOverrideMap.EMPTY,
        expressionContext: DagExpressionContext? = null,
        registry: KinetixPluginRegistry = KinetixPluginRegistry.default,
        clampToSchema: Boolean = false,
    ): Float {
        val node = graph.nodes[nodeId]
        val override = overrides[OverrideKey(targetId = nodeId, propertyPath = key)]
        if (override != null) {
            return sanitizeAndClamp(override, node, key, fallback, registry, clampToSchema)
        }

        val channel = node?.params?.get(key)
        if (channel != null) {
            // Expressions are authored to exceed schema ranges on purpose (audio-reactive
            // scaling); they are still sanitized for NaN/Infinity but never range-clamped.
            val clamp = clampToSchema && channel.source() != ParamChannelSource.EXPRESSION
            val value = resolveChannel(channel, ptsUs, expressionContext)
            return sanitizeAndClamp(value, node, key, fallback, registry, clamp)
        }

        val default = catalogDefault(node, key, fallback, registry)
        return sanitizeAndClamp(default, node, key, fallback, registry, clampToSchema)
    }

    fun resolveY(
        graph: NodeGraph,
        nodeId: String,
        key: String,
        fallback: Float,
        ptsUs: Long,
        overrides: TransientOverrideMap = TransientOverrideMap.EMPTY,
        expressionContext: DagExpressionContext? = null,
        registry: KinetixPluginRegistry = KinetixPluginRegistry.default,
        clampToSchema: Boolean = false,
    ): Float {
        val node = graph.nodes[nodeId]
        val override = overrides[OverrideKey(targetId = nodeId, propertyPath = "$key.y")]
        if (override != null) {
            return sanitizeAndClamp(override, node, key, fallback, registry, clampToSchema, isY = true)
        }

        // Optional independent "$key.y" companion channel (x/y split params such as
        // corner-pin offsets) wins over the legacy packed valueY field.
        val yChannel = node?.params?.get("$key.y")
        if (yChannel != null) {
            val clamp = clampToSchema && yChannel.source() != ParamChannelSource.EXPRESSION
            val yValue = resolveChannel(yChannel, ptsUs, expressionContext)
            return sanitizeAndClamp(yValue, node, key, fallback, registry, clamp, isY = true)
        }

        val channel = node?.params?.get(key)
        if (channel != null) {
            // Legacy packed Vec2 channel: Y is the static valueY companion field.
            return sanitizeAndClamp(channel.valueY, node, key, fallback, registry, clampToSchema, isY = true)
        }

        val defaultY = catalogDefaultY(node, key, fallback, registry)
        return sanitizeAndClamp(defaultY, node, key, fallback, registry, clampToSchema, isY = true)
    }

    /**
     * Evaluates one channel with EXPRESSION > CURVE > STATIC precedence. The
     * expression's `value` variable (and its fallback) is the curve value when the
     * channel carries a non-empty curve, otherwise the static value.
     */
    private fun resolveChannel(
        channel: ParamChannel,
        ptsUs: Long,
        expressionContext: DagExpressionContext?,
    ): Float {
        val curve = channel.curve
        val baseValue =
            if (curve != null && !curve.isEmpty) {
                KeyframeEvaluator.evaluateFloat(curve, ptsUs)
            } else {
                channel.value
            }
        return when (channel.source()) {
            ParamChannelSource.EXPRESSION -> {
                val ctx =
                    (expressionContext ?: DagExpressionContext()).update(
                        timeSeconds = ptsUs / 1_000_000f,
                        baseValue = baseValue,
                    )
                ExpressionRuntimeCache.shared.evaluateOrFallback(
                    channel.expression.orEmpty(),
                    ctx,
                    baseValue,
                )
            }

            ParamChannelSource.CURVE,
            ParamChannelSource.STATIC,
            -> {
                baseValue
            }
        }
    }

    fun resolveTargetPolygonId(node: GraphNode?): String? =
        (node?.inputs?.get("targetPolygonId") as? NodeInput.Literal)?.value

    fun resolveTargetPolygon(
        node: GraphNode?,
        polygons: Map<String, PolygonShape>,
    ): PolygonShape? {
        val id = resolveTargetPolygonId(node) ?: return null
        return polygons[id]
    }

    private fun catalogDefault(
        node: GraphNode?,
        key: String,
        fallback: Float,
        registry: KinetixPluginRegistry,
    ): Float {
        val schema = node?.let { registry.byId(it.schemaId) } ?: return fallback
        val exact = schema.params.firstOrNull { it.key == key }
        if (exact != null) return scalarDefault(exact, fallback)
        val dot = key.lastIndexOf('.')
        if (dot <= 0 || dot == key.lastIndex) return fallback
        val component = key.substring(dot + 1)
        val spec = schema.params.firstOrNull { it.key == key.substring(0, dot) } ?: return fallback
        return when (spec) {
            is ParamSpec.Color4fParam -> {
                when (component) {
                    "r" -> spec.defaultR
                    "g" -> spec.defaultG
                    "b" -> spec.defaultB
                    "a" -> spec.defaultA
                    else -> fallback
                }
            }

            is ParamSpec.Vec3Param -> {
                when (component) {
                    "x" -> spec.defaultX
                    "y" -> spec.defaultY
                    "z" -> spec.defaultZ
                    else -> fallback
                }
            }

            is ParamSpec.Vec2Param -> {
                when (component) {
                    "x" -> spec.defaultX
                    "y" -> spec.defaultY
                    else -> fallback
                }
            }

            is ParamSpec.QuaternionParam -> {
                when (component) {
                    "x", "y", "z" -> 0f
                    "w" -> 1f
                    else -> fallback
                }
            }

            else -> {
                fallback
            }
        }
    }

    private fun scalarDefault(
        spec: ParamSpec,
        fallback: Float,
    ): Float =
        when (spec) {
            is ParamSpec.FloatParam -> spec.default
            is ParamSpec.IntParam -> spec.default.toFloat()
            is ParamSpec.BoolParam -> if (spec.default) 1f else 0f
            is ParamSpec.Vec2Param -> spec.defaultX
            is ParamSpec.Vec3Param -> spec.defaultX
            is ParamSpec.Color4fParam -> spec.defaultR
            is ParamSpec.QuaternionParam -> 0f
            is ParamSpec.SplineVerticesParam -> fallback
        }

    private fun catalogDefaultY(
        node: GraphNode?,
        key: String,
        fallback: Float,
        registry: KinetixPluginRegistry,
    ): Float {
        val schema = node?.let { registry.byId(it.schemaId) } ?: return fallback
        val spec = schema.params.firstOrNull { it.key == key } ?: return fallback
        return when (spec) {
            is ParamSpec.Vec2Param -> spec.defaultY
            is ParamSpec.Vec3Param -> spec.defaultY
            is ParamSpec.Color4fParam -> spec.defaultG
            else -> fallback
        }
    }

    /**
     * Replaces non-finite [raw] with the schema default and, when [clampToSchema],
     * coerces the result into the schema-declared range of [key].
     */
    private fun sanitizeAndClamp(
        raw: Float,
        node: GraphNode?,
        key: String,
        fallback: Float,
        registry: KinetixPluginRegistry,
        clampToSchema: Boolean,
        isY: Boolean = false,
    ): Float {
        val resolvedDefault =
            if (isY) {
                catalogDefaultY(node, key, fallback, registry)
            } else {
                catalogDefault(node, key, fallback, registry)
            }
        val safeDefault = if (resolvedDefault.isFinite()) resolvedDefault else 0f
        if (!raw.isFinite()) return safeDefault
        if (!clampToSchema) return raw
        val spec = node?.let { registry.byId(it.schemaId) }?.params?.firstOrNull { it.key == key } ?: return raw
        return when (spec) {
            is ParamSpec.FloatParam -> raw.coerceIn(spec.min, spec.max)
            is ParamSpec.IntParam -> raw.coerceIn(spec.min.toFloat(), spec.max.toFloat())
            is ParamSpec.BoolParam -> raw.coerceIn(0f, 1f)
            else -> raw
        }
    }
}
