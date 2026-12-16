/*
 * Kinetix3D Studio — :ui-studio
 * Shared Viewport Frame Scrubber: 44.dp frame-accurate scrub track with
 * deferred playhead/duration providers (KinetixRecomp == 0), +/-1 frame step
 * buttons (>= 44.dp) and a compact timecode leaf readout.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioTimecodeStyle
import java.util.Locale

/** Exact frame duration in microseconds for [frameRate] (reuses the timeline math). */
internal fun scrubberFrameDurationUs(frameRate: Float): Long = frameDurationUs(frameRate.toDouble())

/** Snaps an arbitrary playhead position onto the nearest frame boundary. */
internal fun snapToFrameUs(
    us: Long,
    frameRate: Float,
): Long {
    val frameUs = scrubberFrameDurationUs(frameRate)
    val clamped = us.coerceAtLeast(0L)
    return ((clamped + frameUs / 2L) / frameUs) * frameUs
}

/** One-frame step (±1), clamped to the composition duration. */
internal fun stepFrameUs(
    playheadUs: Long,
    direction: Int,
    frameRate: Float,
    durationUs: Long,
): Long {
    val frameUs = scrubberFrameDurationUs(frameRate)
    val clampedDirection = direction.coerceIn(-1, 1)
    val duration = durationUs.coerceAtLeast(0L)
    if (clampedDirection == 0) return playheadUs.coerceIn(0L, duration)
    return (snapToFrameUs(playheadUs, frameRate) + clampedDirection * frameUs).coerceIn(0L, duration)
}

/** Normalized 0f..1f scrub position for [us] inside [durationUs]. */
internal fun scrubberFraction(
    us: Long,
    durationUs: Long,
): Float = if (durationUs <= 0L) 0f else (us.toFloat() / durationUs.toFloat()).coerceIn(0f, 1f)

/** Compact `MM:SS:FF` timecode for the scrubber readout. */
internal fun formatScrubberTimecode(
    us: Long,
    frameRate: Float,
): String {
    val frameUs = scrubberFrameDurationUs(frameRate)
    val totalFrames = us.coerceAtLeast(0L) / frameUs
    val framesPerSecond = (1_000_000L / frameUs).coerceAtLeast(1L)
    val frames = totalFrames % framesPerSecond
    val totalSeconds = totalFrames / framesPerSecond
    val seconds = totalSeconds % 60L
    val minutes = totalSeconds / 60L
    return String.format(Locale.US, "%02d:%02d:%02d", minutes, seconds, frames)
}

/**
 * Shared viewport frame scrubber (44.dp). Callers gate it on
 * `hasPreviewBounds && !previewFullscreen && !isCompactLandscapeUnder360dp`.
 *
 * [playheadUsProvider] and [durationUsProvider] are deferred `() -> Long`
 * providers: the playhead is read strictly inside the Canvas draw scope and the
 * leaf timecode Text, so playback never recomposes the viewport container.
 */
