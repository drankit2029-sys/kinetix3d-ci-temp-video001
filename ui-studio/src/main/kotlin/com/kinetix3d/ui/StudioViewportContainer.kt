/*
 * Kinetix3D Studio — :ui-studio
 * Layer-1 preview surface container: permanently mounted AndroidView with 0x0
 * parking (including phone IME), the mutually exclusive ViewportOverlayMode
 * overlays and the Layer-2 FullscreenExitOverlay. Also hosts the studio top bar
 * and preview telemetry strip so KinetixStudioApp stays a thin composition root.
 */

package com.kinetix3d.ui

import android.util.Log
import android.view.SurfaceHolder
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import com.kinetix3d.media.DecoderPool
import com.kinetix3d.media.ThermalThrottlePolicy
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.model.displayName
import com.kinetix3d.platform.api.ThermalStatus
import com.kinetix3d.render.ClipTimeRemapEvaluator
import com.kinetix3d.render.ClipTransformMath
import com.kinetix3d.render.KinetixRenderView
import com.kinetix3d.render.LoupeSpec
import com.kinetix3d.render.OnionSkinConfig
import com.kinetix3d.render.PolygonMaskMath
import com.kinetix3d.render.RenderStats
import com.kinetix3d.render.ViewportPoint2D
import com.kinetix3d.render.computeLetterboxViewport
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioDialog
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioMotion
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.sanitizeTelemetryDisplayName
import com.kinetix3d.ui.theme.studioMotionSpec
import com.kinetix3d.ui.theme.studioSurfaceClickable
import com.kinetix3d.ui.theme.studioTactilePressScale
import com.kinetix3d.ui.workspace.WorkspacePaneType
import com.kinetix3d.ui.workspace.sanitizeBspPresetName
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

/**
 * TASK-008A §2 pure loupe gate: the offset loupe may activate ONLY while the
 * POLYGON_PEN viewport overlay owns the preview AND the pointer is pressed.
 * Plain preview taps in NONE / VIEWER_SPLIT / STAGE_3D_CAMERA modes must
 * never activate the loupe (kills the stray oversized blue circle on tap).
 */
internal fun shouldActivateLoupe(
    mode: ViewportOverlayMode,
    pressed: Boolean,
): Boolean = mode == ViewportOverlayMode.POLYGON_PEN && pressed

/** Layer-1 + Layer-2 preview surface with 0x0 parking and exclusive overlays. */
@Composable
internal fun StudioPreviewPane(
    slotModifier: Modifier,
    holder: StudioStateHolder,
) {
    Box(
        modifier =
            slotModifier
                .onGloballyPositioned { coords ->
                    val root = holder.rootCoordsHolder[0] ?: return@onGloballyPositioned
                    val pos = root.localPositionOf(coords, Offset.Zero)
                    val size = coords.size
                    val rect =
                        IntRect(
                            pos.x.roundToInt(),
                            pos.y.roundToInt(),
                            (pos.x + size.width).roundToInt(),
                            (pos.y + size.height).roundToInt(),
                        )
                    if (holder.previewBoundsState.value != rect) holder.previewBoundsState.value = rect
                },
    )
}

