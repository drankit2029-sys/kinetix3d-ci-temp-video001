/*
 * Kinetix3D Studio — ui-studio
 * Phase 2 timeline surface: tracks, clips, ruler, playhead and transport.
 * Phone-first: clip edges use a 24dp hit target (4dp visual handle); trim is a
 * coarse horizontal drag, never a precision-only control.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.model.AudioClipPayload
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.MIN_CLIP_DURATION_US
import com.kinetix3d.model.PolygonClipPayload
import com.kinetix3d.model.PreCompClipPayload
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.TextClipPayload
import com.kinetix3d.model.TimelineMarker
import com.kinetix3d.model.TrackType
import com.kinetix3d.model.VideoClipPayload
import com.kinetix3d.ui.state.FilmstripLruCache
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.ObsidianProPalette
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.StudioThemePalette
import com.kinetix3d.ui.theme.studioSurfaceClickable
import com.kinetix3d.ui.theme.studioTimecodeStyle
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

private val ClipColors =
    listOf(
        ObsidianProPalette.trackVideo, // primary video
        ObsidianProPalette.track3d, // b-roll
        ObsidianProPalette.trackFx, // overlay
        ObsidianProPalette.trackAudio, // audio
    )

/**
 * TASK-012D §5.2: semantic timeline clip tone. Public because the public
 * [TimelineClipUi] exposes it; the fill color resolves dynamically from
 * [LocalKinetixColors] so Graphite Mono renders true achromatic tracks.
 */
enum class TimelineTrackTone {
    VIDEO,
    STAGE_3D,
    FX,
    AUDIO,
}

/** Maps the persisted [TrackType] onto the semantic tone family. */
fun timelineTrackToneFor(type: TrackType): TimelineTrackTone =
    when (type) {
        TrackType.VIDEO -> TimelineTrackTone.VIDEO
        TrackType.AUDIO -> TimelineTrackTone.AUDIO
        TrackType.FOLDER -> TimelineTrackTone.FX
    }

/** 3-theme track fill for one tone (non-composable so draw scopes can read it). */
fun TimelineTrackTone.colorFor(colors: StudioThemePalette): Color =
    when (this) {
        TimelineTrackTone.VIDEO -> colors.trackVideo
        TimelineTrackTone.STAGE_3D -> colors.track3d
        TimelineTrackTone.FX -> colors.trackFx
        TimelineTrackTone.AUDIO -> colors.trackAudio
    }

/** 3-theme track fill resolved from the active composition local. */
@Composable
fun TimelineTrackTone.resolveColor(): Color = colorFor(LocalKinetixColors.current)

data class TimelineClipUi(
    val id: String,
    val label: String,
    val startUs: Long,
    val durationUs: Long,
    val color: Color,
    val isVideo: Boolean = false,
    val sourceInUs: Long = 0L,
    val assetId: String? = null,
    val sourceOutUs: Long = 0L,
    val assetDurationUs: Long = 0L,
    val reversed: Boolean = false,
    val isFreezeFrame: Boolean = false,
    val tone: TimelineTrackTone = TimelineTrackTone.VIDEO,
)

data class TimelineTrackUi(
    val name: String,
    val type: String,
    val clips: List<TimelineClipUi>,
    val trackId: String = name,
    val isMuted: Boolean = false,
    val isSolo: Boolean = false,
)

data class TimelineProjectUi(
    val name: String,
    val durationUs: Long,
    val tracks: List<TimelineTrackUi>,
    val fps: Double = 60.0,
)

fun demoTimelineProject(): TimelineProjectUi {
    val second = 1_000_000L
    return TimelineProjectUi(
        name = "Demo Edit",
        durationUs = 24 * second,
        fps = 60.0,
        tracks =
            listOf(
                TimelineTrackUi(
                    name = "V2",
                    type = "VIDEO",
                    clips =
                        listOf(
                            TimelineClipUi("v2a", "Title", 2 * second, 4 * second, ClipColors[2]),
                            TimelineClipUi("v2b", "Logo", 14 * second, 5 * second, ClipColors[2]),
                        ),
                ),
                TimelineTrackUi(
                    name = "V1",
                    type = "VIDEO",
                    clips =
                        listOf(
                            TimelineClipUi("v1a", "Winter Olympics", 0L, 8 * second, ClipColors[0], isVideo = true),
                            TimelineClipUi("v1b", "B-Roll", 8 * second, 6 * second, ClipColors[1], isVideo = true),
                            TimelineClipUi("v1c", "Interview", 14 * second, 10 * second, ClipColors[0], isVideo = true),
                        ),
                ),
                TimelineTrackUi(
                    name = "A1",
                    type = "AUDIO",
                    clips =
                        listOf(
                            TimelineClipUi("a1a", "Music Bed", 0L, 24 * second, ClipColors[3]),
                        ),
                ),
            ),
    )
}

fun CompositionGraph.toTimelineProjectUi(
    mediaNames: Map<String, String> = emptyMap(),
    mediaNamesAssetDuration: Map<String, Long> = emptyMap(),
): TimelineProjectUi {
    val duration = durationUs().coerceAtLeast(1_000_000L)
    val tracksUi =
        tracks.mapIndexed { index, track ->
            val baseTone = timelineTrackToneFor(track.type)
            val clipsUi =
                clips.values
                    .filter { it.trackId == track.trackId }
                    .sortedBy { it.timelineInUs }
                    .map { clip ->
                        TimelineClipUi(
                            id = clip.clipId,
                            label = clipLabel(clip, mediaNames),
                            startUs = clip.timelineInUs,
                            durationUs = clip.durationUs,
                            color = ClipColors[index % ClipColors.size],
                            isVideo = clip.payload is VideoClipPayload,
                            sourceInUs = clip.sourceInUs,
                            assetId = clip.assetId,
                            sourceOutUs = clip.sourceOutUs,
                            assetDurationUs = clip.assetId?.let { mediaNamesAssetDuration[it] } ?: 0L,
                            reversed = clip.reversed,
                            isFreezeFrame = clip.sourceOutUs <= clip.sourceInUs,
                            tone = refineTimelineTrackTone(baseTone, index, clip),
                        )
                    }
            TimelineTrackUi(
                name = track.trackId,
                type = track.type.name,
                clips = clipsUi,
                trackId = track.trackId,
                isMuted = track.isMuted,
                isSolo = track.isSolo,
            )
        }
    return TimelineProjectUi(
        name = name,
        durationUs = duration,
        tracks = tracksUi,
        fps = settings.fps,
    )
}

private fun refineTimelineTrackTone(
    base: TimelineTrackTone,
    trackIndex: Int,
    clip: ClipNode,
): TimelineTrackTone =
    when {
        base == TimelineTrackTone.AUDIO -> {
            TimelineTrackTone.AUDIO
        }

        clip.payload is AudioClipPayload -> {
            TimelineTrackTone.AUDIO
        }

        base != TimelineTrackTone.VIDEO -> {
            base
        }

        clip.nodeGraph.nodes.values
            .any { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID } -> {
            TimelineTrackTone.STAGE_3D
        }

        trackIndex == 0 -> {
            TimelineTrackTone.VIDEO
        }

        else -> {
            TimelineTrackTone.FX
        }
    }

private fun clipLabel(
    clip: ClipNode,
    mediaNames: Map<String, String>,
): String =
    when (val payload = clip.payload) {
        is TextClipPayload -> payload.textSource.text
        is PolygonClipPayload -> payload.polygonId
        is PreCompClipPayload -> payload.targetCompId
        else -> clip.assetId?.let { mediaNames[it] ?: it } ?: clip.clipId
    }

data class TimelineDragBounds(
    val startUs: Long,
    val endUs: Long,
    val peerOverrides: Map<String, Pair<Long, Long>> = emptyMap(),
    /** Resolved destination track for a cross-track preview (null = same track). */
    val targetTrackId: String? = null,
)

internal sealed interface TimelineDragPreview {
    val clipId: String
    val startUs: Long
    val endUs: Long
    val peerOverrides: Map<String, Pair<Long, Long>>

    data class Trim(
        override val clipId: String,
        val edge: ClipEdge,
        override val startUs: Long,
        override val endUs: Long,
        val origDurationUs: Long,
        override val peerOverrides: Map<String, Pair<Long, Long>> = emptyMap(),
    ) : TimelineDragPreview

    data class Move(
        override val clipId: String,
        override val startUs: Long,
        val durationUs: Long,
        override val peerOverrides: Map<String, Pair<Long, Long>> = emptyMap(),
        val targetTrackId: String? = null,
    ) : TimelineDragPreview {
        override val endUs: Long get() = startUs + durationUs
    }
}

