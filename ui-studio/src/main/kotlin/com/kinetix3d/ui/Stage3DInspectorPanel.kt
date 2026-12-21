/*
 * Kinetix3D Studio — :ui-studio
 * Obsidian 3D stage inspector: .glb import trigger, camera FOV/near/far/
 * aperture, PBR key/fill/rim light rig, Auto-IBL and the WBOIT vs Tier-3
 * depth-sort transparency status.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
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
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

const val IBL_PROBE_SCALAR = "SCALAR"
const val IBL_PROBE_SH_L2 = "SH_L2_CUBEMAP"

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
    /** Auto-IBL probe mode: [IBL_PROBE_SCALAR] or [IBL_PROBE_SH_L2]. */
    val iblProbeMode: String = IBL_PROBE_SCALAR,
    /** Scene camera focus distance in meters (0.2..100). */
    val focusDistance: Float = 5.0f,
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
    onResetCamera: (() -> Unit)? = null,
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
    val lockedAttempt: () -> Unit = { currentOnLockedAttempt?.invoke() }
    var resetFeedback by remember { mutableStateOf(false) }
    var resetNonce by remember { mutableIntStateOf(0) }
    LaunchedEffect(resetFeedback, resetNonce, isLocked) {
        if (isLocked) resetFeedback = false
        if (resetFeedback) {
            delay(2_000L)
            resetFeedback = false
        }
    }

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
        if (isLocked) return currentOnLockedAttempt?.invoke() ?: Unit
        val safeNext = next.sanitized()
        update(safeNext)
        currentOnStateCommit(safeNext)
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
    val plateModifier =
        Modifier
            .fillMaxWidth()
            .background(colors.surfaceElevated, RoundedCornerShape(StudioShapeTokens.radiusMd))
            .padding(horizontal = 2.dp, vertical = 4.dp)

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
                                // Reset ONLY camera fields; a host onResetCamera keeps a
                                // single Undo entry, otherwise persist via onStateCommit.
                                val reset =
                                    latestState[0]
                                        .copy(
                                            fovDeg = 45f,
                                            nearPlane = 0.1f,
                                            farPlane = 100f,
                                            aperture = 2.8f,
                                            focusDistance = 5f,
                                        ).sanitized()
                                state = reset
                                latestState[0] = reset
                                if (onResetCamera != null) onResetCamera() else currentOnStateCommit(reset)
                                resetFeedback = true
                                resetNonce++
                            }
                        }.padding(horizontal = 10.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Reset Camera",
                    color = colors.inkPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    softWrap = true,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (resetFeedback) {
                Text(
                    text = "Camera reset to defaults",
                    color = colors.accentPrimary,
                    fontSize = 11.sp,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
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
            Column(
                modifier = plateModifier,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                InspectorSliderRow(
                    label = "FOV",
                    valueText = "${state.fovDeg.roundToInt()}°",
                    value = state.fovDeg,
                    valueRange = 10f..120f,
                    onValueChange = { update(state.copy(fovDeg = it)) },
                    onValueChangeFinished = onSliderFinished,
                    onDragStateChanged = { dragging -> isDragging[0] = dragging },
                    minTouchTarget = touchTarget,
                    testTag = "stage3d_fov",
                    isLocked = isLocked,
                    onLockedAttempt = lockedAttempt,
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
                    testTag = "stage3d_near",
                    isLocked = isLocked,
                    onLockedAttempt = lockedAttempt,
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
                    testTag = "stage3d_far",
                    isLocked = isLocked,
                    onLockedAttempt = lockedAttempt,
                )
                Text("Scene camera focus & aperture", color = colors.inkSecondary, fontSize = 10.sp)
                InspectorSliderRow(
                    label = "Aperture",
                    valueText = String.format(java.util.Locale.US, "f/%.1f", state.aperture),
                    value = state.aperture,
                    valueRange = 1.4f..16f,
                    onValueChange = { update(state.copy(aperture = it)) },
                    onValueChangeFinished = onSliderFinished,
                    onDragStateChanged = { dragging -> isDragging[0] = dragging },
                    minTouchTarget = touchTarget,
                    testTag = "stage3d_aperture_bokeh",
                    isLocked = isLocked,
                    onLockedAttempt = lockedAttempt,
                )
                InspectorSliderRow(
                    label = "Focus",
                    valueText = String.format(java.util.Locale.US, "%.1fm", state.focusDistance),
                    value = state.focusDistance,
                    valueRange = 0.2f..100f,
                    onValueChange = { update(state.copy(focusDistance = it)) },
                    onValueChangeFinished = onSliderFinished,
                    onDragStateChanged = { dragging -> isDragging[0] = dragging },
                    minTouchTarget = touchTarget,
                    testTag = "stage3d_focus_distance",
                    isLocked = isLocked,
                    onLockedAttempt = lockedAttempt,
                )
            }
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
            Column(
                modifier = plateModifier,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                InspectorSliderRow(
                    label = "Key",
                    valueText = "${(state.keyLight * 100).roundToInt()}%",
                    value = state.keyLight,
                    valueRange = 0f..2f,
                    onValueChange = { update(state.copy(keyLight = it)) },
                    onValueChangeFinished = onSliderFinished,
                    onDragStateChanged = { dragging -> isDragging[0] = dragging },
                    minTouchTarget = touchTarget,
                    testTag = "stage3d_key",
                    isLocked = isLocked,
                    onLockedAttempt = lockedAttempt,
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
                    testTag = "stage3d_fill",
                    isLocked = isLocked,
                    onLockedAttempt = lockedAttempt,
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
                    testTag = "stage3d_rim",
                    isLocked = isLocked,
                    onLockedAttempt = lockedAttempt,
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
                    testTag = "stage3d_ibl_intensity",
                    isLocked = isLocked,
                    onLockedAttempt = lockedAttempt,
                )
                Text("Auto-IBL SH Probe Mode", color = colors.inkSecondary, fontSize = 10.sp)
                FlowRow(
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IblProbeModeChip(
                        label = "Scalar",
                        testTag = "stage3d_ibl_mode_scalar",
                        selected = state.iblProbeMode == IBL_PROBE_SCALAR,
                        isLocked = isLocked,
                        minTouchTarget = touchTarget,
                        onLockedAttempt = lockedAttempt,
                    ) {
                        applyPreset(state.copy(iblProbeMode = IBL_PROBE_SCALAR))
                    }
                    IblProbeModeChip(
                        label = "SH-L2 Cubemap",
                        testTag = "stage3d_ibl_mode_sh_l2",
                        selected = state.iblProbeMode == IBL_PROBE_SH_L2,
                        isLocked = isLocked,
                        minTouchTarget = touchTarget,
                        onLockedAttempt = lockedAttempt,
                    ) {
                        applyPreset(state.copy(iblProbeMode = IBL_PROBE_SH_L2))
                    }
                }
            }
            InspectorToggleRow(
                label = "Auto-IBL probe",
                checked = state.autoIbl,
                onCheckedChange = {
                    val next = state.copy(autoIbl = it)
                    update(next)
                    currentOnStateCommit(next)
                },
                minTouchTarget = touchTarget,
                isLocked = isLocked,
                onLockedAttempt = lockedAttempt,
                testTag = "stage3d_toggle_auto_ibl",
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
                isLocked = isLocked,
                onLockedAttempt = lockedAttempt,
                testTag = "stage3d_toggle_wboit",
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
    isLocked: Boolean = false,
    onLockedAttempt: () -> Unit = {},
    testTag: String? = null,
) {
    val colors = LocalKinetixColors.current
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = minTouchTarget)
                .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
                .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = { if (isLocked) onLockedAttempt() else onCheckedChange(it) },
                ).semantics(mergeDescendants = true) { stateDescription = if (checked) "On" else "Off" }
                .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                color = if (enabled) colors.inkPrimary else colors.inkMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                softWrap = true,
                overflow = TextOverflow.Ellipsis,
            )
            if (supporting != null) {
                Text(supporting, color = colors.inkSecondary, fontSize = 10.sp, maxLines = 2)
            }
        }
        ObsidianPillBadge(
            text = if (checked) "ON" else "OFF",
            statusColor = if (checked) colors.accentPrimary else colors.inkMuted,
        )
    }
}

