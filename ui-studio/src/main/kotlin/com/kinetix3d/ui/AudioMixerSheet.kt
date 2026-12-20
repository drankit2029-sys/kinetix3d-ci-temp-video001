/*
 * Kinetix3D Studio — :ui-studio
 * Pro-NLE multi-track Audio Mixer sheet/deck (TASK-P0D §1.5): per-track
 * mute/solo/volume/pan/VU, selected-clip audio, and master bus on all
 * 5 form factors. Deck is non-scrolling (embeds in the already-scrolling
 * StudioSidePanel); only the sheet wraps it in verticalScroll.
 */

package com.kinetix3d.ui

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kinetix3d.media.AudioDuckingRole
import com.kinetix3d.media.AudioVuSnapshot
import com.kinetix3d.media.ClipAudioDuckingConfig
import com.kinetix3d.media.FadeCurveType
import com.kinetix3d.model.AudioBusSpec
import com.kinetix3d.model.ClipAudioSpec
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.TrackNode
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.LocalReduceMotion
import com.kinetix3d.ui.theme.StudioBottomSheet
import com.kinetix3d.ui.theme.StudioCapsuleSlider
import com.kinetix3d.ui.theme.StudioCard
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioSurfaceClickable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.pow

@Composable
fun AudioMixerSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    tracks: List<TrackNode>,
    masterAudio: AudioBusSpec,
    selectedClip: ClipNode?,
    onTrackMutedChange: (String, Boolean) -> Unit,
    onTrackSoloChange: (String, Boolean) -> Unit,
    onTrackBusChange: (String, AudioBusSpec) -> Unit,
    onClipAudioChange: (String, ClipAudioSpec) -> Unit,
    onMasterChange: (AudioBusSpec) -> Unit,
    vuSnapshot: StateFlow<AudioVuSnapshot>? = null,
    minTouchTarget: Dp = 48.dp,
    onReset: () -> Unit = {},
    clipDuckingByClipId: Map<String, ClipAudioDuckingConfig> = emptyMap(),
    onClipDuckingChange: (String, ClipAudioDuckingConfig) -> Unit = { _, _ -> },
) {
    var resetFeedback by remember { mutableStateOf<String?>(null) }
    var resetNonce by remember { mutableIntStateOf(0) }
    LaunchedEffect(resetFeedback, resetNonce) {
        if (resetFeedback != null) {
            delay(2_000L)
            resetFeedback = null
        }
    }
    DisposableEffect(Unit) {
        onDispose { resetFeedback = null }
    }
    StudioBottomSheet(
        show = visible,
        onDismiss = onDismiss,
        title = "Audio Mixer",
        maxHeightFraction = if (LocalConfiguration.current.screenHeightDp < 500) 0.85f else 0.55f,
    ) {
        val configuration = LocalConfiguration.current
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                MixerActionButton(
                    label = "Reset",
                    onClick = {
                        onReset()
                        resetFeedback = "Mixer reset to defaults"
                        resetNonce++
                    },
                    modifier = Modifier.widthIn(min = 120.dp),
                    minTouchTarget = minTouchTarget,
                )
                MixerActionButton(
                    label = "Done",
                    onClick = onDismiss,
                    modifier = Modifier.widthIn(min = 120.dp),
                    accent = true,
                    minTouchTarget = minTouchTarget,
                )
            }
            resetFeedback?.let { feedback ->
                Text(
                    text = feedback,
                    color = LocalKinetixColors.current.accentPrimary,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(
                            max =
                                if (configuration.screenHeightDp < 500) {
                                    (configuration.screenHeightDp * 0.65f).dp
                                } else {
                                    minOf(380.dp, (configuration.screenHeightDp * 0.45f).dp)
                                },
                        ).verticalScroll(rememberScrollState()),
            ) {
                AudioMixerDeck(
                    tracks = tracks,
                    masterAudio = masterAudio,
                    selectedClip = selectedClip,
                    onTrackMutedChange = onTrackMutedChange,
                    onTrackSoloChange = onTrackSoloChange,
                    onTrackBusChange = onTrackBusChange,
                    onClipAudioChange = onClipAudioChange,
                    onMasterChange = onMasterChange,
                    vuSnapshot = vuSnapshot,
                    minTouchTarget = minTouchTarget,
                    clipDuckingByClipId = clipDuckingByClipId,
                    onClipDuckingChange = onClipDuckingChange,
                )
            }
        }
    }
}

