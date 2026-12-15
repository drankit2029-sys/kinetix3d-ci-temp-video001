package com.kinetix3d.render.sim

import com.kinetix3d.model.HardwareTier
import com.kinetix3d.render.kernels.ParticleBudgetPolicy
import com.kinetix3d.render.kernels.Particles2DKernel
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * TASK-017 WS-B pure-JVM hardening tests for SIM-01..06. No GL context, no Robolectric:
 * shader sources and pure mirror helpers are inspected directly, and kernel release()
 * paths must short-circuit before touching EGL/GLES.
 */
class Task017SimHardeningTest {
    private fun assertBitExactPositions(
        expected: FloatArray,
        actual: FloatArray,
    ) {
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) {
            assertEquals(expected[i].toRawBits(), actual[i].toRawBits(), "float $i diverged")
        }
    }

    // ===================== SIM-01: Particles3DKernel =====================

    @Test
    fun `SIM-01 Particles3DKernel FRAGMENT_SHADER premultiplies rgb by clamped alpha`() {
        val shader = Particles3DKernel.FRAGMENT_SHADER
        assertTrue(shader.contains("float a = clamp(vColor.a, 0.0, 1.0);"))
        assertTrue(shader.contains("fragColor = vec4(vColor.rgb * a, a);"))
        assertFalse(shader.contains("fragColor = vColor;"))
    }

    @Test
    fun `SIM-01 WBOIT weight ceiling 3e2 stays finite under RGBA16F for 100 overlapping particles`() {
        val shader = Particles3DKernel.WBOIT_FRAGMENT_SHADER
        assertTrue(shader.contains("1e-2, 3e2);"))
        assertFalse(shader.contains("3e3"))
        val maxWeight = Particles3DKernel.wboitWeight(alpha = 1f, fragZ = 0.5f)
        assertTrue(maxWeight.isFinite())
        assertTrue(maxWeight <= Particles3DKernel.WBOIT_MAX_WEIGHT)
        // 100 fully-overlapping particles accumulate at most 100 * w * alpha per channel.
        val accum = 100f * maxWeight
        assertTrue(accum.isFinite())
        assertTrue(accum < 65_504f, "RGBA16F overflow: $accum")
        // Degenerate inputs stay finite and inside the clamp range.
        listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -1f, 2f).forEach { alpha ->
            val w = Particles3DKernel.wboitWeight(alpha, 0.5f)
            assertTrue(w.isFinite(), "weight for alpha=$alpha is not finite")
            assertTrue(w in 1e-2f..Particles3DKernel.WBOIT_MAX_WEIGHT)
        }
    }

    // ===================== SIM-02: Particles2DKernel =====================

    @Test
    fun `SIM-02 evaluateBounceY bounces upward above floorY in Y-down space`() {
        val floorY = 0.75f
        val gravity = 9.8f
        // From rest at y = 0: 0.5 * (gravity * 0.1) * t^2 = floorY.
        val tImpact = sqrt(2f * floorY / (gravity * 0.1f))
        val justAfter = Particles2DKernel.evaluateBounceY(0f, 0f, gravity, floorY, 0.7f, tImpact + 0.05f)
        assertTrue(justAfter.isFinite())
        // Y-down: an upward bounce means y is smaller than floorY.
        assertTrue(justAfter < floorY, "expected upward bounce above floor (y < floorY), got $justAfter")
        // Before impact the free-fall position is untouched.
        val beforeImpact = Particles2DKernel.evaluateBounceY(0f, 0f, gravity, floorY, 0.7f, 0.5f)
        assertTrue(beforeImpact < floorY)
    }

    @Test
    fun `SIM-02 evaluateBounceY rests on floorY after bounce arc without sinking below`() {
        val floorY = 0.75f
        assertEquals(floorY, Particles2DKernel.evaluateBounceY(0f, 0f, 9.8f, floorY, 0.7f, 3f))
        val later = Particles2DKernel.evaluateBounceY(0f, 0f, 9.8f, floorY, 0.7f, 10f)
        // Y-down: "below the floor" is y > floorY; resting never sinks past it.
        assertTrue(later <= floorY, "sank below floorY: $later")
        assertEquals(floorY, later)
        // Zero gravity with upward initial velocity never clamps to the floor.
        val floating = Particles2DKernel.evaluateBounceY(0f, -0.3f, 0f, floorY, 0.7f, 1f)
        assertTrue(floating < floorY)
    }

    @Test
    fun `SIM-02 vertex shader removes dead mix call and fragment shader preserves premul invariant`() {
        val vertex = Particles2DKernel.VERTEX_SHADER
        assertFalse(vertex.contains("mix(pos, particlePos(rid + 0.5, age), 0.0)"))
        assertTrue(vertex.contains("vec2 ndc = vec2((pos.x + corner.x) * 2.0 - 1.0, 1.0 - (pos.y + corner.y) * 2.0);"))
        assertTrue(vertex.contains("pos.y = min(yAfter, floorY);"))
        assertTrue(
            vertex.contains(
                "vec2 corner = vec2((aCorner.x - 0.5) * size / max(uAspect.x, 1e-4), (aCorner.y - 0.5) * size);",
            ),
        )
        val fragment = Particles2DKernel.FRAGMENT_SHADER
        assertTrue(fragment.contains("float a = clamp(soft * fade, 0.0, 1.0);"))
        assertTrue(fragment.contains("fragColor = vec4(rgb * a, a);"))
        // Mirror the fragment formula and verify rgb <= a (premultiplied invariant).
        val soft = 0.8f
        val fade = 0.7f
        val a = (soft * fade).coerceIn(0f, 1f)
        listOf(0f, 0.25f, 0.5f, 1f).forEach { texA ->
            val t = texA.coerceIn(0f, 1f)
            val r = (1f + (1f - 1f) * t) * a
            val g = (0.8f + (1f - 0.8f) * t) * a
            val b = (0.4f + (0f - 0.4f) * t) * a
            assertTrue(r <= a && g <= a && b <= a, "premul violated for texA=$texA")
        }
    }

    // ===================== SIM-03: Particles3DSolver =====================

    @Test
    fun `SIM-03 Particles3DSolver step ignores NaN Inf and non-positive dt and clamps large dt to 0_25s`() {
        val solver = Particles3DSolver(Particles3DConfig(count = 32, seed = 3, gravityY = -9.8f))
        val before = solver.positions()
        listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -1f, 0f).forEach { dt ->
            solver.step(dt)
        }
        assertEquals(0f, solver.timeSeconds)
        assertBitExactPositions(before, solver.positions())
        solver.step(1f)
        assertEquals(0.25f, solver.timeSeconds)
        assertEquals(Particles3DSolver.MAX_STEP_SECONDS, solver.timeSeconds)
        solver.positions().forEach { assertTrue(it.isFinite(), "non-finite position after clamped step") }
    }

    @Test
    fun `SIM-03 Particles3DSolver sanitizes non-finite config fields without poisoning particle positions`() {
        val solver =
            Particles3DSolver(
                Particles3DConfig(
                    count = 32,
                    seed = 5,
                    gravityX = Float.NaN,
                    gravityY = Float.NEGATIVE_INFINITY,
                    gravityZ = Float.POSITIVE_INFINITY,
                    turbulence = Float.NaN,
                    turbulenceFrequency = Float.POSITIVE_INFINITY,
                    drag = Float.NaN,
                    restitution = Float.NaN,
                    floorY = Float.NaN,
                    initialRadius = Float.POSITIVE_INFINITY,
                    initialSpeed = Float.NaN,
                ),
            )
        repeat(10) { solver.step(1f / 60f) }
        solver.positions().forEach { assertTrue(it.isFinite(), "non-finite position") }
        solver.velocity(0).forEach { assertTrue(it.isFinite(), "non-finite velocity") }
        // Non-finite sphere center/restitution are sanitized in integrate().
        val sphere =
            Particles3DSolver(
                Particles3DConfig(
                    count = 8,
                    sphereColliders = listOf(SphereCollider(Float.NaN, Float.NaN, Float.NaN, 1f, Float.NaN)),
                ),
            )
        repeat(5) { sphere.step(1f / 60f) }
        sphere.positions().forEach { assertTrue(it.isFinite(), "non-finite sphere position") }
    }

    @Test
    fun `SIM-03 Particles3DSolver projects particle at exact sphere collider center onto unit normal surface`() {
        val solver =
            Particles3DSolver(
                Particles3DConfig(
                    count = 16,
                    seed = 1,
                    gravityY = 0f,
                    initialRadius = 0f,
                    floorY = -10f,
                    sphereColliders = listOf(SphereCollider(0f, 0f, 0f, 1f, 0.5f)),
                ),
            )
        val atCenter = solver.position(0)
        assertEquals(0f, atCenter[0], 0f)
        assertEquals(0f, atCenter[1], 0f)
        assertEquals(0f, atCenter[2], 0f)
        solver.step(Particles3DSolver.FIXED_STEP_SECONDS)
        val projected = solver.position(0)
        assertEquals(0f, projected[0], 1e-6f)
        assertEquals(1f, projected[1], 1e-6f)
        assertEquals(0f, projected[2], 1e-6f)
    }

    @Test
    fun `SIM-03 CheckpointRingBuffer caps huge maxBytes at MAX_CAPACITY without Int overflow or OOM`() {
        val huge = CheckpointRingBuffer(maxBytes = Long.MAX_VALUE, snapshotFloats = 1)
        assertEquals(CheckpointRingBuffer.MAX_CAPACITY, huge.capacitySnapshots)
        val zeroFloats = CheckpointRingBuffer(maxBytes = Long.MAX_VALUE, snapshotFloats = 0)
        assertEquals(CheckpointRingBuffer.MAX_CAPACITY, zeroFloats.capacitySnapshots)
        val small = CheckpointRingBuffer(maxBytes = 4L * 16L, snapshotFloats = 4)
        assertEquals(4, small.capacitySnapshots)
        huge.push(floatArrayOf(1f), timeSeconds = 0.1f, stepIndex = 1)
        assertEquals(1, huge.size)
        assertTrue(huge.usedBytes <= huge.maxBytes)
    }

    // ===================== SIM-04/SIM-05: kernels =====================

    @Test
    fun `SIM-04 Particles3DKernel caches uniform locations and guards release with EGL context`() {
        val fields =
            Particles3DKernel::class.java.declaredFields
                .map { it.name }
                .toSet()
        listOf(
            "uViewLoc",
            "uProjectionLoc",
            "uSizeScaleLoc",
            "wboitViewLoc",
            "wboitProjectionLoc",
            "wboitSizeScaleLoc",
            "drawBuffersTwo",
            "drawBuffersOne",
        ).forEach { assertTrue(it in fields, "missing cached field $it") }
        val kernel = Particles3DKernel()
        // Pure JVM: no EGL context -> release() must short-circuit instead of calling EGL14.
        kernel.release()
        kernel.release()
    }

    @Test
    fun `SIM-05 Particles2DKernel caches uniform locations and guards release with EGL context`() {
        val fields =
            Particles2DKernel::class.java.declaredFields
                .map { it.name }
                .toSet()
        listOf(
            "uTextureLoc",
            "uTimeLoc",
            "uSeedLoc",
            "uBirthRateLoc",
            "uLifetimeLoc",
            "uGravityLoc",
            "uDragLoc",
            "uTurbulenceLoc",
            "uFloorYLoc",
            "uRestitutionLoc",
            "uAspectLoc",
        ).forEach { assertTrue(it in fields, "missing cached field $it") }
        val kernel = Particles2DKernel()
        // Pure JVM: no EGL context -> release() must short-circuit instead of calling EGL14.
        kernel.release()
        kernel.release()
    }

    // ===================== SIM-06: ParticleBudgetPolicy =====================

    @Test
    fun `SIM-06 ParticleBudgetPolicy thermalScale clamps to 0_25 through 1_0 and preserves base budgets`() {
        // Existing 2-arg signatures stay intact.
        assertEquals(4_000, ParticleBudgetPolicy.maxParticles(HardwareTier.TIER_3, export = false))
        assertEquals(15_000, ParticleBudgetPolicy.maxParticles(HardwareTier.TIER_3, export = true))
        // thermalScale = 1 is the base budget.
        assertEquals(4_000, ParticleBudgetPolicy.maxParticles(HardwareTier.TIER_3, export = false, thermalScale = 1f))
        // Below floor clamps to 0.25, above ceiling clamps to 1, non-finite falls back to 1.
        assertEquals(1_000, ParticleBudgetPolicy.maxParticles(HardwareTier.TIER_3, export = false, thermalScale = 0.1f))
        assertEquals(4_000, ParticleBudgetPolicy.maxParticles(HardwareTier.TIER_3, export = false, thermalScale = 2f))
        assertEquals(
            4_000,
            ParticleBudgetPolicy.maxParticles(HardwareTier.TIER_3, export = false, thermalScale = Float.NaN),
        )
        assertEquals(3_750, ParticleBudgetPolicy.maxParticles(HardwareTier.TIER_3, export = true, thermalScale = 0.25f))
        // clampCount overload honors the thermal budget and the existing signature is unchanged.
        assertEquals(
            2_000,
            ParticleBudgetPolicy.clampCount(999_999, HardwareTier.TIER_3, export = false, thermalScale = 0.5f),
        )
        assertEquals(0, ParticleBudgetPolicy.clampCount(-5, HardwareTier.TIER_3, export = false, thermalScale = 0.5f))
        assertEquals(15_000, ParticleBudgetPolicy.clampCount(999_999, HardwareTier.TIER_3, export = true))
    }
}
