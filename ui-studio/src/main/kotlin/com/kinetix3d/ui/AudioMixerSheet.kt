/*
 * Kinetix3D Studio — :ui-studio
 * Pro-NLE multi-track Audio Mixer sheet/deck (TASK-P0D §1.5): per-track
 * mute/solo/volume/pan/VU, selected-clip audio, and master bus on all
 * 5 form factors. Deck is non-scrolling (embeds in the already-scrolling
 * StudioSidePanel); only the sheet wraps it in verticalScroll.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.media.AudioDuckingRole
import com.kinetix3d.media.AudioVuSnapshot
import com.kinetix3d.media.ClipAudioDuckingConfig
import com.kinetix3d.media.FadeCurveType
import com.kinetix3d.model.AudioBusSpec
import com.kinetix3d.model.ClipAudioSpec
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.TrackNode
import com.kinetix3d.ui.theme.InkPrimary
import com.kinetix3d.ui.theme.InkSecondary
import com.kinetix3d.ui.theme.KinetixCyan
import com.kinetix3d.ui.theme.KinetixDanger
import com.kinetix3d.ui.theme.ObsidianBottomSheet
import com.kinetix3d.ui.theme.ObsidianCard
import com.kinetix3d.ui.theme.ObsidianHairline
import kotlinx.coroutines.flow.StateFlow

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
    minTouchTarget: Dp = 44.dp,
    onReset: () -> Unit = {},
    clipDuckingByClipId: Map<String, ClipAudioDuckingConfig> = emptyMap(),
    onClipDuckingChange: (String, ClipAudioDuckingConfig) -> Unit = { _, _ -> },
) {
    ObsidianBottomSheet(
        show = visible,
        onDismiss = onDismiss,
        title = "Audio Mixer",
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MixerActionButton(
                    label = "Reset",
                    onClick = onReset,
                    modifier = Modifier.weight(1f),
                    minTouchTarget = minTouchTarget,
                )
                MixerActionButton(
                    label = "Done",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    accent = true,
                    minTouchTarget = minTouchTarget,
                )
            }
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = 560.dp)
                        .verticalScroll(rememberScrollState()),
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
    minTouchTarget: Dp = 44.dp,
    clipDuckingByClipId: Map<String, ClipAudioDuckingConfig> = emptyMap(),
    onClipDuckingChange: (String, ClipAudioDuckingConfig) -> Unit = { _, _ -> },
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (tracks.isEmpty()) {
            ObsidianCard {
                Text(
                    text = "No audio tracks",
                    color = InkSecondary,
                    fontSize = 11.sp,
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
            ObsidianCard {
                Text(
                    text = "Import or select a clip to configure fade curve & sidechain ducking",
                    color = InkSecondary,
                    fontSize = 11.sp,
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
    ObsidianCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = track.name.ifBlank { track.trackId },
                color = InkPrimary,
                fontSize = 12.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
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
            minTouchTarget = minTouchTarget,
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
            minTouchTarget = minTouchTarget,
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
    ObsidianCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Clip audio",
                color = InkPrimary,
                fontSize = 12.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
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
            minTouchTarget = minTouchTarget,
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
            minTouchTarget = minTouchTarget,
        )
        MixerSliderRow(
            label = "Fade In",
            value = clip.fadeInUs / 1_000_000f,
            valueRange = 0f..5f,
            format = { "%.1f s".format(it) },
            onFinished = { onClipAudioChange(clip.clipId, clip.audio.copy(fadeInUs = (it * 1_000_000f).toLong())) },
            minTouchTarget = minTouchTarget,
        )
        MixerSliderRow(
            label = "Fade Out",
            value = clip.fadeOutUs / 1_000_000f,
            valueRange = 0f..5f,
            format = { "%.1f s".format(it) },
            onFinished = { onClipAudioChange(clip.clipId, clip.audio.copy(fadeOutUs = (it * 1_000_000f).toLong())) },
            minTouchTarget = minTouchTarget,
        )
        val ducking = clipDuckingByClipId[clip.clipId] ?: ClipAudioDuckingConfig()
        Text(
            text = "Fade Curve",
            color = InkSecondary,
            fontSize = 10.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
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
            color = InkSecondary,
            fontSize = 10.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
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

@Composable
private fun MasterBusCard(
    master: AudioBusSpec,
    vuSnapshot: StateFlow<AudioVuSnapshot>?,
    onMasterChange: (AudioBusSpec) -> Unit,
    minTouchTarget: Dp,
) {
    ObsidianCard {
        Text(
            text = "Master",
            color = InkPrimary,
            fontSize = 12.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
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
            minTouchTarget = minTouchTarget,
        )
        MixerSliderRow(
            label = "Low 200 Hz",
            value = master.eqLowDb,
            valueRange = -12f..12f,
            format = { "${it.toInt()} dB" },
            onFinished = { onMasterChange(master.copy(eqLowDb = it)) },
            minTouchTarget = minTouchTarget,
        )
        MixerSliderRow(
            label = "Mid 1 kHz",
            value = master.eqMidDb,
            valueRange = -12f..12f,
            format = { "${it.toInt()} dB" },
            onFinished = { onMasterChange(master.copy(eqMidDb = it)) },
            minTouchTarget = minTouchTarget,
        )
        MixerSliderRow(
            label = "High 4 kHz",
            value = master.eqHighDb,
            valueRange = -12f..12f,
            format = { "${it.toInt()} dB" },
            onFinished = { onMasterChange(master.copy(eqHighDb = it)) },
            minTouchTarget = minTouchTarget,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                minTouchTarget = minTouchTarget,
            )
            MixerSliderRow(
                label = "Ratio",
                value = master.compressorRatio,
                valueRange = 1f..20f,
                format = { "${it.toInt()}:1" },
                onFinished = { onMasterChange(master.copy(compressorRatio = it)) },
                minTouchTarget = minTouchTarget,
            )
        }
    }
}

@Composable
private fun VuBarLeaf(
    vuSnapshot: StateFlow<AudioVuSnapshot>?,
    trackIndex: Int,
    master: Boolean,
) {
    var snap by remember { mutableStateOf<AudioVuSnapshot?>(null) }
    androidx.compose.runtime.LaunchedEffect(vuSnapshot) {
        vuSnapshot?.collect { snap = it }
    }
    val peak =
        snap?.let { if (master) it.masterPeak else it.trackPeaks.getOrElse(trackIndex) { 0f } } ?: 0f
    Canvas(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(8.dp)
                .semantics { contentDescription = if (master) "Master level" else "Track level" },
    ) {
        drawRect(color = Color(0xFF1A1E28), size = size)
        val frac = peak.coerceIn(0f, 1f)
        if (frac > 0f) {
            drawRect(
                color = if (frac > 0.85f) KinetixDanger else KinetixCyan,
                topLeft = Offset.Zero,
                size = Size(size.width * frac, size.height),
            )
        }
    }
}

@Composable
private fun MixerSliderRow(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    format: (Float) -> String,
    onFinished: (Float) -> Unit,
    minTouchTarget: Dp,
) {
    var local by remember(value) { mutableFloatStateOf(value) }
    Row(
        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = minTouchTarget),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = label,
            color = InkSecondary,
            fontSize = 10.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Box(modifier = Modifier.weight(1f)) {
            Slider(
                value = local,
                onValueChange = { local = it },
                onValueChangeFinished = { onFinished(local) },
                valueRange = valueRange,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = minTouchTarget)
                        .semantics { contentDescription = label },
            )
        }
        Text(
            text = format(local),
            color = InkPrimary,
            fontSize = 10.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
        )
    }
}

@Composable
private fun MixerToggleButton(
    label: String,
    active: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
    minTouchTarget: Dp,
) {
    Box(
        modifier =
            Modifier
                .defaultMinSize(minWidth = minTouchTarget, minHeight = minTouchTarget)
                .clip(RoundedCornerShape(8.dp))
                .background(if (active) KinetixCyan else Color(0xFF11141B))
                .border(1.dp, if (active) KinetixCyan else ObsidianHairline, RoundedCornerShape(8.dp))
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { this.contentDescription = contentDescription }
                .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (active) Color(0xFF06222B) else InkPrimary,
            fontSize = 11.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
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
    Box(
        modifier =
            Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(if (selected) Color(0xFF102E36) else Color(0xFF11141B))
                .border(
                    width = if (selected) 2.dp else 1.dp,
                    color = if (selected) KinetixCyan else ObsidianHairline,
                    shape = RoundedCornerShape(8.dp),
                ).clickable(role = Role.Button, onClick = onClick)
                .semantics {
                    this.contentDescription = contentDescription
                    this.selected = selected
                    stateDescription = if (selected) "Selected" else "Not selected"
                }.padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (selected) "✓ $label" else label,
            color = if (selected) KinetixCyan else InkPrimary,
            fontSize = 11.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = 2,
            softWrap = true,
        )
    }
}

@Composable
private fun MixerActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    minTouchTarget: Dp = 44.dp,
) {
    Box(
        modifier =
            modifier
                .defaultMinSize(minHeight = minTouchTarget)
                .clip(RoundedCornerShape(8.dp))
                .background(if (accent) KinetixCyan else Color(0xFF11141B))
                .border(1.dp, ObsidianHairline, RoundedCornerShape(8.dp))
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (accent) Color(0xFF06222B) else InkPrimary,
            fontSize = 12.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
