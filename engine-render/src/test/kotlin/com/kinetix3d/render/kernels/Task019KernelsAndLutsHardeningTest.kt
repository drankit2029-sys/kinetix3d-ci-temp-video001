package com.kinetix3d.render.kernels

import com.kinetix3d.model.HardwareTier
import com.kinetix3d.render.glsl.BuiltinGlslRecipes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Task019KernelsAndLutsHardeningTest {
    private fun u(b: Byte): Int = b.toInt() and 0xFF

    private fun cubeText(
        size: Int,
        header: String = "TITLE \"Test\"\nLUT_3D_SIZE $size\nDOMAIN_MIN 0 0 0\nDOMAIN_MAX 1 1 1",
        value: (Int, Int, Int) -> Triple<Float, Float, Float> = { r, g, b ->
            Triple(r / (size - 1f), g / (size - 1f), b / (size - 1f))
        },
    ): String {
        val sb = StringBuilder(header).append('\n')
        for (b in 0 until size) {
            for (g in 0 until size) {
                for (r in 0 until size) {
                    val (vr, vg, vb) = value(r, g, b)
                    sb.append("$vr $vg $vb\n")
                }
            }
        }
        return sb.toString()
    }

    // ===================== ColorCurvesLutBuilder (P0-11) =====================

    @Test
    fun `curves lut stays valid and monotone for nan and infinity control points`() {
        val luts =
            listOf(
                ColorCurvesLutBuilder.buildRgba8Lut256(Float.NaN, 0.5f, 0.75f),
                ColorCurvesLutBuilder.buildRgba8Lut256(0.25f, Float.POSITIVE_INFINITY, 0.75f),
                ColorCurvesLutBuilder.buildRgba8Lut256(0.25f, 0.5f, Float.NEGATIVE_INFINITY),
                ColorCurvesLutBuilder.buildRgba8Lut256(
                    0.25f,
                    Float.NaN,
                    0.75f,
                    rMid = Float.NaN,
                    gMid = Float.POSITIVE_INFINITY,
                    bMid = Float.NEGATIVE_INFINITY,
                ),
            )
        for (lut in luts) {
            assertEquals(256 * 4, lut.size)
            for (channel in 0..3) {
                assertEquals(0, u(lut[channel]), "channel $channel start")
                assertEquals(255, u(lut[255 * 4 + channel]), "channel $channel end")
                for (i in 1 until 256) {
                    assertTrue(
                        u(lut[i * 4 + channel]) >= u(lut[(i - 1) * 4 + channel]),
                        "channel $channel not monotone at $i",
                    )
                }
            }
        }
    }

    @Test
    fun `curves evaluate sanitizes non finite input and rejects wrong control size`() {
        val ys = ColorCurvesLutBuilder.controlPoints(0.25f, 0.5f, 0.75f)
        assertTrue(ColorCurvesLutBuilder.evaluate(Float.NaN, ys).isFinite())
        assertTrue(ColorCurvesLutBuilder.evaluate(0.5f, FloatArray(5) { Float.NaN }).isFinite())
        assertFailsWith<IllegalArgumentException> {
            ColorCurvesLutBuilder.evaluate(0.5f, floatArrayOf(0f, 1f))
        }
    }

    // ===================== CubeLutParser (P0-12) =====================

    @Test
    fun `cube parser accepts lowercase headers and inline comments`() {
        val text =
            cubeText(
                2,
                header =
                    "title \"Lower Case\"\nlut_3d_size 2 # size\ndomain_min 0 0 0 # min\ndomain_max 1 1 1 # max",
            )
        val lut = CubeLutParser.parse(text).getOrThrow()
        assertEquals("Lower Case", lut.title)
        assertEquals(2, lut.size)
        assertEquals(2 * 2 * 2 * 3, lut.rgbData.size)
        assertEquals(2 * 2 * 2 * 4, lut.toRgba8Bytes().size)
    }

    @Test
    fun `cube parser accepts a 65 cubed lut`() {
        val size = CubeLutParser.MAX_SIZE
        val sb = StringBuilder("LUT_3D_SIZE $size\n")
        for (b in 0 until size) {
            for (g in 0 until size) {
                for (r in 0 until size) {
                    sb
                        .append(r / 64f)
                        .append(' ')
                        .append(g / 64f)
                        .append(' ')
                        .append(b / 64f)
                        .append('\n')
                }
            }
        }
        val text = sb.toString()
        assertTrue(text.length < CubeLutParser.MAX_CUBE_BYTES)
        val lut = CubeLutParser.parse(text).getOrThrow()
        assertEquals(65, lut.size)
        assertEquals(65 * 65 * 65 * 3, lut.rgbData.size)
        assertEquals(65 * 65 * 65 * 4, lut.toRgba8Bytes().size)
    }

    @Test
    fun `cube parser rejects duplicate size and inverted domains`() {
        val duplicate =
            cubeText(2, header = "LUT_3D_SIZE 2\nLUT_3D_SIZE 2\nDOMAIN_MIN 0 0 0\nDOMAIN_MAX 1 1 1")
        assertTrue(CubeLutParser.parse(duplicate).isFailure)
        val inverted =
            cubeText(2, header = "LUT_3D_SIZE 2\nDOMAIN_MIN 0.5 0 0\nDOMAIN_MAX 0.5 1 1")
        assertTrue(CubeLutParser.parse(inverted).isFailure)
        val invertedMax = cubeText(2, header = "LUT_3D_SIZE 2\nDOMAIN_MIN 0 0 0\nDOMAIN_MAX 0.5 -1 1")
        assertTrue(CubeLutParser.parse(invertedMax).isFailure)
    }

    @Test
    fun `cube toRgba8Bytes sanitizes non finite values and guards short data`() {
        val lut =
            CubeLut3D(
                title = "non-finite",
                size = 2,
                domainMin = floatArrayOf(0f, 0f, 0f),
                domainMax = floatArrayOf(1f, 1f, 1f),
                rgbData =
                    floatArrayOf(
                        Float.NaN,
                        -1f,
                        2f,
                        Float.POSITIVE_INFINITY,
                        0.5f,
                        Float.NEGATIVE_INFINITY,
                        1f,
                        0f,
                        0.5f,
                        0.25f,
                        0.75f,
                        1f,
                        0f,
                        0f,
                        0f,
                        1f,
                        1f,
                        1f,
                        0.5f,
                        0.5f,
                        0.5f,
                        0f,
                        1f,
                        0f,
                    ),
            )
        val bytes = lut.toRgba8Bytes()
        assertEquals(2 * 2 * 2 * 4, bytes.size)
        assertEquals(0, u(bytes[0])) // NaN -> 0
        assertEquals(0, u(bytes[1])) // -1 clamped to 0
        assertEquals(255, u(bytes[2])) // 2 clamped to 1
        assertEquals(255, u(bytes[3]))
        assertEquals(0, u(bytes[4])) // +Inf -> 0
        assertEquals(128, u(bytes[5]))
        assertEquals(0, u(bytes[6])) // -Inf -> 0
        assertFailsWith<IllegalArgumentException> {
            CubeLut3D("short", 2, floatArrayOf(0f), floatArrayOf(1f), floatArrayOf(0f, 1f, 0f)).toRgba8Bytes()
        }
    }

    // ===================== TimeFxBudgetPolicy (P1-14) =====================

    @Test
    fun `frame bytes saturates instead of wrapping negative`() {
        assertEquals(Long.MAX_VALUE, TimeFxBudgetPolicy.frameBytes(Int.MAX_VALUE, Int.MAX_VALUE))
        assertTrue(TimeFxBudgetPolicy.frameBytes(Int.MAX_VALUE, 2) > 0L)
        assertEquals(4L, TimeFxBudgetPolicy.frameBytes(0, 0))
        assertEquals(4L, TimeFxBudgetPolicy.frameBytes(-7, -9))
        assertEquals(480L * 270L * 4L, TimeFxBudgetPolicy.frameBytes(480, 270))
        // maxSlots stays sane on adversarial dimensions.
        assertTrue(
            TimeFxBudgetPolicy.maxSlots(HardwareTier.TIER_3, export = true, Int.MAX_VALUE, Int.MAX_VALUE) in 1..32,
        )
    }

    // ===================== Shader parity (P0-05..P0-14, P1-09, P1-11, P1-13) =====================

    @Test
    fun `surface blur uses a vogel disk with bilateral range weight`() {
        val shader = BlurAndGlowKernels.DIRECTIONAL_FRAG
        assertTrue(shader.contains("float ang = float(i) * 2.39996323;"))
        assertTrue(shader.contains("float rad = sqrt((float(i) + 0.5) / float(n));"))
        assertTrue(shader.contains("off = vec2(cos(ang), sin(ang)) * rad * uTexel * uRadius;"))
        assertTrue(shader.contains("vec2 sUv = clamp(vUv + off, 0.0, 1.0);"))
        assertTrue(shader.contains("float thr = max(uEdgeThreshold, 1e-4);"))
        assertTrue(shader.contains("float wRange = exp(-dot(diff, diff) / (2.0 * thr * thr));"))
        assertTrue(shader.contains("w = exp(-rad * rad * 2.0) * wRange;"))
        // SURFACE no longer shares the plain directional offset.
        assertEquals(1, Regex(Regex.escape("off = uDirection * uTexel * uRadius * t;")).findAll(shader).count())
    }

    @Test
    fun `box blur maps samples onto a unique 2d grid`() {
        val shader = BlurAndGlowKernels.DIRECTIONAL_FRAG
        assertTrue(shader.contains("int side = max(int(ceil(sqrt(float(n)))), 1);"))
        assertTrue(
            shader.contains(
                "float gx = (side > 1) ? (float(i % side) / max(float(side - 1), 1.0)) * 2.0 - 1.0 : 0.0;",
            ),
        )
        assertTrue(
            shader.contains(
                "float gy = (side > 1) ? (float(i / side) / max(float(side - 1), 1.0)) * 2.0 - 1.0 : 0.0;",
            ),
        )
        assertTrue(shader.contains("off = vec2(gx, gy) * uTexel * uRadius;"))
    }

    @Test
    fun `glow combine clamps every branch to its output alpha`() {
        val shader = BlurAndGlowKernels.GLOW_COMBINE_FRAG
        assertEquals(4, Regex(Regex.escape("premulOut = clamp(premulOut, 0.0, outA);")).findAll(shader).count())
        assertTrue(shader.contains("premulOut = clamp(premulOut, 0.0, base.a);"))
        assertTrue(shader.contains("clamp(premul(outRgb, outA).rgb, 0.0, outA)"))
        // The INNER branch is explicitly clamped too.
        assertTrue(shader.contains("base.rgb + glowRgb * uIntensity * glowA * base.a"))
    }

    @Test
    fun `curves suite applies the half texel inset lookup exactly once`() {
        val shader = ColorAndTimeKernels.COLOR_SUITE_FRAG
        assertTrue(shader.contains("float uR = (clamp(rgb.r, 0.0, 1.0) * 255.0 + 0.5) / 256.0;"))
        assertTrue(shader.contains("float uG = (clamp(rgb.g, 0.0, 1.0) * 255.0 + 0.5) / 256.0;"))
        assertTrue(shader.contains("float uB = (clamp(rgb.b, 0.0, 1.0) * 255.0 + 0.5) / 256.0;"))
        assertTrue(shader.contains("texture(uCurvesLut, vec2(uR, 0.5)).r"))
        assertTrue(shader.contains("texture(uCurvesLut, vec2(uG, 0.5)).g"))
        assertTrue(shader.contains("texture(uCurvesLut, vec2(uB, 0.5)).b"))
        // No second luma-ratio application of the same LUT.
        assertFalse(shader.contains("l1 / l0"))
    }

    @Test
    fun `layer shadow composites with porter duff and clamped taps`() {
        val shader = DistortAndStyleKernels.LAYER_STYLE_FRAG
        assertTrue(shader.contains("vec2 sdir = -vec2(cos(uAngle), sin(uAngle)) * uTexel * (w * 4.0 + 1.0);"))
        assertTrue(shader.contains("float shadowA = clamp(shadowSample * uColor.a, 0.0, 1.0);"))
        assertTrue(shader.contains("float outA = clamp(a + shadowA * (1.0 - a), 0.0, 1.0);"))
        assertTrue(shader.contains("vec3 premulOut = c.rgb * a + uColor.rgb * shadowA * (1.0 - a);"))
        assertTrue(shader.contains("fragColor = vec4(clamp(premulOut, 0.0, outA), outA);"))
        assertFalse(shader.contains("texture(uTexture, vUv - tx * 0.5)"))
    }

    @Test
    fun `halftone uses an ordered smoothstep and chromatic aberration is premul safe`() {
        val vectorify = DistortAndStyleKernels.VECTORIFY_FRAG
        assertTrue(vectorify.contains("float radius = clamp((1.0 - luma(rgb)) * 0.5, 0.0, 0.5);"))
        assertTrue(vectorify.contains("float dotv = 1.0 - smoothstep(max(radius - 0.05, 0.0), radius + 1e-4, d);"))
        assertFalse(vectorify.contains("smoothstep(radius, radius - 0.05, d)"))
        val optics = DistortAndStyleKernels.OPTICS_FRAG
        assertTrue(optics.contains("vec4 tapR = texture(uTexture, clamp(vUv + dir, 0.0, 1.0));"))
        assertTrue(optics.contains("float r = tapR.a > 1e-4 ? tapR.r / max(tapR.a, 1e-4) : 0.0;"))
        assertTrue(optics.contains("fragColor = vec4(vec3(r, g, b) * a, a);"))
    }

    @Test
    fun `optics guards atan and differentiates the anamorphic flare`() {
        val optics = DistortAndStyleKernels.OPTICS_FRAG
        assertTrue(optics.contains("float ang = r > 1e-5 ? atan(centered.y, centered.x) : 0.0;"))
        assertTrue(optics.contains("if (uMode == 1) tapUv = vUv + vec2(toLight.x, 0.0) * t;"))
        assertTrue(optics.contains("float gain = uMode == 1 ? max(uStrength, 0.0) : 1.0;"))
    }

    @Test
    fun `time fx strobe is visibly distinct while keeping step sec`() {
        val shader = ColorAndTimeKernels.TIME_FX_FRAG
        assertTrue(shader.contains("float stepSec ="))
        assertFalse(shader.contains("float step ="))
        assertTrue(shader.contains("fragColor = on ? cur : vec4(0.0, 0.0, 0.0, cur.a);"))
        assertTrue(shader.contains("uHistory[15]"))
        assertTrue(shader.contains("precision highp sampler2D;"))
    }

    @Test
    fun `copy background acrylic clamps frosted before premultiply`() {
        val shader = DistortAndStyleKernels.COPY_BACKGROUND_FRAG
        assertTrue(shader.contains("frosted = clamp(frosted, 0.0, 1.0);"))
        assertTrue(shader.indexOf("frosted = clamp(frosted, 0.0, 1.0);") < shader.indexOf("vec3 outRgb = mix(frosted"))
    }

    @Test
    fun `builtin recipes stay statically indexable with guarded resolution math`() {
        val recipes = BuiltinGlslRecipes.ALL
        assertEquals(10, recipes.size)
        assertEquals(10, recipes.map { it.id }.toSet().size, "recipe ids must be unique")
        assertTrue(recipes.all { it.license == "MIT" || it.license == "CC0-1.0" })
        for (recipe in recipes) {
            assertTrue(recipe.source.contains("uniform sampler2D uSource;"), "${recipe.id} declares uSource")
            assertTrue(recipe.source.contains("void main()"), "${recipe.id} has main()")
            // Dynamic sampler indexing is the Exynos/Mali compile trap.
            assertFalse(recipe.source.contains("uSource["), "${recipe.id} indexes the sampler array")
            // Every resolution divisor is guarded against zero.
            if (recipe.source.contains("uResolution")) {
                assertTrue(recipe.source.contains("max(uResolution"), "${recipe.id} guards uResolution")
            }
        }
    }
}
