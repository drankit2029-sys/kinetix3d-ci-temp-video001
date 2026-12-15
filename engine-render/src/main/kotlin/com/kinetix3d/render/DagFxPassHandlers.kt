/*
 * Kinetix3D Studio — engine-render
 * Phase 2 DAG executor: walks the planner order, dispatches each pass through
 * [NodePassRegistry] to the ColorSuite/Blur/... kernels via the FBO pool, and
 * blits each tile to the window.
 */

package com.kinetix3d.render

import android.opengl.GLES20
import android.opengl.GLES30
import android.util.Log
import com.kinetix3d.evaluator.FollowPathEvaluator
import com.kinetix3d.evaluator.PolygonEvaluator
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.GpuCodecQuirks
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.PolygonShape
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.model.TransformEdgeMode
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.render.glsl.GlslError
import com.kinetix3d.render.glsl.LiveGlslSandboxKernel
import com.kinetix3d.render.kernels.BlurAndGlowKernels
import com.kinetix3d.render.kernels.ColorAndTimeKernels
import com.kinetix3d.render.kernels.DistortAndStyleKernels
import com.kinetix3d.render.kernels.Particles2DKernel
import com.kinetix3d.render.plan.RenderPlan
import com.kinetix3d.render.plan.TilePlan
import com.kinetix3d.render.sim.Particles3DConfig
import com.kinetix3d.render.sim.Particles3DKernel
import com.kinetix3d.render.sim.Particles3DSolver
import com.kinetix3d.render.stage3d.AlphaOverCompositePass
import com.kinetix3d.render.stage3d.Camera3DController
import com.kinetix3d.render.stage3d.CompositeQuad
import com.kinetix3d.render.stage3d.Stage3DEngine
import com.kinetix3d.render.stage3d.Stage3DTransparencyMode
import com.kinetix3d.render.stage3d.WboitPass
import com.kinetix3d.render.text.Text2DKernel
import kotlin.math.abs

