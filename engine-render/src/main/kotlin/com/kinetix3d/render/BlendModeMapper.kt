/*
 * Kinetix3D Studio — engine-render
 * Canonical [BlendMode] <-> CompositeKernel `uBlendMode` GLSL integer mapping.
 * Pure JVM: zero android.* imports so the mapping is unit-testable.
 */

package com.kinetix3d.render

import com.kinetix3d.model.BlendMode

/**
 * Canonical mapping between [BlendMode] (Forbidden-5 `ProjectState.kt:165`) and
 * `CompositeKernel`'s `uBlendMode` GLSL integer uniform (`0..5`).
 */
object BlendModeMapper {
    const val MODE_NORMAL: Int = 0
    const val MODE_SCREEN: Int = 1
    const val MODE_MULTIPLY: Int = 2
    const val MODE_ADD: Int = 3
    const val MODE_OVERLAY: Int = 4
    const val MODE_SOFT_LIGHT: Int = 5

    /** The 6 creator-facing blend modes supported by `CompositeKernel`. */
    val supportedModes: List<BlendMode> =
        listOf(
            BlendMode.NORMAL,
            BlendMode.SCREEN,
            BlendMode.MULTIPLY,
            BlendMode.ADD,
            BlendMode.OVERLAY,
            BlendMode.SOFT_LIGHT,
        )

    fun toShaderMode(blendMode: BlendMode): Int =
        when (blendMode.canonical()) {
            BlendMode.NORMAL -> MODE_NORMAL
            BlendMode.SCREEN -> MODE_SCREEN
            BlendMode.MULTIPLY -> MODE_MULTIPLY
            BlendMode.LINEAR_DODGE -> MODE_ADD
            BlendMode.OVERLAY -> MODE_OVERLAY
            BlendMode.SOFT_LIGHT -> MODE_SOFT_LIGHT
            else -> MODE_NORMAL
        }

    fun fromShaderMode(shaderMode: Int): BlendMode =
        when (shaderMode) {
            MODE_SCREEN -> BlendMode.SCREEN
            MODE_MULTIPLY -> BlendMode.MULTIPLY
            MODE_ADD -> BlendMode.ADD
            MODE_OVERLAY -> BlendMode.OVERLAY
            MODE_SOFT_LIGHT -> BlendMode.SOFT_LIGHT
            else -> BlendMode.NORMAL
        }

    fun displayLabel(blendMode: BlendMode): String =
        when (blendMode.canonical()) {
            BlendMode.NORMAL -> "Normal"
            BlendMode.SCREEN -> "Screen"
            BlendMode.MULTIPLY -> "Multiply"
            BlendMode.LINEAR_DODGE -> "Add"
            BlendMode.OVERLAY -> "Overlay"
            BlendMode.SOFT_LIGHT -> "Soft Light"
            else -> "Normal"
        }
}
