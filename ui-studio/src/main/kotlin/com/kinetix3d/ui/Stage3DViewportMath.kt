/*
 * Kinetix3D Studio — :ui-studio
 * Pure-JVM 3D viewport camera math: orbit / pan / pinch dolly / FOV deltas,
 * pitch and zoom clamping, tap classification and the touch-target floors
 * consumed by [Stage3DViewportOverlay].
 *
 * Zero android.* imports so every function is unit-testable on the JVM.
 */

package com.kinetix3d.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/** Turntable camera state driven by the viewport gesture overlay. */
data class Stage3DCamera(
    val yawDeg: Float = 0f,
    val pitchDeg: Float = 0f,
    val dolly: Float = 1f,
    val fovDeg: Float = Stage3DViewportMath.DEFAULT_FOV_DEG,
    val panOffset: Offset = Offset.Zero,
)

/** Imperative per-event delta emitted to the 3D stage (no parent recomposition). */
data class Stage3DCameraDelta(
    val yawDeltaDeg: Float = 0f,
    val pitchDeltaDeg: Float = 0f,
    val panDelta: Offset = Offset.Zero,
    val dollyFactor: Float = 1f,
    val fovDeltaDeg: Float = 0f,
)

/** Pure camera math + gesture constants for the 3D stage overlay. */
object Stage3DViewportMath {
    /** Absolute touch-target floor (dp) from StudioWindowLayout.kt:58,71. */
    const val ABSOLUTE_TOUCH_FLOOR_DP = 24f

    /** Primary touch target (dp) on COMPACT_PORTRAIT / foldable / desktop. */
    const val PRIMARY_TOUCH_FLOOR_DP = 44f

    /** Primary touch target (dp) on COMPACT_LANDSCAPE (TASK-013D: raised to the 44.dp floor). */
    const val COMPACT_LANDSCAPE_TOUCH_FLOOR_DP = 44f

    /** Degrees of yaw per dp of horizontal drag. */
    const val ORBIT_DEG_PER_DP = 0.45f

    /** Degrees of FOV change per unit of pinch zoom in FOV mode. */
    const val FOV_DEG_PER_ZOOM_UNIT = 30f

    const val MIN_PITCH_DEG = -89f
    const val MAX_PITCH_DEG = 89f
    const val MIN_DOLLY = 0.25f
    const val MAX_DOLLY = 8f
    const val MIN_FOV_DEG = 10f
    const val MAX_FOV_DEG = 120f
    const val DEFAULT_FOV_DEG = 45f

    /** Max tap travel (dp) before it becomes a drag. */
    const val TAP_SLOP_DP = 8f

    /** Max tap duration (ms) before it is rejected. */
    const val TAP_MAX_DURATION_MS = 250L

    /** Clamps pitch to (-90°, 90°) so the turntable never flips. */
    fun clampPitch(pitchDeg: Float): Float {
        if (!pitchDeg.isFinite()) return 0f
        return pitchDeg.coerceIn(MIN_PITCH_DEG, MAX_PITCH_DEG)
    }

    /** Clamps dolly distance multiplier. */
    fun clampDolly(dolly: Float): Float {
        if (!dolly.isFinite()) return 1f
        return dolly.coerceIn(MIN_DOLLY, MAX_DOLLY)
    }

    /** Clamps vertical field of view. */
    fun clampFov(fovDeg: Float): Float {
        if (!fovDeg.isFinite()) return DEFAULT_FOV_DEG
        return fovDeg.coerceIn(MIN_FOV_DEG, MAX_FOV_DEG)
    }

    /** Wraps yaw into (-180°, 180°]. */
    fun normalizeYaw(yawDeg: Float): Float {
        if (!yawDeg.isFinite()) return 0f
        var wrapped = yawDeg % 360f
        if (wrapped <= -180f) wrapped += 360f
        if (wrapped > 180f) wrapped -= 360f
        return wrapped
    }

