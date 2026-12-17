/* Kinetix3D Studio - ui-studio: static tracks layer with draw-phase pinch, Pro-NLE badges and TalkBack selection. */

package com.kinetix3d.ui.timeline

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.model.MIN_CLIP_DURATION_US
import com.kinetix3d.ui.ClipEdge
import com.kinetix3d.ui.ClipEdgeHit
import com.kinetix3d.ui.TRIM_EDGE_INNER_HIT_DP
import com.kinetix3d.ui.TRIM_EDGE_OUTER_HIT_DP
import com.kinetix3d.ui.TimelineProjectUi
import com.kinetix3d.ui.hitTestClip
import com.kinetix3d.ui.hitTestClipEdge
import com.kinetix3d.ui.resolveTrackAtY
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.usToX
import kotlin.math.abs
import kotlin.math.absoluteValue
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.withTimeoutOrNull

private const val ClipLabelMinWidthDp = 36f

/**
 * Static tracks layer. Pinch zoom is applied in the draw phase via
 * [liveZoomFactorProvider]/[liveZoomPivotOffsetPxProvider] so an active pinch
 * never recomposes.
 */
@Composable
internal fun TimelineClipCanvas(
    project: TimelineProjectUi,
    durationUs: Long,
    timelineWidthPx: Float,
    trackHeight: Dp,
    selectedClipId: String?,
    onSelectClip: (String?) -> Unit,
    thumbnails: Map<String, ImageBitmap> = emptyMap(),
    waveforms: Map<String, FloatArray> = emptyMap(),
    visibleStartUs: Long = 0L,
    visibleEndUs: Long = Long.MAX_VALUE,
    filmstripTileCountProvider: (String) -> Int = { 0 },
    filmstripRevisionProvider: () -> Int = { 0 },
    filmstripBucketCount: Int = 6,
    filmstripTileProvider: (clipId: String, bucketIndex: Int) -> ImageBitmap? = { _, _ -> null },
    liveZoomFactorProvider: () -> Float = { 1f },
    liveZoomPivotOffsetPxProvider: () -> Float = { 0f },
    trimGripEnabledProvider: (Float) -> Boolean = { it >= 56f },
    edgeHitTester: (
        x: Float,
        y: Float,
        project: TimelineProjectUi,
        widthPx: Float,
        rulerPx: Float,
        trackPx: Float,
        durationUs: Long,
        edgeHitPx: Float,
        selectedClipId: String?,
        outerEdgeHitPx: Float,
    ) -> ClipEdgeHit? = { x, y, proj, wPx, rPx, tPx, durUs, eHitPx, selId, outHitPx ->
        hitTestClipEdge(x, y, proj, wPx, rPx, tPx, durUs, eHitPx, selId, outHitPx)
    },
    labelLeftInsetProvider: (Boolean, Boolean, Float) -> Float = { selected, gripEnabled, density ->
        (if (selected && gripEnabled) 14f else 8f) * density
    },
    keyframeOffsetsProvider: (String) -> List<Long> = { emptyList() },
    isLinkedAudioVideoProvider: (String) -> Boolean = { false },
    speedBadgeProvider: (String) -> String? = { null },
    isClipMutedProvider: (String) -> Boolean = { false },
    isTrackLockedProvider: (String) -> Boolean = { false },
    isTrackShyProvider: (String) -> Boolean = { false },
    onTrimCommit: (clipId: String, newInUs: Long, newOutUs: Long) -> Unit = { _, _, _ -> },
    onMoveCommit: (clipId: String, newStartUs: Long) -> Unit = { _, _ -> },
    onMoveToTrackCommit: ((clipId: String, targetTrackId: String, newStartUs: Long) -> Unit)? = null,
    onOpenNodeStudio: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    var longPressClipId by remember { mutableStateOf<String?>(null) }
    val localDensity = LocalDensity.current
    val fontScale = localDensity.fontScale
    val trackHeightPx = with(localDensity) { trackHeight.toPx() }
    // Toggling the cross-track commit lambda must never leave the gesture loop stale.
    val currentOnMoveToTrackCommit by rememberUpdatedState(onMoveToTrackCommit)
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = remember(colors.inkPrimary) {
        TextStyle(color = colors.inkPrimary, fontSize = 10.sp, fontWeight = FontWeight.Medium)
    }
    val speedStyle = remember(colors.accentPrimary) {
        TextStyle(color = colors.accentPrimary, fontSize = 8.sp, fontWeight = FontWeight.SemiBold)
    }
    val clipLabelLayouts = remember(project, fontScale, textMeasurer, labelStyle) {
        project.tracks.flatMap { it.clips }.associate { clip ->
            clip.id to textMeasurer.measure(AnnotatedString(clip.label), labelStyle)
        }
    }
    val speedBadgeLayouts = remember(project, textMeasurer, speedStyle) {
        project.tracks.flatMap { it.clips }.mapNotNull { clip ->
            val badge = speedBadgeProvider(clip.id) ?: return@mapNotNull null
            clip.id to textMeasurer.measure(AnnotatedString(badge), speedStyle)
        }.toMap()
    }
    val avBadgeLayout = remember(textMeasurer, colors.inkPrimary) {
        textMeasurer.measure(AnnotatedString("A/V"), badgeTextStyle(colors.inkPrimary))
    }
    val muteBadgeLayout = remember(textMeasurer, colors.inkSecondary) {
        textMeasurer.measure(AnnotatedString("MUTE"), badgeTextStyle(colors.inkSecondary))
    }
    val clipCount = project.tracks.sumOf { it.clips.size }
    val prioritizedClips =
        remember(project, visibleStartUs, visibleEndUs) {
            project.tracks
                .flatMap { track -> track.clips.map { clip -> track to clip } }
                .sortedBy { (_, clip) ->
                    val clipEnd = clip.startUs + clip.durationUs
                    when {
                        clip.startUs <= visibleEndUs && clipEnd >= visibleStartUs -> 0L
                        clip.startUs > visibleEndUs -> clip.startUs - visibleEndUs
                        else -> visibleStartUs - clipEnd
                    }
                }
        }

    fun DrawScope.drawClipFilmstrip(
        clipId: String,
        bounds: Rect,
        clipAlpha: Float,
    ) {
        @Suppress("UNUSED_VARIABLE")
        val revision = filmstripRevisionProvider()
        val size = IntSize(bounds.width.roundToInt().coerceAtLeast(1), bounds.height.roundToInt().coerceAtLeast(1))
        val tiles = filmstripTileCountProvider(clipId)
        val draws =
            if (tiles > 0 && filmstripBucketCount > 0 && bounds.width > 0f && bounds.height > 0f) {
                planFilmstripTiles(size.width, filmstripBucketCount) { filmstripTileProvider(clipId, it) }
            } else {
                emptyList()
            }
        draws.forEach { (span, tile) ->
            drawImage(
                tile,
                dstOffset = IntOffset(bounds.left.roundToInt() + span.first, bounds.top.roundToInt()),
                dstSize = IntSize(span.count(), size.height),
                alpha = clipAlpha,
            )
        }
        val thumbnail = thumbnails[clipId]
        if (draws.isEmpty() && thumbnail != null) {
            drawImage(
                thumbnail,
                dstOffset = IntOffset(bounds.left.roundToInt(), bounds.top.roundToInt()),
                dstSize = size,
                alpha = clipAlpha,
            )
        }
    }

    Box(modifier = modifier) {
    Canvas(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(trackHeight * project.tracks.size)
                .graphicsLayer {}
                .testTag("timeline_tracks_canvas")
                .semantics {
                    contentDescription = "Timeline tracks, $clipCount clips"
                    customActions =
                        buildList {
                            if (selectedClipId != null) {
                                add(
                                    CustomAccessibilityAction("Clear selection") {
                                        onSelectClip(null)
                                        true
                                    },
                                )
                            }
                            prioritizedClips.take(31).forEach { (track, clip) ->
                                add(
                                    CustomAccessibilityAction("Select ${clip.label} on ${track.name}") {
                                        onSelectClip(clip.id)
                                        true
                                    },
                                )
                            }
                        }
                }
                .pointerInput(project, selectedClipId, timelineWidthPx, durationUs, trackHeightPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (down.isConsumed) return@awaitEachGesture
                        down.consume()
                            if (project.tracks.isEmpty() || trackHeightPx <= 0f) return@awaitEachGesture
                        val innerEdgeHitPx = TRIM_EDGE_INNER_HIT_DP.dp.toPx()
                        val outerEdgeHitPx = TRIM_EDGE_OUTER_HIT_DP.dp.toPx()
                        val edgeHit =
                            edgeHitTester(
                                down.position.x,
                                down.position.y,
                                project,
                                timelineWidthPx,
                                0f,
                                trackHeightPx,
                                durationUs,
                                innerEdgeHitPx,
                                selectedClipId,
                                outerEdgeHitPx,
                            )
                        val hitClip =
                            edgeHit?.clip
                                ?: hitTestClip(
                                    x = down.position.x,
                                    y = down.position.y,
                                    project = project,
                                    widthPx = timelineWidthPx,
                                    rulerPx = 0f,
                                    trackPx = trackHeightPx,
                                    durationUs = durationUs,
                                )
                        if (hitClip == null) {
                            onSelectClip(null)
                            return@awaitEachGesture
                        }
                        onSelectClip(hitClip.id)
                        val slop = viewConfiguration.touchSlop
                        val longPressMs = viewConfiguration.longPressTimeoutMillis
                            val allowVerticalDrag = edgeHit == null && currentOnMoveToTrackCommit != null
                        var totalDx = 0f
                            var totalDy = 0f
                        var dragged = false
                        var longPressed = false
                        while (true) {
                            val remainingMs = longPressMs - (android.os.SystemClock.uptimeMillis() - down.uptimeMillis)
                            val event =
                                if (!dragged && remainingMs > 0L) {
                                    withTimeoutOrNull(remainingMs) { awaitPointerEvent() }
                                } else {
                                    awaitPointerEvent()
                                }
                            if (event == null) {
                                    if (!dragged && abs(totalDx) <= slop && abs(totalDy) <= slop) {
                                    longPressed = true
                                    longPressClipId = hitClip.id
                                }
                                break
                            }
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            change.consume()
                            totalDx += change.positionChange().x
                                totalDy += change.positionChange().y
                                if (!dragged && (abs(totalDx) > slop || (allowVerticalDrag && abs(totalDy) > slop))) {
                                    dragged = true
                                }
                        }
                        if (longPressed) return@awaitEachGesture
                        if (!dragged || timelineWidthPx <= 0f || durationUs <= 0L) return@awaitEachGesture
                        val deltaUs = (totalDx / timelineWidthPx * durationUs).roundToLong()
                        if (edgeHit != null) {
                                if (deltaUs == 0L) return@awaitEachGesture
                            val startUs = edgeHit.clip.startUs
                            val endUs = startUs + edgeHit.clip.durationUs
                            val (newIn, newOut) =
                                when (edgeHit.edge) {
                                    ClipEdge.START ->
                                        (startUs + deltaUs).coerceIn(0L, endUs - MIN_CLIP_DURATION_US) to endUs
                                    ClipEdge.END ->
                                        startUs to (endUs + deltaUs).coerceAtLeast(startUs + MIN_CLIP_DURATION_US)
                                }
                            onTrimCommit(edgeHit.clip.id, newIn, newOut)
                        } else {
                                val releaseY =
                                    (down.position.y + totalDy)
                                        .coerceIn(0f, (project.tracks.size * trackHeightPx - 1f).coerceAtLeast(0f))
                                val targetTrack =
                                    resolveTrackAtY(y = releaseY, project = project, rulerPx = 0f, trackPx = trackHeightPx)
                            val sourceIndex =
                                project.tracks.indexOfFirst { track -> track.clips.any { it.id == hitClip.id } }
                                val sourceTrack = project.tracks.getOrNull(sourceIndex)
                                val canCrossTrack =
                                    currentOnMoveToTrackCommit != null && targetTrack != null && sourceTrack != null &&
                                        targetTrack.trackId != sourceTrack.trackId && targetTrack.type == sourceTrack.type
                                if (deltaUs == 0L && !canCrossTrack) return@awaitEachGesture
                                val newStart = (hitClip.startUs + deltaUs).coerceAtLeast(0L)
                                val crossTrackCommit = currentOnMoveToTrackCommit
                                if (canCrossTrack && crossTrackCommit != null) {
                                    crossTrackCommit.invoke(hitClip.id, targetTrack!!.trackId, newStart)
                            } else {
                                onMoveCommit(hitClip.id, newStart)
                            }
                        }
                    }
                },
    ) {
        val duration = durationUs.coerceAtLeast(1L)
        val zoom = liveZoomFactorProvider().let { if (it.isFinite() && it > 0f) it else 1f }
        val pivot = liveZoomPivotOffsetPxProvider()
        val densityValue = density
        fun xOf(us: Long): Float = usToX(us, timelineWidthPx, duration) * zoom + pivot
        project.tracks.forEachIndexed { index, track ->
            val laneTop = index * trackHeightPx
            drawRect(
                color = if (index % 2 == 0) colors.surfaceElevated else colors.surfaceChrome,
                topLeft = Offset(0f, laneTop),
                size = Size(size.width, trackHeightPx),
            )
            if (isTrackLockedProvider(track.trackId)) {
                drawLockStripes(laneTop, trackHeightPx, size.width, colors.inkMuted.copy(alpha = 0.14f))
            }
            track.clips.forEach { clip ->
                val left = xOf(clip.startUs)
                val right = xOf(clip.startUs + clip.durationUs)
                val clipWidth = (right - left).coerceAtLeast(1f)
                val clipTop = laneTop + 2.dp.toPx()
                val clipHeight = (trackHeightPx - 4.dp.toPx()).coerceAtLeast(4.dp.toPx())
                val selected = clip.id == selectedClipId
                val muted = isClipMutedProvider(clip.id) || track.isMuted
                val shy = isTrackShyProvider(track.trackId)
                val clipAlpha = if (muted) 0.48f else if (shy) 0.55f else 1f
                val corner = CornerRadius(6.dp.toPx(), 6.dp.toPx())
                val roundedPath =
                    Path().apply {
                        addRoundRect(RoundRect(left, clipTop, right, clipTop + clipHeight, corner))
                    }
                clipPath(roundedPath) {
                    drawRect(clip.color.copy(alpha = clipAlpha))
                    drawClipFilmstrip(clip.id, Rect(left, clipTop, right, clipTop + clipHeight), clipAlpha)
                    if (!clip.isVideo) {
                        waveforms[clip.id]?.let { samples ->
                            drawWaveform(
                                samples = samples,
                                left = left,
                                right = right,
                                top = clipTop,
                                height = clipHeight,
                                color = colors.semanticSuccess.copy(alpha = 0.6f),
                            )
                        }
                    }
                }
                val gripEnabled = trimGripEnabledProvider(clipWidth / densityValue)
                if (selected) {
                    drawRoundRect(
                        color = colors.accentPrimary,
                        topLeft = Offset(left, clipTop),
                        size = Size(clipWidth, clipHeight),
                        cornerRadius = corner,
                        style = Stroke(2.dp.toPx()),
                    )
                    if (gripEnabled) {
                        val gripWidth = 3.dp.toPx()
                        drawRoundRect(
                            color = colors.accentPrimary,
                            topLeft = Offset(left + 1.dp.toPx(), clipTop),
                            size = Size(gripWidth, clipHeight),
                            cornerRadius = CornerRadius(2.dp.toPx()),
                        )
                        drawRoundRect(
                            color = colors.accentPrimary,
                            topLeft = Offset(right - gripWidth - 1.dp.toPx(), clipTop),
                            size = Size(gripWidth, clipHeight),
                            cornerRadius = CornerRadius(2.dp.toPx()),
                        )
                    }
                }
                if (clipWidth / densityValue >= ClipLabelMinWidthDp) {
                    val inset = labelLeftInsetProvider(selected, gripEnabled, densityValue)
                    clipLabelLayouts[clip.id]?.let { layout ->
                        clipPath(roundedPath) {
                            drawText(layout, topLeft = Offset(left + inset, clipTop + 3.dp.toPx()))
                        }
                    }
                }
                keyframeOffsetsProvider(clip.id).forEach { offsetUs ->
                    val keyframeX = xOf(clip.startUs + offsetUs)
                    if (keyframeX in left..right) {
                        drawDiamond(
                            center = Offset(keyframeX, clipTop + clipHeight - 6.dp.toPx()),
                            radius = 1.75.dp.toPx(),
                            color = colors.semanticWarn,
                        )
                    }
                }
                var badgeX = left + 4.dp.toPx()
                val badgeY = clipTop + clipHeight - 12.dp.toPx()
                val badgeMaxRight = right - 2.dp.toPx()
                if (isLinkedAudioVideoProvider(clip.id)) {
                    val avBg = colors.surfaceElevated
                    badgeX = drawClipBadge(avBadgeLayout, badgeX, badgeY, avBg, badgeMaxRight) + 3.dp.toPx()
                }
                speedBadgeLayouts[clip.id]?.let { layout ->
                    badgeX = drawClipBadge(layout, badgeX, badgeY, colors.accentSoft, badgeMaxRight) + 3.dp.toPx()
                }
                if (muted) {
                    drawClipBadge(muteBadgeLayout, badgeX, badgeY, colors.surfaceControl, badgeMaxRight)
                }
            }
        }
    }
    TimelineClipContextMenu(
        expanded = longPressClipId != null,
        onDismissRequest = { longPressClipId = null },
        onOpenNodeStudio = {
            longPressClipId = null
            onOpenNodeStudio()
        },
    )
    }
}

