/* Kinetix3D Studio - ui-studio: unified OLED transport bar. */

package com.kinetix3d.ui.timeline

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.model.TrackType
import com.kinetix3d.ui.StudioFormFactor
import com.kinetix3d.ui.frameDurationUs
import com.kinetix3d.ui.quantizeTimecodeUs
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.studioTimecodeStyle
import java.util.Locale

private val CompactTransportBreakpoint = 400.dp

/**
 * Unified single-row OLED transport. Play and the tappable timecode badge are
 * always first so the badge is never pushed off-screen at 320.dp; secondary
 * tools scroll horizontally and the zoom group stays right-anchored.
 */
@Composable
internal fun TimelineTransportBar(
    isPlaying: Boolean,
    onPlayingChange: (Boolean) -> Unit,
    playheadUsProvider: () -> Long,
    durationUs: Long,
    onPlayheadChange: (Long) -> Unit,
    pxPerSecond: Float,
    onZoomTo: (Float) -> Unit,
    onZoomFit: () -> Unit,
    projectFps: Double = 60.0,
    selectedClipId: String? = null,
    onSplitClip: (String) -> Unit = {},
    onSplitAll: () -> Unit = {},
    onAddMarker: () -> Unit = {},
    muted: Boolean = false,
    onMutedChange: (Boolean) -> Unit = {},
    rippleMode: Boolean = false,
    onToggleRippleMode: (() -> Unit)? = null,
    syncLock: Boolean = false,
    onToggleSyncLock: (() -> Unit)? = null,
    snapEnabled: Boolean = false,
    onToggleSnap: (() -> Unit)? = null,
    loopEnabled: Boolean = false,
    onToggleLoop: (() -> Unit)? = null,
    onAddTrack: ((TrackType) -> Unit)? = null,
    formFactor: StudioFormFactor = StudioFormFactor.STANDARD_PORTRAIT,
    compactChrome: Boolean = false,
    snapIcon: ImageVector = StudioIcons.Check,
    loopIcon: ImageVector = StudioIcons.Reset,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    val currentPlayhead by rememberUpdatedState(playheadUsProvider)
    val stepUs = frameDurationUs(projectFps)
    BoxWithConstraints(modifier = modifier.fillMaxWidth().height(44.dp).background(colors.surfaceChrome)) {
        val compact = maxWidth < CompactTransportBreakpoint
        val badgeCompact = compact || compactChrome || formFactor == StudioFormFactor.PHONE_LANDSCAPE
        val step: (Int) -> Unit = { direction ->
            if (isPlaying) onPlayingChange(false)
            onPlayheadChange((currentPlayhead() + direction * stepUs).coerceIn(0L, durationUs.coerceAtLeast(0L)))
        }
        @Composable
        fun ZoomButton(icon: ImageVector, tag: String, description: String, onClick: () -> Unit) {
            TransportIconButton(icon, description, modifier = Modifier.testTag(tag), onClick = onClick)
        }
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TransportPlayButton(isPlaying = isPlaying, onPlayingChange = onPlayingChange)
            TransportTimecodeBadge(playheadUsProvider, durationUs, projectFps, isPlaying, badgeCompact)
            Row(
                modifier =
                    Modifier.weight(1f).horizontalScroll(rememberScrollState()).testTag("timeline_transport_strip"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (compact) {
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        ZoomButton(StudioIcons.ZoomOut, "timeline_zoom_out", "Zoom out") { onZoomTo(pxPerSecond - 16f) }
                        ZoomButton(StudioIcons.ZoomIn, "timeline_zoom_in", "Zoom in") { onZoomTo(pxPerSecond + 16f) }
                    }
                }
                TransportIconButton(StudioIcons.SkipPrevious, "Step back 1 frame") { step(-1) }
                TransportIconButton(StudioIcons.SkipNext, "Step forward 1 frame") { step(1) }
                TransportIconButton(
                    if (muted) StudioIcons.VolumeOff else StudioIcons.VolumeUp,
                    if (muted) "Unmute timeline playback" else "Mute timeline playback",
                    active = muted,
                    isToggle = true,
                    tint = if (muted) colors.semanticWarn else null,
                ) { onMutedChange(!muted) }
                if (onToggleRippleMode != null) {
                    TransportTextToggle("Ripple", rippleMode, "Ripple edit", onToggleRippleMode)
                }
                if (rippleMode && onToggleSyncLock != null) {
                    TransportTextToggle("Sync", syncLock, "Sync lock", onToggleSyncLock)
                }
                TransportIconButton(
                    StudioIcons.Scissors,
                    if (selectedClipId != null) "Split clip" else "Split all tracks",
                ) { if (selectedClipId != null) onSplitClip(selectedClipId) else onSplitAll() }
                TransportIconButton(StudioIcons.MarkerFlag, "Add marker", onClick = onAddMarker)
                if (onToggleSnap != null) {
                    val snapDesc = if (snapEnabled) "Magnetic snap on" else "Magnetic snap off"
                    TransportIconButton(
                        snapIcon,
                        snapDesc,
                        active = snapEnabled,
                        isToggle = true,
                        onClickLabel = "Toggle magnetic snap",
                        onClick = onToggleSnap,
                    )
                }
                if (onToggleLoop != null) {
                    val loopDesc = if (loopEnabled) "Loop in/out on" else "Loop in/out off"
                    TransportIconButton(
                        loopIcon,
                        loopDesc,
                        active = loopEnabled,
                        isToggle = true,
                        onClickLabel = "Toggle loop in/out",
                        onClick = onToggleLoop,
                    )
                }
                if (onAddTrack != null) TransportAddTrackMenu(onAddTrack = onAddTrack)
            }
            if (compact) {
                ZoomButton(StudioIcons.FitScreen, "timeline_zoom_fit", "Fit timeline", onZoomFit)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    ZoomButton(StudioIcons.ZoomOut, "timeline_zoom_out", "Zoom out") { onZoomTo(pxPerSecond - 16f) }
                    ZoomButton(StudioIcons.FitScreen, "timeline_zoom_fit", "Fit timeline", onZoomFit)
                    ZoomButton(StudioIcons.ZoomIn, "timeline_zoom_in", "Zoom in") { onZoomTo(pxPerSecond + 16f) }
                }
            }
        }
    }
}

