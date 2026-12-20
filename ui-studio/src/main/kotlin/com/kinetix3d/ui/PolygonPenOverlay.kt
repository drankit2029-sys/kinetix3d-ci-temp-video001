package com.kinetix3d.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianProPalette
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import kotlin.math.hypot

/** Draggable vertex / handle hit radius (>= 28.dp). */
val PEN_VERTEX_HIT_RADIUS: Dp = 28.dp

/** Tactile action-pad min touch target (>= 48.dp). */
val PEN_ACTION_PAD_MIN_TOUCH_TARGET: Dp = 48.dp

/** A pen contour vertex with Bezier tangent handles (offsets relative to [position]). */
data class PenVertex(
    val position: Offset,
    val inHandle: Offset = Offset.Zero,
    val outHandle: Offset = Offset.Zero,
)

/** TASK-055: hard cap matching SvgPathCodec.MAX_VERTICES_PER_SUBPATH. */
internal const val MAX_PEN_VERTICES = 4_096

internal fun isFiniteOffset(offset: Offset): Boolean = offset.x.isFinite() && offset.y.isFinite()

/** Coerces a seeded vertex into finite space: bounded position and zeroed non-finite handles. */
internal fun sanitizePenVertex(
    v: PenVertex,
    rect: Rect?,
): PenVertex =
    PenVertex(
        position = clampToCompositionRect(v.position, rect),
        inHandle = if (isFiniteOffset(v.inHandle)) v.inHandle else Offset.Zero,
        outHandle = if (isFiniteOffset(v.outHandle)) v.outHandle else Offset.Zero,
    )

/**
 * Interactive vector pen overlay. Mount with `Modifier.matchParentSize()` inside
 * Layer 1's `(w, h)` preview `Box`.
 *
 * - Renders live closed/open contour path.
 * - [LocalKinetixColors.current.accentPrimary] Bezier tangent handles.
 * - Draggable vertex / handle dots with **>= 28.dp** hit radius.
 * - Tactile **>= 48.dp** Obsidian action pads: **Drop Corner**, press-and-drag
 *   **Bezier Handles**, **Close Path**, **Undo Vertex**.
 */
