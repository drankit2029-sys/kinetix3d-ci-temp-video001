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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.theme.LocalKinetixColors
import kotlin.math.max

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
    val cameraState = remember { mutableStateOf(initialCamera) }
    var isDragging by remember { mutableStateOf(false) }
    var lastExternalCamera by remember { mutableStateOf(initialCamera) }
    val onCameraDeltaState = rememberUpdatedState(onCameraDelta)
    val onCameraChangedState = rememberUpdatedState(onCameraChanged)
    val onTransientState = rememberUpdatedState(onTransientOverridesChanged)
    val onTapState = rememberUpdatedState(onSingleTapFocus)

    // External resets/keyframes arriving mid-drag are applied once the drag ends
    // instead of being dropped (and never clobber an active drag).
    LaunchedEffect(initialCamera, isDragging) {
        if (!isDragging && initialCamera != lastExternalCamera) {
            cameraState.value = initialCamera
            lastExternalCamera = initialCamera
        }
    }

    val gizmoColors = LocalKinetixColors.current
    Canvas(
        modifier =
            modifier
                .matchParentSize()
                .semantics { contentDescription = "3D stage viewport, drag to orbit, pinch to zoom" }
                .pointerInput(fovAdjustmentMode) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var maxPointers = 1
                        var maxTravelPx = 0f
                        var lastCentroid = down.position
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
                                if (pressed.size >= 2) {
                                    val span = Stage3DViewportMath.span(pressed[0].position, pressed[1].position)
                                    if (lastSpan > 0f) {
                                        val zoom = Stage3DViewportMath.zoomRatio(lastSpan, span)
                                        val panDrag = centroid - lastCentroid
                                        val before = cameraState.value
                                        val after =
                                            Stage3DViewportMath.applyPan(
                                                Stage3DViewportMath.applyPinch(before, zoom, fovAdjustmentMode),
                                                panDrag,
                                            )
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
                                    lastSpan = span
                                } else {
                                    lastSpan = 0f
                                    val drag = centroid - lastCentroid
                                    if (drag.x != 0f || drag.y != 0f) {
                                        val after = Stage3DViewportMath.applyOrbit(cameraState.value, drag)
                                        cameraState.value = after
                                        onCameraDeltaState.value(Stage3DViewportMath.orbitDelta(drag))
                                        onCameraChangedState.value(after)
                                    }
                                }
                                maxTravelPx = max(maxTravelPx, (centroid - down.position).getDistance())
                                lastCentroid = centroid
                                event.changes.forEach { change ->
                                    if (change.positionChanged()) change.consume()
                                }
                            }
                        } finally {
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
                        if (isTap) onTapState.value(down.position)
                    }
                },
    ) {
        val camera = cameraState.value
        if (showGizmo) {
            val origin = Offset(size.width - 40.dp.toPx(), 40.dp.toPx())
            val axisLengthPx = 26.dp.toPx()
            val strokePx = 2.5.dp.toPx()
            val axes =
                listOf(
                    Offset3D.X to gizmoColors.semanticDanger,
                    Offset3D.Y to gizmoColors.semanticSuccess,
                    Offset3D.Z to gizmoColors.accentPrimary,
                )
            axes.forEach { (axis, color) ->
                val projected =
                    Stage3DViewportMath.projectAxis(axis, camera.yawDeg, camera.pitchDeg)
                val end = origin + projected * axisLengthPx
                drawLine(
                    color = color,
                    start = origin,
                    end = end,
                    strokeWidth = strokePx,
                    cap = StrokeCap.Round,
                )
                drawCircle(color = color, radius = 3.dp.toPx(), center = end)
            }
            drawCircle(color = gizmoColors.inkPrimary, radius = 2.dp.toPx(), center = origin)
        }
    }
}
