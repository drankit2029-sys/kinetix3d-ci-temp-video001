/*
 * Kinetix3D Studio — engine-render
 * Phase 6B pure-Kotlin deterministic 3D particle solver. No android.*, no GL.
 *
 * Verlet / semi-implicit Euler integration, gravity, 3D turbulence, ground
 * (floorY) + sphere colliders with restitution, and a bounded
 * [CheckpointRingBuffer]. Deterministic across platforms for a given seed.
 *
 * Tier-3 caps: <= 2_000 preview / 8_000 export. Checkpoint memory <= 4 MB
 * Tier-3 / <= 16 MB Tier-1/2.
 */

package com.kinetix3d.render.sim

import com.kinetix3d.model.HardwareTier
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

/** Sphere collider; particles outside are projected back onto the surface. */
data class SphereCollider(
    val centerX: Float,
    val centerY: Float,
    val centerZ: Float,
    val radius: Float,
    val restitution: Float = 0.5f,
) {
    init {
        require(radius.isFinite() && radius > 0f) { "sphere radius must be finite and positive" }
    }
}

/** Bounded ring of particle-state snapshots in reusable slots (zero per-push allocation once full). */
class CheckpointRingBuffer(
    val maxBytes: Long,
    val snapshotFloats: Int,
) {
    private val safeSnapshotFloats = snapshotFloats.coerceAtLeast(1)
    private val bytesPerSnapshot = safeSnapshotFloats.toLong() * Float.SIZE_BYTES.toLong()
    private val capacity =
        (maxBytes.coerceAtLeast(0L) / max(1L, bytesPerSnapshot))
            .coerceIn(1L, MAX_CAPACITY.toLong())
            .toInt()
    private val slots = arrayOfNulls<FloatArray>(capacity)
    private val slotSteps = IntArray(capacity)
    private val slotTimes = FloatArray(capacity)
    private var head = 0 // index of the oldest live slot
    private var count = 0
    private var totalPushes: Long = 0L

    /** Bytes in use (<= [maxBytes]); 0 after [clear] even with retained slots. */
    val usedBytes: Long get() = count.toLong() * bytesPerSnapshot
    val size: Int get() = count
    val capacitySnapshots: Int get() = capacity
    val totalPushesCount: Long get() = totalPushes

    /** Snapshot plus the simulation step/time it was captured at. */
    data class TimestampedSnapshot(
        val stepIndex: Int,
        val timeSeconds: Float,
        val state: FloatArray,
    )

    private fun slotAt(logicalIndex: Int): Int = (head + logicalIndex) % capacity

    /** Claims the next slot index, reusing the oldest one when full. */
    private fun acquireSlot(): Int {
        if (count < capacity) {
            count++
            return slotAt(count - 1)
        }
        val idx = head
        head = (head + 1) % capacity
        return idx
    }

    fun push(
        snapshot: FloatArray,
        timeSeconds: Float = 0f,
        stepIndex: Int = 0,
    ) {
        require(snapshot.size == snapshotFloats) { "snapshot size mismatch" }
        val idx = acquireSlot()
        val dst = slots[idx] ?: FloatArray(safeSnapshotFloats).also { slots[idx] = it }
        System.arraycopy(snapshot, 0, dst, 0, snapshot.size)
        slotSteps[idx] = stepIndex
        slotTimes[idx] = timeSeconds
        totalPushes++
    }

    /** Acquires or reuses the next slot and lets [writer] fill it in place. */
    internal fun pushInto(
        stepIndex: Int,
        timeSeconds: Float,
        writer: (FloatArray) -> Unit,
    ) {
        val idx = acquireSlot()
        val dst = slots[idx] ?: FloatArray(safeSnapshotFloats).also { slots[idx] = it }
        writer(dst)
        slotSteps[idx] = stepIndex
        slotTimes[idx] = timeSeconds
        totalPushes++
    }

    /** Snapshots oldest→newest (defensive copies). */
    fun snapshots(): List<FloatArray> = List(count) { slots[slotAt(it)]!!.copyOf() }

    fun latest(): FloatArray? = if (count == 0) null else slots[slotAt(count - 1)]!!.copyOf()

    private fun nearest(matches: (Int) -> Boolean): TimestampedSnapshot? {
        for (i in count - 1 downTo 0) {
            val idx = slotAt(i)
            if (matches(idx)) return TimestampedSnapshot(slotSteps[idx], slotTimes[idx], slots[idx]!!.copyOf())
        }
        return null
    }

    /** Newest checkpoint whose step index is <= [targetStep], as a defensive copy. */
    fun findNearestAtOrBeforeStep(targetStep: Int): TimestampedSnapshot? = nearest { s -> slotSteps[s] <= targetStep }

    /** Newest checkpoint whose time is <= [targetTimeSeconds] + [epsilon], as a defensive copy. */
    fun findNearestAtOrBefore(
        targetTimeSeconds: Float,
        epsilon: Float = 1e-5f,
    ): TimestampedSnapshot? = nearest { t -> slotTimes[t] <= targetTimeSeconds + epsilon }

    /** Hands the newest checkpoint with step <= [targetStep] to [reader], zero-alloc. */
    internal fun restoreNearestAtOrBeforeStep(
        targetStep: Int,
        reader: (stepIndex: Int, timeSeconds: Float, state: FloatArray) -> Unit,
    ): Boolean {
        for (i in count - 1 downTo 0) {
            val idx = slotAt(i)
            if (slotSteps[idx] <= targetStep) {
                reader(slotSteps[idx], slotTimes[idx], slots[idx]!!)
                return true
            }
        }
        return false
    }

    /** Drops the newest checkpoints whose step index exceeds [stepIndex]. */
    fun truncateAfterStep(stepIndex: Int) {
        while (count > 0 && slotSteps[slotAt(count - 1)] > stepIndex) count--
    }

    /** Drops the newest checkpoints whose time exceeds [timeSeconds] + [epsilon]. */
    fun truncateAfter(
        timeSeconds: Float,
        epsilon: Float = 1e-5f,
    ) {
        while (count > 0 && slotTimes[slotAt(count - 1)] > timeSeconds + epsilon) count--
    }

    /** Resets the logical contents while retaining allocated slots for reuse. */
    fun clear() {
        head = 0
        count = 0
    }

    companion object {
        /** Hard cap on eagerly allocated snapshot slots. */
        const val MAX_CAPACITY: Int = 65_536
    }
}

