/*
 * Kinetix3D Studio — :ui-studio
 * Obsidian 3D particle & physics inspector: emitter rate / velocity / lifetime,
 * gravity, turbulence, ground & sphere colliders and the Tier-3 particle caps
 * (<= 2_000 preview / 8_000 export).
 */

package com.kinetix3d.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.StudioCapsuleSlider
import com.kinetix3d.ui.theme.StudioCard
import com.kinetix3d.ui.theme.StudioDensityTokens
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Tier-3 preview particle cap. */
const val TIER3_PARTICLE_PREVIEW_CAP = 2_000

/** Tier-3 export particle cap. */
const val TIER3_PARTICLE_EXPORT_CAP = 8_000

/** Tier-1/2 preview particle cap. */
const val TIER1_PARTICLE_PREVIEW_CAP = 20_000

/** Tier-1/2 export particle cap (matches ParticleBudgetPolicy TIER_2/TIER_1 export). */
const val TIER1_PARTICLE_EXPORT_CAP = 50_000

/** Preview cap for the device tier. */
fun particlePreviewCap(isTier3: Boolean): Int = if (isTier3) TIER3_PARTICLE_PREVIEW_CAP else TIER1_PARTICLE_PREVIEW_CAP

/** Export cap for the device tier. */
fun particleExportCap(isTier3: Boolean): Int = if (isTier3) TIER3_PARTICLE_EXPORT_CAP else TIER1_PARTICLE_EXPORT_CAP

/** Hoisted particle/physics inspector values. */
data class Particles3DPhysicsState(
    val emitterRate: Float = 120f,
    val velocity: Float = 1.5f,
    val lifetimeSec: Float = 2.5f,
    val gravity: Float = -9.8f,
    val turbulence: Float = 0.25f,
    val groundCollider: Boolean = true,
    val sphereCollider: Boolean = false,
    val frustumCullEnabled: Boolean = true,
    val depthSortEnabled: Boolean = true,
    val bokehDofEnabled: Boolean = false,
    val bokehFocusDistance: Float = 5.0f,
    val bokehFStop: Float = 2.8f,
)

/** Steady-state live particle estimate for [state]. */
fun estimatedLiveParticles(state: Particles3DPhysicsState): Int {
    val rate = if (state.emitterRate.isFinite()) state.emitterRate.coerceAtLeast(0f) else 0f
    val life = if (state.lifetimeSec.isFinite()) state.lifetimeSec.coerceAtLeast(0f) else 0f
    val product = rate.toDouble() * life.toDouble()
    return if (product.isFinite() && product <= Int.MAX_VALUE.toDouble()) {
        product.roundToInt().coerceAtLeast(0)
    } else {
        0
    }
}

/** Returns [value] when finite, otherwise the slider default [fallback]. */
private fun finiteOrDefault(
    value: Float,
    fallback: Float,
): Float = if (value.isFinite()) value else fallback

/** Clamps [value] into [range], falling back to [fallback] when non-finite. */
private fun finiteInRange(
    value: Float,
    fallback: Float,
    range: ClosedFloatingPointRange<Float>,
): Float = (if (value.isFinite()) value else fallback).coerceIn(range.start, range.endInclusive)

