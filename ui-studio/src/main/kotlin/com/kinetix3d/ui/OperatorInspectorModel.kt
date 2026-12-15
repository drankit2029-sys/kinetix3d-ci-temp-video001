/*
 * Kinetix3D Studio — :ui-studio
 * Pure-Kotlin schema-to-control mapper for the schema-driven operator inspector.
 * Covers all 22 non-group catalog operators; unit-tested on the JVM.
 */

package com.kinetix3d.ui

import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.KinetixOperatorSchema
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.ParamSpec
import com.kinetix3d.model.UnitType
import java.util.Locale
import kotlin.math.roundToInt

/** Sealed control description for one [ParamSpec], exhaustive over all 8 subtypes. */
sealed interface InspectorControlSpec {
    val key: String
    val label: String

    data class SliderControl(
        override val key: String,
        override val label: String,
        val min: Float,
        val max: Float,
        val default: Float,
        val unit: UnitType?,
        val step: Float,
    ) : InspectorControlSpec

    data class IntSliderControl(
        override val key: String,
        override val label: String,
        val min: Int,
        val max: Int,
        val default: Int,
    ) : InspectorControlSpec

    data class DiscreteChoiceControl(
        override val key: String,
        override val label: String,
        val labels: List<String>,
        val min: Int,
        val max: Int,
        val default: Int,
    ) : InspectorControlSpec

    data class ToggleControl(
        override val key: String,
        override val label: String,
        val default: Boolean,
    ) : InspectorControlSpec

    data class ColorSwatchControl(
        override val key: String,
        override val label: String,
        val defaultR: Float,
        val defaultG: Float,
        val defaultB: Float,
        val defaultA: Float,
    ) : InspectorControlSpec

    data class Vec2Control(
        override val key: String,
        override val label: String,
        val defaultX: Float,
        val defaultY: Float,
        val unit: UnitType?,
    ) : InspectorControlSpec

    data class Vec3Control(
        override val key: String,
        override val label: String,
        val defaultX: Float,
        val defaultY: Float,
        val defaultZ: Float,
        val unit: UnitType?,
    ) : InspectorControlSpec

    data class EulerAnglesControl(
        override val key: String,
        override val label: String,
    ) : InspectorControlSpec

    data class SplineActionControl(
        override val key: String,
        override val label: String,
        val maxVertices: Int,
        val closed: Boolean,
    ) : InspectorControlSpec
}

object OperatorInspectorModel {
    /** Params owned by TextInspectorPanel; never duplicated in the operator inspector. */
    private val TEXT2D_HIDDEN_KEYS = setOf("fontSizeSp", "selectorStart", "selectorEnd")

    fun visibleParamSpecsFor(
        schema: KinetixOperatorSchema,
        modeId: String?,
    ): List<ParamSpec> {
        val activeMode = schema.mode(modeId)
        val base =
            if (activeMode != null && activeMode.visibleParams.isNotEmpty()) {
                activeMode.visibleParams.mapNotNull { key ->
                    schema.params.firstOrNull { it.key == key }
                }
            } else {
                schema.params
            }
        return if (schema.id == "kinetix.text2d") {
            base.filterNot { it.key in TEXT2D_HIDDEN_KEYS }
        } else {
            base
        }
    }

    fun formatParamValue(
        value: Float,
        unit: UnitType?,
        isInt: Boolean = false,
    ): String {
        val safe = if (value.isFinite()) value else 0f
        return when (unit) {
            UnitType.COMP_HEIGHT_NORM -> {
                String.format(Locale.US, "%.1f%%", safe * 100f)
            }

            UnitType.DEGREES -> {
                String.format(Locale.US, "%.1f°", safe)
            }

            UnitType.SECONDS -> {
                String.format(Locale.US, "%.2fs", safe)
            }

            UnitType.HERTZ -> {
                String.format(Locale.US, "%.1fHz", safe)
            }

            UnitType.STOPS -> {
                String.format(Locale.US, "%+.2fEV", safe)
            }

            null -> {
                if (isInt) {
                    "${safe.roundToInt()}"
                } else {
                    String.format(Locale.US, "%.2f", safe)
                }
            }
        }
    }

    /** Human labels for enum-backed IntParams; null when the param is a plain slider. */
    fun discreteValueLabelsFor(
        schemaId: String,
        paramKey: String,
    ): List<String>? =
        when (schemaId to paramKey) {
            "kinetix.keyer" to "matteView" -> {
                listOf("Composite", "Alpha Matte (B&W)", "Status")
            }

            "kinetix.color-suite" to "lutPreset" -> {
                listOf(
                    "Neutral",
                    "Rec709 Film",
                    "Teal & Orange",
                    "Kodak 2383 Warm",
                    "Bleach Bypass",
                    "Monochrome Noir",
                    "Cyber Neon",
                )
            }

            else -> {
                null
            }
        }