@Composable
private fun InspectorPresetChip(
    label: String,
    testTag: String,
    isLocked: Boolean,
    minTouchTarget: Dp,
    onClick: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    Box(
        modifier =
            Modifier
                .defaultMinSize(minWidth = minTouchTarget, minHeight = minTouchTarget)
                .studioSurfaceClickable(
                    shape = RoundedCornerShape(StudioShapeTokens.radiusMd),
                    containerColor = if (isLocked) colors.surfaceElevated else colors.surfaceControl,
                    role = Role.Button,
                    onClick = onClick,
                ).semantics { if (isLocked) stateDescription = "Locked" }
                .testTag(testTag)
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

/** TASK-060: Auto-IBL SH probe mode radio chip with 48.dp targets and wrapped labels. */
@Composable
private fun IblProbeModeChip(
    label: String,
    testTag: String,
    selected: Boolean,
    isLocked: Boolean,
    minTouchTarget: Dp,
    onLockedAttempt: () -> Unit,
    onClick: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    Box(
        modifier =
            Modifier
                .defaultMinSize(minWidth = minTouchTarget, minHeight = minTouchTarget)
                .testTag(testTag)
                .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                .background(if (selected) colors.accentSoft else colors.surfaceControl)
                .selectable(
                    selected = selected,
                    role = Role.RadioButton,
                    onClick = { if (isLocked) onLockedAttempt() else onClick() },
                ).semantics { if (isLocked) stateDescription = "Locked" }
                .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) colors.accentPrimary else colors.inkPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            softWrap = true,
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
    val iblProbeMode: String? = null,
)

private fun LightPresetValues.applyTo(state: Stage3DInspectorState): Stage3DInspectorState =
    state.copy(
        keyLight = keyLight,
        fillLight = fillLight,
        rimLight = rimLight,
        iblIntensity = iblIntensity,
        autoIbl = autoIbl,
        iblProbeMode = iblProbeMode ?: state.iblProbeMode,
    )

private val LightPresets =
    listOf(
        LightPresetValues("Studio", "studio", 1.15f, 0.55f, 0.65f, 1.1f, true),
        LightPresetValues("Rim Light", "rim_light", 0.85f, 0.25f, 1.45f, 0.8f, false),
        LightPresetValues("Daylight", "daylight", 1.4f, 0.75f, 0.4f, 1.6f, true),
        LightPresetValues("Reset", "reset", 1f, 0.45f, 0.7f, 1.0f, true, IBL_PROBE_SCALAR),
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
        focusDistance = finiteInRange(focusDistance, 5.0f, 0.2f..100f),
        iblProbeMode = if (iblProbeMode == IBL_PROBE_SH_L2) IBL_PROBE_SH_L2 else IBL_PROBE_SCALAR,
    )

/** TASK-060: responsive locked-slider shell shared with [Particles3DPhysicsPanel]. */
@Composable
internal fun LockedSliderShell(
    label: String,
    testTag: String?,
    onLockedAttempt: () -> Unit,
    slider: @Composable (Modifier) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stack = maxWidth <= 320.dp || (maxWidth <= 360.dp && LocalDensity.current.fontScale >= 1.15f)
        if (stack) {
            Column(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().pointerInput(Unit) { detectTapGestures { onLockedAttempt() } }) {
                    slider(Modifier)
                }
                LockedSliderUnlockButton(label, testTag?.let { "${it}_lock" }, onLockedAttempt)
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).pointerInput(Unit) { detectTapGestures { onLockedAttempt() } }) {
                    slider(Modifier)
                }
                LockedSliderUnlockButton(label, testTag?.let { "${it}_lock" }, onLockedAttempt)
            }
        }
    }
}

