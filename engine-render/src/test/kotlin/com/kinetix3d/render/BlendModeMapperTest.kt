package com.kinetix3d.render

import com.kinetix3d.model.BlendMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pure-JVM coverage for [BlendModeMapper] and the CompositeKernel GLSL blend
 * arms (Overlay = 4, Soft Light = 5) plus the 011B HDR overlay preservation.
 */
class BlendModeMapperTest {
    @Test
    fun `round trips all six supported blend modes`() {
        val expected =
            listOf(
                BlendMode.NORMAL to BlendModeMapper.MODE_NORMAL,
                BlendMode.SCREEN to BlendModeMapper.MODE_SCREEN,
                BlendMode.MULTIPLY to BlendModeMapper.MODE_MULTIPLY,
                BlendMode.ADD to BlendModeMapper.MODE_ADD,
                BlendMode.OVERLAY to BlendModeMapper.MODE_OVERLAY,
                BlendMode.SOFT_LIGHT to BlendModeMapper.MODE_SOFT_LIGHT,
            )
        assertEquals(6, BlendModeMapper.supportedModes.size)
        assertEquals(BlendModeMapper.supportedModes, expected.map { it.first })
        for ((mode, shaderMode) in expected) {
            assertEquals(shaderMode, BlendModeMapper.toShaderMode(mode), "toShaderMode($mode)")
            assertEquals(
                mode.canonical(),
                BlendModeMapper.fromShaderMode(shaderMode).canonical(),
                "fromShaderMode($shaderMode)",
            )
            assertEquals(
                shaderMode,
                BlendModeMapper.toShaderMode(BlendModeMapper.fromShaderMode(shaderMode)),
                "round trip $shaderMode",
            )
        }
    }

    @Test
    fun `add and linear dodge are alias-equivalent`() {
        assertEquals(BlendMode.LINEAR_DODGE, BlendMode.ADD.canonical())
        assertEquals(BlendModeMapper.MODE_ADD, BlendModeMapper.toShaderMode(BlendMode.ADD))
        assertEquals(BlendModeMapper.MODE_ADD, BlendModeMapper.toShaderMode(BlendMode.LINEAR_DODGE))
        assertEquals(
            BlendModeMapper.displayLabel(BlendMode.ADD),
            BlendModeMapper.displayLabel(BlendMode.LINEAR_DODGE),
        )
        assertEquals("Add", BlendModeMapper.displayLabel(BlendMode.ADD))
    }

    @Test
    fun `unsupported modes fall back to normal`() {
        assertEquals(BlendModeMapper.MODE_NORMAL, BlendModeMapper.toShaderMode(BlendMode.DISSOLVE))
        assertEquals(BlendModeMapper.MODE_NORMAL, BlendModeMapper.toShaderMode(BlendMode.HUE))
        assertEquals(BlendMode.NORMAL, BlendModeMapper.fromShaderMode(99))
        assertEquals(BlendMode.NORMAL, BlendModeMapper.fromShaderMode(-1))
        assertEquals("Normal", BlendModeMapper.displayLabel(BlendMode.DISSOLVE))
    }

    @Test
    fun `fragment shader 2d blends overlay at uBlendMode 4`() {
        val shader = CompositeKernel.FRAGMENT_SHADER_2D
        assertTrue(shader.contains("if (uBlendMode == 4) return blendOverlay(base, overlay);"))
        assertTrue(shader.contains("vec3 blendOverlay(vec3 b, vec3 s)"))
    }

    @Test
    fun `fragment shader 2d blends soft light at uBlendMode 5`() {
        val shader = CompositeKernel.FRAGMENT_SHADER_2D
        assertTrue(shader.contains("if (uBlendMode == 5) return blendSoftLight(base, overlay);"))
        assertTrue(shader.contains("vec3 blendSoftLight(vec3 b, vec3 s)"))
    }

    @Test
    fun `fragment shader external blends overlay at uBlendMode 4`() {
        val shader = CompositeKernel.FRAGMENT_SHADER_EXTERNAL
        assertTrue(shader.contains("if (uBlendMode == 4) return blendOverlay(base, overlay);"))
        assertTrue(shader.contains("vec3 blendOverlay(vec3 b, vec3 s)"))
    }

    @Test
    fun `fragment shader external blends soft light at uBlendMode 5`() {
        val shader = CompositeKernel.FRAGMENT_SHADER_EXTERNAL
        assertTrue(shader.contains("if (uBlendMode == 5) return blendSoftLight(base, overlay);"))
        assertTrue(shader.contains("vec3 blendSoftLight(vec3 b, vec3 s)"))
    }

    @Test
    fun `fragment shader external preserves 011b hdr overlay path`() {
        val shader = CompositeKernel.FRAGMENT_SHADER_EXTERNAL
        assertTrue(shader.contains("precision highp float;"))
        assertTrue(shader.contains("uniform int uOverlayHdrMode;"))
        assertTrue(shader.contains("if (uOverlayHdrMode != 0) {"))
        assertTrue(shader.contains("vec3 hableToneMap(vec3 rgb)"))
        assertTrue(shader.contains("hlgToLinear"))
        assertTrue(shader.contains("pqToLinear"))
        assertTrue(shader.contains("bt2020ToBt709"))
        assertTrue(shader.contains("hableCurve"))
        assertTrue(shader.contains("linearToRec709"))
    }
}
