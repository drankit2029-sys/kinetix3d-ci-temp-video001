package com.kinetix3d.ui.screenshots

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.ui.AppearanceSettingsCard
import com.kinetix3d.ui.PermissionGuideOverlay
import com.kinetix3d.ui.PermissionGuideState
import com.kinetix3d.ui.PermissionKind
import com.kinetix3d.ui.PermissionPromptStage
import com.kinetix3d.ui.StudioHudTouchSlot
import com.kinetix3d.ui.TimelineTrackTone
import com.kinetix3d.ui.colorFor
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioBottomSheet
import com.kinetix3d.ui.theme.StudioCapsuleSlider
import com.kinetix3d.ui.theme.StudioCollapsibleSection
import com.kinetix3d.ui.theme.StudioDialog
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.StudioThemeId
import com.kinetix3d.ui.workspace.WorkspaceBspController
import com.kinetix3d.ui.workspace.WorkspaceBspRenderer
import com.kinetix3d.ui.workspace.WorkspacePaneType

/*
 * TASK-012D WS-E Tier-1 Roborazzi fixtures.
 *
 * Every fixture is deterministic pure Kotlin/Compose: no SurfaceView,
 * Filament, MediaCodec, engine or real project state is touched, so the
 * goldens render identically on a plain JVM under Robolectric.
 */

