/*
 * Kinetix3D Studio — :ui-studio
 * TASK-012D §2.2.3: exhaustive 7-pane BSP content dispatcher.
 *
 * The host owns no layout of its own: WorkspaceBspRenderer already sized the
 * leaf, so every branch composes into the passed [Modifier]. Heavy panes are
 * injected as slots by KinetixStudioApp, keeping this file a pure mapping layer
 * with unit-testable helpers.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.workspace.WorkspaceBspNode
import com.kinetix3d.ui.workspace.WorkspacePaneType

/** Concrete content family rendered for one BSP leaf. */
enum class WorkspacePaneContentKind {
    PREVIEW,
    PREVIEW_FOCUS_CARD,
    TIMELINE_PORTRAIT,
    TIMELINE_WIDE,
    INSPECTOR_FX,
    MEDIA_POOL,
    NODE_STUDIO,
    CURVE_EDITOR,
    AUDIO_MIXER,
}

/** Pure mapping used by the renderer and the JVM mapping tests. */
fun contentKindFor(
    type: WorkspacePaneType,
    portrait: Boolean,
    isActiveViewport: Boolean = true,
): WorkspacePaneContentKind =
    when (type) {
        WorkspacePaneType.VIEWPORT -> {
            if (isActiveViewport) WorkspacePaneContentKind.PREVIEW else WorkspacePaneContentKind.PREVIEW_FOCUS_CARD
        }

        WorkspacePaneType.TIMELINE -> {
            if (portrait) WorkspacePaneContentKind.TIMELINE_PORTRAIT else WorkspacePaneContentKind.TIMELINE_WIDE
        }

        WorkspacePaneType.INSPECTOR_FX -> {
            WorkspacePaneContentKind.INSPECTOR_FX
        }

        WorkspacePaneType.MEDIA_POOL -> {
            WorkspacePaneContentKind.MEDIA_POOL
        }

        WorkspacePaneType.NODE_STUDIO -> {
            WorkspacePaneContentKind.NODE_STUDIO
        }

        WorkspacePaneType.CURVE_EDITOR -> {
            WorkspacePaneContentKind.CURVE_EDITOR
        }

        WorkspacePaneType.AUDIO_MIXER -> {
            WorkspacePaneContentKind.AUDIO_MIXER
        }
    }

/** 3-band EQ gains are clamped to [-12 dB, +12 dB] before reaching the engine. */
fun clampEqGainDb(db: Float): Float = if (db.isFinite()) db.coerceIn(-12f, 12f) else 0f

/** TASK-055: finite-safe EQ readout shared by all three bands. */
internal fun formatEqGainDb(db: Float): String = "${clampEqGainDb(db).toInt()} dB"

/** 3D Stage | Particles | GLSL segmented tab index stays inside 0..2. */
fun clampStage3dGlslTab(index: Int): Int = index.coerceIn(0, 2)

/**
 * Exhaustive dispatcher over all 7 [WorkspacePaneType] values.
 *
 * [portrait] switches TIMELINE between the Portrait deck and the wide timeline,
 * and VIEWPORT between the live preview slot and a focus card when several
 * viewport leaves exist (only one SurfaceView is ever active).
 */
@Composable
fun WorkspacePaneContentHost(
    leaf: WorkspaceBspNode.Leaf,
    holder: StudioStateHolder,
    modifier: Modifier = Modifier,
    portrait: Boolean = false,
    previewSlot: @Composable (Modifier) -> Unit = {},
    timelinePortraitSlot: @Composable (Modifier) -> Unit = {},
    timelineWideSlot: @Composable (Modifier) -> Unit = {},
    inspectorFxSlot: @Composable (Modifier) -> Unit = {},
    mediaPoolSlot: @Composable (Modifier) -> Unit = {},
    nodeStudioSlot: @Composable (Modifier) -> Unit = {},
    curveEditorSlot: @Composable (Modifier) -> Unit = {},
    audioMixerSlot: @Composable (Modifier) -> Unit = {},
) {
    val kind =
        contentKindFor(
            type = leaf.type,
            portrait = portrait,
            isActiveViewport = holder.bspController.activeViewportPaneIdState.value == leaf.paneId,
        )
    when (kind) {
        WorkspacePaneContentKind.PREVIEW -> {
            previewSlot(modifier)
        }

        WorkspacePaneContentKind.PREVIEW_FOCUS_CARD -> {
            ViewportFocusCard(modifier) { holder.bspController.focusViewportPane(leaf.paneId) }
        }

        WorkspacePaneContentKind.TIMELINE_PORTRAIT -> {
            timelinePortraitSlot(modifier)
        }

        WorkspacePaneContentKind.TIMELINE_WIDE -> {
            timelineWideSlot(modifier)
        }

        WorkspacePaneContentKind.INSPECTOR_FX -> {
            inspectorFxSlot(modifier)
        }

        WorkspacePaneContentKind.MEDIA_POOL -> {
            mediaPoolSlot(modifier)
        }

        WorkspacePaneContentKind.NODE_STUDIO -> {
            nodeStudioSlot(modifier)
        }

        WorkspacePaneContentKind.CURVE_EDITOR -> {
            curveEditorSlot(modifier)
        }

        WorkspacePaneContentKind.AUDIO_MIXER -> {
            audioMixerSlot(modifier)
        }
    }
}

