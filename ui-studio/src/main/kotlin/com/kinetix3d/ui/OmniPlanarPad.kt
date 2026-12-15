package com.kinetix3d.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.TransientMutationManager
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.platform.api.AndroidHapticsAndInputApiManager
import com.kinetix3d.platform.api.HapticsAndInputApiManager
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioShapeTokens

/** Remember a platform [HapticsAndInputApiManager] (falls back to a no-op off-device). */
@Composable
fun rememberHapticsAndInputApiManager(): HapticsAndInputApiManager {
    val context = LocalContext.current
    return remember {
        runCatching { AndroidHapticsAndInputApiManager(context.applicationContext) }
            .getOrElse { NoopHapticsAndInputApiManager }
    }
}

/** No-op haptics for previews / JVM. */
object NoopHapticsAndInputApiManager : HapticsAndInputApiManager {
    override fun tickVernierDetent(intensity: Float) {}

    override fun clickKeyframeSnap() {}
}

/** Gesture-local mutable state; plain holder (no recomposition per 120 Hz move). */
private class PadState {
    var anchorX = 0f
    var anchorY = 0f
    var downRawX = 0f
    var downRawY = 0f
    var rawAccumDxPx = 0f
    var rawAccumDyPx = 0f
    var accX = 0f
    var accY = 0f
    var lastCount = 0

    /** Compose state so Canvas redraws immediately on axis-lock changes. */
    var axisLock by mutableStateOf(AxisLock.NONE)
    var lockHapticFired = false
    var twoFinger = false
}

/**
 * Multi-touch planar pad.
 *
 * - 1-finger drag: `1.0f / canvasZoom.coerceAtLeast(0.1f)` sensitivity.
 * - Adding/releasing a 2nd finger engages/releases the **0.1x Vernier** gear
 *   seamlessly by re-anchoring pointer deltas on pointer-count transitions with
 *   **zero anchor jump**.
 * - ±8° **magnetic axis lock** once travel reaches 12.dp; breaks out to
 *   [AxisLock.NONE] past 28.dp perpendicular excursion; cyan `#22D3EE` axis
 *   guide while locked; `haptics.clickKeyframeSnap()` on engage.
 * - Emits **2-arg** [OverrideKey]s via [TransientMutationManager.setBatch]
 *   (`transform.pos.x`/`transform.pos.y` for clips, `paramKey` + `"$paramKey.y"`
 *   for Vec2 node params), invokes [onTransientOverridesChanged] imperatively,
 *   and commits **one** undo/WAL mutation on pointer up via
 *   [TransientMutationManager.commit].
 *
 * `x`, `y`, `onDelta`, `modifier` remain source-compatible with the skeleton;
 * everything new is optional.
 */