/** Applies the 3-theme design system, optional font scale and Reduce Motion around a fixture. */
@Composable
fun ScreenshotSurface(
    themeId: StudioThemeId,
    fontScale: Float = 1f,
    reduceMotion: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    KinetixTheme(themeId = themeId, reduceMotionOverride = reduceMotion) {
        val density = LocalDensity.current
        CompositionLocalProvider(
            LocalDensity provides Density(density = density.density, fontScale = fontScale),
        ) {
            Box(
                modifier = Modifier.fillMaxSize().background(LocalKinetixColors.current.canvas),
                content = content,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// BSP workspace fixtures
// ---------------------------------------------------------------------------

/** Full BSP renderer wired to the real controller with deterministic pane content. */
@Composable
fun BspWorkspaceFixture(controller: WorkspaceBspController) {
    WorkspaceBspRenderer(controller = controller) { leaf, modifier ->
        BspPaneFixture(type = leaf.type, modifier = modifier)
    }
}

@Composable
fun BspPaneFixture(
    type: WorkspacePaneType,
    modifier: Modifier,
) {
    val colors = LocalKinetixColors.current
    Column(
        modifier = modifier.fillMaxSize().background(colors.canvas).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = StudioIcons.WorkspaceGrid,
                contentDescription = null,
                tint = colors.accentPrimary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = type.displayTitle,
                color = colors.inkPrimary,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.weight(1f))
            ObsidianPillBadge(text = type.shortLabel, statusColor = colors.accentPrimary)
        }
        when (type) {
            WorkspacePaneType.VIEWPORT -> ViewportPaneFixture()
            WorkspacePaneType.TIMELINE -> TimelinePaneFixture()
            WorkspacePaneType.INSPECTOR_FX -> InspectorPaneFixture()
            WorkspacePaneType.AUDIO_MIXER -> MixerPaneFixture()
            else -> GenericPaneFixture(type)
        }
    }
}

@Composable
private fun ColumnScope.ViewportPaneFixture() {
    val colors = LocalKinetixColors.current
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                .background(
                    Brush.linearGradient(
                        listOf(colors.accentSoft, colors.surfaceControl, colors.canvas),
                    ),
                ),
    ) {
        Text(
            text = "Live Viewport · 24 fps",
            color = colors.inkPrimary,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.align(Alignment.TopStart).padding(10.dp),
        )
        Row(
            modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            StudioHudTouchSlot(
                shape = CircleShape,
                containerColor = colors.ctaBackground,
                contentDescription = "HUD Play",
                onClick = {},
                visualHeight = 30.dp,
            ) {
                Icon(
                    imageVector = StudioIcons.PlayArrow,
                    contentDescription = null,
                    tint = colors.ctaInk,
                    modifier = Modifier.size(16.dp),
                )
            }
            StudioHudTouchSlot(
                shape = RoundedCornerShape(StudioShapeTokens.radiusPill),
                containerColor = colors.glassSurface,
                contentDescription = "HUD Mask",
                onClick = {},
                visualHeight = 30.dp,
                visualMinWidth = 40.dp,
            ) {
                Text("Mask", color = colors.inkPrimary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
            }
            Text(
                text = "00:04.512",
                color = colors.inkPrimary,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}

@Composable
private fun ColumnScope.TimelinePaneFixture() {
    val colors = LocalKinetixColors.current
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                .background(colors.surfaceChrome)
                .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            repeat(16) { index ->
                Box(
                    Modifier
                        .weight(1f)
                        .height(if (index % 4 == 0) 8.dp else 4.dp)
                        .background(if (index % 4 == 0) colors.inkMuted else colors.surfaceHover),
                )
            }
        }
        TimelineTrackRow(TimelineTrackTone.VIDEO, "Interview_A.mp4", 0.55f)
        TimelineTrackRow(TimelineTrackTone.STAGE_3D, "Stage 3D", 0.32f)
        TimelineTrackRow(TimelineTrackTone.FX, "Color Grade", 0.24f)
        TimelineTrackRow(TimelineTrackTone.AUDIO, "VO.wav", 0.68f)
    }
}

@Composable
fun TimelineTrackRow(
    tone: TimelineTrackTone,
    label: String,
    clipFraction: Float,
) {
    val colors = LocalKinetixColors.current
    Row(
        modifier = Modifier.fillMaxWidth().height(26.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(Modifier.width(4.dp).fillMaxHeight().background(tone.colorFor(colors)))
        Box(
            modifier =
                Modifier
                    .weight(clipFraction)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                    .background(tone.colorFor(colors).copy(alpha = 0.55f))
                    .padding(horizontal = 6.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(label, color = colors.inkPrimary, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
        Spacer(Modifier.weight(1f - clipFraction))
        Box(Modifier.width(2.dp).height(8.dp).background(colors.surfaceHover))
    }
}

@Composable
private fun ColumnScope.InspectorPaneFixture() {
    Column(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        StudioCollapsibleSection(title = "FX Stack", activeCount = 2, initiallyExpanded = true) {
            StudioCapsuleSlider("Exposure", 0.35f, -2f..2f, "+0.35", {}, {})
            StudioCapsuleSlider("Contrast", 1.12f, 0f..2f, "1.12", {}, {})
        }
        StudioCollapsibleSection(title = "Blend Mode", initiallyExpanded = false, statusText = "Normal") {}
    }
}

@Composable
private fun ColumnScope.MixerPaneFixture() {
    Column(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        VuMeterFixture()
        StudioCapsuleSlider("Low", 3f, -12f..12f, "+3 dB", {}, {}, defaultValue = 0f)
        StudioCapsuleSlider("Mid", -2f, -12f..12f, "-2 dB", {}, {}, defaultValue = 0f)
    }
}

@Composable
private fun ColumnScope.GenericPaneFixture(type: WorkspacePaneType) {
    val colors = LocalKinetixColors.current
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                .background(colors.surfaceElevated)
                .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = type.displayTitle,
            color = colors.inkPrimary,
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = "Deterministic Tier-1 fixture · no SurfaceView",
            color = colors.inkSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(3) { index ->
                Box(
                    Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                        .background(if (index == 0) colors.surfaceControl else colors.surfaceHover),
                )
            }
        }
        StudioCapsuleSlider("Amount", 42f, 0f..100f, "42", {}, {})
    }
}

// ---------------------------------------------------------------------------
// Hierarchical effects tab
// ---------------------------------------------------------------------------

@Composable
fun EffectsHierarchyFixture() {
    Column(
        modifier = Modifier.fillMaxSize().padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ObsidianSegmentedBar(
            items = listOf("FX & Color", "Trackpad", "Mask"),
            selectedIndex = 0,
            onSelect = {},
            equalWeight = true,
        )
        StudioCollapsibleSection(title = "FX Stack", activeCount = 3, initiallyExpanded = true) {
            StudioCapsuleSlider("Exposure", 0.35f, -2f..2f, "+0.35", {}, {})
            StudioCapsuleSlider("Contrast", 1.12f, 0f..2f, "1.12", {}, {})
            StudioCapsuleSlider("Saturation", 62f, 0f..100f, "62", {}, {})
            StudioCapsuleSlider("Temperature", -1200f, -4000f..4000f, "-1200 K", {}, {})
        }
        StudioCollapsibleSection(title = "Blend Mode", initiallyExpanded = false, statusText = "Normal") {}
        StudioCollapsibleSection(title = "AI Tracking & Cutout", initiallyExpanded = false, statusText = "Off") {}
        StudioCollapsibleSection(title = "Audio Reactive", initiallyExpanded = false, statusText = "BPM 124") {}
        StudioCollapsibleSection(
            title = "Clip Timing & Transition",
            initiallyExpanded = false,
            statusText = "1.0x · Cut",
        ) {}
        StudioCollapsibleSection(title = "3D Particles", initiallyExpanded = false, statusText = "Active") {}
    }
}

// ---------------------------------------------------------------------------
// Timeline + contextual clip bar + anchored add menu
// ---------------------------------------------------------------------------

@Composable
fun TimelineClipBarFixture() {
    val colors = LocalKinetixColors.current
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().weight(1f).padding(8.dp)) {
            TimelinePaneFixtureStandalone()
        }
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(colors.surfaceChrome)
                    .padding(horizontal = 4.dp, vertical = 2.dp)
                    .semantics { contentDescription = "Contextual Clip Bar" },
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ClipBarChip("Split", StudioIcons.Scissors)
            ClipBarChip("FX", StudioIcons.Sliders)
            ClipBarChip("Color", StudioIcons.Layers)
            ClipBarChip("Audio", StudioIcons.VolumeUp)
            ClipBarChip("Speed", StudioIcons.SkipNext)
            ClipBarChip("Delete", StudioIcons.Undo)
            Box {
                ClipBarChip("Add", StudioIcons.ArrowRight)
                DropdownMenu(expanded = true, onDismissRequest = {}) {
                    listOf(
                        "Media Pool",
                        "Node Studio",
                        "Curve Editor",
                        "Audio Mixer",
                        "3D Stage & GLSL",
                    ).forEach { label ->
                        DropdownMenuItem(text = { Text(label) }, onClick = {})
                    }
                }
            }
        }
    }
}

@Composable
fun ClipBarChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
) {
    val colors = LocalKinetixColors.current
    Column(
        modifier =
            Modifier
                .widthIn(min = 48.dp)
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                .clickable {}
                .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = label, tint = colors.inkSecondary, modifier = Modifier.size(16.dp))
        Text(label, color = colors.inkSecondary, fontSize = 9.sp, maxLines = 1)
    }
}

