/*
 * Kinetix3D Studio — ui-studio
 * TASK-013C D-10/D-12/D-14: thin Timeline orchestrator. The unified OLED
 * transport, adaptive ruler, track rail, clip canvas and bottom-pinned
 * contextual bar live in com.kinetix3d.ui.timeline; this file owns the shared
 * project UI models, live pinch state and the responsive pane composition.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.AudioClipPayload
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.PolygonClipPayload
import com.kinetix3d.model.PreCompClipPayload
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.TextClipPayload
import com.kinetix3d.model.TimeRemapSpec
import com.kinetix3d.model.TimelineMarker
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.model.VideoClipPayload
import com.kinetix3d.ui.state.FilmstripLruCache
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.LocalLargeTouchTargets
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioThemePalette
import com.kinetix3d.ui.theme.studioTouchTarget
import com.kinetix3d.ui.timeline.TimelineClipCanvas
import com.kinetix3d.ui.timeline.TimelineContextualBar
import com.kinetix3d.ui.timeline.TimelineEmptyStateOverlay
import com.kinetix3d.ui.timeline.TimelineRulerAndPlayhead
import com.kinetix3d.ui.timeline.TimelineTrackHeaderRail
import com.kinetix3d.ui.timeline.TimelineTrackRailCornerCell
import com.kinetix3d.ui.timeline.TimelineTransportBar
import com.kinetix3d.ui.timeline.effectiveRulerBandHeight
import kotlin.math.abs

private val ClipColors =
    listOf(
        Color(0xFF4F7FA8),
        Color(0xFF7A6FA8),
        Color(0xFF4F8F7A),
        Color(0xFFA87F4F),
        Color(0xFFA84F6F),
        Color(0xFF5E9EFF),
    )

private const val TIMELINE_FILMSTRIP_BUCKETS = 6
private const val TRIM_STEP_US = 500_000L

enum class TimelineTrackTone { VIDEO, AUDIO, FX, STAGE_3D }

fun timelineTrackToneFor(type: TrackType): TimelineTrackTone =
    when (type) {
        TrackType.VIDEO -> TimelineTrackTone.VIDEO
        TrackType.AUDIO -> TimelineTrackTone.AUDIO
        TrackType.FOLDER -> TimelineTrackTone.FX
    }

fun TimelineTrackTone.colorFor(colors: StudioThemePalette): Color =
    when (this) {
        TimelineTrackTone.VIDEO -> colors.trackVideo
        TimelineTrackTone.AUDIO -> colors.trackAudio
        TimelineTrackTone.FX -> colors.trackFx
        TimelineTrackTone.STAGE_3D -> colors.track3d
    }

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
    /** Aggregated Transform + FX + Audio + Speed keyframe times (clip-local). */
    val keyframeOffsetsUs: List<Long> = emptyList(),
    val isLinkedAudioVideo: Boolean = false,
    val speedBadge: String? = null,
    val isAudioMuted: Boolean = false,
)

data class TimelineTrackUi(
    val name: String,
    val type: String,
    val clips: List<TimelineClipUi>,
    val trackId: String = name,
    val isMuted: Boolean = false,
    val isSolo: Boolean = false,
    val isLocked: Boolean = false,
    val isShy: Boolean = false,
)

data class TimelineProjectUi(
    val name: String,
    val durationUs: Long,
    val tracks: List<TimelineTrackUi>,
    val fps: Double = 60.0,
)

/**
 * NLE partition order: VIDEO (and any non-audio) tracks on top, AUDIO tracks
 * below, each partition keeping its model order. demoProjectState()
 * ([V2, V1, A1]) is an identity transform; legacy out-of-order `.kproj` files
 * still render every video lane above every audio lane.
 */
internal fun orderTracksForTimeline(tracks: List<TrackNode>): List<TrackNode> =
    tracks.filter { it.type != TrackType.AUDIO } + tracks.filter { it.type == TrackType.AUDIO }