@Composable
internal fun ViewportFrameScrubber(
    playheadUsProvider: () -> Long,
    durationUsProvider: () -> Long,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    frameRate: Float = 60f,
    onScrubPreview: (Long) -> Unit = {},
) {
    Row(
        modifier = modifier.fillMaxWidth().height(44.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        FrameStepButton(
            direction = -1,
            playheadUsProvider = playheadUsProvider,
            durationUsProvider = durationUsProvider,
            frameRate = frameRate,
            onSeek = onSeek,
        )
        ScrubTrack(
            playheadUsProvider = playheadUsProvider,
            durationUsProvider = durationUsProvider,
            frameRate = frameRate,
            onSeek = onSeek,
            onScrubPreview = onScrubPreview,
            modifier = Modifier.weight(1f),
        )
        FrameStepButton(
            direction = 1,
            playheadUsProvider = playheadUsProvider,
            durationUsProvider = durationUsProvider,
            frameRate = frameRate,
            onSeek = onSeek,
        )
        ScrubberTimecode(playheadUsProvider = playheadUsProvider, frameRate = frameRate)
    }
}

@Composable
private fun ScrubTrack(
    playheadUsProvider: () -> Long,
    durationUsProvider: () -> Long,
    frameRate: Float,
    onSeek: (Long) -> Unit,
    onScrubPreview: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    val previewState by rememberUpdatedState(onScrubPreview)
    val seekState by rememberUpdatedState(onSeek)
    val playheadState by rememberUpdatedState(playheadUsProvider)
    val durationState by rememberUpdatedState(durationUsProvider)
    Box(
        modifier =
            modifier
                .height(44.dp)
                // Tag strictly on the interactive track itself (never the outer row).
                .testTag("viewport_frame_scrubber")
                .semantics {
                    contentDescription = "Frame scrubber"
                    val d = durationState().coerceAtLeast(0L)
                    val f = scrubberFraction(playheadState(), d)
                    progressBarRangeInfo = ProgressBarRangeInfo(f, 0f..1f)
                    setProgress { target ->
                        if (d > 0L) {
                            seekState(
                                snapToFrameUs((target.coerceIn(0f, 1f) * d).toLong(), frameRate)
                                    .coerceIn(0L, d),
                            )
                            true
                        } else {
                            false
                        }
                    }
                }.pointerInput(frameRate) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()

                        fun usAt(x: Float): Long {
                            val widthPx = size.width.coerceAtLeast(1)
                            val duration = durationState().coerceAtLeast(0L)
                            val fraction = (x / widthPx).coerceIn(0f, 1f)
                            return snapToFrameUs((fraction * duration).toLong(), frameRate)
                                .coerceIn(0L, duration)
                        }
                        var lastX = down.position.x
                        previewState(usAt(lastX))
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.pressed } ?: break
                            lastX = change.position.x
                            previewState(usAt(lastX))
                            change.consume()
                        }
                        seekState(usAt(lastX))
                    }
                },
        contentAlignment = Alignment.CenterStart,
    ) {
        Canvas(Modifier.matchParentSize()) {
            // Deferred reads strictly in draw scope: draw invalidation, never recomposition.
            val durationUs = durationUsProvider().coerceAtLeast(0L)
            val playheadUs = playheadUsProvider()
            val fraction = scrubberFraction(playheadUs, durationUs)
            val trackHeight = 6.dp.toPx()
            val centerY = size.height / 2f
            val trackTop = centerY - trackHeight / 2f
            val trackRadius = CornerRadius(trackHeight / 2f)
            drawRoundRect(
                color = colors.surfaceControl,
                topLeft = Offset(0f, trackTop),
                size = Size(size.width, trackHeight),
                cornerRadius = trackRadius,
            )
            if (fraction > 0f) {
                drawRoundRect(
                    color = colors.accentSoft,
                    topLeft = Offset(0f, trackTop),
                    size = Size(size.width * fraction, trackHeight),
                    cornerRadius = trackRadius,
                )
            }
            val thumbX = (size.width * fraction).coerceIn(0f, size.width)
            drawCircle(color = colors.accentPrimary, radius = 5.dp.toPx(), center = Offset(thumbX, centerY))
            drawCircle(color = colors.onAccent, radius = 2.dp.toPx(), center = Offset(thumbX, centerY))
        }
    }
}

@Composable
private fun FrameStepButton(
    direction: Int,
    playheadUsProvider: () -> Long,
    durationUsProvider: () -> Long,
    frameRate: Float,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    val playheadState by rememberUpdatedState(playheadUsProvider)
    val durationState by rememberUpdatedState(durationUsProvider)
    val seekState by rememberUpdatedState(onSeek)
    Box(
        modifier =
            modifier
                .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                .clickable(role = Role.Button) {
                    seekState(stepFrameUs(playheadState(), direction, frameRate, durationState()))
                }.semantics {
                    contentDescription = if (direction < 0) "Previous frame" else "Next frame"
                },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (direction < 0) "-1" else "+1",
            color = colors.inkSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun ScrubberTimecode(
    playheadUsProvider: () -> Long,
    frameRate: Float,
    modifier: Modifier = Modifier,
) {
    // Leaf scope: the playhead read lives only here so playback invalidates this
    // Text alone and the surrounding viewport container stays at KinetixRecomp == 0.
    val playheadUs = playheadUsProvider()
    Text(
        text = formatScrubberTimecode(playheadUs, frameRate),
        color = LocalKinetixColors.current.inkSecondary,
        style = studioTimecodeStyle(),
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Clip,
        modifier = modifier.testTag("viewport_frame_scrubber_timecode").padding(horizontal = 6.dp),
    )
}
