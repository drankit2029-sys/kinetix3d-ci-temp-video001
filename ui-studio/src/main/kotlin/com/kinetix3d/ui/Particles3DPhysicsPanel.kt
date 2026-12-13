/*
 * Kinetix3D Studio — :ui-studio
 * Obsidian 3D particle & physics inspector: emitter rate / velocity / lifetime,
 * gravity, turbulence, ground & sphere colliders and the Tier-3 particle caps
 * (<= 2_000 preview / 8_000 export).
 */

package com.kinetix3d.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.StudioCard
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
fun estimatedLiveParticles(state: Particles3DPhysicsState): Int =
    (state.emitterRate * state.lifetimeSec).roundToInt().coerceAtLeast(0)

/**
 * Obsidian particle & physics inspector. Self-contained state initialized from
 * [initial] and reported through [onStateChange].
 */
@Composable
fun Particles3DPhysicsPanel(
    modifier: Modifier = Modifier,
    initial: Particles3DPhysicsState = Particles3DPhysicsState(),
    isTier3: Boolean = false,
    layoutMode: StudioLayoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
    onStateChange: (Particles3DPhysicsState) -> Unit = {},
    onStateCommit: (Particles3DPhysicsState) -> Unit = {},
) {
    val touchTarget =
        Stage3DViewportMath.touchTarget(
            layoutMode,
            androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp,
        )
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

    fun update(next: Particles3DPhysicsState) {
        state = next
        latestState[0] = next
        onStateChange(next)
    }
    val onSliderFinished: () -> Unit = { currentOnStateCommit(latestState[0]) }
    val previewCap = particlePreviewCap(isTier3)
    val exportCap = particleExportCap(isTier3)
    val liveParticles = estimatedLiveParticles(state)
    val overPreviewCap = liveParticles > previewCap

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StudioCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ParticleSectionLabel("PARTICLES 3D")
                Spacer(Modifier.weight(1f))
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
                fontSize = 10.sp,
            )
        }

        StudioCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ParticleSectionLabel("EMITTER")
                Spacer(Modifier.weight(1f))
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
                valueText = "${state.emitterRate.roundToInt()}/s",
                value = state.emitterRate,
                valueRange = 10f..1_000f,
                onValueChange = { update(state.copy(emitterRate = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
                minTouchTarget = touchTarget,
            )
            ParticleSliderRow(
                label = "Velocity",
                valueText = String.format(java.util.Locale.US, "%.2f", state.velocity),
                value = state.velocity,
                valueRange = 0f..10f,
                onValueChange = { update(state.copy(velocity = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
                minTouchTarget = touchTarget,
            )
            ParticleSliderRow(
                label = "Lifetime",
                valueText = String.format(java.util.Locale.US, "%.1fs", state.lifetimeSec),
                value = state.lifetimeSec,
                valueRange = 0.25f..10f,
                onValueChange = { update(state.copy(lifetimeSec = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
                minTouchTarget = touchTarget,
            )
        }

        StudioCard {
            ParticleSectionLabel("FORCES")
            ParticleSliderRow(
                label = "Gravity",
                valueText = String.format(java.util.Locale.US, "%.1f", state.gravity),
                value = state.gravity,
                valueRange = -20f..10f,
                onValueChange = { update(state.copy(gravity = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
                minTouchTarget = touchTarget,
            )
            ParticleSliderRow(
                label = "Turbulence",
                valueText = String.format(java.util.Locale.US, "%.2f", state.turbulence),
                value = state.turbulence,
                valueRange = 0f..2f,
                onValueChange = { update(state.copy(turbulence = it)) },
                onValueChangeFinished = onSliderFinished,
                onDragStateChanged = { dragging -> isDragging[0] = dragging },
                minTouchTarget = touchTarget,
            )
        }

        StudioCard {
            ParticleSectionLabel("COLLIDERS")
            ParticleToggleRow(
                label = "Ground plane",
                checked = state.groundCollider,
                onCheckedChange = {
                    val next = state.copy(groundCollider = it)
                    update(next)
                    currentOnStateCommit(next)
                },
                minTouchTarget = touchTarget,
            )
            ParticleToggleRow(
                label = "Sphere collider",
                checked = state.sphereCollider,
                onCheckedChange = {
                    val next = state.copy(sphereCollider = it)
                    update(next)
                    currentOnStateCommit(next)
                },
                minTouchTarget = touchTarget,
            )
        }
    }
}

@Composable
private fun ParticleSectionLabel(text: String) {
    Text(
        text = text,
        color = LocalKinetixColors.current.inkSecondary,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.8.sp,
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
                .clip(RoundedCornerShape(8.dp))
                .clickable(role = Role.Switch) { onCheckedChange(!checked) }
                .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            color = LocalKinetixColors.current.inkPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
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
    minTouchTarget: Dp,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text = label, color = LocalKinetixColors.current.inkPrimary, fontSize = 12.sp)
            Spacer(Modifier.weight(1f))
            ObsidianPillBadge(text = valueText)
        }
        ParticleSlider(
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
private fun ParticleSlider(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit = {},
    onDragStateChanged: (Boolean) -> Unit = {},
    minTouchTarget: Dp,
) {
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnValueChangeFinished by rememberUpdatedState(onValueChangeFinished)
    val currentOnDragStateChanged by rememberUpdatedState(onDragStateChanged)
    BoxWithConstraints(
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = minTouchTarget)
                .pointerInput(valueRange) {
                    awaitEachGesture {
                        if (size.width <= 0) return@awaitEachGesture
                        val widthPx = size.width.toFloat()
                        try {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            // FIX-005: block external `initial` sync for the whole gesture.
                            currentOnDragStateChanged(true)

                            fun emit(x: Float) {
                                val raw = valueRange.start + (x / widthPx).coerceIn(0f, 1f) * span
                                currentOnValueChange(raw.coerceIn(valueRange.start, valueRange.endInclusive))
                            }
                            emit(down.position.x)
                            down.consume()
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull() ?: break
                                if (!change.pressed) break
                                emit(change.position.x)
                                change.consume()
                            }
                            // Pointer release (or gesture end): commit once with latest.
                            currentOnValueChangeFinished()
                        } finally {
                            currentOnDragStateChanged(false)
                        }
                    }
                },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(4.dp)
                .background(LocalKinetixColors.current.dividerHairline, RoundedCornerShape(2.dp)),
        )
        Box(
            Modifier
                .fillMaxWidth(fraction)
                .height(4.dp)
                .background(LocalKinetixColors.current.accentPrimary, RoundedCornerShape(2.dp)),
        )
        Box(
            Modifier
                .offset {
                    IntOffset(
                        x = (maxWidth.toPx() * fraction - 7.dp.toPx()).roundToInt(),
                        y = 0,
                    )
                }.size(14.dp)
                .background(LocalKinetixColors.current.accentPrimary, CircleShape),
        )
    }
}