/**
 * Obsidian particle & physics inspector. Self-contained state initialized from
 * [initial] and reported through [onStateChange].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Particles3DPhysicsPanel(
    modifier: Modifier = Modifier,
    initial: Particles3DPhysicsState = Particles3DPhysicsState(),
    isTier3: Boolean = false,
    isLocked: Boolean = false,
    onLockedAttempt: (() -> Unit)? = null,
    layoutMode: StudioLayoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
    onStateChange: (Particles3DPhysicsState) -> Unit = {},
    onStateCommit: (Particles3DPhysicsState) -> Unit = {},
) {
    val screenHeightDp = LocalConfiguration.current.screenHeightDp
    val touchTarget = Stage3DViewportMath.touchTarget(layoutMode, screenHeightDp).coerceAtLeast(48.dp)
    // FIX-005: do not key state on `initial` — upserting a missing node on the
    // first drag changes `initial` mid-gesture and would reset the slider.
    // External sync (undo/redo) applies only while no slider is dragging.
    var state by remember { mutableStateOf(initial) }
    val latestState = remember { arrayOf(state) }
    val isDragging = remember { booleanArrayOf(false) }
    LaunchedEffect(initial) {
        if (!isDragging[0]) {
            val safeInitial =
                initial.copy(
                    bokehFocusDistance = finiteInRange(initial.bokehFocusDistance, 5.0f, 0.2f..100f),
                    bokehFStop = finiteInRange(initial.bokehFStop, 2.8f, 1.4f..16f),
                )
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
    LaunchedEffect(resetFeedback, resetNonce) {
        if (resetFeedback) {
            delay(2_000L)
            resetFeedback = false
        }
    }
    val sectionGap = if (screenHeightDp < 480) 6.dp else StudioDensityTokens.sectionGap
    val colors = LocalKinetixColors.current

    fun update(next: Particles3DPhysicsState) {
        if (isLocked) {
            currentOnLockedAttempt?.invoke()
            return
        }
        state = next
        latestState[0] = next
        onStateChange(next)
    }

    fun commit(next: Particles3DPhysicsState) {
        update(next)
        currentOnStateCommit(next)
    }
    val onSliderFinished: () -> Unit = {
        if (isLocked) currentOnLockedAttempt?.invoke() else currentOnStateCommit(latestState[0])
    }
    val liveParticles = estimatedLiveParticles(state)
    val overPreviewCap = liveParticles > particlePreviewCap(isTier3)
    // Non-finite slider fields fall back to their state defaults before formatting or
    // reaching ProgressBarRangeInfo, so neither text nor semantics can carry NaN/Infinity.
    val safeRate = finiteOrDefault(state.emitterRate, 120f)
    val safeVelocity = finiteOrDefault(state.velocity, 1.5f)
    val safeLifetime = finiteOrDefault(state.lifetimeSec, 2.5f)
    val safeGravity = finiteOrDefault(state.gravity, -9.8f)
    val safeTurbulence = finiteOrDefault(state.turbulence, 0.25f)
    val safeBokehFocus = finiteInRange(state.bokehFocusDistance, 5.0f, 0.2f..100f)
    val safeBokehFStop = finiteInRange(state.bokehFStop, 2.8f, 1.4f..16f)

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .semantics { if (isLocked) stateDescription = "Locked" },
        verticalArrangement = Arrangement.spacedBy(sectionGap),
    ) {
        StudioCard {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                ParticleSectionLabel("PARTICLES 3D", Modifier.padding(end = 6.dp))
                ObsidianPillBadge(
                    text = if (isTier3) "TIER-3" else "TIER-1",
                    statusColor = if (isTier3) colors.semanticWarn else colors.accentPrimary,
                )
            }
            ObsidianPillBadge(
                text =
                    "≤ ${particlePreviewCap(isTier3) / 1000}k prev · ≤ ${particleExportCap(isTier3) / 1000}k exp",
                statusColor = if (overPreviewCap) colors.semanticWarn else colors.accentPrimary,
            )
            Text(
                text =
                    if (isTier3) "Tier-3 clamps the solver to the caps above." else "Full-resolution particle budget.",
                color = colors.inkSecondary,
                style = MaterialTheme.typography.bodySmall,
            )
            if (overPreviewCap) {
                Text(
                    text = "Preview capped at ${particlePreviewCap(isTier3)} particles",
                    color = LocalKinetixColors.current.semanticWarn,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }

        StudioCard {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                ParticleSectionLabel("EMITTER", Modifier.padding(end = 6.dp))
                ObsidianPillBadge(
                    text = "$liveParticles live",
                    statusColor = if (overPreviewCap) colors.semanticWarn else colors.inkMuted,
                )
            }
            ParticleSliderRow(
                label = "Rate",
                valueText = "${safeRate.roundToInt()}/s",
                value = safeRate,
                valueRange = 10f..1_000f,
                onValueChange = { update(state.copy(emitterRate = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
                testTag = "particles3d_rate",
                isLocked = isLocked,
                onLockedAttempt = lockedAttempt,
            )
            ParticleSliderRow(
                label = "Velocity",
                valueText = String.format(java.util.Locale.US, "%.2f", safeVelocity),
                value = safeVelocity,
                valueRange = 0f..10f,
                onValueChange = { update(state.copy(velocity = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
                testTag = "particles3d_velocity",
                isLocked = isLocked,
                onLockedAttempt = lockedAttempt,
            )
            ParticleSliderRow(
                label = "Lifetime",
                valueText = String.format(java.util.Locale.US, "%.1fs", safeLifetime),
                value = safeLifetime,
                valueRange = 0.25f..10f,
                onValueChange = { update(state.copy(lifetimeSec = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
                testTag = "particles3d_lifetime",
                isLocked = isLocked,
                onLockedAttempt = lockedAttempt,
            )
        }

        StudioCard {
            ParticleSectionLabel("FORCES")
            ParticleSliderRow(
                label = "Gravity",
                valueText = String.format(java.util.Locale.US, "%.1f", safeGravity),
                value = safeGravity,
                valueRange = -20f..10f,
                onValueChange = { update(state.copy(gravity = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
                testTag = "particles3d_gravity",
                isLocked = isLocked,
                onLockedAttempt = lockedAttempt,
            )
            ParticleSliderRow(
                label = "Turbulence",
                valueText = String.format(java.util.Locale.US, "%.2f", safeTurbulence),
                value = safeTurbulence,
                valueRange = 0f..2f,
                onValueChange = { update(state.copy(turbulence = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
                testTag = "particles3d_turbulence",
                isLocked = isLocked,
                onLockedAttempt = lockedAttempt,
            )
        }

        StudioCard {
            ParticleSectionLabel("COLLIDERS")
            ParticleToggleRow(
                label = "Ground plane",
                checked = state.groundCollider,
                onCheckedChange = { commit(state.copy(groundCollider = it)) },
                minTouchTarget = touchTarget,
                isLocked = isLocked,
                onLockedAttempt = lockedAttempt,
            )
            ParticleToggleRow(
                label = "Sphere collider",
                checked = state.sphereCollider,
                onCheckedChange = { commit(state.copy(sphereCollider = it)) },
                minTouchTarget = touchTarget,
                isLocked = isLocked,
                onLockedAttempt = lockedAttempt,
            )
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                        .clickable {
                            if (isLocked) {
                                currentOnLockedAttempt?.invoke()
                            } else {
                                val defaults = Particles3DPhysicsState()
                                state = defaults
                                latestState[0] = defaults
                                onStateChange(defaults)
                                currentOnStateCommit(defaults)
                                resetFeedback = true
                                resetNonce++
                            }
                        }.padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Reset Defaults",
                    color = if (isLocked) colors.inkMuted else colors.accentPrimary,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 2,
                    softWrap = true,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (resetFeedback) {
                Text(
                    text = "Particles reset to defaults",
                    color = LocalKinetixColors.current.accentPrimary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }

        StudioCard {
            var cullingExpanded by rememberSaveable { mutableStateOf(false) }
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = touchTarget.coerceAtLeast(48.dp))
                        .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                        .clickable(role = Role.Button) { cullingExpanded = !cullingExpanded }
                        .testTag("particles3d_culling_bokeh_header")
                        .semantics { stateDescription = if (cullingExpanded) "Expanded" else "Collapsed" },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ParticleSectionLabel("CULLING & BOKEH", Modifier.weight(1f))
                Icon(
                    imageVector = if (cullingExpanded) StudioIcons.ArrowDown else StudioIcons.ArrowRight,
                    contentDescription = null,
                    tint = LocalKinetixColors.current.inkSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (cullingExpanded) {
                ParticleToggleRow(
                    label = "Frustum cull",
                    checked = state.frustumCullEnabled,
                    onCheckedChange = { commit(state.copy(frustumCullEnabled = it)) },
                    minTouchTarget = touchTarget,
                    isLocked = isLocked,
                    onLockedAttempt = lockedAttempt,
                    testTag = "particles3d_toggle_frustum_cull",
                )
                ParticleToggleRow(
                    label = "Depth sort (Z)",
                    checked = state.depthSortEnabled,
                    onCheckedChange = { commit(state.copy(depthSortEnabled = it)) },
                    minTouchTarget = touchTarget,
                    isLocked = isLocked,
                    onLockedAttempt = lockedAttempt,
                    testTag = "particles3d_toggle_depth_sort",
                )
                ParticleToggleRow(
                    label = "Bokeh DOF",
                    checked = state.bokehDofEnabled,
                    onCheckedChange = { commit(state.copy(bokehDofEnabled = it)) },
                    minTouchTarget = touchTarget,
                    supporting =
                        "Particle Bokeh override (independent of 3D Stage camera); " +
                            "enable to adjust Focus & f-stop",
                    isLocked = isLocked,
                    onLockedAttempt = lockedAttempt,
                    testTag = "particles3d_toggle_bokeh_dof",
                )
                ParticleSliderRow(
                    label = "Focus",
                    valueText = String.format(java.util.Locale.US, "%.1fm", safeBokehFocus),
                    value = safeBokehFocus,
                    valueRange = 0.2f..100f,
                    onValueChange = { update(state.copy(bokehFocusDistance = it)) },
                    onValueChangeFinished = onSliderFinished,
                    onDragStateChanged = { dragging -> isDragging[0] = dragging },
                    minTouchTarget = touchTarget,
                    testTag = "particles3d_bokeh_focus_distance",
                    enabled = state.bokehDofEnabled,
                    isLocked = isLocked,
                    onLockedAttempt = lockedAttempt,
                )
                ParticleSliderRow(
                    label = "f-stop",
                    valueText = String.format(java.util.Locale.US, "f/%.1f", safeBokehFStop),
                    value = safeBokehFStop,
                    valueRange = 1.4f..16f,
                    onValueChange = { update(state.copy(bokehFStop = it)) },
                    onValueChangeFinished = onSliderFinished,
                    onDragStateChanged = { dragging -> isDragging[0] = dragging },
                    minTouchTarget = touchTarget,
                    testTag = "particles3d_bokeh_fstop",
                    enabled = state.bokehDofEnabled,
                    isLocked = isLocked,
                    onLockedAttempt = lockedAttempt,
                )
            }
        }
    }
}

@Composable
private fun ParticleSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        color = LocalKinetixColors.current.inkSecondary,
        style = MaterialTheme.typography.labelMedium,
        modifier = modifier.semantics { heading() },
    )
}

@Composable
private fun ParticleToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    minTouchTarget: Dp,
    supporting: String? = null,
    isLocked: Boolean = false,
    onLockedAttempt: () -> Unit = {},
    testTag: String? = null,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = minTouchTarget)
                .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
                .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                .toggleable(
                    value = checked,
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
                color = LocalKinetixColors.current.inkPrimary,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                softWrap = true,
                overflow = TextOverflow.Ellipsis,
            )
            if (supporting != null) {
                Text(
                    text = supporting,
                    color = LocalKinetixColors.current.inkSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        ObsidianPillBadge(
            text = if (checked) "ON" else "OFF",
            statusColor =
                if (checked) {
                    LocalKinetixColors.current.accentPrimary
                } else {
                    LocalKinetixColors.current.inkMuted
                },
        )
    }
}

@Composable
private fun ParticleSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit = {},
    onDragStateChanged: (Boolean) -> Unit = {},
    minTouchTarget: Dp = 48.dp,
    testTag: String? = null,
    enabled: Boolean = true,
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
                // FIX-005: block external `initial` sync for the whole gesture.
                if (!isLocked) onDragStateChanged(true)
                onValueChange(next)
            },
            onValueChangeFinished = {
                onDragStateChanged(false)
                onValueChangeFinished()
            },
            onValueChangeCancelled = { onDragStateChanged(false) },
            enabled = enabled && !isLocked,
            modifier = containerModifier.then(sliderModifier),
        )
    }
    if (isLocked) {
        LockedSliderShell(label, testTag, onLockedAttempt, slider)
    } else {
        slider(Modifier)
    }
}
