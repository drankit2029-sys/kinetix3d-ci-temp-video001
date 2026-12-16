package com.kinetix3d.render

import com.kinetix3d.render.export.TransitionFrameParams
import com.kinetix3d.render.export.TransitionKind
import com.kinetix3d.render.export.resolveCompositeCall
import com.kinetix3d.render.stage3d.Camera3DController
import com.kinetix3d.render.stage3d.Stage3DEngine
import java.lang.ref.WeakReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * TASK-029 WS-1 pure-JVM contracts: Stage3D camera ordering, creation-state
 * gating, transition render parity, and the GL-thread trim registry.
 */
class Task029Stage3DAndTransitionParityTest {
    @Test
    fun `first-frame dolly survives model-load framing`() {
        val camera = Camera3DController()
        var ensureCalls = 0
        applyStage3DCameraParams(
            camera = camera,
            fov = 50f,
            yaw = 20f,
            pitch = 10f,
            dolly = 2.5f,
            resolveClipPlanes = { near, far -> near to far },
            onEnsureModelLoaded = {
                ensureCalls++
                // Mirrors ensureModelLoaded -> frameBounds, which resets dolly to 0f.
                camera.frameBounds(floatArrayOf(0f, 0f, 0f), floatArrayOf(1f, 1f, 1f))
            },
        )
        assertEquals(1, ensureCalls)
        assertEquals(2.5f, camera.state.dolly, "dollyTo must run after frameBounds")
    }

    @Test
    fun `dolly reset to zero is not skipped`() {
        val camera = Camera3DController()
        applyStage3DCameraParams(camera, 60f, 0f, 0f, 3f, { near, far -> near to far }) {}
        assertEquals(3f, camera.state.dolly)
        applyStage3DCameraParams(camera, 60f, 0f, 0f, 0f, { near, far -> near to far }) {}
        assertEquals(0f, camera.state.dolly)
    }

    @Test
    fun `clip plane overrides apply after framing for a non-blank model`() {
        val camera = Camera3DController()
        val preFramingFar = camera.state.far
        var framedFar = -1f
        applyStage3DCameraParams(
            camera = camera,
            fov = 60f,
            yaw = 0f,
            pitch = 0f,
            dolly = 0f,
            resolveClipPlanes = { _, defaultFar ->
                framedFar = defaultFar
                0.5f to 40f
            },
            onEnsureModelLoaded = { camera.frameBounds(floatArrayOf(0f, 0f, 0f), floatArrayOf(2f, 2f, 2f)) },
        )
        // The resolver's defaults are the post-framing planes, not the pre-framing ones.
        assertTrue(framedFar < preFramingFar)
        assertEquals(0.5f, camera.state.near)
        assertEquals(40f, camera.state.far)
    }

    @Test
    fun `invalid clip planes are ignored`() {
        val camera = Camera3DController()
        val defaultNear = camera.state.near
        val defaultFar = camera.state.far
        val invalid =
            listOf(
                0f to 10f,
                -1f to 10f,
                5f to 5f,
                Float.NaN to 10f,
                1f to Float.POSITIVE_INFINITY,
            )
        for (planes in invalid) {
            applyStage3DCameraParams(camera, 60f, 0f, 0f, 0f, { _, _ -> planes }) {}
            assertEquals(defaultNear, camera.state.near, "near changed for $planes")
            assertEquals(defaultFar, camera.state.far, "far changed for $planes")
        }
    }

    @Test
    fun `initial creation state requires allocation and render target`() {
        assertFalse(Stage3DEngine.resolveInitialCreationState(allocOk = false, hasRenderTarget = false))
        assertFalse(Stage3DEngine.resolveInitialCreationState(allocOk = false, hasRenderTarget = true))
        assertFalse(Stage3DEngine.resolveInitialCreationState(allocOk = true, hasRenderTarget = false))
        assertTrue(Stage3DEngine.resolveInitialCreationState(allocOk = true, hasRenderTarget = true))
    }

    @Test
    fun `luma wipe dispatches its mode and threshold`() {
        val call = resolveCompositeCall(params(TransitionKind.LUMA_WIPE, mixAlpha = 0.4f, wipeThreshold = 0.35f))
        assertEquals(CompositeKernel.TRANSITION_MODE_LUMA_WIPE, call.transitionMode)
        assertEquals(0.35f, call.transitionParam)
        assertEquals(0.4f, call.opacity)
        assertFalse(call.swapBaseAndOverlay)
    }

    @Test
    fun `rgb split and glitch slice dispatch their modes and parameters`() {
        val split = resolveCompositeCall(params(TransitionKind.RGB_SPLIT_CUT, splitOffset = 0.02f))
        assertEquals(CompositeKernel.TRANSITION_MODE_RGB_SPLIT, split.transitionMode)
        assertEquals(0.02f, split.transitionParam)
        val glitch = resolveCompositeCall(params(TransitionKind.GLITCH_SLICE, effectIntensity = 0.75f))
        assertEquals(CompositeKernel.TRANSITION_MODE_GLITCH_SLICE, glitch.transitionMode)
        assertEquals(0.75f, glitch.transitionParam)
    }

