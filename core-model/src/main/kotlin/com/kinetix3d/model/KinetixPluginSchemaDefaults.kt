/*
 * Kinetix3D Studio — core-model
 * Schema-driven parameter defaults and clamping shared by [KinetixPluginRegistry]
 * and render/UI consumers. Pure Kotlin, no android.*, no GL.
 */

package com.kinetix3d.model

/** Complete default channels for every [ParamSpec] in [schema]. */
internal fun schemaDefaultChannels(schema: KinetixOperatorSchema): Map<String, ParamChannel> {
    val defaults = LinkedHashMap<String, ParamChannel>()
    schema.params.forEach { spec -> defaults.putAll(spec.defaultChannels()) }
    return defaults
}

private fun ParamSpec.defaultChannels(): Map<String, ParamChannel> =
    when (this) {
        is ParamSpec.FloatParam -> mapOf(key to ParamChannel.constant(default))
        is ParamSpec.IntParam -> mapOf(key to ParamChannel.constant(default.toFloat()))
        is ParamSpec.BoolParam -> mapOf(key to ParamChannel.constant(if (default) 1f else 0f))
        is ParamSpec.Vec2Param -> mapOf(key to ParamChannel.constant(defaultX, defaultY))
        is ParamSpec.Vec3Param -> vec3Channels()
        is ParamSpec.Color4fParam -> colorChannels()
        is ParamSpec.QuaternionParam -> quaternionChannels()
        is ParamSpec.SplineVerticesParam -> emptyMap()
    }

private fun ParamSpec.Vec3Param.vec3Channels(): Map<String, ParamChannel> =
    mapOf(
        key to ParamChannel.constant(defaultX, defaultY),
        "$key.z" to ParamChannel.constant(defaultZ),
    )

private fun ParamSpec.Color4fParam.colorChannels(): Map<String, ParamChannel> =
    mapOf(
        "$key.r" to ParamChannel.constant(defaultR),
        "$key.g" to ParamChannel.constant(defaultG),
        "$key.b" to ParamChannel.constant(defaultB),
        "$key.a" to ParamChannel.constant(defaultA),
        key to ParamChannel.constant(defaultR),
    )

private fun ParamSpec.QuaternionParam.quaternionChannels(): Map<String, ParamChannel> =
    mapOf(
        "$key.x" to ParamChannel.constant(0f),
        "$key.y" to ParamChannel.constant(0f),
        "$key.z" to ParamChannel.constant(0f),
    )

/** Sanitizes non-finite [value] to the spec default, then clamps Float/Int specs to range. */
internal fun clampToSchema(
    schema: KinetixOperatorSchema?,
    key: String,
    value: Float,
): Float {
    val spec = schema?.params?.firstOrNull { key == it.key || key.startsWith("${it.key}.") }
    if (!value.isFinite()) return spec?.specDefault(key) ?: 0f
    return when (spec) {
        is ParamSpec.FloatParam -> value.coerceIn(spec.min, spec.max)
        is ParamSpec.IntParam -> value.coerceIn(spec.min.toFloat(), spec.max.toFloat())
        else -> value
    }
}

/** Scalar default for this spec, honouring component suffixes of [key]. */
private fun ParamSpec.specDefault(key: String): Float =
    when (this) {
        is ParamSpec.FloatParam -> default
        is ParamSpec.IntParam -> default.toFloat()
        is ParamSpec.BoolParam -> if (default) 1f else 0f
        is ParamSpec.Vec2Param -> if (key.endsWith(".y")) defaultY else defaultX
        is ParamSpec.Vec3Param -> vec3Default(key)
        is ParamSpec.Color4fParam -> colorDefault(key)
        is ParamSpec.QuaternionParam -> 0f
        is ParamSpec.SplineVerticesParam -> 0f
    }

private fun ParamSpec.Vec3Param.vec3Default(key: String): Float =
    when {
        key.endsWith(".y") -> defaultY
        key.endsWith(".z") -> defaultZ
        else -> defaultX
    }

private fun ParamSpec.Color4fParam.colorDefault(key: String): Float =
    when {
        key.endsWith(".g") -> defaultG
        key.endsWith(".b") -> defaultB
        key.endsWith(".a") -> defaultA
        else -> defaultR
    }
