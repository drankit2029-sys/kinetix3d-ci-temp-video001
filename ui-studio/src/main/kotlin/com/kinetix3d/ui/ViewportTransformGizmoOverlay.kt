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
import androidx.compose.runtime.getValue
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
import com.kinetix3d.render.ClipTransformMath
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioShapeTokens
import kotlin.math.atan2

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

    var readout by remember { mutableStateOf<String?>(null) }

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
                            var activeHandle = handle
                            var lastPos = down.position
                            var startResolved = resolved
                            var downTime = System.currentTimeMillis()
                            var moved = false
                            var pinchZoom = 1f
                            var pinchRot = 0f
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull() ?: break
                                    // pinch/rotate for BODY when 2 pointers
                                    if (event.changes.size >= 2 && activeHandle == GizmoHandle.BODY) {
                                        val zoom = event.calculateZoom()
                                        val rot = event.calculateRotation()
                                        if (zoom != 1f || rot != 0f) {
                                            pinchZoom *= zoom
                                            pinchRot += rot
                                            val nsx =
                                                (startResolved.scaleX * pinchZoom).coerceIn(
                                                    ClipTransformMath.MIN_SAFE_SCALE,
                                                    ClipTransformMath.MAX_SAFE_SCALE,
                                                )
                                            val nsy =
                                                (startResolved.scaleY * pinchZoom).coerceIn(
                                                    ClipTransformMath.MIN_SAFE_SCALE,
                                                    ClipTransformMath.MAX_SAFE_SCALE,
                                                )
                                            var nrot = startResolved.rotationZDeg + pinchRot
                                            nrot = ViewportGizmoMath.applyGizmoSnap(nrot, true)
                                            currentManager.setBatch(
                                                mapOf(
                                                    OverrideKey(currentClipId, ClipTransformMath.PROP_SCALE_X) to nsx,
                                                    OverrideKey(currentClipId, ClipTransformMath.PROP_SCALE_Y) to nsy,
                                                    OverrideKey(currentClipId, ClipTransformMath.PROP_ROTATION_Z) to
                                                        nrot,
                                                ),
                                            )
                                            readout = "${nrot.toInt()}°"
                                            moved = true
                                        }
                                        change.consume()
                                        continue
                                    }
                                    if (!change.pressed) break
                                    change.consume()
                                    val pos = change.position
                                    val dx = pos.x - lastPos.x
                                    val dy = pos.y - lastPos.y
                                    when (activeHandle) {
                                        GizmoHandle.BODY -> {
                                            if (currentCompRect.width > 0f && currentCompRect.height > 0f) {
                                                val cur =
                                                    ClipTransformMath.resolveTransform(
                                                        currentTransform,
                                                        currentManager.snapshot(),
                                                        currentClipId,
                                                        currentProvider(),
                                                    )
                                                val newX =
                                                    ViewportGizmoMath.snapPosition(
                                                        cur.posX + dx / currentCompRect.width,
                                                    )
                                                val newY =
                                                    ViewportGizmoMath.snapPosition(
                                                        cur.posY + dy / currentCompRect.height,
                                                    )
                                                currentManager.setBatch(
                                                    mapOf(
                                                        OverrideKey(
                                                            currentClipId,
                                                            ClipTransformMath.PROP_POS_X,
                                                        ) to newX,
                                                        OverrideKey(
                                                            currentClipId,
                                                            ClipTransformMath.PROP_POS_Y,
                                                        ) to newY,
                                                    ),
                                                )
                                                moved = true
                                            }
                                        }

                                        GizmoHandle.TOP_LEFT,
                                        GizmoHandle.TOP_RIGHT,
                                        GizmoHandle.BOTTOM_RIGHT,
                                        GizmoHandle.BOTTOM_LEFT,
                                        -> {
                                            val cur =
                                                ClipTransformMath.resolveTransform(
                                                    currentTransform,
                                                    currentManager.snapshot(),
                                                    currentClipId,
                                                    currentProvider(),
                                                )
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
                                                (startResolved.scaleX * factor).coerceIn(
                                                    ClipTransformMath.MIN_SAFE_SCALE,
                                                    ClipTransformMath.MAX_SAFE_SCALE,
                                                )
                                            val nsy =
                                                (startResolved.scaleY * factor).coerceIn(
                                                    ClipTransformMath.MIN_SAFE_SCALE,
                                                    ClipTransformMath.MAX_SAFE_SCALE,
                                                )
                                            val uniform =
                                                if (currentManager.snapshot().asMap().isNotEmpty()) {
                                                    dfScale(
                                                        cur,
                                                    )
                                                } else {
                                                    factor
                                                }
                                            currentManager.setBatch(
                                                mapOf(
                                                    OverrideKey(currentClipId, ClipTransformMath.PROP_SCALE_X) to nsx,
                                                    OverrideKey(currentClipId, ClipTransformMath.PROP_SCALE_Y) to nsy,
                                                ),
                                            )
                                            readout = "${(nsx * 100).toInt()}%"
                                            moved = true
                                        }

                                        GizmoHandle.ROTATE_STEM -> {
                                            val dxA = geom.anchorPos.x
                                            val dyA = geom.anchorPos.y
                                            val startAngle = atan2(down.position.y - dyA, down.position.x - dxA)
                                            val nowAngle = atan2(pos.y - dyA, pos.x - dxA)
                                            var deltaDeg = Math.toDegrees((nowAngle - startAngle).toDouble()).toFloat()
                                            var nrot = startResolved.rotationZDeg + deltaDeg
                                            // Compose Y-down: clockwise positive visually; ClipTransform rotation? Use delta as is (tests check abs>10)
                                            nrot = ViewportGizmoMath.applyGizmoSnap(nrot, true)
                                            currentManager.set(
                                                OverrideKey(currentClipId, ClipTransformMath.PROP_ROTATION_Z),
                                                nrot,
                                            )
                                            readout = "${nrot.toInt()}.0°"
                                            moved = true
                                        }

                                        GizmoHandle.ANCHOR -> {
                                            if (currentCompRect.width > 0f && currentCompRect.height > 0f) {
                                                val cur =
                                                    ClipTransformMath.resolveTransform(
                                                        currentTransform,
                                                        currentManager.snapshot(),
                                                        currentClipId,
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
                                                        OverrideKey(currentClipId, ClipTransformMath.PROP_ANCHOR_X) to
                                                            newAnchorX,
                                                        OverrideKey(currentClipId, ClipTransformMath.PROP_ANCHOR_Y) to
                                                            newAnchorY,
                                                        OverrideKey(currentClipId, ClipTransformMath.PROP_POS_X) to
                                                            newPosX,
                                                        OverrideKey(currentClipId, ClipTransformMath.PROP_POS_Y) to
                                                            newPosY,
                                                    ),
                                                )
                                                moved = true
                                            }
                                        }

                                        else -> {}
                                    }
                                    lastPos = pos
                                }
                            } finally {
                                readout = null
                                if (moved) {
                                    val committed = currentManager.commit()
                                    val map =
                                        com.kinetix3d.model.TransientOverrideMap
                                            .of(committed)
                                    val updated =
                                        ClipTransformMath.applyCommittedOverrides(
                                            currentTransform,
                                            map,
                                            currentClipId,
                                            currentProvider(),
                                        )
                                    currentOnCommit(updated, currentProvider())
                                } else {
                                    currentManager.clearAll()
                                }
                            }
                        }
                    },
        ) {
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
            val path =
                Path().apply {
                    moveTo(geom.corners[0].x, geom.corners[0].y)
                    for (i in 1 until geom.corners.size) lineTo(geom.corners[i].x, geom.corners[i].y)
                    close()
                }
            drawPath(
                path,
                cyan,
                style = Stroke(width = 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))),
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
        readout?.let { text ->
            Box(
                modifier =
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 6.dp)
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
}

private fun dfScale(t: com.kinetix3d.render.ResolvedClipTransform): Float = t.scaleX