    @Test
    fun `flash bloom stays additive with a midpoint swap`() {
        val before = resolveCompositeCall(params(TransitionKind.FLASH_BLOOM, progress = 0.49f, flashBoost = 0.9f))
        val atMid = resolveCompositeCall(params(TransitionKind.FLASH_BLOOM, progress = 0.5f, flashBoost = 0.9f))
        assertFalse(before.swapBaseAndOverlay)
        assertTrue(atMid.swapBaseAndOverlay)
        assertEquals(BlendModeMapper.MODE_ADD, atMid.blendMode)
        assertEquals(CompositeKernel.TRANSITION_MODE_NONE, atMid.transitionMode)
    }

    @Test
    fun `remaining families keep their blend dispatch without a transition mode`() {
        val kinds =
            listOf(
                TransitionKind.CROSS_DISSOLVE,
                TransitionKind.WHIP_PAN_BLUR,
                TransitionKind.ZOOM_SPIN,
                TransitionKind.PAGE_PEEL,
            )
        for (kind in kinds) {
            val call =
                resolveCompositeCall(params(kind, mixAlpha = 0.6f, blendShaderMode = BlendModeMapper.MODE_MULTIPLY))
            assertEquals(CompositeKernel.TRANSITION_MODE_NONE, call.transitionMode, "$kind")
            assertEquals(0f, call.transitionParam)
            assertEquals(BlendModeMapper.MODE_MULTIPLY, call.blendMode)
        }
    }

    @Test
    fun `non-finite transition parameters are sanitized`() {
        val wipe = params(TransitionKind.LUMA_WIPE, wipeThreshold = Float.NaN)
        assertEquals(0f, resolveCompositeCall(wipe).transitionParam)
        val split = params(TransitionKind.RGB_SPLIT_CUT, splitOffset = Float.NEGATIVE_INFINITY)
        assertEquals(0f, resolveCompositeCall(split).transitionParam)
        val glitch = params(TransitionKind.GLITCH_SLICE, effectIntensity = Float.POSITIVE_INFINITY)
        assertEquals(0f, resolveCompositeCall(glitch).transitionParam)
        val flash = params(TransitionKind.FLASH_BLOOM, flashBoost = Float.NaN)
        assertEquals(0f, resolveCompositeCall(flash).opacity)
    }

    @Test
    fun `composite 2d shader declares transition uniforms without interpolation holes`() {
        val shader = CompositeKernel.FRAGMENT_SHADER_2D
        assertTrue(shader.contains("uniform int uTransitionMode;"))
        assertTrue(shader.contains("uniform float uTransitionParam;"))
        assertFalse(shader.contains("$"), "unresolved Kotlin interpolation")
        assertFalse(shader.contains("#version 300 es"), "must stay ES 1.00")
    }

    @Test
    fun `trim request drains exactly once`() {
        val executor = newExecutor()
        try {
            assertFalse(executor.drainPendingTrim())
            executor.requestTrimCaches()
            assertTrue(executor.drainPendingTrim())
            assertFalse(executor.drainPendingTrim())
        } finally {
            closeIgnoringGlStubs(executor)
        }
    }

    @Test
    fun `request trim all reaches every live executor`() {
        val first = newExecutor()
        val second = newExecutor()
        try {
            DagRenderExecutor.requestTrimAll()
            assertTrue(first.drainPendingTrim())
            assertTrue(second.drainPendingTrim())
        } finally {
            closeIgnoringGlStubs(first, second)
        }
    }

    @Test
    fun `close unregisters the trim target and clears a pending trim`() {
        val executor = newExecutor()
        executor.requestTrimCaches()
        closeIgnoringGlStubs(executor)
        assertFalse(executor.drainPendingTrim())
    }

    @Test
    fun `cleared weak references are pruned from the registry`() {
        var ref: WeakReference<DagRenderExecutor>? = null
        var countWithOurs = 0
        // Register on a short-lived thread so no stale stack slot keeps the executor alive.
        Thread {
            val executor = newExecutor()
            countWithOurs = DagRenderExecutor.registeredTrimTargetCount()
            ref = WeakReference(executor)
        }.apply { start() }.join()
        repeat(50) { if (ref?.get() != null) System.gc() }
        assertTrue(ref?.get() == null, "executor was not collected")
        assertTrue(DagRenderExecutor.registeredTrimTargetCount() < countWithOurs)
    }

    private fun params(
        kind: TransitionKind,
        progress: Float = 0.5f,
        mixAlpha: Float = 0.5f,
        blendShaderMode: Int = BlendModeMapper.MODE_NORMAL,
        flashBoost: Float = 0f,
        wipeThreshold: Float = 0f,
        splitOffset: Float = 0f,
        effectIntensity: Float = 0f,
    ) = TransitionFrameParams(
        progress,
        kind,
        mixAlpha,
        blendShaderMode,
        flashBoost,
        wipeThreshold,
        splitOffset,
        effectIntensity,
    )

    private fun newExecutor(): DagRenderExecutor =
        DagRenderExecutor(
            pool = ReferenceCountedFboPool(budgetBytes = 8L * 1024 * 1024),
            source =
                object : SourceTexture {
                    override val textureId: Int = 1

                    override fun initialize(): Boolean = true

                    override fun release() = Unit
                },
        )

    /**
     * close() unregisters the trim target before releasing real GL kernels;
     * android.jar stubs throw on those GL calls in a pure-JVM test.
     */
    private fun closeIgnoringGlStubs(vararg executors: DagRenderExecutor) {
        for (executor in executors) {
            runCatching { executor.close() }
        }
    }
}