@Composable
private fun TransportPlayButton(isPlaying: Boolean, onPlayingChange: (Boolean) -> Unit) {
    val colors = LocalKinetixColors.current
    Box(
        modifier =
            Modifier.defaultMinSize(44.dp, 44.dp).size(44.dp).clip(CircleShape)
                .background(if (isPlaying) colors.accentPrimary else colors.surfaceControl)
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (isPlaying) "Pause playback" else "Start playback",
                ) { onPlayingChange(!isPlaying) },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (isPlaying) StudioIcons.Pause else StudioIcons.PlayArrow,
            contentDescription = if (isPlaying) "Pause" else "Play",
            tint = if (isPlaying) colors.onAccent else colors.accentPrimary,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun TransportIconButton(
    icon: ImageVector,
    description: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    tint: Color? = null,
    isToggle: Boolean = false,
    onClickLabel: String = description,
    onClick: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    Box(
        modifier =
            modifier.defaultMinSize(44.dp, 44.dp).clip(RoundedCornerShape(10.dp))
                .background(if (active) colors.accentSoft else Color.Transparent)
                .semantics {
                    contentDescription = description
                    if (isToggle) selected = active
                }.clickable(role = Role.Button, onClickLabel = onClickLabel) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        val iconTint = tint ?: if (active) colors.accentPrimary else colors.inkSecondary
        Icon(icon, null, tint = iconTint, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun TransportTextToggle(label: String, active: Boolean, descriptionPrefix: String, onClick: () -> Unit) {
    val colors = LocalKinetixColors.current
    Box(
        modifier =
            Modifier.defaultMinSize(44.dp, 44.dp).clip(RoundedCornerShape(10.dp))
                .background(if (active) colors.accentSoft else Color.Transparent)
                .semantics {
                    contentDescription = "$descriptionPrefix ${if (active) "on" else "off"}"
                    selected = active
                }
                .clickable(role = Role.Button, onClickLabel = "Toggle $descriptionPrefix") { onClick() }
                .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (active) colors.accentPrimary else colors.inkSecondary,
            fontSize = 11.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
    }
}

@Composable
private fun TransportAddTrackMenu(onAddTrack: (TrackType) -> Unit) {
    val colors = LocalKinetixColors.current
    var expanded by remember { mutableStateOf(false) }
    Box {
        TransportIconButton(
            StudioIcons.Add, "Add track", modifier = Modifier.testTag("timeline_add_track"),
        ) { expanded = true }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.semantics { testTagsAsResourceId = true },
        ) {
            TrackMenuEntry("Add Video Track", "timeline_add_video_track", colors.inkPrimary) {
                expanded = false
                onAddTrack(TrackType.VIDEO)
            }
            TrackMenuEntry("Add Audio Track", "timeline_add_audio_track", colors.inkPrimary) {
                expanded = false
                onAddTrack(TrackType.AUDIO)
            }
        }
    }
}

@Composable
private fun TrackMenuEntry(label: String, tag: String, color: Color, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label, color = color, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        onClick = onClick,
        modifier = Modifier.heightIn(min = 44.dp).testTag(tag),
    )
}

@Composable
private fun TransportTimecodeBadge(
    playheadUsProvider: () -> Long,
    durationUs: Long,
    projectFps: Double,
    isPlaying: Boolean,
    compact: Boolean,
) {
    val colors = LocalKinetixColors.current
    val currentProvider by rememberUpdatedState(playheadUsProvider)
    val quantizedUs by remember(isPlaying) { derivedStateOf { quantizeTimecodeUs(currentProvider(), isPlaying) } }
    var showFrames by remember { mutableStateOf(false) }
    val text =
        remember(quantizedUs, showFrames, projectFps, durationUs, compact) {
            val head = formatTransportTimecode(quantizedUs, projectFps, showFrames)
            if (compact) head else "$head / ${formatTransportTimecode(durationUs, projectFps, showFrames)}"
        }
    Box(
        modifier =
            Modifier.then(if (compact) Modifier.height(36.dp) else Modifier.defaultMinSize(minHeight = 44.dp))
                .clip(RoundedCornerShape(6.dp)).background(colors.surfaceElevated)
                .clickable(role = Role.Button, onClickLabel = "Toggle frames timecode") { showFrames = !showFrames }
                .padding(horizontal = if (compact) 6.dp else 10.dp, vertical = if (compact) 2.dp else 5.dp)
                .semantics(mergeDescendants = true) {}.testTag("timeline_timecode_badge"),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = studioTimecodeStyle(),
            color = colors.accentPrimary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
    }
}

private fun formatTransportTimecode(us: Long, fps: Double, showFrames: Boolean): String {
    val clamped = us.coerceAtLeast(0L)
    val totalMs = clamped / 1_000L
    val minutes = totalMs / 60_000L
    val seconds = (totalMs / 1_000L) % 60L
    return if (showFrames) {
        val safeFps = if (fps.isFinite() && fps > 0.0) fps else 60.0
        val frame = ((clamped % 1_000_000L) * safeFps / 1_000_000.0).toInt().coerceAtLeast(0)
        String.format(Locale.US, "%02d:%02d:%02d", minutes, seconds, frame)
    } else {
        String.format(Locale.US, "%02d:%02d.%03d", minutes, seconds, totalMs % 1_000L)
    }
}