/** Tonal focus card shown when a second VIEWPORT leaf exists but is not active. */
@Composable
private fun ViewportFocusCard(
    modifier: Modifier,
    onFocus: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier =
                Modifier
                    .testTag("viewport_focus_card")
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .background(colors.surfaceElevated, RoundedCornerShape(StudioShapeTokens.radiusMd))
                    .clickable(role = Role.Button, onClick = onFocus)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .semantics { contentDescription = "Focus live viewport" },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "Live Viewport",
                color = colors.inkPrimary,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Tap to focus live Viewport here",
                color = colors.inkSecondary,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Compact 3-band EQ + master mute strip for the AUDIO_MIXER BSP leaf. */
@Composable
internal fun AudioEqStrip(holder: StudioStateHolder) {
    val colors = LocalKinetixColors.current
    Column(
        modifier =
            Modifier
                .testTag("audio_eq_strip")
                .fillMaxWidth()
                .background(colors.surfaceChrome)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "EQ",
                color = colors.inkPrimary,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
            androidx.compose.foundation.layout
                .Spacer(Modifier.weight(1f))
            val muted = holder.playback.mutedState.value
            Box(
                modifier =
                    Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .toggleable(value = muted, role = Role.Switch) {
                            holder.playback.mutedState.value = it
                        }.clearAndSetSemantics {
                            role = Role.Switch
                            contentDescription = "Master audio mute"
                            stateDescription = if (muted) "Muted" else "Active"
                            testTag = "audio_eq_mute"
                        }.padding(horizontal = 8.dp),
                contentAlignment = Alignment.TopCenter,
            ) {
                Text(
                    text = if (muted) "Muted" else "Master",
                    color = colors.inkSecondary,
                    style = MaterialTheme.typography.labelSmall,
                    textAlign = TextAlign.Center,
                )
            }
            Box(
                modifier =
                    Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .clickable(role = Role.Button) {
                            holder.eqLowDbState.value = 0f
                            holder.eqMidDbState.value = 0f
                            holder.eqHighDbState.value = 0f
                        }.clearAndSetSemantics {
                            role = Role.Button
                            contentDescription = "Reset EQ"
                            testTag = "audio_eq_reset"
                        }.padding(horizontal = 8.dp),
                contentAlignment = Alignment.TopCenter,
            ) {
                Text(
                    text = "Reset EQ",
                    color = colors.accentPrimary,
                    style = MaterialTheme.typography.labelSmall,
                    textAlign = TextAlign.Center,
                )
            }
        }
        com.kinetix3d.ui.theme.StudioCapsuleSlider(
            label = "Low",
            value = clampEqGainDb(holder.eqLowDbState.value),
            valueRange = -12f..12f,
            formattedValue = formatEqGainDb(holder.eqLowDbState.value),
            onValueChange = { holder.eqLowDbState.value = clampEqGainDb(it) },
            onValueChangeFinished = {},
            defaultValue = 0f,
            modifier = Modifier.testTag("audio_eq_slider_low"),
        )
        com.kinetix3d.ui.theme.StudioCapsuleSlider(
            label = "Mid",
            value = clampEqGainDb(holder.eqMidDbState.value),
            valueRange = -12f..12f,
            formattedValue = formatEqGainDb(holder.eqMidDbState.value),
            onValueChange = { holder.eqMidDbState.value = clampEqGainDb(it) },
            onValueChangeFinished = {},
            defaultValue = 0f,
            modifier = Modifier.testTag("audio_eq_slider_mid"),
        )
        com.kinetix3d.ui.theme.StudioCapsuleSlider(
            label = "High",
            value = clampEqGainDb(holder.eqHighDbState.value),
            valueRange = -12f..12f,
            formattedValue = formatEqGainDb(holder.eqHighDbState.value),
            onValueChange = { holder.eqHighDbState.value = clampEqGainDb(it) },
            onValueChangeFinished = {},
            defaultValue = 0f,
            modifier = Modifier.testTag("audio_eq_slider_high"),
        )
    }
}
