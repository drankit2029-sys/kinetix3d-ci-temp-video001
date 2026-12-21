/*
 * Kinetix3D Studio — :ui-studio
 * Layer-1 3D camera gesture overlay for the Filament stage surface.
 *
 * ONE unified awaitEachGesture:
 *  - 1 finger  -> orbit (yaw / pitch, pitch clamped to ±89°)
 *  - 2 fingers -> centroid pan + pinch dolly (or FOV when fovAdjustmentMode)
 *  - single tap -> focus callback
 *
 * The camera lives in a non-delegated MutableState read only from the draw
 * phase, so 60 Hz gestures never recompose the parent or this overlay.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.theme.LocalKinetixColors
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Layer-1 camera gesture overlay. Place inside a Box; applies
 * `Modifier.matchParentSize()` so it never affects layout.
 *
 * @param initialCamera starting camera state
 * @param fovAdjustmentMode pinch adjusts FOV instead of dolly
 * @param onCameraDelta imperative per-event delta (never forces parent recomposition)
 * @param onCameraChanged imperative full camera snapshot
 * @param onTransientOverridesChanged true while a gesture owns the camera, false on release
 * @param onSingleTapFocus single-tap focus point in local pixels
 * @param showGizmo draw the RGB orientation gizmo
 */
@Composable
fun BoxScope.Stage3DViewportOverlay(
    modifier: Modifier = Modifier,
    initialCamera: Stage3DCamera = Stage3DCamera(),
    fovAdjustmentMode: Boolean = false,
    onCameraDelta: (Stage3DCameraDelta) -> Unit = {},
    onCameraChanged: (Stage3DCamera) -> Unit = {},
    onTransientOverridesChanged: (Boolean) -> Unit = {},
    onSingleTapFocus: (Offset) -> Unit = {},
    showGizmo: Boolean = true,
) {
    val densityScale = LocalDensity.current.density
    // Non-delegated: read only inside the draw phase / pointer coroutine.
    val cameraState = remember { mutableStateOf(sanitizeCamera(initialCamera)) }

    // Settled snapshot for TalkBack: updated on release / external updates, never per frame.
    val settledCameraState = remember { mutableStateOf(sanitizeCamera(initialCamera)) }
    var isDragging by remember { mutableStateOf(false) }
    var lastExternalCamera by remember { mutableStateOf(sanitizeCamera(initialCamera)) }
    val onCameraDeltaState = rememberUpdatedState(onCameraDelta)
    val onCameraChangedState = rememberUpdatedState(onCameraChanged)
    val onTransientState = rememberUpdatedState(onTransientOverridesChanged)
    val onTapState = rememberUpdatedState(onSingleTapFocus)

    // External resets/keyframes arriving mid-drag are applied once the drag ends
    // instead of being dropped (and never clobber an active drag).
    LaunchedEffect(initialCamera, isDragging) {
        if (!isDragging && initialCamera != lastExternalCamera && isFiniteCamera(initialCamera)) {
            cameraState.value = initialCamera
            settledCameraState.value = initialCamera
            lastExternalCamera = initialCamera
        }
    }

    fun commitCamera(
        delta: Stage3DCameraDelta,
        after: Stage3DCamera,
    ): Boolean {
        if (isDragging || !isFiniteCamera(after)) return false
        cameraState.value = after
        settledCameraState.value = after
        onCameraDeltaState.value(delta)
        onCameraChangedState.value(after)
        return true
    }

    fun orbitBy(drag: Offset): Boolean {
        val before = cameraState.value
        return commitCamera(
            delta = Stage3DViewportMath.orbitDelta(drag, sensitivity = 1f),
            after = Stage3DViewportMath.applyOrbit(before, drag, sensitivity = 1f),
        )
    }

    fun zoomBy(zoom: Float): Boolean {
        val before = cameraState.value
        return commitCamera(
            delta = Stage3DViewportMath.pinchDelta(zoom, fovAdjustmentMode),
            after = Stage3DViewportMath.applyPinch(before, zoom, fovAdjustmentMode),
        )
    }

    val gizmoColors = LocalKinetixColors.current
    Canvas(
        modifier =
            modifier
                .matchParentSize()
                .testTag("stage_3d_viewport_overlay")
                .semantics {
                    contentDescription = "3D stage viewport, drag to orbit, pinch to zoom"
                    testTagsAsResourceId = true
                    val c = settledCameraState.value
                    val yaw = if (c.yawDeg.isFinite()) c.yawDeg.roundToInt() else 0
                    val pitch = if (c.pitchDeg.isFinite()) c.pitchDeg.roundToInt() else 0
                    val safeDolly = if (c.dolly.isFinite() && c.dolly > 0f) c.dolly else 1f
                    val zoomSuffix =
                        if (fovAdjustmentMode) {
                            ", FOV ${if (c.fovDeg.isFinite()) c.fovDeg.roundToInt() else 45}°"
                        } else {
                            ", zoom ${String.format(Locale.US, "%.2f", 1f / safeDolly)}x"
                        }
                    stateDescription = "Yaw $yaw°, pitch $pitch°$zoomSuffix"
                    customActions =
                        listOf(
                            CustomAccessibilityAction("Orbit left") { orbitBy(Offset(-15f, 0f)) },
                            CustomAccessibilityAction("Orbit right") { orbitBy(Offset(15f, 0f)) },
                            CustomAccessibilityAction("Orbit up") { orbitBy(Offset(0f, -15f)) },
                            CustomAccessibilityAction("Orbit down") { orbitBy(Offset(0f, 15f)) },
                            CustomAccessibilityAction("Zoom in") {
                                zoomBy(if (fovAdjustmentMode) 0.8f else 1.25f)
                            },
                            CustomAccessibilityAction("Zoom out") {
                                zoomBy(if (fovAdjustmentMode) 1.2f else 0.8f)
                            },
                        )
                }.pointerInput(fovAdjustmentMode) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var maxPointers = 1
                        var maxTravelPx = 0f
                        val safeDownPosition = if (isFiniteOffset(down.position)) down.position else Offset.Zero
                        var lastCentroid = safeDownPosition
                        var lastSpan = 0f
                        var lastUptimeMs = down.uptimeMillis
                        isDragging = true
                        onTransientState.value(true)
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break
                                lastUptimeMs = event.changes.firstOrNull()?.uptimeMillis ?: lastUptimeMs
                                maxPointers = max(maxPointers, pressed.size)
                                val centroid = Stage3DViewportMath.centroid(pressed.map { it.position })
                                if (!isFiniteOffset(centroid)) continue
                                if (pressed.size >= 2) {
                                    val span = Stage3DViewportMath.span(pressed[0].position, pressed[1].position)
                                    if (lastSpan > 0f && span.isFinite() && span > 0f) {
                                        val zoom = Stage3DViewportMath.zoomRatio(lastSpan, span)
                                        if (zoom.isFinite() && zoom > 0f) {
                                            val panDrag = centroid - lastCentroid
                                            val before = cameraState.value
                                            val after =
                                                Stage3DViewportMath.applyPan(
                                                    Stage3DViewportMath.applyPinch(before, zoom, fovAdjustmentMode),
                                                    panDrag,
                                                )
                                            if (isFiniteCamera(after)) {
                                                cameraState.value = after
                                                onCameraDeltaState.value(
                                                    Stage3DViewportMath
                                                        .pinchDelta(zoom, fovAdjustmentMode)
                                                        .copy(
                                                            panDelta =
                                                                Stage3DViewportMath.panDelta(
                                                                    panDrag,
                                                                    before.dolly,
                                                                ),
                                                        ),
                                                )
                                                onCameraChangedState.value(after)
                                            }
                                        }
                                    }
                                    lastSpan = if (span.isFinite() && span > 0f) span else 0f
                                } else {
                                    lastSpan = 0f
                                    val drag = centroid - lastCentroid
                                    if (drag.x != 0f || drag.y != 0f) {
                                        val after = Stage3DViewportMath.applyOrbit(cameraState.value, drag)
                                        if (isFiniteCamera(after)) {
                                            cameraState.value = after
                                            onCameraDeltaState.value(Stage3DViewportMath.orbitDelta(drag))
                                            onCameraChangedState.value(after)
                                        }
                                    }
                                }
                                maxTravelPx = max(maxTravelPx, (centroid - safeDownPosition).getDistance())
                                lastCentroid = centroid
                                event.changes.forEach { change ->
                                    if (change.positionChanged()) change.consume()
                                }
                            }
                        } finally {
                            settledCameraState.value = sanitizeCamera(cameraState.value)
                            isDragging = false
                            onTransientState.value(false)
                        }
                        val isTap =
                            Stage3DViewportMath.isSingleTap(
                                maxPointerCount = maxPointers,
                                movementPx = maxTravelPx,
                                durationMs = lastUptimeMs - down.uptimeMillis,
                                density = densityScale,
                            )
                        if (isTap && isFiniteOffset(down.position)) onTapState.value(down.position)
                    }
                },
    ) {
        if (showGizmo) {
            val camera = cameraState.value
            val axisLengthPx = 26.dp.toPx()
            val strokePx = 2.5.dp.toPx()
            val effectiveAxisLengthPx =
                minOf(axisLengthPx, (size.minDimension * 0.5f - 4.dp.toPx()).coerceAtLeast(0f))
            val gizmoRadius = effectiveAxisLengthPx + 4.dp.toPx()
            if (size.minDimension >= 8.dp.toPx() && effectiveAxisLengthPx > 0f) {
                val origin =
                    Offset(
                        clampGizmoAxis(size.width - 40.dp.toPx(), gizmoRadius, size.width),
                        clampGizmoAxis(40.dp.toPx(), gizmoRadius, size.height),
                    )
                if (camera.yawDeg.isFinite() && camera.pitchDeg.isFinite()) {
                    val axes =
                        listOf(
                            Offset3D.X to gizmoColors.semanticDanger,
                            Offset3D.Y to gizmoColors.semanticSuccess,
                            Offset3D.Z to gizmoColors.accentPrimary,
                        )
                    axes.forEach { (axis, color) ->
                        val projected = Stage3DViewportMath.projectAxis(axis, camera.yawDeg, camera.pitchDeg)
                        val end = origin + projected * effectiveAxisLengthPx
                        drawLine(
                            color = color,
                            start = origin,
                            end = end,
                            strokeWidth = strokePx,
                            cap = StrokeCap.Round,
                        )
                        drawCircle(color = color, radius = 3.dp.toPx(), center = end)
                    }
                }
                drawCircle(color = gizmoColors.inkPrimary, radius = 2.dp.toPx(), center = origin)
            }
        }
    }
}

private fun isFiniteOffset(o: Offset): Boolean = o.x.isFinite() && o.y.isFinite()

private fun isFiniteCamera(c: Stage3DCamera): Boolean =
    c.yawDeg.isFinite() && c.pitchDeg.isFinite() && c.dolly.isFinite() && c.fovDeg.isFinite() &&
        isFiniteOffset(c.panOffset)

private fun sanitizeCamera(c: Stage3DCamera): Stage3DCamera {
    val defaults = Stage3DCamera()
    return Stage3DCamera(
        yawDeg = if (c.yawDeg.isFinite()) c.yawDeg else defaults.yawDeg,
        pitchDeg = if (c.pitchDeg.isFinite()) c.pitchDeg else defaults.pitchDeg,
        dolly = if (c.dolly.isFinite()) c.dolly else defaults.dolly,
        fovDeg = if (c.fovDeg.isFinite()) c.fovDeg else defaults.fovDeg,
        panOffset = if (isFiniteOffset(c.panOffset)) c.panOffset else defaults.panOffset,
    )
}

private fun clampGizmoAxis(
    value: Float,
    radius: Float,
    extent: Float,
): Float = if (extent < radius * 2f) extent / 2f else value.coerceIn(radius, (extent - radius).coerceAtLeast(radius))
