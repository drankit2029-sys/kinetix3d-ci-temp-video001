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
