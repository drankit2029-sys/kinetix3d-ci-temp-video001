/*
 * Kinetix3D Studio — engine-render
 * Phase 6B 3D camera controller. Pure-Kotlin orbit / dolly / FOV math; optional
 * Filament application. No android.*.
 */

package com.kinetix3d.render.stage3d

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Orbit + dolly + FOV camera state. */
data class Camera3DState(
    val fovDegrees: Float = 60f,
    val orbitYawDegrees: Float = 0f,
    val orbitPitchDegrees: Float = 0f,
    /** Camera dolly distance offset; positive moves camera out. */
    val dolly: Float = 0f,
    /** Orbit target (world). */
    val targetX: Float = 0f,
    val targetY: Float = 0f,
    val targetZ: Float = 0f,
    /** Base camera distance from target. */
    val baseDistance: Float = 3f,
    val near: Float = 0.01f,
    val far: Float = 1000f,
)

class Camera3DController(
    initial: Camera3DState = Camera3DState(),
) {
    var state: Camera3DState = initial
        private set

    fun setFov(degrees: Float): Camera3DController =
        apply { state = state.copy(fovDegrees = degrees.finiteOr(state.fovDegrees).coerceIn(1f, 179f)) }

    fun orbit(
        yawDeltaDegrees: Float,
        pitchDeltaDegrees: Float,
    ): Camera3DController =
        apply {
            val pitch =
                (state.orbitPitchDegrees + pitchDeltaDegrees.finiteOr(0f)).coerceIn(-89f, 89f)
            val yaw = state.orbitYawDegrees + yawDeltaDegrees.finiteOr(0f)
            state = state.copy(orbitYawDegrees = yaw, orbitPitchDegrees = pitch)
        }

    fun setOrbit(
        yawDegrees: Float,
        pitchDegrees: Float,
    ): Camera3DController =
        apply {
            state =
                state.copy(
                    orbitYawDegrees = yawDegrees.finiteOr(state.orbitYawDegrees),
                    orbitPitchDegrees = pitchDegrees.finiteOr(state.orbitPitchDegrees).coerceIn(-89f, 89f),
                )
        }

    fun dollyBy(delta: Float): Camera3DController =
        apply { state = state.copy(dolly = state.dolly + delta.finiteOr(0f)) }

    fun dollyTo(distanceOffset: Float): Camera3DController =
        apply { state = state.copy(dolly = distanceOffset.finiteOr(state.dolly)) }

    /** Auto-frame a model bounds sphere; dolly resets to 0f (TASK-P0D §2.1). */
    fun frameBounds(
        center: FloatArray,
        halfExtent: FloatArray,
    ): Camera3DController =
        apply {
            val cx = center.getOrElse(0) { 0f }.finiteOr(0f)
            val cy = center.getOrElse(1) { 0f }.finiteOr(0f)
            val cz = center.getOrElse(2) { 0f }.finiteOr(0f)
            val hx = halfExtent.getOrElse(0) { 0f }.finiteOr(0f)
            val hy = halfExtent.getOrElse(1) { 0f }.finiteOr(0f)
            val hz = halfExtent.getOrElse(2) { 0f }.finiteOr(0f)
            val radius = sqrt(hx * hx + hy * hy + hz * hz).finiteOr(0.1f).coerceAtLeast(0.1f)
            val sinHalf = sin(Math.toRadians(state.fovDegrees.coerceIn(1f, 179f) * 0.5).toFloat()).coerceAtLeast(0.01f)
            val baseDistance = (radius / sinHalf).coerceAtLeast(radius * 1.5f) * 1.25f
            state =
                state.copy(
                    targetX = cx,
                    targetY = cy,
                    targetZ = cz,
                    baseDistance = baseDistance,
                    dolly = 0f,
                    near = (baseDistance - radius * 3f).coerceAtLeast(0.01f),
                    far = (baseDistance + radius * 10f).coerceAtLeast(50f),
                )
        }

    /** Set clip planes (inspector overrides around the auto-framed defaults). */
    fun setClipPlanes(
        near: Float,
        far: Float,
    ): Camera3DController =
        apply {
            val safeNear = near.finiteOr(state.near).coerceAtLeast(0.001f)
            state =
                state.copy(
                    near = safeNear,
                    far = far.finiteOr(state.far).coerceAtLeast(safeNear * 1.01f),
                )
        }

    /** Effective camera distance from target. */
    fun distance(): Float = (state.baseDistance + state.dolly).finiteOr(3f).coerceAtLeast(0.001f)

    /** World-space eye position. */
    fun eyePosition(): FloatArray {
        val yaw = state.orbitYawDegrees * DEG2RAD
        val pitch = state.orbitPitchDegrees * DEG2RAD
        val d = distance()
        val cp = cos(pitch)
        return floatArrayOf(
            state.targetX + d * cp * sin(yaw),
            state.targetY + d * sin(pitch),
            state.targetZ + d * cp * cos(yaw),
        )
    }

    fun target(): FloatArray = floatArrayOf(state.targetX, state.targetY, state.targetZ)

    /** Column-major view matrix. */
    fun viewMatrix(): FloatArray = lookAt(eyePosition(), target(), floatArrayOf(0f, 1f, 0f))

    /** Column-major perspective projection. */
    fun projectionMatrix(aspect: Float): FloatArray =
        perspective(state.fovDegrees, aspect.coerceAtLeast(1e-4f), state.near, state.far)

    /** Apply to a Filament camera. */
    fun applyToFilament(
        camera: com.google.android.filament.Camera,
        aspect: Double,
    ) {
        val eye = eyePosition()
        val safeAspect = if (aspect.isFinite()) aspect.coerceAtLeast(1e-4) else 1.0
        camera.lookAt(
            eye[0].finiteOr(0f).toDouble(),
            eye[1].finiteOr(0f).toDouble(),
            eye[2].finiteOr(0f).toDouble(),
            state.targetX.finiteOr(0f).toDouble(),
            state.targetY.finiteOr(0f).toDouble(),
            state.targetZ.finiteOr(0f).toDouble(),
            0.0,
            1.0,
            0.0,
        )
        camera.setProjection(
            state.fovDegrees
                .finiteOr(60f)
                .coerceIn(1f, 179f)
                .toDouble(),
            safeAspect,
            state.near
                .finiteOr(0.01f)
                .coerceAtLeast(1e-4f)
                .toDouble(),
            state.far
                .finiteOr(1000f)
                .coerceAtLeast(state.near.finiteOr(0.01f) * 1.01f)
                .toDouble(),
            com.google.android.filament.Camera.Fov.VERTICAL,
        )
    }

    companion object {
        const val DEG2RAD: Float = (PI / 180.0).toFloat()

        /** Column-major look-at view matrix (always strictly orthonormal). */
        fun lookAt(
            eye: FloatArray,
            center: FloatArray,
            up: FloatArray,
        ): FloatArray {
            var fx = center[0] - eye[0]
            var fy = center[1] - eye[1]
            var fz = center[2] - eye[2]
            val flen = sqrt(fx * fx + fy * fy + fz * fz)
            if (!flen.isFinite() || flen < 1e-6f) {
                // eye == center (or non-finite): canonical forward.
                fx = 0f
                fy = 0f
                fz = -1f
            } else {
                fx /= flen
                fy /= flen
                fz /= flen
            }
            // s = f x up
            var sx = fy * up[2] - fz * up[1]
            var sy = fz * up[0] - fx * up[2]
            var sz = fx * up[1] - fy * up[0]
            var slen = sqrt(sx * sx + sy * sy + sz * sz)
            if (!slen.isFinite() || slen < 1e-6f) {
                // f parallel to up: pick an orthogonal fallback up and recompute.
                val altUp = if (kotlin.math.abs(fy) < 0.9f) floatArrayOf(0f, 1f, 0f) else floatArrayOf(1f, 0f, 0f)
                sx = fy * altUp[2] - fz * altUp[1]
                sy = fz * altUp[0] - fx * altUp[2]
                sz = fx * altUp[1] - fy * altUp[0]
                slen = sqrt(sx * sx + sy * sy + sz * sz)
            }
            if (!slen.isFinite() || slen < 1e-6f) {
                sx = 1f
                sy = 0f
                sz = 0f
            } else {
                sx /= slen
                sy /= slen
                sz /= slen
            }
            // u = s x f
            val ux = sy * fz - sz * fy
            val uy = sz * fx - sx * fz
            val uz = sx * fy - sy * fx
            return floatArrayOf(
                sx,
                ux,
                -fx,
                0f,
                sy,
                uy,
                -fy,
                0f,
                sz,
                uz,
                -fz,
                0f,
                -(sx * eye[0] + sy * eye[1] + sz * eye[2]),
                -(ux * eye[0] + uy * eye[1] + uz * eye[2]),
                (fx * eye[0] + fy * eye[1] + fz * eye[2]),
                1f,
            )
        }

        /** Column-major perspective projection (OpenGL NDC). */
        fun perspective(
            fovDegrees: Float,
            aspect: Float,
            near: Float,
            far: Float,
        ): FloatArray {
            val safeFov = fovDegrees.finiteOr(60f).coerceIn(1f, 179f)
            val safeAspect = aspect.finiteOr(1f).coerceAtLeast(1e-4f)
            val safeNear = near.finiteOr(0.01f).coerceAtLeast(1e-4f)
            val safeFar = far.finiteOr(1000f).coerceAtLeast(safeNear * 1.01f)
            val f = 1f / tan(safeFov * DEG2RAD / 2f)
            val rangeInv = 1f / (safeNear - safeFar)
            return floatArrayOf(
                f / safeAspect,
                0f,
                0f,
                0f,
                0f,
                f,
                0f,
                0f,
                0f,
                0f,
                (safeFar + safeNear) * rangeInv,
                -1f,
                0f,
                0f,
                2f * safeFar * safeNear * rangeInv,
                0f,
            )
        }
    }
}

private fun Float.finiteOr(fallback: Float): Float = if (isFinite()) this else fallback
