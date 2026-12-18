/*
 * Kinetix3D Studio — ui-studio
 * TASK-008C §2: multi-theme, 60 fps draw-phase PermissionGuideOverlay.
 *
 * Zero-Recomposition Root-Leaf Architecture (matching StarterTemplateGallerySheet):
 * mounted as an isolated root leaf inside KinetixStudioApp's root Box (ZERO
 * DialogWindow creation, ZERO root recomposition). guideState is passed by
 * reference (State<PermissionGuideState>, NEVER .value at the call site) and is
 * read only inside this leaf's layout / graphicsLayer phases or guarded
 * callbacks. The 2-frame startup pre-warm records every display list at launch
 * (alpha 0.001f while unwarmed), and pointer consumption is active ONLY while
 * the guide is visible.
 */

package com.kinetix3d.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens

/**
 * Root-leaf permission guide. Draw-phase animated (350 ms tween), parked at
 * y = 100_000 while hidden, and never creates a DialogWindow.
 */
@Composable
fun PermissionGuideOverlay(
    guideState: State<PermissionGuideState>,
    onAllowPermission: (PermissionKind) -> Unit,
    onOpenAppSettings: () -> Unit,
    onDismiss: (PermissionKind, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val progressState =
        animateFloatAsState(
            targetValue = if (guideState.value.isVisible) 1f else 0f,
            animationSpec = tween(durationMillis = 350),
            label = "permGuide",
        )
    // TASK-008C §2: non-delegated 2-frame startup pre-warm (read live only in
    // the layout / graphicsLayer phases below, never in the composition body).
    val warmedState = remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withFrameNanos {}
        withFrameNanos {}
        warmedState.value = true
    }
    val state = guideState.value
    val kind = state.kind ?: PermissionKind.EXPORT_NOTIFICATIONS
    BackHandler(enabled = state.isVisible) { onDismiss(kind, false) }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .zIndex(40f)
                .then(if (!state.isVisible) Modifier.clearAndSetSemantics {} else Modifier)
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width, placeable.height) {
                        placeable.placeRelative(
                            0,
                            if (guideState.value.isVisible || progressState.value > 0f || !warmedState.value) {
                                0
                            } else {
                                100_000
                            },
                        )
                    }
                }.graphicsLayer {
                    alpha =
                        if (!warmedState.value && !guideState.value.isVisible && progressState.value == 0f) {
                            0.001f
                        } else {
                            progressState.value
                        }
                    translationY = (1f - progressState.value) * 48.dp.toPx()
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                },
    ) {
        // Constant scrim: always attached (no conditional clickable node); the
        // offscreen placement above makes it unreachable while hidden, and the
        // guard makes any stray click a no-op.
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(LocalKinetixColors.current.scrimModal)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        if (guideState.value.isVisible) onDismiss(kind, false)
                    },
        )
        Column(
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    // Active pointer consumption ONLY while visible: the parked /
                    // 2-frame pre-warm states have zero hit-testing leakage.
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Final)
                                if (guideState.value.isVisible) {
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        }
                    }.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PermissionGuideCard(
                kind = kind,
                stage = state.stage,
                onAllowPermission = onAllowPermission,
                onOpenAppSettings = onOpenAppSettings,
                onDismiss = onDismiss,
            )
        }
    }
}

/**
 * Stateless card content: composes once at startup (pre-warm) and only
 * recomposes when the leaf's kind/stage changes. Every callback guard reads
 * live state at click time.
 */
@Composable
private fun PermissionGuideCard(
    kind: PermissionKind,
    stage: PermissionPromptStage,
    onAllowPermission: (PermissionKind) -> Unit,
    onOpenAppSettings: () -> Unit,
    onDismiss: (PermissionKind, Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val isNotifications = kind == PermissionKind.EXPORT_NOTIFICATIONS
    val permanentlyDenied = stage == PermissionPromptStage.PERMANENTLY_DENIED
    Column(
        modifier =
            Modifier
                .widthIn(max = 360.dp)
                .fillMaxWidth()
                .wrapContentHeight()
                .heightIn(max = 520.dp)
                .clip(RoundedCornerShape(StudioShapeTokens.radiusLg))
                .background(scheme.surface, RoundedCornerShape(StudioShapeTokens.radiusLg))
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = if (isNotifications) StudioIcons.ExportShare else StudioIcons.Info,
                contentDescription = null,
                tint = scheme.primary,
            )
            Text(
                text = if (isNotifications) "Export notifications" else "Gallery storage",
                color = scheme.onSurface,
                style = MaterialTheme.typography.titleMedium,
            )
        }
        Text(
            text =
                when {
                    isNotifications && permanentlyDenied -> {
                        "Notifications are turned off for Kinetix3D Studio. Enable them in App Settings to " +
                            "see export progress. Your export can still run without them."
                    }

                    !isNotifications && permanentlyDenied -> {
                        "Storage access is turned off for Kinetix3D Studio. Enable it in App Settings to " +
                            "save exported MP4s to your Gallery."
                    }

                    isNotifications -> {
                        "Kinetix3D Studio shows export progress in a notification while your video " +
                            "renders. You can export without it."
                    }

                    else -> {
                        "Saving the exported MP4 to your Gallery needs storage access on " +
                            "Android 8–9. You can keep exporting to app storage without it."
                    }
                },
            color = scheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (permanentlyDenied) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(scheme.surfaceVariant, RoundedCornerShape(StudioShapeTokens.radiusMd))
                        .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                listOf(
                    "1. Tap Open App Settings",
                    if (isNotifications) {
                        "2. Tap Notifications (or Permissions → Notifications)"
                    } else {
                        "2. Tap Permissions"
                    },
                    if (isNotifications) "3. Turn on Allow notifications" else "3. Enable Storage",
                    "4. Return to Kinetix3D Studio",
                ).forEach { step ->
                    Text(step, color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Button(
            onClick = {
                if (permanentlyDenied) onOpenAppSettings() else onAllowPermission(kind)
            },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = scheme.primary,
                    contentColor = scheme.onPrimary,
                ),
        ) {
            Text(
                text = if (permanentlyDenied) "Open App Settings" else "Allow Permission",
                fontWeight = FontWeight.SemiBold,
            )
        }
        OutlinedButton(
            onClick = {
                // Not Now / Continue Without: never blocks EXPORT_NOTIFICATIONS.
                onDismiss(kind, isNotifications)
            },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
            border = null,
            colors =
                ButtonDefaults.outlinedButtonColors(
                    containerColor = scheme.surfaceVariant,
                    contentColor = scheme.onSurface,
                ),
        ) {
            Text(
                text =
                    when {
                        permanentlyDenied && isNotifications -> "Continue Without"
                        permanentlyDenied -> "Dismiss"
                        else -> "Not Now"
                    },
            )
        }
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(
                        LocalKinetixColors.current.semanticSuccess.copy(alpha = 0.7f),
                        RoundedCornerShape(StudioShapeTokens.radiusPill),
                    ),
        )
    }
}