internal class DagFxPassHandlers(
    private val pool: ReferenceCountedFboPool,
    private val kernelInit: OptionalKernelInitTracker,
    private val blurAndGlow: BlurAndGlowKernels,
    private val distortAndStyle: DistortAndStyleKernels,
    private val colorAndTime: ColorAndTimeKernels,
    private val warp: WarpKernel,
    private val glitch: GlitchKernel,
    private val adoptOutput: (NodePassContext, ReferenceCountedFboPool.Handle) -> Unit,
    private val skip: (NodePassContext) -> Boolean,
    private val checkGl: (String) -> Unit,
) {
    internal fun execColorSuite(ctx: NodePassContext): Boolean {
        if (kernelInit.isFailed("colorAndTime")) return skip(ctx)
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        colorAndTime.renderColorSuite(
            inputTexture = ctx.currentTexture,
            outputFramebuffer = out.framebufferId,
            width = ctx.roiWidth,
            height = ctx.roiHeight,
            contrast = ctx.param(ctx.pass.nodeId, "contrast", 1f),
            saturation = ctx.param(ctx.pass.nodeId, "saturation", 1f),
            temperature = ctx.param(ctx.pass.nodeId, "temperature", 0f),
            exposure = ctx.param(ctx.pass.nodeId, "exposure", 0f),
            mode = colorSuiteMode(ctx.pass.modeId),
            shadowColorR = ctx.param(ctx.pass.nodeId, "shadowColor.r", 0f),
            shadowColorG = ctx.param(ctx.pass.nodeId, "shadowColor.g", 0f),
            shadowColorB = ctx.param(ctx.pass.nodeId, "shadowColor.b", 0f),
            shadowColorA = ctx.param(ctx.pass.nodeId, "shadowColor.a", 1f),
            highlightColorR = ctx.param(ctx.pass.nodeId, "highlightColor.r", 1f),
            highlightColorG = ctx.param(ctx.pass.nodeId, "highlightColor.g", 1f),
            highlightColorB = ctx.param(ctx.pass.nodeId, "highlightColor.b", 1f),
            highlightColorA = ctx.param(ctx.pass.nodeId, "highlightColor.a", 1f),
            tint = ctx.param(ctx.pass.nodeId, "tint", 0f),
            liftR = ctx.param(ctx.pass.nodeId, "lift.r", 0f),
            liftG = ctx.param(ctx.pass.nodeId, "lift.g", 0f),
            liftB = ctx.param(ctx.pass.nodeId, "lift.b", 0f),
            liftA = ctx.param(ctx.pass.nodeId, "lift.a", 1f),
            gammaR = ctx.param(ctx.pass.nodeId, "gamma.r", 0.5f),
            gammaG = ctx.param(ctx.pass.nodeId, "gamma.g", 0.5f),
            gammaB = ctx.param(ctx.pass.nodeId, "gamma.b", 0.5f),
            gammaA = ctx.param(ctx.pass.nodeId, "gamma.a", 1f),
            gainR = ctx.param(ctx.pass.nodeId, "gain.r", 1f),
            gainG = ctx.param(ctx.pass.nodeId, "gain.g", 1f),
            gainB = ctx.param(ctx.pass.nodeId, "gain.b", 1f),
            gainA = ctx.param(ctx.pass.nodeId, "gain.a", 1f),
            offset = ctx.param(ctx.pass.nodeId, "offset", 0f),
            lutPreset = ctx.param(ctx.pass.nodeId, "lutPreset", 0f).toInt().coerceIn(0, 6),
            lutIntensity = ctx.param(ctx.pass.nodeId, "lutIntensity", 1f),
            curveShadows = ctx.param(ctx.pass.nodeId, "curveShadows", 0.25f),
            curveMidtones = ctx.param(ctx.pass.nodeId, "curveMidtones", 0.5f),
            curveHighlights = ctx.param(ctx.pass.nodeId, "curveHighlights", 0.75f),
            hueShift = ctx.param(ctx.pass.nodeId, "hueShift", 0f),
            lumaShift = ctx.param(ctx.pass.nodeId, "lumaShift", 0f),
            lutCubeText =
                (
                    ctx.graph.nodes[ctx.pass.nodeId]
                        ?.inputs
                        ?.get("lutCubeData") as? NodeInput.Literal
                )?.value,
        )
        adoptOutput(ctx, out)
        checkGl("color-suite")
        return true
    }

    internal fun execTiles(ctx: NodePassContext): Boolean {
        if (kernelInit.isFailed("distortAndStyle")) return skip(ctx)
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        distortAndStyle.renderTiles(
            inputTexture = ctx.currentTexture,
            outputFramebuffer = out.framebufferId,
            width = ctx.roiWidth,
            height = ctx.roiHeight,
            gridX = ctx.param(ctx.pass.nodeId, "gridX", 3f),
            gridY = ctx.param(ctx.pass.nodeId, "gridY", 3f),
            angleDegrees = ctx.param(ctx.pass.nodeId, "angle", 0f),
            offsetVertically = ctx.param(ctx.pass.nodeId, "offsetVertically", 0f) >= 0.5f,
            phase = ctx.param(ctx.pass.nodeId, "phase", 0f),
            mode = tileMode(ctx.pass.modeId),
        )
        adoptOutput(ctx, out)
        checkGl("tiles")
        return true
    }

    internal fun execBlur(ctx: NodePassContext): Boolean {
        if (kernelInit.isFailed("blurAndGlow")) return skip(ctx)
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        val radiusPx = ctx.param(ctx.pass.nodeId, "radius", 0.02f) * ctx.viewportHeight
        val quality = ctx.param(ctx.pass.nodeId, "quality", 2f).toInt().coerceIn(1, 4)
        val edgeThreshold = ctx.param(ctx.pass.nodeId, "edgeThreshold", 0.1f).coerceIn(0.001f, 1f)
        val ok =
            when (ctx.pass.modeId ?: "gaussian") {
                "kawase" -> {
                    blurAndGlow.renderKawase(
                        inputTexture = ctx.currentTexture,
                        outputFramebuffer = out.framebufferId,
                        pool = pool,
                        width = ctx.roiWidth,
                        height = ctx.roiHeight,
                        radiusPx = radiusPx,
                        mipLevels = ctx.param(ctx.pass.nodeId, "mipLevels", 4f).toInt().coerceIn(1, 6),
                    )
                }

                "bokeh_dof" -> {
                    blurAndGlow.renderBokeh(
                        inputTexture = ctx.currentTexture,
                        outputFramebuffer = out.framebufferId,
                        width = ctx.roiWidth,
                        height = ctx.roiHeight,
                        radiusPx = radiusPx,
                        apertureBlades = ctx.param(ctx.pass.nodeId, "apertureBlades", 6f).toInt().coerceIn(5, 8),
                        export = ctx.export,
                    )
                    true
                }

                "directional_motion" -> {
                    blurAndGlow.renderDirectional(
                        inputTexture = ctx.currentTexture,
                        outputFramebuffer = out.framebufferId,
                        width = ctx.roiWidth,
                        height = ctx.roiHeight,
                        radiusPx = radiusPx,
                        angleDegrees = ctx.param(ctx.pass.nodeId, "angle", 0f),
                        mode = BlurAndGlowKernels.BlurMode.DIRECTIONAL,
                        quality = quality,
                    )
                    true
                }

                "radial_zoom" -> {
                    blurAndGlow.renderRadial(
                        inputTexture = ctx.currentTexture,
                        outputFramebuffer = out.framebufferId,
                        width = ctx.roiWidth,
                        height = ctx.roiHeight,
                        radiusPx = radiusPx,
                        mode = BlurAndGlowKernels.BlurMode.ZOOM,
                        quality = quality,
                    )
                    true
                }

                "radial_spin" -> {
                    blurAndGlow.renderRadial(
                        inputTexture = ctx.currentTexture,
                        outputFramebuffer = out.framebufferId,
                        width = ctx.roiWidth,
                        height = ctx.roiHeight,
                        radiusPx = radiusPx,
                        mode = BlurAndGlowKernels.BlurMode.RADIAL,
                        quality = quality,
                    )
                    true
                }

                "surface_bilateral" -> {
                    blurAndGlow.renderSurface(
                        inputTexture = ctx.currentTexture,
                        outputFramebuffer = out.framebufferId,
                        width = ctx.roiWidth,
                        height = ctx.roiHeight,
                        radiusPx = radiusPx,
                        edgeThreshold = edgeThreshold,
                        quality = quality,
                    )
                    true
                }

                "box" -> {
                    blurAndGlow.renderDirectional(
                        inputTexture = ctx.currentTexture,
                        outputFramebuffer = out.framebufferId,
                        width = ctx.roiWidth,
                        height = ctx.roiHeight,
                        radiusPx = radiusPx,
                        angleDegrees = 0f,
                        mode = BlurAndGlowKernels.BlurMode.BOX,
                        quality = quality,
                    )
                    true
                }

                else -> {
                    // gaussian -> true separable 2-pass (H then V) via the directional kernel.
                    val mid = pool.acquire(ctx.roiWidth, ctx.roiHeight)
                    if (mid == null) {
                        false
                    } else {
                        try {
                            blurAndGlow.renderDirectional(
                                inputTexture = ctx.currentTexture,
                                outputFramebuffer = mid.framebufferId,
                                width = ctx.roiWidth,
                                height = ctx.roiHeight,
                                radiusPx = radiusPx,
                                angleDegrees = 0f,
                                mode = BlurAndGlowKernels.BlurMode.DIRECTIONAL,
                                quality = quality,
                            )
                            blurAndGlow.renderDirectional(
                                inputTexture = mid.textureId,
                                outputFramebuffer = out.framebufferId,
                                width = ctx.roiWidth,
                                height = ctx.roiHeight,
                                radiusPx = radiusPx,
                                angleDegrees = 90f,
                                mode = BlurAndGlowKernels.BlurMode.DIRECTIONAL,
                                quality = quality,
                            )
                            true
                        } finally {
                            pool.release(mid)
                        }
                    }
                }
            }
        if (!ok) {
            pool.release(out)
            return false
        }
        adoptOutput(ctx, out)
        checkGl("blur")
        return true
    }

    internal fun execGlow(ctx: NodePassContext): Boolean {
        if (kernelInit.isFailed("blurAndGlow")) return skip(ctx)
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        val ok =
            blurAndGlow.renderGlow(
                inputTexture = ctx.currentTexture,
                outputFramebuffer = out.framebufferId,
                pool = pool,
                width = ctx.roiWidth,
                height = ctx.roiHeight,
                threshold = ctx.param(ctx.pass.nodeId, "threshold", 0.8f),
                intensity = ctx.param(ctx.pass.nodeId, "intensity", 1f),
                radiusPx = ctx.param(ctx.pass.nodeId, "radius", 0.03f) * ctx.viewportHeight,
                mipLevels = ctx.param(ctx.pass.nodeId, "mipLevels", 6f).toInt().coerceIn(1, 6),
                tintR = ctx.param(ctx.pass.nodeId, "tint.r", 1f),
                tintG = ctx.param(ctx.pass.nodeId, "tint.g", 1f),
                tintB = ctx.param(ctx.pass.nodeId, "tint.b", 1f),
                tintA = ctx.param(ctx.pass.nodeId, "tint.a", 1f),
                mode = glowMode(ctx.pass.modeId),
            )
        if (!ok) {
            pool.release(out)
            return false
        }
        adoptOutput(ctx, out)
        checkGl("glow")
        return true
    }

    internal fun execWarp(ctx: NodePassContext): Boolean {
        if (kernelInit.isFailed("warp")) return skip(ctx)
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        warp.render(
            inputTexture = ctx.currentTexture,
            outputFramebuffer = out.framebufferId,
            width = ctx.roiWidth,
            height = ctx.roiHeight,
            amplitude = ctx.param(ctx.pass.nodeId, "amplitude", 0.02f),
            frequency = ctx.param(ctx.pass.nodeId, "frequency", 4f),
            seed = ctx.param(ctx.pass.nodeId, "seed", 0f),
            timeSeconds = ctx.ptsUs / 1_000_000f,
            mode =
                modeIndex(
                    ctx.pass.modeId,
                    "turbulent",
                    "displace_map",
                    "wave",
                    "swirl",
                    "bulge",
                    "bezier_mesh",
                    "liquify",
                ),
        )
        adoptOutput(ctx, out)
        checkGl("warp")
        return true
    }

    internal fun execGlitch(ctx: NodePassContext): Boolean {
        if (kernelInit.isFailed("glitch")) return skip(ctx)
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        if (ctx.pass.modeId == "datamosh") {
            // Phase 5B datamosh backed by ColorAndTimeKernels
            colorAndTime.renderDatamosh(
                inputTexture = ctx.currentTexture,
                outputFramebuffer = out.framebufferId,
                width = ctx.roiWidth,
                height = ctx.roiHeight,
                intensity = ctx.param(ctx.pass.nodeId, "intensity", 0.5f),
                seed = ctx.param(ctx.pass.nodeId, "seed", 0f),
            )
        } else {
            glitch.render(
                inputTexture = ctx.currentTexture,
                outputFramebuffer = out.framebufferId,
                width = ctx.roiWidth,
                height = ctx.roiHeight,
                intensity = ctx.param(ctx.pass.nodeId, "intensity", 0.5f),
                seed = ctx.param(ctx.pass.nodeId, "seed", 0f),
                blockSize = ctx.param(ctx.pass.nodeId, "blockSize", 0.015f),
                timeSeconds = ctx.ptsUs / 1_000_000f,
                mode =
                    modeIndex(
                        ctx.pass.modeId,
                        "rgb_split",
                        "block",
                        "scanline",
                        "datamosh",
                        "pixel_sort",
                        "vhs_crt",
                        "wave_slice_tear",
                    ),
            )
        }
        adoptOutput(ctx, out)
        checkGl("glitch")
        return true
    }

    internal fun execVectorify(ctx: NodePassContext): Boolean {
        if (kernelInit.isFailed("distortAndStyle")) return skip(ctx)
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        val smoothRadiusPx =
            DistortAndStyleKernels.resolveVectorifySmoothRadiusPx(
                rawSmoothRadius =
                    ctx.param(
                        ctx.pass.nodeId,
                        "smoothRadius",
                        DistortAndStyleKernels.DEFAULT_VECTORIFY_SMOOTH_RADIUS,
                    ),
                viewportHeight = ctx.viewportHeight,
            )
        distortAndStyle.renderVectorify(
            inputTexture = ctx.currentTexture,
            outputFramebuffer = out.framebufferId,
            width = ctx.roiWidth,
            height = ctx.roiHeight,
            levels = ctx.param(ctx.pass.nodeId, "levels", 6f).toInt().coerceIn(2, 32),
            mode = vectorifyMode(ctx.pass.modeId),
            edgeThreshold = ctx.param(ctx.pass.nodeId, "edgeThreshold", 0.2f),
            dotScale = ctx.param(ctx.pass.nodeId, "dotScale", 0.01f),
            smoothRadiusPx = smoothRadiusPx,
        )
        adoptOutput(ctx, out)
        checkGl("vectorify")
        return true
    }

    internal fun execKeyer(ctx: NodePassContext): Boolean {
        if (kernelInit.isFailed("colorAndTime")) return skip(ctx)
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        val mattePath =
            (
                ctx.graph.nodes[ctx.pass.nodeId]
                    ?.inputs
                    ?.get("mattePath") as? NodeInput.Literal
            )?.value
        val matteTex = colorAndTime.resolveMatteTexture(mattePath)
        colorAndTime.renderKeyer(
            inputTexture = ctx.currentTexture,
            outputFramebuffer = out.framebufferId,
            width = ctx.roiWidth,
            height = ctx.roiHeight,
            keyColorR = ctx.param(ctx.pass.nodeId, "keyColor.r", 0f),
            keyColorG = ctx.param(ctx.pass.nodeId, "keyColor.g", 1f),
            keyColorB = ctx.param(ctx.pass.nodeId, "keyColor.b", 0f),
            keyColorA = ctx.param(ctx.pass.nodeId, "keyColor.a", 1f),
            tolerance = ctx.param(ctx.pass.nodeId, "tolerance", 0.1f),
            softness = ctx.param(ctx.pass.nodeId, "softness", 0.05f),
            despill = ctx.param(ctx.pass.nodeId, "despill", 0.5f),
            choke = ctx.param(ctx.pass.nodeId, "choke", 0f),
            mode = keyerMode(ctx.pass.modeId),
            matteView = ctx.param(ctx.pass.nodeId, "matteView", 0f).toInt().coerceIn(0, 2),
            matteTextureId = matteTex,
        )
        adoptOutput(ctx, out)
        checkGl("keyer")
        return true
    }

    internal fun execOscillate(ctx: NodePassContext): Boolean {
        if (kernelInit.isFailed("distortAndStyle")) return skip(ctx)
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        distortAndStyle.renderOscillate(
            inputTexture = ctx.currentTexture,
            outputFramebuffer = out.framebufferId,
            width = ctx.roiWidth,
            height = ctx.roiHeight,
            amplitude = ctx.param(ctx.pass.nodeId, "amplitude", 0.01f),
            frequency = ctx.param(ctx.pass.nodeId, "frequency", 2f),
            seed = ctx.param(ctx.pass.nodeId, "seed", 0f),
            timeSeconds = ctx.ptsUs / 1_000_000f,
            mode = oscillateMode(ctx.pass.modeId),
            axisLock = ctx.param(ctx.pass.nodeId, "axisLock", 0f).toInt().coerceIn(0, 3),
        )
        adoptOutput(ctx, out)
        checkGl("oscillate")
        return true
    }

    internal fun execOptics(ctx: NodePassContext): Boolean {
        if (kernelInit.isFailed("distortAndStyle")) return skip(ctx)
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        distortAndStyle.renderOptics(
            inputTexture = ctx.currentTexture,
            outputFramebuffer = out.framebufferId,
            width = ctx.roiWidth,
            height = ctx.roiHeight,
            strength = ctx.param(ctx.pass.nodeId, "strength", 0.25f),
            length = ctx.param(ctx.pass.nodeId, "length", 0.06f),
            threshold = ctx.param(ctx.pass.nodeId, "threshold", 0.9f),
            tintR = ctx.param(ctx.pass.nodeId, "tint.r", 1f),
            tintG = ctx.param(ctx.pass.nodeId, "tint.g", 0.9f),
            tintB = ctx.param(ctx.pass.nodeId, "tint.b", 0.7f),
            lightOriginX = ctx.param(ctx.pass.nodeId, "lightOrigin", 0.5f),
            lightOriginY = ctx.paramY(ctx.pass.nodeId, "lightOrigin", 0.5f),
            mode = opticsMode(ctx.pass.modeId),
        )
        adoptOutput(ctx, out)
        checkGl("optics")
        return true
    }

    internal fun execLayerStyle(ctx: NodePassContext): Boolean {
        if (kernelInit.isFailed("distortAndStyle")) return skip(ctx)
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        distortAndStyle.renderLayerStyle(
            inputTexture = ctx.currentTexture,
            outputFramebuffer = out.framebufferId,
            width = ctx.roiWidth,
            height = ctx.roiHeight,
            widthPx = ctx.param(ctx.pass.nodeId, "width", 0.004f) * ctx.viewportHeight,
            softness = ctx.param(ctx.pass.nodeId, "softness", 0.002f) * ctx.viewportHeight,
            colorR = ctx.param(ctx.pass.nodeId, "color.r", 0f),
            colorG = ctx.param(ctx.pass.nodeId, "color.g", 0f),
            colorB = ctx.param(ctx.pass.nodeId, "color.b", 0f),
            colorA = ctx.param(ctx.pass.nodeId, "color.a", 1f),
            dashOffset = ctx.param(ctx.pass.nodeId, "dashOffset", 0f),
            angleDegrees = ctx.param(ctx.pass.nodeId, "angle", 45f),
            mode = layerStyleMode(ctx.pass.modeId),
        )
        adoptOutput(ctx, out)
        checkGl("layer-style")
        return true
    }

    internal fun execCornerPin(ctx: NodePassContext): Boolean {
        if (kernelInit.isFailed("distortAndStyle")) return skip(ctx)
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        val aspect = ctx.viewportHeight.toFloat() / ctx.viewportWidth
        val corners =
            floatArrayOf(
                0f + ctx.param(ctx.pass.nodeId, "topLeft", 0f) * aspect,
                0f + ctx.paramY(ctx.pass.nodeId, "topLeft", 0f),
                1f + ctx.param(ctx.pass.nodeId, "topRight", 0f) * aspect,
                0f + ctx.paramY(ctx.pass.nodeId, "topRight", 0f),
                1f + ctx.param(ctx.pass.nodeId, "bottomRight", 0f) * aspect,
                1f + ctx.paramY(ctx.pass.nodeId, "bottomRight", 0f),
                0f + ctx.param(ctx.pass.nodeId, "bottomLeft", 0f) * aspect,
                1f + ctx.paramY(ctx.pass.nodeId, "bottomLeft", 0f),
            )
        val cornerMode = cornerPinMode(ctx.pass.modeId)
        val inverse =
            when (cornerMode) {
                DistortAndStyleKernels.CornerPinMode.PAGE_PEEL,
                DistortAndStyleKernels.CornerPinMode.ISOMETRIC,
                -> IDENTITY_MAT3

                else -> Homography.inverseFromUnitSquare(corners) ?: IDENTITY_MAT3
            }
        distortAndStyle.renderCornerPin(
            inputTexture = ctx.currentTexture,
            outputFramebuffer = out.framebufferId,
            width = ctx.roiWidth,
            height = ctx.roiHeight,
            inverseMatrix3x3 = inverse,
            mode = cornerMode,
            perspective = ctx.param(ctx.pass.nodeId, "perspective", 0f),
            foldAngleDegrees = ctx.param(ctx.pass.nodeId, "foldAngle", 0f),
            foldProgress = ctx.param(ctx.pass.nodeId, "foldProgress", 0f),
        )
        adoptOutput(ctx, out)
        checkGl("corner-pin")
        return true
    }

    internal fun execCopyBackground(ctx: NodePassContext): Boolean {
        if (kernelInit.isFailed("distortAndStyle")) return skip(ctx)
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        val rawBlur =
            ctx.param(
                ctx.pass.nodeId,
                "blurRadius",
                DistortAndStyleKernels.DEFAULT_COPY_BACKGROUND_BLUR_RADIUS,
            )
        val blurRadiusPx = DistortAndStyleKernels.resolveCopyBackgroundBlurRadiusPx(rawBlur, ctx.viewportHeight)
        distortAndStyle.renderCopyBackground(
            currentTexture = ctx.currentTexture,
            underlyingCompositeTextureId = ctx.underlyingCompositeTextureId,
            outputFramebuffer = out.framebufferId,
            width = ctx.roiWidth,
            height = ctx.roiHeight,
            blurRadius = rawBlur,
            tint = ctx.param(ctx.pass.nodeId, "tint", 0f),
            mode = copyBackgroundMode(ctx.pass.modeId),
            ior = ctx.param(ctx.pass.nodeId, "ior", 1.15f),
            fresnel = ctx.param(ctx.pass.nodeId, "fresnel", 0.35f),
            blurRadiusPx = blurRadiusPx,
            tileOffsetX = ctx.offsetX,
            tileOffsetY = ctx.offsetY,
            tileScaleX = if (ctx.scaleX > 0f) ctx.scaleX else 1f,
            tileScaleY = if (ctx.scaleY > 0f) ctx.scaleY else 1f,
        )
        adoptOutput(ctx, out)
        checkGl("copy-background")
        return true
    }

    internal fun execTimeFx(ctx: NodePassContext): Boolean {
        if (kernelInit.isFailed("colorAndTime")) return skip(ctx)
        val out = pool.acquire(ctx.roiWidth, ctx.roiHeight) ?: return false
        val tfMode = ctx.pass.modeId ?: "echo"
        if (tfMode == "datamosh") {
            // Legacy compatibility shim: datamosh is canonically owned by kinetix.glitch
            // in the catalog; old kinetix.time-fx documents keep rendering through the
            // same kernel with bounded parameters.
            val (intensity, seed) = resolveLegacyDatamoshParams(ctx)
            colorAndTime.renderDatamosh(
                inputTexture = ctx.currentTexture,
                outputFramebuffer = out.framebufferId,
                width = ctx.roiWidth,
                height = ctx.roiHeight,
                intensity = intensity,
                seed = seed,
            )
        } else {
            colorAndTime.renderTimeFx(
                inputTexture = ctx.currentTexture,
                outputFramebuffer = out.framebufferId,
                width = ctx.roiWidth,
                height = ctx.roiHeight,
                mode = timeFxMode(tfMode),
                shutterAngle = ctx.param(ctx.pass.nodeId, "shutterAngle", 180f),
                stepSeconds = ctx.param(ctx.pass.nodeId, "stepSeconds", 0.1f),
                echoCount = ctx.param(ctx.pass.nodeId, "echoCount", 3f).toInt().coerceIn(1, 32),
                timeSeconds = ctx.ptsUs / 1_000_000f,
                tier = ctx.profile.tier,
            )
        }
        adoptOutput(ctx, out)
        checkGl("time-fx")
        return true
    }

    internal fun modeIndex(
        modeId: String?,
        vararg modes: String,
    ): Int = modes.indexOf(modeId).coerceAtLeast(0)

    internal fun colorSuiteMode(modeId: String?): ColorAndTimeKernels.ColorSuiteMode =
        when (modeId) {
            "cdl" -> ColorAndTimeKernels.ColorSuiteMode.CDL
            "curves" -> ColorAndTimeKernels.ColorSuiteMode.CURVES
            "lut" -> ColorAndTimeKernels.ColorSuiteMode.LUT
            "hsl" -> ColorAndTimeKernels.ColorSuiteMode.HSL
            "duotone" -> ColorAndTimeKernels.ColorSuiteMode.DUOTONE
            else -> ColorAndTimeKernels.ColorSuiteMode.CDL
        }

    internal fun keyerMode(modeId: String?): ColorAndTimeKernels.KeyerMode =
        when (modeId) {
            "chroma" -> ColorAndTimeKernels.KeyerMode.CHROMA
            "polyhedral" -> ColorAndTimeKernels.KeyerMode.POLYHEDRAL
            "luma" -> ColorAndTimeKernels.KeyerMode.LUMA
            "difference" -> ColorAndTimeKernels.KeyerMode.DIFFERENCE
            "color_range" -> ColorAndTimeKernels.KeyerMode.COLOR_RANGE
            else -> ColorAndTimeKernels.KeyerMode.CHROMA
        }

    internal fun timeFxMode(modeId: String?): ColorAndTimeKernels.TimeFxMode =
        when (modeId) {
            "echo" -> ColorAndTimeKernels.TimeFxMode.ECHO
            "freeze" -> ColorAndTimeKernels.TimeFxMode.FREEZE
            "motion_blur" -> ColorAndTimeKernels.TimeFxMode.MOTION_BLUR
            "strobe" -> ColorAndTimeKernels.TimeFxMode.STROBE
            "slit_scan" -> ColorAndTimeKernels.TimeFxMode.SLIT_SCAN
            else -> ColorAndTimeKernels.TimeFxMode.ECHO
        }

    internal fun tileMode(modeId: String?): DistortAndStyleKernels.TileMode =
        when (modeId) {
            "mirror" -> DistortAndStyleKernels.TileMode.MIRROR
            "repeat" -> DistortAndStyleKernels.TileMode.REPEAT
            "kaleidoscope" -> DistortAndStyleKernels.TileMode.KALEIDOSCOPE
            "brick" -> DistortAndStyleKernels.TileMode.BRICK
            "hex" -> DistortAndStyleKernels.TileMode.HEX
            "repeater" -> DistortAndStyleKernels.TileMode.REPEATER
            else -> DistortAndStyleKernels.TileMode.MIRROR
        }

    internal fun oscillateMode(modeId: String?): DistortAndStyleKernels.OscillateMode =
        when (modeId) {
            "oscillate" -> DistortAndStyleKernels.OscillateMode.OSCILLATE
            "wave" -> DistortAndStyleKernels.OscillateMode.WAVE
            "pendulum" -> DistortAndStyleKernels.OscillateMode.PENDULUM
            "perlin" -> DistortAndStyleKernels.OscillateMode.PERLIN
            "beat" -> DistortAndStyleKernels.OscillateMode.BEAT
            "z_bounce" -> DistortAndStyleKernels.OscillateMode.Z_BOUNCE
            "auto_shake" -> DistortAndStyleKernels.OscillateMode.AUTO_SHAKE
            else -> DistortAndStyleKernels.OscillateMode.OSCILLATE
        }

    internal fun vectorifyMode(modeId: String?): DistortAndStyleKernels.VectorifyMode =
        when (modeId) {
            "cel" -> DistortAndStyleKernels.VectorifyMode.CEL
            "halftone" -> DistortAndStyleKernels.VectorifyMode.HALFTONE
            "sobel" -> DistortAndStyleKernels.VectorifyMode.SOBEL
            "mosaic" -> DistortAndStyleKernels.VectorifyMode.MOSAIC
            "posterize" -> DistortAndStyleKernels.VectorifyMode.POSTERIZE
            "stylize" -> DistortAndStyleKernels.VectorifyMode.STYLIZE
            else -> DistortAndStyleKernels.VectorifyMode.STYLIZE
        }

    internal fun layerStyleMode(modeId: String?): DistortAndStyleKernels.LayerStyleMode =
        when (modeId) {
            "stroke", "outline" -> DistortAndStyleKernels.LayerStyleMode.STROKE
            "bevel", "emboss" -> DistortAndStyleKernels.LayerStyleMode.BEVEL
            "shadow", "drop_shadow" -> DistortAndStyleKernels.LayerStyleMode.SHADOW
            "trim" -> DistortAndStyleKernels.LayerStyleMode.TRIM
            "long_shadow" -> DistortAndStyleKernels.LayerStyleMode.LONG_SHADOW
            else -> DistortAndStyleKernels.LayerStyleMode.SHADOW
        }

    internal fun cornerPinMode(modeId: String?): DistortAndStyleKernels.CornerPinMode =
        when (modeId) {
            "corner_pin" -> DistortAndStyleKernels.CornerPinMode.CORNER_PIN
            "card3d" -> DistortAndStyleKernels.CornerPinMode.CARD3D
            "page_peel" -> DistortAndStyleKernels.CornerPinMode.PAGE_PEEL
            "isometric" -> DistortAndStyleKernels.CornerPinMode.ISOMETRIC
            else -> DistortAndStyleKernels.CornerPinMode.CORNER_PIN
        }

    internal fun opticsMode(modeId: String?): DistortAndStyleKernels.OpticsMode =
        when (modeId) {
            "god_rays" -> DistortAndStyleKernels.OpticsMode.GOD_RAYS
            "anamorphic" -> DistortAndStyleKernels.OpticsMode.ANAMORPHIC
            "chromatic_aberration" -> DistortAndStyleKernels.OpticsMode.CHROMATIC_ABERRATION
            "barrel" -> DistortAndStyleKernels.OpticsMode.BARREL
            "fisheye" -> DistortAndStyleKernels.OpticsMode.FISHEYE
            "sweep" -> DistortAndStyleKernels.OpticsMode.SWEEP
            else -> DistortAndStyleKernels.OpticsMode.GOD_RAYS
        }

    companion object {
        internal val IDENTITY_MAT3 = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)

        /** Bounded legacy datamosh params shared by kinetix.time-fx documents. */
        internal fun resolveLegacyDatamoshParams(ctx: NodePassContext): Pair<Float, Float> {
            val intensity = ctx.param(ctx.pass.nodeId, "intensity", 0.5f).coerceIn(0f, 1f)
            val seed = ctx.param(ctx.pass.nodeId, "seed", 0f).coerceIn(0f, 9999f)
            return intensity to seed
        }

        internal fun glowMode(modeId: String?): BlurAndGlowKernels.GlowMode =
            when (modeId) {
                "optical_mip" -> BlurAndGlowKernels.GlowMode.OPTICAL_MIP
                "outer_edge" -> BlurAndGlowKernels.GlowMode.OUTER_EDGE
                "inner" -> BlurAndGlowKernels.GlowMode.INNER
                "saber" -> BlurAndGlowKernels.GlowMode.SABER
                "anamorphic_streak" -> BlurAndGlowKernels.GlowMode.ANAMORPHIC_STREAK
                "film_halation" -> BlurAndGlowKernels.GlowMode.FILM_HALATION
                else -> BlurAndGlowKernels.GlowMode.OPTICAL_MIP
            }

        internal fun copyBackgroundMode(modeId: String?): DistortAndStyleKernels.CopyBackgroundMode =
            when (modeId) {
                "copy_background" -> DistortAndStyleKernels.CopyBackgroundMode.COPY_BACKGROUND
                "liquid" -> DistortAndStyleKernels.CopyBackgroundMode.LIQUID
                "acrylic" -> DistortAndStyleKernels.CopyBackgroundMode.ACRYLIC
                "loupe" -> DistortAndStyleKernels.CopyBackgroundMode.LOUPE
                else -> DistortAndStyleKernels.CopyBackgroundMode.COPY_BACKGROUND
            }
    }
}