@Composable
private fun TimelinePaneFixtureStandalone() {
    val colors = LocalKinetixColors.current
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                .background(colors.surfaceChrome)
                .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            repeat(16) { index ->
                Box(
                    Modifier
                        .weight(1f)
                        .height(if (index % 4 == 0) 8.dp else 4.dp)
                        .background(if (index % 4 == 0) colors.inkMuted else colors.surfaceHover),
                )
            }
        }
        Spacer(Modifier.weight(1f))
        TimelineTrackRow(TimelineTrackTone.VIDEO, "Interview_A.mp4", 0.55f)
        TimelineTrackRow(TimelineTrackTone.STAGE_3D, "Stage 3D", 0.32f)
        TimelineTrackRow(TimelineTrackTone.FX, "Color Grade", 0.24f)
        TimelineTrackRow(TimelineTrackTone.AUDIO, "VO.wav", 0.68f)
        Spacer(Modifier.weight(1f))
    }
}

// ---------------------------------------------------------------------------
// Audio mixer + VU meter
// ---------------------------------------------------------------------------

@Composable
fun VuMeterFixture() {
    val colors = LocalKinetixColors.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        VuBar(label = "Master · Normal", level = 0.55f)
        VuBar(label = "Master · Clipping", level = 0.96f)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Master", color = colors.inkPrimary, style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.weight(1f))
            ObsidianPillBadge(text = "CLIP", statusColor = colors.vuClip)
        }
    }
}

@Composable
fun VuBar(
    label: String,
    level: Float,
) {
    val colors = LocalKinetixColors.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, color = colors.inkSecondary, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        Box(
            Modifier
                .fillMaxWidth()
                .height(12.dp)
                .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                .background(colors.surfaceControl),
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val fill = size.width * level
                val safeEnd = minOf(fill, size.width * 0.65f)
                drawRect(color = colors.vuSafe, size = Size(safeEnd, size.height))
                if (fill > size.width * 0.65f) {
                    val warnEnd = minOf(fill, size.width * 0.85f)
                    drawRect(
                        color = colors.vuWarn,
                        topLeft = Offset(size.width * 0.65f, 0f),
                        size = Size(warnEnd - size.width * 0.65f, size.height),
                    )
                }
                if (fill > size.width * 0.85f) {
                    drawRect(
                        color = colors.vuClip,
                        topLeft = Offset(size.width * 0.85f, 0f),
                        size = Size(fill - size.width * 0.85f, size.height),
                    )
                }
            }
        }
    }
}