@Composable
fun PolygonPenOverlay(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    initialVertices: List<PenVertex> = emptyList(),
    onContourChanged: (vertices: List<PenVertex>, closed: Boolean) -> Unit = { _, _ -> },
    initialClosed: Boolean = false,
    seedKey: String = "",
    onContourCommit: (vertices: List<PenVertex>, closed: Boolean) -> Unit = { _, _ -> },
    onPointerPositionChanged: (active: Boolean, posPx: Offset) -> Unit = { _, _ -> },
    compositionRect: androidx.compose.ui.geometry.Rect? = null,
) {
    if (!enabled) return

    val density = LocalDensity.current.density
    val hitRadiusPx = PEN_VERTEX_HIT_RADIUS.value * density

    val vertices =
        remember(seedKey, enabled) {
            mutableStateListOf<PenVertex>().apply {
                addAll(initialVertices.take(MAX_PEN_VERTICES).map { sanitizePenVertex(it, compositionRect) })
            }
        }
    var closed by remember(seedKey, enabled) { mutableStateOf(if (initialVertices.size < 3) false else initialClosed) }
    var bezierHandles by remember { mutableStateOf(false) }

    // drag target: (vertexIndex, kind)
    val drag =
        remember {
            object {
                var index = -1
                var kind = DragKind.NONE
            }
        }

    val currentOnContourChanged by rememberUpdatedState(onContourChanged)
    val curBezierTop by rememberUpdatedState(bezierHandles)
    val curHitTop by rememberUpdatedState(hitRadiusPx)
    val curOnPointerTop by rememberUpdatedState(onPointerPositionChanged)
    val curRect by rememberUpdatedState(compositionRect)

    fun emit() = currentOnContourChanged(vertices.toList(), closed)

    Box(modifier = modifier) {
        val penColors = LocalKinetixColors.current
        Canvas(
            modifier =
                Modifier
                    .matchParentSize()
                    .pointerInput(seedKey, enabled) {
                        // A new seed (clip switch / resize / undo) starts a clean gesture scope.
                        drag.index = -1
                        drag.kind = DragKind.NONE
                        var activePointerId: PointerId? = null
                        try {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    when (event.type) {
                                        PointerEventType.Press -> {
                                            if (activePointerId == null) {
                                                val change = event.changes.firstOrNull { it.pressed } ?: continue
                                                activePointerId = change.id
                                                val pos = clampToCompositionRect(change.position, curRect)
                                                change.consume()
                                                curOnPointerTop(true, pos)
                                                // hit-test vertices + handles (>= 28.dp)
                                                val hit = hitTest(vertices, pos, curHitTop, curBezierTop)
                                                drag.index = hit.first
                                                drag.kind = hit.second
                                                if (drag.index < 0 && vertices.size < MAX_PEN_VERTICES) {
                                                    vertices.add(PenVertex(pos))
                                                    drag.index = vertices.lastIndex
                                                    drag.kind =
                                                        if (curBezierTop && vertices.size > 1) {
                                                            DragKind.OUT_HANDLE
                                                        } else {
                                                            DragKind.VERTEX
                                                        }
                                                    emit()
                                                }
                                            }
                                            // Secondary fingers are swallowed so ancestors never see them.
                                            for (c in event.changes) c.consume()
                                        }

                                        PointerEventType.Move -> {
                                            val activeId = activePointerId ?: continue
                                            val active = event.changes.firstOrNull { it.id == activeId }
                                            for (c in event.changes) if (c.id != activeId) c.consume()
                                            if (active == null || !active.pressed) {
                                                // gesture stolen/cancelled: drop the drag cleanly
                                                activePointerId = null
                                                drag.index = -1
                                                drag.kind = DragKind.NONE
                                                curOnPointerTop(false, Offset.Zero)
                                                continue
                                            }
                                            active.consume()
                                            val pos = clampToCompositionRect(active.position, curRect)
                                            curOnPointerTop(true, pos)
                                            val i = drag.index
                                            if (i in vertices.indices) {
                                                val v = vertices[i]
                                                val updated =
                                                    when (drag.kind) {
                                                        DragKind.VERTEX -> v.copy(position = pos)
                                                        DragKind.IN_HANDLE -> v.copy(inHandle = pos - v.position)
                                                        DragKind.OUT_HANDLE -> v.copy(outHandle = pos - v.position)
                                                        DragKind.NONE -> v
                                                    }
                                                vertices[i] = updated
                                                emit()
                                            }
                                        }

                                        PointerEventType.Release, PointerEventType.Exit -> {
                                            val activeId = activePointerId ?: continue
                                            for (c in event.changes) if (c.id != activeId) c.consume()
                                            val active = event.changes.firstOrNull { it.id == activeId }
                                            if (active == null || !active.pressed) {
                                                active?.consume()
                                                // Live preview only; committing stays on the Done pad.
                                                emit()
                                                drag.index = -1
                                                drag.kind = DragKind.NONE
                                                activePointerId = null
                                                curOnPointerTop(false, Offset.Zero)
                                            }
                                        }

                                        else -> {}
                                    }
                                }
                            }
                        } finally {
                            activePointerId = null
                            drag.index = -1
                            drag.kind = DragKind.NONE
                            curOnPointerTop(false, Offset.Zero)
                        }
                    },
        ) {
            val w = size.width
            val h = size.height

            // contour path (non-finite points are replaced so Path never sees NaN)
            fun safe(o: Offset): Offset = if (isFiniteOffset(o)) o else Offset.Zero
            if (vertices.isNotEmpty()) {
                val path = Path()
                val first = safe(vertices.first().position)
                path.moveTo(first.x, first.y)
                for (i in 1 until vertices.size) {
                    val prev = vertices[i - 1]
                    val cur = vertices[i]
                    val c1 = safe(prev.position + prev.outHandle)
                    val c2 = safe(cur.position + cur.inHandle)
                    val end = safe(cur.position)
                    path.cubicTo(c1.x, c1.y, c2.x, c2.y, end.x, end.y)
                }
                if (closed && vertices.size > 1) {
                    val prev = vertices.last()
                    val cur = vertices.first()
                    val c1 = safe(prev.position + prev.outHandle)
                    val c2 = safe(cur.position + cur.inHandle)
                    val end = safe(cur.position)
                    path.cubicTo(c1.x, c1.y, c2.x, c2.y, end.x, end.y)
                    path.close()
                }
                drawPath(path, penColors.accentPrimary, style = Stroke(width = 2.dp.toPx()))
            }

            // Bezier tangent handles + dots
            val dotR = 5.dp.toPx()
            val handleR = 4.dp.toPx()
            vertices.forEach { v ->
                val base = safe(v.position)
                // incoming handle
                if (isFiniteOffset(v.inHandle) && v.inHandle != Offset.Zero) {
                    val hp = base + v.inHandle
                    drawLine(penColors.accentPrimary.copy(alpha = 0.6f), base, hp, strokeWidth = 1.5.dp.toPx())
                    drawCircle(penColors.accentPrimary, handleR, hp)
                }
                // outgoing handle
                if (isFiniteOffset(v.outHandle) && v.outHandle != Offset.Zero) {
                    val hp = base + v.outHandle
                    drawLine(penColors.accentPrimary.copy(alpha = 0.6f), base, hp, strokeWidth = 1.5.dp.toPx())
                    drawCircle(penColors.accentPrimary, handleR, hp)
                }
                // vertex dot
                drawCircle(penColors.surfaceElevated, dotR + 1.5.dp.toPx(), base)
                drawCircle(penColors.accentPrimary, dotR, base)
            }

            // transparent full-bleed background sink
            drawRect(
                Color.Transparent,
                size =
                    androidx.compose.ui.geometry
                        .Size(w, h),
            )
        }

        PenActionPads(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(8.dp),
            bezierHandles = bezierHandles,
            closed = closed,
            closeEnabled = vertices.size >= 3,
            onDropCorner = {
                if (vertices.size < MAX_PEN_VERTICES) {
                    val cx = compositionRect?.center?.x?.takeIf { it.isFinite() } ?: 200f
                    val cy = compositionRect?.center?.y?.takeIf { it.isFinite() } ?: 200f
                    vertices.add(
                        PenVertex(clampToCompositionRect(Offset(cx + vertices.size * 12f, cy), compositionRect)),
                    )
                    emit()
                }
            },
            onToggleBezierHandles = { bezierHandles = !bezierHandles },
            onClosePath = {
                // Matches TimelineEditCoordinator.commitPolygonContour: a closed shape needs >= 3 vertices.
                if (vertices.size >= 3) {
                    closed = !closed
                    emit()
                }
            },
            onUndoVertex = {
                if (vertices.isNotEmpty()) {
                    vertices.removeAt(vertices.lastIndex)
                    if (vertices.size < 3) closed = false
                    emit()
                }
            },
            onDone = {
                onContourCommit(vertices.toList(), closed)
            },
        )
    }
}

