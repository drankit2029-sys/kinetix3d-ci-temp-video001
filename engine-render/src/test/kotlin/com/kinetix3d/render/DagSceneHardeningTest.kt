package com.kinetix3d.render

import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.GpuCodecQuirks
import com.kinetix3d.model.HardwareTier
import com.kinetix3d.render.glsl.LiveGlslSandboxKernel
import com.kinetix3d.render.kernels.Particles2DKernel
import com.kinetix3d.render.sim.Particles3DConfig
import com.kinetix3d.render.sim.Particles3DKernel
import com.kinetix3d.render.sim.Particles3DSolver
import com.kinetix3d.render.stage3d.CompositeQuad
import com.kinetix3d.render.text.Text2DKernel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Pure-JVM integration tests for [DagScenePassHandlers]: canonical fixed-step
 * Particles3D seeking, solver rebuild policy, and hot-loop scratch reuse.
 * Zero Robolectric, zero GL context.
 */
class DagSceneHardeningTest {
    private fun handler(tier: HardwareTier = HardwareTier.TIER_3): DagScenePassHandlers {
        val profile = DeviceCapabilityProfile.tier2Default().copy(tier = tier)
        return DagScenePassHandlers(
            pool = ReferenceCountedFboPool(budgetBytes = 1_000_000L),
            kernelInit = OptionalKernelInitTracker(),
            polygonSdf = PolygonSdfKernel(),
            curveDeform = CurveDeformKernel(),
            clipTransformKernel = ClipTransformKernel(),
            passThrough = PassThroughKernel(),
            stage3dEngine = null,
            particles2D = Particles2DKernel(profile),
            text2D = Text2DKernel(profile),
            particles3D = Particles3DKernel(),
            liveGlsl = LiveGlslSandboxKernel(),
            wboitPass = null,
            wboitQuad = CompositeQuad(),
            profile = profile,
            quirks = GpuCodecQuirks(),
            onGlslErrors = {},
            adoptOutput = { _, _ -> },
            skip = { _ -> false },
            checkGl = {},
        )
    }

    private fun config(count: Int = 64): Particles3DConfig =
        Particles3DConfig(
            count = count,
            seed = 7,
            gravityY = -9.8f,
            turbulence = 0.75f,
            restitution = 0.5f,
            floorY = -2f,
            initialRadius = 1f,
            initialSpeed = 0.5f,
        )

    private fun playFrames(
        solver: Particles3DSolver,
        frames: Int,
        fps: Int,
    ) {
        repeat(frames) { frame -> solver.seekTo((frame + 1) / fps.toFloat()) }
    }

    private fun assertBitExact(
        expected: Particles3DSolver,
        actual: Particles3DSolver,
    ) {
        assertEquals(expected.count, actual.count)
        assertEquals(expected.stepIndex, actual.stepIndex)
        assertEquals(expected.timeSeconds.toRawBits(), actual.timeSeconds.toRawBits())
        val a = expected.positions()
        val b = actual.positions()
        assertEquals(a.size, b.size)
        for (i in a.indices) {
            assertEquals(a[i].toRawBits(), b[i].toRawBits(), "position float $i diverged")
        }
    }

    @Test
    fun `cold start at half second matches sequential playback`() {
        val handlers = handler()
        val cfg = config()
        val cold = handlers.particles3DSolverFor("cold", cfg, 0.5f, export = false)

        val sequential = Particles3DSolver(cfg, HardwareTier.TIER_3, export = false)
        playFrames(sequential, frames = 30, fps = 60)

        assertEquals(30, cold.stepIndex)
        assertBitExact(sequential, cold)
    }