fun CompositionGraph.toTimelineProjectUi(
    mediaNames: Map<String, String> = emptyMap(),
    mediaNamesAssetDuration: Map<String, Long> = emptyMap(),
): TimelineProjectUi {
    val tracksUi =
        orderTracksForTimeline(tracks).mapIndexed { index, track ->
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
                            keyframeOffsetsUs = clip.collectKeyframeOffsetsUs(),
                            isLinkedAudioVideo = clip.linkGroupId != null,
                            speedBadge = clip.speedBadgeLabel(),
                            isAudioMuted = clip.audio.isMuted,
                        )
                    }
            TimelineTrackUi(
                name = track.trackId,
                type = track.type.name,
                clips = clipsUi,
                trackId = track.trackId,
                isMuted = track.isMuted,
                isSolo = track.isSolo,
                isLocked = track.isLocked,
                isShy = track.isShy,
            )
        }
    return TimelineProjectUi(
        name = name,
        durationUs = durationUs().coerceAtLeast(1_000_000L),
        tracks = tracksUi,
        fps = settings.fps,
    )
}

/** All clip-local keyframe times across Transform, FX, Audio and Speed channels. */
private fun ClipNode.collectKeyframeOffsetsUs(): List<Long> {
    val offsets =
        buildList {
            transform.curves.values.forEach { curve -> curve.keyframes.forEach { add(it.timeUs) } }
            nodeGraph.nodes.values.forEach { node ->
                node.params.values.forEach { channel -> channel.curve?.keyframes?.forEach { add(it.timeUs) } }
            }
            listOfNotNull(audio.volumeCurve, audio.panCurve).forEach { curve ->
                curve.keyframes.forEach { add(it.timeUs) }
            }
            (timeRemap as? TimeRemapSpec.VelocityBezierCurve)?.curve?.keyframes?.forEach { add(it.timeUs) }
        }
    return offsets.filter { it in 0L..durationUs }.distinct().sorted()
}

private fun ClipNode.speedBadgeLabel(): String? =
    when (val remap = timeRemap) {
        is TimeRemapSpec.ConstantRate -> {
            if (abs(remap.rate - 1f) > 0.01f) {
                if (remap.rate % 1f == 0f) "${remap.rate.toInt()}x" else "${remap.rate}x"
            } else {
                null
            }
        }

        is TimeRemapSpec.VelocityBezierCurve -> {
            "RAMP"
        }
    }