@Composable
fun OmniPlanarPad(
    x: Float,
    y: Float,
    onDelta: (dx: Float, dy: Float, twoFinger: Boolean) -> Unit = { _, _, _ -> },
    modifier: Modifier = Modifier,
    targetId: String = "",
    xPropertyPath: String = OmniTrackpadMath.CLIP_TRANSFORM_POS_X,
    yPropertyPath: String = OmniTrackpadMath.CLIP_TRANSFORM_POS_Y,
    canvasZoom: Float = 1f,
    transientMutationManager: TransientMutationManager = remember { TransientMutationManager() },
    hapticsAndInput: HapticsAndInputApiManager? = null,
    onTransientOverridesChanged: (TransientOverrideMap) -> Unit = {},
    onAxisLockChanged: (AxisLock) -> Unit = {},
    onTwoFingerGearChanged: (Boolean) -> Unit = {},
    onCommit: (Map<OverrideKey, Float>) -> Unit = {},
    /**
     * When set, target a **Vec2 node param** instead of clip transforms:
     * emits `OverrideKey(targetId, paramKey)` (X) + `OverrideKey(targetId, "$paramKey.y")`
     * (Y), matching `DagRenderExecutor.paramY(...)`. 2-arg keys only.
     */
    vec2ParamKey: String? = null,
    deltaScale: Float = 1f,
    uniformScaleLock: Boolean = false,
    onLiveReadout: (Float, Float) -> Unit = { _, _ -> },
    seedProvider: (() -> Pair<Float, Float>)? = null,
    /** Fired once when the last pointer lifts, even for untargeted (PEN) gestures. */
    onGestureEnd: () -> Unit = {},
) {
    val haptics = hapticsAndInput ?: rememberHapticsAndInputApiManager()
    val s = remember { PadState() }

    // effective 2-arg property paths
    val effXPropertyPath = vec2ParamKey ?: xPropertyPath
    val effYPropertyPath = vec2ParamKey?.let { OmniTrackpadMath.vec2YPropertyPath(it) } ?: yPropertyPath

    // live callbacks/values inside pointerInput without restarting the gesture handler
    val currentX by rememberUpdatedState(x)
    val currentY by rememberUpdatedState(y)
    val currentCanvasZoom by rememberUpdatedState(canvasZoom)
    val currentTargetId by rememberUpdatedState(targetId)
    val currentEffXPropertyPath by rememberUpdatedState(effXPropertyPath)
    val currentEffYPropertyPath by rememberUpdatedState(effYPropertyPath)
    val currentOnDelta by rememberUpdatedState(onDelta)
    val currentOnTransientOverridesChanged by rememberUpdatedState(onTransientOverridesChanged)
    val currentOnAxisLockChanged by rememberUpdatedState(onAxisLockChanged)
    val currentOnTwoFingerGearChanged by rememberUpdatedState(onTwoFingerGearChanged)
    val currentOnCommit by rememberUpdatedState(onCommit)
    val currentDeltaScale by rememberUpdatedState(deltaScale)
    val currentUniformScaleLock by rememberUpdatedState(uniformScaleLock)
    val currentOnLiveReadout by rememberUpdatedState(onLiveReadout)
    val currentSeedProvider by rememberUpdatedState(seedProvider)
    val currentOnGestureEnd by rememberUpdatedState(onGestureEnd)
    val currentHaptics by rememberUpdatedState(haptics)
    val currentTransientMutationManager by rememberUpdatedState(transientMutationManager)
    val colors = LocalKinetixColors.current

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                .background(colors.surfaceControl, RoundedCornerShape(StudioShapeTokens.radiusMd))
                .testTag("omni_planar_pad")
                .pointerInput(Unit) {
                    val engagePx = OmniTrackpadMath.AXIS_LOCK_ENGAGE_DP * density
                    val breakoutPx = OmniTrackpadMath.AXIS_LOCK_BREAKOUT_DP * density
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            val count = pressed.size
                            val cx = if (count > 0) pressed.map { it.position.x }.average().toFloat() else s.anchorX
                            val cy = if (count > 0) pressed.map { it.position.y }.average().toFloat() else s.anchorY

                            when (event.type) {
                                PointerEventType.Press -> {
                                    event.changes.forEach { it.consume() }
                                    val firstPointerDown = s.lastCount == 0
                                    if (firstPointerDown) {
                                        val seeded = currentSeedProvider?.invoke()
                                        s.accX = seeded?.first ?: currentX
                                        s.accY = seeded?.second ?: currentY
                                        s.downRawX = cx
                                        s.downRawY = cy
                                        s.rawAccumDxPx = 0f
                                        s.rawAccumDyPx = 0f
                                        s.lockHapticFired = false
                                        setAxisLock(s, AxisLock.NONE, currentOnAxisLockChanged)
                                    }
                                    // pointer-count transition -> re-anchor with zero delta
                                    s.anchorX = cx
                                    s.anchorY = cy
                                    if (count != s.lastCount) {
                                        s.downRawX = cx
                                        s.downRawY = cy
                                        s.rawAccumDxPx = 0f
                                        s.rawAccumDyPx = 0f
                                    }
                                    s.lastCount = count
                                    setTwoFinger(s, count >= 2, currentOnTwoFingerGearChanged)
                                }

                                PointerEventType.Move -> {
                                    event.changes.forEach { it.consume() }
                                    val transition = count != s.lastCount
                                    if (transition) {
                                        // 1<->2 finger: re-anchor, emit nothing, flip gear (zero anchor jump)
                                        s.anchorX = cx
                                        s.anchorY = cy
                                        s.downRawX = cx
                                        s.downRawY = cy
                                        s.rawAccumDxPx = 0f
                                        s.rawAccumDyPx = 0f
                                        s.lastCount = count
                                        setTwoFinger(s, count >= 2, currentOnTwoFingerGearChanged)
                                    } else if (count > 0) {
                                        val sensitivity = OmniTrackpadMath.sensitivity(currentCanvasZoom, count >= 2)
                                        val rawDxPx = cx - s.anchorX
                                        val rawDyPx = cy - s.anchorY

                                        // accumulated raw displacement from pointer down for magnetic lock
                                        s.rawAccumDxPx = cx - s.downRawX
                                        s.rawAccumDyPx = cy - s.downRawY

                                        s.anchorX = cx
                                        s.anchorY = cy

                                        val outDx = rawDxPx * sensitivity
                                        val outDy = rawDyPx * sensitivity

                                        // magnetic axis lock
                                        val newLock =
                                            OmniTrackpadMath.magneticAxisLock(
                                                accumulatedDxPx = s.rawAccumDxPx,
                                                accumulatedDyPx = s.rawAccumDyPx,
                                                engageDistancePx = engagePx,
                                                breakOutDistancePx = breakoutPx,
                                                wasLocked = s.axisLock,
                                            )
                                        if (newLock != s.axisLock) {
                                            if (newLock != AxisLock.NONE && !s.lockHapticFired) {
                                                currentHaptics.clickKeyframeSnap()
                                                s.lockHapticFired = true
                                            }
                                            if (newLock == AxisLock.NONE) s.lockHapticFired = false
                                            setAxisLock(s, newLock, currentOnAxisLockChanged)
                                        }

                                        val effDx = if (s.axisLock == AxisLock.LOCKED_Y) 0f else outDx
                                        val effDy = if (s.axisLock == AxisLock.LOCKED_X) 0f else outDy

                                        var scaledDx = effDx * currentDeltaScale
                                        var scaledDy = effDy * currentDeltaScale
                                        val singleAxis = currentEffYPropertyPath.isEmpty()
                                        if (singleAxis) {
                                            scaledDy = 0f
                                        }
                                        if (currentUniformScaleLock && !singleAxis) {
                                            val uniformDelta = (scaledDx - scaledDy) * 0.5f
                                            scaledDx = uniformDelta
                                            scaledDy = uniformDelta
                                        }

                                        s.accX += scaledDx
                                        if (!singleAxis) s.accY += scaledDy
                                        if (currentUniformScaleLock && !singleAxis) s.accY = s.accX

                                        currentOnDelta(scaledDx, scaledDy, count >= 2)
                                        currentOnLiveReadout(s.accX, s.accY)

                                        val targetId = currentTargetId
                                        val tmm = currentTransientMutationManager
                                        if (targetId.isNotEmpty()) {
                                            val overrides =
                                                if (singleAxis) {
                                                    mapOf(OverrideKey(targetId, currentEffXPropertyPath) to s.accX)
                                                } else {
                                                    mapOf(
                                                        OverrideKey(targetId, currentEffXPropertyPath) to s.accX,
                                                        OverrideKey(targetId, currentEffYPropertyPath) to s.accY,
                                                    )
                                                }
                                            tmm.setBatch(overrides)
                                            currentOnTransientOverridesChanged(tmm.snapshot())
                                        }
                                    }
                                }

                                PointerEventType.Release -> {
                                    if (count == 0) {
                                        // pointer up: commit ONE undo/WAL mutation
                                        val targetId = currentTargetId
                                        val tmm = currentTransientMutationManager
                                        if (targetId.isNotEmpty()) {
                                            val committed = tmm.commit()
                                            currentOnCommit(committed)
                                            currentOnTransientOverridesChanged(tmm.snapshot())
                                        }
                                        currentOnGestureEnd()
                                        s.lastCount = 0
                                        setTwoFinger(s, false, currentOnTwoFingerGearChanged)
                                        setAxisLock(s, AxisLock.NONE, currentOnAxisLockChanged)
                                        s.lockHapticFired = false
                                    } else {
                                        // a finger lifted but others remain: re-anchor, zero jump
                                        s.anchorX = cx
                                        s.anchorY = cy
                                        s.downRawX = cx
                                        s.downRawY = cy
                                        s.rawAccumDxPx = 0f
                                        s.rawAccumDyPx = 0f
                                        s.lastCount = count
                                        setTwoFinger(s, count >= 2, currentOnTwoFingerGearChanged)
                                    }
                                }

                                else -> {}
                            }
                        }
                    }
                },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val cx = w / 2f
            val cy = h / 2f
            val grid = colors.accentPrimary.copy(alpha = 0.28f)
            drawLine(grid, Offset(0f, cy), Offset(w, cy), strokeWidth = 1.5f)
            drawLine(grid, Offset(cx, 0f), Offset(cx, h), strokeWidth = 1.5f)

            // TASK-007I-E §2: concentric reticle rings (high-contrast surface).
            // TASK-008C §0B.2: every radius clamps to maxRadius so the reticle can
            // never bleed past the pad border into the mode strip or Z-Position.
            val maxRadius = (size.minDimension / 2f - 4.dp.toPx()).coerceAtLeast(0f)
            val ring = colors.accentPrimary.copy(alpha = 0.22f)
            drawCircle(
                ring,
                radius = 28.dp.toPx().coerceAtMost(maxRadius),
                center = Offset(cx, cy),
                style = Stroke(1.dp.toPx()),
            )
            drawCircle(
                ring,
                radius = 56.dp.toPx().coerceAtMost(maxRadius),
                center = Offset(cx, cy),
                style = Stroke(1.dp.toPx()),
            )

            val guide = colors.accentPrimary.copy(alpha = 0.85f)
            when (s.axisLock) {
                AxisLock.LOCKED_X -> {
                    drawLine(guide, Offset(0f, cy), Offset(w, cy), strokeWidth = 2.dp.toPx())
                }

                AxisLock.LOCKED_Y -> {
                    drawLine(guide, Offset(cx, 0f), Offset(cx, h), strokeWidth = 2.dp.toPx())
                }

                AxisLock.NONE -> {}
            }

            // TASK-007I-E §2: high-contrast 14.dp center puck + solid dot.
            drawCircle(
                colors.accentPrimary.copy(alpha = 0.25f),
                radius = 14.dp.toPx().coerceAtMost(maxRadius),
                center = Offset(cx, cy),
            )
            drawCircle(
                colors.accentPrimary,
                radius = 14.dp.toPx().coerceAtMost(maxRadius),
                center = Offset(cx, cy),
                style = Stroke(2.dp.toPx()),
            )
            drawCircle(colors.accentPrimary, radius = 4.dp.toPx().coerceAtMost(maxRadius), center = Offset(cx, cy))

            // Tonal OLED pad edge: a soft accent ring drawn in Canvas instead of a
            // legacy .border(...) modifier so the pad keeps its visual affordance.
            val ringInset = 1.dp.toPx()
            drawRoundRect(
                color = colors.accentPrimary.copy(alpha = 0.35f),
                topLeft = Offset(ringInset, ringInset),
                size = Size(size.width - ringInset * 2f, size.height - ringInset * 2f),
                cornerRadius = CornerRadius(StudioShapeTokens.radiusMd.toPx()),
                style = Stroke(1.dp.toPx()),
            )
        }
    }
}

private fun setAxisLock(
    s: PadState,
    lock: AxisLock,
    onAxisLockChanged: (AxisLock) -> Unit,
) {
    if (s.axisLock != lock) {
        s.axisLock = lock
        onAxisLockChanged(lock)
    }
}

private fun setTwoFinger(
    s: PadState,
    twoFinger: Boolean,
    onTwoFingerGearChanged: (Boolean) -> Unit,
) {
    if (s.twoFinger != twoFinger) {
        s.twoFinger = twoFinger
        onTwoFingerGearChanged(twoFinger)
    }
}