/**
 * Clamps [pos] into [rect] when it is finite and non-empty; non-finite input collapses to the
 * rect center (or [Offset.Zero]), so inverted/zero/NaN rects never emit NaN gesture positions.
 */
internal fun clampToCompositionRect(
    pos: Offset,
    rect: Rect?,
): Offset {
    val bounded =
        rect?.takeIf {
            it.width > 0f && it.height > 0f && it.left.isFinite() && it.right.isFinite() &&
                it.top.isFinite() && it.bottom.isFinite()
        }
    if (!pos.x.isFinite() || !pos.y.isFinite()) return bounded?.center ?: Offset.Zero
    if (bounded == null) return pos
    return Offset(pos.x.coerceIn(bounded.left, bounded.right), pos.y.coerceIn(bounded.top, bounded.bottom))
}

private enum class DragKind { NONE, VERTEX, IN_HANDLE, OUT_HANDLE }

private fun hitTest(
    vertices: List<PenVertex>,
    pos: Offset,
    hitRadiusPx: Float,
    includeHandles: Boolean,
): Pair<Int, DragKind> {
    var best = -1 to DragKind.NONE
    var bestDist = hitRadiusPx
    vertices.forEachIndexed { i, v ->
        val dVertex = dist(v.position, pos)
        if (dVertex <= bestDist) {
            bestDist = dVertex
            best = i to DragKind.VERTEX
        }
        if (includeHandles) {
            val dIn = dist(v.position + v.inHandle, pos)
            if (dIn <= bestDist) {
                bestDist = dIn
                best = i to DragKind.IN_HANDLE
            }
            val dOut = dist(v.position + v.outHandle, pos)
            if (dOut <= bestDist) {
                bestDist = dOut
                best = i to DragKind.OUT_HANDLE
            }
        }
    }
    return best
}

private fun dist(
    a: Offset,
    b: Offset,
): Float =
    if (!isFiniteOffset(a) || !isFiniteOffset(b)) {
        Float.POSITIVE_INFINITY
    } else {
        hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()).toFloat()
    }

@Composable
private fun BoxScope.PenActionPads(
    modifier: Modifier = Modifier,
    bezierHandles: Boolean,
    closed: Boolean,
    closeEnabled: Boolean = true,
    onDropCorner: () -> Unit,
    onToggleBezierHandles: () -> Unit,
    onClosePath: () -> Unit,
    onUndoVertex: () -> Unit,
    onDone: () -> Unit = {},
) {
    Row(
        modifier =
            modifier
                .testTag("pen_action_bar")
                .horizontalScroll(rememberScrollState())
                .background(
                    LocalKinetixColors.current.surfaceChrome.copy(alpha = 0.92f),
                    RoundedCornerShape(StudioShapeTokens.radiusMd),
                ).padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PenActionPad(label = "Corner", icon = PenIcons.DropCorner, tag = "pen_pad_corner", onClick = onDropCorner)
        PenActionPad(
            label = "Bezier",
            icon = PenIcons.BezierHandles,
            tag = "pen_pad_bezier",
            active = bezierHandles,
            stateDescription = if (bezierHandles) "On" else "Off",
            onClick = onToggleBezierHandles,
        )
        PenActionPad(
            label = "Close",
            icon = PenIcons.ClosePath,
            tag = "pen_pad_close",
            active = closed,
            enabled = closeEnabled,
            stateDescription = if (closed) "Closed" else "Open",
            onClick = onClosePath,
        )
        PenActionPad(label = "Undo", icon = StudioIcons.Undo, tag = "pen_pad_undo", onClick = onUndoVertex)
        // Done with explicit Pen Done semantics
        Row(
            modifier =
                Modifier
                    .testTag("pen_pad_done")
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics { contentDescription = "Pen Done" }
                    .background(LocalKinetixColors.current.accentSoft, RoundedCornerShape(StudioShapeTokens.radiusSm))
                    .clickable(role = Role.Button, onClick = onDone)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                "Done",
                color = LocalKinetixColors.current.accentPrimary,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
            )
        }
    }
}

