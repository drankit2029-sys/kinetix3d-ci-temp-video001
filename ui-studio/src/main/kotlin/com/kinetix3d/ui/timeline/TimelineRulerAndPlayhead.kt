// Kinetix3D Studio - ui-studio: sticky adaptive ruler, markers, snap guide and playhead cap.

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
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSp
import androidx.compose.ui.unit.sp
import com.kinetix3d.model.TimelineMarker
import com.kinetix3d.ui.BeatSnapMath
import com.kinetix3d.ui.MARKER_HIT_DP
import com.kinetix3d.ui.hitTestMarker
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.LocalLargeTouchTargets
import com.kinetix3d.ui.usToX
import com.kinetix3d.ui.xToUs
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.roundToInt

private val RULER_ZERO_CLEARANCE_DP = 10.dp
private const val MIN_RULER_ZOOM = 1e-4f
private const val MAX_RULER_ZOOM = 1e6f

/** Caps OS font scaling at 200% (finite >2.0x shrinks back) while leaving <=2.0x untouched (WCAG 1.4.4). */
internal fun scaledRulerTickStyle(
    base: TextStyle,
    fontScale: Float,
): TextStyle {
    val baseSp = if (base.fontSize.isSp) base.fontSize.value else 8f
    if (!fontScale.isFinite() || fontScale <= 2.0f) return base
    return base.copy(fontSize = (baseSp * (2.0f / fontScale)).sp)
}

internal fun effectiveRulerBandHeight(
    baseRulerHeight: Dp,
    fontScale: Float,
): Dp {
    if (!fontScale.isFinite() || fontScale <= 1.5f) return baseRulerHeight
    return maxOf(baseRulerHeight * (fontScale / 1.5f).coerceAtMost(1.35f), 24.dp)
}

internal fun filterNonOverlappingTickLabels(
    candidates: List<Pair<Float, Float>>,
    viewportWidthPx: Float,
    minGapPx: Float,
): List<Int> {
    if (!viewportWidthPx.isFinite() || viewportWidthPx <= 0f) return emptyList()
    val gap = if (minGapPx.isFinite()) minGapPx.coerceAtLeast(0f) else 0f
    var lastRight = Float.NEGATIVE_INFINITY
    val visible = ArrayList<Int>(candidates.size)
    candidates.forEachIndexed { index, (left, width) ->
        val valid =
            left.isFinite() && width.isFinite() && width >= 0f &&
                left >= 0f && left + width <= viewportWidthPx && left >= lastRight + gap
        if (valid) {
            visible += index
            lastRight = left + width
        }
    }
    return visible
}

private fun safeLiveZoom(raw: Float): Float = if (raw.isFinite() && raw in MIN_RULER_ZOOM..MAX_RULER_ZOOM) raw else 1f

private fun safeLivePivot(raw: Float): Float = if (raw.isFinite()) raw else 0f

private fun safeAddSaturating(
    a: Long,
    b: Long,
): Long =
    when {
        b > 0L && a > Long.MAX_VALUE - b -> Long.MAX_VALUE
        b < 0L && a < Long.MIN_VALUE - b -> Long.MIN_VALUE
        else -> a + b
    }

/** H:MM:SS.d / M:SS.d in Locale.US; negative input truncates to 0. */
private fun formatPlayheadStateTime(us: Long): String {
    val totalTenths = us.coerceAtLeast(0L) / 100_000L
    val totalSeconds = totalTenths / 10L
    val tenth = totalTenths % 10L
    val minutes = totalSeconds / 60L
    if (totalSeconds < 3600L) return String.format(Locale.US, "%d:%02d.%d", minutes, totalSeconds % 60L, tenth)
    return String.format(Locale.US, "%d:%02d:%02d.%d", totalSeconds / 3600L, minutes % 60L, totalSeconds % 60L, tenth)
}

