/*
 * Kinetix3D Studio — engine-render
 * Cross-clip transition compositing: pure-JVM planning (frame params from a
 * CutTransition overlap) plus a thin GLES helper that drives CompositeKernel.
 * Zero android.* imports in the pure-JVM half so the 8 built-in presets are
 * unit-testable.
 */

package com.kinetix3d.render.export

import com.kinetix3d.evaluator.KeyframeEvaluator
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.render.BlendModeMapper
import com.kinetix3d.render.CompositeKernel
import kotlin.math.PI
import kotlin.math.sin

/** The 8 canonical transition families mirrored from BuiltInTransitions. */
enum class TransitionKind {
    CROSS_DISSOLVE,
    WHIP_PAN_BLUR,
    ZOOM_SPIN,
    GLITCH_SLICE,
    LUMA_WIPE,
    FLASH_BLOOM,
    RGB_SPLIT_CUT,
    PAGE_PEEL,
}

/** Per-frame compositing parameters for one transition overlap. */
data class TransitionFrameParams(
    val progress: Float,
    val kind: TransitionKind,
    val mixAlpha: Float,
    val blendShaderMode: Int,
    val flashBoost: Float,
    val wipeThreshold: Float,
    val splitOffset: Float,
    val effectIntensity: Float,
)

/** Resolved [CompositeKernel.render] arguments for one transition frame. */
data class TransitionCompositeCall(
    val swapBaseAndOverlay: Boolean,
    val opacity: Float,
    val blendMode: Int,
    val transitionMode: Int = CompositeKernel.TRANSITION_MODE_NONE,
    val transitionParam: Float = 0f,
)

/**
 * EXP-03: FLASH_BLOOM composites as a symmetric additive bloom (midpoint swap,
 * opacity = sin(pi * p)); LUMA_WIPE / RGB_SPLIT_CUT / GLITCH_SLICE dispatch to the
 * matching [CompositeKernel] transition modes, and the remaining families keep
 * their blend mode and `mixAlpha`. Non-finite parameters are sanitized to 0.
 */
fun resolveCompositeCall(params: TransitionFrameParams): TransitionCompositeCall {
    val wipe = sanitize(params.wipeThreshold).coerceIn(0f, 1f)
    val split = sanitize(params.splitOffset).coerceAtLeast(0f)
    val glitch = sanitize(params.effectIntensity).coerceIn(0f, 1f)
    val (transitionMode, transitionParam) =
        when (params.kind) {
            TransitionKind.LUMA_WIPE -> CompositeKernel.TRANSITION_MODE_LUMA_WIPE to wipe
            TransitionKind.RGB_SPLIT_CUT -> CompositeKernel.TRANSITION_MODE_RGB_SPLIT to split
            TransitionKind.GLITCH_SLICE -> CompositeKernel.TRANSITION_MODE_GLITCH_SLICE to glitch
            else -> CompositeKernel.TRANSITION_MODE_NONE to 0f
        }
    if (params.kind == TransitionKind.FLASH_BLOOM) {
        return TransitionCompositeCall(
            sanitize(params.progress) >= 0.5f,
            sanitize(params.flashBoost).coerceIn(0f, 1f),
            BlendModeMapper.MODE_ADD,
        )
    }
    return TransitionCompositeCall(
        false,
        sanitize(params.mixAlpha).coerceIn(0f, 1f),
        params.blendShaderMode,
        transitionMode,
        transitionParam,
    )
}

/** Clamps a raw transition parameter before it reaches the shader uniforms. */
private fun sanitize(rawParam: Float): Float = if (rawParam.isFinite()) rawParam else 0f