@Composable
private fun PenActionPad(
    label: String,
    icon: ImageVector,
    tag: String,
    active: Boolean = false,
    enabled: Boolean = true,
    stateDescription: String? = null,
    onClick: () -> Unit,
) {
    val sd = stateDescription
    Row(
        modifier =
            Modifier
                .testTag(tag)
                .defaultMinSize(minWidth = PEN_ACTION_PAD_MIN_TOUCH_TARGET, minHeight = PEN_ACTION_PAD_MIN_TOUCH_TARGET)
                .semantics { if (sd != null) this.stateDescription = sd }
                .alpha(if (enabled) 1f else 0.38f)
                .background(
                    if (active) LocalKinetixColors.current.surfaceElevated else Color.Transparent,
                    RoundedCornerShape(StudioShapeTokens.radiusSm),
                ).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        androidx.compose.material3.Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (active) LocalKinetixColors.current.accentPrimary else LocalKinetixColors.current.inkPrimary,
            modifier = Modifier.size(16.dp),
        )
        Text(
            label,
            color = if (active) LocalKinetixColors.current.accentPrimary else LocalKinetixColors.current.inkPrimary,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
    }
}

/** Custom `by lazy` pen glyphs (no material-icons-extended). */
private object PenIcons {
    val DropCorner: ImageVector by lazy {
        ImageVector
            .Builder(
                name = "DropCorner",
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f,
            ).apply {
                path(stroke = SolidColor(ObsidianProPalette.accentPrimary), strokeLineWidth = 1.6f) {
                    moveTo(12f, 3f)
                    lineTo(21f, 12f)
                    lineTo(12f, 21f)
                    lineTo(3f, 12f)
                    close()
                }
                path(stroke = SolidColor(ObsidianProPalette.accentPrimary), strokeLineWidth = 1.2f) {
                    moveTo(12f, 8f)
                    lineTo(12f, 16f)
                    moveTo(8f, 12f)
                    lineTo(16f, 12f)
                }
            }.build()
    }

    val BezierHandles: ImageVector by lazy {
        ImageVector
            .Builder(
                name = "BezierHandles",
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f,
            ).apply {
                path(stroke = SolidColor(ObsidianProPalette.accentPrimary), strokeLineWidth = 1.6f) {
                    moveTo(4f, 18f)
                    lineTo(8f, 10f)
                    lineTo(12f, 12f)
                    lineTo(16f, 12f)
                    lineTo(20f, 6f)
                }
                path(fill = SolidColor(ObsidianProPalette.accentPrimary)) {
                    moveTo(2f, 16f)
                    lineTo(6f, 16f)
                    lineTo(4f, 20f)
                    close()
                    moveTo(18f, 4f)
                    lineTo(22f, 4f)
                    lineTo(20f, 8f)
                    close()
                }
            }.build()
    }

    val ClosePath: ImageVector by lazy {
        ImageVector
            .Builder(
                name = "ClosePath",
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f,
            ).apply {
                path(stroke = SolidColor(ObsidianProPalette.accentPrimary), strokeLineWidth = 1.6f) {
                    moveTo(12f, 3f)
                    lineTo(20f, 8f)
                    lineTo(17f, 18f)
                    lineTo(7f, 18f)
                    lineTo(4f, 8f)
                    close()
                }
            }.build()
    }

    private fun penIcon(
        name: String,
        extra: ImageVector.Builder.() -> Unit,
    ): ImageVector =
        ImageVector
            .Builder(
                name = name,
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f,
            ).apply {
                path(stroke = SolidColor(ObsidianProPalette.accentPrimary), strokeLineWidth = 1.6f) {
                    moveTo(4f, 4f)
                    lineTo(20f, 4f)
                    lineTo(20f, 20f)
                    lineTo(4f, 20f)
                    close()
                }
                extra()
            }.build()
}
