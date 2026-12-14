package com.kinetix3d.ui

import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.render.ClipTransformMath
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioShapeTokens
import kotlin.math.abs
import kotlin.math.atan2

/**
 * Converts a Compose screen-space (Y-down, clockwise-positive) angle delta into
 * the GL Y-up counter-clockwise-positive rotation delta used by
 * [ClipTransformMath], normalizing across the ±π seam and guarding non-finite
 * angles.
 */
internal fun computeScreenRotationDeltaDeg(
    startAngleRad: Float,
    nowAngleRad: Float,
): Float {
    if (!startAngleRad.isFinite() || !nowAngleRad.isFinite()) return 0f
    var diffRad = (nowAngleRad - startAngleRad).toDouble()
    while (diffRad > Math.PI) diffRad -= 2.0 * Math.PI
    while (diffRad < -Math.PI) diffRad += 2.0 * Math.PI
    // Compose screen space is Y-down (CW-positive); ClipTransformMath GL space is Y-up (CCW-positive).
    return -Math.toDegrees(diffRad).toFloat()
}

/**
 * Applies magnetic snapping to the cumulative (unsnapped) normalized position so
 * continued small drags can escape the snap line instead of re-reading the
 * already-snapped position. Reports a magnetic axis lock only when snapped to
 * center (0f), never for rule-of-thirds (±1/6f) or edge (±0.5f) targets.
 */
internal fun applyCumulativePositionSnap(
    startPosX: Float,
    startPosY: Float,
    totalDxPx: Float,
    totalDyPx: Float,
    compWidthPx: Float,
    compHeightPx: Float,
): Triple<Float, Float, AxisLock> {
    if (!startPosX.isFinite() || !startPosY.isFinite() || !totalDxPx.isFinite() || !totalDyPx.isFinite()) {
        return Triple(startPosX, startPosY, AxisLock.NONE)
    }
    if (!compWidthPx.isFinite() || !compHeightPx.isFinite() || compWidthPx <= 0f || compHeightPx <= 0f) {
        return Triple(startPosX, startPosY, AxisLock.NONE)
    }
    val rawX = startPosX + totalDxPx / compWidthPx
    val rawY = startPosY + totalDyPx / compHeightPx
    val snappedX = ViewportGizmoMath.snapPosition(rawX)
    val snappedY = ViewportGizmoMath.snapPosition(rawY)
    val lock =
        when {
            snappedX == 0f && abs(rawX) <= 0.025f -> AxisLock.LOCKED_Y
            snappedY == 0f && abs(rawY) <= 0.025f -> AxisLock.LOCKED_X
            else -> AxisLock.NONE
        }
    return Triple(snappedX, snappedY, lock)
}

/**
 * Non-compounding gizmo base scale: [resolvedScale] already includes the clip's
 * uniform Z scale, so divide it out before applying [factor]. The committed
 * PROP_SCALE_X/Y then never compounds scale.z across repeated drags.
 */
internal fun computeGizmoBaseScale(
    resolvedScale: Float,
    scaleZ: Float,
    factor: Float,
): Float {
    val safeScaleZ =
        scaleZ
            .takeIf { it.isFinite() }
            ?.coerceIn(ClipTransformMath.MIN_SAFE_SCALE, ClipTransformMath.MAX_SAFE_SCALE)
            ?: 1f
    val safeResolved =
        resolvedScale
            .takeIf { it.isFinite() }
            ?.coerceIn(ClipTransformMath.MIN_SAFE_SCALE, ClipTransformMath.MAX_SAFE_SCALE)
            ?: 1f
    val safeFactor = factor.takeIf { it.isFinite() && it > 0f } ?: 1f
    val baseScale =
        (safeResolved / safeScaleZ).coerceIn(
            ClipTransformMath.MIN_SAFE_SCALE,
            ClipTransformMath.MAX_SAFE_SCALE,
        )
    return (baseScale * safeFactor).coerceIn(
        ClipTransformMath.MIN_SAFE_SCALE,
        ClipTransformMath.MAX_SAFE_SCALE,
    )
}