/** Pure-JVM transition classifier + per-frame evaluator. */
object TransitionPlanEvaluator {
    /**
     * Classifies a transition preset graph into a [TransitionKind], matching all
     * 8 presets in `BuiltInTransitions.kt:16-99` by mode id. Empty/unknown
     * graphs default to [TransitionKind.CROSS_DISSOLVE].
     */
    fun classify(nodeGraph: NodeGraph): TransitionKind {
        for (node in nodeGraph.nodes.values) {
            when (node.modeId) {
                "copy_background" -> return TransitionKind.CROSS_DISSOLVE
                "directional_motion" -> return TransitionKind.WHIP_PAN_BLUR
                "radial_spin" -> return TransitionKind.ZOOM_SPIN
                "wave_slice_tear" -> return TransitionKind.GLITCH_SLICE
                "luma" -> return TransitionKind.LUMA_WIPE
                "optical_mip" -> return TransitionKind.FLASH_BLOOM
                "rgb_split" -> return TransitionKind.RGB_SPLIT_CUT
                "page_peel" -> return TransitionKind.PAGE_PEEL
            }
        }
        return TransitionKind.CROSS_DISSOLVE
    }

    /**
     * Evaluates one overlap at output time [outputUs]: unclipped-overlap
     * `rawT`, optional progress curve, midpoint bell peak for effect params,
     * and a monotonic `mixAlpha` / `wipeThreshold` per family.
     */
    fun evaluate(
        overlap: TransitionOverlap,
        outputUs: Long,
    ): TransitionFrameParams {
        val safeAlign = if (overlap.alignment.isFinite()) overlap.alignment.coerceIn(0f, 1f) else 0.5f
        val safeDuration = overlap.durationUs.coerceAtLeast(1L)
        val fullOverlapStartDouble = overlap.cutUs.toDouble() - safeDuration.toDouble() * safeAlign
        val absUsDouble = overlap.timelineStartUs.toDouble() + (outputUs.toDouble() - overlap.outputStartUs.toDouble())
        val rawT =
            ((absUsDouble - fullOverlapStartDouble) / safeDuration.toDouble())
                .coerceIn(0.0, 1.0)
                .toFloat()
        val safeRawT = if (rawT.isFinite()) rawT.coerceIn(0f, 1f) else 0f
        val progress =
            if (overlap.progressCurve.keyframes.size >= 2) {
                val minT = overlap.progressCurve.startTimeUs
                val maxT = overlap.progressCurve.endTimeUs
                val loT = minOf(minT, maxT)
                val hiT = maxOf(minT, maxT)
                val evalT =
                    (minT.toDouble() + safeRawT.toDouble() * (maxT.toDouble() - minT.toDouble()))
                        .toLong()
                        .coerceIn(loT, hiT)
                val rawProgress = KeyframeEvaluator.evaluateFloat(overlap.progressCurve, evalT)
                if (rawProgress.isFinite()) rawProgress.coerceIn(0f, 1f) else safeRawT
            } else {
                safeRawT
            }
        val kind = classify(overlap.nodeGraph)
        val rawMidPeak = sin(PI * progress).toFloat()
        val midPeak = if (rawMidPeak.isFinite()) rawMidPeak.coerceIn(0f, 1f) else 0f
        // EXP-03: mixAlpha must be monotonic 0 -> 1; midPeak alone reverts to
        // the outgoing clip at the end of peak-style transitions. midPeak stays
        // strictly for effectIntensity / flashBoost / splitOffset.
        val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
        val smoothMix = p * p * (3f - 2f * p)
        val mixAlpha =
            when (kind) {
                TransitionKind.WHIP_PAN_BLUR, TransitionKind.ZOOM_SPIN, TransitionKind.GLITCH_SLICE,
                TransitionKind.FLASH_BLOOM, TransitionKind.RGB_SPLIT_CUT,
                -> smoothMix

                else -> p
            }
        return TransitionFrameParams(
            progress = progress,
            kind = kind,
            mixAlpha = mixAlpha,
            blendShaderMode =
                if (kind == TransitionKind.FLASH_BLOOM) BlendModeMapper.MODE_ADD else BlendModeMapper.MODE_NORMAL,
            flashBoost = if (kind == TransitionKind.FLASH_BLOOM) midPeak else 0f,
            wipeThreshold = if (kind == TransitionKind.LUMA_WIPE) progress else 0f,
            splitOffset = if (kind == TransitionKind.RGB_SPLIT_CUT) midPeak * MAX_SPLIT_OFFSET else 0f,
            effectIntensity =
                when (kind) {
                    TransitionKind.WHIP_PAN_BLUR,
                    TransitionKind.ZOOM_SPIN,
                    TransitionKind.GLITCH_SLICE,
                    TransitionKind.RGB_SPLIT_CUT,
                    -> midPeak

                    TransitionKind.PAGE_PEEL -> progress

                    else -> 0f
                },
        )
    }

