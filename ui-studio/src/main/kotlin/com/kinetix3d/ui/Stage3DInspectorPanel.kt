/*
 * Kinetix3D Studio — :ui-studio
 * Obsidian 3D stage inspector: .glb import trigger, camera FOV/near/far/
 * aperture, PBR key/fill/rim light rig, Auto-IBL and the WBOIT vs Tier-3
 * depth-sort transparency status.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.StudioCard
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioSliderTouchBox
import com.kinetix3d.ui.theme.studioSurfaceClickable
import kotlin.math.abs
import kotlin.math.roundToInt

/** Hoisted inspector values for the 3D stage. */
data class Stage3DInspectorState(
    val fovDeg: Float = 45f,
    val nearPlane: Float = 0.1f,
    val farPlane: Float = 100f,
    val aperture: Float = 2.8f,
    val keyLight: Float = 1f,
    val fillLight: Float = 0.45f,
    val rimLight: Float = 0.7f,
    val autoIbl: Boolean = true,
    val wboitEnabled: Boolean = true,
    /** Manual studio IBL multiplier (0..4); stays active when autoIbl is off. */
    val iblIntensity: Float = 1.0f,
)

/**
 * Obsidian 3D stage inspector. Self-contained state initialized from [initial]
 * and reported through [onStateChange].
 *
 * @param onImportGlb .glb import trigger callback
 * @param isTier3 Tier-3 device: WBOIT unavailable, depth-sort fallback shown
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Stage3DInspectorPanel(
    modifier: Modifier = Modifier,
    initial: Stage3DInspectorState = Stage3DInspectorState(),
    isTier3: Boolean = false,
    layoutMode: StudioLayoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
    onStateChange: (Stage3DInspectorState) -> Unit = {},
    onStateCommit: (Stage3DInspectorState) -> Unit = {},
    onImportGlb: () -> Unit = {},
    onResetCamera: () -> Unit = {},
    onRemoveGlb: (() -> Unit)? = null,
    glbError: String? = null,
    loadedModelName: String? = null,
    onDismissGlbError: () -> Unit = {},
    onKeyCamera: () -> Unit = {},
    hasCameraKeyframes: Boolean = false,
) {
    val screenHeightDp = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
    val touchTarget = Stage3DViewportMath.touchTarget(layoutMode, screenHeightDp)
    // FIX-005: do not key state on `initial` — upserting a missing node on the
    // first drag changes `initial` mid-gesture and would reset the slider.
    // External sync (undo/redo) applies only while no slider is dragging.
    var state by remember { mutableStateOf(initial) }
    val latestState = remember { arrayOf(state) }
    val isDragging = remember { booleanArrayOf(false) }
    LaunchedEffect(initial) {
        if (!isDragging[0]) {
            state = initial
            latestState[0] = initial
        }
    }
    // Synchronous mirror of the latest state so a pointer-release commit can
    // never capture stale pre-tap state (fast tap-and-release included).
    latestState[0] = state
    val currentOnStateCommit by rememberUpdatedState(onStateCommit)

    fun update(next: Stage3DInspectorState) {
        state = next
        latestState[0] = next
        onStateChange(next)
    }
    val onSliderFinished: () -> Unit = { currentOnStateCommit(latestState[0]) }
    val effectiveWboit = state.wboitEnabled && !isTier3
    val colors = LocalKinetixColors.current

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StudioCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("STAGE 3D")
                Spacer(Modifier.weight(1f))
                ObsidianPillBadge(
                    text = if (isTier3) "TIER-3" else "TIER-1",
                    statusColor = if (isTier3) colors.semanticWarn else colors.accentPrimary,
                )
            }
            if (loadedModelName != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = loadedModelName,
                        color = colors.inkPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.surfaceControl)
                                .border(1.dp, colors.dividerHairline, RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                    Box(
                        modifier =
                            Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics(mergeDescendants = true) {
                                    contentDescription = "Replace GLB 3D model"
                                }.testTag("stage3d_replace_glb")
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.surfaceControl)
                                .border(1.dp, colors.dividerHairline, RoundedCornerShape(8.dp))
                                .studioSurfaceClickable(
                                    shape = RoundedCornerShape(8.dp),
                                    role = Role.Button,
                                    onClick = onImportGlb,
                                ).padding(horizontal = 10.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Replace .glb",
                            color = colors.inkPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    if (loadedModelName != null && onRemoveGlb != null) {
                        Box(
                            modifier =
                                Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .semantics(mergeDescendants = true) {
                                        contentDescription = "Clear GLB 3D model"
                                    }.testTag("stage3d_clear_glb")
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(colors.surfaceControl)
                                    .border(1.dp, colors.dividerHairline, RoundedCornerShape(8.dp))
                                    .studioSurfaceClickable(
                                        shape = RoundedCornerShape(8.dp),
                                        role = Role.Button,
                                        onClick = onRemoveGlb,
                                    ).padding(horizontal = 10.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "Clear",
                                color = colors.inkPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            } else {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics(mergeDescendants = true) {
                                contentDescription = "Import GLB 3D model"
                            }.testTag("stage3d_import_glb")
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.surfaceControl)
                            .border(1.dp, colors.dividerHairline, RoundedCornerShape(8.dp))
                            .studioSurfaceClickable(
                                shape = RoundedCornerShape(8.dp),
                                role = Role.Button,
                                onClick = onImportGlb,
                            ).padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = StudioIcons.Add,
                        contentDescription = null,
                        tint = colors.accentPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Import .glb",
                        color = colors.inkPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.weight(1f))
                    ObsidianPillBadge(text = "GLTF 2.0")
                }
            }
            if (glbError != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Invalid GLB file: $glbError",
                        color = colors.semanticWarn,
                        fontSize = 11.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier =
                            Modifier
                                .weight(1f)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    Box(
                        modifier =
                            Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics(mergeDescendants = true) {
                                    contentDescription = "Dismiss 3D model error"
                                }.testTag("stage3d_dismiss_glb_error")
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.surfaceControl)
                                .border(1.dp, colors.dividerHairline, RoundedCornerShape(8.dp))
                                .studioSurfaceClickable(
                                    shape = RoundedCornerShape(8.dp),
                                    role = Role.Button,
                                    onClick = onDismissGlbError,
                                ).padding(horizontal = 10.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Dismiss",
                            color = colors.inkPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics(mergeDescendants = true) {
                            contentDescription = "Reset 3D stage camera"
                        }.testTag("stage3d_reset_camera")
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.surfaceControl)
                        .border(1.dp, colors.dividerHairline, RoundedCornerShape(8.dp))
                        .studioSurfaceClickable(shape = RoundedCornerShape(8.dp), role = Role.Button) {
                            val defaults = Stage3DInspectorState()
                            update(defaults)
                            currentOnStateCommit(defaults)
                            onResetCamera()
                        }.padding(horizontal = 10.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Reset Camera",
                    color = colors.inkPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }

        StudioCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionLabel("CAMERA")
                Box(
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (hasCameraKeyframes) colors.accentPrimary else colors.surfaceControl)
                            .border(
                                width = if (hasCameraKeyframes) 2.dp else 1.dp,
                                color = if (hasCameraKeyframes) colors.accentPrimary else colors.dividerHairline,
                                shape = RoundedCornerShape(8.dp),
                            ).studioSurfaceClickable(
                                shape = RoundedCornerShape(8.dp),
                                role = Role.Button,
                                onClick = onKeyCamera,
                            ).semantics {
                                contentDescription = "Insert 3D camera keyframe"
                                stateDescription = if (hasCameraKeyframes) "Keyframed" else "Not keyframed"
                            }.padding(horizontal = 10.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (hasCameraKeyframes) {
                            Icon(
                                imageVector = StudioIcons.KeyframeDiamond,
                                contentDescription = null,
                                tint = colors.onAccent,
                                modifier = Modifier.size(12.dp),
                            )
                        }
                        Text(
                            text = "Key Camera",
                            color = if (hasCameraKeyframes) colors.onAccent else colors.inkPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
            InspectorSliderRow(
                label = "FOV",
                valueText = "${state.fovDeg.roundToInt()}°",
                value = state.fovDeg,
                valueRange = 10f..120f,
                onValueChange = { update(state.copy(fovDeg = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
                minTouchTarget = touchTarget,
            )
            InspectorSliderRow(
                label = "Near",
                valueText = String.format(java.util.Locale.US, "%.2f", state.nearPlane),
                value = state.nearPlane,
                valueRange = 0.01f..1f,
                onValueChange = { update(state.copy(nearPlane = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
                minTouchTarget = touchTarget,
            )
            InspectorSliderRow(
                label = "Far",
                valueText = "${state.farPlane.roundToInt()}",
                value = state.farPlane,
                valueRange = 10f..500f,
                onValueChange = { update(state.copy(farPlane = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
                minTouchTarget = touchTarget,
            )
            InspectorSliderRow(
                label = "Aperture",
                valueText = String.format(java.util.Locale.US, "f/%.1f", state.aperture),
                value = state.aperture,
                valueRange = 1.4f..16f,
                onValueChange = { update(state.copy(aperture = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
                minTouchTarget = touchTarget,
            )
        }

        StudioCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("PBR LIGHT RIG")
                Spacer(Modifier.weight(1f))
                ObsidianPillBadge(
                    text = if (state.autoIbl) "AUTO-IBL" else "MANUAL IBL",
                    statusColor = if (state.autoIbl) colors.accentPrimary else colors.inkMuted,
                )
            }
            InspectorSliderRow(
                label = "Key",
                valueText = "${(state.keyLight * 100).roundToInt()}%",
                value = state.keyLight,
                valueRange = 0f..2f,
                onValueChange = { update(state.copy(keyLight = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
                minTouchTarget = touchTarget,
            )
            InspectorSliderRow(
                label = "Fill",
                valueText = "${(state.fillLight * 100).roundToInt()}%",
                value = state.fillLight,
                valueRange = 0f..2f,
                onValueChange = { update(state.copy(fillLight = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
                minTouchTarget = touchTarget,
            )
            InspectorSliderRow(
                label = "Rim",
                valueText = "${(state.rimLight * 100).roundToInt()}%",
                value = state.rimLight,
                valueRange = 0f..2f,
                onValueChange = { update(state.copy(rimLight = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
                minTouchTarget = touchTarget,
            )
            InspectorSliderRow(
                label = "IBL Intensity",
                valueText = String.format(java.util.Locale.US, "%.2f", state.iblIntensity),
                value = state.iblIntensity,
                valueRange = 0f..4f,
                onValueChange = { update(state.copy(iblIntensity = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
                minTouchTarget = touchTarget,
            )
            InspectorToggleRow(
                label = "Auto-IBL probe",
                checked = state.autoIbl,
                onCheckedChange = {
                    val next = state.copy(autoIbl = it)
                    update(next)
                    currentOnStateCommit(next)
                },
                minTouchTarget = touchTarget,
            )
        }

        StudioCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { SectionLabel("TRANSPARENCY") }
                ObsidianPillBadge(
                    text = if (effectiveWboit) "WBOIT" else "TIER-3 DEPTH-SORT",
                    statusColor = if (effectiveWboit) colors.accentPrimary else colors.semanticWarn,
                )
            }
            InspectorToggleRow(
                label = "WBOIT (weighted blended OIT)",
                checked = effectiveWboit,
                onCheckedChange = {
                    val next = state.copy(wboitEnabled = it)
                    update(next)
                    currentOnStateCommit(next)
                },
                enabled = !isTier3,
                supporting =
                    if (isTier3) {
                        "Tier-3 falls back to depth-sorted transparency."
                    } else {
                        "Order-independent transparency at 8 samples."
                    },
                minTouchTarget = touchTarget,
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    val colors = LocalKinetixColors.current
    Text(
        text = text,
        color = colors.inkSecondary,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.8.sp,
        maxLines = 1,
        softWrap = false,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
    )
}

@Composable
private fun InspectorToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    minTouchTarget: Dp,
    enabled: Boolean = true,
    supporting: String? = null,
) {
    val colors = LocalKinetixColors.current
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = minTouchTarget)
                .clip(RoundedCornerShape(8.dp))
                .studioSurfaceClickable(
                    shape = RoundedCornerShape(8.dp),
                    minTouchH = minTouchTarget,
                    enabled = enabled,
                    role = Role.Switch,
                ) {
                    onCheckedChange(!checked)
                }.padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                color = if (enabled) colors.inkPrimary else colors.inkMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
            if (supporting != null) {
                Text(text = supporting, color = colors.inkSecondary, fontSize = 10.sp, maxLines = 2)
            }
        }
        ObsidianPillBadge(
            text = if (checked) "ON" else "OFF",
            statusColor = if (checked) colors.accentPrimary else colors.inkMuted,
        )
    }
}

@Composable
private fun InspectorSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit = {},
    onDragStateChanged: (Boolean) -> Unit = {},
    minTouchTarget: Dp,
) {
    val colors = LocalKinetixColors.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text = label, color = colors.inkPrimary, fontSize = 12.sp)
            Spacer(Modifier.weight(1f))
            ObsidianPillBadge(text = valueText)
        }
        InspectorSlider(
            value = value,
            valueRange = valueRange,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            onDragStateChanged = onDragStateChanged,
            minTouchTarget = minTouchTarget,
        )
    }
}

@Composable
private fun InspectorSlider(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit = {},
    onDragStateChanged: (Boolean) -> Unit = {},
    minTouchTarget: Dp,
) {
    val colors = LocalKinetixColors.current
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnValueChangeFinished by rememberUpdatedState(onValueChangeFinished)
    val currentOnDragStateChanged by rememberUpdatedState(onDragStateChanged)
    StudioSliderTouchBox(
        minHeight = minTouchTarget,
        modifier = Modifier.fillMaxWidth(),
        scrubPointerModifier =
            Modifier.pointerInput(valueRange) {
                awaitEachGesture {
                    if (size.width <= 0) return@awaitEachGesture
                    val widthPx = size.width.toFloat()
                    var enteredDrag = false
                    try {
                        val down = awaitFirstDown(requireUnconsumed = true)
                        if (down.isConsumed) return@awaitEachGesture

                        fun emit(x: Float) {
                            val raw = valueRange.start + (x / widthPx).coerceIn(0f, 1f) * span
                            currentOnValueChange(raw.coerceIn(valueRange.start, valueRange.endInclusive))
                        }
                        var isHorizontalDrag = false
                        var finished = false
                        val touchSlopPx = viewConfiguration.touchSlop
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            val dx = change.position.x - down.position.x
                            val dy = change.position.y - down.position.y
                            if (!isHorizontalDrag) {
                                // Vertical intent wins: exit without consuming,
                                // emitting, or entering drag state so the parent
                                // verticalScroll is never trapped.
                                if (abs(dy) > abs(dx) && abs(dy) > touchSlopPx) {
                                    break
                                }
                                if (abs(dx) >= abs(dy) && abs(dx) > touchSlopPx) {
                                    if (change.isConsumed) break
                                    isHorizontalDrag = true
                                    enteredDrag = true
                                    // FIX-005: block external `initial` sync for the gesture.
                                    currentOnDragStateChanged(true)
                                    down.consume()
                                    change.consume()
                                    emit(change.position.x)
                                    continue
                                }
                                if (!change.pressed) {
                                    // Clean tap release within touchSlop.
                                    if (change.isConsumed) break
                                    enteredDrag = true
                                    currentOnDragStateChanged(true)
                                    down.consume()
                                    change.consume()
                                    emit(down.position.x)
                                    currentOnValueChangeFinished()
                                    finished = true
                                    break
                                }
                                // Gesture intent not yet disambiguated: keep awaiting.
                            } else {
                                if (!change.pressed) break
                                if (change.isConsumed) break
                                change.consume()
                                emit(change.position.x)
                            }
                        }
                        // Horizontal drag release: commit once with latest.
                        if (isHorizontalDrag && !finished) {
                            currentOnValueChangeFinished()
                        }
                    } finally {
                        if (enteredDrag) {
                            currentOnDragStateChanged(false)
                        }
                    }
                }
            },
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .background(colors.dividerHairline, RoundedCornerShape(2.dp)),
            )
            Box(
                Modifier
                    .fillMaxWidth(fraction)
                    .height(4.dp)
                    .background(colors.accentPrimary, RoundedCornerShape(2.dp)),
            )
            Box(
                Modifier
                    .offset {
                        IntOffset(
                            x = (maxWidth.toPx() * fraction - 7.dp.toPx()).roundToInt(),
                            y = 0,
                        )
                    }.size(14.dp)
                    .background(colors.accentPrimary, CircleShape),
            )
        }
    }
}
