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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalConfiguration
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
import com.kinetix3d.ui.theme.StudioShapeTokens
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Tier-3 preview particle cap. */
const val TIER3_PARTICLE_PREVIEW_CAP = 2_000

/** Tier-3 export particle cap. */
const val TIER3_PARTICLE_EXPORT_CAP = 8_000

/** Tier-1/2 preview particle cap. */
const val TIER1_PARTICLE_PREVIEW_CAP = 20_000

/** Tier-1/2 export particle cap. */
const val TIER1_PARTICLE_EXPORT_CAP = 100_000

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
    val touchTarget =
        Stage3DViewportMath
            .touchTarget(
                layoutMode,
                androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp,
            ).coerceAtLeast(48.dp)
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
    val currentOnLockedAttempt by rememberUpdatedState(onLockedAttempt)
    var resetFeedback by remember { mutableStateOf(false) }
    var resetNonce by remember { mutableIntStateOf(0) }
    LaunchedEffect(resetFeedback, resetNonce) {
        if (resetFeedback) {
            delay(2_000L)
            resetFeedback = false
        }
    }
    val sectionGap =
        if (LocalConfiguration.current.screenHeightDp < 480) 6.dp else StudioDensityTokens.sectionGap

    fun update(next: Particles3DPhysicsState) {
        if (isLocked) {
            currentOnLockedAttempt?.invoke()
            return
        }
        state = next
        latestState[0] = next
        onStateChange(next)
    }
    val onSliderFinished: () -> Unit = {
        if (isLocked) currentOnLockedAttempt?.invoke() else currentOnStateCommit(latestState[0])
    }
    val previewCap = particlePreviewCap(isTier3)
    val exportCap = particleExportCap(isTier3)
    val liveParticles = estimatedLiveParticles(state)
    val overPreviewCap = liveParticles > previewCap
    // Non-finite slider fields fall back to their state defaults before formatting or
    // reaching ProgressBarRangeInfo, so neither text nor semantics can carry NaN/Infinity.
    val safeRate = finiteOrDefault(state.emitterRate, 120f)
    val safeVelocity = finiteOrDefault(state.velocity, 1.5f)
    val safeLifetime = finiteOrDefault(state.lifetimeSec, 2.5f)
    val safeGravity = finiteOrDefault(state.gravity, -9.8f)
    val safeTurbulence = finiteOrDefault(state.turbulence, 0.25f)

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
                    statusColor =
                        if (isTier3) {
                            LocalKinetixColors.current.semanticWarn
                        } else {
                            LocalKinetixColors.current.accentPrimary
                        },
                )
            }
            ObsidianPillBadge(
                text = "≤ ${previewCap / 1000}k prev · ≤ ${exportCap / 1000}k exp",
                statusColor =
                    if (overPreviewCap) {
                        LocalKinetixColors.current.semanticWarn
                    } else {
                        LocalKinetixColors.current.accentPrimary
                    },
            )
            Text(
                text =
                    if (isTier3) {
                        "Tier-3 clamps the solver to the caps above."
                    } else {
                        "Full-resolution particle budget."
                    },
                color = LocalKinetixColors.current.inkSecondary,
                style = MaterialTheme.typography.bodySmall,
            )
            if (overPreviewCap) {
                Text(
                    text = "Preview capped at $previewCap particles",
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
                    statusColor =
                        if (overPreviewCap) {
                            LocalKinetixColors.current.semanticWarn
                        } else {
                            LocalKinetixColors.current.inkMuted
                        },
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
            )
            ParticleSliderRow(
                label = "Velocity",
                valueText = String.format(java.util.Locale.US, "%.2f", safeVelocity),
                value = safeVelocity,
                valueRange = 0f..10f,
                onValueChange = { update(state.copy(velocity = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
            )
            ParticleSliderRow(
                label = "Lifetime",
                valueText = String.format(java.util.Locale.US, "%.1fs", safeLifetime),
                value = safeLifetime,
                valueRange = 0.25f..10f,
                onValueChange = { update(state.copy(lifetimeSec = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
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
            )
            ParticleSliderRow(
                label = "Turbulence",
                valueText = String.format(java.util.Locale.US, "%.2f", safeTurbulence),
                value = safeTurbulence,
                valueRange = 0f..2f,
                onValueChange = { update(state.copy(turbulence = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
            )
        }

        StudioCard {
            ParticleSectionLabel("COLLIDERS")
            ParticleToggleRow(
                label = "Ground plane",
                checked = state.groundCollider,
                onCheckedChange = {
                    if (isLocked) {
                        currentOnLockedAttempt?.invoke()
                    } else {
                        val next = state.copy(groundCollider = it)
                        update(next)
                        currentOnStateCommit(next)
                    }
                },
                minTouchTarget = touchTarget,
            )
            ParticleToggleRow(
                label = "Sphere collider",
                checked = state.sphereCollider,
                onCheckedChange = {
                    if (isLocked) {
                        currentOnLockedAttempt?.invoke()
                    } else {
                        val next = state.copy(sphereCollider = it)
                        update(next)
                        currentOnStateCommit(next)
                    }
                },
                minTouchTarget = touchTarget,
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
                    color =
                        if (isLocked) {
                            LocalKinetixColors.current.inkMuted
                        } else {
                            LocalKinetixColors.current.accentPrimary
                        },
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
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = minTouchTarget)
                .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
                .semantics(mergeDescendants = true) { stateDescription = if (checked) "On" else "Off" }
                .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            color = LocalKinetixColors.current.inkPrimary,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            softWrap = true,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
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
) {
    StudioCapsuleSlider(
        label = label,
        value = value,
        valueRange = valueRange,
        formattedValue = valueText,
        onValueChange = { next ->
            // FIX-005: block external `initial` sync for the whole gesture.
            onDragStateChanged(true)
            onValueChange(next)
        },
        onValueChangeFinished = {
            onDragStateChanged(false)
            onValueChangeFinished()
        },
        modifier = Modifier.fillMaxWidth(),
    )
}