    private const val MAX_SPLIT_OFFSET = 0.02f
}

/**
 * GLES runtime helper: blends `outgoingTexId` -> `incomingTexId` into
 * [targetFramebuffer] through [CompositeKernel], with mode-specific UV
 * shift/scale for WHIP_PAN_BLUR / ZOOM_SPIN / PAGE_PEEL, an additive midpoint
 * flash for FLASH_BLOOM, and an opacity crossfade for the remaining families.
 * Must run on the GL thread with a current EGL context.
 */
class TransitionCompositor(
    private val compositeKernel: CompositeKernel = CompositeKernel(),
) {
    fun initialize(): Boolean = compositeKernel.initialize()

    fun composite(
        params: TransitionFrameParams,
        outgoingTextureId: Int,
        incomingTextureId: Int,
        targetFramebuffer: Int,
        width: Int,
        height: Int,
        incomingMatrix: FloatArray? = null,
    ) {
        val matrix = incomingMatrix ?: matrixFor(params)
        val call = resolveCompositeCall(params)
        compositeKernel.render(
            baseTexture = if (call.swapBaseAndOverlay) incomingTextureId else outgoingTextureId,
            overlayTexture = if (call.swapBaseAndOverlay) outgoingTextureId else incomingTextureId,
            outputFramebuffer = targetFramebuffer,
            width = width,
            height = height,
            opacity = sanitize(call.opacity).coerceIn(0f, 1f),
            overlayExternal = false,
            overlayMatrix = matrix,
            blendMode = call.blendMode,
            overlayPremultiplied = false,
            transitionMode = call.transitionMode,
            transitionParam = call.transitionParam,
        )
    }

    fun release() = compositeKernel.release()

    private fun matrixFor(params: TransitionFrameParams): FloatArray? {
        val intensity = sanitize(params.effectIntensity).coerceIn(0f, 1f)
        return when (params.kind) {
            TransitionKind.WHIP_PAN_BLUR -> uvTranslation(x = -0.25f * intensity, y = 0f)
            TransitionKind.ZOOM_SPIN -> uvScale(1f + 0.2f * intensity)
            TransitionKind.PAGE_PEEL -> uvTranslation(x = 0.15f * intensity, y = -0.1f * intensity)
            else -> null
        }
    }

    private companion object {
        /** Column-major identity with a UV translation in the last column. */
        fun uvTranslation(
            x: Float,
            y: Float,
        ): FloatArray =
            floatArrayOf(
                1f,
                0f,
                0f,
                0f,
                0f,
                1f,
                0f,
                0f,
                0f,
                0f,
                1f,
                0f,
                x,
                y,
                0f,
                1f,
            )

        /** Column-major UV scale around the texture origin. */
        fun uvScale(
            scale: Float,
            center: Float = 0.5f,
        ): FloatArray {
            val s = scale.coerceAtLeast(0.01f)
            val t = center * (1f - s)
            return floatArrayOf(
                s,
                0f,
                0f,
                0f,
                0f,
                s,
                0f,
                0f,
                0f,
                0f,
                1f,
                0f,
                t,
                t,
                0f,
                1f,
            )
        }
    }
}