/** Long-press clip context menu, extracted so its 48.dp row is testable in isolation. */
@Composable
internal fun TimelineClipContextMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    onOpenNodeStudio: () -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = Modifier.semantics { testTagsAsResourceId = true },
    ) {
        DropdownMenuItem(
            text = { Text("Open in Node Comp", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            onClick = onOpenNodeStudio,
            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("clip_long_press_open_node_comp"),
        )
    }
}

/**
 * Interactive empty-state overlay mounted outside the scrolling canvas so it
 * centers in the true visible tracks viewport at 320x186 dp / fontScale 1.5f.
 */
@Composable
internal fun TimelineEmptyStateOverlay(
    onImportMedia: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        if (maxHeight < 132.dp) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                EmptyImportCta(onImportMedia = onImportMedia)
            }
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = StudioIcons.Filmstrip,
                    contentDescription = null,
                    tint = colors.inkMuted,
                    modifier = Modifier.size(24.dp),
                )
                Text(
                    text = "Timeline is empty",
                    color = colors.inkPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                EmptyImportCta(onImportMedia = onImportMedia)
            }
        }
    }
}

@Composable
private fun EmptyImportCta(onImportMedia: () -> Unit) {
    val colors = LocalKinetixColors.current
    Box(
        modifier =
            Modifier
                .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(colors.surfaceControl)
                .testTag("timeline_empty_import_cta")
                .clickable(role = Role.Button) { onImportMedia() }
                .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "Import Media",
            color = colors.inkPrimary,
            fontSize = 11.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Bucket spans with a surviving tile; ALL buckets are iterated, empty means thumbnail fallback. */
internal fun planFilmstripTiles(
    w: Int,
    n: Int,
    t: (Int) -> ImageBitmap?,
): List<Pair<IntRange, ImageBitmap>> {
    if (w <= 0 || n <= 0) return emptyList()
    return (0 until n).mapNotNull { b ->
        val x0 = ((w.toLong() * b) / n).toInt()
        val x1 = ((w.toLong() * (b + 1)) / n).toInt()
        val tile = t(b) ?: return@mapNotNull null
        if (x1 <= x0) return@mapNotNull null
        (x0 until x1) to tile
    }
}

private fun DrawScope.drawClipBadge(
    layout: TextLayoutResult,
    left: Float,
    top: Float,
    background: Color,
    maxRight: Float,
): Float {
    val padH = 3.dp.toPx()
    val padV = 1.dp.toPx()
    val width = layout.size.width + padH * 2f
    if (left + width > maxRight) return left
    drawRoundRect(
        color = background,
        topLeft = Offset(left, top),
        size = Size(width, layout.size.height + padV * 2f),
        cornerRadius = CornerRadius(3.dp.toPx()),
    )
    drawText(layout, topLeft = Offset(left + padH, top + padV))
    return left + width
}

private fun DrawScope.drawDiamond(center: Offset, radius: Float, color: Color) {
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

private fun DrawScope.drawWaveform(
    samples: FloatArray,
    left: Float,
    right: Float,
    top: Float,
    height: Float,
    color: Color,
) {
    if (samples.isEmpty() || right <= left) return
    val centerY = top + height / 2f
    val step = ((right - left) / samples.size).coerceAtLeast(1f)
    samples.forEachIndexed { index, sample ->
        val x = left + index * step
        if (x <= right) {
            val half = sample.absoluteValue.coerceIn(0f, 1f) * height * 0.4f
            drawLine(color, Offset(x, centerY - half), Offset(x, centerY + half), strokeWidth = 1f)
        }
    }
}

private fun DrawScope.drawLockStripes(top: Float, height: Float, width: Float, color: Color) {
    val step = 12.dp.toPx()
    var x = -height
    while (x < width + height) {
        drawLine(color, Offset(x, top + height), Offset(x + height, top), strokeWidth = 1.dp.toPx())
        x += step
    }
}

private fun badgeTextStyle(color: Color): TextStyle =
    TextStyle(color = color, fontSize = 8.sp, fontWeight = FontWeight.SemiBold)
