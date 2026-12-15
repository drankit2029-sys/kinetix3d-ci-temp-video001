package com.kinetix3d.render.kernels

import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.HardwareTier
import com.kinetix3d.model.KinetixOperatorCatalog
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.model.TilingCapability
import com.kinetix3d.render.DagFxPassHandlers
import com.kinetix3d.render.plan.DagRenderPlanner
import com.kinetix3d.render.plan.DoDRect
import com.kinetix3d.render.plan.FboBudget
import com.kinetix3d.render.plan.RenderPassPlan
import kotlinx.collections.immutable.persistentMapOf
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FxModeParityTest {
    private val comp4k = CompSettings(width = 3840, height = 2160, fps = 60.0)
    private val tier3 =
        DeviceCapabilityProfile.tier2Default().copy(
            tier = HardwareTier.TIER_3,
            supportsRgba16f = true,
            glesMajor = 3,
            glesMinor = 2,
            safeVramBudgetMb = DeviceCapabilityProfile.TIER3_VRAM_BUDGET_MB,
            largeMemoryClassMb = 0,
        )

    private fun graphWith(
        schemaId: String,
        modeId: String? = null,
    ): NodeGraph {
        val base = NodeGraph.passthrough()
        val input = base.nodes.getValue(NodeSchemaIds.GROUP_INPUT)
        val output = base.nodes.getValue(NodeSchemaIds.GROUP_OUTPUT)
        val node =
            GraphNode(
                nodeId = "fx",
                schemaId = schemaId,
                modeId = modeId,
                inputs = persistentMapOf("clipSource" to NodeInput.FromNode(input.nodeId)),
            )
        return base.copy(
            nodes =
                base.nodes
                    .putting("fx", node)
                    .putting(
                        output.nodeId,
                        output.copy(inputs = persistentMapOf("clipSource" to NodeInput.FromNode("fx"))),
                    ),
        )
    }

    private fun assertNoBuiltinShadow(shader: String) {
        val builtins =
            listOf(
                "step",
                "mix",
                "clamp",
                "smoothstep",
                "dot",
                "length",
                "distance",
                "normalize",
                "sin",
                "cos",
                "tan",
                "refract",
                "reflect",
                "cross",
            )
        for (name in builtins) {
            val declaration = Regex("\\b(?:float|int|vec[234]|mat[234])\\s+$name\\s*[=;,)]")
            assertFalse(declaration.containsMatchIn(shader), "shader shadows built-in '$name()'")
        }
    }

    // ---- 1 ----
    @Test
    fun `glow enum ordinals and handler mappings cover all modes`() {
        assertEquals(
            listOf("OPTICAL_MIP", "OUTER_EDGE", "INNER", "SABER", "ANAMORPHIC_STREAK", "FILM_HALATION"),
            BlurAndGlowKernels.GlowMode.entries.map { it.name },
        )
        BlurAndGlowKernels.GlowMode.entries.forEachIndexed { index, mode -> assertEquals(index, mode.ordinal) }
        assertEquals(BlurAndGlowKernels.GlowMode.OPTICAL_MIP, DagFxPassHandlers.glowMode("optical_mip"))
        assertEquals(BlurAndGlowKernels.GlowMode.OUTER_EDGE, DagFxPassHandlers.glowMode("outer_edge"))
        assertEquals(BlurAndGlowKernels.GlowMode.INNER, DagFxPassHandlers.glowMode("inner"))
        assertEquals(BlurAndGlowKernels.GlowMode.SABER, DagFxPassHandlers.glowMode("saber"))
        assertEquals(BlurAndGlowKernels.GlowMode.ANAMORPHIC_STREAK, DagFxPassHandlers.glowMode("anamorphic_streak"))
        assertEquals(BlurAndGlowKernels.GlowMode.FILM_HALATION, DagFxPassHandlers.glowMode("film_halation"))
        assertEquals(BlurAndGlowKernels.GlowMode.OPTICAL_MIP, DagFxPassHandlers.glowMode(null))
        assertEquals(BlurAndGlowKernels.GlowMode.OPTICAL_MIP, DagFxPassHandlers.glowMode("not_a_mode"))
    }

    // ---- 2 ----
    @Test
    fun `glow catalog modes map one to one to handler modes`() {
        val schemaModes = KinetixOperatorCatalog.glow.modes.map { it.modeId }
        assertEquals(6, schemaModes.size)
        schemaModes.forEach { modeId ->
            assertEquals(
                BlurAndGlowKernels.GlowMode.valueOf(modeId.uppercase()),
                DagFxPassHandlers.glowMode(modeId),
                "mode $modeId",
            )
        }
        assertEquals(
            BlurAndGlowKernels.GlowMode.entries.toSet(),
            schemaModes.map { DagFxPassHandlers.glowMode(it) }.toSet(),
        )
    }

    // ---- 3 ----
    @Test
    fun `isMipPyramidPass is true for all glow modes and null fallback`() {
        val planner = DagRenderPlanner()
        val dod = DoDRect.full(1920, 1080)
        val modes = KinetixOperatorCatalog.glow.modes.map { it.modeId } + listOf<String?>(null)
        for (mode in modes) {
            val pass =
                RenderPassPlan(
                    nodeId = "glow",
                    schemaId = "kinetix.glow",
                    modeId = mode,
                    tiling = TilingCapability.LocalNeighborhood(0.25f),
                    outputDoD = dod,
                    requiredRoI = dod,
                    isBarrier = false,
                    usesUnderlyingComposite = false,
                )
            assertTrue(planner.isMipPyramidPass(pass), "glow mode $mode must use the mip pyramid")
        }
        val gaussianBlur =
            RenderPassPlan(
                nodeId = "blur",
                schemaId = "kinetix.blur",
                modeId = "gaussian",
                tiling = TilingCapability.LocalNeighborhood(0.5f),
                outputDoD = dod,
                requiredRoI = dod,
                isBarrier = false,
                usesUnderlyingComposite = false,
            )
        assertFalse(planner.isMipPyramidPass(gaussianBlur))
    }

    // ---- 4 ----
    @Test
    fun `all glow modes plan a single barrier tile with mip vram headroom`() {
        val planner = DagRenderPlanner()
        val budget = FboBudget.forProfile(tier3)
        val vramLimit = budget.budgetBytes(export = true) / 3L
        val fullFrame = 3840L * 2160L * budget.format.bytesPerPixel
        val expectedScale =
            sqrt(
                vramLimit.toDouble() / fullFrame.toDouble(),
            ).toFloat().coerceIn(DagRenderPlanner.MIN_INTERNAL_SCALE, 1f)
        val noMipScale =
            sqrt(budget.safeSinglePassBytes(export = true).toDouble() / fullFrame.toDouble())
                .toFloat()
                .coerceIn(DagRenderPlanner.MIN_INTERNAL_SCALE, 1f)
        assertTrue(expectedScale < noMipScale)
        for (mode in KinetixOperatorCatalog.glow.modes.map { it.modeId }) {
            val plan =
                planner.plan(
                    graphWith("kinetix.glow", mode),
                    comp4k,
                    previewScale = 1f,
                    profile = tier3,
                    export = true,
                )
            val pass = plan.passes.first { it.schemaId == "kinetix.glow" }
            assertTrue(planner.isMipPyramidPass(pass), "glow mode $mode must use the mip pyramid")
            assertEquals(1, plan.tiles.size, "glow mode $mode must render as one tile")
            assertEquals(expectedScale, plan.internalScale, 1e-5f, "glow mode $mode mip headroom")
        }
    }

    // ---- 5 ----
    @Test
    fun `glow shaders declare all six ES 300 branches without uTexel in combine`() {
        val extract = BlurAndGlowKernels.GLOW_EXTRACT_FRAG
        assertTrue(extract.startsWith("#version 300 es"))
        assertTrue(extract.contains("precision highp float;"))
        assertTrue(extract.contains("uniform int uMode;"))
        assertTrue(extract.contains("uniform vec2 uTexel;"))
        for (mode in 1..5) assertTrue(extract.contains("uMode == $mode"), "extract branch $mode")
        val combine = BlurAndGlowKernels.GLOW_COMBINE_FRAG
        assertTrue(combine.startsWith("#version 300 es"))
        assertTrue(combine.contains("precision highp float;"))
        assertTrue(combine.contains("uniform int uMode;"))
        for (mode in 1..5) assertTrue(combine.contains("uMode == $mode"), "combine branch $mode")
        assertFalse(combine.contains("uTexel"))
        assertNoBuiltinShadow(extract)
        assertNoBuiltinShadow(combine)
    }

    // ---- 6 ----
    @Test
    fun `copy background enum ordinals and handler mappings cover all modes`() {
        assertEquals(
            listOf("COPY_BACKGROUND", "LIQUID", "ACRYLIC", "LOUPE"),
            DistortAndStyleKernels.CopyBackgroundMode.entries.map { it.name },
        )
        DistortAndStyleKernels.CopyBackgroundMode.entries.forEachIndexed {
            index,
            mode,
            ->
            assertEquals(index, mode.ordinal)
        }
        assertEquals(
            DistortAndStyleKernels.CopyBackgroundMode.COPY_BACKGROUND,
            DagFxPassHandlers.copyBackgroundMode("copy_background"),
        )
        assertEquals(DistortAndStyleKernels.CopyBackgroundMode.LIQUID, DagFxPassHandlers.copyBackgroundMode("liquid"))
        assertEquals(DistortAndStyleKernels.CopyBackgroundMode.ACRYLIC, DagFxPassHandlers.copyBackgroundMode("acrylic"))
        assertEquals(DistortAndStyleKernels.CopyBackgroundMode.LOUPE, DagFxPassHandlers.copyBackgroundMode("loupe"))
        assertEquals(
            DistortAndStyleKernels.CopyBackgroundMode.COPY_BACKGROUND,
            DagFxPassHandlers.copyBackgroundMode(null),
        )
        assertEquals(
            DistortAndStyleKernels.CopyBackgroundMode.COPY_BACKGROUND,
            DagFxPassHandlers.copyBackgroundMode("not_a_mode"),
        )
    }

    // ---- 7 ----
    @Test
    fun `copy background catalog modes map one to one to handler modes`() {
        val schemaModes = KinetixOperatorCatalog.copyBackground.modes.map { it.modeId }
        assertEquals(4, schemaModes.size)
        schemaModes.forEach { modeId ->
            assertEquals(
                DistortAndStyleKernels.CopyBackgroundMode.valueOf(modeId.uppercase()),
                DagFxPassHandlers.copyBackgroundMode(modeId),
                "mode $modeId",
            )
        }
        assertEquals(
            DistortAndStyleKernels.CopyBackgroundMode.entries.toSet(),
            schemaModes.map { DagFxPassHandlers.copyBackgroundMode(it) }.toSet(),
        )
    }

    // ---- 8 ----
    @Test
    fun `copy background shader declares modes tile space and all four branches`() {
        val shader = DistortAndStyleKernels.COPY_BACKGROUND_FRAG
        assertTrue(shader.startsWith("#version 300 es"))
        assertTrue(shader.contains("precision highp float;"))
        assertTrue(shader.contains("uniform int uMode;"))
        assertTrue(shader.contains("uniform float uBlurRadiusPx;"))
        assertTrue(shader.contains("uniform vec2 uTileOffset;"))
        assertTrue(shader.contains("uniform vec2 uTileScale;"))
        assertTrue(shader.contains("vec2 compUv = uTileOffset + vUv * uTileScale;"))
        for (mode in 1..3) assertTrue(shader.contains("uMode == $mode"), "copy-background branch $mode")
        assertTrue(shader.contains("vec2 refractOffset"))
        assertFalse(shader.contains("vec2 refract ="))
        assertNoBuiltinShadow(shader)
    }

    // ---- 9 ----
    @Test
    fun `resolveCopyBackgroundBlurRadiusPx scales clamps and rejects non-finite`() {
        assertEquals(
            16.2f,
            DistortAndStyleKernels.resolveCopyBackgroundBlurRadiusPx(0.015f, 1080),
            1e-4f,
        )
        assertEquals(
            32.4f,
            DistortAndStyleKernels.resolveCopyBackgroundBlurRadiusPx(0.015f, 2160),
            1e-4f,
        )
        assertEquals(0f, DistortAndStyleKernels.resolveCopyBackgroundBlurRadiusPx(-1f, 1080))
        assertEquals(64f, DistortAndStyleKernels.resolveCopyBackgroundBlurRadiusPx(1f, 2160))
        assertEquals(0f, DistortAndStyleKernels.resolveCopyBackgroundBlurRadiusPx(Float.NaN, 1080))
        assertEquals(0f, DistortAndStyleKernels.resolveCopyBackgroundBlurRadiusPx(Float.POSITIVE_INFINITY, 1080))
        assertEquals(0f, DistortAndStyleKernels.resolveCopyBackgroundBlurRadiusPx(Float.NEGATIVE_INFINITY, 1080))
    }

    // ---- 10 ----
    @Test
    fun `vectorify shader declares smooth radius and stylize bilateral branch`() {
        val shader = DistortAndStyleKernels.VECTORIFY_FRAG
        assertTrue(shader.contains("uniform float uSmoothRadius;"))
        assertTrue(shader.contains("uMode == 5 && uSmoothRadius > 0.001"))
        assertTrue(shader.contains("exp(-dot(diff, diff) * 18.0)"))
        // The bilateral pre-smooth runs before Oklab quantization and only in stylize.
        assertTrue(shader.indexOf("uMode == 5 && uSmoothRadius") < shader.indexOf("linearToOklab(srgbToLinear(rgb))"))
    }

    // ---- 11 ----
    @Test
    fun `resolveVectorifySmoothRadiusPx scales clamps and rejects non-finite`() {
        assertEquals(0.004f, DistortAndStyleKernels.DEFAULT_VECTORIFY_SMOOTH_RADIUS)
        assertEquals(0.03f, DistortAndStyleKernels.MAX_VECTORIFY_SMOOTH_RADIUS)
        assertEquals(4.32f, DistortAndStyleKernels.resolveVectorifySmoothRadiusPx(0.004f, 1080), 1e-4f)
        assertEquals(21.6f, DistortAndStyleKernels.resolveVectorifySmoothRadiusPx(0.01f, 2160), 1e-4f)
        assertEquals(0f, DistortAndStyleKernels.resolveVectorifySmoothRadiusPx(-1f, 1080))
        assertEquals(64.8f, DistortAndStyleKernels.resolveVectorifySmoothRadiusPx(0.05f, 2160), 1e-4f)
        assertEquals(0f, DistortAndStyleKernels.resolveVectorifySmoothRadiusPx(Float.NaN, 1080))
        assertEquals(0f, DistortAndStyleKernels.resolveVectorifySmoothRadiusPx(Float.POSITIVE_INFINITY, 1080))
        assertEquals(0f, DistortAndStyleKernels.resolveVectorifySmoothRadiusPx(Float.NEGATIVE_INFINITY, 1080))
    }

    // ---- 12 ----
    @Test
    fun `glow combine equations are distinct per mode`() {
        val combine = BlurAndGlowKernels.GLOW_COMBINE_FRAG
        val modeTokens =
            listOf(
                "base.rgb * (1.0 - 0.35 * base.a * glowA)",
                "glowRgb * uIntensity * glowA * base.a",
                "clamp(glowA * 1.5, 0.0, 0.85)",
                "vec3(0.85, 0.95, 1.15)",
                "vec3(1.0, 0.32, 0.08)",
            )
        modeTokens.forEach { token -> assertTrue(combine.contains(token), "missing combine equation: $token") }
        assertEquals(modeTokens.size, modeTokens.toSet().size)
        // Alpha-expanding modes accumulate in premultiplied space instead of double-attenuating.
        val premulAccumulations = Regex("fragColor = vec4\\(premulOut, outA\\);").findAll(combine).count()
        assertTrue(
            premulAccumulations >= 4,
            "expected >= 4 premultiplied alpha-expanding modes, got $premulAccumulations",
        )
    }

    // ---- 13 ----
    @Test
    fun `acrylic branch uses apron safe Gaussian stride saturation and grain`() {
        val shader = DistortAndStyleKernels.COPY_BACKGROUND_FRAG
        assertTrue(shader.contains("uBlurRadiusPx * 0.5"))
        assertTrue(
            shader.contains(
                "exp(-dot(vec2(float(i), float(j)), vec2(float(i), float(j))) * 0.25)",
            ),
        )
        assertTrue(shader.contains("mix(vec3(gray), frosted, 1.15)"))
        assertTrue(shader.contains("grain * 0.035"))
        assertTrue(shader.contains("vec3(0.08 + uTint * 0.5)"))
    }

    // ---- 14 ----
    @Test
    fun `loupe branch magnifies through composition space and maps back to tile uv`() {
        val shader = DistortAndStyleKernels.COPY_BACKGROUND_FRAG
        assertTrue(shader.contains("float zoom = 1.0 + clamp(uBlurRadius * 25.0 + 0.5, 0.25, 2.5);"))
        assertTrue(shader.contains("vec2 zoomedCompUv = centered / zoom * (1.0 - 0.08 * r2) + 0.5;"))
        assertTrue(shader.contains("vec2 safeScale = max(uTileScale, vec2(1e-5));"))
        assertTrue(
            shader.contains(
                "vec2 sampleUv = clamp((zoomedCompUv - uTileOffset) / safeScale, 0.0, 1.0);",
            ),
        )
    }

    // ---- 15 ----
    @Test
    fun `planner promotes loupe to a barrier tile but keeps other copy modes local`() {
        val planner = DagRenderPlanner()
        val modes = KinetixOperatorCatalog.copyBackground.modes.map { it.modeId }
        assertEquals(4, modes.size)
        for (mode in modes) {
            val plan =
                planner.plan(
                    graphWith("kinetix.copy-background", mode),
                    comp4k,
                    previewScale = 1f,
                    profile = tier3,
                    export = true,
                )
            val pass = plan.passes.first { it.schemaId == "kinetix.copy-background" }
            assertTrue(pass.tiling is TilingCapability.LocalNeighborhood, "mode $mode tiling")
            if (mode == "loupe") {
                assertTrue(pass.isBarrier, "loupe must be a barrier pass")
                assertEquals(1, plan.tiles.size, "loupe must render as a single full-frame tile")
            } else {
                assertFalse(pass.isBarrier, "mode $mode must remain a local-neighborhood pass")
            }
        }
    }
}