@Composable
fun ViewportTransformGizmoOverlay(
    compRect: Rect,
    viewportBounds: Rect,
    clipTransform: TransformBlock,
    clipId: String,
    transientMutationManager: com.kinetix3d.model.TransientMutationManager,
    playheadUsProvider: () -> Long = { 0L },
    allowAnchorDrag: Boolean = false,
    onCommit: (TransformBlock, Long) -> Unit = { _, _ -> },
    rightEdgeSashExclusionPx: Float = 0f,
    onTransientOverridesChanged: (TransientOverrideMap) -> Unit = {},
    onAxisLockChanged: (AxisLock) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val colors = LocalKinetixColors.current
    val handleHitRadiusPx = with(density) { 28.dp.toPx() }
    val minEdgeInsetPx = with(density) { 22.dp.toPx() }
    val minBodyWidthForDirectAnchorPx = with(density) { 120.dp.toPx() }
    val rotateStemLengthPx = with(density) { 28.dp.toPx() }

    val currentTransform by rememberUpdatedState(clipTransform)
    val currentClipId by rememberUpdatedState(clipId)
    val currentAllowAnchor by rememberUpdatedState(allowAnchorDrag)
    val currentProvider by rememberUpdatedState(playheadUsProvider)
    val currentOnCommit by rememberUpdatedState(onCommit)
    val currentManager by rememberUpdatedState(transientMutationManager)
    val currentRightEdgeSashExclusionPx by rememberUpdatedState(rightEdgeSashExclusionPx)
    val currentViewportBounds by rememberUpdatedState(viewportBounds)
    val currentCompRect by rememberUpdatedState(compRect)
    val currentOnTransientOverridesChanged by rememberUpdatedState(onTransientOverridesChanged)
    val currentOnAxisLockChanged by rememberUpdatedState(onAxisLockChanged)

    val readoutState = remember { mutableStateOf<String?>(null) }
    var gizmoRevision by remember { mutableIntStateOf(0) }
    val dashPathEffect = remember { PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f) }
    val outlinePath = remember { Path() }

    Box(modifier = modifier.fillMaxSize()) {
        Canvas(
            modifier =
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val overrides = currentManager.snapshot()
                            val resolved =
                                ClipTransformMath.resolveTransform(
                                    currentTransform,
                                    overrides,
                                    currentClipId,
                                    currentProvider(),
                                )
                            val geom =
                                ViewportGizmoMath.computeGizmoGeometry(
                                    currentCompRect,
                                    resolved,
                                    rotateStemLengthPx,
                                    minEdgeInsetPx,
                                    currentViewportBounds,
                                )
                            val handle =
                                ViewportGizmoMath.hitTestGizmo(
                                    down.position,
                                    geom,
                                    handleHitRadiusPx,
                                    minBodyWidthForDirectAnchorPx,
                                    currentAllowAnchor,
                                )
                            if (handle == GizmoHandle.NONE) return@awaitEachGesture
                            if (handle == GizmoHandle.BODY && currentRightEdgeSashExclusionPx > 0f &&
                                down.position.x >= currentViewportBounds.right - currentRightEdgeSashExclusionPx
                            ) {
                                return@awaitEachGesture
                            }
                            down.consume()
                            runCatching {
                                Log.i(
                                    "KinetixWorkflow",
                                    "event=gizmo_drag handle=${handle.name} clipId=$currentClipId",
                                )
                            }

                            fun publishTransient() {
                                gizmoRevision++
                                currentOnTransientOverridesChanged(currentManager.snapshot())
                            }
                            val startClipId = currentClipId
                            val startClipTransform = currentTransform
                            val startScaleZ =
                                startClipTransform.scale.z
                                    .takeIf { it.isFinite() }
                                    ?.coerceIn(ClipTransformMath.MIN_SAFE_SCALE, ClipTransformMath.MAX_SAFE_SCALE)
                                    ?: 1f
                            var activeHandle = handle
                            var activePointerId = down.id
                            var wasMultiTouch = false
                            var lastPos = down.position
                            var bodyDragOrigin = down.position
                            var startResolved = resolved
                            var moved = false
                            var pinchZoom = 1f
                            var pinchRot = 0f
                            var aborted = false
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    if (currentClipId != startClipId || currentTransform != startClipTransform) {
                                        aborted = true
                                        break
                                    }
                                    val pressed = event.changes.filter { it.pressed }
                                    // two-finger pinch/rotate owns the gesture while BODY is active
                                    if (pressed.size >= 2 && activeHandle == GizmoHandle.BODY) {
                                        wasMultiTouch = true
                                        val zoom = event.calculateZoom()
                                        val rot = event.calculateRotation()
                                        if (zoom != 1f || rot != 0f) {
                                            pinchZoom *= zoom
                                            pinchRot -= rot
                                            val nsx =
                                                computeGizmoBaseScale(startResolved.scaleX, startScaleZ, pinchZoom)
                                            val nsy =
                                                computeGizmoBaseScale(startResolved.scaleY, startScaleZ, pinchZoom)
                                            var nrot = startResolved.rotationZDeg + pinchRot
                                            nrot = ViewportGizmoMath.applyGizmoSnap(nrot, true)
                                            currentManager.setBatch(
                                                mapOf(
                                                    OverrideKey(
                                                        startClipId,
                                                        ClipTransformMath.PROP_SCALE_X,
                                                    ) to nsx,
                                                    OverrideKey(
                                                        startClipId,
                                                        ClipTransformMath.PROP_SCALE_Y,
                                                    ) to nsy,
                                                    OverrideKey(
                                                        startClipId,
                                                        ClipTransformMath.PROP_ROTATION_Z,
                                                    ) to nrot,
                                                ),
                                            )
                                            publishTransient()
                                            readoutState.value = "${nrot.toInt()}°"
                                            moved = true
                                        }
                                        event.changes.forEach { it.consume() }
                                        continue
                                    }
                                    // 2-finger -> 1-finger BODY transition: promote the remaining pointer
                                    if (pressed.size == 1 &&
                                        activeHandle == GizmoHandle.BODY &&
                                        (wasMultiTouch || pressed.first().id != activePointerId)
                                    ) {
                                        val remaining = pressed.first()
                                        activePointerId = remaining.id
                                        bodyDragOrigin = remaining.position
                                        lastPos = remaining.position
                                        startResolved =
                                            ClipTransformMath.resolveTransform(
                                                startClipTransform,
                                                currentManager.snapshot(),
                                                startClipId,
                                                currentProvider(),
                                            )
                                        pinchZoom = 1f
                                        pinchRot = 0f
                                        wasMultiTouch = false
                                        remaining.consume()
                                        continue
                                    }
                                    val change = event.changes.firstOrNull { it.id == activePointerId } ?: break
                                    if (pressed.isEmpty() || !change.pressed) break
                                    change.consume()
                                    val pos = change.position
                                    val dx = pos.x - lastPos.x
                                    val dy = pos.y - lastPos.y
                                    when (activeHandle) {
                                        GizmoHandle.BODY -> {
                                            if (currentCompRect.width > 0f && currentCompRect.height > 0f) {
                                                val (newX, newY, lock) =
                                                    applyCumulativePositionSnap(
                                                        startPosX = startResolved.posX,
                                                        startPosY = startResolved.posY,
                                                        totalDxPx = pos.x - bodyDragOrigin.x,
                                                        totalDyPx = pos.y - bodyDragOrigin.y,
                                                        compWidthPx = currentCompRect.width,
                                                        compHeightPx = currentCompRect.height,
                                                    )
                                                currentManager.setBatch(
                                                    mapOf(
                                                        OverrideKey(
                                                            startClipId,
                                                            ClipTransformMath.PROP_POS_X,
                                                        ) to newX,
                                                        OverrideKey(
                                                            startClipId,
                                                            ClipTransformMath.PROP_POS_Y,
                                                        ) to newY,
                                                    ),
                                                )
                                                publishTransient()
                                                currentOnAxisLockChanged(lock)
                                                moved = true
                                            }
                                        }

                                        GizmoHandle.TOP_LEFT,
                                        GizmoHandle.TOP_RIGHT,
                                        GizmoHandle.BOTTOM_RIGHT,
                                        GizmoHandle.BOTTOM_LEFT,
                                        -> {
                                            val distStart =
                                                kotlin.math
                                                    .hypot(
                                                        (down.position.x - geom.anchorPos.x).toDouble(),
                                                        (
                                                            down.position.y -
                                                                geom.anchorPos.y
                                                        ).toDouble(),
                                                    ).toFloat()
                                                    .coerceAtLeast(1f)
                                            val distNow =
                                                kotlin.math
                                                    .hypot(
                                                        (pos.x - geom.anchorPos.x).toDouble(),
                                                        (
                                                            pos.y -
                                                                geom.anchorPos.y
                                                        ).toDouble(),
                                                    ).toFloat()
                                            val factor = distNow / distStart
                                            val nsx =
                                                computeGizmoBaseScale(startResolved.scaleX, startScaleZ, factor)
                                            val nsy =
                                                computeGizmoBaseScale(startResolved.scaleY, startScaleZ, factor)
                                            currentManager.setBatch(
                                                mapOf(
                                                    OverrideKey(
                                                        startClipId,
                                                        ClipTransformMath.PROP_SCALE_X,
                                                    ) to nsx,
                                                    OverrideKey(
                                                        startClipId,
                                                        ClipTransformMath.PROP_SCALE_Y,
                                                    ) to nsy,
                                                ),
                                            )
                                            publishTransient()
                                            readoutState.value = "${(nsx * startScaleZ * 100).toInt()}%"
                                            moved = true
                                        }

                                        GizmoHandle.ROTATE_STEM -> {
                                            val dxA = geom.anchorPos.x
                                            val dyA = geom.anchorPos.y
                                            val startAngle = atan2(down.position.y - dyA, down.position.x - dxA)
                                            val nowAngle = atan2(pos.y - dyA, pos.x - dxA)
                                            val deltaDeg = computeScreenRotationDeltaDeg(startAngle, nowAngle)
                                            var nrot = startResolved.rotationZDeg + deltaDeg
                                            nrot = ViewportGizmoMath.applyGizmoSnap(nrot, true)
                                            currentManager.set(
                                                OverrideKey(startClipId, ClipTransformMath.PROP_ROTATION_Z),
                                                nrot,
                                            )
                                            publishTransient()
                                            readoutState.value = "${nrot.toInt()}.0°"
                                            moved = true
                                        }

                                        GizmoHandle.ANCHOR -> {
                                            if (currentCompRect.width > 0f && currentCompRect.height > 0f) {
                                                val cur =
                                                    ClipTransformMath.resolveTransform(
                                                        startClipTransform,
                                                        currentManager.snapshot(),
                                                        startClipId,
                                                        currentProvider(),
                                                    )
                                                val dAnchorX = dx / currentCompRect.width
                                                val dAnchorY = -dy / currentCompRect.height
                                                val newAnchorX = (cur.anchorX + dAnchorX).coerceIn(-0.5f, 0.5f)
                                                val newAnchorY = (cur.anchorY + dAnchorY).coerceIn(-0.5f, 0.5f)
                                                val aspect =
                                                    if (currentCompRect.height >
                                                        0f
                                                    ) {
                                                        currentCompRect.width / currentCompRect.height
                                                    } else {
                                                        1f
                                                    }
                                                val (newPosX, newPosY) =
                                                    ViewportGizmoMath.compensateAnchorDrag(
                                                        cur,
                                                        newAnchorX,
                                                        newAnchorY,
                                                        aspect,
                                                    )
                                                currentManager.setBatch(
                                                    mapOf(
                                                        OverrideKey(
                                                            startClipId,
                                                            ClipTransformMath.PROP_ANCHOR_X,
                                                        ) to newAnchorX,
                                                        OverrideKey(
                                                            startClipId,
                                                            ClipTransformMath.PROP_ANCHOR_Y,
                                                        ) to newAnchorY,
                                                        OverrideKey(
                                                            startClipId,
                                                            ClipTransformMath.PROP_POS_X,
                                                        ) to newPosX,
                                                        OverrideKey(
                                                            startClipId,
                                                            ClipTransformMath.PROP_POS_Y,
                                                        ) to newPosY,
                                                    ),
                                                )
                                                publishTransient()
                                                moved = true
                                            }
                                        }

                                        else -> {}
                                    }
                                    lastPos = pos
                                }
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                aborted = true
                                throw e
                            } finally {
                                readoutState.value = null
                                currentOnAxisLockChanged(AxisLock.NONE)
                                if (!aborted && moved) {
                                    val committed = currentManager.commit()
                                    val map = TransientOverrideMap.of(committed)
                                    val updated =
                                        ClipTransformMath.applyCommittedOverrides(
                                            startClipTransform,
                                            map,
                                            startClipId,
                                            currentProvider(),
                                        )
                                    currentOnCommit(updated, currentProvider())
                                } else {
                                    currentManager.clearAll()
                                    currentOnTransientOverridesChanged(TransientOverrideMap.EMPTY)
                                }
                            }
                        }
                    },
        ) {
            // Read the revision strictly in the draw phase (never composition) so a
            // transient push invalidates draw only: KinetixRecomp == 0.
            @Suppress("UNUSED_VARIABLE")
            val rev = gizmoRevision
            val resolved =
                ClipTransformMath.resolveTransform(
                    clipTransform,
                    transientMutationManager.snapshot(),
                    clipId,
                    playheadUsProvider(),
                )
            val geom =
                ViewportGizmoMath.computeGizmoGeometry(
                    compRect,
                    resolved,
                    rotateStemLengthPx,
                    minEdgeInsetPx,
                    viewportBounds,
                )
            val cyan = colors.accentPrimary
            outlinePath.reset()
            outlinePath.moveTo(geom.corners[0].x, geom.corners[0].y)
            for (i in 1 until geom.corners.size) outlinePath.lineTo(geom.corners[i].x, geom.corners[i].y)
            outlinePath.close()
            drawPath(
                outlinePath,
                cyan,
                style = Stroke(width = 1.5.dp.toPx(), pathEffect = dashPathEffect),
            )
            // corner squares 10dp visual
            val half = 5.dp.toPx()
            for (c in geom.corners) {
                drawRect(
                    cyan,
                    topLeft = Offset(c.x - half, c.y - half),
                    size =
                        androidx.compose.ui.geometry
                            .Size(half * 2, half * 2),
                )
                drawRect(
                    colors.inkPrimary,
                    topLeft = Offset(c.x - half, c.y - half),
                    size =
                        androidx.compose.ui.geometry
                            .Size(half * 2, half * 2),
                    style = Stroke(width = 1.dp.toPx()),
                )
            }
            // rotation stem
            drawLine(cyan, geom.topCenter, geom.rotateKnob, strokeWidth = 1.5.dp.toPx())
            drawCircle(cyan, radius = 10.dp.toPx() / 2, center = geom.rotateKnob)
            drawCircle(
                colors.inkPrimary,
                radius = 10.dp.toPx() / 2,
                center = geom.rotateKnob,
                style = Stroke(width = 1.dp.toPx()),
            )
            // anchor reticle
            val a = geom.anchorPos
            val arm = 10.dp.toPx()
            val anchorColor = if (allowAnchorDrag) colors.semanticWarn else cyan
            drawLine(anchorColor, Offset(a.x - arm, a.y), Offset(a.x + arm, a.y), strokeWidth = 1.5.dp.toPx())
            drawLine(anchorColor, Offset(a.x, a.y - arm), Offset(a.x, a.y + arm), strokeWidth = 1.5.dp.toPx())
            drawCircle(anchorColor, radius = 3.dp.toPx(), center = a)
        }
        GizmoReadoutLeaf(
            readoutState = readoutState,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp),
        )
    }
}

/** OLED readout pill; isolated leaf so scale/rotate/pinch moves never recompose the gizmo. */
@Composable
private fun GizmoReadoutLeaf(
    readoutState: State<String?>,
    modifier: Modifier,
) {
    val colors = LocalKinetixColors.current
    readoutState.value?.let { text ->
        Box(
            modifier =
                modifier
                    .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                    .background(colors.surfaceElevated.copy(alpha = 0.92f))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
        ) {
            Text(
                text = text,
                color = colors.inkPrimary,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
            )
        }
    }
}