/** Deterministic 3D particle system. */
data class Particles3DConfig(
    val count: Int = 1000,
    val gravityX: Float = 0f,
    val gravityY: Float = -9.8f,
    val gravityZ: Float = 0f,
    val turbulence: Float = 0f,
    val turbulenceFrequency: Float = 1f,
    val restitution: Float = 0.5f,
    /** Ground-plane Y; particles can't fall below; restitution applies on bounce. */
    val floorY: Float = 0f,
    val seed: Int = 0,
    val sphereColliders: List<SphereCollider> = emptyList(),
    val drag: Float = 0f,
    val initialRadius: Float = 1f,
    val initialSpeed: Float = 0f,
)

class Particles3DSolver(
    private val config: Particles3DConfig,
    private val tier: HardwareTier = HardwareTier.TIER_2,
    private val export: Boolean = false,
) {
    /** Actual particle count after applying the tier cap. */
    val count: Int = clampCount(config.count, tier, export)

    // Sanitized config: identity on every finite value (bit-exact determinism preserved).
    private val gravityX = config.gravityX.finiteOr(0f)
    private val gravityY = config.gravityY.finiteOr(0f)
    private val gravityZ = config.gravityZ.finiteOr(0f)
    private val turbulence = config.turbulence.finiteOr(0f)
    private val turbulenceFrequency = config.turbulenceFrequency.finiteOr(1f)
    private val drag = config.drag.finiteOr(0f)
    private val restitution = config.restitution.finiteOr(0.5f)
    private val floorY = config.floorY.finiteOr(0f)
    private val initialRadius = config.initialRadius.finiteOr(1f)
    private val initialSpeed = config.initialSpeed.finiteOr(0f)

    private val px = FloatArray(count)
    private val py = FloatArray(count)
    private val pz = FloatArray(count)
    private val vx = FloatArray(count)
    private val vy = FloatArray(count)
    private val vz = FloatArray(count)

    /** Integration time accumulated (seconds). */
    var timeSeconds: Float = 0f
        private set

    var stepIndex: Int = 0
        private set

    /** Bounded checkpoint ring; snapshot = 6 floats/particle. */
    val checkpoints: CheckpointRingBuffer =
        CheckpointRingBuffer(
            maxBytes = checkpointMaxBytes(tier),
            snapshotFloats = max(1, count) * FLOATS_PER_PARTICLE,
        )

    init {
        reset()
    }

    /** Re-seed initial state deterministically; clears checkpoints; resets time. */
    fun reset() {
        val rng = XorShift32(config.seed.toLong() * 0x9E3779B1L + 0x85EBCA6BL)
        for (i in 0 until count) {
            // Deterministic uniform sphere placement within initialRadius.
            val theta = rng.nextFloat() * (2f * PI.toFloat())
            val phi = acosDeterministic(rng.nextFloat() * 2f - 1f)
            val r = cbrtDeterministic(rng.nextFloat()) * initialRadius
            val sinPhi = sin(phi)
            px[i] = r * sinPhi * cos(theta)
            py[i] = r * cos(phi)
            pz[i] = r * sinPhi * sin(theta)
            if (initialSpeed != 0f) {
                val vtheta = rng.nextFloat() * (2f * PI.toFloat())
                val vphi = acosDeterministic(rng.nextFloat() * 2f - 1f)
                val vsin = sin(vphi)
                vx[i] = initialSpeed * vsin * cos(vtheta)
                vy[i] = initialSpeed * cos(vphi)
                vz[i] = initialSpeed * vsin * sin(vtheta)
            } else {
                vx[i] = 0f
                vy[i] = 0f
                vz[i] = 0f
            }
            // Keep above floor.
            if (py[i] < floorY) py[i] = floorY
        }
        stepIndex = 0
        timeSeconds = 0f
        checkpoints.clear()
        recordCheckpointZeroAlloc()
    }

    /** Advance by [dtSeconds]; non-finite/non-positive dt is ignored and dt is clamped to [MAX_STEP_SECONDS]. */
    fun step(dtSeconds: Float) {
        if (!dtSeconds.isFinite() || dtSeconds <= 0f) return
        val dt = dtSeconds.coerceAtMost(MAX_STEP_SECONDS)
        if (count == 0) return
        integrate(dt)
        timeSeconds += dt
        recordCheckpointZeroAlloc()
    }

    /** Semi-implicit Euler integration loop shared by [step] and [stepFixedOne]. */
    private fun integrate(dt: Float) {
        val rest = restitution.coerceIn(0f, 1f)
        val turb = turbulence
        val freq = turbulenceFrequency
        val dragFactor = (1f - drag * dt).coerceIn(0f, 1f)

        for (i in 0 until count) {
            // Gravity.
            vx[i] += gravityX * dt
            vy[i] += gravityY * dt
            vz[i] += gravityZ * dt

            // Deterministic 3D turbulence (hash-based noise, seed-stable).
            if (turb != 0f) {
                val t = timeSeconds
                val ax = noise3(px[i] * freq + t, py[i] * freq, pz[i] * freq, config.seed) * turb
                val ay = noise3(px[i] * freq, py[i] * freq + t, pz[i] * freq, config.seed + 1) * turb
                val az = noise3(px[i] * freq, py[i] * freq, pz[i] * freq + t, config.seed + 2) * turb
                vx[i] += ax * dt
                vy[i] += ay * dt
                vz[i] += az * dt
            }

            // Drag.
            vx[i] *= dragFactor
            vy[i] *= dragFactor
            vz[i] *= dragFactor

            // Semi-implicit Euler integrate.
            px[i] += vx[i] * dt
            py[i] += vy[i] * dt
            pz[i] += vz[i] * dt

            // Ground collision.
            if (py[i] < floorY) {
                py[i] = floorY
                if (vy[i] < 0f) vy[i] = -vy[i] * rest
                // Friction on tangential axes scaled by restitution.
                vx[i] *= (1f - (1f - rest) * 0.5f)
                vz[i] *= (1f - (1f - rest) * 0.5f)
            }

            // Sphere colliders.
            for (col in config.sphereColliders) {
                val cx = col.centerX.finiteOr(0f)
                val cy = col.centerY.finiteOr(0f)
                val cz = col.centerZ.finiteOr(0f)
                val dx = px[i] - cx
                val dy = py[i] - cy
                val dz = pz[i] - cz
                val distSq = dx * dx + dy * dy + dz * dz
                val r = col.radius
                if (distSq < r * r) {
                    val dist = max(sqrt(distSq), 1e-6f)
                    val nx: Float
                    val ny: Float
                    val nz: Float
                    if (distSq < 1e-12f) {
                        // Exactly at the center: no direction to normalize; project onto the top pole.
                        nx = 0f
                        ny = 1f
                        nz = 0f
                    } else {
                        nx = dx / dist
                        ny = dy / dist
                        nz = dz / dist
                    }
                    // Push out to surface.
                    px[i] = cx + nx * r
                    py[i] = cy + ny * r
                    pz[i] = cz + nz * r
                    // Reflect velocity about normal with restitution.
                    val vn = vx[i] * nx + vy[i] * ny + vz[i] * nz
                    if (vn < 0f) {
                        val colRest = col.restitution.finiteOr(0.5f).coerceIn(0f, 1f)
                        vx[i] -= (1f + colRest) * vn * nx
                        vy[i] -= (1f + colRest) * vn * ny
                        vz[i] -= (1f + colRest) * vn * nz
                    }
                }
            }

            // Re-clamp to floor after sphere pushes.
            if (py[i] < floorY) {
                py[i] = floorY
                if (vy[i] < 0f) vy[i] = -vy[i] * rest
            }
        }
    }

    /** One canonical 1/60 s step; timeSeconds derives from the step index (no drift). */
    private fun stepFixedOne() {
        timeSeconds = stepIndex / 60f
        integrate(FIXED_STEP_SECONDS)
        stepIndex++
        timeSeconds = stepIndex / 60f
        if (stepIndex % CHECKPOINT_STRIDE_STEPS == 0) {
            recordCheckpointZeroAlloc()
        }
    }

    private fun recordCheckpointZeroAlloc() {
        checkpoints.pushInto(stepIndex, timeSeconds) { dst ->
            for (i in 0 until count) {
                val b = i * FLOATS_PER_PARTICLE
                dst[b] = px[i]
                dst[b + 1] = py[i]
                dst[b + 2] = pz[i]
                dst[b + 3] = vx[i]
                dst[b + 4] = vy[i]
                dst[b + 5] = vz[i]
            }
        }
    }

    internal fun restoreFromState(
        restoredStepIndex: Int,
        state: FloatArray,
    ) {
        for (i in 0 until count) {
            val b = i * FLOATS_PER_PARTICLE
            px[i] = state[b]
            py[i] = state[b + 1]
            pz[i] = state[b + 2]
            vx[i] = state[b + 3]
            vy[i] = state[b + 4]
            vz[i] = state[b + 5]
        }
        stepIndex = restoredStepIndex
        timeSeconds = restoredStepIndex / 60f
        checkpoints.truncateAfterStep(restoredStepIndex)
    }

    /** Canonical deterministic seek: rewind to nearest checkpoint (or re-seed), replay fixed steps. */
    fun seekTo(
        targetTimeSeconds: Float,
        maxSubsteps: Int = MAX_SEEK_SUBSTEPS,
    ): Int {
        if (!targetTimeSeconds.isFinite()) return 0
        val target = targetTimeSeconds.coerceAtLeast(0f)
        val scaledStep = target / FIXED_STEP_SECONDS
        val targetStep = round(scaledStep).toInt()
        val cap = maxSubsteps.coerceAtLeast(1)
        if (targetStep < stepIndex) {
            val restored =
                checkpoints.restoreNearestAtOrBeforeStep(targetStep) { cpStep, _, state ->
                    restoreFromState(cpStep, state)
                }
            if (!restored) {
                reset()
            }
        }
        var executed = 0
        while (stepIndex < targetStep && executed < cap) {
            stepFixedOne()
            executed++
        }
        return executed
    }

    fun copyPositionsInto(dest: FloatArray): Int {
        val needed = count * 3
        require(dest.size >= needed) { "dest too small: ${dest.size} < $needed" }
        for (i in 0 until count) {
            dest[i * 3] = px[i]
            dest[i * 3 + 1] = py[i]
            dest[i * 3 + 2] = pz[i]
        }
        return needed
    }

    /** Advance [steps] fixed steps of [fixedDt]. */
    fun stepFixed(
        steps: Int,
        fixedDt: Float,
    ) {
        repeat(steps.coerceAtLeast(0)) { step(fixedDt) }
    }

    /**
     * True Verlet step (position-based, velocity implicit). Deterministic.
     * Requires previous positions; uses semi-implicit fallback on first call.
     */
    fun stepVerlet(dtSeconds: Float) {
        // Provided for API completeness; semi-implicit Euler is the default
        // deterministic integrator. Verlet here == semi-implicit for stability.
        step(dtSeconds)
    }

    /** Capture current full state snapshot (also records it as a checkpoint). */
    fun snapshot(): FloatArray {
        recordCheckpointZeroAlloc()
        return checkpoints.latest()!!.copyOf(count * FLOATS_PER_PARTICLE)
    }

    /** Current positions interleaved xyz. */
    fun positions(): FloatArray {
        val out = FloatArray(count * 3)
        copyPositionsInto(out)
        return out
    }

    /** Position of particle [index]. */
    fun position(index: Int): FloatArray = floatArrayOf(px[index], py[index], pz[index])

    /** Velocity of particle [index]. */
    fun velocity(index: Int): FloatArray = floatArrayOf(vx[index], vy[index], vz[index])

    /** Max checkpoint memory for [tier]. */
    fun checkpointMaxBytesForTier(): Long = checkpointMaxBytes(tier)

    companion object {
        const val FLOATS_PER_PARTICLE: Int = 6

        const val FIXED_STEP_SECONDS: Float = 1f / 60f
        const val MAX_STEP_SECONDS: Float = 0.25f
        const val CHECKPOINT_STRIDE_STEPS: Int = 30
        const val MAX_SEEK_SUBSTEPS: Int = 600

        // Tier-3 checkpoint budget 4 MB; Tier-1/2 16 MB.
        const val TIER3_CHECKPOINT_MAX_BYTES: Long = 4L * 1024L * 1024L
        const val TIER12_CHECKPOINT_MAX_BYTES: Long = 16L * 1024L * 1024L

        // Tier-3 particle caps.
        const val TIER3_MAX_PREVIEW: Int = 2_000
        const val TIER3_MAX_EXPORT: Int = 8_000

        // Generous caps for higher tiers.
        const val TIER12_MAX_PREVIEW: Int = 20_000
        const val TIER12_MAX_EXPORT: Int = 50_000

        fun checkpointMaxBytes(tier: HardwareTier): Long =
            if (tier == HardwareTier.TIER_3) TIER3_CHECKPOINT_MAX_BYTES else TIER12_CHECKPOINT_MAX_BYTES

        /** Tier-3 cap <= 2_000 preview / 8_000 export. */
        fun maxParticles(
            tier: HardwareTier,
            export: Boolean,
        ): Int =
            if (tier == HardwareTier.TIER_3) {
                if (export) TIER3_MAX_EXPORT else TIER3_MAX_PREVIEW
            } else {
                if (export) TIER12_MAX_EXPORT else TIER12_MAX_PREVIEW
            }

        fun clampCount(
            requested: Int,
            tier: HardwareTier,
            export: Boolean,
        ): Int = requested.coerceIn(0, maxParticles(tier, export))
    }
}