    /**
     * 1-finger orbit: horizontal drag yaws, vertical drag pitches.
     * Dragging down lowers the camera (negative pitch).
     */
    fun orbitDelta(
        drag: Offset,
        sensitivity: Float = ORBIT_DEG_PER_DP,
    ): Stage3DCameraDelta {
        if (!drag.x.isFinite() || !drag.y.isFinite()) return Stage3DCameraDelta()
        val gain = if (sensitivity.isFinite()) sensitivity else ORBIT_DEG_PER_DP
        return Stage3DCameraDelta(
            yawDeltaDeg = drag.x * gain,
            pitchDeltaDeg = -drag.y * gain,
        )
    }

    /** Applies a 1-finger orbit drag to [camera] with pitch/yaw clamping. */
    fun applyOrbit(
        camera: Stage3DCamera,
        drag: Offset,
        sensitivity: Float = ORBIT_DEG_PER_DP,
    ): Stage3DCamera {
        val delta = orbitDelta(drag, sensitivity)
        return camera.copy(
            yawDeg = normalizeYaw(camera.yawDeg + delta.yawDeltaDeg),
            pitchDeg = clampPitch(camera.pitchDeg + delta.pitchDeltaDeg),
        )
    }

    /**
     * 2-finger pan: screen-space centroid delta divided by dolly so panning
     * stays proportional when zoomed in.
     */
    fun panDelta(
        drag: Offset,
        dolly: Float,
    ): Offset {
        if (!drag.x.isFinite() || !drag.y.isFinite()) return Offset.Zero
        val distance = clampDolly(dolly)
        return Offset(drag.x / distance, drag.y / distance)
    }

    /**
     * 2-finger pinch. [zoom] is the frame-to-frame span ratio (1 = no change).
     * Default mode dollies; [adjustFov] rotates the FOV instead.
     */
    fun pinchDelta(
        zoom: Float,
        adjustFov: Boolean = false,
    ): Stage3DCameraDelta {
        if (!zoom.isFinite() || zoom <= 0f) return Stage3DCameraDelta()
        return if (adjustFov) {
            Stage3DCameraDelta(fovDeltaDeg = (zoom - 1f) * FOV_DEG_PER_ZOOM_UNIT)
        } else {
            Stage3DCameraDelta(dollyFactor = 1f / zoom)
        }
    }

    /** Applies pinch [zoom] to [camera] (dolly by default, FOV when [adjustFov]). */
    fun applyPinch(
        camera: Stage3DCamera,
        zoom: Float,
        adjustFov: Boolean = false,
    ): Stage3DCamera {
        if (!zoom.isFinite() || zoom <= 0f) return camera
        return if (adjustFov) {
            camera.copy(fovDeg = clampFov(camera.fovDeg + (zoom - 1f) * FOV_DEG_PER_ZOOM_UNIT))
        } else {
            camera.copy(dolly = clampDolly(camera.dolly / zoom))
        }
    }

    /** Applies a 2-finger pan centroid drag to [camera] (dolly-scaled). */
    fun applyPan(
        camera: Stage3DCamera,
        drag: Offset,
    ): Stage3DCamera = camera.copy(panOffset = camera.panOffset + panDelta(drag, camera.dolly))

    /**
     * Primary touch target for the viewport chrome, derived from the shared
     * adaptive layout metrics and floored at 44.dp on ALL 5 form factors
     * including COMPACT_LANDSCAPE (TASK-P0D §2.3/§3.5).
     */
    fun touchTarget(
        layoutMode: StudioLayoutMode,
        heightDp: Int,
    ): Dp {
        val metrics = studioLayoutMetrics(layoutMode, heightDp)
        return metrics.minTouchTarget
            .coerceAtLeast(ABSOLUTE_TOUCH_FLOOR_DP.dp)
            .coerceAtLeast(PRIMARY_TOUCH_FLOOR_DP.dp)
    }

    /** True when [size] satisfies the adaptive floor for the form factor. */
    fun isTouchTargetCompliant(
        size: Dp,
        layoutMode: StudioLayoutMode,
        heightDp: Int,
    ): Boolean = size >= touchTarget(layoutMode, heightDp) && size >= ABSOLUTE_TOUCH_FLOOR_DP.dp