private fun refineTimelineTrackTone(
    base: TimelineTrackTone,
    trackIndex: Int,
    clip: ClipNode,
): TimelineTrackTone =
    when {
        base == TimelineTrackTone.AUDIO -> TimelineTrackTone.AUDIO

        clip.payload is AudioClipPayload -> TimelineTrackTone.AUDIO

        base != TimelineTrackTone.VIDEO -> base

        clip.nodeGraph.nodes.values
            .any { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID } -> TimelineTrackTone.STAGE_3D

        trackIndex == 0 -> TimelineTrackTone.VIDEO

        else -> TimelineTrackTone.FX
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
    onExtractAudio: ((String) -> Unit)? = null,
    isExtractingAudio: Boolean = false,
    canExtractAudio: Boolean = true,
    hasExtractedAudioForSelection: Boolean = false,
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
    beatMarkersUs: List<Long> = emptyList(),
    showBeatMarkers: Boolean = true,
    beatSnapEnabled: Boolean = false,
    onOpenTransform: (() -> Unit)? = null,
    onOpenCurve: (() -> Unit)? = null,
    onOpenMask: (() -> Unit)? = null,
    layoutMode: StudioLayoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
    showInlineSelectionBar: Boolean = true,
    onAddTrack: ((TrackType) -> Unit)? = null,
    rippleMode: Boolean = false,
    onToggleRippleMode: (() -> Unit)? = null,
    syncLock: Boolean = false,
    onToggleSyncLock: (() -> Unit)? = null,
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
    overlapCountProvider: () -> Int = { 0 },
    undoStackDepthProvider: () -> Int = { 0 },
    onDragMetric: ((action: String, recompDuringDrag: Int, undoDelta: Int) -> Unit)? = null,
    onToggleTrackMute: (String) -> Unit = {},
    onToggleTrackSolo: (String) -> Unit = {},
    formFactor: StudioFormFactor = StudioFormFactor.STANDARD_PORTRAIT,
    filmstripCache: FilmstripLruCache? = null,
    filmstripRevisionProvider: () -> Int = { 0 },
    clipSourcePaths: Map<String, String> = emptyMap(),
    onDeleteTrack: ((String) -> Unit)? = null,
    onToggleTrackLock: (String) -> Unit = {},
    onToggleTrackShy: (String) -> Unit = {},
    onReorderTrack: (Int, Int) -> Unit = { _, _ -> },
    onToggleClipMute: (String) -> Unit = {},
    onCycleClipSpeed: (String) -> Unit = {},
    loopEnabled: Boolean = false,
    onToggleLoop: (() -> Unit)? = null,
    snapEnabled: Boolean = false,
    onToggleSnap: (() -> Unit)? = null,
    onAddMarker: () -> Unit = {},
    onSplitAll: () -> Unit = {},
    onImportMedia: () -> Unit = {},
    onOpenFx: (() -> Unit)? = null,
    onOpenColor: () -> Unit = {},
    onOpenNodeStudio: () -> Unit = {},
    contextualBarMinTouchTarget: Dp = 44.dp,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    var pxPerSecond by remember { mutableFloatStateOf(72f) }
    var pendingZoomScrollPx by remember { mutableStateOf<Int?>(null) }
    var railCollapsed by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val horizontalScrollState = rememberScrollState()
    val trackVerticalScrollState = rememberScrollState()
    val liveZoomFactorState = remember { mutableFloatStateOf(1f) }
    val liveZoomPivotOffsetPxState = remember { mutableFloatStateOf(0f) }
    val durationUs = project.durationUs.coerceAtLeast(1_000_000L)
    var viewportWidthPx by remember { mutableFloatStateOf(0f) }
    val timelineWidth = ((durationUs / 1_000_000f) * pxPerSecond).dp
    val timelineWidthPx = with(density) { timelineWidth.toPx() }
    val currentTimelineWidthPx by rememberUpdatedState(timelineWidthPx)
    val currentDurationUs by rememberUpdatedState(durationUs)
    val currentPlayheadUsProvider by rememberUpdatedState(playheadUsProvider)
    val currentOnScrubStart by rememberUpdatedState(onScrubStart)
    val currentOnScrubEnd by rememberUpdatedState(onScrubEnd)
    val recompCount = remember { intArrayOf(0) }
    SideEffect {
        recompCount[0]++
        android.util.Log.d("KinetixRecomp", "scope=TimelinePanel count=${recompCount[0]}")
    }
    val trackHeight = formFactor.timelineTrackHeightDp
    val trackHeightPx = with(density) { trackHeight.toPx() }
    val currentTrackCount by rememberUpdatedState(project.tracks.size)
    val trackById = remember(project) { project.tracks.associateBy { it.trackId } }
    val clipById = remember(project) { project.tracks.flatMap { it.clips }.associateBy { it.id } }
    val selectedClip =
        project.tracks
            .asSequence()
            .flatMap { it.clips.asSequence() }
            .firstOrNull { it.id == selectedClipId }
    val selectedTrackId =
        project.tracks
            .firstOrNull { track -> track.clips.any { it.id == selectedClipId } }
            ?.trackId
    val isSelectedTrackLocked = trackById[selectedTrackId]?.isLocked == true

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

    val zoomFit: () -> Unit = {
        val availableDp =
            ((viewportWidthPx / density.density).coerceAtLeast(120f) - 16f).toInt().coerceAtLeast(120)
        pxPerSecond =
            if (project.durationUs > 0L) {
                (availableDp / (project.durationUs / 1_000_000f)).coerceIn(24f, 240f)
            } else {
                64f
            }
        pendingZoomScrollPx = 0
    }

    // Frame-N+1 scroll commit for both zoom buttons and pinch release; the pivot
    // offset is cleared only after scrollTo lands (zero 1-frame jump).
    LaunchedEffect(Unit) {
        snapshotFlow { Triple(pendingZoomScrollPx, pxPerSecond, horizontalScrollState.maxValue) }
            .collect { (target, _, _) ->
                if (target == null) return@collect
                withFrameNanos { }
                val latestTarget = pendingZoomScrollPx ?: return@collect
                horizontalScrollState.scrollTo(latestTarget.coerceIn(0, horizontalScrollState.maxValue))
                liveZoomPivotOffsetPxState.floatValue = 0f
                if (pendingZoomScrollPx == latestTarget) pendingZoomScrollPx = null
            }
    }

    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        while (isPlaying) {
            var scrollTarget = -1
            withFrameNanos {
                val playheadPx = currentPlayheadUsProvider().toFloat() / currentDurationUs * currentTimelineWidthPx
                val vpWidthPx = viewportWidthPx.coerceAtLeast(1f)
                if (!horizontalScrollState.isScrollInProgress) {
                    val scrollPx = horizontalScrollState.value
                    scrollTarget =
                        when {
                            playheadPx > scrollPx + vpWidthPx * 0.85f -> (scrollPx + vpWidthPx * 0.5f).toInt()
                            playheadPx < scrollPx -> (playheadPx - vpWidthPx * 0.15f).toInt().coerceAtLeast(0)
                            else -> -1
                        }
                }
            }
            if (scrollTarget >= 0 && scrollTarget != horizontalScrollState.value) {
                horizontalScrollState.scrollTo(scrollTarget)
            }
        }
    }

    BoxWithConstraints(modifier = modifier.background(colors.canvas)) {
        val overlayContextualBar = maxHeight < 240.dp
        val showRailCollapseToggle = formFactor == StudioFormFactor.COMPACT_PORTRAIT && maxWidth <= 360.dp
        val rulerHeight = if (compactChrome) 32.dp else 36.dp
        val baseRulerTouchHeight =
            when {
                showRailCollapseToggle -> 44.dp

                formFactor == StudioFormFactor.COMPACT_PORTRAIT ||
                    formFactor == StudioFormFactor.PHONE_LANDSCAPE -> 36.dp

                else -> 48.dp
            }
        val scaledRulerMin =
            if (density.fontScale > 1.5f) {
                effectiveRulerBandHeight(rulerHeight, density.fontScale)
            } else {
                baseRulerTouchHeight
            }
        val effectiveRulerTouchHeight =
            maxOf(maxOf(studioTouchTarget(baseRulerTouchHeight), baseRulerTouchHeight), scaledRulerMin)
        val headerWidth =
            when {
                formFactor == StudioFormFactor.TABLET_LANDSCAPE ||
                    formFactor == StudioFormFactor.DESKTOP_EXPANDED -> 192.dp

                showRailCollapseToggle -> if (railCollapsed) 44.dp else 56.dp

                compactChrome -> 56.dp

                else -> 76.dp
            }
        val clearance =
            if (overlayContextualBar && selectedClipId != null) {
                val fs = density.fontScale
                if (fs > 1.5f) (48f + (fs - 1.5f) * 32f).coerceAtMost(80f).dp else 48.dp
            } else {
                0.dp
            }

        @Composable
        fun TransportRow() {
            TimelineTransportBar(
                isPlaying = isPlaying,
                onPlayingChange = onPlayingChange,
                playheadUsProvider = playheadUsProvider,
                durationUs = durationUs,
                onPlayheadChange = onPlayheadChange,
                pxPerSecond = pxPerSecond,
                onZoomTo = ::zoomTo,
                onZoomFit = zoomFit,
                projectFps = project.fps,
                selectedClipId = selectedClipId,
                onSplitClip = onSplitClip,
                onSplitAll = onSplitAll,
                onAddMarker = onAddMarker,
                muted = muted,
                onMutedChange = onMutedChange,
                rippleMode = rippleMode,
                onToggleRippleMode = onToggleRippleMode,
                syncLock = syncLock,
                onToggleSyncLock = onToggleSyncLock,
                snapEnabled = snapEnabled,
                onToggleSnap = onToggleSnap,
                loopEnabled = loopEnabled,
                onToggleLoop = onToggleLoop,
                onAddTrack = onAddTrack,
                formFactor = formFactor,
                compactChrome = compactChrome,
                snapIcon = StudioIcons.Magnet,
                loopIcon = StudioIcons.Loop,
            )
        }

        @Composable
        fun RulerRow() {
            Row(modifier = Modifier.fillMaxWidth().height(effectiveRulerTouchHeight)) {
                Box(modifier = Modifier.width(headerWidth).fillMaxHeight(), contentAlignment = Alignment.CenterStart) {
                    TimelineTrackRailCornerCell(
                        headerWidth = headerWidth,
                        showCollapseToggle = showRailCollapseToggle,
                        railCollapsed = railCollapsed,
                        onToggleRailCollapsed = { railCollapsed = !railCollapsed },
                    )
                }
                TimelineRulerAndPlayhead(
                    playheadUsProvider = playheadUsProvider,
                    durationUs = durationUs,
                    timelineWidthPx = timelineWidthPx,
                    scrollPxProvider = { horizontalScrollState.value },
                    inPointUs = inPointUs,
                    outPointUs = outPointUs,
                    markers = markers,
                    rulerHeight = rulerHeight,
                    rulerTouchHeight = effectiveRulerTouchHeight,
                    onPlayheadChange = onPlayheadChange,
                    pxPerSecond = pxPerSecond,
                    onScrubStart = { currentOnScrubStart() },
                    onScrubEnd = { currentOnScrubEnd() },
                    beatSnapEnabled = beatSnapEnabled,
                    beatMarkersUs = beatMarkersUs,
                    liveZoomFactorProvider = { liveZoomFactorState.floatValue },
                    liveZoomPivotOffsetPxProvider = { liveZoomPivotOffsetPxState.floatValue },
                    rulerStepUsProvider = { px -> computeAdaptiveRulerStepUs(px) },
                    tickLabelFormatter = ::formatRulerTickLabel,
                    onEdgeAutoScroll = { delta -> horizontalScrollState.dispatchRawDelta(delta) },
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        }

        @Composable
        fun TracksArea(modifier: Modifier) {
            val navBarBottomPx = WindowInsets.navigationBars.getBottom(density)
            val navBarClearance = if (navBarBottomPx > 0) with(density) { navBarBottomPx.toDp() } else 0.dp
            Row(
                modifier =
                    modifier
                        .fillMaxWidth()
                        .padding(bottom = navBarClearance)
                        .testTag("timeline_tracks_row")
                        .semantics {
                            testTagsAsResourceId = true
                            contentDescription = "timeline_tracks_row"
                        },
            ) {
                Box(modifier = Modifier.width(headerWidth).fillMaxHeight().clipToBounds()) {
                    TimelineTrackHeaderRail(
                        tracks = project.tracks,
                        trackHeight = trackHeight,
                        headerWidth = headerWidth,
                        verticalScrollState = trackVerticalScrollState,
                        formFactor = formFactor,
                        isTrackLockedProvider = { id -> trackById[id]?.isLocked == true },
                        isTrackShyProvider = { id -> trackById[id]?.isShy == true },
                        onDeleteTrack = onDeleteTrack,
                        onToggleTrackMute = onToggleTrackMute,
                        onToggleTrackSolo = onToggleTrackSolo,
                        onToggleTrackLock = onToggleTrackLock,
                        onToggleTrackShy = onToggleTrackShy,
                        onReorderTrack = onReorderTrack,
                        lockIcon = StudioIcons.Lock,
                        unlockIcon = StudioIcons.LockOpen,
                        modifier = Modifier.fillMaxSize().padding(bottom = clearance),
                    )
                }
                Box(
                    modifier =
                        Modifier.weight(1f).fillMaxHeight().onSizeChanged { viewportWidthPx = it.width.toFloat() },
                ) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .pointerInput(Unit) {
                                    detectTapGestures(
                                        onTap = { offset ->
                                            if (offset.y >
                                                currentTrackCount * trackHeightPx -
                                                trackVerticalScrollState.value
                                            ) {
                                                onSelectClip(null)
                                            }
                                        },
                                    )
                                }.timelinePinchZoom(
                                    pxPerSecondProvider = { pxPerSecond },
                                    onPxPerSecondChange = { pxPerSecond = it },
                                    onPendingScrollChange = { pendingZoomScrollPx = it },
                                    liveZoomFactorState = liveZoomFactorState,
                                    liveZoomPivotOffsetPxState = liveZoomPivotOffsetPxState,
                                    scrollValueProvider = { horizontalScrollState.value },
                                ).horizontalScroll(horizontalScrollState)
                                .verticalScroll(trackVerticalScrollState),
                    ) {
                        TimelineClipCanvas(
                            project = project,
                            durationUs = durationUs,
                            timelineWidthPx = timelineWidthPx,
                            trackHeight = trackHeight,
                            selectedClipId = selectedClipId,
                            onSelectClip = onSelectClip,
                            thumbnails = thumbnails,
                            waveforms = waveforms,
                            filmstripTileCountProvider = { id ->
                                val sourcePath = clipSourcePaths[id]
                                val cache = filmstripCache
                                if (sourcePath != null && cache != null) {
                                    (0 until TIMELINE_FILMSTRIP_BUCKETS).count { cache.get(sourcePath, it) != null }
                                } else {
                                    0
                                }
                            },
                            filmstripRevisionProvider = filmstripRevisionProvider,
                            filmstripBucketCount = TIMELINE_FILMSTRIP_BUCKETS,
                            filmstripTileProvider = { id, bucket ->
                                val sourcePath = clipSourcePaths[id]
                                if (sourcePath != null) filmstripCache?.get(sourcePath, bucket) else null
                            },
                            liveZoomFactorProvider = { liveZoomFactorState.floatValue },
                            liveZoomPivotOffsetPxProvider = { liveZoomPivotOffsetPxState.floatValue },
                            trimGripEnabledProvider = { clipWidthDp -> resolveTrimGripSpec(clipWidthDp).enabled },
                            edgeHitTester = { x, y, proj, wPx, rPx, tPx, durUs, eHitPx, selId, outHitPx ->
                                hitTestClipEdge(
                                    x = x,
                                    y = y,
                                    project = proj,
                                    widthPx = wPx,
                                    rulerPx = rPx,
                                    trackPx = tPx,
                                    durationUs = durUs,
                                    edgeHitPx = eHitPx,
                                    selectedClipId = selId,
                                    outerEdgeHitPx = outHitPx,
                                    density = density.density,
                                )
                            },
                            labelLeftInsetProvider = ::computeClipLabelLeftInsetPx,
                            keyframeOffsetsProvider = { id -> clipById[id]?.keyframeOffsetsUs.orEmpty() },
                            isLinkedAudioVideoProvider = { id -> clipById[id]?.isLinkedAudioVideo == true },
                            speedBadgeProvider = { id -> clipById[id]?.speedBadge },
                            isClipMutedProvider = { id -> clipById[id]?.isAudioMuted == true },
                            isTrackLockedProvider = { id -> trackById[id]?.isLocked == true },
                            isTrackShyProvider = { id -> trackById[id]?.isShy == true },
                            onTrimCommit = { id, newIn, newOut ->
                                val before = undoStackDepthProvider()
                                onTrimCommit(id, newIn, newOut)
                                onDragMetric?.invoke("clip_trim", 0, undoStackDepthProvider() - before)
                            },
                            onMoveCommit = { id, newStart ->
                                val before = undoStackDepthProvider()
                                onMoveCommit(id, newStart)
                                onDragMetric?.invoke("clip_move", 0, undoStackDepthProvider() - before)
                            },
                            onMoveToTrackCommit =
                                onMoveToTrackCommit?.let { commit ->
                                    { id, targetTrackId, newStart ->
                                        val before = undoStackDepthProvider()
                                        commit(id, targetTrackId, newStart)
                                        onDragMetric?.invoke("clip_move_track", 0, undoStackDepthProvider() - before)
                                    }
                                },
                            onOpenNodeStudio = onOpenNodeStudio,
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
                        if (clearance > 0.dp) Spacer(Modifier.height(clearance))
                    }
                    // Empty-state overlay is a sibling of the scroll container so it
                    // centers in the true visible tracks viewport, never on the canvas.
                    if (project.tracks.all { it.clips.isEmpty() }) {
                        TimelineEmptyStateOverlay(onImportMedia, Modifier.matchParentSize())
                    }
                }
            }
        }

        @Composable
        fun ContextBar(modifier: Modifier = Modifier) {
            val clip = selectedClip ?: return
            TimelineContextualBar(
                modifier = modifier,
                minTouchTarget =
                    if (LocalLargeTouchTargets.current) {
                        contextualBarMinTouchTarget.coerceAtLeast(48.dp)
                    } else {
                        contextualBarMinTouchTarget
                    },
                clipStartUs = clip.startUs,
                clipEndUs = clip.startUs + clip.durationUs,
                playheadUsProvider = playheadUsProvider,
                clipId = clip.id,
                isSelectedTrackLocked = isSelectedTrackLocked,
                muted = clip.isAudioMuted,
                speedLabel = clip.speedBadge ?: "Speed",
                isVideoClip = clip.isVideo,
                onSplit = { onSplitClip(clip.id) },
                onOpenFx = { onOpenFx?.invoke() },
                onOpenCurve = { onOpenCurve?.invoke() },
                onToggleMute = { onToggleClipMute(clip.id) },
                onCycleClipSpeed = { onCycleClipSpeed(clip.id) },
                onDelete = { onDeleteClip(clip.id) },
                onClose = { onSelectClip(null) },
                onOpenTransform = onOpenTransform,
                onOpenMask = onOpenMask,
                onOpenColor = onOpenColor,
                onOpenNodeStudio = onOpenNodeStudio,
                onExtractAudio = onExtractAudio?.let { extract -> { extract(clip.id) } },
                onDetachAudio = { onDetachAudio(clip.id) },
                isExtractingAudio = isExtractingAudio,
                canExtractAudio = canExtractAudio,
                hasExtractedAudioForSelection = hasExtractedAudioForSelection,
                onCopyFx = onCopyFx?.let { copy -> { copy(clip.id) } },
                onPasteFx = onPasteFx?.let { paste -> { paste(clip.id) } },
                canCopyFx = canCopyFx,
                copiedFxSummary = copiedFxSummary,
                onTrimCommit = onTrimCommit,
                onRippleTrimClip = {
                    onRippleTrimClip(clip.id, (clip.startUs + clip.durationUs - TRIM_STEP_US).coerceAtLeast(0L))
                },
                onSlipClip = { delta -> onSlipClip(clip.id, delta) },
                onSlideClip = { delta -> onSlideClip(clip.id, delta) },
                speedIcon = StudioIcons.Speed,
            )
        }

        Column(modifier = Modifier.fillMaxSize()) {
            TransportRow()
            RulerRow()
            if (overlayContextualBar) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    TracksArea(modifier = Modifier.fillMaxSize())
                    if (selectedClipId != null) {
                        ContextBar(modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth())
                    }
                }
            } else {
                TracksArea(modifier = Modifier.weight(1f))
                if (selectedClipId != null) ContextBar(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

/**
 * Two-finger pinch: mutates only the draw-phase zoom states while >= 2 fingers are
 * down (KinetixRecomp == 0), then commits pxPerSecond + pending scroll on lift with a
 * draw-phase scroll-delta compensation for the 1-frame gap until scrollTo lands.
 */
private fun Modifier.timelinePinchZoom(
    pxPerSecondProvider: () -> Float,
    onPxPerSecondChange: (Float) -> Unit,
    onPendingScrollChange: (Int) -> Unit,
    liveZoomFactorState: MutableFloatState,
    liveZoomPivotOffsetPxState: MutableFloatState,
    scrollValueProvider: () -> Int,
): Modifier =
    pointerInput(Unit) {
        awaitEachGesture {
            var pinchActive = false
            var lastCentroidX = 0f
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pressedCount = event.changes.count { it.pressed }
                if (pressedCount >= 2) {
                    pinchActive = true
                    val zoom = event.calculateZoom()
                    val centroidX = event.calculateCentroid(useCurrent = true).x.takeIf { it.isFinite() } ?: 0f
                    lastCentroidX = centroidX
                    if (zoom.isFinite() && abs(zoom - 1f) > 0.002f) {
                        val base = pxPerSecondProvider()
                        val factor = (liveZoomFactorState.floatValue * zoom).coerceIn(24f / base, 240f / base)
                        liveZoomFactorState.floatValue = factor
                        liveZoomPivotOffsetPxState.floatValue = (scrollValueProvider() + centroidX) * (1f - factor)
                    }
                    event.changes.forEach { it.consume() }
                } else if (pinchActive) {
                    val base = pxPerSecondProvider()
                    val committedPx = (base * liveZoomFactorState.floatValue).coerceIn(24f, 240f)
                    val targetScroll =
                        computePinchZoomScrollPx(base, committedPx, scrollValueProvider().toFloat(), lastCentroidX)
                    onPxPerSecondChange(committedPx)
                    onPendingScrollChange(targetScroll)
                    liveZoomFactorState.floatValue = 1f
                    liveZoomPivotOffsetPxState.floatValue = (scrollValueProvider() - targetScroll).toFloat()
                    pinchActive = false
                }
                if (event.changes.none { it.pressed }) break
            }
        }
    }

internal fun computeTimelineCanvasWidthDp(
    timelineWidthDp: Float,
    viewportWidthDp: Float,
): Float = timelineWidthDp + maxOf(viewportWidthDp * 0.5f, 240f)

/** 10 Hz quantization during playback (one decimal of a second), exact 1 ms paused. */
internal fun quantizeTimecodeUs(
    us: Long,
    isPlaying: Boolean,
): Long {
    val clamped = us.coerceAtLeast(0L)
    return if (isPlaying) (clamped / 100_000L) * 100_000L else (clamped / 1_000L) * 1_000L
}

internal fun formatTrimDeltaBadge(deltaMs: Long): String {
    val sign = if (deltaMs >= 0L) "+" else "-"
    val absMs = abs(deltaMs)
    val timecode =
        String.format(
            java.util.Locale.US,
            "%02d:%02d.%03d",
            absMs / 60_000L,
            (absMs / 1_000L) % 60L,
            absMs % 1_000L,
        )
    return sign + timecode
}
