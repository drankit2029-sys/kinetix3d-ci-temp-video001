package com.kinetix3d.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.media.ScheduledClip
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.ParametricPolygons
import com.kinetix3d.model.PolygonShape
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioCapsuleSlider
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.workspace.WorkspacePaneType
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MaskInspectorDeck(
    modifier: Modifier = Modifier,
    clipId: String = "",
    currentShape: PolygonShape? = null,
    currentMode: String = "mask",
    currentInvert: Boolean = false,
    enableScroll: Boolean = true,
    isLocked: Boolean = false,
    onLockedAttempt: (() -> Unit)? = null,
    onPreset: (PolygonShape, String, Float, Boolean) -> Unit = { _, _, _, _ -> },
    onFeatherChange: (Float, Boolean) -> Unit = { _, _ -> },
    onOpacityChange: (Float, Boolean) -> Unit = { _, _ -> },
    onInvertToggle: (Boolean) -> Unit = {},
    onModeChange: (String) -> Unit = {},
    onClearMask: () -> Unit = {},
    onOpenPen: () -> Unit = {},
) {
    val fallbackId = if (clipId.isNotEmpty()) "mask-$clipId" else "mask-1"
    val id = currentShape?.polygonId ?: fallbackId
    val fontScale = LocalDensity.current.fontScale
    var clearedFeedback by remember { mutableStateOf(false) }
    LaunchedEffect(clearedFeedback) {
        if (clearedFeedback) {
            delay(2_000L)
            clearedFeedback = false
        }
    }
    DisposableEffect(Unit) {
        onDispose { clearedFeedback = false }
    }
    var feather by remember(clipId, currentShape?.polygonId, currentShape?.feather) {
        mutableFloatStateOf(currentShape?.feather ?: 0f)
    }
    var opacity by remember(clipId, currentShape?.polygonId, currentShape?.opacity) {
        mutableFloatStateOf(currentShape?.opacity ?: 1f)
    }
    var invert by remember(clipId, currentShape?.polygonId, currentInvert) { mutableStateOf(currentInvert) }
    var mode by remember(clipId, currentShape?.polygonId, currentMode) { mutableStateOf(currentMode) }
    val guardedPreset: (PolygonShape, String, Float, Boolean) -> Unit = { shape, modeId, f, inv ->
        if (isLocked) onLockedAttempt?.invoke() else onPreset(shape, modeId, f, inv)
    }
    val guardedFeather: (Float, Boolean) -> Unit = { f, commit ->
        if (isLocked) onLockedAttempt?.invoke() else onFeatherChange(f, commit)
    }
    val guardedOpacity: (Float, Boolean) -> Unit = { o, commit ->
        if (isLocked) onLockedAttempt?.invoke() else onOpacityChange(o, commit)
    }
    val guardedInvert: (Boolean) -> Unit = { inv -> if (isLocked) onLockedAttempt?.invoke() else onInvertToggle(inv) }
    val guardedMode: (String) -> Unit = { m -> if (isLocked) onLockedAttempt?.invoke() else onModeChange(m) }
    val guardedClear: () -> Unit = { if (isLocked) onLockedAttempt?.invoke() else onClearMask() }
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .then(if (enableScroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .semantics { if (isLocked) stateDescription = "Locked" }
                .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "Mask",
            color = LocalKinetixColors.current.inkPrimary,
            fontSize = 13.sp,
            maxLines = if (fontScale >= 1.5f) 2 else 1,
            softWrap = fontScale >= 1.5f,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() },
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            MaskPresetPill("Rect") {
                guardedPreset(
                    ParametricPolygons.roundedRect(id, 0.2f, 0.2f, 0.8f, 0.8f, cornerRadius = 0f),
                    mode,
                    feather,
                    invert,
                )
            }
            MaskPresetPill("Ellipse") { guardedPreset(ParametricPolygons.ellipse(id), mode, feather, invert) }
            MaskPresetPill("Rounded") {
                guardedPreset(ParametricPolygons.roundedRect(id, cornerRadius = 0.06f), mode, feather, invert)
            }
            MaskPresetPill("Star") { guardedPreset(ParametricPolygons.star(id), mode, feather, invert) }
            MaskPresetPill("Split") {
                val split =
                    PolygonShape(
                        polygonId = id,
                        vertices =
                            listOf(
                                com.kinetix3d.model.PolygonVertex(0f, 0f),
                                com.kinetix3d.model.PolygonVertex(0.5f, 0f),
                                com.kinetix3d.model.PolygonVertex(0.5f, 1f),
                                com.kinetix3d.model.PolygonVertex(0f, 1f),
                            ),
                        closed = true,
                    )
                guardedPreset(split, mode, feather, invert)
            }
            MaskPresetPill("Pen", onClickLabel = "Open polygon pen tool") {
                if (isLocked) onLockedAttempt?.invoke() else onOpenPen()
            }
        }
        StudioCapsuleSlider(
            label = "Feather",
            value = feather,
            valueRange = 0f..0.12f,
            formattedValue = "%.2f".format(feather),
            onValueChange = {
                if (!isLocked) feather = it
                guardedFeather(it, false)
            },
            onValueChangeFinished = { guardedFeather(feather, true) },
            modifier = Modifier.fillMaxWidth(),
        )
        StudioCapsuleSlider(
            label = "Opacity",
            value = opacity,
            valueRange = 0f..1f,
            formattedValue = "%.0f%%".format(opacity * 100f),
            onValueChange = {
                if (!isLocked) opacity = it
                guardedOpacity(it, false)
            },
            onValueChangeFinished = { guardedOpacity(opacity, true) },
            modifier = Modifier.fillMaxWidth(),
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .toggleable(
                        value = invert,
                        role = Role.Switch,
                        onValueChange = { next ->
                            if (isLocked) {
                                guardedInvert(invert)
                            } else {
                                invert = next
                                guardedInvert(next)
                            }
                        },
                    ).semantics(mergeDescendants = true) {
                        contentDescription = "Invert mask"
                        stateDescription = if (invert) "On" else "Off"
                    }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (invert) "Invert On" else "Invert",
                    color =
                        if (invert) {
                            LocalKinetixColors.current.accentPrimary
                        } else {
                            LocalKinetixColors.current.inkPrimary
                        },
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 11.sp,
                )
            }
            ObsidianSegmentedBar(
                items = listOf("Mask", "Fill", "Stroke"),
                selectedIndex =
                    when (mode) {
                        "fill" -> 1
                        "stroke" -> 2
                        else -> 0
                    },
                onSelect = { idx ->
                    if (!isLocked) mode = listOf("mask", "fill", "stroke")[idx]
                    guardedMode(mode)
                },
                minTouchTarget = 48.dp,
                modifier =
                    if (fontScale >= 1.5f) {
                        Modifier.fillMaxWidth()
                    } else {
                        Modifier.widthIn(min = 180.dp).weight(1f, fill = true)
                    },
                equalWeight = true,
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .border(
                    1.dp,
                    LocalKinetixColors.current.semanticDanger.copy(alpha = 0.5f),
                    RoundedCornerShape(StudioShapeTokens.radiusMd),
                ).semantics(mergeDescendants = true) {}
                .clickable(role = Role.Button, onClickLabel = "Clear mask") {
                    guardedClear()
                    if (!isLocked) clearedFeedback = true
                }.padding(horizontal = 8.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Clear Mask",
                color = LocalKinetixColors.current.semanticDanger,
                maxLines = if (fontScale >= 1.5f) 2 else 1,
                softWrap = fontScale >= 1.5f,
                overflow = TextOverflow.Ellipsis,
                fontSize = 12.sp,
            )
        }
        if (clearedFeedback && !isLocked) {
            Text(
                text = "Mask cleared",
                color = LocalKinetixColors.current.accentPrimary,
                fontSize = 11.sp,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

@Composable
private fun MaskPresetPill(
    label: String,
    onClickLabel: String = "Apply $label mask preset",
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .background(LocalKinetixColors.current.surfaceElevated, RoundedCornerShape(StudioShapeTokens.radiusMd))
            .semantics(mergeDescendants = true) {}
            .clickable(role = Role.Button, onClickLabel = onClickLabel, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        val pillFontScale = LocalDensity.current.fontScale
        Text(
            text = label,
            color = LocalKinetixColors.current.inkPrimary,
            maxLines = if (pillFontScale >= 1.5f) 2 else 1,
            softWrap = pillFontScale >= 1.5f,
            overflow = TextOverflow.Ellipsis,
            fontSize = 11.sp,
        )
    }
}

@Composable
internal fun MaskInspectorHost(
    modifier: Modifier,
    holder: StudioStateHolder,
    effectiveNodeGraph: NodeGraph,
    activeClipProvider: () -> ScheduledClip?,
    layoutMode: StudioLayoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
    enableScroll: Boolean = true,
) {
    val clipId = holder.selectedClipIdState.value ?: activeClipProvider()?.clipId ?: ""
    val comp = holder.timeline.demoState.activeComposition()
    val clipNode = comp.clips[clipId]
    val graph = clipNode?.nodeGraph ?: effectiveNodeGraph
    val polygonNode = graph.nodes.values.firstOrNull { it.schemaId == "kinetix.polygon" }
    val shape = (polygonNode?.inputs?.get("targetPolygonId") as? NodeInput.Literal)?.value?.let { comp.polygons[it] }
    val mode = polygonNode?.modeId ?: "mask"
    val invert = (polygonNode?.params?.get("invert")?.value ?: 0f) >= 0.5f
    val isLocked = clipId.isNotEmpty() && holder.timeline.isClipOnLockedTrack(clipId)

    // Transient live-scrub previews must never outlive the clip they were drawn for.
    DisposableEffect(clipId) {
        onDispose { holder.renderViewState.value?.setPolygons(emptyMap()) }
    }

    fun afterMaskCommit() {
        holder.renderViewState.value?.setPolygons(emptyMap())
        val updatedClip =
            holder.timeline.demoState
                .activeComposition()
                .clips[clipId]
        if (updatedClip != null && clipId == holder.selectedClipIdState.value) {
            syncNodeGraphFromClip(holder.nodeGraph, updatedClip.nodeGraph)
        }
    }
    MaskInspectorDeck(
        modifier = modifier,
        clipId = clipId,
        enableScroll = enableScroll,
        currentShape = shape,
        currentMode = mode,
        currentInvert = invert,
        isLocked = isLocked,
        onLockedAttempt = { holder.postStatusBanner("Unlock track to edit") },
        onPreset = { preset, modeId, feather, inv ->
            if (clipId.isNotEmpty()) {
                holder.timeline.applyClipMaskPreset(clipId, preset, modeId, feather, inv)
                afterMaskCommit()
            }
        },
        onFeatherChange = { feather, commit ->
            if (clipId.isNotEmpty()) {
                if (commit) {
                    val current = maskEditShape(shape, clipId)
                    holder.timeline.applyClipMaskPreset(clipId, current, mode, feather, invert)
                    afterMaskCommit()
                } else {
                    // Live scrub: preview only, never the Undo stack.
                    holder.renderViewState.value?.setPolygons(maskFeatherPreview(shape, clipId, feather))
                }
            }
        },
        onOpacityChange = { opacity, commit ->
            if (clipId.isNotEmpty()) {
                if (commit) {
                    val current = maskEditShape(shape, clipId)
                    holder.timeline.applyClipMaskPreset(
                        clipId,
                        current.copy(opacity = opacity.coerceIn(0f, 1f)),
                        mode,
                        current.feather,
                        invert,
                    )
                    afterMaskCommit()
                } else {
                    // Live scrub: preview only, never the Undo stack.
                    holder.renderViewState.value?.setPolygons(maskOpacityPreview(shape, clipId, opacity))
                }
            }
        },
        onInvertToggle = { inv ->
            if (clipId.isNotEmpty()) {
                val current = maskEditShape(shape, clipId)
                holder.timeline.applyClipMaskPreset(clipId, current, mode, current.feather, inv)
                afterMaskCommit()
            }
        },
        onModeChange = { newMode ->
            if (clipId.isNotEmpty()) {
                val current = maskEditShape(shape, clipId)
                holder.timeline.applyClipMaskPreset(clipId, current, newMode, current.feather, invert)
                afterMaskCommit()
            }
        },
        onClearMask = {
            if (clipId.isNotEmpty()) {
                holder.timeline.clearClipMask(clipId)
                afterMaskCommit()
            }
        },
        onOpenPen = {
            holder.showLandscapeFxDrawerState.value = false
            holder.viewportOverlayModeState.value = ViewportOverlayMode.POLYGON_PEN
        },
    )
}

/** Fallback ellipse shared by every mask edit when no polygon is selected yet. */
internal fun maskEditShape(
    shape: PolygonShape?,
    clipId: String,
): PolygonShape = shape ?: ParametricPolygons.ellipse(if (clipId.isNotEmpty()) "mask-$clipId" else "mask-1")

/** Live-scrub preview keyed by polygonId so unrelated or evicted polygons are never mutated. */
internal fun maskFeatherPreview(
    shape: PolygonShape?,
    clipId: String,
    feather: Float,
): Map<String, PolygonShape> {
    val current = maskEditShape(shape, clipId)
    return mapOf(current.polygonId to current.copy(feather = feather.coerceAtLeast(0f)))
}

/** Live-scrub preview keyed by polygonId so unrelated or evicted polygons are never mutated. */
internal fun maskOpacityPreview(
    shape: PolygonShape?,
    clipId: String,
    opacity: Float,
): Map<String, PolygonShape> {
    val current = maskEditShape(shape, clipId)
    return mapOf(current.polygonId to current.copy(opacity = opacity.coerceIn(0f, 1f)))
}