/** Layer-1 + Layer-2 preview surface with 0x0 parking and exclusive overlays. */
@Composable
internal fun StudioViewportContainer(
    holder: StudioStateHolder,
    decoderPool: DecoderPool?,
    activeSourcePathProvider: () -> String?,
    originalSourcePathProvider: () -> String? = activeSourcePathProvider,
    activeCompareNodeId: String?,
    effectiveNodeGraph: NodeGraph,
    mediaError: String?,
    imeVisible: Boolean,
    onRegisterRenderView: (KinetixRenderView) -> Unit,
    onRelinkMedia: () -> Unit = {},
    onClearBrokenSource: () -> Unit = {},
    activeClipIdProvider: () -> String? = {
        holder.timeline.demoState
            .activeComposition()
            .clips.keys
            .firstOrNull()
    },
    layoutMode: StudioLayoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
) {
    // Leaf read (TASK-007I-C §1.2): the root passes a provider so playhead-
    // derived path changes never recompose KinetixStudioApp.
    val activeSourcePath = activeSourcePathProvider()
    val colors = LocalKinetixColors.current
    val previewVisibleState = holder.previewVisibleState
    val previewBoundsState = holder.previewBoundsState
    // Compose-phase read: overlays below must not be first composed while
    // previewBounds is still Zero (container then measures 0x0 and their
    // semantics nodes are poisoned/excluded from the a11y tree for good,
    // even after the container is placed at its real size).
    val previewBounds = previewBoundsState.value
    val hasPreviewBounds = previewBounds.width > 0 && previewBounds.height > 0
    val previewFullscreen = holder.previewFullscreenState.value
    val viewportOverlayMode = holder.viewportOverlayModeState.value
    val viewerSplitEnabled = viewportOverlayMode == ViewportOverlayMode.VIEWER_SPLIT
    val polygonPenEnabled = viewportOverlayMode == ViewportOverlayMode.POLYGON_PEN
    val stage3DCameraMode = viewportOverlayMode == ViewportOverlayMode.STAGE_3D_CAMERA
    val loupeActive = holder.loupeActiveState.value
    val loupeAnchorPx = holder.loupeAnchorPxState.value
    val loupeContainerSize = holder.loupeContainerSizeState.value
    val transientMutationManager = holder.nodeGraph.transientMutationManager
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    val viewportWidth = (previewBounds.width / density).dp
    val activeCompForRect = holder.timeline.demoState.activeComposition()
    val letterboxRect =
        if (loupeContainerSize.width > 0f && loupeContainerSize.height > 0f) {
            val lb =
                computeLetterboxViewport(
                    activeCompForRect.settings.width,
                    activeCompForRect.settings.height,
                    loupeContainerSize.width.toInt(),
                    loupeContainerSize.height.toInt(),
                )
            Rect(lb.x.toFloat(), lb.y.toFloat(), (lb.x + lb.width).toFloat(), (lb.y + lb.height).toFloat())
        } else {
            null
        }
    val compositionRect = letterboxRect
    val stage3DCameraAccumulator = holder.nodeGraph.stage3DCameraAccumulator
    // TASK-008A §2: latest POLYGON_PEN enablement for the pointer observer
    // below (plain taps outside POLYGON_PEN must never raise the loupe).
    val currentPolygonPenEnabled by rememberUpdatedState(polygonPenEnabled)
    val currentViewportOverlayMode by rememberUpdatedState(viewportOverlayMode)
    val currentActiveClipIdProvider by rememberUpdatedState(activeClipIdProvider)
    // Synchronous SurfaceHolder telemetry: surfaceCreated >= 1 / surfaceDestroyed == 0
    // across BSP splits, swaps, joins, sash drags and resets (surface stays mounted).
    val surfaceCallbackRef = remember { arrayOfNulls<SurfaceHolder.Callback>(1) }
    LaunchedEffect(polygonPenEnabled) {
        if (!polygonPenEnabled) holder.loupeActiveState.value = false
    }

    // Layer 1: single permanently mounted preview surface (no recomposition on bounds updates)
    Box(
        modifier =
            Modifier
                .absoluteOffset {
                    if (previewFullscreen) {
                        IntOffset.Zero
                    } else {
                        IntOffset(previewBoundsState.value.left, previewBoundsState.value.top)
                    }
                }.layout { measurable, constraints ->
                    val target =
                        if (previewFullscreen) {
                            IntRect(0, 0, constraints.maxWidth, constraints.maxHeight)
                        } else {
                            previewBoundsState.value
                        }
                    // Phase 5D 0x0 parking: when preview hidden (or the phone IME is up),
                    // measure 0x0 but keep SurfaceView mounted (zero detach / EGL teardown).
                    val previewVisible = previewVisibleState.value && !imeVisible
                    val w =
                        if (!previewVisible) 0 else target.width.coerceIn(0, constraints.maxWidth)
                    val h =
                        if (!previewVisible) 0 else target.height.coerceIn(0, constraints.maxHeight)
                    val p = measurable.measure(Constraints.fixed(w, h))
                    layout(w, h) {
                        if (w > 0 && h > 0) p.place(0, 0)
                    }
                }.background(colors.canvas)
                .onSizeChanged { size ->
                    holder.loupeContainerSizeState.value =
                        androidx.compose.ui.geometry
                            .Size(size.width.toFloat(), size.height.toFloat())
                },
    ) {
        AndroidView(
            factory = { ctx ->
                KinetixRenderView(ctx).also { view ->
                    // NEVER call setZOrderOnTop(true)
                    decoderPool?.let { view.setDecoderPool(it) }
                    onRegisterRenderView(view)
                    view.onStats = { stats -> holder.renderStatsState.value = stats }
                    view.onSourceError = { err -> holder.mediaImport.mediaErrorState.value = err }
                    holder.renderViewState.value = view
                    view.setSourcePath(activeSourcePath)
                    val callback =
                        object : SurfaceHolder.Callback {
                            override fun surfaceCreated(holder: SurfaceHolder) {
                                runCatching { Log.i("KinetixRenderView", "event=surfaceCreated") }
                            }

                            override fun surfaceChanged(
                                holder: SurfaceHolder,
                                format: Int,
                                width: Int,
                                height: Int,
                            ) {}

                            override fun surfaceDestroyed(holder: SurfaceHolder) {
                                runCatching { Log.i("KinetixRenderView", "event=surfaceDestroyed") }
                            }
                        }
                    surfaceCallbackRef[0] = callback
                    view.holder.addCallback(callback)
                }
            },
            update = {},
            onRelease = { view ->
                surfaceCallbackRef[0]?.let { view.holder.removeCallback(it) }
                surfaceCallbackRef[0] = null
            },
            // CRITICAL: never clip this SurfaceView below API 33.
            modifier = Modifier.fillMaxSize(),
        )
        // FIX-005: calibrated obsidian grid on the empty/error canvas (never pure
        // black). Zero-recomp Canvas, no pointer input, reads no playhead state.
        // Rendered right above AndroidView and below the prompt/recovery card.
        if (previewVisibleState.value && (activeSourcePath == null || mediaError != null)) {
            CalibratedViewportGrid(modifier = Modifier.matchParentSize())
        }
        // Empty-canvas prompt / decode-error pill: non-blocking overlay
        // (no clickable modifier) above the dark preview surface.
        if (mediaError != null && hasPreviewBounds) {
            Column(
                modifier =
                    Modifier
                        .align(Alignment.Center)
                        .padding(12.dp)
                        .background(colors.surfaceElevated, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(Modifier.size(6.dp).background(colors.semanticWarn, CircleShape))
                    Text(
                        text = mediaError,
                        color = colors.inkPrimary,
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier =
                            Modifier
                                .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(colors.accentPrimary, RoundedCornerShape(999.dp))
                                .clickable(role = Role.Button) { onRelinkMedia() }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Relink Media",
                            color = colors.onAccent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                    Box(
                        modifier =
                            Modifier
                                .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(colors.surfaceControl, RoundedCornerShape(999.dp))
                                .clickable(role = Role.Button) { onClearBrokenSource() }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Reset",
                            color = colors.inkPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }
        } else if (activeSourcePath == null && previewVisibleState.value && hasPreviewBounds) {
            // Explicit-size merged wrapper: wrap-content card subtree under this
            // custom-layout container never enters the a11y tree (dump shows only
            // the explicit-size preview_viewport_rect sibling), so surface the card
            // through a matchParentSize semantics node like that sibling.
            Box(
                modifier =
                    Modifier
                        .matchParentSize()
                        .semantics(mergeDescendants = true) { contentDescription = "Import Media" },
            ) {
                Column(
                    modifier =
                        Modifier
                            .align(Alignment.Center)
                            .padding(16.dp)
                            .background(colors.surfaceElevated.copy(alpha = 0.85f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Import a video or photo to start editing",
                        color = colors.inkSecondary,
                        fontSize = 12.sp,
                    )
                    Box(
                        modifier =
                            Modifier
                                .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(colors.accentPrimary, RoundedCornerShape(999.dp))
                                .semantics(mergeDescendants = true) { contentDescription = "Import Media" }
                                .testTag("empty_import_media_button")
                                .clickable(role = Role.Button) { onRelinkMedia() }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Import Media",
                            color = colors.onAccent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        // Layer-1 matchParentSize overlays above AndroidView (Layer 2 reserved for FullscreenExitOverlay)
        if (previewVisibleState.value) {
            MagneticAxisGuide(
                axisLockProvider = { holder.previewAxisLockState.value },
                modifier = Modifier.matchParentSize(),
                compositionRect = compositionRect,
            )
        }
        // Phase 7A: 9:16 creator safe-zone overlay (non-interactive; excluded from export).
        if (previewVisibleState.value) {
            SafeZoneOverlay(
                preset = holder.safeZonePresetState.value,
                modifier = Modifier.matchParentSize(),
                compositionRect = compositionRect,
                clearBottomQuickTools = !previewFullscreen && activeSourcePath != null && mediaError == null,
                polygonPenEnabled = polygonPenEnabled,
            )
            compositionRect?.let { rect ->
                Box(
                    modifier =
                        Modifier
                            .absoluteOffset { IntOffset(rect.left.toInt(), rect.top.toInt()) }
                            .size(
                                with(LocalDensity.current) {
                                    androidx.compose.ui.unit
                                        .Dp(rect.width / density)
                                },
                                with(LocalDensity.current) {
                                    androidx.compose.ui.unit
                                        .Dp(rect.height / density)
                                },
                            ).semantics { contentDescription = "preview_viewport_rect" },
                )
            }
        }
        // Phase 6D: unified ViewportOverlayMode.STAGE_3D_CAMERA camera gestures.
        // 120 Hz deltas are forwarded imperatively (KinetixRecomp == 0).
        if (stage3DCameraMode && previewVisibleState.value && !imeVisible) {
            val stage3DCameraNodeId =
                effectiveNodeGraph.nodes.values
                    .firstOrNull { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID }
                    ?.nodeId
                    ?: "stage3d-preview"

            fun publishStage3DCamera(camera: Stage3DCamera) {
                transientMutationManager.setBatch(
                    mapOf(
                        com.kinetix3d.model.OverrideKey(stage3DCameraNodeId, "orbitYaw") to camera.yawDeg,
                        com.kinetix3d.model.OverrideKey(stage3DCameraNodeId, "orbitPitch") to camera.pitchDeg,
                        com.kinetix3d.model.OverrideKey(stage3DCameraNodeId, "dolly") to camera.dolly,
                        com.kinetix3d.model.OverrideKey(stage3DCameraNodeId, "fov") to camera.fovDeg,
                    ),
                )
                holder.renderViewState.value?.setTransientOverrides(transientMutationManager.snapshot())
            }
            Stage3DViewportOverlay(
                onCameraDelta = { delta ->
                    val cam = stage3DCameraAccumulator.value
                    val next =
                        cam.copy(
                            yawDeg = Stage3DViewportMath.normalizeYaw(cam.yawDeg + delta.yawDeltaDeg),
                            pitchDeg = Stage3DViewportMath.clampPitch(cam.pitchDeg + delta.pitchDeltaDeg),
                            dolly = Stage3DViewportMath.clampDolly(cam.dolly * delta.dollyFactor),
                            fovDeg = Stage3DViewportMath.clampFov(cam.fovDeg + delta.fovDeltaDeg),
                            panOffset = cam.panOffset + delta.panDelta,
                        )
                    stage3DCameraAccumulator.value = next
                    publishStage3DCamera(next)
                },
                onCameraChanged = { camera ->
                    stage3DCameraAccumulator.value = camera
                    publishStage3DCamera(camera)
                },
                onTransientOverridesChanged = { active ->
                    if (!active) {
                        // Gesture released: keep the last camera snapshot (no snap-back).
                        publishStage3DCamera(stage3DCameraAccumulator.value)
                    }
                },
            )
        }
        // PolygonPenOverlay (seeded from existing mask) — mounted before loupe so loupe draws above
        val penClipId = holder.selectedClipIdState.value ?: currentActiveClipIdProvider() ?: ""
        val penClip =
            holder.timeline.demoState
                .activeComposition()
                .clips[penClipId]
        val existingShape: com.kinetix3d.model.PolygonShape? =
            run {
                val polyNode =
                    penClip
                        ?.nodeGraph
                        ?.nodes
                        ?.values
                        ?.firstOrNull { it.schemaId == "kinetix.polygon" }
                val targetId =
                    (
                        polyNode?.inputs?.get(
                            "targetPolygonId",
                        ) as? com.kinetix3d.model.NodeInput.Literal
                    )?.value
                if (targetId != null) {
                    holder.timeline.demoState
                        .activeComposition()
                        .polygons[targetId]
                } else {
                    holder.timeline.demoState
                        .activeComposition()
                        .polygons.values
                        .firstOrNull()
                }
            }
        // Passive dashed contour preview when mask exists and not in pen mode
        if (!polygonPenEnabled && existingShape != null && compositionRect != null && previewVisibleState.value) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val pts =
                    PolygonMaskMath.toViewportPoints(
                        existingShape,
                        compositionRect!!.left,
                        compositionRect.top,
                        compositionRect.width,
                        compositionRect.height,
                    )
                if (pts.size >= 2) {
                    val path =
                        androidx.compose.ui.graphics
                            .Path()
                    path.moveTo(pts.first().x, pts.first().y)
                    for (i in 1 until pts.size) path.lineTo(pts[i].x, pts[i].y)
                    if (existingShape.closed) path.close()
                    drawPath(
                        path,
                        colors.accentPrimary,
                        style =
                            androidx.compose.ui.graphics.drawscope.Stroke(
                                width = 1.5.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f)),
                            ),
                    )
                }
            }
        }
        PolygonPenOverlay(
            modifier = Modifier.matchParentSize(),
            enabled = polygonPenEnabled && !previewFullscreen && previewVisibleState.value && !viewerSplitEnabled,
            initialVertices =
                if (existingShape != null && compositionRect != null) {
                    PolygonMaskMath
                        .toViewportPoints(
                            existingShape,
                            compositionRect!!.left,
                            compositionRect.top,
                            compositionRect.width,
                            compositionRect.height,
                        ).map { vp ->
                            PenVertex(
                                position = Offset(vp.x, vp.y),
                                inHandle = Offset(vp.inX, vp.inY),
                                outHandle = Offset(vp.outX, vp.outY),
                            )
                        }
                } else {
                    emptyList()
                },
            initialClosed = existingShape?.closed ?: false,
            seedKey = if (penClipId.isNotEmpty()) "$penClipId:${existingShape?.polygonId ?: ""}" else "",
            compositionRect = compositionRect,
            onPointerPositionChanged = { active, posPx ->
                holder.loupeActiveState.value = active
                if (active) holder.loupeAnchorPxState.value = posPx
            },
            onContourChanged = { verts, closedFlag ->
                if (compositionRect != null && penClipId.isNotEmpty()) {
                    val polygonId = existingShape?.polygonId ?: "mask-$penClipId"
                    val vps =
                        verts.map { v ->
                            ViewportPoint2D(
                                v.position.x,
                                v.position.y,
                                v.inHandle.x,
                                v.inHandle.y,
                                v.outHandle.x,
                                v.outHandle.y,
                            )
                        }
                    val shape =
                        PolygonMaskMath.toNormalizedPolygon(
                            polygonId,
                            vps,
                            compositionRect!!.left,
                            compositionRect.top,
                            compositionRect.width,
                            compositionRect.height,
                            closed = closedFlag,
                            feather =
                                existingShape?.feather ?: 0f,
                        )
                    holder.renderViewState.value?.setPolygons(mapOf(polygonId to shape))
                }
            },
            onContourCommit = { verts, closedFlag ->
                if (compositionRect != null && penClipId.isNotEmpty()) {
                    val polygonId = existingShape?.polygonId ?: "mask-$penClipId"
                    val vps =
                        verts.map { v ->
                            ViewportPoint2D(
                                v.position.x,
                                v.position.y,
                                v.inHandle.x,
                                v.inHandle.y,
                                v.outHandle.x,
                                v.outHandle.y,
                            )
                        }
                    val shape =
                        PolygonMaskMath.toNormalizedPolygon(
                            polygonId,
                            vps,
                            compositionRect!!.left,
                            compositionRect.top,
                            compositionRect.width,
                            compositionRect.height,
                            closed = closedFlag,
                            feather =
                                existingShape?.feather ?: 0f,
                        )
                    val committedOk = holder.timeline.commitPolygonContour(penClipId, shape)
                    if (committedOk) {
                        holder.renderViewState.value?.setPolygons(emptyMap())
                        val updatedClip =
                            holder.timeline.demoState
                                .activeComposition()
                                .clips[penClipId]
                        if (updatedClip != null && penClipId == holder.selectedClipIdState.value) {
                            syncNodeGraphFromClip(holder.nodeGraph, updatedClip.nodeGraph)
                        }
                    }
                }
                holder.viewportOverlayModeState.value = ViewportOverlayMode.NONE
                holder.renderViewState.value?.setPolygons(emptyMap())
            },
        )
        OffsetLoupeOverlay(
            anchorXPx = loupeAnchorPx.x,
            anchorYPx = loupeAnchorPx.y,
            containerWidthPx = loupeContainerSize.width,
            containerHeightPx = loupeContainerSize.height,
            modifier = Modifier.zIndex(2f),
            visible = polygonPenEnabled && loupeActive && !viewerSplitEnabled && previewVisibleState.value,
            active = polygonPenEnabled && loupeActive && !viewerSplitEnabled,
            onLoupeStateChanged = { loupeState ->
                holder.renderViewState.value?.setLoupeSpec(
                    LoupeSpec(
                        active = loupeState.active,
                        sampleNormX = loupeState.sampleNormX,
                        sampleNormY = loupeState.sampleNormY,
                        displayNormX = loupeState.displayNormX,
                        displayNormY = loupeState.displayNormY,
                        radiusNormY = loupeState.radiusNormY,
                        zoom = 3f,
                    ),
                )
            },
        )
        // Layer-1 ViewerSplitOverlay (matchParentSize): mutually exclusive with
        // PolygonPenOverlay / OffsetLoupeOverlay; hidden when !previewVisibleState.value.
        // Forward onSplitFractionChanged imperatively; KinetixRecomp stays 0.
        val viewerSplitVisible =
            viewerSplitEnabled &&
                previewVisibleState.value &&
                !loupeActive
        if (viewerSplitVisible) {
            ViewerSplitOverlay(
                modifier = Modifier.matchParentSize(),
                initialFraction =
                    remember(viewerSplitVisible) {
                        Snapshot.withoutReadObservation { holder.splitFractionState.floatValue }
                    },
                onSplitFractionChanged = { fraction ->
                    holder.splitFractionState.floatValue = fraction
                    // imperative forward; KinetixRecomp==0
                    holder.renderViewState.value?.setViewerSplit(activeCompareNodeId, fraction)
                },
            )
        }
        if (viewportOverlayMode == ViewportOverlayMode.NONE &&
            !previewFullscreen &&
            previewVisibleState.value &&
            !imeVisible &&
            activeSourcePath != null &&
            mediaError == null &&
            compositionRect != null
        ) {
            val gizmoClipId = holder.selectedClipIdState.value ?: currentActiveClipIdProvider() ?: ""
            val gizmoClip =
                holder.timeline.demoState
                    .activeComposition()
                    .clips[gizmoClipId]
            if (gizmoClip != null) {
                ViewportTransformGizmoOverlay(
                    compRect = compositionRect!!,
                    viewportBounds = Rect(0f, 0f, loupeContainerSize.width, loupeContainerSize.height),
                    clipTransform = gizmoClip.transform,
                    clipId = gizmoClipId,
                    transientMutationManager = transientMutationManager,
                    playheadUsProvider = {
                        val c =
                            holder.timeline.demoState
                                .activeComposition()
                                .clips[gizmoClipId]
                        if (c != null) {
                            // playhead read only inside pointer/draw scopes via provider invocation there;
                            // provider itself is invoked from those scopes, not composition.
                            (holder.playheadUsState.longValue - c.timelineInUs).coerceIn(0L, c.durationUs)
                        } else {
                            0L
                        }
                    },
                    allowAnchorDrag = holder.activeTrackpadModeState.value == OmniTrackpadMode.PIVOT,
                    onTransientOverridesChanged = { overrides ->
                        holder.renderViewState.value?.setTransientOverrides(overrides)
                    },
                    onAxisLockChanged = { lock -> holder.previewAxisLockState.value = lock },
                    rightEdgeSashExclusionPx =
                        if (layoutMode == StudioLayoutMode.COMPACT_LANDSCAPE) {
                            with(LocalDensity.current) { 24.dp.toPx() }
                        } else {
                            0f
                        },
                    onCommit = { updatedTransform, clipLocalUs ->
                        // Commit via updateClipTransform with a constructed override map is complex;
                        // gizmo already committed transient manager internally via onCommit(updatedTransform).
                        // Persist updatedTransform directly in 1 Undo step:
                        val before = holder.timeline.demoState
                        val compBefore = before.activeComposition()
                        val clipBefore = compBefore.clips[gizmoClipId]
                        if (clipBefore != null) {
                            val updatedComp =
                                compBefore.copy(
                                    clips =
                                        compBefore.clips.putting(
                                            gizmoClipId,
                                            clipBefore.copy(transform = updatedTransform),
                                        ),
                                )
                            val updatedState =
                                before.copy(
                                    compositions = before.compositions.putting(compBefore.compositionId, updatedComp),
                                )
                            holder.timeline.applyEdit(updatedState)
                            holder.timeline.onPersist(updatedState, "clip transform saved")
                            val resolvedCommitted =
                                ClipTransformMath.resolveTransform(
                                    updatedTransform,
                                    TransientOverrideMap.EMPTY,
                                    gizmoClipId,
                                    clipLocalUs,
                                )
                            runCatching {
                                Log.i(
                                    "KinetixWorkflow",
                                    "event=transform_commit clipId=$gizmoClipId " +
                                        "posX=${updatedTransform.position.x} " +
                                        "posY=${updatedTransform.position.y} " +
                                        "scaleX=${updatedTransform.scale.x} " +
                                        "rotDeg=${resolvedCommitted.rotationZDeg}",
                                )
                            }
                        }
                        holder.renderViewState.value?.setTransientOverrides(TransientOverrideMap.EMPTY)
                    },
                    modifier = Modifier.matchParentSize(),
                )
            }
        }
        if (!previewFullscreen && previewVisibleState.value) {
            Box(
                modifier =
                    Modifier
                        .matchParentSize(),
            )
        }
        // TASK-012C Floating Frosted Viewport HUD + floating top-right Viewport options.
        // Outer hasPreviewBounds guard preserves the 183–188 cold-start invariant (0x0 bounds
        // never compose semantics nodes); AnimatedVisibility fades the HUD per
        // UI-MOTION-BLUEPRINT-LOCKED.md:206.
        if (hasPreviewBounds) {
            if (!previewFullscreen && previewVisibleState.value && !polygonPenEnabled) {
                val originalSourcePath = originalSourcePathProvider()
                val matchedAsset =
                    holder.timeline.demoState.mediaPool.values.firstOrNull {
                        (originalSourcePath != null && it.uri == originalSourcePath) ||
                            (activeSourcePath != null && it.proxyUri == activeSourcePath)
                    }
                val rawName =
                    matchedAsset?.displayName()
                        ?: originalSourcePath?.let { File(it).name }
                        ?: "Procedural"
                val cleanDisplayName = sanitizeTelemetryDisplayName(rawName)
                val isProxy = activeSourcePath != null && activeSourcePath != originalSourcePath
                TelemetryStatusPillLeaf(
                    displayName = cleanDisplayName,
                    fpsProvider = {
                        holder.renderStatsState.value.fps
                            .toInt()
                            .coerceAtLeast(0)
                    },
                    isProxy = isProxy,
                    modifier =
                        Modifier
                            .align(Alignment.TopStart)
                            .padding(top = 9.dp, start = 9.dp, end = 60.dp),
                    onClick = { holder.showSettingsState.value = true },
                )
                Row(
                    modifier = Modifier.align(Alignment.TopEnd).padding(top = 9.dp, end = 0.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ViewportOptionsMenuButton(holder = holder)
                }
            }
            AnimatedVisibility(
                visible =
                    !previewFullscreen &&
                        previewVisibleState.value &&
                        !polygonPenEnabled &&
                        activeSourcePath != null &&
                        mediaError == null,
                enter = fadeIn(studioMotionSpec(tween(StudioMotion.SHORT_MS, easing = StudioMotion.EnterEasing))),
                exit = fadeOut(studioMotionSpec(tween(120, easing = StudioMotion.ExitEasing))),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 9.dp),
            ) {
                FloatingViewportHud(
                    holder = holder,
                    layoutMode = layoutMode,
                    viewportWidth = viewportWidth,
                )
            }
        }
    }

    LaunchedEffect(activeCompForRect.polygons, polygonPenEnabled) {
        if (!polygonPenEnabled) {
            holder.renderViewState.value?.setPolygons(emptyMap())
        }
    }

    // Layer 2: fullscreen exit overlay
    AnimatedVisibility(
        visible = previewFullscreen,
        enter = fadeIn(studioMotionSpec(tween(StudioMotion.SHORT_MS, easing = StudioMotion.EnterEasing))),
        exit = fadeOut(studioMotionSpec(tween(120, easing = StudioMotion.ExitEasing))),
    ) {
        FullscreenExitOverlay(onExit = { holder.previewFullscreenState.value = false })
    }
}

/**
 * FIX-005 calibrated obsidian technical grid for the empty/error viewport.
 * Pure-Compose Canvas: zero pointer input / clickable (touches pass through to
 * the layer below), never reads playhead state, zero-size guarded.
 */
@Composable
private fun CalibratedViewportGrid(modifier: Modifier = Modifier) {
    val colors = LocalKinetixColors.current
    val baseColor = colors.canvas
    val gridColor = colors.surfaceControl
    val frameColor = colors.dividerHairline
    Canvas(modifier = modifier) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        drawRect(baseColor)
        val stepPx = 24.dp.toPx()
        if (stepPx > 0f) {
            var x = stepPx
            while (x < size.width) {
                drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
                x += stepPx
            }
            var y = stepPx
            while (y < size.height) {
                drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                y += stepPx
            }
        }
        val centerX = size.width / 2f
        val centerY = size.height / 2f
        val reticlePx = 24.dp.toPx()
        drawLine(
            frameColor,
            Offset(centerX - reticlePx, centerY),
            Offset(centerX + reticlePx, centerY),
            strokeWidth = 1f,
        )
        drawLine(
            frameColor,
            Offset(centerX, centerY - reticlePx),
            Offset(centerX, centerY + reticlePx),
            strokeWidth = 1f,
        )
        drawCircle(
            frameColor,
            radius = 6.dp.toPx(),
            center = Offset(centerX, centerY),
            style =
                androidx.compose.ui.graphics.drawscope
                    .Stroke(width = 1f),
        )
        val insetPx = 16.dp.toPx()
        val armPx = 24.dp.toPx()
        // Corner framing brackets.
        drawLine(frameColor, Offset(insetPx, insetPx), Offset(insetPx + armPx, insetPx), strokeWidth = 1f)
        drawLine(frameColor, Offset(insetPx, insetPx), Offset(insetPx, insetPx + armPx), strokeWidth = 1f)
        drawLine(
            frameColor,
            Offset(size.width - insetPx - armPx, insetPx),
            Offset(size.width - insetPx, insetPx),
            strokeWidth = 1f,
        )
        drawLine(
            frameColor,
            Offset(size.width - insetPx, insetPx),
            Offset(size.width - insetPx, insetPx + armPx),
            strokeWidth = 1f,
        )
        drawLine(
            frameColor,
            Offset(insetPx, size.height - insetPx - armPx),
            Offset(insetPx, size.height - insetPx),
            strokeWidth = 1f,
        )
        drawLine(
            frameColor,
            Offset(insetPx, size.height - insetPx),
            Offset(insetPx + armPx, size.height - insetPx),
            strokeWidth = 1f,
        )
        drawLine(
            frameColor,
            Offset(size.width - insetPx, size.height - insetPx - armPx),
            Offset(
                size.width - insetPx,
                size.height - insetPx,
            ),
            strokeWidth = 1f,
        )
        drawLine(
            frameColor,
            Offset(size.width - insetPx - armPx, size.height - insetPx),
            Offset(
                size.width - insetPx,
                size.height - insetPx,
            ),
            strokeWidth = 1f,
        )
    }
}

/** Cyan `#22D3EE` magnetic axis guide rendered inside Layer-1's `(w, h)` preview Box. */
@Composable
private fun MagneticAxisGuide(
    axisLockProvider: () -> AxisLock,
    modifier: Modifier = Modifier,
    compositionRect: Rect? = null,
) {
    val colors = LocalKinetixColors.current
    Canvas(modifier = modifier) {
        // Draw-phase read only: snap entry/exit never recomposes the viewport root.
        val axisLock = axisLockProvider()
        if (axisLock == AxisLock.NONE) return@Canvas
        val w = size.width
        val h = size.height
        val left = compositionRect?.left ?: 0f
        val top = compositionRect?.top ?: 0f
        val right = compositionRect?.right ?: w
        val bottom = compositionRect?.bottom ?: h
        val guide = colors.accentPrimary.copy(alpha = 0.85f)
        when (axisLock) {
            AxisLock.LOCKED_X -> {
                drawLine(
                    guide,
                    Offset(left, (top + bottom) / 2f),
                    Offset(right, (top + bottom) / 2f),
                    strokeWidth = 2.dp.toPx(),
                )
            }

            AxisLock.LOCKED_Y -> {
                drawLine(
                    guide,
                    Offset((left + right) / 2f, top),
                    Offset((left + right) / 2f, bottom),
                    strokeWidth = 2.dp.toPx(),
                )
            }

            AxisLock.NONE -> {}
        }
    }
}

/** Studio top bar (project pill/undo/redo/settings/workspace/search/presets/export). */
@Composable
internal fun StudioTopBar(
    modifier: Modifier,
    holder: StudioStateHolder,
    layoutMode: StudioLayoutMode,
    minTouchTarget: Dp,
    thermalStatusFlow: StateFlow<ThermalStatus>? = null,
    isLandscapeFxActive: Boolean = false,
    onToggleLandscapeFx: (() -> Unit)? = null,
    onSelectWorkspaceMode: (StudioWorkspaceMode) -> Unit = { holder.workspaceModeState.value = it },
) {
    val timeline = holder.timeline
    val colors = LocalKinetixColors.current
    val fontScale = LocalDensity.current.fontScale
    val isCompactPortrait = layoutMode == StudioLayoutMode.COMPACT_PORTRAIT
    val isCompactLandscape = layoutMode == StudioLayoutMode.COMPACT_LANDSCAPE
    // Bounded, non-scrolling row tiered by the actual available width. Secondary
    // actions move to the overflow menu instead; the project pill keeps a true
    // flex floor (48.dp ultra-compact / 72.dp otherwise) and its text ellipsizes.
    BoxWithConstraints(modifier = modifier) {
        val availableWidth = maxWidth
        val topBarMaxHeight = maxHeight
        val fallbackThermalFlow = remember { MutableStateFlow(ThermalStatus.NONE) }
        val effectiveThermalFlow = thermalStatusFlow ?: fallbackThermalFlow
        val liveThermalStatus by effectiveThermalFlow.collectAsState()
        val thermalOverrideLevel = holder.thermalOverrideForDebugState.value
        val thermalLevel =
            thermalOverrideLevel?.let { ThermalThrottlePolicy.fromStatusName(it) }
                ?: ThermalThrottlePolicy.fromStatusName(liveThermalStatus.name)
        val thermalPreviewProfile = ThermalThrottlePolicy.previewProfileFor(thermalLevel)
        val showThermalBadge = thermalPreviewProfile.showAmberBadge
        val compactThermalBadge =
            availableWidth < 960.dp ||
                isCompactPortrait ||
                isCompactLandscape ||
                layoutMode == StudioLayoutMode.MEDIUM_FOLDABLE
        val ultraCompact = availableWidth < 360.dp
        val thermalBadgeWidth =
            if (!showThermalBadge) {
                0.dp
            } else if (compactThermalBadge) {
                if (ultraCompact) 36.dp else 48.dp
            } else {
                108.dp
            }
        val fullTier = availableWidth >= 900.dp
        val showSegmentedBar = availableWidth >= 660.dp && !isCompactLandscape
        val showSettings = fullTier
        val showInspector = isCompactPortrait && availableWidth >= 480.dp
        val showSearch = fullTier
        val showPresets = fullTier
        val showAudioMixer = fullTier
        val showLandscapeFx = isCompactLandscape && onToggleLandscapeFx != null
        // Redo folds into the Overflow menu when the bar cannot afford it.
        val showRedo = !ultraCompact && !(availableWidth < 412.dp && showThermalBadge)
        // Always present: workspace presets / reset stay reachable on every form factor.
        val showOverflow = true
        // Never below the 36.dp compact floor; 320.dp rows stay tappable.
        val iconTouchTarget = if (ultraCompact) 36.dp else minTouchTarget.coerceAtLeast(36.dp)
        val rowSpacing =
            when {
                ultraCompact -> 2.dp
                fullTier -> 6.dp
                else -> 4.dp
            }
        val horizontalPadding =
            when {
                ultraCompact -> 6.dp
                fullTier -> 10.dp
                else -> 8.dp
            }
        val exportHorizontalPadding = if (availableWidth < 600.dp) 10.dp else 14.dp
        val visibleIconCount =
            listOf(
                showSettings,
                showInspector,
                showOverflow,
                showSearch,
                showPresets,
                showAudioMixer,
                showLandscapeFx,
                showRedo,
            ).count { it } + 1 // undo is always visible
        val childCount =
            visibleIconCount +
                (if (showSegmentedBar) 1 else 0) +
                (if (showThermalBadge) 1 else 0) +
                1 + // Export
                1 + // project pill
                1 // spacer
        val iconActualWidth = maxOf(iconTouchTarget, 36.dp)
        // Reserve room for every always-visible action so the pill cap never pushes
        // a sibling off the right edge; Export reserve scales with font scale.
        val exportReserve = (76f * fontScale.coerceAtLeast(1f)).dp
        val reservedWidth =
            horizontalPadding * 2 +
                rowSpacing * (childCount - 1) +
                iconActualWidth * visibleIconCount +
                exportReserve +
                (if (showSegmentedBar) 200.dp else 0.dp) +
                thermalBadgeWidth
        val pillMinWidth = if (ultraCompact) 48.dp else 72.dp
        val projectPillMaxWidth = (availableWidth - reservedWidth).coerceIn(pillMinWidth, 260.dp)
        var overflowOpen by remember { mutableStateOf(false) }
        val exportInteractionSource = remember { MutableInteractionSource() }
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = horizontalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(rowSpacing),
        ) {
            Box(
                modifier =
                    Modifier
                        .widthIn(min = pillMinWidth, max = projectPillMaxWidth)
                        .studioSurfaceClickable(
                            shape = RoundedCornerShape(StudioShapeTokens.radiusPill),
                            containerColor = colors.surfaceControl,
                            minTouchH = iconTouchTarget.coerceAtMost(topBarMaxHeight),
                            role = Role.Button,
                            innerH = 10.dp,
                            innerV = 6.dp,
                        ) { holder.showProjectsState.value = true },
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = timeline.demoState.activeComposition().name,
                        color = colors.inkPrimary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Icon(
                        imageVector = StudioIcons.ChevronDown,
                        contentDescription = null,
                        tint = colors.inkSecondary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            if (showThermalBadge) {
                Box(
                    modifier =
                        Modifier
                            .widthIn(max = thermalBadgeWidth)
                            .studioSurfaceClickable(
                                shape = RoundedCornerShape(StudioShapeTokens.radiusPill),
                                containerColor = colors.semanticWarn.copy(alpha = 0.20f),
                                borderWidth = 1.dp,
                                borderColor = colors.semanticWarn,
                                minTouchW = if (ultraCompact) 36.dp else 48.dp,
                                minTouchH = minTouchTarget.coerceAtMost(topBarMaxHeight),
                                role = Role.Button,
                                innerH = 8.dp,
                                innerV = 6.dp,
                            ) {
                                holder.postStatusBanner(
                                    "Thermal throttling active: ${thermalPreviewProfile.badgeLabel ?: "Thermal"}",
                                )
                            }.semantics(mergeDescendants = true) {
                                contentDescription =
                                    "Thermal throttling active: ${thermalPreviewProfile.badgeLabel ?: "Thermal"}"
                            }.testTag("studio_top_bar_thermal_badge"),
                    contentAlignment = Alignment.Center,
                ) {
                    if (compactThermalBadge) {
                        Icon(
                            imageVector = StudioIcons.Warning,
                            contentDescription = null,
                            tint = colors.semanticWarn,
                            modifier = Modifier.size(18.dp),
                        )
                    } else {
                        Text(
                            text = thermalPreviewProfile.badgeLabel ?: "Thermal",
                            color = colors.semanticWarn,
                            fontSize = 10.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontFeatureSettings = "tnum",
                                ),
                        )
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            ObsidianIconButton(
                icon = StudioIcons.Undo,
                contentDescription = "Undo",
                onClick = { timeline.undo() },
                minTouchTarget = iconTouchTarget,
                enabled = timeline.canUndo,
                tint = colors.inkSecondary,
            )
            if (showRedo) {
                ObsidianIconButton(
                    icon = StudioIcons.Redo,
                    contentDescription = "Redo",
                    onClick = { timeline.redo() },
                    minTouchTarget = iconTouchTarget,
                    enabled = timeline.canRedo,
                    tint = colors.inkSecondary,
                )
            }
            if (showSettings) {
                ObsidianIconButton(
                    icon = StudioIcons.Settings,
                    contentDescription = "Settings",
                    onClick = { holder.showSettingsState.value = true },
                    minTouchTarget = iconTouchTarget,
                    tint = colors.inkSecondary,
                )
            }
            if (showInspector) {
                ObsidianIconButton(
                    icon = StudioIcons.Sliders,
                    contentDescription = "Inspector",
                    onClick = {
                        if (!holder.bspController.togglePortraitBottomPane(WorkspacePaneType.INSPECTOR_FX)) {
                            holder.bspController.focusOrSwapWorkspacePane(WorkspacePaneType.INSPECTOR_FX)
                        }
                    },
                    minTouchTarget = iconTouchTarget,
                    tint = colors.inkSecondary,
                )
            }
            // Phase 5D: TIMELINE <-> NODE_STUDIO workspace toggle (clock stays hoisted).
            // Bounded width keeps its natural ~188.dp size finite inside this row.
            if (showSegmentedBar) {
                ObsidianSegmentedBar(
                    modifier = Modifier.widthIn(max = 200.dp),
                    items = listOf("Timeline", "Node Studio"),
                    selectedIndex =
                        if (holder.workspaceModeState.value == StudioWorkspaceMode.NODE_STUDIO) {
                            1
                        } else {
                            0
                        },
                    onSelect = { idx ->
                        onSelectWorkspaceMode(
                            if (idx ==
                                1
                            ) {
                                StudioWorkspaceMode.NODE_STUDIO
                            } else {
                                StudioWorkspaceMode.TIMELINE
                            },
                        )
                    },
                    minTouchTarget = iconTouchTarget,
                )
            }
            if (showSearch) {
                ObsidianIconButton(
                    icon = StudioIcons.Search,
                    contentDescription = "Operator search",
                    onClick = { holder.showOperatorSearchState.value = true },
                    minTouchTarget = iconTouchTarget,
                    tint = colors.inkSecondary,
                )
            }
            if (showPresets) {
                ObsidianIconButton(
                    icon = StudioIcons.Sliders,
                    contentDescription = "Presets",
                    onClick = { holder.nodeGraph.showPresetManagerState.value = true },
                    minTouchTarget = iconTouchTarget,
                    tint = colors.inkSecondary,
                )
            }
            if (showAudioMixer) {
                ObsidianIconButton(
                    icon = StudioIcons.DetachAudio,
                    contentDescription = "Audio Mixer",
                    onClick = {
                        if (!holder.bspController.togglePortraitBottomPane(WorkspacePaneType.AUDIO_MIXER)) {
                            holder.bspController.focusOrSwapWorkspacePane(WorkspacePaneType.AUDIO_MIXER)
                        }
                    },
                    minTouchTarget = iconTouchTarget.coerceAtLeast(44.dp),
                    tint = colors.inkSecondary,
                )
            }
            if (showLandscapeFx) {
                Box(
                    modifier =
                        Modifier
                            .defaultMinSize(minWidth = 36.dp, minHeight = 36.dp)
                            .studioSurfaceClickable(
                                shape = RoundedCornerShape(StudioShapeTokens.radiusPill),
                                containerColor = colors.surfaceControl,
                                borderWidth = if (isLandscapeFxActive) 1.dp else 0.dp,
                                borderColor = colors.accentPrimary,
                                minTouchW = 36.dp,
                                minTouchH = 36.dp,
                                role = Role.Button,
                            ) { onToggleLandscapeFx?.invoke() }
                            .semantics(mergeDescendants = true) {
                                contentDescription = "FX & Color"
                                selected = isLandscapeFxActive
                                stateDescription = if (isLandscapeFxActive) "Active" else "Inactive"
                            },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "FX",
                        color = if (isLandscapeFxActive) colors.accentPrimary else colors.inkPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            if (showOverflow) {
                Box {
                    ObsidianIconButton(
                        icon = StudioIcons.MoreVert,
                        contentDescription = "More actions",
                        onClick = { overflowOpen = true },
                        minTouchTarget = iconTouchTarget,
                        tint = colors.inkSecondary,
                    )
                    DropdownMenu(
                        expanded = overflowOpen,
                        onDismissRequest = { overflowOpen = false },
                        modifier = Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.65f).dp),
                    ) {
                        if (!showSettings) {
                            DropdownMenuItem(
                                text = { Text("Settings", maxLines = 1) },
                                onClick = {
                                    overflowOpen = false
                                    holder.showSettingsState.value = true
                                },
                            )
                        }
                        if (isCompactPortrait && !showInspector) {
                            DropdownMenuItem(
                                text = { Text("Inspector", maxLines = 1) },
                                onClick = {
                                    overflowOpen = false
                                    if (!holder.bspController.togglePortraitBottomPane(
                                            WorkspacePaneType.INSPECTOR_FX,
                                        )
                                    ) {
                                        holder.bspController.focusOrSwapWorkspacePane(WorkspacePaneType.INSPECTOR_FX)
                                    }
                                },
                            )
                        }
                        if (!showSegmentedBar) {
                            DropdownMenuItem(
                                text = {
                                    WorkspaceMenuLabel(
                                        label = "Timeline",
                                        selected = holder.workspaceModeState.value == StudioWorkspaceMode.TIMELINE,
                                    )
                                },
                                onClick = {
                                    overflowOpen = false
                                    onSelectWorkspaceMode(StudioWorkspaceMode.TIMELINE)
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    WorkspaceMenuLabel(
                                        label = "Node Studio",
                                        selected = holder.workspaceModeState.value == StudioWorkspaceMode.NODE_STUDIO,
                                    )
                                },
                                onClick = {
                                    overflowOpen = false
                                    onSelectWorkspaceMode(StudioWorkspaceMode.NODE_STUDIO)
                                },
                            )
                        }
                        if (!showSearch) {
                            DropdownMenuItem(
                                text = { Text("Operator search", maxLines = 1) },
                                onClick = {
                                    overflowOpen = false
                                    holder.showOperatorSearchState.value = true
                                },
                            )
                        }
                        if (!showPresets) {
                            DropdownMenuItem(
                                text = { Text("Presets", maxLines = 1) },
                                onClick = {
                                    overflowOpen = false
                                    holder.nodeGraph.showPresetManagerState.value = true
                                },
                            )
                        }
                        if (!showAudioMixer) {
                            DropdownMenuItem(
                                text = { Text("Audio Mixer", maxLines = 1) },
                                onClick = {
                                    overflowOpen = false
                                    if (!holder.bspController.togglePortraitBottomPane(WorkspacePaneType.AUDIO_MIXER)) {
                                        holder.bspController.focusOrSwapWorkspacePane(WorkspacePaneType.AUDIO_MIXER)
                                    }
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Save Workspace Preset…", maxLines = 1) },
                            onClick = {
                                overflowOpen = false
                                holder.showSaveWorkspacePresetDialogState.value = true
                            },
                        )
                        // Custom presets are read strictly inside this expanded menu content so
                        // StudioTopBar and KinetixStudioApp stay KinetixRecomp == 0.
                        val customPresets = holder.bspController.customPresetsState.value
                        if (customPresets.isNotEmpty()) {
                            Text(
                                text = "WORKSPACE PRESETS",
                                color = colors.inkMuted,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                            customPresets.forEach { preset ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(preset.name, maxLines = 1) },
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            overflowOpen = false
                                            holder.bspController.applyCustomPreset(preset.id)
                                        },
                                    )
                                    ObsidianIconButton(
                                        icon = StudioIcons.Delete,
                                        contentDescription = "Delete workspace preset ${preset.name}",
                                        onClick = { holder.bspController.deleteCustomPreset(preset.id) },
                                        minTouchTarget = 36.dp,
                                        tint = colors.inkSecondary,
                                    )
                                }
                            }
                        }
                        DropdownMenuItem(
                            text = { Text("Reset Workspace Layout", maxLines = 1) },
                            onClick = {
                                overflowOpen = false
                                holder.bspController.resetLayout()
                            },
                        )
                        if (!showRedo) {
                            DropdownMenuItem(
                                text = { Text("Redo", maxLines = 1) },
                                onClick = {
                                    overflowOpen = false
                                    timeline.redo()
                                },
                            )
                        }
                    }
                }
            }
            Box(
                modifier =
                    Modifier
                        .studioTactilePressScale(exportInteractionSource)
                        .studioSurfaceClickable(
                            shape = RoundedCornerShape(StudioShapeTokens.radiusPill),
                            containerColor = colors.ctaBackground,
                            minTouchH = iconTouchTarget.coerceAtMost(topBarMaxHeight),
                            role = Role.Button,
                            interactionSource = exportInteractionSource,
                            innerH = exportHorizontalPadding,
                            innerV = 4.dp,
                        ) {
                            // Unified Export: opens ExportStudioSheet on all 5 form factors.
                            holder.export.showExportSheetState.value = true
                        },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "Export",
                    color = colors.ctaInk,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
    if (holder.showSaveWorkspacePresetDialogState.value) {
        SaveWorkspacePresetDialog(holder)
    }
}

/**
 * TASK-012D: isolated compact borderless OLED dialog for naming a custom
 * workspace preset. Toggles textInputFocusedRawState so hardware shortcuts never
 * fire while typing, disables Save for blank names and shows Overwrite on a
 * case-insensitive name match.
 */
@Composable
private fun SaveWorkspacePresetDialog(holder: StudioStateHolder) {
    val colors = LocalKinetixColors.current
    var name by remember { mutableStateOf("") }
    val sanitized = sanitizeBspPresetName(name)
    val overwrites =
        holder.bspController.customPresetsState.value.any {
            it.name.equals(sanitized, ignoreCase = true)
        }
    DisposableEffect(Unit) {
        holder.textInputFocusedRawState.value = true
        onDispose { holder.textInputFocusedRawState.value = false }
    }
    StudioDialog(
        onDismissRequest = { holder.showSaveWorkspacePresetDialogState.value = false },
        title = { Text("Save Workspace Preset") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BasicTextField(
                    value = name,
                    onValueChange = { name = it.take(64) },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.inkPrimary),
                    cursorBrush = SolidColor(colors.accentPrimary),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .background(
                                colors.surfaceControl,
                                RoundedCornerShape(StudioShapeTokens.radiusSm),
                            ).padding(horizontal = 10.dp, vertical = 12.dp)
                            .semantics { contentDescription = "Workspace preset name" },
                    decorationBox = { innerTextField ->
                        Box {
                            if (name.isEmpty()) {
                                Text(
                                    text = "Preset name",
                                    color = colors.inkMuted,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            innerTextField()
                        }
                    },
                )
                Text(
                    text = "Saved for ${holder.bspController.formFactorState.value.name.lowercase(Locale.US)}",
                    color = colors.inkSecondary,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = sanitized.isNotEmpty(),
                onClick = {
                    holder.bspController.saveCustomPreset(sanitized)
                    holder.showSaveWorkspacePresetDialogState.value = false
                },
            ) { Text(if (overwrites) "Overwrite" else "Save") }
        },
        dismissButton = {
            TextButton(onClick = { holder.showSaveWorkspacePresetDialogState.value = false }) { Text("Cancel") }
        },
    )
}

@Composable
private fun WorkspaceMenuLabel(
    label: String,
    selected: Boolean,
) {
    val colors = LocalKinetixColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (selected) {
            Icon(
                imageVector = StudioIcons.Check,
                contentDescription = null,
                tint = colors.accentPrimary,
                modifier = Modifier.size(16.dp),
            )
        }
        Text(label, maxLines = 1)
    }
}

@Composable
internal fun ViewportHudTimecodeLeaf(
    playheadUsProvider: () -> Long,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    val us = playheadUsProvider()
    val totalMs = (us / 1_000L).coerceAtLeast(0L)
    val mins = totalMs / 60_000L
    val secs = (totalMs % 60_000L) / 1_000L
    val ms = totalMs % 1_000L
    val formatted =
        remember(mins, secs, ms) {
            String.format(java.util.Locale.US, "%02d:%02d.%03d", mins, secs, ms)
        }
    Text(
        text = formatted,
        color = colors.inkPrimary,
        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = if (compact) 11.sp else 12.sp,
        lineHeight = 16.sp,
        style =
            androidx.compose.ui.text
                .TextStyle(fontFeatureSettings = "tnum"),
        maxLines = 1,
        softWrap = false,
        modifier = modifier,
    )
}

@Composable
internal fun TelemetryStatusPillLeaf(
    displayName: String,
    fpsProvider: () -> Int,
    isProxy: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val colors = LocalKinetixColors.current
    val fps = fpsProvider()
    val quality = if (isProxy) "PROXY" else "LIVE"
    val statusWord = if (isProxy) "Proxy" else "Live"
    val pillShape = RoundedCornerShape(StudioShapeTokens.radiusPill)
    val accessibilityLabel = "Active $statusWord: ${displayName.take(22)} $fps fps"
    // Strictly passive (UI-MOTION-BLUEPRINT-LOCKED.md:129; no onClick / StudioHudTouchSlot) so the
    // raw Text("v1_base · <fps> fps · <LIVE|PROXY>") node stays visible in UIAutomator XML
    // (node.attrib["text"]) for burst_p0_int_sm_m366b.sh:711–719.
    Box(
        modifier =
            modifier
                .clip(pillShape)
                .drawBehind {
                    val r = size.height / 2f
                    drawRoundRect(color = colors.glassSurface, cornerRadius = CornerRadius(r, r))
                    drawRoundRect(
                        color = colors.glassBorder,
                        cornerRadius = CornerRadius(r, r),
                        style = Stroke(width = 0.5.dp.toPx()),
                    )
                }.then(
                    if (onClick != null) {
                        Modifier.clickable(role = Role.Button, onClick = onClick)
                    } else {
                        Modifier
                    },
                ).semantics(mergeDescendants = true) { contentDescription = accessibilityLabel },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (isProxy) colors.semanticWarn else colors.semanticSuccess),
            )
            Text(
                text = "${displayName.take(22)} · $fps fps · $quality",
                color = colors.inkPrimary,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                style =
                    androidx.compose.ui.text
                        .TextStyle(fontFeatureSettings = "tnum"),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Shared Floating HUD touch slot: reports the exact inner visual width x 30.dp height to the
 * unclipped 38.dp HUD Row while hoisting an overhanging >= 48.dp hit-slop box (36.dp minimum
 * width for the compact Tools pill). Child 0 is the tactile visual surface, child 1 is the
 * single authoritative TalkBack node.
 */
@Composable
internal fun StudioHudTouchSlot(
    shape: androidx.compose.ui.graphics.Shape,
    containerColor: Color,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    borderWidth: Dp = 0.dp,
    borderColor: Color = Color.Transparent,
    minTouchWidth: Dp = 48.dp,
    minTouchHeight: Dp = 48.dp,
    visualHeight: Dp = 30.dp,
    visualMinWidth: Dp = visualHeight,
    enabled: Boolean = true,
    role: Role = Role.Button,
    stateDescription: String? = null,
    selected: Boolean? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val visualMeasurableModifier =
        Modifier
            .clearAndSetSemantics {}
            .height(visualHeight)
            .studioTactilePressScale(interactionSource)
            .clip(shape)
            .background(containerColor, shape)
            .then(
                if (borderWidth > 0.dp) {
                    Modifier.border(borderWidth, borderColor, shape)
                } else {
                    Modifier
                },
            ).indication(interactionSource, ripple(bounded = true))

    Layout(
        modifier = modifier,
        content = {
            // Child 0: Inner 30.dp visual pill/circle (bounded ripple + clip; cleared from TalkBack tree)
            Box(
                modifier = visualMeasurableModifier,
                contentAlignment = Alignment.Center,
                content = content,
            )
            // Child 1: Single authoritative TalkBack & >= 48.dp hit-slop node (indication = null)
            Box(
                modifier =
                    Modifier
                        .semantics {
                            this.contentDescription = contentDescription
                            if (stateDescription != null) this.stateDescription = stateDescription
                            if (selected != null) this.selected = selected
                        }.clickable(
                            enabled = enabled,
                            role = role,
                            interactionSource = interactionSource,
                            indication = null,
                            onClick = onClick,
                        ),
            )
        },
    ) { measurables, constraints ->
        val visualHeightPx = visualHeight.roundToPx()
        val visualMinWidthPx = visualMinWidth.roundToPx().coerceAtMost(constraints.maxWidth)
        val visualPlaceable =
            measurables[0].measure(
                constraints.copy(
                    minWidth = visualMinWidthPx,
                    minHeight = visualHeightPx,
                    maxHeight = visualHeightPx,
                ),
            )
        val hitW = maxOf(visualPlaceable.width, minTouchWidth.roundToPx())
        val hitH = maxOf(visualHeightPx, minTouchHeight.roundToPx())
        val hitPlaceable = measurables[1].measure(Constraints.fixed(hitW, hitH))
        // Report visual width x 30.dp height so the parent drawBehind HUD Row stays 38.dp tall
        layout(visualPlaceable.width, visualHeightPx) {
            visualPlaceable.placeRelative(0, 0)
            hitPlaceable.placeRelative(
                x = (visualPlaceable.width - hitW) / 2,
                y = (visualHeightPx - hitH) / 2,
            )
        }
    }
}

/**
 * TASK-012C Floating Frosted Viewport HUD: Play/Pause, isolated MM:SS.mmm timecode,
 * A/B, Mask and (below the font-scale-aware compact threshold) a Tools popover. The
 * 38.dp frosted pill backdrop is the calibrated Zero-Blur Frosted Tonal Scrim
 * (glassSurface + glassBorder + vertical sheen), never a RenderEffect blur.
 */
@Composable
private fun FloatingViewportHud(
    holder: StudioStateHolder,
    layoutMode: StudioLayoutMode,
    viewportWidth: Dp,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    val fontScale = LocalDensity.current.fontScale
    val compactHudThreshold = (288f * fontScale.coerceAtLeast(1f)).dp
    val compact = viewportWidth < compactHudThreshold
    val isPlaying = holder.playback.isPlayingState.value
    val abActive = holder.viewportOverlayModeState.value == ViewportOverlayMode.VIEWER_SPLIT
    val maskActive = holder.viewportOverlayModeState.value == ViewportOverlayMode.POLYGON_PEN
    var toolsOpen by remember { mutableStateOf(false) }
    val pillShape = RoundedCornerShape(StudioShapeTokens.radiusPill)
    Row(
        modifier =
            modifier
                .height(38.dp)
                .drawBehind {
                    val r = CornerRadius(size.height / 2f, size.height / 2f)
                    drawRoundRect(color = colors.glassSurface, cornerRadius = r)
                    drawRoundRect(
                        color = colors.glassBorder,
                        cornerRadius = r,
                        style = Stroke(0.5.dp.toPx()),
                    )
                }.padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp),
    ) {
        StudioHudTouchSlot(
            shape = CircleShape,
            containerColor = colors.ctaBackground,
            contentDescription = if (isPlaying) "Pause" else "Play",
            onClick = {
                val willPlay = !holder.playback.isPlayingState.value
                if (willPlay &&
                    holder.playback.clock.durationUs > 0L &&
                    holder.playheadUsState.longValue >= holder.playback.clock.durationUs
                ) {
                    holder.playback.onPlayheadChange(0L)
                }
                holder.playback.isPlayingState.value = willPlay
            },
            minTouchWidth = 48.dp,
            minTouchHeight = 48.dp,
            visualHeight = 30.dp,
        ) {
            Icon(
                imageVector = if (isPlaying) StudioIcons.Pause else StudioIcons.PlayArrow,
                contentDescription = null,
                tint = colors.ctaInk,
                modifier = Modifier.size(16.dp),
            )
        }
        ViewportHudTimecodeLeaf(
            playheadUsProvider = { holder.playheadUsState.longValue },
            compact = compact,
        )
        if (!compact) {
            StudioHudTouchSlot(
                shape = pillShape,
                containerColor = if (abActive) colors.surfaceControl else colors.glassSurface,
                contentDescription = "A/B",
                onClick = { toggleABMode(holder) },
                borderWidth = if (abActive) 1.dp else 0.dp,
                borderColor = colors.accentPrimary,
                minTouchWidth = 48.dp,
                minTouchHeight = 48.dp,
                visualHeight = 30.dp,
                visualMinWidth = 40.dp,
                selected = abActive,
                stateDescription = if (abActive) "Active" else "Inactive",
            ) {
                Text(
                    text = "A/B",
                    color = if (abActive) colors.accentPrimary else colors.inkPrimary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            StudioHudTouchSlot(
                shape = pillShape,
                containerColor = if (maskActive) colors.surfaceControl else colors.glassSurface,
                contentDescription = "Mask",
                onClick = { toggleMaskViewport(holder, layoutMode) },
                borderWidth = if (maskActive) 1.dp else 0.dp,
                borderColor = colors.accentPrimary,
                minTouchWidth = 48.dp,
                minTouchHeight = 48.dp,
                visualHeight = 30.dp,
                visualMinWidth = 40.dp,
                selected = maskActive,
                stateDescription = if (maskActive) "Active" else "Inactive",
            ) {
                Text(
                    text = "Mask",
                    color = if (maskActive) colors.accentPrimary else colors.inkPrimary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        } else {
            Box {
                StudioHudTouchSlot(
                    shape = pillShape,
                    containerColor = colors.glassSurface,
                    contentDescription = "Tools",
                    onClick = { toolsOpen = true },
                    minTouchWidth = 36.dp,
                    minTouchHeight = 48.dp,
                    visualHeight = 30.dp,
                    visualMinWidth = 36.dp,
                ) {
                    Icon(
                        imageVector = StudioIcons.Sliders,
                        contentDescription = null,
                        tint = colors.inkPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                }
                DropdownMenu(expanded = toolsOpen, onDismissRequest = { toolsOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("A/B") },
                        onClick = {
                            toolsOpen = false
                            toggleABMode(holder)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Mask") },
                        onClick = {
                            toolsOpen = false
                            toggleMaskViewport(holder, layoutMode)
                        },
                    )
                }
            }
        }
    }
}

/**
 * Dedicated floating top-right Viewport options button (all form factors), distinct
 * from the PHONE_LANDSCAPE "Pane menu" in StudioShells.kt.
 */
@Composable
private fun ViewportOptionsMenuButton(holder: StudioStateHolder) {
    val colors = LocalKinetixColors.current
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        StudioHudTouchSlot(
            shape = CircleShape,
            containerColor = colors.glassSurface,
            contentDescription = "Viewport options",
            onClick = { menuOpen = true },
            borderWidth = 0.5.dp,
            borderColor = colors.glassBorder,
            minTouchWidth = 48.dp,
            minTouchHeight = 48.dp,
            visualHeight = 30.dp,
        ) {
            Icon(
                imageVector = StudioIcons.MoreVert,
                contentDescription = null,
                tint = colors.inkPrimary,
                modifier = Modifier.size(18.dp),
            )
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text("Onion Skin") },
                leadingIcon =
                    if (holder.onionSkinEnabledState.value) {
                        {
                            Icon(
                                imageVector = StudioIcons.Check,
                                contentDescription = null,
                                tint = colors.accentPrimary,
                            )
                        }
                    } else {
                        null
                    },
                onClick = {
                    menuOpen = false
                    toggleOnion(holder)
                },
            )
            DropdownMenuItem(
                text = { Text("Safe Zone: ${holder.safeZonePresetState.value.label}") },
                onClick = {
                    menuOpen = false
                    toggleSafeZone(holder)
                },
            )
            DropdownMenuItem(
                text = { Text("Aspect Ratio") },
                onClick = {
                    menuOpen = false
                    val settings = holder.timeline.demoState.settings
                    val next =
                        CanvasAspectPreset.nextPreset(
                            CanvasAspectPreset.fromDimensions(settings.width, settings.height),
                        )
                    holder.timeline.applySettings(next.width, next.height, settings.fps)
                },
            )
            DropdownMenuItem(
                text = { Text("Fullscreen") },
                onClick = {
                    menuOpen = false
                    holder.previewFullscreenState.value = true
                },
            )
        }
    }
}

internal fun toggleABMode(holder: StudioStateHolder) {
    val enabling = holder.viewportOverlayModeState.value != ViewportOverlayMode.VIEWER_SPLIT
    if (enabling) {
        holder.viewportOverlayModeState.value = ViewportOverlayMode.VIEWER_SPLIT
        if (holder.compareNodeIdState.value ==
            null
        ) {
            holder.compareNodeIdState.value = com.kinetix3d.model.NodeSchemaIds.GROUP_INPUT
        }
    } else {
        holder.viewportOverlayModeState.value = ViewportOverlayMode.NONE
    }
    runCatching { Log.i("KinetixWorkflow", "event=viewport_toggle tool=ab_split enabled=$enabling") }
}

internal fun toggleOnion(holder: StudioStateHolder) {
    holder.onionSkinEnabledState.value = !holder.onionSkinEnabledState.value
    runCatching {
        Log.i("KinetixWorkflow", "event=viewport_toggle tool=onion_skin enabled=${holder.onionSkinEnabledState.value}")
    }
}

internal fun toggleMaskViewport(
    holder: StudioStateHolder,
    layoutMode: StudioLayoutMode,
) {
    val enabling = holder.viewportOverlayModeState.value != ViewportOverlayMode.POLYGON_PEN
    holder.viewportOverlayModeState.value = if (enabling) ViewportOverlayMode.POLYGON_PEN else ViewportOverlayMode.NONE
    if (enabling) {
        when (layoutMode) {
            StudioLayoutMode.COMPACT_PORTRAIT -> {
                holder.lowerDeckTabState.intValue = LOWER_DECK_MASK
            }

            StudioLayoutMode.COMPACT_LANDSCAPE -> {
                holder.sidePanelTabState.intValue = MASK_TAB
                // Bridged to LandscapeRightSegment.FX_COLOR by KinetixStudioApp's LaunchedEffect.
                holder.showLandscapeFxDrawerState.value = true
            }

            else -> {
                holder.sidePanelTabState.intValue = MASK_TAB
            }
        }
    }
    runCatching { Log.i("KinetixWorkflow", "event=viewport_toggle tool=mask enabled=$enabling") }
}

internal fun toggleSafeZone(holder: StudioStateHolder) {
    holder.safeZonePresetState.value = SafeZoneMath.nextPreset(holder.safeZonePresetState.value)
    runCatching {
        Log.i(
            "KinetixWorkflow",
            "event=viewport_toggle tool=safe_zone enabled=${holder.safeZonePresetState.value != SafeZonePreset.OFF}",
        )
    }
}

/** Locale-stable seconds formatting used by marker rows and export labels. */
internal fun formatSeconds(us: Long): String = String.format(Locale.US, "%.1fs", us / 1_000_000.0)

/** Snapshot pushed to the render view; keeps playhead reads out of the root. */
private data class PlaybackPushState(
    val playheadUs: Long,
    val overlayPtsUs: Long,
    val playing: Boolean,
)

/** Overlay-source snapshot pushed to the render view (TASK-007I-C §1.2). */
private data class OverlaySourcePushState(
    val compositeSelected: Boolean,
    val hasOverlayClip: Boolean,
    val overlaySourcePath: String?,
)

/**
 * Render-view wiring effects (GLSL diagnostics, project/playback push). Extracted
 * verbatim from KinetixStudioApp so the root stays a thin composition.
 */
@Composable
internal fun StudioRenderViewEffects(
    holder: StudioStateHolder,
    deviceProfile: DeviceCapabilityProfile?,
    effectiveNodeGraph: NodeGraph,
    previewScale: Float,
    activeCompareNodeId: String?,
    activeSourcePathProvider: () -> String?,
    overlayClipProvider: () -> TimelineClipUi?,
    overlaySourcePathProvider: () -> String?,
) {
    val renderView = holder.renderViewState.value
    val playheadUsState = holder.playheadUsState
    val splitFractionState = holder.splitFractionState
    val onionSkinEnabled = holder.onionSkinEnabledState.value
    // TASK-007I-C §1.2: providers are read ONLY inside snapshotFlow collectors
    // below (setSourcePath / setOverlaySourcePath / setPlaybackState), never
    // in this composable's body, so playhead-derived changes cannot
    // recompose the studio root.
    val currentActiveSourcePathProvider by rememberUpdatedState(activeSourcePathProvider)
    val currentOverlayClipProvider by rememberUpdatedState(overlayClipProvider)
    val currentOverlaySourcePathProvider by rememberUpdatedState(overlaySourcePathProvider)
    // TASK-009A §2.2: pasted/restored composite NodeGraphs must activate the V2
    // overlay push exactly like an explicit FX Rack composite selection does.
    val currentEffectiveNodeGraph by rememberUpdatedState(effectiveNodeGraph)

    LaunchedEffect(renderView) {
        val view = renderView ?: return@LaunchedEffect
        view.glslErrors.collect { errors ->
            holder.nodeGraph.glslCompileErrorState.value =
                errors.firstOrNull()?.let { GlslCompileErrorUi(it.line, it.message) }
        }
    }
    LaunchedEffect(renderView, deviceProfile) {
        val view = renderView ?: return@LaunchedEffect
        view.setDeviceProfile(deviceProfile ?: DeviceCapabilityProfile.tier2Default())
    }
    LaunchedEffect(renderView, holder.selectedClipIdState.value) {
        renderView?.setSelectedClipId(holder.selectedClipIdState.value)
    }
    // Phase 5D: Node Studio edits flow into the same render graph; workspace swaps never reset it.
    LaunchedEffect(renderView, holder.timeline.demoState, effectiveNodeGraph) {
        val view = renderView ?: return@LaunchedEffect
        view.setProjectState(holder.timeline.demoState, effectiveNodeGraph)
    }
    // Phase 5D A/B viewer split: imperative forward, KinetixRecomp stays 0.
    LaunchedEffect(renderView, holder.viewerSplitEnabled, activeCompareNodeId, effectiveNodeGraph) {
        val view = renderView ?: return@LaunchedEffect
        view.setViewerSplit(
            compareNodeId = if (holder.viewerSplitEnabled) activeCompareNodeId else null,
            splitFraction = splitFractionState.floatValue,
        )
    }
    LaunchedEffect(renderView) {
        val view = renderView ?: return@LaunchedEffect
        snapshotFlow { currentActiveSourcePathProvider() }.distinctUntilChanged().collect { path ->
            view.setSourcePath(path)
        }
    }
    LaunchedEffect(renderView, onionSkinEnabled) {
        renderView?.setOnionSkinConfig(OnionSkinConfig(enabled = onionSkinEnabled))
    }
    LaunchedEffect(renderView) {
        val view = renderView ?: return@LaunchedEffect
        snapshotFlow {
            OverlaySourcePushState(
                compositeSelected =
                    holder.nodeGraph.selectedEffectsState.value == listOf("composite") ||
                        currentEffectiveNodeGraph.nodes.values.any { it.schemaId == "kinetix.composite" },
                hasOverlayClip = currentOverlayClipProvider() != null,
                overlaySourcePath = currentOverlaySourcePathProvider(),
            )
        }.distinctUntilChanged().collect { push ->
            view.setOverlaySourcePath(
                if (push.compositeSelected && push.hasOverlayClip) {
                    push.overlaySourcePath
                } else {
                    null
                },
            )
        }
    }
    LaunchedEffect(renderView) {
        val view = renderView ?: return@LaunchedEffect
        snapshotFlow {
            val pts = playheadUsState.longValue
            val overlayClipNode =
                currentOverlayClipProvider()?.let { uiClip ->
                    holder.timeline.demoState
                        .activeComposition()
                        .clips[uiClip.id]
                }
            val overlayPts =
                overlayClipNode?.let { ClipTimeRemapEvaluator.evaluateSourcePtsUs(it, pts) } ?: 0L
            PlaybackPushState(pts, overlayPts, holder.playback.isPlayingState.value)
        }.collect { state ->
            view.setPlaybackState(state.playheadUs, state.overlayPtsUs, state.playing)
        }
    }
}