/** TASK-060: sole focusable unlock action for a track-locked slider. */
@Composable
internal fun LockedSliderUnlockButton(
    label: String,
    testTag: String?,
    onLockedAttempt: () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
                .semantics(mergeDescendants = true) { contentDescription = "Unlock $label" }
                .clickable(role = Role.Button, onClickLabel = "Unlock track", onClick = onLockedAttempt),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = StudioIcons.Lock,
            contentDescription = null,
            tint = LocalKinetixColors.current.semanticWarn,
            modifier = Modifier.size(16.dp),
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
    minTouchTarget: Dp = 48.dp,
    testTag: String? = null,
    isLocked: Boolean = false,
    onLockedAttempt: () -> Unit = {},
) {
    val sliderModifier =
        Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = minTouchTarget.coerceAtLeast(48.dp))
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
    val slider: @Composable (Modifier) -> Unit = { containerModifier ->
        StudioCapsuleSlider(
            label = label,
            value = value,
            valueRange = valueRange,
            formattedValue = valueText,
            onValueChange = { next ->
                if (!isLocked) onDragStateChanged(true)
                onValueChange(next)
            },
            onValueChangeFinished = {
                onDragStateChanged(false)
                onValueChangeFinished()
            },
            onValueChangeCancelled = { onDragStateChanged(false) },
            enabled = !isLocked,
            modifier = containerModifier.then(sliderModifier),
        )
    }
    if (isLocked) {
        LockedSliderShell(label, testTag, onLockedAttempt, slider)
    } else {
        slider(Modifier)
    }
}
