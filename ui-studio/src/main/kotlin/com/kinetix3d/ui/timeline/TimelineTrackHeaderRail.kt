package com.kinetix3d.ui.timeline

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.model.TrackType
import com.kinetix3d.ui.StudioFormFactor
import com.kinetix3d.ui.TimelineTrackUi
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioIcons

/** Top-left corner cell: >= 44.dp rail collapse toggle on narrow portrait, else the TRACKS caption. */
@Composable
internal fun TimelineTrackRailCornerCell(
    headerWidth: Dp,
    showCollapseToggle: Boolean,
    railCollapsed: Boolean,
    onToggleRailCollapsed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    Box(modifier = modifier, contentAlignment = Alignment.CenterStart) {
        when {
            showCollapseToggle && headerWidth < 60.dp ->
                Box(
                    modifier =
                        Modifier.defaultMinSize(44.dp, 44.dp).semantics {
                            contentDescription = if (railCollapsed) "Expand track rail" else "Collapse track rail"
                        }.clickable(role = Role.Button) { onToggleRailCollapsed() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (railCollapsed) StudioIcons.ArrowRight else StudioIcons.ArrowDown,
                        null,
                        tint = colors.inkSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            headerWidth >= 60.dp ->
                Text(
                    "TRACKS",
                    color = colors.inkSecondary,
                    fontSize = 9.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 8.dp),
                )
        }
    }
}

/** Adaptive track header rail sharing [verticalScrollState] with the clip canvas. */
@Composable
internal fun TimelineTrackHeaderRail(
    tracks: List<TimelineTrackUi>,
    trackHeight: Dp,
    headerWidth: Dp,
    verticalScrollState: ScrollState,
    formFactor: StudioFormFactor = StudioFormFactor.STANDARD_PORTRAIT,
    isTrackLockedProvider: (String) -> Boolean = { false }, isTrackShyProvider: (String) -> Boolean = { false },
    onDeleteTrack: ((String) -> Unit)? = null,
    onToggleTrackMute: (String) -> Unit = {}, onToggleTrackSolo: (String) -> Unit = {},
    onToggleTrackLock: (String) -> Unit = {}, onToggleTrackShy: (String) -> Unit = {},
    onReorderTrack: (Int, Int) -> Unit = { _, _ -> },
    lockIcon: ImageVector = StudioIcons.EyeClosed, unlockIcon: ImageVector = StudioIcons.EyeOpen,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    val expandedRail =
        formFactor == StudioFormFactor.TABLET_LANDSCAPE ||
            formFactor == StudioFormFactor.DESKTOP_EXPANDED ||
            headerWidth >= 120.dp
    val actions =
        TrackRailActions(
            onDeleteTrack, onToggleTrackMute, onToggleTrackSolo, onToggleTrackLock,
            onToggleTrackShy, onReorderTrack, lockIcon, unlockIcon,
        )
    Column(modifier = modifier.clipToBounds().verticalScroll(verticalScrollState)) {
        tracks.forEachIndexed { index, track ->
            TrackRow(
                track = track,
                trackCount = tracks.size,
                trackHeight = trackHeight,
                rowColor = if (index % 2 == 0) colors.surfaceElevated else colors.surfaceChrome,
                index = index,
                prevTrackType = tracks.getOrNull(index - 1)?.type,
                nextTrackType = tracks.getOrNull(index + 1)?.type,
                locked = isTrackLockedProvider(track.trackId),
                shy = isTrackShyProvider(track.trackId),
                expandedRail = expandedRail,
                actions = actions,
            )
        }
    }
}

private class TrackRailActions(
    val onDeleteTrack: ((String) -> Unit)?,
    val onToggleTrackMute: (String) -> Unit,
    val onToggleTrackSolo: (String) -> Unit,
    val onToggleTrackLock: (String) -> Unit,
    val onToggleTrackShy: (String) -> Unit,
    val onReorderTrack: (Int, Int) -> Unit,
    val lockIcon: ImageVector,
    val unlockIcon: ImageVector,
)

private class MenuEntry(
    val label: String,
    val icon: ImageVector,
    val enabled: Boolean = true,
    val alpha: Float = 1f,
    val tint: Color? = null,
    val testTag: String? = null,
    val action: () -> Unit,
)

@Composable
private fun TrackRow(
    track: TimelineTrackUi,
    trackCount: Int,
    trackHeight: Dp,
    rowColor: Color,
    index: Int,
    prevTrackType: String?,
    nextTrackType: String?,
    locked: Boolean,
    shy: Boolean,
    expandedRail: Boolean,
    actions: TrackRailActions,
) {
    val colors = LocalKinetixColors.current
    var menuOpen by remember { mutableStateOf(false) }
    val cellModifier =
        if (expandedRail) {
            Modifier
        } else {
            Modifier
                .testTag("track_header_${track.trackId}")
                .semantics { contentDescription = trackOptionsDescription(track, locked, shy) }
                .clickable(role = Role.Button) { menuOpen = true }
        }
    Box {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(trackHeight)
                    .defaultMinSize(minHeight = 44.dp)
                    .background(rowColor)
                    .then(cellModifier)
                    .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f)) { TrackBadge(track = track) }
            if (expandedRail) {
                RailIconButton(
                    icon = if (track.isMuted) StudioIcons.VolumeOff else StudioIcons.VolumeUp,
                    description = if (track.isMuted) "Unmute ${track.name}" else "Mute ${track.name}",
                    onClick = { actions.onToggleTrackMute(track.trackId) },
                    tint = if (track.isMuted) colors.semanticWarn else null,
                )
                RailIconButton(
                    icon = if (locked) actions.lockIcon else actions.unlockIcon,
                    description = if (locked) "Unlock ${track.name}" else "Lock ${track.name}",
                    onClick = { actions.onToggleTrackLock(track.trackId) },
                    tint = if (locked) colors.semanticDanger else null,
                )
                RailIconButton(
                    icon = StudioIcons.MoreVert,
                    description = trackOptionsDescription(track, locked, shy),
                    onClick = { menuOpen = true },
                    modifier = Modifier.testTag("track_header_${track.trackId}"),
                )
            } else {
                StatusPips(track = track, locked = locked, shy = shy)
            }
        }
        val entries =
            buildList {
                if (!expandedRail) {
                    val muteIcon = if (track.isMuted) StudioIcons.VolumeOff else StudioIcons.VolumeUp
                    val soloTint = if (track.isSolo) colors.accentPrimary else null
                    val lockEntryIcon = if (locked) actions.unlockIcon else actions.lockIcon
                    val muteLabel = if (track.isMuted) "Unmute" else "Mute"
                    val soloLabel = if (track.isSolo) "Unsolo" else "Solo"
                    val lockLabel = if (locked) "Unlock Track" else "Lock Track"
                    add(MenuEntry(muteLabel, muteIcon) { actions.onToggleTrackMute(track.trackId) })
                    add(MenuEntry(soloLabel, StudioIcons.Check, tint = soloTint) {
                        actions.onToggleTrackSolo(track.trackId)
                    })
                    add(MenuEntry(lockLabel, lockEntryIcon) { actions.onToggleTrackLock(track.trackId) })
                }
                val shyIcon = if (shy) StudioIcons.EyeOpen else StudioIcons.EyeClosed
                val shyLabel = if (shy) "Show Track" else "Hide Track"
                add(MenuEntry(shyLabel, shyIcon) { actions.onToggleTrackShy(track.trackId) })
                add(
                    MenuEntry(
                        "Move Up",
                        StudioIcons.ArrowUp,
                        enabled = index > 0 && prevTrackType == track.type,
                    ) {
                        actions.onReorderTrack(index, index - 1)
                    },
                )
                add(
                    MenuEntry(
                        "Move Down",
                        StudioIcons.ArrowDown,
                        enabled = index < trackCount - 1 && nextTrackType == track.type,
                    ) {
                        actions.onReorderTrack(index, index + 1)
                    },
                )
                actions.onDeleteTrack?.let { deleteAction ->
                    val canDelete = trackCount > 1 && !locked
                    val suffix = if (locked) " (Locked)" else if (trackCount <= 1) " (Last)" else ""
                    add(
                        MenuEntry(
                            label = "Delete Track$suffix",
                            icon = StudioIcons.Delete,
                            alpha = if (canDelete) 1f else 0.38f,
                            tint = colors.semanticDanger,
                            testTag = "track_delete_${track.trackId}",
                        ) { deleteAction.invoke(track.trackId) },
                    )
                }
            }
        TrackOptionsMenu(expanded = menuOpen, onDismiss = { menuOpen = false }, entries = entries)
    }
}