    fun controlSpecFor(
        schema: KinetixOperatorSchema,
        spec: ParamSpec,
    ): InspectorControlSpec =
        when (spec) {
            is ParamSpec.FloatParam -> {
                InspectorControlSpec.SliderControl(
                    spec.key,
                    spec.displayName,
                    spec.min,
                    spec.max,
                    spec.default,
                    spec.unit,
                    spec.step,
                )
            }

            is ParamSpec.IntParam -> {
                val labels = discreteValueLabelsFor(schema.id, spec.key)
                if (labels != null && labels.size == (spec.max - spec.min + 1).coerceAtMost(64)) {
                    InspectorControlSpec.DiscreteChoiceControl(
                        spec.key,
                        spec.displayName,
                        labels,
                        spec.min,
                        spec.max,
                        spec.default,
                    )
                } else {
                    InspectorControlSpec.IntSliderControl(
                        spec.key,
                        spec.displayName,
                        spec.min,
                        spec.max,
                        spec.default,
                    )
                }
            }

            is ParamSpec.BoolParam -> {
                InspectorControlSpec.ToggleControl(spec.key, spec.displayName, spec.default)
            }

            is ParamSpec.Color4fParam -> {
                InspectorControlSpec.ColorSwatchControl(
                    spec.key,
                    spec.displayName,
                    spec.defaultR,
                    spec.defaultG,
                    spec.defaultB,
                    spec.defaultA,
                )
            }

            is ParamSpec.Vec2Param -> {
                InspectorControlSpec.Vec2Control(
                    spec.key,
                    spec.displayName,
                    spec.defaultX,
                    spec.defaultY,
                    spec.unit,
                )
            }

            is ParamSpec.Vec3Param -> {
                InspectorControlSpec.Vec3Control(
                    spec.key,
                    spec.displayName,
                    spec.defaultX,
                    spec.defaultY,
                    spec.defaultZ,
                    spec.unit,
                )
            }

            is ParamSpec.QuaternionParam -> {
                InspectorControlSpec.EulerAnglesControl(spec.key, spec.displayName)
            }

            is ParamSpec.SplineVerticesParam -> {
                InspectorControlSpec.SplineActionControl(
                    spec.key,
                    spec.displayName,
                    spec.maxVertices,
                    spec.closed,
                )
            }
        }

    fun controlSpecsFor(
        schema: KinetixOperatorSchema,
        modeId: String?,
    ): List<InspectorControlSpec> = visibleParamSpecsFor(schema, modeId).map { controlSpecFor(schema, it) }

    fun defaultValue(spec: ParamSpec): Float =
        when (spec) {
            is ParamSpec.FloatParam -> spec.default
            is ParamSpec.IntParam -> spec.default.toFloat()
            is ParamSpec.BoolParam -> if (spec.default) 1f else 0f
            is ParamSpec.Vec2Param -> spec.defaultX
            is ParamSpec.Vec3Param -> spec.defaultX
            is ParamSpec.Color4fParam -> spec.defaultR
            is ParamSpec.QuaternionParam -> 0f
            is ParamSpec.SplineVerticesParam -> 0f
        }

    fun minValue(spec: ParamSpec): Float =
        when (spec) {
            is ParamSpec.FloatParam -> spec.min
            is ParamSpec.IntParam -> spec.min.toFloat()
            is ParamSpec.BoolParam -> 0f
            is ParamSpec.Vec2Param -> minOf(spec.defaultX, spec.defaultY) - 1f
            is ParamSpec.Vec3Param -> minOf(spec.defaultX, spec.defaultY, spec.defaultZ) - 1f
            is ParamSpec.Color4fParam -> 0f
            is ParamSpec.QuaternionParam -> -180f
            is ParamSpec.SplineVerticesParam -> 0f
        }

    fun maxValue(spec: ParamSpec): Float =
        when (spec) {
            is ParamSpec.FloatParam -> spec.max
            is ParamSpec.IntParam -> spec.max.toFloat()
            is ParamSpec.BoolParam -> 1f
            is ParamSpec.Vec2Param -> maxOf(spec.defaultX, spec.defaultY) + 1f
            is ParamSpec.Vec3Param -> maxOf(spec.defaultX, spec.defaultY, spec.defaultZ) + 1f
            is ParamSpec.Color4fParam -> 1f
            is ParamSpec.QuaternionParam -> 180f
            is ParamSpec.SplineVerticesParam -> 1f
        }

    /** Static channel value for [key] on [node], or the spec default. */
    fun channelValue(
        node: GraphNode,
        spec: ParamSpec,
    ): Float = node.params[spec.key]?.value ?: defaultValue(spec)

    /**
     * Component channels for a color param: separate `key.r/g/b/a` channels,
     * matching DagParamResolver/DagRenderExecutor conventions.
     */
    fun colorChannels(
        key: String,
        r: Float,
        g: Float,
        b: Float,
        a: Float,
    ): Map<String, ParamChannel> =
        mapOf(
            "$key.r" to ParamChannel.constant(r),
            "$key.g" to ParamChannel.constant(g),
            "$key.b" to ParamChannel.constant(b),
            "$key.a" to ParamChannel.constant(a),
        )

    /** Transient override keys mirroring [colorChannels] for preview pushes. */
    fun colorOverrideValues(
        nodeId: String,
        key: String,
        r: Float,
        g: Float,
        b: Float,
        a: Float,
    ): Map<com.kinetix3d.model.OverrideKey, Float> =
        mapOf(
            com.kinetix3d.model.OverrideKey(nodeId, "$key.r") to r,
            com.kinetix3d.model.OverrideKey(nodeId, "$key.g") to g,
            com.kinetix3d.model.OverrideKey(nodeId, "$key.b") to b,
            com.kinetix3d.model.OverrideKey(nodeId, "$key.a") to a,
        )
}