/** Non-scrolling mixer deck (safe inside StudioSidePanel's scrolling column). */
@Composable
fun AudioMixerDeck(
    tracks: List<TrackNode>,
    masterAudio: AudioBusSpec,
    selectedClip: ClipNode?,
    onTrackMutedChange: (String, Boolean) -> Unit,
    onTrackSoloChange: (String, Boolean) -> Unit,
    onTrackBusChange: (String, AudioBusSpec) -> Unit,
    onClipAudioChange: (String, ClipAudioSpec) -> Unit,
    onMasterChange: (AudioBusSpec) -> Unit,
    vuSnapshot: StateFlow<AudioVuSnapshot>? = null,
    minTouchTarget: Dp = 48.dp,
    clipDuckingByClipId: Map<String, ClipAudioDuckingConfig> = emptyMap(),
    onClipDuckingChange: (String, ClipAudioDuckingConfig) -> Unit = { _, _ -> },
) {
    val colors = LocalKinetixColors.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (tracks.isEmpty()) {
            StudioCard {
                Text(
                    text = "No audio tracks",
                    color = colors.inkSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        tracks.forEachIndexed { index, track ->
            TrackStripCard(
                track = track,
                trackIndex = index,
                vuSnapshot = vuSnapshot,
                onMutedChange = { onTrackMutedChange(track.trackId, it) },
                onSoloChange = { onTrackSoloChange(track.trackId, it) },
                onBusChange = { onTrackBusChange(track.trackId, it) },
                minTouchTarget = minTouchTarget,
            )
        }

        if (selectedClip != null) {
            SelectedClipAudioCard(
                clip = selectedClip,
                onClipAudioChange = onClipAudioChange,
                minTouchTarget = minTouchTarget,
                clipDuckingByClipId = clipDuckingByClipId,
                onClipDuckingChange = onClipDuckingChange,
            )
        } else {
            StudioCard {
                Text(
                    text = "Import or select a clip to configure fade curve & sidechain ducking",
                    color = colors.inkSecondary,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        MasterBusCard(
            master = masterAudio,
            vuSnapshot = vuSnapshot,
            onMasterChange = onMasterChange,
            minTouchTarget = minTouchTarget,
        )
    }
}

@Composable
private fun TrackStripCard(
    track: TrackNode,
    trackIndex: Int,
    vuSnapshot: StateFlow<AudioVuSnapshot>?,
    onMutedChange: (Boolean) -> Unit,
    onSoloChange: (Boolean) -> Unit,
    onBusChange: (AudioBusSpec) -> Unit,
    minTouchTarget: Dp,
) {
    val colors = LocalKinetixColors.current
    StudioCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val trackFontScale = LocalDensity.current.fontScale
            Text(
                text = track.name.ifBlank { track.trackId },
                color = colors.inkPrimary,
                style = MaterialTheme.typography.labelLarge,
                maxLines = if (trackFontScale >= 1.5f) 2 else 1,
                softWrap = trackFontScale >= 1.5f,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            MixerToggleButton(
                label = "M",
                active = track.isMuted,
                contentDescription = "Mute ${track.name.ifBlank { track.trackId }}",
                onClick = { onMutedChange(!track.isMuted) },
                minTouchTarget = minTouchTarget,
            )
            MixerToggleButton(
                label = "S",
                active = track.isSolo,
                contentDescription = "Solo ${track.name.ifBlank { track.trackId }}",
                onClick = { onSoloChange(!track.isSolo) },
                minTouchTarget = minTouchTarget,
            )
        }
        VuBarLeaf(vuSnapshot = vuSnapshot, trackIndex = trackIndex, master = false)
        MixerSliderRow(
            label = "Vol",
            value = track.audioBus.volumeDb,
            valueRange = -96f..12f,
            format = { "${it.toInt()} dB" },
            onFinished = { onBusChange(track.audioBus.copy(volumeDb = it)) },
        )
        MixerSliderRow(
            label = "Pan",
            value = track.audioBus.pan,
            valueRange = -1f..1f,
            format = {
                if (it <
                    -0.05f
                ) {
                    "L${(-it * 100).toInt()}"
                } else if (it > 0.05f) {
                    "R${(it * 100).toInt()}"
                } else {
                    "C"
                }
            },
            onFinished = { onBusChange(track.audioBus.copy(pan = it)) },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SelectedClipAudioCard(
    clip: ClipNode,
    onClipAudioChange: (String, ClipAudioSpec) -> Unit,
    minTouchTarget: Dp,
    clipDuckingByClipId: Map<String, ClipAudioDuckingConfig> = emptyMap(),
    onClipDuckingChange: (String, ClipAudioDuckingConfig) -> Unit = { _, _ -> },
) {
    val colors = LocalKinetixColors.current
    StudioCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Clip audio",
                color = colors.inkPrimary,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            MixerToggleButton(
                label = "Mute",
                active = clip.isMuted,
                contentDescription = "Mute clip",
                onClick = { onClipAudioChange(clip.clipId, clip.audio.copy(isMuted = !clip.isMuted)) },
                minTouchTarget = minTouchTarget,
            )
        }
        MixerSliderRow(
            label = "Vol",
            value = clip.volumeDb,
            valueRange = -96f..12f,
            format = { "${it.toInt()} dB" },
            onFinished = { onClipAudioChange(clip.clipId, clip.audio.copy(volumeDb = it)) },
        )
        MixerSliderRow(
            label = "Pan",
            value = clip.pan,
            valueRange = -1f..1f,
            format = {
                if (it <
                    -0.05f
                ) {
                    "L${(-it * 100).toInt()}"
                } else if (it > 0.05f) {
                    "R${(it * 100).toInt()}"
                } else {
                    "C"
                }
            },
            onFinished = { onClipAudioChange(clip.clipId, clip.audio.copy(pan = it)) },
        )
        MixerSliderRow(
            label = "Fade In",
            value = clip.fadeInUs / 1_000_000f,
            valueRange = 0f..5f,
            format = { "%.1f s".format(it) },
            onFinished = { onClipAudioChange(clip.clipId, clip.audio.copy(fadeInUs = (it * 1_000_000f).toLong())) },
        )
        MixerSliderRow(
            label = "Fade Out",
            value = clip.fadeOutUs / 1_000_000f,
            valueRange = 0f..5f,
            format = { "%.1f s".format(it) },
            onFinished = { onClipAudioChange(clip.clipId, clip.audio.copy(fadeOutUs = (it * 1_000_000f).toLong())) },
        )
        val ducking = clipDuckingByClipId[clip.clipId] ?: ClipAudioDuckingConfig()
        Text(
            text = "Fade Curve",
            color = colors.inkSecondary,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            MixerChoiceChip(
                label = "Smooth",
                selected = ducking.fadeCurve == FadeCurveType.RAISED_COSINE,
                contentDescription = "Fade curve: Smooth",
                onClick = {
                    onClipDuckingChange(clip.clipId, ducking.copy(fadeCurve = FadeCurveType.RAISED_COSINE))
                },
            )
            MixerChoiceChip(
                label = "Linear",
                selected = ducking.fadeCurve == FadeCurveType.LINEAR,
                contentDescription = "Fade curve: Linear",
                onClick = {
                    onClipDuckingChange(clip.clipId, ducking.copy(fadeCurve = FadeCurveType.LINEAR))
                },
            )
        }
        Text(
            text = "Sidechain Ducking",
            color = colors.inkSecondary,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            MixerChoiceChip(
                label = "Off",
                selected = ducking.duckingRole == AudioDuckingRole.NONE,
                contentDescription = "Sidechain ducking: Off",
                onClick = {
                    onClipDuckingChange(clip.clipId, ducking.copy(duckingRole = AudioDuckingRole.NONE))
                },
            )
            MixerChoiceChip(
                label = "Voice Trigger",
                selected = ducking.duckingRole == AudioDuckingRole.TRIGGER,
                contentDescription = "Sidechain ducking: Voice Trigger",
                onClick = {
                    onClipDuckingChange(clip.clipId, ducking.copy(duckingRole = AudioDuckingRole.TRIGGER))
                },
            )
            MixerChoiceChip(
                label = "Duck Music",
                selected = ducking.duckingRole == AudioDuckingRole.DUCKED,
                contentDescription = "Sidechain ducking: Duck Music",
                onClick = {
                    onClipDuckingChange(clip.clipId, ducking.copy(duckingRole = AudioDuckingRole.DUCKED))
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MasterBusCard(
    master: AudioBusSpec,
    vuSnapshot: StateFlow<AudioVuSnapshot>?,
    onMasterChange: (AudioBusSpec) -> Unit,
    minTouchTarget: Dp,
) {
    val colors = LocalKinetixColors.current
    StudioCard {
        Text(
            text = "Master",
            color = colors.inkPrimary,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        VuBarLeaf(vuSnapshot = vuSnapshot, trackIndex = 0, master = true)
        MixerSliderRow(
            label = "Master Vol",
            value = master.volumeDb,
            valueRange = -96f..12f,
            format = { "${it.toInt()} dB" },
            onFinished = { onMasterChange(master.copy(volumeDb = it)) },
        )
        MixerSliderRow(
            label = "Low 200 Hz",
            value = master.eqLowDb,
            valueRange = -12f..12f,
            format = { "${it.toInt()} dB" },
            onFinished = { onMasterChange(master.copy(eqLowDb = it)) },
        )
        MixerSliderRow(
            label = "Mid 1 kHz",
            value = master.eqMidDb,
            valueRange = -12f..12f,
            format = { "${it.toInt()} dB" },
            onFinished = { onMasterChange(master.copy(eqMidDb = it)) },
        )
        MixerSliderRow(
            label = "High 4 kHz",
            value = master.eqHighDb,
            valueRange = -12f..12f,
            format = { "${it.toInt()} dB" },
            onFinished = { onMasterChange(master.copy(eqHighDb = it)) },
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            MixerToggleButton(
                label = "HPF 80 Hz",
                active = master.highPassEnabled,
                contentDescription = "HPF 80 Hz",
                onClick = { onMasterChange(master.copy(highPassEnabled = !master.highPassEnabled)) },
                minTouchTarget = minTouchTarget,
            )
            MixerToggleButton(
                label = "Comp",
                active = master.compressorEnabled,
                contentDescription = "Compressor",
                onClick = { onMasterChange(master.copy(compressorEnabled = !master.compressorEnabled)) },
                minTouchTarget = minTouchTarget,
            )
        }
        if (master.compressorEnabled) {
            MixerSliderRow(
                label = "Threshold",
                value = master.compressorThresholdDb,
                valueRange = -60f..0f,
                format = { "${it.toInt()} dB" },
                onFinished = { onMasterChange(master.copy(compressorThresholdDb = it)) },
                defaultValue = -18f,
            )
            MixerSliderRow(
                label = "Ratio",
                value = master.compressorRatio,
                valueRange = 1f..20f,
                format = { "${it.toInt()}:1" },
                onFinished = { onMasterChange(master.copy(compressorRatio = it)) },
                defaultValue = 4f,
            )
        }
    }
}

/**
 * TASK-012C draw-phase VU meter. Meter values are pushed through a CONFLATED channel
 * and consumed on the frame clock; the Canvas reads only snapshot draw state, so the
 * meter never recomposes (KinetixRecomp == 0). Reduce Motion collapses to instant steps.
 */
@Composable
private fun VuBarLeaf(
    vuSnapshot: StateFlow<AudioVuSnapshot>?,
    trackIndex: Int,
    master: Boolean,
) {
    val colors = LocalKinetixColors.current
    val reduceMotion = LocalReduceMotion.current
    val meterChannel = remember { Channel<Float>(Channel.CONFLATED) }
    val meterState = remember { VuMeterDrawState() }
    val frameTickState = remember { mutableLongStateOf(0L) }
    val clipActiveState = remember { mutableStateOf(false) }

    LaunchedEffect(vuSnapshot, trackIndex, master) {
        vuSnapshot?.collect { snap ->
            val raw = if (master) snap.masterPeak else snap.trackPeaks.getOrElse(trackIndex) { 0f }
            meterChannel.trySend(raw.coerceIn(0f, 1.5f))
        }
    }

    LaunchedEffect(meterChannel, reduceMotion) {
        var lastNs = 0L
        while (true) {
            val incoming = meterChannel.receive()
            val nowMs = SystemClock.uptimeMillis()
            meterState.ingest(incoming, nowMs, reduceMotion)
            if (clipActiveState.value != meterState.clipActive) {
                clipActiveState.value = meterState.clipActive
            }
            frameTickState.longValue += 1L
            if (reduceMotion) continue
            lastNs = 0L
            while (meterState.needsDecay(SystemClock.uptimeMillis())) {
                withFrameNanos { frameNs ->
                    val dtSec = if (lastNs == 0L) 0f else ((frameNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.1f)
                    lastNs = frameNs
                    while (true) {
                        val latest = meterChannel.tryReceive().getOrNull() ?: break
                        meterState.ingest(latest, SystemClock.uptimeMillis(), reduceMotion = false)
                    }
                    meterState.stepDecay(dtSec, SystemClock.uptimeMillis())
                    if (clipActiveState.value != meterState.clipActive) {
                        clipActiveState.value = meterState.clipActive
                    }
                    frameTickState.longValue = frameNs
                }
            }
        }
    }

    Box(
        modifier = Modifier.fillMaxWidth().heightIn(min = 14.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Canvas(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                    .semantics {
                        contentDescription = if (master) "Master level" else "Track level"
                        stateDescription = if (clipActiveState.value) "Clipping" else "Normal"
                    },
        ) {
            // Strictly draw-phase read -> KinetixRecomp == 0
            @Suppress("UNUSED_VARIABLE")
            val tick = frameTickState.longValue
            drawRect(color = colors.surfaceControl, size = size)
            val level = meterState.displayLevel.coerceIn(0f, 1f)
            val w = size.width
            val h = size.height
            val fillW = w * level
            if (fillW > 0f) {
                val safeEnd = minOf(fillW, w * 0.65f)
                drawRect(color = colors.vuSafe, topLeft = Offset.Zero, size = Size(safeEnd, h))
                if (fillW > w * 0.65f) {
                    val warnEnd = minOf(fillW, w * 0.85f)
                    drawRect(
                        color = colors.vuWarn,
                        topLeft = Offset(w * 0.65f, 0f),
                        size = Size(warnEnd - w * 0.65f, h),
                    )
                }
                if (fillW > w * 0.85f) {
                    drawRect(
                        color = colors.vuClip,
                        topLeft = Offset(w * 0.85f, 0f),
                        size = Size(fillW - w * 0.85f, h),
                    )
                }
            }
            // Peak hold needle + non-color 45-deg hatched CLIP indicator (> 0.85f)
            if (meterState.peakHold > 0.01f) {
                val px = (w * meterState.peakHold.coerceIn(0f, 1f)).coerceAtMost(w - 2f)
                drawRect(color = colors.inkPrimary, topLeft = Offset(px, 0f), size = Size(2f, h))
            }
            if (meterState.clipActive) {
                val clipStart = w * 0.88f
                var x = clipStart
                while (x < w) {
                    drawLine(
                        color = colors.onAccent,
                        start = Offset(x, h),
                        end = Offset((x + h).coerceAtMost(w), 0f),
                        strokeWidth = 1.5f,
                    )
                    x += 5f
                }
            }
        }
        Box(
            modifier =
                Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 2.dp)
                    .graphicsLayer { alpha = if (clipActiveState.value) 1f else 0f }
                    .clearAndSetSemantics {}
                    .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                    .background(colors.vuClip)
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "CLIP",
                color = colors.onAccent,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

/**
 * Snapshot state for the VU meter: 0 ms attack, ~24 dB/s decay, 1200 ms peak hold and a
 * 2500 ms CLIP hold at >= 0.85. Reduce Motion keeps values instantaneous (no frame loop).
 */
private class VuMeterDrawState {
    var displayLevel: Float = 0f
        private set
    var peakHold: Float = 0f
        private set
    var clipActive: Boolean = false
        private set

    private var peakHoldUntilMs = 0L
    private var clipUntilMs = 0L

    fun ingest(
        raw: Float,
        nowMs: Long,
        reduceMotion: Boolean,
    ) {
        val level = raw.coerceIn(0f, 1.5f)
        if (reduceMotion) {
            displayLevel = level.coerceIn(0f, 1f)
            peakHold = level.coerceIn(0f, 1f)
        } else if (level > displayLevel) {
            displayLevel = level // 0 ms attack
        }
        if (level >= CLIP_LEVEL) {
            clipActive = true
            clipUntilMs = nowMs + CLIP_HOLD_MS
        } else if (nowMs >= clipUntilMs) {
            clipActive = false
        }
        if (level >= peakHold || reduceMotion) {
            peakHold = level.coerceIn(0f, 1f)
            peakHoldUntilMs = nowMs + PEAK_HOLD_MS
        } else if (nowMs >= peakHoldUntilMs) {
            peakHold = 0f
        }
    }

    fun needsDecay(nowMs: Long): Boolean {
        if (displayLevel > 0.001f || peakHold > 0.001f) return true
        return clipActive && nowMs < clipUntilMs
    }

    fun stepDecay(
        dtSec: Float,
        nowMs: Long,
    ) {
        if (dtSec > 0f) {
            val factor = 10f.pow(-DECAY_DB_PER_SEC * dtSec / 20f)
            displayLevel = (displayLevel * factor).coerceAtLeast(0f)
            if (displayLevel < 0.001f) displayLevel = 0f
        }
        if (nowMs >= peakHoldUntilMs) peakHold = 0f
        if (clipActive && nowMs >= clipUntilMs) clipActive = false
    }

    companion object {
        const val CLIP_LEVEL = 0.85f
        const val PEAK_HOLD_MS = 1200L
        const val CLIP_HOLD_MS = 2500L
        const val DECAY_DB_PER_SEC = 24f
    }
}

@Composable
private fun MixerSliderRow(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    format: (Float) -> String,
    onFinished: (Float) -> Unit,
    defaultValue: Float = 0f.coerceIn(valueRange.start, valueRange.endInclusive),
) {
    var local by remember { mutableFloatStateOf(value) }
    var isDragging by remember { mutableStateOf(false) }
    LaunchedEffect(value, isDragging) { if (!isDragging) local = value }
    StudioCapsuleSlider(
        label = label,
        value = local,
        valueRange = valueRange,
        formattedValue = format(local),
        onValueChange = {
            isDragging = true
            local = it
        },
        onValueChangeFinished = {
            isDragging = false
            onFinished(local)
        },
        modifier = Modifier.fillMaxWidth(),
        defaultValue = defaultValue,
        onValueChangeCancelled = { isDragging = false },
    )
}

@Composable
private fun MixerToggleButton(
    label: String,
    active: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
    minTouchTarget: Dp,
) {
    val colors = LocalKinetixColors.current
    Box(
        modifier =
            Modifier
                .defaultMinSize(minWidth = minTouchTarget, minHeight = minTouchTarget)
                .semantics(mergeDescendants = true) {
                    this.contentDescription = contentDescription
                    this.selected = active
                    this.stateDescription = if (active) "On" else "Off"
                    onClick(label = "Toggle $contentDescription") {
                        onClick()
                        true
                    }
                }.studioSurfaceClickable(
                    shape = RoundedCornerShape(StudioShapeTokens.radiusSm),
                    containerColor = if (active) colors.accentPrimary else colors.surfaceElevated,
                    borderWidth = if (active) 1.dp else 0.dp,
                    borderColor = if (active) colors.accentPrimary else Color.Transparent,
                    role = Role.Button,
                    onClick = onClick,
                ).padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (active) colors.onAccent else colors.inkPrimary,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun MixerChoiceChip(
    label: String,
    selected: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    Box(
        modifier =
            Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .studioSurfaceClickable(
                    shape = RoundedCornerShape(StudioShapeTokens.radiusSm),
                    containerColor = if (selected) colors.accentSoft else colors.surfaceElevated,
                    borderWidth = if (selected) 2.dp else 0.dp,
                    borderColor = if (selected) colors.accentPrimary else Color.Transparent,
                    role = Role.Button,
                    onClick = onClick,
                ).semantics {
                    this.contentDescription = contentDescription
                    this.selected = selected
                    stateDescription = if (selected) "Selected" else "Not selected"
                }.padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (selected) {
                Icon(
                    imageVector = StudioIcons.Check,
                    contentDescription = null,
                    tint = colors.accentPrimary,
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(
                text = label,
                color = if (selected) colors.accentPrimary else colors.inkPrimary,
                style = MaterialTheme.typography.labelMedium,
                textAlign = TextAlign.Center,
                maxLines = 2,
                softWrap = true,
            )
        }
    }
}

@Composable
private fun MixerActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    minTouchTarget: Dp = 48.dp,
) {
    val colors = LocalKinetixColors.current
    Box(
        modifier =
            modifier
                .defaultMinSize(minHeight = minTouchTarget)
                .studioSurfaceClickable(
                    shape = RoundedCornerShape(StudioShapeTokens.radiusSm),
                    containerColor = if (accent) colors.accentPrimary else colors.surfaceElevated,
                    borderWidth = 0.dp,
                    borderColor = Color.Transparent,
                    role = Role.Button,
                    onClick = onClick,
                ).padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (accent) colors.onAccent else colors.inkPrimary,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 2,
            softWrap = true,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}