    @Test
    fun `scrub and jump seeks stay bit exact and capped jump rewinds`() {
        val handlers = handler()
        val cfg = config()
        handlers.particles3DSolverFor("scrub", cfg, 1f, export = false)
        handlers.particles3DSolverFor("scrub", cfg, 0.5f, export = false)
        val jump = handlers.particles3DSolverFor("scrub", cfg, 2f, export = false)

        val jumpReference = Particles3DSolver(cfg, HardwareTier.TIER_3, export = false)
        jumpReference.seekTo(2f)
        assertBitExact(jumpReference, jump)

        // A 3600s jump from zero is capped to MAX_SEEK_SUBSTEPS (600 steps == 10s).
        val capped = handlers.particles3DSolverFor("cap", cfg, 3600f, export = false)
        assertEquals(10.0f, capped.timeSeconds)
        // The next scrub must rewind from the capped time, not advance from 3600s.
        val rewound = handlers.particles3DSolverFor("cap", cfg, 5f, export = false)
        assertEquals(5.0f, rewound.timeSeconds)

        val fiveReference = Particles3DSolver(cfg, HardwareTier.TIER_3, export = false)
        fiveReference.seekTo(5f)
        assertBitExact(fiveReference, rewound)
    }

    @Test
    fun `config change and export toggle rebuild solver deterministically`() {
        val handlers = handler(HardwareTier.TIER_3)
        val cfg = config(count = 10_000)

        val preview = handlers.particles3DSolverFor("rebuild", cfg, 0.5f, export = false)
        assertEquals(2_000, preview.count)
        assertSame(preview, handlers.particles3DSolverFor("rebuild", cfg, 0.5f, export = false))

        val exported = handlers.particles3DSolverFor("rebuild", cfg, 0.5f, export = true)
        assertEquals(8_000, exported.count)
        assertNotSame(preview, exported)

        val changedConfig = cfg.copy(seed = 99)
        val changed = handlers.particles3DSolverFor("rebuild", changedConfig, 0.5f, export = true)
        assertNotSame(exported, changed)

        val fresh = Particles3DSolver(changedConfig, HardwareTier.TIER_3, export = true)
        fresh.seekTo(0.5f)
        assertBitExact(fresh, changed)
    }

    @Test
    fun `particle scratch buffers are reused and grow only on demand`() {
        val handlers = handler()

        val positions = handlers.acquireParticlePositionsScratch(100)
        assertEquals(300, positions.size)
        assertSame(positions, handlers.acquireParticlePositionsScratch(100))
        assertSame(positions, handlers.acquireParticlePositionsScratch(50))
        val grownPositions = handlers.acquireParticlePositionsScratch(200)
        assertEquals(600, grownPositions.size)
        assertNotSame(positions, grownPositions)

        val instances = handlers.acquireParticleInstanceScratch(100)
        assertEquals(100 * Particles3DKernel.INSTANCE_FLOATS, instances.size)
        assertSame(instances, handlers.acquireParticleInstanceScratch(100))
        assertSame(instances, handlers.acquireParticleInstanceScratch(1))
        assertNotSame(instances, handlers.acquireParticleInstanceScratch(101))
    }

    @Test
    fun `glsl param slots and axis keys are cached then cleared`() {
        val handlers = handler()

        val slot = handlers.acquireGlslParamSlot("tint", 4)
        assertSame(slot, handlers.acquireGlslParamSlot("tint", 4))
        val keys = handlers.glslAxisKeys("tint")
        assertSame(keys, handlers.glslAxisKeys("tint"))
        assertEquals("tint.z", keys.first)
        assertEquals("tint.w", keys.second)

        handlers.trimCaches()
        assertNotSame(slot, handlers.acquireGlslParamSlot("tint", 4))
        assertNotSame(keys, handlers.glslAxisKeys("tint"))
    }

    @Test
    fun `trimCaches and close release scratch and particle entries`() {
        val handlers = handler()

        handlers.particles3DSolverFor("release", config(), 0f, export = false)
        val positions = handlers.acquireParticlePositionsScratch(10)
        assertTrue(handlers.particles3DEntries.isNotEmpty())
        handlers.trimCaches()
        assertTrue(handlers.particles3DEntries.isEmpty())
        assertNotSame(positions, handlers.acquireParticlePositionsScratch(10))

        handlers.particles3DSolverFor("release", config(), 0f, export = false)
        val instances = handlers.acquireParticleInstanceScratch(10)
        handlers.close()
        assertTrue(handlers.particles3DEntries.isEmpty())
        assertNotSame(instances, handlers.acquireParticleInstanceScratch(10))
    }
}