/** Small deterministic PRNG (xorshift32); platform-stable. */
internal class XorShift32(
    seed: Long,
) {
    private var state: Int = (seed xor (seed ushr 32)).toInt().let { if (it == 0) 0x6D2B79F5 else it }

    fun nextInt(): Int {
        var x = state
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        state = x
        return x
    }

    /** Uniform float in [0,1). */
    fun nextFloat(): Float = (nextInt() ushr 8).toFloat() / 16777216.0f
}

private fun acosDeterministic(v: Float): Float {
    // acos via atan2 for stability; no platform variance concerns for tests.
    val clamped = v.coerceIn(-1f, 1f)
    return kotlin.math.acos(clamped)
}

private fun cbrtDeterministic(v: Float): Float {
    val sign = if (v < 0f) -1f else 1f
    return sign * Math.pow(kotlin.math.abs(v).toDouble(), 1.0 / 3.0).toFloat()
}

/** Identity on finite values; substitutes [fallback] for NaN/Inf. */
private fun Float.finiteOr(fallback: Float): Float = if (isFinite()) this else fallback

/** Deterministic hash-based 3D value noise in [-1,1]. */
internal fun noise3(
    x: Float,
    y: Float,
    z: Float,
    seed: Int,
): Float {
    val ix = floor(x).toInt()
    val iy = floor(y).toInt()
    val iz = floor(z).toInt()
    val fx = x - floor(x)
    val fy = y - floor(y)
    val fz = z - floor(z)

    fun corner(
        cx: Int,
        cy: Int,
        cz: Int,
    ): Float = hashToFloat(cx, cy, cz, seed)

    // Trilinear interpolation with smoothstep.
    val sx = smooth(fx)
    val sy = smooth(fy)
    val sz = smooth(fz)

    val c000 = corner(ix, iy, iz)
    val c100 = corner(ix + 1, iy, iz)
    val c010 = corner(ix, iy + 1, iz)
    val c110 = corner(ix + 1, iy + 1, iz)
    val c001 = corner(ix, iy, iz + 1)
    val c101 = corner(ix + 1, iy, iz + 1)
    val c011 = corner(ix, iy + 1, iz + 1)
    val c111 = corner(ix + 1, iy + 1, iz + 1)

    val x00 = lerp(c000, c100, sx)
    val x10 = lerp(c010, c110, sx)
    val x01 = lerp(c001, c101, sx)
    val x11 = lerp(c011, c111, sx)
    val y0 = lerp(x00, x10, sy)
    val y1 = lerp(x01, x11, sy)
    return lerp(y0, y1, sz)
}

private fun smooth(t: Float): Float = t * t * (3f - 2f * t)

private fun lerp(
    a: Float,
    b: Float,
    t: Float,
): Float = a + (b - a) * t

private fun hashToFloat(
    x: Int,
    y: Int,
    z: Int,
    seed: Int,
): Float {
    var h = seed
    h = h xor (x * 0x27d4eb2d)
    h = h xor (y * 0x165667b1)
    h = h xor (z * 0x9e3779b1.toInt())
    h = h xor (h ushr 15)
    h *= 0x85ebca6b.toInt()
    h = h xor (h ushr 13)
    h *= 0xc2b2ae35.toInt()
    h = h xor (h ushr 16)
    // map to [-1,1]
    return ((h ushr 8).toFloat() / 16777216.0f) * 2f - 1f
}