@Composable
fun AudioMixerFixture() {
    val colors = LocalKinetixColors.current
    Column(
        modifier = Modifier.fillMaxSize().padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Audio Mixer", color = colors.inkPrimary, style = MaterialTheme.typography.titleMedium)
        VuMeterFixture()
        listOf("Dialogue", "Music", "SFX").forEachIndexed { index, name ->
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                        .background(colors.surfaceElevated)
                        .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name, color = colors.inkPrimary, style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.weight(1f))
                    ObsidianPillBadge(
                        text = if (index == 0) "SOLO" else "MUTE",
                        statusColor = if (index == 0) colors.semanticWarn else colors.semanticDanger,
                    )
                }
                StudioCapsuleSlider(
                    label = "Volume",
                    value = -6f + index * 2f,
                    valueRange = -24f..12f,
                    formattedValue = "${(-6 + index * 2)} dB",
                    onValueChange = {},
                    onValueChangeFinished = {},
                    defaultValue = 0f,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Compact sheets
// ---------------------------------------------------------------------------

@Composable
fun CompactExportSheetFixture() {
    var show by remember { mutableStateOf(true) }
    StudioBottomSheet(show = show, onDismiss = { show = false }, title = "Export", maxHeightFraction = 0.55f) {
        ObsidianSegmentedBar(
            items = listOf("Video", "Audio", "Image"),
            selectedIndex = 0,
            onSelect = {},
            equalWeight = true,
        )
        StudioCapsuleSlider("Quality", 78f, 0f..100f, "78%", {}, {})
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ObsidianPillBadge(text = "1080p · 30 FPS")
            ObsidianPillBadge(text = "H.264")
            ObsidianPillBadge(text = "WAV 48 KHZ", statusColor = LocalKinetixColors.current.accentPrimary)
        }
        Text(
            text = "Estimating 42 MB · 18 s remaining",
            color = LocalKinetixColors.current.inkSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
        PrimaryCta("Start Export")
    }
}

@Composable
fun CompactColorPickerSheetFixture() {
    var show by remember { mutableStateOf(true) }
    val colors = LocalKinetixColors.current
    StudioBottomSheet(show = show, onDismiss = { show = false }, title = "Color", maxHeightFraction = 0.50f) {
        Row(Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(StudioShapeTokens.radiusSm))) {
            listOf(
                Color(0xFFF07178),
                Color(0xFFF2B866),
                Color(0xFF4ADE80),
                Color(0xFF5E9EFF),
                Color(0xFFD9A76A),
                Color(0xFF9B9187),
            ).forEach { hue -> Box(Modifier.weight(1f).fillMaxHeight().background(hue)) }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(120.dp)
                .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                .background(Brush.linearGradient(listOf(colors.accentPrimary, colors.canvas))),
        )
        StudioCapsuleSlider("Hue", 210f, 0f..360f, "210°", {}, {})
        StudioCapsuleSlider("Saturation", 64f, 0f..100f, "64%", {}, {})
        StudioCapsuleSlider("Value", 88f, 0f..100f, "88%", {}, {})
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                    .background(colors.accentPrimary),
            )
            Text("Hex #5E9EFF", color = colors.inkPrimary, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

// ---------------------------------------------------------------------------
// Compact dialogs + preset menu
// ---------------------------------------------------------------------------

@Composable
fun StudioDialogFixture() {
    StudioDialog(
        onDismissRequest = {},
        title = { Text("Project Settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Resolution · 1920 × 1080")
                Text("Frame rate · 30 fps")
                Text("Color space · Rec.709")
                Text("Cache · 1.2 GB of 4.0 GB")
            }
        },
        confirmButton = { TextButton(onClick = {}) { Text("Apply") } },
        dismissButton = { TextButton(onClick = {}) { Text("Cancel") } },
    )
}

@Composable
fun SaveWorkspacePresetDialogFixture() {
    val colors = LocalKinetixColors.current
    StudioDialog(
        onDismissRequest = {},
        title = { Text("Save Workspace Preset") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Name this layout so it can be recalled from the workspace menu.")
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                            .background(colors.surfaceControl)
                            .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text("Color Grading", color = colors.inkPrimary, style = MaterialTheme.typography.bodyMedium)
                }
                Text("Overwrite", color = colors.accentPrimary, style = MaterialTheme.typography.labelSmall)
            }
        },
        confirmButton = { TextButton(onClick = {}) { Text("Save") } },
        dismissButton = { TextButton(onClick = {}) { Text("Cancel") } },
    )
}