private fun snapToBeats(
    rawUs: Long,
    maxUs: Long,
    enabled: Boolean,
    beats: List<Long>,
): Long = if (!enabled || beats.isEmpty()) rawUs else BeatSnapMath.snapToNearestBeat(rawUs, beats).coerceIn(0L, maxUs)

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
    val zeroClearancePx = with(density) { RULER_ZERO_CLEARANCE_DP.toPx() }
    val safeDurationUs = durationUs.coerceAtLeast(1L)
    val safeWidthPx = if (timelineWidthPx.isFinite() && timelineWidthPx > 0f) timelineWidthPx else 1f
    val isInteractive = durationUs > 0L && timelineWidthPx.isFinite() && timelineWidthPx > 0f
    val fontScaleHeight = effectiveRulerBandHeight(rulerHeight, density.fontScale)
    val baseTouchHeight =
        if (LocalLargeTouchTargets.current) rulerTouchHeight.coerceAtLeast(48.dp) else rulerTouchHeight
    val effectiveTouchHeight = maxOf(baseTouchHeight, fontScaleHeight)
    val effectiveMarkerRulerPx by rememberUpdatedState(
        maxOf(with(density) { fontScaleHeight.toPx() }, with(density) { effectiveTouchHeight.toPx() }),
    )

    fun Modifier.timelineScrubInput(relativeToCap: Boolean): Modifier =
        pointerInput(relativeToCap, durationUs, timelineWidthPx) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (down.isConsumed || !isInteractive) return@awaitEachGesture
                down.consume()
                currentOnScrubStart()
                val startUs = currentPlayhead().coerceIn(0L, safeDurationUs)
                var accumulatedPx = 0f

                fun seekTo(position: Offset) {
                    val rawUs =
                        if (relativeToCap) {
                            val deltaUs =
                                (accumulatedPx.toDouble() * safeDurationUs.toDouble() / safeWidthPx.toDouble()).toLong()
                            safeAddSaturating(startUs, deltaUs)
                        } else {
                            xToUs(position.x + currentScroll(), safeWidthPx, safeDurationUs)
                        }.coerceIn(0L, safeDurationUs)
                    val us = snapToBeats(rawUs, safeDurationUs, currentBeatSnapEnabled, currentBeatMarkers)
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
                            widthPx = safeWidthPx,
                            rulerPx = effectiveMarkerRulerPx,
                            durationUs = safeDurationUs,
                            hitPx = markerHitPx,
                        )
                    }
                if (marker != null) {
                    currentOnPlayheadChange(marker.ptsUs.coerceIn(0L, safeDurationUs))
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

    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .height(effectiveTouchHeight)
                .testTag("timeline_ruler")
                .semantics {
                    testTagsAsResourceId = true
                    contentDescription = "Timeline ruler"
                    val safePlayhead = currentPlayhead().coerceIn(0L, safeDurationUs)
                    val from = formatPlayheadStateTime(safePlayhead)
                    val to = formatPlayheadStateTime(safeDurationUs)
                    stateDescription = if (isInteractive) "$from of $to" else formatPlayheadStateTime(0L)
                    if (isInteractive) {
                        val progress = (safePlayhead.toDouble() / safeDurationUs.toDouble()).toFloat().coerceIn(0f, 1f)
                        progressBarRangeInfo = ProgressBarRangeInfo(current = progress, range = 0f..1f)
                        setProgress { target ->
                            if (!target.isFinite()) return@setProgress false
                            currentOnScrubStart()
                            val rawUs =
                                (target.coerceIn(0f, 1f).toDouble() * safeDurationUs.toDouble())
                                    .toLong()
                                    .coerceIn(0L, safeDurationUs)
                            val us = snapToBeats(rawUs, safeDurationUs, currentBeatSnapEnabled, currentBeatMarkers)
                            currentOnPlayheadChange(us)
                            currentOnScrubEnd()
                            true
                        }
                    } else {
                        disabled()
                    }
                },
    ) {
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
                        val fontScaleLocal = this.fontScale
                        val effectiveTickStyle = scaledRulerTickStyle(styleLocal, fontScaleLocal)
                        val minGapPx = 4.dp.toPx()
                        onDrawBehind {
                            val scroll = currentScroll().toFloat()
                            val zoom = safeLiveZoom(currentLiveZoom())
                            val pivot = safeLivePivot(currentLivePivot())

                            fun xOf(us: Long): Float = usToX(us, safeWidthPx, safeDurationUs) * zoom + pivot - scroll
                            val viewportWidth = size.width
                            val accent = colorsLocal.accentPrimary
                            val scaledBandPx =
                                minOf(effectiveRulerBandHeight(rulerHeight, fontScaleLocal).toPx(), size.height)
                            val bandPx = if (fontScaleLocal > 1.5f) scaledBandPx else rulerBandPx
                            drawRect(colorsLocal.surfaceElevated, size = Size(viewportWidth, bandPx))
                            if (isInteractive && outPointUs > inPointUs) {
                                val inX = xOf(inPointUs)
                                val outX = xOf(outPointUs)
                                if (inX.isFinite() && outX.isFinite()) {
                                    val rangeW = (outX - inX).coerceAtLeast(1f)
                                    drawRect(accent.copy(alpha = 0.16f), Offset(inX, 0f), Size(rangeW, bandPx))
                                    drawLine(accent, Offset(inX, 0f), Offset(inX, bandPx), strokeWidth = 2f)
                                    drawLine(accent, Offset(outX, 0f), Offset(outX, bandPx), strokeWidth = 2f)
                                }
                            }
                            if (isInteractive && stepLocal > 0L) {
                                val startPx = ((scroll - pivot) / zoom).coerceIn(0f, safeWidthPx)
                                val endPx = ((scroll - pivot + viewportWidth) / zoom).coerceIn(0f, safeWidthPx)
                                val startUs = xToUs(startPx, safeWidthPx, safeDurationUs)
                                val endUs = xToUs(endPx, safeWidthPx, safeDurationUs)
                                var tickUs = (startUs / stepLocal) * stepLocal
                                val loopEndUs =
                                    if (endUs > Long.MAX_VALUE - stepLocal) Long.MAX_VALUE else endUs + stepLocal
                                val maxTicks = (viewportWidth / 2f).toInt().coerceIn(1, 2000)
                                val rawStride = ((endUs - startUs).coerceAtLeast(0L) / maxTicks).coerceAtLeast(1L)
                                val drawStepUs =
                                    if (rawStride <= stepLocal) {
                                        stepLocal
                                    } else {
                                        val steps = ((rawStride - 1L) / stepLocal) + 1L
                                        if (steps > Long.MAX_VALUE / stepLocal) Long.MAX_VALUE else steps * stepLocal
                                    }
                                val labels =
                                    if (fontScaleLocal > 1.5f) ArrayList<Pair<Float, TextLayoutResult>>() else null
                                var lastMeasured = Float.NEGATIVE_INFINITY
                                val maxMeasured = (viewportWidth / minGapPx.coerceAtLeast(1f)).toInt() + 2
                                while (tickUs <= loopEndUs) {
                                    val x = xOf(tickUs)
                                    if (x.isFinite() && x >= -2f && x <= viewportWidth + 2f) {
                                        drawLine(
                                            colorsLocal.dividerHairline,
                                            Offset(x, 0f),
                                            Offset(x, bandPx),
                                            strokeWidth = 1f,
                                        )
                                        val leftPx = if (tickUs == 0L) x + zeroPx else x + 3f
                                        val text = AnnotatedString(currentTickLabelFormatter(tickUs))
                                        if (labels == null) {
                                            drawText(
                                                measurerLocal.measure(text, styleLocal),
                                                topLeft = Offset(leftPx, 4f),
                                            )
                                        } else if (leftPx >= 0f &&
                                            leftPx < size.width &&
                                            leftPx >= lastMeasured + minGapPx &&
                                            labels.size < maxMeasured
                                        ) {
                                            val label = measurerLocal.measure(text, effectiveTickStyle)
                                            lastMeasured = leftPx
                                            labels += leftPx to label
                                        }
                                    }
                                    if (tickUs > Long.MAX_VALUE - drawStepUs) break
                                    tickUs += drawStepUs
                                }
                                if (labels != null && labels.isNotEmpty()) {
                                    val visible =
                                        filterNonOverlappingTickLabels(
                                            labels.map {
                                                it.first to
                                                    it.second.size.width
                                                        .toFloat()
                                            },
                                            viewportWidth,
                                            minGapPx,
                                        )
                                    clipRect(0f, 0f, size.width, bandPx) {
                                        visible.forEach { index ->
                                            val (left, layout) = labels[index]
                                            val top = ((bandPx - layout.size.height) / 2f).coerceAtLeast(0f)
                                            drawText(layout, topLeft = Offset(left, top))
                                        }
                                    }
                                }
                            }
                            val warn = colorsLocal.semanticWarn
                            currentMarkers.forEach { marker ->
                                val x = xOf(marker.ptsUs)
                                if (isInteractive && x.isFinite() && x >= -4f && x <= viewportWidth + 4f) {
                                    drawLine(warn, Offset(x, 0f), Offset(x, bandPx), strokeWidth = 2f)
                                    drawDiamond(Offset(x, 3f), 3f, warn)
                                }
                            }
                            currentActiveSnap()?.let { snapUs ->
                                val snapX = xOf(snapUs)
                                if (isInteractive && snapX.isFinite()) {
                                    drawLine(accent, Offset(snapX, 0f), Offset(snapX, size.height), strokeWidth = 1f)
                                    drawDiamond(Offset(snapX, 3f), 3.5f, accent)
                                }
                            }
                            val playheadX = xOf(currentPlayhead())
                            if (isInteractive && playheadX.isFinite()) {
                                drawLine(accent, Offset(playheadX, 0f), Offset(playheadX, size.height), 1.5.dp.toPx())
                            }
                        }
                    },
        )
        if (isInteractive) {
            Box(
                modifier =
                    Modifier
                        .offset {
                            val capZoom = safeLiveZoom(currentLiveZoom())
                            val capPivot = safeLivePivot(currentLivePivot())
                            val capX =
                                usToX(currentPlayhead(), safeWidthPx, safeDurationUs) * capZoom + capPivot -
                                    currentScroll() - capHalfPx
                            val safeCapX = if (capX.isFinite()) capX.roundToInt() else 0
                            IntOffset(safeCapX, 0)
                        }.size(48.dp, effectiveTouchHeight)
                        .clearAndSetSemantics {}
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