private enum class ClipHoldOutcome { ABORT, TAP }

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TimelinePanel(
    project: TimelineProjectUi,
    playheadUsProvider: () -> Long = { 0L },
    inPointUs: Long = 0L,
    outPointUs: Long = 0L,
    onPlayheadChange: (Long) -> Unit,
    isPlaying: Boolean,
    onPlayingChange: (Boolean) -> Unit,
    muted: Boolean = false,
    onMutedChange: (Boolean) -> Unit = {},
    /** Audio-master clock: returns the current audio playhead, or null to use the wall clock. */
    audioPositionUs: (() -> Long?)? = null,
    selectedClipId: String? = null,
    onSelectClip: (String?) -> Unit = {},
    onTrimClip: (String, Long, Long) -> Unit = { _, _, _ -> },
    onTrimStart: () -> Unit = {},
    onTrimEnd: () -> Unit = {},
    onRippleTrimClip: (String, Long) -> Unit = { _, _ -> },
    onSlipClip: (String, Long) -> Unit = { _, _ -> },
    onSlideClip: (String, Long) -> Unit = { _, _ -> },
    onSplitClip: (String) -> Unit = {},
    onDeleteClip: (String) -> Unit = {},
    onDetachAudio: (String) -> Unit = {},
    // TASK-009A §1.4: unified "Extract Audio" pill (real extraction, not metadata detach).
    onExtractAudio: ((String) -> Unit)? = null,
    isExtractingAudio: Boolean = false,
    canExtractAudio: Boolean = true,
    hasExtractedAudioForSelection: Boolean = false,
    // TASK-009A §2.3: contextual per-clip FX copy/paste.
    onCopyFx: ((String) -> Unit)? = null,
    onPasteFx: ((String) -> Unit)? = null,
    canCopyFx: Boolean = true,
    copiedFxSummary: String? = null,
    onMoveClipStart: (String) -> Unit = {},
    onMoveClip: (String, Long) -> Unit = { _, _ -> },
    onMoveClipEnd: (String, Long) -> Unit = { _, _ -> },
    onMoveToTrackCommit: ((clipId: String, targetTrackId: String, newStartUs: Long) -> Unit)? = null,
    thumbnails: Map<String, ImageBitmap> = emptyMap(),
    waveforms: Map<String, FloatArray> = emptyMap(),
    markers: List<TimelineMarker> = emptyList(),
    compactChrome: Boolean = false,
    minTouchTarget: Dp = 44.dp,
    focusMode: StudioFocusMode = StudioFocusMode.BALANCED,
    onToggleFocusMode: () -> Unit = {},
    beatMarkersUs: List<Long> = emptyList(),
    showBeatMarkers: Boolean = true,
    beatSnapEnabled: Boolean = false,
    /** TASK-008A §3: contextual deck openers for the selected clip (null = hidden). */
    onOpenTransform: (() -> Unit)? = null,
    onOpenCurve: (() -> Unit)? = null,
    onOpenMask: (() -> Unit)? = null,
    layoutMode: StudioLayoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
    /** Portrait dedup: false when the shell already renders StudioContextualClipBar. */
    showInlineSelectionBar: Boolean = true,
    /** TASK-008A §4: appends a V<n>/A<n> track (null = +V/+A buttons hidden). */
    onAddTrack: ((TrackType) -> Unit)? = null,
    rippleMode: Boolean = false,
    onToggleRippleMode: (() -> Unit)? = null,
    syncLock: Boolean = false,
    onToggleSyncLock: (() -> Unit)? = null,
    // TASK-008E §3.1: scrub lifecycle. Default pauses active playback on first touch.
    onScrubStart: () -> Unit = { if (isPlaying) onPlayingChange(false) },
    onScrubEnd: () -> Unit = {},
    onTrimCommit: (clipId: String, newInUs: Long, newOutUs: Long) -> Unit = { id, newIn, newOut ->
        onTrimStart()
        onTrimClip(id, newIn, newOut)
        onTrimEnd()
    },
    onMoveCommit: (clipId: String, newStartUs: Long) -> Unit = { id, newStart ->
        onMoveClipStart(id)
        onMoveClip(id, newStart)
        onMoveClipEnd(id, newStart)
    },
    previewTrimBounds: (clipId: String, newInUs: Long, newOutUs: Long) -> TimelineDragBounds? = { _, _, _ -> null },
    previewMoveBounds: (clipId: String, newStartUs: Long) -> TimelineDragBounds? = { _, _ -> null },
    previewMoveToTrackBounds: (
        (
            clipId: String,
            targetTrackId: String,
            newStartUs: Long,
        ) -> TimelineDragBounds?
    )? = null,
    overlapCountProvider: () -> Int = { 0 },
    undoStackDepthProvider: () -> Int = { 0 },
    onDragMetric: ((action: String, recompDuringDrag: Int, undoDelta: Int) -> Unit)? = null,
    onToggleTrackMute: (String) -> Unit = {},
    onToggleTrackSolo: (String) -> Unit = {},
    formFactor: StudioFormFactor = StudioFormFactor.STANDARD_PORTRAIT,
    filmstripCache: FilmstripLruCache? = null,
    filmstripRevisionProvider: () -> Int = { 0 },
    clipSourcePaths: Map<String, String> = emptyMap(),
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    var pxPerSecond by remember { mutableFloatStateOf(72f) }
    var pendingZoomScrollPx by remember { mutableStateOf<Int?>(null) }
    val dragPreviewState = remember { mutableStateOf<TimelineDragPreview?>(null) }
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val horizontalScrollState = rememberScrollState()
    val trackVerticalScrollState = rememberScrollState()
    val transportScrollState = rememberScrollState()
    // PlaybackClock + playback tick are hoisted to KinetixStudioApp; this panel keeps
    // only a lightweight auto-scroll-only effect (no PlaybackClock ownership, KinetixRecomp == 0).
    val currentOnPlayheadChange by rememberUpdatedState(onPlayheadChange)
    val currentPlayheadUsProvider by rememberUpdatedState(playheadUsProvider)
    val durationUs = project.durationUs.coerceAtLeast(1_000_000L)
    val stickyRulerDurationUs = project.durationUs.coerceAtLeast(1_000_000L)
    val stickyRulerTickStyle = remember(colors.inkSecondary) { TextStyle(color = colors.inkSecondary, fontSize = 8.sp) }
    val stickyRulerTickLayouts =
        remember(stickyRulerDurationUs, textMeasurer, stickyRulerTickStyle) {
            val totalSeconds = (stickyRulerDurationUs / 1_000_000L).toInt().coerceAtLeast(1)
            buildMap {
                for (second in 0..totalSeconds step 5) {
                    put(second, textMeasurer.measure(text = "${second}s", style = stickyRulerTickStyle))
                }
            }
        }
    var viewportWidthPx by remember { mutableFloatStateOf(0f) }
    var viewportHeightPx by remember { mutableFloatStateOf(0f) }
    val timelineWidth = ((durationUs / 1_000_000f) * pxPerSecond).dp
    val timelineWidthPx = with(density) { timelineWidth.toPx() }
    val currentTimelineWidthPx by rememberUpdatedState(timelineWidthPx)
    val currentDurationUs by rememberUpdatedState(durationUs)
    val currentViewportWidthPx by rememberUpdatedState(viewportWidthPx)
    val currentMarkers by rememberUpdatedState(markers)
    val currentBeatSnapEnabled by rememberUpdatedState(beatSnapEnabled)
    val currentBeatMarkersUs by rememberUpdatedState(beatMarkersUs)
    val currentOnSelectClip by rememberUpdatedState(onSelectClip)
    val currentOnToggleTrackMute by rememberUpdatedState(onToggleTrackMute)
    val currentOnToggleTrackSolo by rememberUpdatedState(onToggleTrackSolo)
    val recompCount = remember { intArrayOf(0) }
    SideEffect {
        recompCount[0]++
        android.util.Log.d("KinetixRecomp", "scope=TimelinePanel count=${recompCount[0]}")
    }
    val trackHeight = formFactor.timelineTrackHeightDp
    val trackHeightPx = with(density) { trackHeight.toPx() }
    val currentTrackHeightPx by rememberUpdatedState(trackHeightPx)
    val currentTrackCount by rememberUpdatedState(project.tracks.size)
    // TASK-008E §3.1: 36.dp visual ruler (32.dp compact) inside a 48.dp hit band.
    val rulerHeight = if (compactChrome) 32.dp else 36.dp
    val rulerTouchHeight = 48.dp
    val headerWidth = if (compactChrome) 56.dp else 76.dp
    val selectedClip =
        project.tracks
            .asSequence()
            .flatMap { it.clips.asSequence() }
            .firstOrNull { it.id == selectedClipId }
    // TASK-008E §3.2.5: gesture-end telemetry (V1 clip start moves only on clip moves).
    val v1InUsProvider: () -> Long = {
        project.tracks
            .firstOrNull { it.name == "V1" || it.type == TrackType.VIDEO.name }
            ?.clips
            ?.firstOrNull()
            ?.startUs ?: 0L
    }
    val currentV1InUsProvider by rememberUpdatedState(v1InUsProvider)
    val currentOnScrubStart by rememberUpdatedState(onScrubStart)
    val currentOnScrubEnd by rememberUpdatedState(onScrubEnd)
    val currentRulerHeightPx by rememberUpdatedState(with(density) { rulerHeight.toPx() })

    fun zoomTo(newPxPerSecond: Float) {
        val oldPx = pxPerSecond
        val clampedNew = newPxPerSecond.coerceIn(24f, 240f)
        if (clampedNew == oldPx) return
        val playheadX =
            usToX(playheadUsProvider(), currentTimelineWidthPx, currentDurationUs) - horizontalScrollState.value
        val baseScrollPx = pendingZoomScrollPx?.toFloat() ?: horizontalScrollState.value.toFloat()
        pendingZoomScrollPx = computePinchZoomScrollPx(oldPx, clampedNew, baseScrollPx, playheadX)
        pxPerSecond = clampedNew
    }

    LaunchedEffect(Unit) {
        snapshotFlow { Triple(pendingZoomScrollPx, pxPerSecond, horizontalScrollState.maxValue) }
            .collect { (target, _, _) ->
                if (target == null) return@collect
                withFrameNanos { }
                val latestTarget = pendingZoomScrollPx ?: return@collect
                horizontalScrollState.scrollTo(latestTarget.coerceIn(0, horizontalScrollState.maxValue))
                if (pendingZoomScrollPx == latestTarget) {
                    pendingZoomScrollPx = null
                }
            }
    }
    val capHalfPx = with(density) { 24.dp.toPx() }
    val timelineCanvasWidth =
        with(density) {
            computeTimelineCanvasWidthDp(
                timelineWidthDp = timelineWidth.value,
                viewportWidthDp = viewportWidthPx / density.density,
            ).dp
        }

    /**
     * TASK-008E §3.1: single unified awaitEachGesture scrub handler shared by the
     * 48.dp ruler hit band and the unclipped 48.dp playhead cap. Immediate seek on
     * down (zero slop delay), continuous clamped drag, gentle 10% edge auto-scroll
     * and one gesture-end log line. [relativeToCap] switches x mapping to a stable
     * delta from the drag origin so the moving cap can never feed back into itself.
     */
    fun Modifier.timelineScrubInput(relativeToCap: Boolean): Modifier =
        pointerInput(relativeToCap) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                currentOnScrubStart()
                val startUs = currentPlayheadUsProvider().coerceIn(0L, currentDurationUs)
                var lastUs = startUs
                var accumulatedPx = 0f

                fun seekTo(position: Offset) {
                    val rawUs =
                        if (relativeToCap) {
                            (startUs + (accumulatedPx / currentTimelineWidthPx * currentDurationUs).toLong())
                        } else {
                            xToUs(position.x + horizontalScrollState.value, currentTimelineWidthPx, currentDurationUs)
                        }.coerceIn(0L, currentDurationUs)
                    val us =
                        if (currentBeatSnapEnabled && currentBeatMarkersUs.isNotEmpty()) {
                            BeatSnapMath
                                .snapToNearestBeat(rawUs, currentBeatMarkersUs)
                                .coerceIn(0L, currentDurationUs)
                        } else {
                            rawUs
                        }
                    lastUs = us
                    currentOnPlayheadChange(us)
                }
                val marker =
                    if (relativeToCap) {
                        null
                    } else {
                        hitTestMarker(
                            x = down.position.x + horizontalScrollState.value,
                            y = down.position.y,
                            markers = currentMarkers,
                            widthPx = currentTimelineWidthPx,
                            rulerPx = currentRulerHeightPx,
                            durationUs = currentDurationUs,
                            hitPx = with(density) { MARKER_HIT_DP.dp.toPx() },
                        )
                    }
                if (marker != null) {
                    lastUs = marker.ptsUs
                    currentOnPlayheadChange(marker.ptsUs)
                } else {
                    seekTo(down.position)
                }
                // A marker tap only arms continuous drag-scrub once movement
                // exceeds touch slop, so a plain marker tap never seeks away.
                var markerDragArmed = marker == null
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    change.consume()
                    accumulatedPx += change.positionChange().x
                    if (!markerDragArmed) {
                        val dx = change.position.x - down.position.x
                        val dy = change.position.y - down.position.y
                        if (hypot(dx, dy) > viewConfiguration.touchSlop) markerDragArmed = true
                    }
                    if (markerDragArmed) seekTo(change.position)
                    if (!relativeToCap) {
                        val vp = currentViewportWidthPx
                        if (vp > 0f) {
                            val edge = vp * 0.1f
                            val delta =
                                when {
                                    change.position.x < edge -> -(edge - change.position.x).coerceAtLeast(8f)
                                    change.position.x > vp - edge -> (change.position.x - (vp - edge)).coerceAtLeast(8f)
                                    else -> 0f
                                }
                            if (delta != 0f) horizontalScrollState.dispatchRawDelta(delta)
                        }
                    }
                }
                currentOnScrubEnd()
                android.util.Log.d(
                    "KinetixTimeline",
                    "gesture=scrub playheadUs=$lastUs scrollPx=${horizontalScrollState.value} " +
                        "v1InUs=${currentV1InUsProvider()}",
                )
            }
        }

    // TASK-008E §3.2.5: exactly one log line per scroll settle (true -> false).
    LaunchedEffect(Unit) {
        var wasScrolling = false
        snapshotFlow { horizontalScrollState.isScrollInProgress }.collect { scrolling ->
            if (wasScrolling && !scrolling) {
                android.util.Log.d(
                    "KinetixTimeline",
                    "gesture=scroll playheadUs=${currentPlayheadUsProvider()} " +
                        "scrollPx=${horizontalScrollState.value} v1InUs=${currentV1InUsProvider()}",
                )
            }
            wasScrolling = scrolling
        }
    }

    // Lightweight auto-scroll-only effect; reads current playhead without owning PlaybackClock.
    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        while (isPlaying) {
            var scrollTarget = -1
            withFrameNanos {
                val nextPts = currentPlayheadUsProvider()
                val durUs = currentDurationUs
                val tlWidthPx = currentTimelineWidthPx
                val vpWidthPx = currentViewportWidthPx.coerceAtLeast(1f)
                val playheadPx = (nextPts.toFloat() / durUs * tlWidthPx)
                // TASK-008C §0A.4: page-based auto-scroll. Jump only on page
                // boundaries so horizontalScrollState.value stays constant across
                // ~99% of playback frames (zero per-frame scroll mutations).
                if (!horizontalScrollState.isScrollInProgress) {
                    val scrollPx = horizontalScrollState.value
                    scrollTarget =
                        when {
                            playheadPx > scrollPx + vpWidthPx * 0.85f -> {
                                (scrollPx + vpWidthPx * 0.5f).toInt()
                            }

                            playheadPx < scrollPx -> {
                                (playheadPx - vpWidthPx * 0.15f).toInt().coerceAtLeast(0)
                            }

                            else -> {
                                -1
                            }
                        }
                }
            }
            if (scrollTarget >= 0 && scrollTarget != horizontalScrollState.value) {
                horizontalScrollState.scrollTo(scrollTarget)
            }
        }
    }

    BoxWithConstraints(modifier = modifier.background(colors.canvas)) {
        val isCompactVertical = !compactChrome && maxWidth < 600.dp && maxHeight < 290.dp
        val isNarrowPortrait = !compactChrome && !isCompactVertical && maxWidth < 600.dp
        val isUltraCompact = !compactChrome && maxWidth < 360.dp
        val isWideChrome = !compactChrome && !isCompactVertical && !isNarrowPortrait
        val effectiveRulerTouchHeight =
            if (formFactor == StudioFormFactor.COMPACT_PORTRAIT || formFactor == StudioFormFactor.PHONE_LANDSCAPE) {
                36.dp
            } else {
                rulerTouchHeight.coerceAtLeast(48.dp)
            }
        val availableStripWidth = (maxWidth - 16.dp - 136.dp - 8.dp).coerceAtLeast(0.dp)

        @Composable
        fun TransportMuteButton() {
            ObsidianIconButton(
                icon = if (muted) StudioIcons.VolumeOff else StudioIcons.VolumeUp,
                contentDescription = if (muted) "Unmute" else "Mute",
                onClick = { onMutedChange(!muted) },
                minTouchTarget = minTouchTarget.coerceAtLeast(44.dp),
                tint = if (muted) colors.semanticWarn else colors.inkPrimary,
            )
        }

        @Composable
        fun TransportPlayButton(size: Dp = 44.dp) {
            Box(
                modifier =
                    Modifier
                        .size(size)
                        .clip(CircleShape)
                        .background(colors.accentPrimary)
                        .clickable { onPlayingChange(!isPlaying) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isPlaying) StudioIcons.Pause else StudioIcons.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    tint = colors.onAccent,
                    modifier = Modifier.size(if (size < 44.dp) 18.dp else 22.dp),
                )
            }
        }

        @Composable
        fun TransportStepButton(
            description: String,
            forward: Boolean,
        ) {
            Box(
                modifier =
                    Modifier
                        .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.surfaceControl, RoundedCornerShape(10.dp))
                        .semantics { contentDescription = description }
                        .clickable(role = Role.Button) {
                            if (isPlaying) onPlayingChange(false)
                            val step = frameDurationUs(project.fps)
                            if (forward) {
                                onPlayheadChange((playheadUsProvider() + step).coerceAtMost(durationUs))
                            } else {
                                onPlayheadChange((playheadUsProvider() - step).coerceAtLeast(0L))
                            }
                        }.padding(horizontal = 6.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Icon(
                        imageVector = if (forward) StudioIcons.SkipNext else StudioIcons.SkipPrevious,
                        contentDescription = null,
                        tint = colors.inkSecondary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "1f",
                        color = colors.inkSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Clip,
                    )
                }
            }
        }

        @Composable
        fun TransportTogglePill(
            label: String,
            active: Boolean,
            description: String,
            onClick: () -> Unit,
        ) {
            val pillColor = if (active) colors.accentPrimary else colors.surfaceControl
            Box(
                modifier =
                    Modifier
                        .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(pillColor, RoundedCornerShape(999.dp))
                        .semantics { contentDescription = description }
                        .clickable(role = Role.Button) { onClick() }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    color = if (active) colors.onAccent else colors.inkSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip,
                )
            }
        }

        @Composable
        fun TransportAddTrackButton(
            label: String,
            type: TrackType,
            size: Dp = 44.dp,
        ) {
            Box(
                modifier =
                    Modifier
                        .defaultMinSize(minWidth = size, minHeight = size)
                        .size(size)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.surfaceControl, RoundedCornerShape(10.dp))
                        .clickable { onAddTrack?.invoke(type) }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    color = if (type == TrackType.AUDIO) colors.semanticSuccess else colors.accentPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }

        @Composable
        fun TransportZoomCluster() {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                ObsidianIconButton(
                    icon = StudioIcons.ZoomOut,
                    contentDescription = "Zoom out",
                    onClick = { zoomTo(pxPerSecond - 16f) },
                    modifier = Modifier.testTag("timeline_zoom_out"),
                    minTouchTarget = minTouchTarget.coerceAtLeast(44.dp),
                )
                ObsidianIconButton(
                    icon = StudioIcons.FitScreen,
                    contentDescription = "Fit timeline",
                    onClick = {
                        val availableDp =
                            ((viewportWidthPx / density.density).coerceAtLeast(120f) - 16f)
                                .toInt()
                                .coerceAtLeast(120)
                        pxPerSecond =
                            if (project.durationUs > 0L) {
                                (availableDp / (project.durationUs / 1_000_000f)).coerceIn(24f, 240f)
                            } else {
                                64f
                            }
                        pendingZoomScrollPx = 0
                    },
                    modifier = Modifier.testTag("timeline_zoom_fit"),
                    minTouchTarget = minTouchTarget.coerceAtLeast(44.dp),
                )
                ObsidianIconButton(
                    icon = StudioIcons.ZoomIn,
                    contentDescription = "Zoom in",
                    onClick = { zoomTo(pxPerSecond + 16f) },
                    modifier = Modifier.testTag("timeline_zoom_in"),
                    minTouchTarget = minTouchTarget.coerceAtLeast(44.dp),
                )
            }
        }

        Column(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 2.dp),
            ) {
                if (isCompactVertical) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(44.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .horizontalScroll(transportScrollState),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            TransportPlayButton(44.dp)
                            TimecodeBadge(
                                playheadUsProvider = playheadUsProvider,
                                isPlaying = isPlaying,
                                compactChrome = false,
                                narrowPortrait = true,
                            )
                            TransportMuteButton()
                            TransportStepButton("Step back 1 frame", forward = false)
                            TransportStepButton("Step forward 1 frame", forward = true)
                            if (onAddTrack != null) {
                                TransportAddTrackButton("+V", TrackType.VIDEO, 44.dp)
                                TransportAddTrackButton("+A", TrackType.AUDIO, 44.dp)
                            }
                            if (onToggleRippleMode != null) {
                                TransportTogglePill(
                                    "Ripple",
                                    rippleMode,
                                    if (rippleMode) "Ripple mode on" else "Ripple mode off",
                                ) { onToggleRippleMode() }
                            }
                            if (rippleMode && onToggleSyncLock != null) {
                                TransportTogglePill(
                                    "Sync",
                                    syncLock,
                                    if (syncLock) "Sync lock on" else "Sync lock off",
                                ) { onToggleSyncLock() }
                            }
                        }
                        TransportZoomCluster()
                    }
                } else if (isNarrowPortrait) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = project.name,
                            color = colors.inkPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        TransportMuteButton()
                        Spacer(Modifier.weight(1f))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(if (isUltraCompact) 4.dp else 6.dp),
                        ) {
                            TransportStepButton("Step back 1 frame", forward = false)
                            TransportPlayButton(44.dp)
                            TransportStepButton("Step forward 1 frame", forward = true)
                        }
                        Spacer(Modifier.weight(1f))
                        TimecodeBadge(
                            playheadUsProvider = playheadUsProvider,
                            isPlaying = isPlaying,
                            compactChrome = false,
                            narrowPortrait = isUltraCompact,
                        )
                    }
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .horizontalScroll(transportScrollState),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (onAddTrack != null) {
                                TransportAddTrackButton("+V", TrackType.VIDEO, 48.dp)
                                TransportAddTrackButton("+A", TrackType.AUDIO, 48.dp)
                            }
                            if (onToggleRippleMode != null) {
                                TransportTogglePill(
                                    "Ripple",
                                    rippleMode,
                                    if (rippleMode) "Ripple mode on" else "Ripple mode off",
                                ) { onToggleRippleMode() }
                            }
                            if (rippleMode && onToggleSyncLock != null) {
                                TransportTogglePill(
                                    "Sync",
                                    syncLock,
                                    if (syncLock) "Sync lock on" else "Sync lock off",
                                ) { onToggleSyncLock() }
                            }
                        }
                        TransportZoomCluster()
                    }
                } else {
                    if (!compactChrome) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = project.name,
                                color = colors.inkPrimary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                maxLines = 1,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .then(
                                    if (compactChrome) {
                                        Modifier.height(36.dp)
                                    } else {
                                        Modifier
                                    },
                                ).padding(vertical = if (compactChrome) 2.dp else 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement =
                            if (compactChrome) {
                                Arrangement.spacedBy(
                                    6.dp,
                                )
                            } else {
                                Arrangement.spacedBy(8.dp)
                            },
                    ) {
                        // TASK-009A §2.3: in phone landscape the leading/middle strip scrolls
                        // horizontally while the trailing Zoom - / Fit / + cluster stays pinned.
                        Row(
                            modifier =
                                if (compactChrome) {
                                    Modifier
                                        .weight(1f)
                                        .horizontalScroll(transportScrollState)
                                        .padding(horizontal = 8.dp)
                                } else if (isWideChrome) {
                                    Modifier
                                        .weight(1f)
                                        .horizontalScroll(transportScrollState)
                                        .widthIn(min = availableStripWidth)
                                } else {
                                    Modifier.weight(1f)
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement =
                                if (compactChrome) {
                                    Arrangement.spacedBy(
                                        6.dp,
                                    )
                                } else {
                                    Arrangement.spacedBy(8.dp)
                                },
                        ) {
                            ObsidianIconButton(
                                icon = if (muted) StudioIcons.VolumeOff else StudioIcons.VolumeUp,
                                contentDescription = if (muted) "Unmute" else "Mute",
                                onClick = { onMutedChange(!muted) },
                                minTouchTarget = if (compactChrome) 36.dp else minTouchTarget,
                                tint = if (muted) colors.semanticWarn else colors.inkPrimary,
                            )
                            if (onToggleRippleMode != null) {
                                Box(
                                    modifier =
                                        Modifier
                                            .then(if (compactChrome) Modifier.height(36.dp) else Modifier)
                                            .defaultMinSize(
                                                minWidth = if (compactChrome) 36.dp else minTouchTarget,
                                                minHeight = if (compactChrome) 36.dp else minTouchTarget,
                                            ).clip(RoundedCornerShape(999.dp))
                                            .background(
                                                if (rippleMode) colors.accentPrimary else colors.surfaceControl,
                                                RoundedCornerShape(999.dp),
                                            ).semantics {
                                                contentDescription =
                                                    if (rippleMode) "Ripple mode on" else "Ripple mode off"
                                            }.clickable(role = Role.Button) { onToggleRippleMode() }
                                            .padding(
                                                horizontal = if (compactChrome) 8.dp else 10.dp,
                                                vertical = if (compactChrome) 0.dp else 6.dp,
                                            ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "Ripple",
                                        color = if (rippleMode) colors.onAccent else colors.inkSecondary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                    )
                                }
                            }
                            if (rippleMode && onToggleSyncLock != null) {
                                Box(
                                    modifier =
                                        Modifier
                                            .then(if (compactChrome) Modifier.height(36.dp) else Modifier)
                                            .defaultMinSize(
                                                minWidth = if (compactChrome) 36.dp else minTouchTarget,
                                                minHeight = if (compactChrome) 36.dp else minTouchTarget,
                                            ).clip(RoundedCornerShape(999.dp))
                                            .background(
                                                if (syncLock) colors.accentPrimary else colors.surfaceControl,
                                                RoundedCornerShape(999.dp),
                                            ).semantics {
                                                contentDescription = if (syncLock) "Sync lock on" else "Sync lock off"
                                            }.clickable(role = Role.Button) { onToggleSyncLock() }
                                            .padding(
                                                horizontal = if (compactChrome) 8.dp else 10.dp,
                                                vertical = if (compactChrome) 0.dp else 6.dp,
                                            ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "Sync",
                                        color = if (syncLock) colors.onAccent else colors.inkSecondary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                    )
                                }
                            }
                            if (!compactChrome && isWideChrome && onAddTrack != null) {
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TransportAddTrackButton("+V", TrackType.VIDEO, 44.dp)
                                    TransportAddTrackButton("+A", TrackType.AUDIO, 44.dp)
                                }
                            }
                            if (!compactChrome) Spacer(Modifier.weight(1f))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (!compactChrome) {
                                    Box(
                                        modifier =
                                            Modifier
                                                .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(colors.surfaceControl, RoundedCornerShape(10.dp))
                                                .semantics { contentDescription = "Step back 1 frame" }
                                                .clickable(role = Role.Button) {
                                                    if (isPlaying) onPlayingChange(false)
                                                    val step = frameDurationUs(project.fps)
                                                    onPlayheadChange((playheadUsProvider() - step).coerceAtLeast(0L))
                                                }.padding(horizontal = 8.dp, vertical = 6.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Icon(
                                                imageVector = StudioIcons.SkipPrevious,
                                                contentDescription = null,
                                                tint = colors.inkSecondary,
                                                modifier = Modifier.size(14.dp),
                                            )
                                            Text(
                                                text = "1f",
                                                color = colors.inkSecondary,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                                Box(
                                    modifier =
                                        Modifier
                                            .size(if (compactChrome) 36.dp else minTouchTarget.coerceAtLeast(44.dp))
                                            .clip(CircleShape)
                                            .background(colors.accentPrimary)
                                            .clickable { onPlayingChange(!isPlaying) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = if (isPlaying) StudioIcons.Pause else StudioIcons.PlayArrow,
                                        contentDescription = if (isPlaying) "Pause" else "Play",
                                        tint = colors.onAccent,
                                        modifier = Modifier.size(if (compactChrome) 18.dp else 22.dp),
                                    )
                                }
                                if (!compactChrome) {
                                    Box(
                                        modifier =
                                            Modifier
                                                .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(colors.surfaceControl, RoundedCornerShape(10.dp))
                                                .semantics { contentDescription = "Step forward 1 frame" }
                                                .clickable(role = Role.Button) {
                                                    if (isPlaying) onPlayingChange(false)
                                                    val step = frameDurationUs(project.fps)
                                                    onPlayheadChange(
                                                        (playheadUsProvider() + step).coerceAtMost(durationUs),
                                                    )
                                                }.padding(horizontal = 8.dp, vertical = 6.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Text(
                                                text = "1f",
                                                color = colors.inkSecondary,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                            )
                                            Icon(
                                                imageVector = StudioIcons.SkipNext,
                                                contentDescription = null,
                                                tint = colors.inkSecondary,
                                                modifier = Modifier.size(14.dp),
                                            )
                                        }
                                    }
                                }
                                TimecodeBadge(
                                    playheadUsProvider = playheadUsProvider,
                                    isPlaying = isPlaying,
                                    compactChrome = compactChrome,
                                    narrowPortrait = false,
                                )
                            }
                            if (compactChrome) {
                                // TASK-008E §4.3: selected-clip quick actions live in the same
                                // single 36.dp row (the second ActionPill drawer is gone).
                                @Composable
                                fun CompactPill(
                                    label: String,
                                    enabled: Boolean = true,
                                    onClick: () -> Unit,
                                ) {
                                    Box(
                                        modifier =
                                            Modifier
                                                .height(36.dp)
                                                .defaultMinSize(minWidth = 36.dp, minHeight = 36.dp)
                                                .alpha(if (enabled) 1f else 0.45f)
                                                .studioSurfaceClickable(
                                                    shape = RoundedCornerShape(999.dp),
                                                    containerColor = colors.surfaceControl,
                                                    borderWidth = 1.dp,
                                                    borderColor = Color.Transparent,
                                                    enabled = enabled,
                                                    onClick = onClick,
                                                ).padding(horizontal = 10.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            label,
                                            color = colors.inkPrimary,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                if (onAddTrack != null) {
                                    for ((label, type) in listOf("+V" to TrackType.VIDEO, "+A" to TrackType.AUDIO)) {
                                        CompactPill(label) { onAddTrack(type) }
                                    }
                                }
                                if (selectedClip != null) {
                                    CompactPill("Split") { onSplitClip(selectedClip.id) }
                                    CompactPill("Delete") { onDeleteClip(selectedClip.id) }
                                    if (selectedClip.isVideo) {
                                        if (onOpenTransform != null) CompactPill("Transform") { onOpenTransform() }
                                        if (onOpenCurve != null) CompactPill("Curve") { onOpenCurve() }
                                        if (onOpenMask != null) {
                                            Box(
                                                modifier =
                                                    Modifier
                                                        .height(36.dp)
                                                        .defaultMinSize(minWidth = 36.dp, minHeight = 36.dp)
                                                        .studioSurfaceClickable(
                                                            shape = RoundedCornerShape(999.dp),
                                                            containerColor = colors.surfaceControl,
                                                            borderWidth = 1.dp,
                                                            borderColor = Color.Transparent,
                                                            onClick = { onOpenMask() },
                                                        ).semantics { contentDescription = "Timeline Mask" }
                                                        .padding(horizontal = 10.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    "Mask",
                                                    color = colors.inkPrimary,
                                                    fontSize = 11.sp,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                    if (selectedClip.isVideo) {
                                        // TASK-009A §1.4: unambiguous vs. the "Audio" EQ dock button.
                                        CompactPill(
                                            label =
                                                when {
                                                    isExtractingAudio -> "Busy…"
                                                    hasExtractedAudioForSelection -> "Linked"
                                                    else -> "Extract"
                                                },
                                            enabled =
                                                !isExtractingAudio && !hasExtractedAudioForSelection && canExtractAudio,
                                        ) { (onExtractAudio ?: onDetachAudio)(selectedClip.id) }
                                    }
                                    if (onCopyFx != null && selectedClip.isVideo) {
                                        CompactPill("Copy FX", enabled = canCopyFx) { onCopyFx(selectedClip.id) }
                                    }
                                    if (onPasteFx != null && selectedClip.isVideo) {
                                        CompactPill(
                                            if (copiedFxSummary == "Transform") "Paste Tr" else "Paste FX",
                                            enabled = copiedFxSummary != null,
                                        ) { onPasteFx(selectedClip.id) }
                                    }
                                    CompactPill("Trim In") {
                                        val startUs = selectedClip.startUs
                                        val endUs = selectedClip.startUs + selectedClip.durationUs
                                        if (selectedClip.durationUs > MIN_CLIP_DURATION_US) {
                                            onTrimCommit(
                                                selectedClip.id,
                                                (startUs + TRIM_STEP_US)
                                                    .coerceIn(startUs, maxOf(startUs, endUs - MIN_CLIP_DURATION_US)),
                                                endUs,
                                            )
                                        }
                                    }
                                    CompactPill("Trim Out") {
                                        val startUs = selectedClip.startUs
                                        val endUs = selectedClip.startUs + selectedClip.durationUs
                                        if (selectedClip.durationUs > MIN_CLIP_DURATION_US) {
                                            onTrimCommit(
                                                selectedClip.id,
                                                startUs,
                                                (endUs - TRIM_STEP_US)
                                                    .coerceIn(minOf(endUs, startUs + MIN_CLIP_DURATION_US), endUs),
                                            )
                                        }
                                    }
                                }
                            }
                            if (!compactChrome) Spacer(Modifier.weight(1f))
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            ObsidianIconButton(
                                icon = StudioIcons.ZoomOut,
                                contentDescription = "Zoom out",
                                onClick = { zoomTo(pxPerSecond - 16f) },
                                modifier = Modifier.testTag("timeline_zoom_out"),
                                minTouchTarget = if (compactChrome) 36.dp else minTouchTarget,
                            )
                            ObsidianIconButton(
                                icon = StudioIcons.FitScreen,
                                contentDescription = "Fit timeline",
                                onClick = {
                                    val availableDp =
                                        ((viewportWidthPx / density.density).coerceAtLeast(120f) - 16f)
                                            .toInt()
                                            .coerceAtLeast(120)
                                    pxPerSecond =
                                        if (project.durationUs > 0L) {
                                            (availableDp / (project.durationUs / 1_000_000f)).coerceIn(24f, 240f)
                                        } else {
                                            64f
                                        }
                                    pendingZoomScrollPx = 0
                                },
                                modifier = Modifier.testTag("timeline_zoom_fit"),
                                minTouchTarget = if (compactChrome) 36.dp else minTouchTarget,
                            )
                            ObsidianIconButton(
                                icon = StudioIcons.ZoomIn,
                                contentDescription = "Zoom in",
                                onClick = { zoomTo(pxPerSecond + 16f) },
                                modifier = Modifier.testTag("timeline_zoom_in"),
                                minTouchTarget = if (compactChrome) 36.dp else minTouchTarget,
                            )
                        }
                    }
                    // TASK-008A §4: +V / +A track creation row (>= 48.dp targets) directly
                    // under the transport controls (the transport row itself is already
                    // full-width in portrait, so both buttons stay on-screen here).
                    if (onAddTrack != null && !compactChrome && !isWideChrome) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            for ((label, type) in listOf("+V" to TrackType.VIDEO, "+A" to TrackType.AUDIO)) {
                                Box(
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(colors.surfaceControl, RoundedCornerShape(10.dp))
                                            .clickable { onAddTrack(type) }
                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = label,
                                        color =
                                            if (type == TrackType.AUDIO) {
                                                colors.semanticSuccess
                                            } else {
                                                colors.accentPrimary
                                            },
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }
                } // else compactChrome / wide
            }
            if (showInlineSelectionBar && selectedClip != null && !compactChrome) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = 8.dp,
                                vertical = if (isCompactVertical) 0.dp else 4.dp,
                            ),
                    verticalArrangement = Arrangement.spacedBy(if (isCompactVertical) 0.dp else 4.dp),
                ) {
                    if (!isCompactVertical) {
                        Text(
                            text = "${selectedClip.label} · ${formatTime(selectedClip.durationUs)}",
                            color = colors.semanticWarn,
                            fontSize = 11.sp,
                            style = studioTimecodeStyle(),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        @Composable
                        fun ActionPill(
                            label: String,
                            icon: androidx.compose.ui.graphics.vector.ImageVector,
                            enabled: Boolean = true,
                            modifier: Modifier = Modifier,
                            onClick: () -> Unit,
                        ) {
                            Row(
                                modifier =
                                    modifier
                                        .heightIn(min = minTouchTarget.coerceAtLeast(44.dp))
                                        .alpha(if (enabled) 1f else 0.45f)
                                        .studioSurfaceClickable(
                                            shape = RoundedCornerShape(999.dp),
                                            containerColor = colors.surfaceControl,
                                            borderWidth = 1.dp,
                                            borderColor = Color.Transparent,
                                            enabled = enabled,
                                            onClick = onClick,
                                        ).padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    icon,
                                    contentDescription = null,
                                    tint = colors.inkPrimary,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    label,
                                    color = colors.inkPrimary,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        // TASK-008A §3: contextual deck openers (leading pills so they
                        // are reachable without scrolling the action row).
                        if (onOpenTransform != null) {
                            ActionPill("Transform", StudioIcons.Sliders) { onOpenTransform() }
                        }
                        if (onOpenCurve != null) {
                            ActionPill("Curve", StudioIcons.Layers) { onOpenCurve() }
                        }
                        ActionPill("Split", StudioIcons.Scissors) { onSplitClip(selectedClip.id) }
                        ActionPill("Delete", StudioIcons.Delete) { onDeleteClip(selectedClip.id) }
                        if (selectedClip.isVideo && onOpenMask != null) {
                            ActionPill(
                                "Mask",
                                StudioIcons.Layers,
                                modifier =
                                    Modifier.semantics {
                                        contentDescription = "Timeline Mask"
                                    },
                            ) { onOpenMask() }
                        }
                        if (selectedClip.isVideo) {
                            // TASK-009A §1.4: unified Extract Audio pill replaces legacy Detach.
                            ActionPill(
                                label =
                                    when {
                                        isExtractingAudio -> "Extracting…"
                                        hasExtractedAudioForSelection -> "Audio Linked"
                                        else -> "Extract Audio"
                                    },
                                icon = StudioIcons.DetachAudio,
                                enabled = !isExtractingAudio && !hasExtractedAudioForSelection && canExtractAudio,
                            ) { (onExtractAudio ?: onDetachAudio)(selectedClip.id) }
                            if (onCopyFx != null) {
                                ActionPill(
                                    "Copy FX",
                                    StudioIcons.Copy,
                                    enabled = canCopyFx,
                                ) { onCopyFx(selectedClip.id) }
                            }
                            if (onPasteFx != null) {
                                ActionPill(
                                    label = if (copiedFxSummary != null) "Paste ($copiedFxSummary)" else "Paste FX",
                                    icon = StudioIcons.Paste,
                                    enabled = copiedFxSummary != null,
                                ) { onPasteFx(selectedClip.id) }
                            }
                        }
                        ActionPill("Trim In", StudioIcons.TrimIn) {
                            val startUs = selectedClip.startUs
                            val endUs = selectedClip.startUs + selectedClip.durationUs
                            if (selectedClip.durationUs > MIN_CLIP_DURATION_US) {
                                onTrimCommit(
                                    selectedClip.id,
                                    (startUs + TRIM_STEP_US)
                                        .coerceIn(startUs, maxOf(startUs, endUs - MIN_CLIP_DURATION_US)),
                                    endUs,
                                )
                            }
                        }
                        ActionPill("Trim Out", StudioIcons.TrimOut) {
                            val startUs = selectedClip.startUs
                            val endUs = selectedClip.startUs + selectedClip.durationUs
                            if (selectedClip.durationUs > MIN_CLIP_DURATION_US) {
                                onTrimCommit(
                                    selectedClip.id,
                                    startUs,
                                    (endUs - TRIM_STEP_US)
                                        .coerceIn(minOf(endUs, startUs + MIN_CLIP_DURATION_US), endUs),
                                )
                            }
                        }
                        ActionPill("Ripple Trim", StudioIcons.TrimOut) {
                            onRippleTrimClip(
                                selectedClip.id,
                                selectedClip.startUs + selectedClip.durationUs - TRIM_STEP_US,
                            )
                        }
                        ActionPill("Slip −", StudioIcons.SkipPrevious) { onSlipClip(selectedClip.id, -TRIM_STEP_US) }
                        ActionPill("Slip +", StudioIcons.SkipNext) { onSlipClip(selectedClip.id, TRIM_STEP_US) }
                        ActionPill("Slide −", StudioIcons.Undo) { onSlideClip(selectedClip.id, -TRIM_STEP_US) }
                        ActionPill("Slide +", StudioIcons.Redo) { onSlideClip(selectedClip.id, TRIM_STEP_US) }
                    }
                }
            }
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f),
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(effectiveRulerTouchHeight),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .width(headerWidth)
                                    .fillMaxHeight(),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(
                                text = "TRACKS",
                                color = colors.inkSecondary,
                                fontSize = 9.sp,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                        Box(
                            contentAlignment = Alignment.TopStart,
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .timelineScrubInput(relativeToCap = false),
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .wrapContentWidth(align = Alignment.Start, unbounded = true)
                                        .width(timelineWidth)
                                        .height(rulerHeight)
                                        .graphicsLayer { translationX = -horizontalScrollState.value.toFloat() },
                            ) {
                                Spacer(
                                    Modifier
                                        .fillMaxSize()
                                        .drawWithCache {
                                            val rulerPx = size.height
                                            val durationUsLocal = currentDurationUs.coerceAtLeast(1_000_000L)
                                            val stickyLayoutsLocal = stickyRulerTickLayouts
                                            val markersLocal = currentMarkers
                                            // TASK-009A §3.3: resolve once at cache time (never per draw).
                                            val zeroTickOffsetPx = RULER_ZERO_CLEARANCE_DP.toPx()
                                            onDrawBehind {
                                                drawRect(colors.surfaceElevated, size = Size(size.width, rulerPx))
                                                for (second in 0..(durationUsLocal / 1_000_000L).toInt()) {
                                                    val x = usToX(second * 1_000_000L, size.width, durationUsLocal)
                                                    drawLine(
                                                        colors.dividerHairline,
                                                        Offset(x, 0f),
                                                        Offset(x, rulerPx),
                                                        strokeWidth = 1f,
                                                    )
                                                    if (second % 5 == 0) {
                                                        stickyLayoutsLocal[second]?.let {
                                                            drawText(
                                                                it,
                                                                topLeft =
                                                                    Offset(
                                                                        if (second ==
                                                                            0
                                                                        ) {
                                                                            x + zeroTickOffsetPx
                                                                        } else {
                                                                            x + 3f
                                                                        },
                                                                        4f,
                                                                    ),
                                                            )
                                                        }
                                                    }
                                                }
                                                if (outPointUs > inPointUs) {
                                                    val inX =
                                                        (inPointUs.toFloat() / durationUsLocal.toFloat()) * size.width
                                                    val outX =
                                                        (outPointUs.toFloat() / durationUsLocal.toFloat()) * size.width
                                                    drawRect(
                                                        color = colors.accentPrimary.copy(alpha = 0.12f),
                                                        topLeft = Offset(inX, 0f),
                                                        size = Size((outX - inX).coerceAtLeast(1f), rulerPx),
                                                    )
                                                    drawLine(
                                                        colors.accentPrimary,
                                                        Offset(inX, 0f),
                                                        Offset(inX, rulerPx),
                                                        strokeWidth = 2f,
                                                    )
                                                    drawLine(
                                                        colors.accentPrimary,
                                                        Offset(outX, 0f),
                                                        Offset(outX, rulerPx),
                                                        strokeWidth = 2f,
                                                    )
                                                }
                                                markersLocal.forEach { marker ->
                                                    val x =
                                                        (marker.ptsUs.toFloat() / durationUsLocal.toFloat()) *
                                                            size.width
                                                    drawLine(
                                                        colors.semanticWarn,
                                                        Offset(x, 0f),
                                                        Offset(x, rulerPx),
                                                        strokeWidth = 2f,
                                                    )
                                                    drawCircle(colors.semanticWarn, radius = 3f, center = Offset(x, 2f))
                                                }
                                            }
                                        },
                                )
                                TimelinePlayheadOverlay(
                                    playheadUsProvider = playheadUsProvider,
                                    durationUs = durationUs,
                                    timelineWidthPx = timelineWidthPx,
                                    scrollPxProvider = { 0f },
                                    drawCap = false,
                                    modifier = Modifier.height(rulerHeight).align(Alignment.TopStart),
                                )
                            }
                            // TASK-008E §3.1: interactive 48.dp playhead cap in an unclipped
                            // sibling overlay (never inside the translated ruler Box), with the
                            // same unified scrub handler. Offset reads playhead + scroll in the
                            // layout phase only, so KinetixRecomp stays 0.
                            Box(
                                modifier =
                                    Modifier
                                        .offset {
                                            IntOffset(
                                                (
                                                    usToX(
                                                        playheadUsProvider(),
                                                        currentTimelineWidthPx,
                                                        currentDurationUs,
                                                    ) - horizontalScrollState.value - capHalfPx
                                                ).roundToInt(),
                                                0,
                                            )
                                        }.size(width = 48.dp, height = effectiveRulerTouchHeight)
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
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag("timeline_tracks_row")
                                .semantics {
                                    testTagsAsResourceId = true
                                    contentDescription = "timeline_tracks_row"
                                }.weight(1f),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .width(headerWidth)
                                    .fillMaxHeight()
                                    .clipToBounds(),
                        ) {
                            Column(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .verticalScroll(trackVerticalScrollState),
                            ) {
                                project.tracks.forEachIndexed { index, track ->
                                    val trackRowColor =
                                        if (index % 2 == 0) colors.surfaceElevated else colors.surfaceChrome
                                    Column(
                                        modifier =
                                            Modifier
                                                .height(trackHeight)
                                                .fillMaxWidth()
                                                .background(trackRowColor)
                                                .pointerInput(track.trackId) {
                                                    detectTapGestures(
                                                        onTap = { currentOnToggleTrackMute(track.trackId) },
                                                        onLongPress = { currentOnToggleTrackSolo(track.trackId) },
                                                    )
                                                }.semantics {
                                                    stateDescription =
                                                        when {
                                                            track.isMuted && track.isSolo -> "Muted, Solo"
                                                            track.isMuted -> "Muted"
                                                            track.isSolo -> "Solo"
                                                            else -> "Active"
                                                        }
                                                    onClick(label = "Toggle mute ${track.name}") {
                                                        currentOnToggleTrackMute(track.trackId)
                                                        true
                                                    }
                                                    onLongClick(label = "Toggle solo ${track.name}") {
                                                        currentOnToggleTrackSolo(track.trackId)
                                                        true
                                                    }
                                                }.then(
                                                    if (compactChrome) {
                                                        Modifier.padding(horizontal = 4.dp)
                                                    } else {
                                                        Modifier.padding(start = 8.dp)
                                                    },
                                                ),
                                        verticalArrangement = Arrangement.Center,
                                        horizontalAlignment =
                                            if (compactChrome) {
                                                Alignment.CenterHorizontally
                                            } else {
                                                Alignment.Start
                                            },
                                    ) {
                                        // TASK-008A §4: distinct track-type badges
                                        // (V<n> cyan, A<n> emerald) + muted type label.
                                        val badgeColor =
                                            if (track.type == TrackType.AUDIO.name) {
                                                colors.semanticSuccess
                                            } else {
                                                colors.accentPrimary
                                            }
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Box(
                                                modifier =
                                                    Modifier
                                                        .clip(RoundedCornerShape(999.dp))
                                                        .background(badgeColor, RoundedCornerShape(999.dp))
                                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                            ) {
                                                Text(
                                                    text = track.name,
                                                    color = colors.canvas,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    overflow = TextOverflow.Clip,
                                                )
                                            }
                                            if (!compactChrome) {
                                                Text(
                                                    text = track.type,
                                                    color = colors.inkSecondary,
                                                    fontSize = 8.sp,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    overflow = TextOverflow.Clip,
                                                )
                                            }
                                        }
                                        if (track.isMuted || track.isSolo) {
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                if (track.isMuted) {
                                                    TrackStatePill(label = "M", color = colors.semanticWarn)
                                                }
                                                if (track.isSolo) {
                                                    TrackStatePill(label = "S", color = colors.accentPrimary)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        Box(
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .onSizeChanged {
                                        viewportWidthPx = it.width.toFloat()
                                        viewportHeightPx = it.height.toFloat()
                                    }.pointerInput(Unit) {
                                        detectTapGestures(
                                            onTap = { offset ->
                                                // Strictly gate to dead-space below the rendered track
                                                // stack (viewport-relative) so clip taps never bubble.
                                                if (offset.y >
                                                    currentTrackCount * currentTrackHeightPx -
                                                    trackVerticalScrollState.value
                                                ) {
                                                    currentOnSelectClip(null)
                                                }
                                            },
                                        )
                                    }.pointerInput(Unit) {
                                        awaitEachGesture {
                                            while (true) {
                                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                                if (event.changes.count { it.pressed } >= 2) {
                                                    val zoom = event.calculateZoom()
                                                    if (zoom.isFinite() && abs(zoom - 1f) > 0.002f) {
                                                        val oldPx = pxPerSecond
                                                        val newPx = (oldPx * zoom).coerceIn(24f, 240f)
                                                        val centroidX =
                                                            event
                                                                .calculateCentroid(useCurrent = true)
                                                                .x
                                                                .takeIf { it.isFinite() }
                                                                ?: (viewportWidthPx * 0.5f)
                                                        val baseScrollPx =
                                                            pendingZoomScrollPx?.toFloat()
                                                                ?: horizontalScrollState.value.toFloat()
                                                        pendingZoomScrollPx =
                                                            computePinchZoomScrollPx(
                                                                oldPx,
                                                                newPx,
                                                                baseScrollPx,
                                                                centroidX,
                                                            )
                                                        pxPerSecond = newPx
                                                    }
                                                    // Always consume 2+ finger changes so pinch
                                                    // never leaks into the scroll containers.
                                                    event.changes.forEach { it.consume() }
                                                }
                                                if (event.changes.none { it.pressed }) break
                                            }
                                        }
                                    }.horizontalScroll(horizontalScrollState)
                                    .verticalScroll(trackVerticalScrollState),
                        ) {
                            TimelineStaticTracksLayer(
                                project = project,
                                playheadUsProvider = playheadUsProvider,
                                inPointUs = inPointUs,
                                outPointUs = outPointUs,
                                onPlayheadChange = { pts ->
                                    onPlayheadChange(pts)
                                },
                                selectedClipId = selectedClipId,
                                onSelectClip = onSelectClip,
                                onTrimClip = onTrimClip,
                                onTrimStart = onTrimStart,
                                onTrimEnd = onTrimEnd,
                                scrollPxProvider = { horizontalScrollState.value.toFloat() },
                                viewportWidthPxProvider = { viewportWidthPx },
                                onMoveClipStart = onMoveClipStart,
                                onMoveClip = onMoveClip,
                                onMoveClipEnd = onMoveClipEnd,
                                thumbnails = thumbnails,
                                waveforms = waveforms,
                                markers = markers,
                                pxPerSecond = pxPerSecond,
                                width = timelineWidth,
                                canvasWidth = timelineCanvasWidth,
                                rulerHeight = 0.dp,
                                trackHeight = trackHeight,
                                beatMarkersUs = beatMarkersUs,
                                beatSnapEnabled = beatSnapEnabled,
                                emptyTimelineCue = project.tracks.all { it.clips.isEmpty() },
                                dragPreviewState = dragPreviewState,
                                horizontalScrollState = horizontalScrollState,
                                panelRecompCountProvider = { recompCount[0] },
                                onTrimCommit = onTrimCommit,
                                onMoveCommit = onMoveCommit,
                                previewTrimBounds = previewTrimBounds,
                                previewMoveBounds = previewMoveBounds,
                                overlapCountProvider = overlapCountProvider,
                                undoStackDepthProvider = undoStackDepthProvider,
                                onDragMetric = onDragMetric,
                                filmstripCache = filmstripCache,
                                filmstripRevisionProvider = filmstripRevisionProvider,
                                clipSourcePaths = clipSourcePaths,
                                trackVerticalScrollState = trackVerticalScrollState,
                                viewportHeightPxProvider = { viewportHeightPx },
                                onMoveToTrackCommit = onMoveToTrackCommit,
                                previewMoveToTrackBounds = previewMoveToTrackBounds,
                            )
                            if (showBeatMarkers && beatMarkersUs.isNotEmpty()) {
                                BeatMarkersOverlay(
                                    beatsUs = beatMarkersUs,
                                    durationUs = durationUs,
                                    modifier = Modifier.width(timelineWidth).height(trackHeight * project.tracks.size),
                                    scrollPxProvider = { horizontalScrollState.value.toFloat() },
                                    viewportWidthPxProvider = { viewportWidthPx },
                                )
                            }
                            TimelinePlayheadOverlay(
                                playheadUsProvider = playheadUsProvider,
                                durationUs = durationUs,
                                timelineWidthPx = timelineWidthPx,
                                scrollPxProvider = { 0f },
                                drawCap = false,
                                maxHeightPx = with(density) { (trackHeight * project.tracks.size).toPx() },
                                // TASK-008C §0A.2: inside .verticalScroll -> explicit track-stack
                                // height so the needle spans all tracks and never collapses to 0 px.
                                modifier = Modifier.height(trackHeight * project.tracks.size).align(Alignment.TopStart),
                            )
                        }
                    }
                } // inner Column (ruler + tracks)
                TimelineDragHudOverlay(
                    dragPreviewState = dragPreviewState,
                    pxPerSecond = pxPerSecond,
                    scrollPxProvider = { horizontalScrollState.value.toFloat() },
                    headerWidthPx = with(density) { headerWidth.toPx() },
                    viewportWidthPx = viewportWidthPx,
                    modifier = Modifier.align(Alignment.TopStart),
                )
            } // HUD overlay Box
        }
    }
}

@Composable
private fun TimelineDragHudOverlay(
    dragPreviewState: State<TimelineDragPreview?>,
    pxPerSecond: Float,
    scrollPxProvider: () -> Float,
    headerWidthPx: Float,
    viewportWidthPx: Float,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    val preview = dragPreviewState.value ?: return
    val density = LocalDensity.current
    var pillWidthPx by remember { mutableFloatStateOf(0f) }
    val durUs = (preview.endUs - preview.startUs).coerceAtLeast(0L)
    val anchorUs =
        when (preview) {
            is TimelineDragPreview.Trim -> {
                if (preview.edge == ClipEdge.END) preview.endUs else preview.startUs
            }

            is TimelineDragPreview.Move -> {
                preview.startUs + preview.durationUs / 2L
            }
        }
    val deltaText =
        when (preview) {
            is TimelineDragPreview.Trim -> {
                val deltaMs = (durUs - preview.origDurationUs) / 1000L
                formatTrimDeltaBadge(deltaMs)
            }

            is TimelineDragPreview.Move -> {
                formatTime(preview.startUs)
            }
        }
    val anchorX =
        headerWidthPx + (anchorUs / 1_000_000f) * pxPerSecond * density.density - scrollPxProvider()
    val minX = with(density) { 8.dp.toPx() }
    val maxX =
        (headerWidthPx + viewportWidthPx - pillWidthPx - minX).coerceAtLeast(minX)
    val clampedX = anchorX.coerceIn(minX, maxX)
    Box(modifier = modifier.fillMaxSize()) {
        Box(
            modifier =
                Modifier
                    .offset {
                        IntOffset(clampedX.roundToInt(), with(density) { 6.dp.toPx() }.roundToInt())
                    }.onSizeChanged { pillWidthPx = it.width.toFloat() }
                    .background(colors.surfaceElevated, RoundedCornerShape(StudioShapeTokens.radiusPill))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "${formatTime(durUs)} ($deltaText)",
                style = studioTimecodeStyle(),
                color = colors.accentPrimary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
            )
        }
    }
}

@Composable
private fun TrackStatePill(
    label: String,
    color: Color,
) {
    val colors = LocalKinetixColors.current
    Box(
        modifier =
            Modifier
                .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                .background(color, RoundedCornerShape(StudioShapeTokens.radiusSm))
                .padding(horizontal = 4.dp, vertical = 1.dp),
    ) {
        Text(
            text = label,
            color = colors.canvas,
            fontSize = 8.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun TimelineStaticTracksLayer(
    project: TimelineProjectUi,
    playheadUsProvider: () -> Long,
    inPointUs: Long,
    outPointUs: Long,
    onPlayheadChange: (Long) -> Unit,
    selectedClipId: String?,
    onSelectClip: (String?) -> Unit,
    onTrimClip: (String, Long, Long) -> Unit,
    onTrimStart: () -> Unit,
    onTrimEnd: () -> Unit,
    scrollPxProvider: () -> Float,
    viewportWidthPxProvider: () -> Float,
    onMoveClipStart: (String) -> Unit,
    onMoveClip: (String, Long) -> Unit,
    onMoveClipEnd: (String, Long) -> Unit,
    thumbnails: Map<String, ImageBitmap>,
    waveforms: Map<String, FloatArray>,
    markers: List<TimelineMarker>,
    pxPerSecond: Float,
    width: Dp,
    // TASK-008E §3.2.4: scrollable canvas extent (timeline width + trailing overscroll).
    // All clip/playhead math stays strictly mapped to [width].
    canvasWidth: Dp = width,
    rulerHeight: Dp,
    trackHeight: Dp,
    beatMarkersUs: List<Long> = emptyList(),
    beatSnapEnabled: Boolean = false,
    // TASK-008E §2.3: honest empty-timeline cue drawn inside the track viewport.
    emptyTimelineCue: Boolean = false,
    dragPreviewState: MutableState<TimelineDragPreview?> =
        androidx.compose.runtime.mutableStateOf(null),
    horizontalScrollState: androidx.compose.foundation.ScrollState = androidx.compose.foundation.rememberScrollState(),
    panelRecompCountProvider: () -> Int = { 0 },
    onTrimCommit: (clipId: String, newInUs: Long, newOutUs: Long) -> Unit =
        { id, newIn, newOut ->
            onTrimStart()
            onTrimClip(id, newIn, newOut)
            onTrimEnd()
        },
    onMoveCommit: (clipId: String, newStartUs: Long) -> Unit =
        { id, newStart ->
            onMoveClipStart(id)
            onMoveClip(id, newStart)
            onMoveClipEnd(id, newStart)
        },
    previewTrimBounds: (clipId: String, newInUs: Long, newOutUs: Long) -> TimelineDragBounds? = { _, _, _ -> null },
    previewMoveBounds: (clipId: String, newStartUs: Long) -> TimelineDragBounds? = { _, _ -> null },
    previewMoveToTrackBounds: (
        (
            clipId: String,
            targetTrackId: String,
            newStartUs: Long,
        ) -> TimelineDragBounds?
    )? = null,
    overlapCountProvider: () -> Int = { 0 },
    undoStackDepthProvider: () -> Int = { 0 },
    onDragMetric: ((action: String, recompDuringDrag: Int, undoDelta: Int) -> Unit)? = null,
    filmstripCache: FilmstripLruCache? = null,
    filmstripRevisionProvider: () -> Int = { 0 },
    clipSourcePaths: Map<String, String> = emptyMap(),
    trackVerticalScrollState: androidx.compose.foundation.ScrollState =
        androidx.compose.foundation.rememberScrollState(),
    viewportHeightPxProvider: () -> Float = { 0f },
    onMoveToTrackCommit: ((clipId: String, targetTrackId: String, newStartUs: Long) -> Unit)? = null,
) {
    val recompCount = remember { intArrayOf(0) }
    SideEffect {
        recompCount[0]++
        android.util.Log.d("KinetixRecomp", "scope=TimelineStaticTracksLayer count=${recompCount[0]}")
    }
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val colors = LocalKinetixColors.current
    val textMeasurer = rememberTextMeasurer()
    val durationUs = project.durationUs.coerceAtLeast(1_000_000L)
    val widthPx = with(density) { width.toPx() }
    val rulerDurationUs = project.durationUs.coerceAtLeast(1_000_000L)
    val rulerTickStyle = remember(colors.inkSecondary) { TextStyle(color = colors.inkSecondary, fontSize = 8.sp) }
    val rulerTickLayouts =
        remember(rulerDurationUs, textMeasurer, rulerTickStyle) {
            val totalSeconds = (rulerDurationUs / 1_000_000L).toInt().coerceAtLeast(1)
            buildMap {
                for (second in 0..totalSeconds step 5) {
                    put(second, textMeasurer.measure(text = "${second}s", style = rulerTickStyle))
                }
            }
        }
    val clipLabelStyle =
        remember(colors.inkPrimary) {
            TextStyle(color = colors.inkPrimary, fontSize = 10.sp, fontWeight = FontWeight.Medium)
        }
    val clipBadgeStyle =
        remember(colors.inkPrimary) {
            TextStyle(color = colors.inkPrimary, fontSize = 8.sp, fontWeight = FontWeight.SemiBold)
        }
    val revBadgeLayout =
        remember(textMeasurer, clipBadgeStyle) { textMeasurer.measure(text = "REV", style = clipBadgeStyle) }
    val frzBadgeLayout =
        remember(textMeasurer, clipBadgeStyle) { textMeasurer.measure(text = "FRZ", style = clipBadgeStyle) }
    val clipLabelLayouts =
        remember(
            project.tracks,
            rulerDurationUs,
            widthPx,
            textMeasurer,
            clipLabelStyle,
            revBadgeLayout,
            frzBadgeLayout,
        ) {
            buildMap {
                project.tracks.forEach { track ->
                    track.clips.forEach { clip ->
                        val badgeCount = (if (clip.reversed) 1 else 0) + (if (clip.isFreezeFrame) 1 else 0)
                        val badgeBudget =
                            if (badgeCount == 0) {
                                0f
                            } else {
                                (if (clip.reversed) revBadgeLayout.size.width else 0) +
                                    (if (clip.isFreezeFrame) frzBadgeLayout.size.width else 0) +
                                    badgeCount * 6f + 4f
                            }
                        val maxW =
                            ((clip.durationUs.toFloat() / rulerDurationUs.toFloat()) * widthPx - 14f - badgeBudget)
                                .toInt()
                                .coerceAtLeast(1)
                        put(
                            clip.id,
                            textMeasurer.measure(
                                text = clip.label,
                                style = clipLabelStyle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                constraints = Constraints(maxWidth = maxW),
                            ),
                        )
                    }
                }
            }
        }
    val markerPath = remember { Path() }
    val filmstripClipPath = remember { Path() }
    val filmstripScrim =
        remember(colors) {
            Brush.verticalGradient(
                listOf(colors.canvas.copy(alpha = 0.08f), colors.canvas.copy(alpha = 0.80f)),
            )
        }
    val emptyCueColor = MaterialTheme.colorScheme.onSurfaceVariant
    val emptyCueLayout =
        remember(emptyTimelineCue, emptyCueColor, textMeasurer) {
            if (emptyTimelineCue) {
                textMeasurer.measure(
                    text = "Tap Import Media to add your first clip",
                    style = TextStyle(color = emptyCueColor, fontSize = 12.sp),
                )
            } else {
                null
            }
        }
    val rulerPx = with(density) { rulerHeight.toPx() }
    val trackPx = with(density) { trackHeight.toPx() }
    val edgeHitPx = with(density) { TRIM_EDGE_HIT_DP.dp.toPx() }
    val markerHitPx = with(density) { MARKER_HIT_DP.dp.toPx() }
    val activeSnapUsState = remember { mutableStateOf<Long?>(null) }
    // Mid-drag undo/redo abort guard: any project.tracks change (an undo restores
    // the previous clip set) invalidates the in-flight pointer loops.
    var dragProjectGeneration by remember { mutableIntStateOf(0) }
    LaunchedEffect(project.tracks) {
        dragProjectGeneration++
        val draggedId = dragPreviewState.value?.clipId
        if (draggedId != null && project.tracks.none { track -> track.clips.any { it.id == draggedId } }) {
            dragPreviewState.value = null
            activeSnapUsState.value = null
        }
    }
    val currentDragProjectGeneration by rememberUpdatedState(dragProjectGeneration)
    val totalHeight = rulerPx + trackPx * project.tracks.size
    val currentProject by rememberUpdatedState(project)
    val currentPlayheadUsProvider by rememberUpdatedState(playheadUsProvider)
    val currentMarkers by rememberUpdatedState(markers)
    val currentScrollPxProvider by rememberUpdatedState(scrollPxProvider)
    val currentViewportWidthPxProvider by rememberUpdatedState(viewportWidthPxProvider)
    val currentSelectedClipId by rememberUpdatedState(selectedClipId)
    val currentOnSelectClip by rememberUpdatedState(onSelectClip)
    val currentOnPlayheadChange by rememberUpdatedState(onPlayheadChange)
    val currentOnTrimClip by rememberUpdatedState(onTrimClip)
    val currentOnTrimStart by rememberUpdatedState(onTrimStart)
    val currentOnTrimEnd by rememberUpdatedState(onTrimEnd)
    val currentOnMoveClipStart by rememberUpdatedState(onMoveClipStart)
    val currentOnMoveClip by rememberUpdatedState(onMoveClip)
    val currentOnMoveClipEnd by rememberUpdatedState(onMoveClipEnd)
    val currentBeatMarkersUs by rememberUpdatedState(beatMarkersUs)
    val currentBeatSnapEnabled by rememberUpdatedState(beatSnapEnabled)
    val currentWidthPx by rememberUpdatedState(widthPx)
    val currentDurationUs by rememberUpdatedState(durationUs)
    val currentTrackPx by rememberUpdatedState(trackPx)
    val currentRulerPx by rememberUpdatedState(rulerPx)
    val currentPxPerSecond by rememberUpdatedState(pxPerSecond)
    val currentSnapThresholdUs by rememberUpdatedState(
        if (widthPx > 0f) {
            (with(density) { SNAP_DP.dp.toPx() } / widthPx * durationUs).toLong()
        } else {
            0L
        },
    )
    val currentOnTrimCommit by rememberUpdatedState(onTrimCommit)
    val currentOnMoveCommit by rememberUpdatedState(onMoveCommit)
    val currentPreviewTrimBounds by rememberUpdatedState(previewTrimBounds)
    val currentPreviewMoveBounds by rememberUpdatedState(previewMoveBounds)
    val currentPreviewMoveToTrackBounds by rememberUpdatedState(previewMoveToTrackBounds)
    val currentOnMoveToTrackCommit by rememberUpdatedState(onMoveToTrackCommit)
    val currentTrackVerticalScrollState by rememberUpdatedState(trackVerticalScrollState)
    val currentViewportHeightPxProvider by rememberUpdatedState(viewportHeightPxProvider)
    val currentOverlapCountProvider by rememberUpdatedState(overlapCountProvider)
    val currentUndoStackDepthProvider by rememberUpdatedState(undoStackDepthProvider)
    val currentPanelRecompCountProvider by rememberUpdatedState(panelRecompCountProvider)
    val currentOnDragMetric by rememberUpdatedState(onDragMetric)
    val dragCoroutineScope = androidx.compose.runtime.rememberCoroutineScope()
    val sampleRecompTotal = { currentPanelRecompCountProvider() + recompCount[0] }

    val snapThresholdUs =
        if (widthPx > 0f) {
            (with(density) { SNAP_DP.dp.toPx() } / widthPx * durationUs).toLong()
        } else {
            0L
        }

    fun snapBeatCandidate(candidateUs: Long): Long =
        if (currentBeatSnapEnabled && currentBeatMarkersUs.isNotEmpty()) {
            BeatSnapMath.snapToNearestBeat(candidateUs, currentBeatMarkersUs)
        } else {
            candidateUs
        }

    /** Beat-snap first (when enabled + markers present); fall back to existing snap targets. */
    fun snapClipCandidate(
        candidateUs: Long,
        targetsUs: List<Long>,
    ): Long {
        if (currentBeatSnapEnabled && currentBeatMarkersUs.isNotEmpty()) {
            val beatSnapped = BeatSnapMath.snapToNearestBeat(candidateUs, currentBeatMarkersUs)
            if (beatSnapped != candidateUs) return beatSnapped
        }
        return snapUs(candidateUs, targetsUs, currentSnapThresholdUs)
    }

    Canvas(
        modifier =
            Modifier
                .width(canvasWidth)
                .height(with(density) { totalHeight.toDp() })
                // TASK-008C §0A.3: isolate this Canvas in its own RenderNode so
                // playhead ticks never re-record the static tracks layer.
                .graphicsLayer {}
                .testTag("timeline_tracks_canvas")
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val slopPx = viewConfiguration.touchSlop
                        val innerEdgeHitPx = with(density) { TRIM_EDGE_INNER_HIT_DP.dp.toPx() }
                        val outerEdgeHitPx = with(density) { TRIM_EDGE_OUTER_HIT_DP.dp.toPx() }
                        // State 1 — selected-clip edge trim (highest priority).
                        val edgeHit =
                            hitTestClipEdge(
                                x = down.position.x,
                                y = down.position.y,
                                project = currentProject,
                                widthPx = currentWidthPx,
                                rulerPx = currentRulerPx,
                                trackPx = currentTrackPx,
                                durationUs = currentDurationUs,
                                edgeHitPx = innerEdgeHitPx,
                                selectedClipId = currentSelectedClipId,
                                outerEdgeHitPx = outerEdgeHitPx,
                            )
                        if (edgeHit != null) {
                            var maxPointers = 1
                            var enteredDrag = false
                            var abortGesture = false
                            while (!enteredDrag && !abortGesture) {
                                val event = awaitPointerEvent()
                                maxPointers = maxOf(maxPointers, event.changes.count { it.pressed })
                                if (event.changes.count { it.pressed } >= 2) {
                                    abortGesture = true
                                    break
                                }
                                val change = event.changes.firstOrNull { it.id == down.id }
                                if (change == null) {
                                    abortGesture = true
                                    break
                                }
                                if (!change.pressed) {
                                    val disp = (change.position - down.position).getDistance()
                                    if (!change.isConsumed && maxPointers == 1 && disp <= slopPx) {
                                        currentOnSelectClip(
                                            if (edgeHit.clip.id == currentSelectedClipId) null else edgeHit.clip.id,
                                        )
                                    }
                                    abortGesture = true
                                    break
                                }
                                val dx = change.position.x - down.position.x
                                val dy = change.position.y - down.position.y
                                if (abs(dy) > slopPx) {
                                    abortGesture = true
                                    break
                                }
                                if (abs(dx) > slopPx) {
                                    change.consume()
                                    enteredDrag = true
                                }
                            }
                            if (abortGesture || !enteredDrag) return@awaitEachGesture
                            val origStartUs = edgeHit.clip.startUs
                            val origEndUs = origStartUs + edgeHit.clip.durationUs
                            val recompAtDragStart = sampleRecompTotal()
                            val undoBefore = currentUndoStackDepthProvider()
                            val downCanvasX = down.position.x
                            var lastViewportX = down.position.x - horizontalScrollState.value
                            var edgeAutoScrollDir = 0
                            var edgeAutoScrollSpeedPxPerSec = 0f
                            var finalStartUs = origStartUs
                            var finalEndUs = origEndUs

                            fun applyTrimOffset(totalDx: Float) {
                                val deltaUs = deltaPxToUs(totalDx, currentPxPerSecond, density.density)
                                val (rawStart, rawEnd) =
                                    trimRange(origStartUs, origEndUs, deltaUs, edgeHit.edge)
                                val targets =
                                    snapTargetsUs(
                                        project = currentProject,
                                        playheadUs = currentPlayheadUsProvider(),
                                        markers = currentMarkers,
                                        excludeClipId = edgeHit.clip.id,
                                    )
                                val snappedStart =
                                    if (edgeHit.edge ==
                                        ClipEdge.START
                                    ) {
                                        snapClipCandidate(rawStart, targets)
                                    } else {
                                        rawStart
                                    }
                                val snappedEnd =
                                    if (edgeHit.edge == ClipEdge.END) snapClipCandidate(rawEnd, targets) else rawEnd
                                activeSnapUsState.value =
                                    when {
                                        edgeHit.edge == ClipEdge.START && snappedStart != rawStart -> snappedStart
                                        edgeHit.edge == ClipEdge.END && snappedEnd != rawEnd -> snappedEnd
                                        else -> null
                                    }
                                val bounds = currentPreviewTrimBounds(edgeHit.clip.id, snappedStart, snappedEnd)
                                val previewStart = bounds?.startUs ?: snappedStart
                                val previewEnd = bounds?.endUs ?: snappedEnd
                                finalStartUs = previewStart
                                finalEndUs = previewEnd
                                dragPreviewState.value =
                                    TimelineDragPreview.Trim(
                                        clipId = edgeHit.clip.id,
                                        edge = edgeHit.edge,
                                        startUs = previewStart,
                                        endUs = previewEnd,
                                        origDurationUs = edgeHit.clip.durationUs,
                                        peerOverrides = bounds?.peerOverrides ?: emptyMap(),
                                    )
                            }

                            applyTrimOffset((lastViewportX + horizontalScrollState.value) - downCanvasX)
                            val startGeneration = currentDragProjectGeneration
                            var aborted = false
                            val autoScrollJob =
                                dragCoroutineScope.launch {
                                    var lastFrameNanos = 0L
                                    while (isActive) {
                                        val frameNanos = withFrameNanos { it }
                                        val dtSec =
                                            if (lastFrameNanos == 0L) {
                                                0f
                                            } else {
                                                ((frameNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                                            }
                                        lastFrameNanos = frameNanos
                                        val dir = edgeAutoScrollDir
                                        val speed = edgeAutoScrollSpeedPxPerSec
                                        if (dir != 0 && speed > 0f && dtSec > 0f) {
                                            val beforeScroll = horizontalScrollState.value
                                            horizontalScrollState.dispatchRawDelta(dir * speed * dtSec)
                                            if (horizontalScrollState.value != beforeScroll) {
                                                applyTrimOffset(
                                                    (lastViewportX + horizontalScrollState.value) - downCanvasX,
                                                )
                                            }
                                        }
                                    }
                                }
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    if (currentDragProjectGeneration != startGeneration ||
                                        currentProject.tracks.none { track ->
                                            track.clips.any { it.id == edgeHit.clip.id }
                                        }
                                    ) {
                                        aborted = true
                                        dragPreviewState.value = null
                                        activeSnapUsState.value = null
                                        break
                                    }
                                    if (event.changes.count { it.pressed } >= 2) break
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed || change.isConsumed) break
                                    change.consume()
                                    val vpWidth = currentViewportWidthPxProvider()
                                    lastViewportX = change.position.x - horizontalScrollState.value
                                    if (vpWidth > 0f) {
                                        val edgeBand = vpWidth * 0.10f
                                        val maxSpeedPxPerSec = with(density) { 480.dp.toPx() }
                                        when {
                                            lastViewportX < edgeBand -> {
                                                edgeAutoScrollDir = -1
                                                edgeAutoScrollSpeedPxPerSec =
                                                    maxSpeedPxPerSec *
                                                    ((edgeBand - lastViewportX) / edgeBand).coerceIn(0f, 1f)
                                            }

                                            lastViewportX > vpWidth - edgeBand -> {
                                                edgeAutoScrollDir = 1
                                                edgeAutoScrollSpeedPxPerSec =
                                                    maxSpeedPxPerSec *
                                                    ((lastViewportX - (vpWidth - edgeBand)) / edgeBand)
                                                        .coerceIn(0f, 1f)
                                            }

                                            else -> {
                                                edgeAutoScrollDir = 0
                                                edgeAutoScrollSpeedPxPerSec = 0f
                                            }
                                        }
                                    } else {
                                        edgeAutoScrollDir = 0
                                        edgeAutoScrollSpeedPxPerSec = 0f
                                    }
                                    applyTrimOffset((lastViewportX + horizontalScrollState.value) - downCanvasX)
                                }
                            } finally {
                                autoScrollJob.cancel()
                                val recompDuringDrag = sampleRecompTotal() - recompAtDragStart
                                val commitStart = finalStartUs
                                val commitEnd = finalEndUs
                                dragPreviewState.value = null
                                activeSnapUsState.value = null
                                if (!aborted && (commitStart != origStartUs || commitEnd != origEndUs)) {
                                    android.util.Log.d(
                                        "KinetixDragMetric",
                                        "gesture=clip_trim clipId=${edgeHit.clip.id} recompDuringDrag=$recompDuringDrag",
                                    )
                                    currentOnTrimCommit(edgeHit.clip.id, commitStart, commitEnd)
                                    val undoDelta = currentUndoStackDepthProvider() - undoBefore
                                    currentOnDragMetric?.invoke("clip_trim", recompDuringDrag, undoDelta)
                                    android.util.Log.d(
                                        "KinetixTimeline",
                                        "gesture=clip_trim clipId=${edgeHit.clip.id} edge=${edgeHit.edge} " +
                                            "oldDurUs=${edgeHit.clip.durationUs} newDurUs=${commitEnd - commitStart} " +
                                            "overlap=${currentOverlapCountProvider()} undoDelta=$undoDelta",
                                    )
                                }
                            }
                            return@awaitEachGesture
                        }
                        // State 2 — clip body: tap-select vs 250ms long-press move vs scroll.
                        val hit =
                            hitTestClip(
                                x = down.position.x,
                                y = down.position.y,
                                project = currentProject,
                                widthPx = currentWidthPx,
                                rulerPx = currentRulerPx,
                                trackPx = currentTrackPx,
                                durationUs = currentDurationUs,
                            )
                        if (hit != null) {
                            val holdOutcome =
                                withTimeoutOrNull(CLIP_MOVE_HOLD_MS) {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        if (event.changes.count { it.pressed } >= 2) {
                                            return@withTimeoutOrNull ClipHoldOutcome.ABORT
                                        }
                                        val change =
                                            event.changes.firstOrNull { it.id == down.id }
                                                ?: return@withTimeoutOrNull ClipHoldOutcome.ABORT
                                        if (!change.pressed) {
                                            val isTap =
                                                !change.isConsumed &&
                                                    (change.position - down.position).getDistance() <= slopPx
                                            return@withTimeoutOrNull if (isTap) {
                                                change.consume()
                                                ClipHoldOutcome.TAP
                                            } else {
                                                ClipHoldOutcome.ABORT
                                            }
                                        }
                                        if ((change.position - down.position).getDistance() > slopPx) {
                                            return@withTimeoutOrNull ClipHoldOutcome.ABORT
                                        }
                                    }
                                }
                            when (holdOutcome) {
                                ClipHoldOutcome.TAP -> {
                                    currentOnSelectClip(if (hit.id == currentSelectedClipId) null else hit.id)
                                    return@awaitEachGesture
                                }

                                ClipHoldOutcome.ABORT -> {
                                    return@awaitEachGesture
                                }

                                null -> {
                                    Unit
                                }
                            }
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            val recompAtDragStart = sampleRecompTotal()
                            val undoBefore = currentUndoStackDepthProvider()
                            val origStartUs = hit.startUs
                            val moveDownCanvasX = down.position.x
                            var lastViewportX = down.position.x - horizontalScrollState.value
                            var lastPointerY = down.position.y
                            var edgeAutoScrollDir = 0
                            var edgeAutoScrollSpeedPxPerSec = 0f
                            var verticalAutoScrollDir = 0
                            var verticalAutoScrollSpeedPxPerSec = 0f
                            var finalStartUs = origStartUs
                            val draggedTrackId =
                                currentProject.tracks
                                    .firstOrNull { track -> track.clips.any { it.id == hit.id } }
                                    ?.trackId
                            var finalTargetTrackId = draggedTrackId
                            dragPreviewState.value =
                                TimelineDragPreview.Move(
                                    clipId = hit.id,
                                    startUs = origStartUs,
                                    durationUs = hit.durationUs,
                                )

                            fun applyMoveOffset(totalDx: Float) {
                                val rawStart =
                                    (origStartUs + deltaPxToUs(totalDx, currentPxPerSecond, density.density))
                                        .coerceAtLeast(0L)
                                val targets =
                                    snapTargetsUs(
                                        project = currentProject,
                                        playheadUs = currentPlayheadUsProvider(),
                                        markers = currentMarkers,
                                        excludeClipId = hit.id,
                                    )
                                val snappedStart = snapClipCandidate(rawStart, targets)
                                activeSnapUsState.value =
                                    if (snappedStart != rawStart) snappedStart else null
                                val draggedTrack =
                                    currentProject.tracks.firstOrNull { track ->
                                        track.clips.any { it.id == hit.id }
                                    }
                                val hoveredTrackId =
                                    resolveTrackAtY(
                                        y = lastPointerY,
                                        project = currentProject,
                                        rulerPx = currentRulerPx,
                                        trackPx = currentTrackPx,
                                    )?.takeIf { track ->
                                        draggedTrack != null &&
                                            track.type == draggedTrack.type &&
                                            track.trackId != draggedTrack.trackId
                                    }?.trackId
                                val bounds =
                                    if (hoveredTrackId != null) {
                                        currentPreviewMoveToTrackBounds
                                            ?.invoke(hit.id, hoveredTrackId, snappedStart)
                                            ?: currentPreviewMoveBounds(hit.id, snappedStart)
                                    } else {
                                        currentPreviewMoveBounds(hit.id, snappedStart)
                                    }
                                val previewStart = bounds?.startUs ?: snappedStart
                                finalStartUs = previewStart
                                val resolvedTrackId = bounds?.targetTrackId ?: draggedTrack?.trackId
                                finalTargetTrackId = resolvedTrackId
                                dragPreviewState.value =
                                    TimelineDragPreview.Move(
                                        clipId = hit.id,
                                        startUs = previewStart,
                                        durationUs = hit.durationUs,
                                        peerOverrides = bounds?.peerOverrides ?: emptyMap(),
                                        targetTrackId = resolvedTrackId,
                                    )
                            }

                            val autoScrollJob =
                                dragCoroutineScope.launch {
                                    var lastFrameNanos = 0L
                                    while (isActive) {
                                        val frameNanos = withFrameNanos { it }
                                        val dtSec =
                                            if (lastFrameNanos == 0L) {
                                                0f
                                            } else {
                                                ((frameNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                                            }
                                        lastFrameNanos = frameNanos
                                        val dir = edgeAutoScrollDir
                                        val speed = edgeAutoScrollSpeedPxPerSec
                                        val vDir = verticalAutoScrollDir
                                        val vSpeed = verticalAutoScrollSpeedPxPerSec
                                        var scrolled = false
                                        if (dir != 0 && speed > 0f && dtSec > 0f) {
                                            val beforeScroll = horizontalScrollState.value
                                            horizontalScrollState.dispatchRawDelta(dir * speed * dtSec)
                                            if (horizontalScrollState.value != beforeScroll) scrolled = true
                                        }
                                        if (vDir != 0 && vSpeed > 0f && dtSec > 0f) {
                                            val beforeVScroll = trackVerticalScrollState.value
                                            trackVerticalScrollState.dispatchRawDelta(vDir * vSpeed * dtSec)
                                            if (trackVerticalScrollState.value != beforeVScroll) scrolled = true
                                        }
                                        if (scrolled) {
                                            applyMoveOffset(
                                                (lastViewportX + horizontalScrollState.value) - moveDownCanvasX,
                                            )
                                        }
                                    }
                                }
                            val startGeneration = currentDragProjectGeneration
                            var aborted = false
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    if (currentDragProjectGeneration != startGeneration ||
                                        currentProject.tracks.none { track ->
                                            track.clips.any { it.id == hit.id }
                                        }
                                    ) {
                                        aborted = true
                                        dragPreviewState.value = null
                                        activeSnapUsState.value = null
                                        break
                                    }
                                    if (event.changes.count { it.pressed } >= 2) break
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed || change.isConsumed) break
                                    change.consume()
                                    lastPointerY = change.position.y
                                    val vpWidth = currentViewportWidthPxProvider()
                                    lastViewportX = change.position.x - horizontalScrollState.value
                                    if (vpWidth > 0f) {
                                        val edgeBand = vpWidth * 0.10f
                                        val maxSpeedPxPerSec = with(density) { 480.dp.toPx() }
                                        when {
                                            lastViewportX < edgeBand -> {
                                                edgeAutoScrollDir = -1
                                                edgeAutoScrollSpeedPxPerSec =
                                                    maxSpeedPxPerSec *
                                                    ((edgeBand - lastViewportX) / edgeBand).coerceIn(0f, 1f)
                                            }

                                            lastViewportX > vpWidth - edgeBand -> {
                                                edgeAutoScrollDir = 1
                                                edgeAutoScrollSpeedPxPerSec =
                                                    maxSpeedPxPerSec *
                                                    ((lastViewportX - (vpWidth - edgeBand)) / edgeBand)
                                                        .coerceIn(0f, 1f)
                                            }

                                            else -> {
                                                edgeAutoScrollDir = 0
                                                edgeAutoScrollSpeedPxPerSec = 0f
                                            }
                                        }
                                    } else {
                                        edgeAutoScrollDir = 0
                                        edgeAutoScrollSpeedPxPerSec = 0f
                                    }
                                    val vpHeight = currentViewportHeightPxProvider()
                                    val lastViewportY = change.position.y - trackVerticalScrollState.value
                                    if (vpHeight > 0f) {
                                        val edgeBandV = with(density) { 24.dp.toPx() }
                                        val maxSpeedV = with(density) { 480.dp.toPx() }
                                        when {
                                            lastViewportY < edgeBandV -> {
                                                verticalAutoScrollDir = -1
                                                verticalAutoScrollSpeedPxPerSec =
                                                    maxSpeedV *
                                                    ((edgeBandV - lastViewportY) / edgeBandV).coerceIn(0f, 1f)
                                            }

                                            lastViewportY > vpHeight - edgeBandV -> {
                                                verticalAutoScrollDir = 1
                                                verticalAutoScrollSpeedPxPerSec =
                                                    maxSpeedV *
                                                    ((lastViewportY - (vpHeight - edgeBandV)) / edgeBandV)
                                                        .coerceIn(0f, 1f)
                                            }

                                            else -> {
                                                verticalAutoScrollDir = 0
                                                verticalAutoScrollSpeedPxPerSec = 0f
                                            }
                                        }
                                    } else {
                                        verticalAutoScrollDir = 0
                                        verticalAutoScrollSpeedPxPerSec = 0f
                                    }
                                    applyMoveOffset((lastViewportX + horizontalScrollState.value) - moveDownCanvasX)
                                }
                            } finally {
                                autoScrollJob.cancel()
                                val recompDuringDrag = sampleRecompTotal() - recompAtDragStart
                                val commitStart = finalStartUs
                                val commitTargetTrackId = finalTargetTrackId
                                val movedCrossTrack =
                                    commitTargetTrackId != null && commitTargetTrackId != draggedTrackId
                                dragPreviewState.value = null
                                activeSnapUsState.value = null
                                if (!aborted && currentSelectedClipId != hit.id) {
                                    currentOnSelectClip(hit.id)
                                }
                                if (!aborted && (commitStart != origStartUs || movedCrossTrack)) {
                                    android.util.Log.d(
                                        "KinetixDragMetric",
                                        "gesture=clip_move clipId=${hit.id} recompDuringDrag=$recompDuringDrag",
                                    )
                                    if (commitTargetTrackId != null && commitTargetTrackId != draggedTrackId) {
                                        currentOnMoveToTrackCommit?.invoke(hit.id, commitTargetTrackId, commitStart)
                                    } else {
                                        currentOnMoveCommit(hit.id, commitStart)
                                    }
                                    val undoDelta = currentUndoStackDepthProvider() - undoBefore
                                    currentOnDragMetric?.invoke("clip_move", recompDuringDrag, undoDelta)
                                    android.util.Log.d(
                                        "KinetixTimeline",
                                        "gesture=clip_move clipId=${hit.id} oldStartUs=$origStartUs " +
                                            "newStartUs=$commitStart playheadUs=${currentPlayheadUsProvider()} " +
                                            "scrollPx=${currentScrollPxProvider().toInt()} " +
                                            "targetTrackId=${commitTargetTrackId ?: draggedTrackId} " +
                                            "overlap=${currentOverlapCountProvider()} undoDelta=$undoDelta",
                                    )
                                }
                            }
                            return@awaitEachGesture
                        }
                        // State 3 — empty area / marker tap vs scroll.
                        var maxPointers = 1
                        while (true) {
                            val event = awaitPointerEvent()
                            maxPointers = maxOf(maxPointers, event.changes.count { it.pressed })
                            if (event.changes.count { it.pressed } >= 2) return@awaitEachGesture
                            val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                            if (!change.pressed) {
                                val disp = (change.position - down.position).getDistance()
                                if (!change.isConsumed && maxPointers == 1 && disp <= slopPx) {
                                    val marker =
                                        hitTestMarker(
                                            x = down.position.x,
                                            y = down.position.y,
                                            markers = currentMarkers,
                                            widthPx = currentWidthPx,
                                            rulerPx = currentRulerPx,
                                            durationUs = currentDurationUs,
                                            hitPx = markerHitPx,
                                        )
                                    if (marker != null) {
                                        change.consume()
                                        currentOnPlayheadChange(marker.ptsUs)
                                    } else {
                                        if (currentSelectedClipId != null) currentOnSelectClip(null)
                                        val candidateUs = xToUs(down.position.x, currentWidthPx, currentDurationUs)
                                        currentOnPlayheadChange(snapBeatCandidate(candidateUs))
                                    }
                                }
                                return@awaitEachGesture
                            }
                            if ((change.position - down.position).getDistance() > slopPx) {
                                return@awaitEachGesture
                            }
                        }
                    }
                },
    ) {
        // Draw-phase revision read: async filmstrip batch arrivals invalidate draw only
        // (KinetixRecomp == 0), never this layer's composition.
        @Suppress("UNUSED_VARIABLE")
        val filmstripRevision = filmstripRevisionProvider()
        if (rulerPx > 0f) {
            drawRect(colors.surfaceElevated, size = Size(size.width, rulerPx))
        }
        val seconds = (durationUs / 1_000_000L).toInt().coerceAtLeast(0)
        // TASK-009A §3.3: keep the "0s" label clear of the playhead cap.
        val zeroTickOffsetPx = RULER_ZERO_CLEARANCE_DP.toPx()
        for (second in 0..seconds) {
            val x = usToX(second * 1_000_000L, widthPx, durationUs)
            drawLine(colors.dividerHairline, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
            if (rulerPx > 0f && second % 5 == 0) {
                rulerTickLayouts[second]?.let {
                    drawText(it, topLeft = Offset(if (second == 0) x + zeroTickOffsetPx else x + 3f, 4f))
                }
            }
        }
        project.tracks.forEachIndexed { index, track ->
            val top = rulerPx + index * trackPx
            drawRect(
                color = if (index % 2 == 0) colors.surfaceElevated else colors.surfaceChrome,
                topLeft = Offset(0f, top),
                size = Size(size.width, trackPx),
            )
            val scrollPx = currentScrollPxProvider()
            val vpPx = currentViewportWidthPxProvider().coerceAtLeast(1f)
            val visibleStartUs =
                if (widthPx > 0f) (scrollPx / widthPx * durationUs).toLong() else 0L
            val visibleEndUs =
                if (widthPx > 0f) {
                    ((scrollPx + vpPx) / widthPx * durationUs).toLong()
                } else {
                    durationUs
                }
            val dragPreview = dragPreviewState.value
            track.clips
                .filter { clip ->
                    val effStart =
                        when {
                            dragPreview != null && dragPreview.clipId == clip.id -> {
                                dragPreview.startUs
                            }

                            dragPreview?.peerOverrides?.containsKey(clip.id) == true -> {
                                dragPreview.peerOverrides.getValue(clip.id).first
                            }

                            else -> {
                                clip.startUs
                            }
                        }
                    val effEnd =
                        when {
                            dragPreview != null && dragPreview.clipId == clip.id -> {
                                dragPreview.endUs
                            }

                            dragPreview?.peerOverrides?.containsKey(clip.id) == true -> {
                                dragPreview.peerOverrides.getValue(clip.id).second
                            }

                            else -> {
                                clip.startUs + clip.durationUs
                            }
                        }
                    effEnd >= visibleStartUs && effStart <= visibleEndUs
                }.forEach { clip ->
                    val effStartUs =
                        when {
                            dragPreview != null && dragPreview.clipId == clip.id -> {
                                dragPreview.startUs
                            }

                            dragPreview?.peerOverrides?.containsKey(clip.id) == true -> {
                                dragPreview.peerOverrides.getValue(clip.id).first
                            }

                            else -> {
                                clip.startUs
                            }
                        }
                    val effEndUs =
                        when {
                            dragPreview != null && dragPreview.clipId == clip.id -> {
                                dragPreview.endUs
                            }

                            dragPreview?.peerOverrides?.containsKey(clip.id) == true -> {
                                dragPreview.peerOverrides.getValue(clip.id).second
                            }

                            else -> {
                                clip.startUs + clip.durationUs
                            }
                        }
                    val left = (effStartUs.toFloat() / durationUs.toFloat()) * widthPx
                    val right = (effEndUs.toFloat() / durationUs.toFloat()) * widthPx
                    val rectTop = top + 4f
                    val rectBottom = top + trackPx - 4f
                    val clipW = (right - left - 2f).coerceAtLeast(2f)
                    val clipH = (rectBottom - rectTop).coerceAtLeast(1f)
                    val clipToneColor = clip.tone.colorFor(colors)
                    val crossTrackMove =
                        dragPreview is TimelineDragPreview.Move &&
                            dragPreview.clipId == clip.id &&
                            dragPreview.targetTrackId != null &&
                            dragPreview.targetTrackId != track.trackId
                    if (crossTrackMove) {
                        // Source-row placeholder only (alpha 0.25); the active ghost is
                        // drawn in the post-loop pass above the destination background.
                        drawRoundRect(
                            color = clipToneColor.copy(alpha = 0.25f),
                            topLeft = Offset(left + 1f, rectTop),
                            size = Size(clipW, clipH),
                            cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                        )
                        return@forEach
                    }
                    drawRoundRect(
                        color = clipToneColor,
                        topLeft = Offset(left + 1f, rectTop),
                        size = Size(clipW, clipH),
                        cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                    )
                    // 2.dp bright top accent stripe
                    drawRoundRect(
                        color =
                            clipToneColor.copy(alpha = 1f).let {
                                Color(
                                    minOf(1f, it.red + 0.25f),
                                    minOf(
                                        1f,
                                        it.green + 0.25f,
                                    ),
                                    minOf(1f, it.blue + 0.25f),
                                    0.95f,
                                )
                            },
                        topLeft = Offset(left + 2f, rectTop + 1f),
                        size = Size((clipW - 2f).coerceAtLeast(1f), 2.dp.toPx()),
                        cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                    )
                    // TASK-012C filmstrip: source path + cache tiles resolved strictly in draw
                    // phase, clipped to a 10.dp rounded clip and finished with a luminance scrim.
                    val filmstripSourcePath = clipSourcePaths[clip.id]
                    val filmstrip = filmstripCache
                    if (filmstrip != null && filmstripSourcePath != null) {
                        val tileWidthPx =
                            (clipH * FilmstripLruCache.TILE_WIDTH_PX / FilmstripLruCache.TILE_HEIGHT_PX)
                                .coerceAtLeast(1f)
                        filmstripClipPath.reset()
                        filmstripClipPath.addRoundRect(
                            RoundRect(
                                left = left + 1f,
                                top = rectTop,
                                right = left + 1f + clipW,
                                bottom = rectBottom,
                                radiusX = StudioShapeTokens.radiusMd.toPx(),
                                radiusY = StudioShapeTokens.radiusMd.toPx(),
                            ),
                        )
                        clipPath(filmstripClipPath) {
                            var tileX = left + 1f
                            var bucketIndex = 0
                            while (tileX < left + 1f + clipW) {
                                val frame =
                                    filmstrip.get(
                                        filmstripSourcePath,
                                        bucketIndex % TIMELINE_FILMSTRIP_BUCKETS,
                                    )
                                if (frame != null) {
                                    drawImage(
                                        image = frame,
                                        srcOffset = IntOffset.Zero,
                                        srcSize = IntSize(frame.width, frame.height),
                                        dstOffset = IntOffset(tileX.toInt(), rectTop.toInt()),
                                        dstSize =
                                            IntSize(
                                                tileWidthPx.toInt().coerceAtLeast(1),
                                                clipH.toInt().coerceAtLeast(1),
                                            ),
                                    )
                                }
                                tileX += tileWidthPx
                                bucketIndex++
                            }
                        }
                        drawRect(
                            brush = filmstripScrim,
                            topLeft = Offset(left + 1f, rectTop),
                            size = Size(clipW, clipH),
                        )
                    }
                    val thumb = thumbnails[clip.id]
                    if (thumb != null) {
                        val thumbWidth =
                            (clipH * thumb.width / thumb.height)
                                .coerceAtMost(clipW)
                                .coerceAtLeast(1f)
                        drawImage(
                            image = thumb,
                            srcOffset = IntOffset.Zero,
                            srcSize = IntSize(thumb.width, thumb.height),
                            dstOffset = IntOffset((left + 1f).toInt(), rectTop.toInt()),
                            dstSize = IntSize(thumbWidth.toInt(), clipH.toInt()),
                            alpha = 0.45f,
                        )
                    }
                    val fullWave = waveforms[clip.id]
                    if (fullWave != null) {
                        // [sourceInUs, sourceOutUs]-sliced peaks for both video + audio clips.
                        val wave =
                            com.kinetix3d.media.WaveformSliceMath.slicePeaks(
                                fullPeaks = fullWave,
                                assetDurationUs = clip.assetDurationUs,
                                sourceInUs = clip.sourceInUs,
                                sourceOutUs = clip.sourceOutUs,
                            )
                        if (wave.isNotEmpty()) {
                            val isVideoClip = clip.isVideo
                            val bandTop = if (isVideoClip) rectTop + (rectBottom - rectTop) * 0.65f else rectTop
                            val centerY = (bandTop + rectBottom) / 2f
                            val maxHeight = (rectBottom - bandTop) * (if (isVideoClip) 0.8f else 0.8f)
                            val alpha = if (isVideoClip) 0.38f else 0.75f
                            val step = (right - left - 2f) / wave.size
                            wave.forEachIndexed { index, peak ->
                                val x = left + 1f + index * step
                                val half = (peak * maxHeight / 2f).coerceAtLeast(0.5f)
                                drawLine(
                                    color = colors.accentPrimary.copy(alpha = 0.80f * alpha),
                                    start = Offset(x, centerY - half),
                                    end = Offset(x, centerY + half),
                                    strokeWidth = 1.5f,
                                )
                            }
                        }
                    }
                    val isActiveMove =
                        dragPreview is TimelineDragPreview.Move && dragPreview.clipId == clip.id
                    if (clip.id == selectedClipId || isActiveMove) {
                        // TASK-012C selected-clip ring + trim grips (cta tokens, >= 17.4:1).
                        drawRoundRect(
                            color = if (isActiveMove) colors.semanticWarn else colors.ctaBackground,
                            topLeft = Offset(left + 1f, rectTop),
                            size = Size(clipW, clipH),
                            cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                            style = Stroke(width = 1.8.dp.toPx()),
                        )
                        val gripZone = computeTrimGripHitZone(clipW.toDp())
                        if (gripZone.enabled) {
                            val gripWidth = 9.dp.toPx()
                            val gripHeight = (clipH - 8.dp.toPx()).coerceAtLeast(4f)
                            val gripTop = rectTop + 4.dp.toPx()
                            val gripRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                            drawRoundRect(
                                color = colors.ctaBackground,
                                topLeft = Offset(left + 1f, gripTop),
                                size = Size(gripWidth, gripHeight),
                                cornerRadius = gripRadius,
                            )
                            drawRoundRect(
                                color = colors.ctaBackground,
                                topLeft = Offset(right - 1f - gripWidth, gripTop),
                                size = Size(gripWidth, gripHeight),
                                cornerRadius = gripRadius,
                            )
                            val tickInset = 3.dp.toPx()
                            val tickTop = gripTop + 3.dp.toPx()
                            val tickBottom = gripTop + gripHeight - 3.dp.toPx()
                            drawLine(
                                color = colors.ctaInk,
                                start = Offset(left + 1f + tickInset, tickTop),
                                end = Offset(left + 1f + tickInset, tickBottom),
                                strokeWidth = 1.5.dp.toPx(),
                            )
                            drawLine(
                                color = colors.ctaInk,
                                start = Offset(right - 1f - tickInset, tickTop),
                                end = Offset(right - 1f - tickInset, tickBottom),
                                strokeWidth = 1.5.dp.toPx(),
                            )
                        }
                    }
                    clipLabelLayouts[clip.id]?.let {
                        drawText(it, topLeft = Offset(left + 8f, rectTop + 6f))
                    }
                    var badgeRight = (right - 3f).coerceAtMost(left + clipW)
                    val badgeH = 12.dp.toPx()
                    val badgeTop = rectTop + 4f
                    if (clip.isFreezeFrame) {
                        val w = frzBadgeLayout.size.width + 6f
                        drawRoundRect(
                            color = colors.trackFx,
                            topLeft = Offset(badgeRight - w, badgeTop),
                            size = Size(w, badgeH),
                            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                        )
                        drawText(
                            frzBadgeLayout,
                            topLeft =
                                Offset(
                                    badgeRight - w + 3f,
                                    badgeTop + (badgeH - frzBadgeLayout.size.height) / 2f,
                                ),
                        )
                        badgeRight -= w + 4f
                    }
                    if (clip.reversed) {
                        val w = revBadgeLayout.size.width + 6f
                        drawRoundRect(
                            color = colors.track3d,
                            topLeft = Offset(badgeRight - w, badgeTop),
                            size = Size(w, badgeH),
                            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                        )
                        drawText(
                            revBadgeLayout,
                            topLeft =
                                Offset(
                                    badgeRight - w + 3f,
                                    badgeTop + (badgeH - revBadgeLayout.size.height) / 2f,
                                ),
                        )
                    }
                }
        }
        // Post-loop cross-track ghost: drawn AFTER every track background so
        // downward drags (V2 -> V1) stay visible on top of the target row.
        val postDragPreview = dragPreviewState.value
        if (postDragPreview is TimelineDragPreview.Move && postDragPreview.targetTrackId != null) {
            val targetTrackIndex = project.tracks.indexOfFirst { it.trackId == postDragPreview.targetTrackId }
            val sourceTrackIndex =
                project.tracks.indexOfFirst { track -> track.clips.any { it.id == postDragPreview.clipId } }
            if (targetTrackIndex >= 0 && targetTrackIndex != sourceTrackIndex) {
                val ghostTop = rulerPx + targetTrackIndex * trackPx
                val ghostLeft = usToX(postDragPreview.startUs, widthPx, durationUs)
                val ghostRight = usToX(postDragPreview.endUs, widthPx, durationUs)
                val ghostClipW = (ghostRight - ghostLeft - 2f).coerceAtLeast(2f)
                val ghostRectTop = ghostTop + 4f
                val ghostRectBottom = ghostTop + trackPx - 4f
                val ghostClipH = (ghostRectBottom - ghostRectTop).coerceAtLeast(1f)
                val ghostClip =
                    project.tracks
                        .getOrNull(sourceTrackIndex)
                        ?.clips
                        ?.firstOrNull { it.id == postDragPreview.clipId }
                val ghostColor = (ghostClip?.tone ?: TimelineTrackTone.VIDEO).colorFor(colors)
                drawRoundRect(
                    color = ghostColor.copy(alpha = 0.55f),
                    topLeft = Offset(ghostLeft + 1f, ghostRectTop),
                    size = Size(ghostClipW, ghostClipH),
                    cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                )
                drawRoundRect(
                    color = colors.semanticWarn,
                    topLeft = Offset(ghostLeft + 1f, ghostRectTop),
                    size = Size(ghostClipW, ghostClipH),
                    cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                    style = Stroke(width = 1.8.dp.toPx()),
                )
            }
        }
        if (rulerPx > 0f) {
            markers.forEach { marker ->
                val x = (marker.ptsUs.toFloat() / durationUs.toFloat()) * widthPx
                drawLine(colors.semanticWarn, Offset(x, 0f), Offset(x, rulerPx), strokeWidth = 1.5f)
                val d = 4.dp.toPx()
                markerPath.reset()
                markerPath.moveTo(x, 0f)
                markerPath.lineTo(x + d, d)
                markerPath.lineTo(x, d * 2f)
                markerPath.lineTo(x - d, d)
                markerPath.close()
                drawPath(markerPath, color = colors.semanticWarn)
            }
        }
        if (outPointUs > inPointUs) {
            val inX = (inPointUs.toFloat() / durationUs.toFloat()) * widthPx
            val outX = (outPointUs.toFloat() / durationUs.toFloat()) * widthPx
            drawRect(
                color = colors.accentPrimary.copy(alpha = 0.12f),
                topLeft = Offset(inX, 0f),
                size = Size((outX - inX).coerceAtLeast(1f), size.height),
            )
            drawLine(colors.accentPrimary, Offset(inX, 0f), Offset(inX, size.height), strokeWidth = 2f)
            drawLine(colors.accentPrimary, Offset(outX, 0f), Offset(outX, size.height), strokeWidth = 2f)
        }
        val snapUsVal = activeSnapUsState.value
        if (snapUsVal != null) {
            val snapX = usToX(snapUsVal, widthPx, durationUs)
            drawLine(
                color = colors.accentPrimary,
                start = Offset(snapX, 0f),
                end = Offset(snapX, size.height),
                strokeWidth = 2.dp.toPx(),
            )
        }
        emptyCueLayout?.let { layout ->
            // TASK-008E §2.3: centered in the CURRENT viewport, never blocking input.
            val viewportCenterX =
                currentScrollPxProvider() + currentViewportWidthPxProvider().coerceAtLeast(1f) / 2f
            val centerY = trackPx * project.tracks.size / 2f
            drawText(
                layout,
                topLeft =
                    Offset(
                        (viewportCenterX - layout.size.width / 2f).coerceAtLeast(4f),
                        (centerY - layout.size.height / 2f).coerceAtLeast(0f),
                    ),
            )
        }
    }
}

private const val TRIM_STEP_US = 500_000L
private const val SNAP_DP = 10f

/** TASK-012C: evenly spaced filmstrip buckets produced by MediaImportCoordinator (<= 6 frames). */
private const val TIMELINE_FILMSTRIP_BUCKETS = 6

/** TASK-012C: narrow-clip trim-grip arbitration result (inward/outward hit extents). */
internal data class TrimGripHitZone(
    val enabled: Boolean,
    val inwardDp: Dp,
    val outwardDp: Dp,
)

/**
 * TASK-012C narrow-clip arbitration: clips under 72.dp hide trim grips, clips at or above
 * 120.dp keep a symmetric 24.dp/24.dp zone, and in between the zone trades outward reach
 * for inward reach while keeping the 48.dp total constant.
 */
internal fun computeTrimGripHitZone(clipWidthDp: Dp): TrimGripHitZone {
    if (clipWidthDp < 72.dp) return TrimGripHitZone(enabled = false, inwardDp = 0.dp, outwardDp = 0.dp)
    if (clipWidthDp >= 120.dp) return TrimGripHitZone(enabled = true, inwardDp = 24.dp, outwardDp = 24.dp)
    val inward = ((clipWidthDp - 48.dp) / 2f).coerceIn(0.dp, 24.dp)
    val outward = 48.dp - inward
    return TrimGripHitZone(enabled = true, inwardDp = inward, outwardDp = outward)
}

// TASK-009A §3.3: keep the sticky/static ruler "0s" label clear of the playhead cap.
private val PLAYHEAD_CAP_HALF_WIDTH_DP = 6.dp
private val RULER_ZERO_CLEARANCE_DP = PLAYHEAD_CAP_HALF_WIDTH_DP + 4.dp

/**
 * TASK-008E §3.2.4: scrollable canvas extent = timeline width + trailing
 * overscroll of max(viewport * 0.5, 240.dp). xToUs/usToX remain strictly
 * mapped to the timeline width so playhead and clip math stay exact.
 */
internal fun computeTimelineCanvasWidthDp(
    timelineWidthDp: Float,
    viewportWidthDp: Float,
): Float = timelineWidthDp + maxOf(viewportWidthDp * 0.5f, 240f)

/** Quantizes playhead to 10 Hz (100 ms) during playback, preserving 1 ms precision when paused/scrubbing. */
internal fun quantizeTimecodeUs(
    ptsUs: Long,
    isPlaying: Boolean,
): Long {
    val clamped = ptsUs.coerceAtLeast(0L)
    return if (isPlaying) (clamped / 100_000L) * 100_000L else (clamped / 1_000L) * 1_000L
}

@Composable
private fun TimecodeBadge(
    playheadUsProvider: () -> Long,
    isPlaying: Boolean = false,
    compactChrome: Boolean = false,
    narrowPortrait: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    val currentProvider by rememberUpdatedState(playheadUsProvider)
    val quantizedUs by remember(isPlaying) {
        derivedStateOf { quantizeTimecodeUs(currentProvider(), isPlaying) }
    }
    Box(
        modifier =
            modifier
                .semantics(mergeDescendants = true) {}
                .testTag("timeline_timecode_badge")
                .background(colors.surfaceElevated, RoundedCornerShape(6.dp))
                .padding(
                    horizontal = if (compactChrome || narrowPortrait) 6.dp else 10.dp,
                    vertical =
                        if (compactChrome) {
                            2.dp
                        } else if (narrowPortrait) {
                            3.dp
                        } else {
                            5.dp
                        },
                ),
    ) {
        Text(
            text = formatTime(quantizedUs),
            style = studioTimecodeStyle(),
            color = colors.accentPrimary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
    }
}

@Composable
private fun TimelinePlayheadOverlay(
    playheadUsProvider: () -> Long,
    durationUs: Long,
    timelineWidthPx: Float,
    scrollPxProvider: () -> Float,
    drawCap: Boolean = true,
    maxHeightPx: Float? = null,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    // TASK-008C §0A.2: RenderThread-only playhead. The needle + optional scrubber
    // cap are recorded ONCE inside drawWithCache (Path allocation strictly at cache
    // time, never per frame); movement happens purely in graphicsLayer, whose
    // lambda reads snapshot state on the RenderThread without recomposition.
    Spacer(
        modifier =
            modifier
                .width(12.dp)
                .graphicsLayer {
                    // GraphicsLayerScope implements Density: resolve 6.dp here,
                    // never against an unresolved outer density.
                    val halfOverlayPx = 6.dp.toPx()
                    val px =
                        (playheadUsProvider().toFloat() / durationUs.coerceAtLeast(1L)) * timelineWidthPx -
                            scrollPxProvider()
                    translationX = px - halfOverlayPx
                }.drawWithCache {
                    val centerX = size.width / 2f
                    val needleEndY = (maxHeightPx ?: size.height).coerceAtMost(size.height)
                    val strokePx = 1.5.dp.toPx()
                    val capPath =
                        if (drawCap) {
                            val capW = 10.dp.toPx()
                            val capH = 12.dp.toPx()
                            Path().apply {
                                moveTo(centerX - capW / 2f, 0f)
                                lineTo(centerX + capW / 2f, 0f)
                                lineTo(centerX + capW / 2f, capH * 0.65f)
                                lineTo(centerX, capH)
                                lineTo(centerX - capW / 2f, capH * 0.65f)
                                close()
                            }
                        } else {
                            null
                        }
                    onDrawBehind {
                        drawLine(
                            colors.accentPrimary,
                            Offset(centerX, 0f),
                            Offset(centerX, needleEndY),
                            strokeWidth = strokePx,
                        )
                        capPath?.let { drawPath(it, color = colors.accentPrimary) }
                    }
                },
    )
}

private fun formatTime(us: Long): String {
    val totalMs = (us / 1_000L).coerceAtLeast(0L)
    val minutes = totalMs / 60_000L
    val seconds = (totalMs / 1_000L) % 60L
    val millis = totalMs % 1_000L
    return String.format(Locale.US, "%02d:%02d.%03d", minutes, seconds, millis)
}

/** Signed trim-delta badge: explicit `+`/`-` prefix over the absolute timecode. */
internal fun formatTrimDeltaBadge(deltaMs: Long): String {
    val sign = if (deltaMs >= 0L) "+" else "-"
    return sign + formatTime(abs(deltaMs) * 1000L)
}