    /** True when a release is a single tap (no multi-touch, small travel, short). */
    fun isSingleTap(
        maxPointerCount: Int,
        movementPx: Float,
        durationMs: Long,
        density: Float,
    ): Boolean {
        if (maxPointerCount > 1) return false
        if (durationMs > TAP_MAX_DURATION_MS) return false
        val d = if (density.isFinite() && density > 0f) density else 1f
        val slopPx = TAP_SLOP_DP * d
        return movementPx.isFinite() && movementPx <= slopPx
    }

    /** Distance between two pointers (pinch span). */
    fun span(
        a: Offset,
        b: Offset,
    ): Float = hypot(a.x - b.x, a.y - b.y)

    /** Frame-to-frame pinch ratio, guarded against zero/degenerate spans. */
    fun zoomRatio(
        previousSpan: Float,
        currentSpan: Float,
    ): Float {
        if (!previousSpan.isFinite() || previousSpan <= 0f) return 1f
        if (!currentSpan.isFinite() || currentSpan <= 0f) return 1f
        return (currentSpan / previousSpan).coerceIn(0.05f, 20f)
    }

    const val CAMERA_ORBIT_DISTANCE = 5f
    const val PAN_WORLD_UNITS_PER_DP = 0.01f

    private fun finiteOrZero(value: Float): Float = if (value.isFinite()) value else 0f

    /** TASK-060: column-major P * V for the turntable camera; [out] stays strictly finite. */
    fun buildViewProjectionMatrix(
        camera: Stage3DCamera,
        aspectRatio: Float,
        nearPlane: Float = 0.1f,
        farPlane: Float = 100f,
        out: FloatArray = FloatArray(16),
    ): FloatArray {
        if (out.size < 16) {
            out.fill(0f)
            for (index in 0 until out.size step 5) out[index] = 1f
            return out
        }
        val aspect = if (aspectRatio.isFinite() && aspectRatio > 0f) aspectRatio else 1f
        val near = if (nearPlane.isFinite()) nearPlane.coerceAtLeast(0.01f) else 0.1f
        val far = if (farPlane.isFinite()) farPlane.coerceAtLeast(near + 0.1f) else near + 100f
        val yaw = Math.toRadians(normalizeYaw(camera.yawDeg).toDouble())
        val pitch = Math.toRadians(clampPitch(camera.pitchDeg).toDouble())
        val halfFov = Math.toRadians(clampFov(camera.fovDeg).toDouble() / 2.0)
        val distance = clampDolly(camera.dolly) * CAMERA_ORBIT_DISTANCE
        val cosPitch = kotlin.math.cos(pitch).toFloat()
        val sinPitch = kotlin.math.sin(pitch).toFloat()
        val cosYaw = kotlin.math.cos(yaw).toFloat()
        val sinYaw = kotlin.math.sin(yaw).toFloat()
        val targetX = (if (camera.panOffset.x.isFinite()) camera.panOffset.x else 0f) * PAN_WORLD_UNITS_PER_DP
        val targetY = -(if (camera.panOffset.y.isFinite()) camera.panOffset.y else 0f) * PAN_WORLD_UNITS_PER_DP
        val eyeX = targetX + distance * cosPitch * sinYaw
        val eyeY = targetY + distance * sinPitch
        val eyeZ = distance * cosPitch * cosYaw
        // Orthonormal turntable basis; pitch is clamped to +/-89 so cosPitch > 0.
        val fX = -cosPitch * sinYaw
        val fY = -sinPitch
        val fZ = -cosPitch * cosYaw
        val uX = -sinYaw * sinPitch
        val uY = cosPitch
        val uZ = -cosYaw * sinPitch
        val view = FloatArray(16)
        view[0] = cosYaw
        view[1] = uX
        view[2] = -fX
        view[5] = uY
        view[6] = -fY
        view[8] = -sinYaw
        view[9] = uZ
        view[10] = -fZ
        view[12] = -(cosYaw * eyeX - sinYaw * eyeZ)
        view[13] = -(uX * eyeX + uY * eyeY + uZ * eyeZ)
        view[14] = fX * eyeX + fY * eyeY + fZ * eyeZ
        view[15] = 1f
        val focal = (1.0 / kotlin.math.tan(halfFov)).toFloat()
        val zScale = (far + near) / (near - far)
        val zOffset = 2f * far * near / (near - far)
        for (column in 0 until 4) {
            val base = column * 4
            val vx = view[base]
            val vy = view[base + 1]
            val vz = view[base + 2]
            val vw = view[base + 3]
            out[base] = finiteOrZero(focal / aspect * vx)
            out[base + 1] = finiteOrZero(focal * vy)
            out[base + 2] = finiteOrZero(zScale * vz + zOffset * vw)
            out[base + 3] = finiteOrZero(-vz)
        }
        return out
    }