@Composable
fun OverflowPresetMenuFixture() {
    val colors = LocalKinetixColors.current
    Box(Modifier.fillMaxSize().background(colors.canvas)) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(
                        44.dp,
                    ).background(colors.surfaceChrome)
                    .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Kinetix3D Studio", color = colors.inkPrimary, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.weight(1f))
            ObsidianIconButton(
                icon = StudioIcons.ResetLayout,
                contentDescription = "Reset Workspace Layout",
                onClick = {},
            )
        }
        Box(Modifier.align(Alignment.TopEnd).padding(top = 44.dp, end = 8.dp)) {
            DropdownMenu(expanded = true, onDismissRequest = {}) {
                DropdownMenuItem(text = { Text("Save Workspace Preset...") }, onClick = {})
                DropdownMenuItem(
                    text = { Text("Color Grading") },
                    trailingIcon = {
                        Icon(StudioIcons.Undo, contentDescription = "Delete workspace preset Color Grading")
                    },
                    onClick = {},
                )
                DropdownMenuItem(text = { Text("Podcast Layout") }, onClick = {})
                DropdownMenuItem(text = { Text("Reset Workspace Layout") }, onClick = {})
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Slider matrix + states
// ---------------------------------------------------------------------------

@Composable
fun SliderMatrixFixture() {
    val colors = LocalKinetixColors.current
    Column(
        modifier = Modifier.fillMaxSize().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Capsule slider matrix", color = colors.inkPrimary, style = MaterialTheme.typography.titleMedium)
        SliderMatrixRow("Bipolar · Gain", 3f, -12f..12f, "+3.0 dB")
        SliderMatrixRow("Unsigned · Opacity", 62f, 0f..100f, "62%")
        SliderMatrixRow("Centered · Pan", 0f, -1f..1f, "C")
        SliderMatrixRow("Clamped · Speed", 2f, 0.25f..2f, "2.00x")
    }
}

@Composable
private fun SliderMatrixRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    formatted: String,
) {
    Box(Modifier.fillMaxWidth().heightIn(min = 200.dp), contentAlignment = Alignment.Center) {
        StudioCapsuleSlider(
            label = label,
            value = value,
            valueRange = range,
            formattedValue = formatted,
            onValueChange = {},
            onValueChangeFinished = {},
            defaultValue = 0f,
        )
    }
}

@Composable
fun EmptyStatesAndAppearanceFixture(themeId: StudioThemeId) {
    val colors = LocalKinetixColors.current
    Column(
        modifier = Modifier.fillMaxSize().padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AppearanceSettingsCard(
            themeId = themeId,
            onSelectTheme = {},
            reduceMotionOverride = null,
            onSetReduceMotionOverride = {},
        )
        StateCard(
            title = "No effects yet",
            body = "Add an effect to start building your stack.",
            accent = colors.accentPrimary,
        )
        StateCard(
            title = "Preview unavailable",
            body = "The renderer is reconnecting · retrying in 2 s.",
            accent = colors.semanticDanger,
        )
        val guideState =
            remember {
                mutableStateOf(
                    PermissionGuideState(
                        kind = PermissionKind.EXPORT_NOTIFICATIONS,
                        stage = PermissionPromptStage.RATIONALE,
                    ),
                )
            }
        Box(Modifier.fillMaxWidth().height(260.dp)) {
            PermissionGuideOverlay(
                guideState = guideState,
                onAllowPermission = {},
                onOpenAppSettings = {},
                onDismiss = { _, _ -> },
            )
        }
    }
}

@Composable
private fun StateCard(
    title: String,
    body: String,
    accent: Color,
) {
    val colors = LocalKinetixColors.current
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                .background(colors.surfaceElevated)
                .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(3.dp).height(36.dp).background(accent))
        Column(Modifier.padding(start = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = colors.inkPrimary, style = MaterialTheme.typography.titleMedium)
            Text(body, color = colors.inkSecondary, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
fun PrimaryCta(label: String) {
    val colors = LocalKinetixColors.current
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                .background(colors.ctaBackground)
                .clickable {},
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = colors.ctaInk, style = MaterialTheme.typography.labelLarge)
    }
}
