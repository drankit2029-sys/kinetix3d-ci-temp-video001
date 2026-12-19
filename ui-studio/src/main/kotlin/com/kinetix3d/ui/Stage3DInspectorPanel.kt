/*
 * Kinetix3D Studio — :ui-studio
 * Obsidian 3D stage inspector: .glb import trigger, camera FOV/near/far/
 * aperture, PBR key/fill/rim light rig, Auto-IBL and the WBOIT vs Tier-3
 * depth-sort transparency status.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.StudioCapsuleSlider
import com.kinetix3d.ui.theme.StudioCollapsibleSection
import com.kinetix3d.ui.theme.StudioDensityTokens
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioSurfaceClickable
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
    isLocked: Boolean = false,
    onLockedAttempt: (() -> Unit)? = null,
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
    val touchTarget = Stage3DViewportMath.touchTarget(layoutMode, screenHeightDp).coerceAtLeast(48.dp)
    // FIX-005: do not key state on `initial` — upserting a missing node on the
    // first drag changes `initial` mid-gesture and would reset the slider.
    // External sync (undo/redo) applies only while no slider is dragging.
    var state by remember { mutableStateOf(initial.sanitized()) }
    val latestState = remember { arrayOf(state) }
    val isDragging = remember { booleanArrayOf(false) }
    LaunchedEffect(initial) {
        if (!isDragging[0]) {
            val safeInitial = initial.sanitized()
            state = safeInitial
            latestState[0] = safeInitial
        }
    }
    // Synchronous mirror of the latest state so a pointer-release commit can
    // never capture stale pre-tap state (fast tap-and-release included).
    latestState[0] = state
    val currentOnStateCommit by rememberUpdatedState(onStateCommit)
    val currentOnLockedAttempt by rememberUpdatedState(onLockedAttempt)

    fun update(next: Stage3DInspectorState) {
        if (isLocked) {
            currentOnLockedAttempt?.invoke()
            return
        }
        val safeNext = next.sanitized()
        state = safeNext
        latestState[0] = safeNext
        onStateChange(safeNext)
    }
    fun applyPreset(next: Stage3DInspectorState) {
        if (!isLocked) {
            update(next)
            currentOnStateCommit(next)
            return
        }
        currentOnLockedAttempt?.invoke()
    }
    val onSliderFinished: () -> Unit = {
        if (isLocked) currentOnLockedAttempt?.invoke() else currentOnStateCommit(latestState[0])
    }
    val guardedImportGlb: () -> Unit = {
        if (isLocked) currentOnLockedAttempt?.invoke() else onImportGlb()
    }
    val guardedRemoveGlb: (() -> Unit)? =
        onRemoveGlb?.let { remove ->
            {
                if (isLocked) currentOnLockedAttempt?.invoke() else remove()
            }
        }
    val guardedKeyCamera: () -> Unit = {
        if (isLocked) currentOnLockedAttempt?.invoke() else onKeyCamera()
    }
    val effectiveWboit = state.wboitEnabled && !isTier3
    val colors = LocalKinetixColors.current

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StudioCollapsibleSection(
            title = "STAGE 3D",
            initiallyExpanded = true,
            statusText = if (isTier3) "TIER-3" else "TIER-1",
            active = true,
        ) {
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
                                .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                                .background(colors.surfaceControl)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                    Box(
                        modifier =
                            Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics(mergeDescendants = true) {
                                    contentDescription = "Replace GLB 3D model"
                                }.testTag("stage3d_replace_glb")
                                .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                                .background(colors.surfaceControl)
                                .studioSurfaceClickable(
                                    shape = RoundedCornerShape(StudioShapeTokens.radiusMd),
                                    role = Role.Button,
                                    onClick = guardedImportGlb,
                                ).padding(horizontal = 10.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Replace .glb",
                            color = colors.inkPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            softWrap = true,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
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
                                    .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                                    .background(colors.surfaceControl)
                                    .studioSurfaceClickable(
                                        shape = RoundedCornerShape(StudioShapeTokens.radiusMd),
                                        role = Role.Button,
                                        onClick = { guardedRemoveGlb?.invoke() },
                                    ).padding(horizontal = 10.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "Clear",
                                color = colors.inkPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                softWrap = true,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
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
                            .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                            .background(colors.surfaceControl)
                            .studioSurfaceClickable(
                                shape = RoundedCornerShape(StudioShapeTokens.radiusMd),
                                role = Role.Button,
                                onClick = guardedImportGlb,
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
                                .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                                .background(colors.surfaceControl)
                                .studioSurfaceClickable(
                                    shape = RoundedCornerShape(StudioShapeTokens.radiusMd),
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
                            maxLines = 2,
                            softWrap = true,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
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
                        .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                        .background(colors.surfaceControl)
                        .studioSurfaceClickable(
                            shape = RoundedCornerShape(StudioShapeTokens.radiusMd),
                            role = Role.Button,
                        ) {
                            if (isLocked) {
                                currentOnLockedAttempt?.invoke()
                            } else {
                                // Reset ONLY camera fields; persistence is delegated
                                // strictly to onResetCamera() so PBR lights / IBL / WBOIT
                                // are preserved and exactly one Undo entry is recorded.
                                val reset =
                                    latestState[0].copy(
                                        fovDeg = 45f,
                                        nearPlane = 0.1f,
                                        farPlane = 100f,
                                        aperture = 2.8f,
                                    )
                                state = reset
                                latestState[0] = reset
                                onResetCamera()
                            }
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
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        StudioCollapsibleSection(
            title = "CAMERA",
            initiallyExpanded = false,
        ) {
            Box(
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                        .background(if (hasCameraKeyframes) colors.accentPrimary else colors.surfaceControl)
                        .studioSurfaceClickable(
                            shape = RoundedCornerShape(StudioShapeTokens.radiusMd),
                            role = Role.Button,
                            onClick = guardedKeyCamera,
                        ).semantics(mergeDescendants = true) {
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
                        maxLines = 2,
                        softWrap = true,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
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
            )
            InspectorSliderRow(
                label = "Near",
                valueText = String.format(java.util.Locale.US, "%.2f", state.nearPlane),
                value = state.nearPlane,
                valueRange = 0.01f..1f,
                onValueChange = { update(state.copy(nearPlane = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
            )
            InspectorSliderRow(
                label = "Far",
                valueText = "${state.farPlane.roundToInt()}",
                value = state.farPlane,
                valueRange = 10f..500f,
                onValueChange = { update(state.copy(farPlane = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
            )
            InspectorSliderRow(
                label = "Aperture",
                valueText = String.format(java.util.Locale.US, "f/%.1f", state.aperture),
                value = state.aperture,
                valueRange = 1.4f..16f,
                onValueChange = { update(state.copy(aperture = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                LensPresets.forEach { (label, fovDeg) ->
                    InspectorPresetChip(label, "stage3d_lens_preset_$label", isLocked, touchTarget) {
                        applyPreset(state.copy(fovDeg = fovDeg))
                    }
                }
            }
        }

        StudioCollapsibleSection(
            title = "PBR LIGHT RIG",
            initiallyExpanded = false,
            statusText = if (state.autoIbl) "AUTO-IBL" else "MANUAL IBL",
        ) {
            InspectorSliderRow(
                label = "Key",
                valueText = "${(state.keyLight * 100).roundToInt()}%",
                value = state.keyLight,
                valueRange = 0f..2f,
                onValueChange = { update(state.copy(keyLight = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
            )
            InspectorSliderRow(
                label = "Fill",
                valueText = "${(state.fillLight * 100).roundToInt()}%",
                value = state.fillLight,
                valueRange = 0f..2f,
                onValueChange = { update(state.copy(fillLight = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
            )
            InspectorSliderRow(
                label = "Rim",
                valueText = "${(state.rimLight * 100).roundToInt()}%",
                value = state.rimLight,
                valueRange = 0f..2f,
                onValueChange = { update(state.copy(rimLight = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
            )
            InspectorSliderRow(
                label = "IBL Intensity",
                valueText = String.format(java.util.Locale.US, "%.2f", state.iblIntensity),
                value = state.iblIntensity,
                valueRange = 0f..4f,
                onValueChange = { update(state.copy(iblIntensity = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
            )
            InspectorToggleRow(
                label = "Auto-IBL probe",
                checked = state.autoIbl,
                onCheckedChange = {
                    if (isLocked) {
                        currentOnLockedAttempt?.invoke()
                    } else {
                        val next = state.copy(autoIbl = it)
                        update(next)
                        currentOnStateCommit(next)
                    }
                },
                minTouchTarget = touchTarget,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                LightPresets.forEach { preset ->
                    InspectorPresetChip(preset.label, "stage3d_light_preset_${preset.tag}", isLocked, touchTarget) {
                        applyPreset(preset.applyTo(state))
                    }
                }
            }
        }

        StudioCollapsibleSection(
            title = "TRANSPARENCY",
            initiallyExpanded = false,
            statusText = if (effectiveWboit) "WBOIT" else "TIER-3 DEPTH-SORT",
        ) {
            InspectorToggleRow(
                label = "WBOIT (weighted blended OIT)",
                checked = effectiveWboit,
                onCheckedChange = {
                    if (isLocked) {
                        currentOnLockedAttempt?.invoke()
                    } else {
                        val next = state.copy(wboitEnabled = it)
                        update(next)
                        currentOnStateCommit(next)
                    }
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
                .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                ).padding(horizontal = 4.dp, vertical = 6.dp),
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
                Text(
                    text = supporting,
                    color = colors.inkSecondary,
                    fontSize = 10.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        ObsidianPillBadge(
            text = if (checked) "ON" else "OFF",
            statusColor = if (checked) colors.accentPrimary else colors.inkMuted,
        )
    }
}

/** TASK-048 §4.4: preset chip; locked chips stay tappable but only report the guard. */
@Composable
private fun InspectorPresetChip(
    label: String,
    testTag: String,
    isLocked: Boolean,
    minTouchTarget: Dp,
    onClick: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    val shape = RoundedCornerShape(StudioShapeTokens.radiusMd)
    Box(
        modifier =
            Modifier
                .defaultMinSize(minWidth = minTouchTarget, minHeight = minTouchTarget)
                .studioSurfaceClickable(
                    shape = shape,
                    containerColor = if (isLocked) colors.surfaceElevated else colors.surfaceControl,
                    role = Role.Button,
                    onClick = onClick,
                ).semantics {
                    if (isLocked) stateDescription = "Locked"
                }.testTag(testTag)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (isLocked) colors.inkMuted else colors.inkPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private val LensPresets = listOf("24mm" to 53.1f, "35mm" to 37.8f, "50mm" to 27.0f, "85mm" to 16.1f)
private data class LightPresetValues(
    val label: String,
    val tag: String,
    val keyLight: Float,
    val fillLight: Float,
    val rimLight: Float,
    val iblIntensity: Float,
    val autoIbl: Boolean,
)
private fun LightPresetValues.applyTo(state: Stage3DInspectorState): Stage3DInspectorState =
    state.copy(
        keyLight = keyLight,
        fillLight = fillLight,
        rimLight = rimLight,
        iblIntensity = iblIntensity,
        autoIbl = autoIbl,
    )
private val LightPresets = listOf(
        LightPresetValues("Studio", "studio", 1.15f, 0.55f, 0.65f, 1.1f, true),
        LightPresetValues("Rim Light", "rim_light", 0.85f, 0.25f, 1.45f, 0.8f, false),
        LightPresetValues("Daylight", "daylight", 1.4f, 0.75f, 0.4f, 1.6f, true),
        LightPresetValues("Reset", "reset", 1f, 0.45f, 0.7f, 1.0f, true),
    )

private fun finiteInRange(
    value: Float,
    fallback: Float,
    range: ClosedFloatingPointRange<Float>,
): Float = (if (value.isFinite()) value else fallback).coerceIn(range.start, range.endInclusive)

private fun Stage3DInspectorState.sanitized(): Stage3DInspectorState =
    copy(
        fovDeg = finiteInRange(fovDeg, 45f, 10f..120f),
        nearPlane = finiteInRange(nearPlane, 0.1f, 0.01f..1f),
        farPlane = finiteInRange(farPlane, 100f, 10f..500f),
        aperture = finiteInRange(aperture, 2.8f, 1.4f..16f),
        keyLight = finiteInRange(keyLight, 1f, 0f..2f),
        fillLight = finiteInRange(fillLight, 0.45f, 0f..2f),
        rimLight = finiteInRange(rimLight, 0.7f, 0f..2f),
        iblIntensity = finiteInRange(iblIntensity, 1.0f, 0f..4f),
    )

@Composable
private fun InspectorSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit = {},
    onDragStateChanged: (Boolean) -> Unit = {},
) {
    StudioCapsuleSlider(
        label = label,
        value = value,
        valueRange = valueRange,
        formattedValue = valueText,
        onValueChange = { next ->
            onDragStateChanged(true)
            onValueChange(next)
        },
        onValueChangeFinished = {
            onDragStateChanged(false)
            onValueChangeFinished()
        },
        onValueChangeCancelled = { onDragStateChanged(false) },
        modifier = Modifier.fillMaxWidth(),
    )
}