    /** TASK-060: world point -> top-down viewport pixels, or null when clipped/behind. */
    fun projectPointToViewport(
        worldX: Float,
        worldY: Float,
        worldZ: Float,
        viewProjection: FloatArray,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
    ): Offset? {
        if (!worldX.isFinite() || !worldY.isFinite() || !worldZ.isFinite()) return null
        if (viewProjection.size < 16) return null
        if (!viewportWidthPx.isFinite() || viewportWidthPx <= 0f) return null
        if (!viewportHeightPx.isFinite() || viewportHeightPx <= 0f) return null
        val m = viewProjection
        val clipX = m[0] * worldX + m[4] * worldY + m[8] * worldZ + m[12]
        val clipY = m[1] * worldX + m[5] * worldY + m[9] * worldZ + m[13]
        val clipW = m[3] * worldX + m[7] * worldY + m[11] * worldZ + m[15]
        if (!clipW.isFinite() || clipW <= 1e-5f) return null
        val ndcX = clipX / clipW
        val ndcY = clipY / clipW
        if (!ndcX.isFinite() || !ndcY.isFinite()) return null
        val screenX = (ndcX * 0.5f + 0.5f) * viewportWidthPx
        val screenY = (1f - (ndcY * 0.5f + 0.5f)) * viewportHeightPx
        if (!screenX.isFinite() || !screenY.isFinite()) return null
        return Offset(screenX, screenY)
    }

    /** Centroid of pressed pointer positions. */
    fun centroid(positions: List<Offset>): Offset {
        if (positions.isEmpty()) return Offset.Zero
        var x = 0f
        var y = 0f
        positions.forEach {
            x += it.x
            y += it.y
        }
        val count = positions.size
        return Offset(x / count, y / count)
    }

    /** Smallest distance from [point] to [positions], used for tap slop. */
    fun maxTravel(
        start: Offset,
        current: Offset,
    ): Float = (current - start).getDistance()

    /** Axis end point for the RGB gizmo, projected by yaw/pitch. */
    fun projectAxis(
        axis: Offset3D,
        yawDeg: Float,
        pitchDeg: Float,
    ): Offset {
        val yaw = Math.toRadians(yawDeg.toDouble())
        val pitch = Math.toRadians(pitchDeg.toDouble())
        val cosYaw = kotlin.math.cos(yaw).toFloat()
        val sinYaw = kotlin.math.sin(yaw).toFloat()
        val cosPitch = kotlin.math.cos(pitch).toFloat()
        val sinPitch = kotlin.math.sin(pitch).toFloat()
        val x1 = axis.x * cosYaw + axis.z * sinYaw
        val z1 = -axis.x * sinYaw + axis.z * cosYaw
        val y2 = axis.y * cosPitch - z1 * sinPitch
        return Offset(x1, -y2)
    }

    /** Shortest visible axis length for the orientation gizmo. */
    fun gizmoAxisLength(
        projected: Offset,
        maxLengthPx: Float,
        minLengthPx: Float,
    ): Float {
        val length = projected.getDistance()
        if (!length.isFinite()) return minLengthPx
        return min(maxLengthPx, minLengthPx + length * (maxLengthPx - minLengthPx))
    }

    /** Absolute distance helper kept for symmetric delta assertions. */
    fun absDistance(a: Offset): Float = abs(a.x) + abs(a.y)
}

/** Minimal 3-component vector (avoids an engine-render dependency in :ui-studio math). */
data class Offset3D(
    val x: Float,
    val y: Float,
    val z: Float,
) {
    companion object {
        val X = Offset3D(1f, 0f, 0f)
        val Y = Offset3D(0f, 1f, 0f)
        val Z = Offset3D(0f, 0f, 1f)
    }
}
