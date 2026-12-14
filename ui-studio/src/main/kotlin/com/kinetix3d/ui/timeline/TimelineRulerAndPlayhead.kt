/* Kinetix3D Studio - ui-studio: sticky adaptive ruler, markers, snap guide and playhead cap. */

package com.kinetix3d.ui.timeline

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.model.TimelineMarker
import com.kinetix3d.ui.BeatSnapMath
import com.kinetix3d.ui.MARKER_HIT_DP
import com.kinetix3d.ui.hitTestMarker
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.usToX
import com.kinetix3d.ui.xToUs
import kotlin.math.hypot
import kotlin.math.roundToInt

private val RulerZeroClearanceDp = 10.dp

/**
 * Sticky adaptive ruler + playhead. Tick intervals are solved by the injected
 * [rulerStepUsProvider] and only ticks inside the visible viewport are measured
 * and drawn, so long compositions cost nothing upfront.
 */
@Composable
internal fun TimelineRulerAndPlayhead(
    playheadUsProvider: () -> Long,
    durationUs: Long,
    timelineWidthPx: Float,
    scrollPxProvider: () -> Int,
    inPointUs: Long,
    outPointUs: Long,
    markers: List<TimelineMarker>,
    rulerHeight: Dp,
    rulerTouchHeight: Dp,
    onPlayheadChange: (Long) -> Unit,
    pxPerSecond: Float,
    onScrubStart: () -> Unit = {},
    onScrubEnd: () -> Unit = {},
    beatSnapEnabled: Boolean = false,
    beatMarkersUs: List<Long> = emptyList(),
    activeSnapUsProvider: () -> Long? = { null },
    liveZoomFactorProvider: () -> Float = { 1f },
    liveZoomPivotOffsetPxProvider: () -> Float = { 0f },
    rulerStepUsProvider: (Float) -> Long = { 5_000_000L },
    tickLabelFormatter: (Long) -> String = { "${it / 1_000_000}s" },
    onEdgeAutoScroll: ((Float) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val stepUs = remember(pxPerSecond, rulerStepUsProvider) { rulerStepUsProvider(pxPerSecond) }
    val tickStyle = remember(colors.inkSecondary) { TextStyle(color = colors.inkSecondary, fontSize = 8.sp) }
    val currentPlayhead by rememberUpdatedState(playheadUsProvider)
    val currentOnPlayheadChange by rememberUpdatedState(onPlayheadChange)
    val currentOnScrubStart by rememberUpdatedState(onScrubStart)
    val currentOnScrubEnd by rememberUpdatedState(onScrubEnd)
    val currentMarkers by rememberUpdatedState(markers)
    val currentBeatSnapEnabled by rememberUpdatedState(beatSnapEnabled)
    val currentBeatMarkers by rememberUpdatedState(beatMarkersUs)
    val currentOnEdgeAutoScroll by rememberUpdatedState(onEdgeAutoScroll)
    val currentTickLabelFormatter by rememberUpdatedState(tickLabelFormatter)
    val currentActiveSnap by rememberUpdatedState(activeSnapUsProvider)
    val currentLiveZoom by rememberUpdatedState(liveZoomFactorProvider)
    val currentLivePivot by rememberUpdatedState(liveZoomPivotOffsetPxProvider)
    val currentScroll by rememberUpdatedState(scrollPxProvider)
    val capHalfPx = with(density) { 24.dp.toPx() }
    val markerHitPx = with(density) { MARKER_HIT_DP.dp.toPx() }
    val rulerHeightPx = with(density) { rulerHeight.toPx() }
    val zeroClearancePx = with(density) { RulerZeroClearanceDp.toPx() }

    fun Modifier.timelineScrubInput(relativeToCap: Boolean): Modifier =
        pointerInput(relativeToCap, durationUs, timelineWidthPx) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (down.isConsumed) return@awaitEachGesture
                down.consume()
                currentOnScrubStart()
                val startUs = currentPlayhead().coerceIn(0L, durationUs)
                var accumulatedPx = 0f

                fun seekTo(position: Offset) {
                    val rawUs =
                        if (relativeToCap) {
                            (startUs + (accumulatedPx / timelineWidthPx * durationUs).toLong())
                        } else {
                            xToUs(position.x + currentScroll(), timelineWidthPx, durationUs)
                        }.coerceIn(0L, durationUs)
                    val us =
                        if (currentBeatSnapEnabled && currentBeatMarkers.isNotEmpty()) {
                            BeatSnapMath.snapToNearestBeat(rawUs, currentBeatMarkers).coerceIn(0L, durationUs)
                        } else {
                            rawUs
                        }
                    currentOnPlayheadChange(us)
                }
                val marker =
                    if (relativeToCap) {
                        null
                    } else {
                        hitTestMarker(
                            x = down.position.x + currentScroll(),
                            y = down.position.y,
                            markers = currentMarkers,
                            widthPx = timelineWidthPx,
                            rulerPx = rulerHeightPx,
                            durationUs = durationUs,
                            hitPx = markerHitPx,
                        )
                    }
                if (marker != null) {
                    currentOnPlayheadChange(marker.ptsUs)
                } else {
                    seekTo(down.position)
                }
                var markerDragArmed = marker == null
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    change.consume()
                    accumulatedPx += change.positionChange().x
                    val dx = change.position.x - down.position.x
                    val dy = change.position.y - down.position.y
                    if (!markerDragArmed && hypot(dx, dy) > viewConfiguration.touchSlop) markerDragArmed = true
                    if (markerDragArmed) seekTo(change.position)
                    if (!relativeToCap) {
                        val viewport = size.width.toFloat()
                        val edge = viewport * 0.1f
                        val pastEdge = change.position.x - (viewport - edge)
                        val delta =
                            when {
                                change.position.x < edge -> -(edge - change.position.x).coerceAtLeast(8f)
                                pastEdge > 0f -> pastEdge.coerceAtLeast(8f)
                                else -> 0f
                            }
                        if (delta != 0f) currentOnEdgeAutoScroll?.invoke(delta)
                    }
                }
                currentOnScrubEnd()
            }
        }

    Box(modifier = modifier.fillMaxWidth().height(rulerTouchHeight).testTag("timeline_ruler")) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .timelineScrubInput(relativeToCap = false)
                    .drawWithCache {
                        val colorsLocal = colors
                        val styleLocal = tickStyle
                        val measurerLocal = textMeasurer
                        val rulerBandPx = rulerHeightPx
                        val zeroPx = zeroClearancePx
                        val stepLocal = stepUs
                        onDrawBehind {
                            val durLocal = durationUs.coerceAtLeast(1L)
                            val scroll = currentScroll().toFloat()
                            val zoom = currentLiveZoom().let { if (it.isFinite() && it > 0f) it else 1f }
                            val pivot = currentLivePivot()
                            fun xOf(us: Long): Float = usToX(us, timelineWidthPx, durLocal) * zoom + pivot - scroll
                            val viewportWidth = size.width
                            val accent = colorsLocal.accentPrimary
                            drawRect(colorsLocal.surfaceElevated, size = Size(viewportWidth, rulerBandPx))
                            if (outPointUs > inPointUs) {
                                val inX = xOf(inPointUs)
                                val outX = xOf(outPointUs)
                                drawRect(
                                    color = accent.copy(alpha = 0.16f),
                                    topLeft = Offset(inX, 0f),
                                    size = Size((outX - inX).coerceAtLeast(1f), rulerBandPx),
                                )
                                drawLine(accent, Offset(inX, 0f), Offset(inX, rulerBandPx), strokeWidth = 2f)
                                drawLine(accent, Offset(outX, 0f), Offset(outX, rulerBandPx), strokeWidth = 2f)
                            }
                            if (stepLocal > 0L) {
                                val startPx = ((scroll - pivot) / zoom).coerceIn(0f, timelineWidthPx)
                                val endPx = ((scroll - pivot + viewportWidth) / zoom).coerceIn(0f, timelineWidthPx)
                                val startUs = xToUs(startPx, timelineWidthPx, durLocal)
                                val endUs = xToUs(endPx, timelineWidthPx, durLocal)
                                var tickUs = (startUs / stepLocal) * stepLocal
                                while (tickUs <= endUs + stepLocal) {
                                    val x = xOf(tickUs)
                                    if (x >= -2f && x <= viewportWidth + 2f) {
                                        drawLine(
                                            colorsLocal.dividerHairline,
                                            Offset(x, 0f),
                                            Offset(x, rulerBandPx),
                                            strokeWidth = 1f,
                                        )
                                        val label = measurerLocal.measure(
                                            AnnotatedString(currentTickLabelFormatter(tickUs)),
                                            styleLocal,
                                        )
                                        drawText(
                                            label,
                                            topLeft = Offset(if (tickUs == 0L) x + zeroPx else x + 3f, 4f),
                                        )
                                    }
                                    tickUs += stepLocal
                                }
                            }
                            val warn = colorsLocal.semanticWarn
                            currentMarkers.forEach { marker ->
                                val x = xOf(marker.ptsUs)
                                if (x >= -4f && x <= viewportWidth + 4f) {
                                    drawLine(warn, Offset(x, 0f), Offset(x, rulerBandPx), strokeWidth = 2f)
                                    drawDiamond(Offset(x, 3f), 3f, warn)
                                }
                            }
                            currentActiveSnap()?.let { snapUs ->
                                val snapX = xOf(snapUs)
                                drawLine(accent, Offset(snapX, 0f), Offset(snapX, size.height), strokeWidth = 1f)
                                drawDiamond(Offset(snapX, 3f), 3.5f, accent)
                            }
                            val playheadX = xOf(currentPlayhead())
                            drawLine(accent, Offset(playheadX, 0f), Offset(playheadX, size.height), 1.5.dp.toPx())
                        }
                    },
        )
        Box(
            modifier =
                Modifier
                    .offset {
                        val capX = usToX(currentPlayhead(), timelineWidthPx, durationUs) - currentScroll() - capHalfPx
                        IntOffset(capX.roundToInt(), 0)
                    }.size(48.dp, rulerTouchHeight)
                    .timelineScrubInput(relativeToCap = true),
            contentAlignment = Alignment.TopCenter,
        ) {
            Canvas(modifier = Modifier.width(12.dp).height(16.dp)) {
                val capW = size.width
                val capH = size.height
                val path =
                    Path().apply {
                        moveTo(capW * 0.2f, 0f)
                        lineTo(capW * 0.8f, 0f)
                        lineTo(capW * 0.8f, capH * 0.62f)
                        lineTo(capW * 0.5f, capH)
                        lineTo(capW * 0.2f, capH * 0.62f)
                        close()
                    }
                drawPath(path, color = colors.accentPrimary)
            }
        }
    }
}

private fun DrawScope.drawDiamond(
    center: Offset,
    radius: Float,
    color: Color,
) {
    val path =
        Path().apply {
            moveTo(center.x, center.y - radius)
            lineTo(center.x + radius, center.y)
            lineTo(center.x, center.y + radius)
            lineTo(center.x - radius, center.y)
            close()
        }
    drawPath(path, color)
}