@Composable
private fun TrackOptionsMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    entries: List<MenuEntry>,
) {
    val colors = LocalKinetixColors.current
    DropdownMenu(expanded, onDismiss, Modifier.semantics { testTagsAsResourceId = true }) {
        entries.forEach { entry ->
            val entryTint = entry.tint ?: colors.inkSecondary
            DropdownMenuItem(
                text = { Text(entry.label, color = colors.inkPrimary, fontSize = 12.sp, maxLines = 1) },
                leadingIcon = { Icon(entry.icon, null, tint = entryTint, modifier = Modifier.size(18.dp)) },
                onClick = {
                    onDismiss()
                    entry.action()
                },
                enabled = entry.enabled,
                modifier =
                    Modifier
                        .heightIn(min = 44.dp)
                        .alpha(if (entry.enabled) entry.alpha else 0.38f)
                        .trackMenuTag(entry.testTag, entry.label),
            )
        }
    }
}
@Composable
private fun RailIconButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color? = null,
) {
    val colors = LocalKinetixColors.current
    Box(
        modifier =
            modifier
                .defaultMinSize(44.dp, 44.dp)
                .semantics { contentDescription = description }
                .clickable(role = Role.Button) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint ?: colors.inkSecondary, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun TrackBadge(track: TimelineTrackUi, modifier: Modifier = Modifier) {
    val colors = LocalKinetixColors.current
    val badgeColor =
        when (track.type) {
            TrackType.AUDIO.name -> colors.semanticSuccess
            TrackType.FOLDER.name -> colors.trackFx
            else -> colors.accentPrimary
        }
    Text(
        text = track.name,
        color = badgeColor,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

@Composable
private fun StatusPips(track: TimelineTrackUi, locked: Boolean, shy: Boolean) {
    val colors = LocalKinetixColors.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(1.dp)) {
        if (track.isMuted) StatusPip(colors.semanticWarn)
        if (track.isSolo) StatusPip(colors.accentPrimary)
        if (locked) StatusPip(colors.semanticDanger)
        if (shy) StatusPip(colors.inkMuted)
    }
}

@Composable
private fun StatusPip(color: Color) {
    Box(modifier = Modifier.size(3.dp).background(color, CircleShape))
}
private fun trackOptionsDescription(track: TimelineTrackUi, locked: Boolean, shy: Boolean): String =
    buildString {
        append(track.name).append(" track options")
        if (track.isMuted) append(", muted")
        if (track.isSolo) append(", soloed")
        if (locked) append(", locked")
        if (shy) append(", hidden")
    }

private fun Modifier.trackMenuTag(tag: String?, label: String): Modifier =
    if (tag == null) this else testTag(tag).semantics { contentDescription = label }
