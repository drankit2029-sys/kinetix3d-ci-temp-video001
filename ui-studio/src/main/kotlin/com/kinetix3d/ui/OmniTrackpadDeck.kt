package com.kinetix3d.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.model.TransientMutationManager
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.platform.api.HapticsAndInputApiManager
import com.kinetix3d.render.ClipTransformMath
import com.kinetix3d.render.TransformCurveKeys
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioCapsuleSlider
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioTimecodeStyle
import kotlin.math.roundToInt

/** Full 6-mode OmniTrackpad deck. */
enum class OmniTrackpadMode { MOVE, PIVOT, ROTATE, SCALE, CAMERA, PEN }

/** Right-side 3rd-axis mapping per mode. */
data class OmniThirdAxis(
    val label: String,
    val propertyPath: String,
    val shortLabel: String = "",
)

/** Per-mode 3rd-axis mapping shown on the right of the mode strip. */
val OmniTrackpadThirdAxis: Map<OmniTrackpadMode, OmniThirdAxis> =
    mapOf(
        OmniTrackpadMode.MOVE to OmniThirdAxis("Z-Position", "transform.pos.z", "Pos Z"),
        OmniTrackpadMode.PIVOT to OmniThirdAxis("Z-Anchor", "transform.anchor.z", "Anc Z"),
        OmniTrackpadMode.ROTATE to OmniThirdAxis("Z-Roll°", "transform.rotation.z", "Rot"),
        OmniTrackpadMode.SCALE to OmniThirdAxis("Z-Scale", "transform.scale.z", "Zoom"),
        OmniTrackpadMode.CAMERA to OmniThirdAxis("Camera FOV/Dolly", "fov", "FOV"),
        OmniTrackpadMode.PEN to OmniThirdAxis("Vertex Feather", "vertex.feather", "Fth"),
    )

/** 3rd-axis mapping label for [mode]. */
fun thirdAxisLabel(mode: OmniTrackpadMode): String = OmniTrackpadThirdAxis.getValue(mode).label

/** Touch-target floors (StudioWindowLayout parity). */
object OmniTrackpadTouchTargets {
    /** Absolute floor. */
    val ABSOLUTE_FLOOR = 24.dp

    /** Primary target: COMPACT_PORTRAIT / MEDIUM_FOLDABLE / EXPANDED_DESKTOP. */
    val PRIMARY = 44.dp

    /** COMPACT_LANDSCAPE. */
    val COMPACT_LANDSCAPE = 32.dp

    /** VernierDrumRoller min touch target. */
    val DRUM_MIN = 48.dp

    /** PolygonPenOverlay action-pad min touch target. */
    val PEN_ACTION_PAD_MIN = 48.dp

    /** Draggable vertex / handle hit radius. */
    val VERTEX_HIT_RADIUS = 28.dp

    /** Graph Bezier handle hit radius. */
    val GRAPH_HANDLE_HIT_RADIUS = 28.dp
}

/**
 * Obsidian NLE OmniTrackpadDeck.
 *
 * - Full 6-mode [OmniTrackpadMode] [ObsidianSegmentedBar] strip, active cyan
 *   indicator, right 3rd-axis mapping per mode.
 * - Subtle [LocalKinetixColors.current.semanticWarn] `"0.1x VERNIER"` [ObsidianPillBadge] while 2-finger
 *   fine precision gear is active.
 * - Exposes imperative [onTransientOverridesChanged] (so `4C` pushes
 *   `TransientMutationManager.snapshot()` to `renderView?.setTransientOverrides`
 *   with **zero 120 Hz Compose recomposition**), [onAxisLockChanged], and
 *   [onTextInputOrModalActiveChange] (forwarded from [PrecisionValuePill]).
 */
@Composable
fun OmniTrackpadDeck(
    modifier: Modifier = Modifier,
    onTransientOverridesChanged: (TransientOverrideMap) -> Unit = {},
    onAxisLockChanged: (AxisLock) -> Unit = {},
    onTextInputOrModalActiveChange: (Boolean) -> Unit = {},
    canvasZoom: Float = 1f,
    targetId: String = "",
    hapticsAndInput: HapticsAndInputApiManager? = null,
    transientMutationManager: TransientMutationManager = remember { TransientMutationManager() },
    initialTransform: TransformBlock = TransformBlock(),
    onCommitOverrides: (TransientOverrideMap) -> Unit = {},
    playheadUsProvider: () -> Long = { 0L },
    stage3DNodeId: String? = null,
    cameraOrbitYaw: Float = 0f,
    cameraOrbitPitch: Float = 0f,
    cameraFov: Float = 60f,
    uniformScaleLock: Boolean = true,
    onToggleUniformScaleLock: () -> Unit = {},
    onModeChanged: (OmniTrackpadMode) -> Unit = {},
    hasActivePolygon: Boolean = false,
    /** Active polygon feather, seeded into PEN mode instead of resetting to 0. */
    initialPenFeather: Float = 0f,
    /** Aspect-fill scale for the Fill quick action (1 = identity). */
    fillScale: Float = 1f,
    onPenVertexNudge: (dxNorm: Float, dyNorm: Float, feather: Float, commit: Boolean) -> Unit = { _, _, _, _ -> },
    onOpenMask: () -> Unit = {},
    onToggleTransformKeyframe: (String, Float, Long) -> Unit = { _, _, _ -> },
    onSeekPlayhead: (Long) -> Unit = {},
    clipDurationUs: Long = 0L,
    onFlipH: (() -> Unit)? = null,
    onFlipV: (() -> Unit)? = null,
    onCycleEdge: (() -> Unit)? = null,
    /** Hoisted for warm-pane regression tests (first post-switch scroll must not drop). */
    scrollState: androidx.compose.foundation.ScrollState = rememberScrollState(),
    scrollTestTag: String = "omni_trackpad_scroll",
) {
    var mode by remember { mutableStateOf(OmniTrackpadMode.MOVE) }
    var twoFinger by remember { mutableStateOf(false) }
    var axisLock by remember { mutableStateOf(AxisLock.NONE) }

    val seedX: Float
    val seedY: Float
    val seedThirdAxis: Float
    val deltaScale: Float
    val xPropertyPath: String
    val yPropertyPath: String
    when (mode) {
        OmniTrackpadMode.MOVE -> {
            seedX = initialTransform.position.x
            seedY = initialTransform.position.y
            seedThirdAxis = initialTransform.position.z
            deltaScale = 1f / 400f
            xPropertyPath = "transform.pos.x"
            yPropertyPath = "transform.pos.y"
        }

        OmniTrackpadMode.PIVOT -> {
            seedX = initialTransform.anchor.x
            seedY = initialTransform.anchor.y
            seedThirdAxis = initialTransform.anchor.z
            deltaScale = 1f / 400f
            xPropertyPath = "transform.anchor.x"
            yPropertyPath = "transform.anchor.y"
        }

        OmniTrackpadMode.ROTATE -> {
            seedX = ClipTransformMath.extractRotationZDeg(initialTransform.rotation)
            seedY = 0f
            seedThirdAxis = ClipTransformMath.extractRotationZDeg(initialTransform.rotation)
            deltaScale = 0.5f
            xPropertyPath = ClipTransformMath.PROP_ROTATION_Z
            yPropertyPath = ""
        }

        OmniTrackpadMode.SCALE -> {
            seedX = initialTransform.scale.x
            seedY = initialTransform.scale.y
            seedThirdAxis = initialTransform.scale.z
            deltaScale = 1f / 400f
            xPropertyPath = "transform.scale.x"
            yPropertyPath = "transform.scale.y"
        }

        OmniTrackpadMode.CAMERA -> {
            seedX = cameraOrbitYaw
            seedY = cameraOrbitPitch
            seedThirdAxis = cameraFov
            deltaScale = 0.35f
            xPropertyPath = "orbitYaw"
            yPropertyPath = "orbitPitch"
        }

        OmniTrackpadMode.PEN -> {
            seedX = 0f
            seedY = 0f
            seedThirdAxis = initialPenFeather.coerceIn(0f, 0.12f)
            deltaScale = 1f / 400f
            xPropertyPath = "vertex.pos.x"
            yPropertyPath = "vertex.pos.y"
        }
    }

    // real 3rd-axis state (per-mode property), committed once on pointer up / pill commit;
    // keyed on (targetId, mode, initialTransform, cameraFov, initialPenFeather) so mode/clip
    // switches, camera changes and Undo re-seed cleanly
    var thirdAxisValue by remember(targetId, mode, initialTransform, cameraFov, initialPenFeather) {
        mutableFloatStateOf(seedThirdAxis)
    }

    val haptics = hapticsAndInput ?: rememberHapticsAndInputApiManager()
    val thirdAxis = OmniTrackpadThirdAxis.getValue(mode)
    val effectiveTargetId =
        if (mode ==
            OmniTrackpadMode.CAMERA
        ) {
            (stage3DNodeId ?: "")
        } else if (mode == OmniTrackpadMode.PEN) {
            ""
        } else {
            targetId
        }
    var penFeather by remember(targetId, hasActivePolygon, initialPenFeather) {
        mutableFloatStateOf(initialPenFeather.coerceIn(0f, 0.12f))
    }
    var liveX by remember(targetId, mode, seedX) { mutableFloatStateOf(seedX) }
    var liveY by remember(targetId, mode, seedY) { mutableFloatStateOf(seedY) }
    var penDragActive by remember(targetId, mode) { mutableStateOf(false) }
    var penAccDx by remember(targetId, mode) { mutableFloatStateOf(0f) }
    var penAccDy by remember(targetId, mode) { mutableFloatStateOf(0f) }
    val currentModeChanged by rememberUpdatedState(onModeChanged)
    LaunchedEffect(mode) { currentModeChanged(mode) }

    fun emitThirdAxisUpdate(
        value: Float,
        commit: Boolean,
    ) {
        var v = value
        if (mode == OmniTrackpadMode.CAMERA) v = v.coerceIn(15f, 120f)
        if (mode == OmniTrackpadMode.PEN) {
            penFeather = v.coerceIn(0f, 0.12f)
            onPenVertexNudge(0f, 0f, penFeather, commit)
            thirdAxisValue = penFeather
            return
        }
        thirdAxisValue = v
        if (effectiveTargetId.isNotEmpty()) {
            val key = OverrideKey(effectiveTargetId, thirdAxis.propertyPath)
            transientMutationManager.set(key, v)
            if (commit) {
                val committedMap = transientMutationManager.commit()
                onCommitOverrides(TransientOverrideMap.of(committedMap))
                onTransientOverridesChanged(TransientOverrideMap.EMPTY)
            } else {
                // emit 2-arg OverrideKey update imperatively (zero recomposition)
                onTransientOverridesChanged(transientMutationManager.snapshot())
            }
        }
    }

    val windowHeightPx = LocalWindowInfo.current.containerSize.height
    val isCompactHeight =
        with(LocalDensity.current) {
            (if (windowHeightPx > 0) windowHeightPx.toDp() else LocalConfiguration.current.screenHeightDp.dp) < 640.dp
        }
    var opacityValue by remember(targetId, initialTransform) { mutableFloatStateOf(initialTransform.opacity) }
    val currentPlayheadProvider by rememberUpdatedState(playheadUsProvider)
    val currentInitialTransform by rememberUpdatedState(initialTransform)
    val currentTargetId by rememberUpdatedState(targetId)
    val currentCameraYaw by rememberUpdatedState(cameraOrbitYaw)
    val currentCameraPitch by rememberUpdatedState(cameraOrbitPitch)
    val currentCameraFov by rememberUpdatedState(cameraFov)

    fun seedProviderForPad(): Pair<Float, Float> {
        if (mode == OmniTrackpadMode.CAMERA) return currentCameraYaw to currentCameraPitch
        if (mode == OmniTrackpadMode.PEN) return seedX to seedY
        val resolved =
            ClipTransformMath.resolveTransform(
                currentInitialTransform,
                TransientOverrideMap.EMPTY,
                currentTargetId,
                currentPlayheadProvider(),
            )
        return when (mode) {
            OmniTrackpadMode.MOVE -> resolved.posX to resolved.posY
            OmniTrackpadMode.PIVOT -> resolved.anchorX to resolved.anchorY
            OmniTrackpadMode.ROTATE -> resolved.rotationZDeg to 0f
            OmniTrackpadMode.SCALE -> resolved.scaleX to resolved.scaleY
            else -> seedX to seedY
        }
    }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .background(LocalKinetixColors.current.surfaceControl, RoundedCornerShape(StudioShapeTokens.radiusMd))
                .verticalScroll(scrollState)
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .testTag(scrollTestTag),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // Row1: OMNI title + keyframe strip + lock + vernier badge (horizontally scrollable)
        TrackpadKeyframeStripLeaf(
            initialTransform = initialTransform,
            playheadUsProvider = playheadUsProvider,
            onSeek = onSeekPlayhead,
            onToggleKeyframe = onToggleTransformKeyframe,
            mode = mode,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "OMNI",
                color = LocalKinetixColors.current.inkPrimary,
                fontWeight = FontWeight.SemiBold,
                style = studioTimecodeStyle().copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                softWrap = false,
            )
            if (mode == OmniTrackpadMode.SCALE) {
                Box(
                    Modifier
                        .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                        .clickable(role = Role.Button) {
                            onToggleUniformScaleLock()
                        }.padding(horizontal = 8.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (uniformScaleLock) "Lock" else "Free",
                        color = LocalKinetixColors.current.inkPrimary,
                        maxLines = 1,
                        softWrap = false,
                        fontSize = 11.sp,
                    )
                }
            }
            if (twoFinger) {
                ObsidianPillBadge(text = "0.1x VERNIER", statusColor = LocalKinetixColors.current.semanticWarn)
            }
        }

        // Row2: full-width 6-mode bar
        ObsidianSegmentedBar(
            items =
                OmniTrackpadMode.entries.map { m ->
                    when (m) {
                        OmniTrackpadMode.MOVE -> "MOVE"
                        OmniTrackpadMode.PIVOT -> "PIVOT"
                        OmniTrackpadMode.ROTATE -> "ROT"
                        OmniTrackpadMode.SCALE -> "SCALE"
                        OmniTrackpadMode.CAMERA -> "CAM"
                        OmniTrackpadMode.PEN -> "PEN"
                    }
                },
            selectedIndex = mode.ordinal,
            onSelect = { idx -> mode = OmniTrackpadMode.entries[idx] },
            modifier = Modifier.fillMaxWidth(),
            minTouchTarget = OmniTrackpadTouchTargets.PRIMARY,
        )

        if (mode == OmniTrackpadMode.CAMERA && stage3DNodeId == null) {
            Text(
                text = "Add a 3D Stage node to control camera",
                color = LocalKinetixColors.current.inkSecondary,
                maxLines = 1,
                softWrap = false,
                fontSize = 11.sp,
            )
        }
        if (mode == OmniTrackpadMode.PEN && !hasActivePolygon) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Open Mask to nudge pen vertices",
                    color = LocalKinetixColors.current.inkSecondary,
                    maxLines = 1,
                    softWrap = false,
                    fontSize = 11.sp,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    Modifier
                        .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                        .clickable(role = Role.Button) {
                            onOpenMask()
                        }.padding(horizontal = 8.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Open Mask",
                        color = LocalKinetixColors.current.accentPrimary,
                        maxLines = 1,
                        softWrap = false,
                        fontSize = 11.sp,
                    )
                }
            }
        }

        // Row3: planar pad (>=88dp)
        Box(
            modifier = Modifier.fillMaxWidth().height(if (isCompactHeight) 92.dp else 112.dp),
            contentAlignment = Alignment.Center,
        ) {
            OmniPlanarPad(
                x = seedX,
                y = seedY,
                modifier = Modifier.fillMaxSize(),
                targetId = effectiveTargetId,
                xPropertyPath = xPropertyPath,
                yPropertyPath = yPropertyPath,
                canvasZoom = canvasZoom,
                transientMutationManager = transientMutationManager,
                hapticsAndInput = haptics,
                onTransientOverridesChanged = onTransientOverridesChanged,
                onAxisLockChanged = { lock ->
                    axisLock = lock
                    onAxisLockChanged(lock)
                },
                onTwoFingerGearChanged = { twoFinger = it },
                onCommit = { committedMap ->
                    if (mode == OmniTrackpadMode.PEN) {
                        // pen commit handled via onPenVertexNudge in onDelta path
                    } else if (committedMap.isNotEmpty()) {
                        onCommitOverrides(TransientOverrideMap.of(committedMap))
                        onTransientOverridesChanged(TransientOverrideMap.EMPTY)
                    }
                },
                deltaScale = deltaScale,
                uniformScaleLock = uniformScaleLock && mode == OmniTrackpadMode.SCALE,
                onLiveReadout = { xv, yv ->
                    liveX = xv
                    liveY = yv
                },
                seedProvider = { seedProviderForPad() },
                onDelta = { dx, dy, _ ->
                    if (mode == OmniTrackpadMode.PEN && hasActivePolygon) {
                        penDragActive = true
                        penAccDx += dx
                        penAccDy += dy
                        onPenVertexNudge(penAccDx, penAccDy, penFeather, false)
                    }
                },
                onGestureEnd = {
                    if (mode == OmniTrackpadMode.PEN && hasActivePolygon && penDragActive) {
                        onPenVertexNudge(penAccDx, penAccDy, penFeather, true)
                        penDragActive = false
                        penAccDx = 0f
                        penAccDy = 0f
                    }
                },
            )
        }

        // Row4: drum + compact pill
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            VernierDrumRoller(
                value = thirdAxisValue,
                onValueChange = { emitThirdAxisUpdate(it, commit = false) },
                onCommit = { emitThirdAxisUpdate(it, commit = true) },
                label = thirdAxis.label,
                step = if (mode == OmniTrackpadMode.CAMERA) 0.25f else 1f,
                modifier = Modifier.weight(1f).height(48.dp),
                hapticsAndInput = haptics,
                valueProvider = {
                    when (mode) {
                        OmniTrackpadMode.CAMERA -> {
                            currentCameraFov
                        }

                        OmniTrackpadMode.ROTATE -> {
                            ClipTransformMath
                                .resolveTransform(
                                    currentInitialTransform,
                                    TransientOverrideMap.EMPTY,
                                    currentTargetId,
                                    currentPlayheadProvider(),
                                ).rotationZDeg
                        }

                        OmniTrackpadMode.PEN -> {
                            penFeather
                        }

                        else -> {
                            thirdAxisValue
                        }
                    }
                },
            )
            PrecisionValuePill(
                label = thirdAxis.shortLabel.ifBlank { thirdAxis.label },
                valueText = "%.2f".format(thirdAxisValue),
                onCommit = { text ->
                    var parsed = text.toFloatOrNull()
                    if (mode == OmniTrackpadMode.CAMERA && parsed != null) parsed = parsed.coerceIn(15f, 120f)
                    parsed?.let { emitThirdAxisUpdate(it, commit = true) }
                },
                onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
                compactStacked = true,
                modifier = Modifier.widthIn(min = 68.dp, max = 76.dp),
            )
        }

        // Row5: opacity
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            var sliderPos by remember(targetId, initialTransform.opacity) { mutableFloatStateOf(opacityValue) }
            LaunchedEffect(opacityValue) { sliderPos = opacityValue }
            StudioCapsuleSlider(
                label = "Opacity",
                value = sliderPos,
                valueRange = 0f..1f,
                formattedValue = "${(sliderPos * 100).roundToInt()}%",
                onValueChange = { v ->
                    sliderPos = v
                    opacityValue = v
                    if (targetId.isNotEmpty() && mode != OmniTrackpadMode.CAMERA && mode != OmniTrackpadMode.PEN) {
                        transientMutationManager.set(OverrideKey(targetId, ClipTransformMath.PROP_OPACITY), v)
                        onTransientOverridesChanged(transientMutationManager.snapshot())
                    }
                },
                onValueChangeFinished = {
                    if (targetId.isNotEmpty() && mode != OmniTrackpadMode.CAMERA && mode != OmniTrackpadMode.PEN) {
                        val committed = transientMutationManager.commit()
                        if (committed.isNotEmpty()) {
                            onCommitOverrides(TransientOverrideMap.of(committed))
                            onTransientOverridesChanged(TransientOverrideMap.EMPTY)
                        }
                    }
                },
                modifier = Modifier.weight(1f),
            )
            PrecisionValuePill(
                label = "Op",
                valueText = "${(opacityValue * 100).toInt()}%",
                onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
                onCommit = { text ->
                    val v =
                        text
                            .removeSuffix("%")
                            .toFloatOrNull()
                            ?.div(100f)
                            ?.coerceIn(0f, 1f)
                    if (v != null && targetId.isNotEmpty() && mode != OmniTrackpadMode.CAMERA &&
                        mode != OmniTrackpadMode.PEN
                    ) {
                        opacityValue = v
                        sliderPos = v
                        transientMutationManager.set(OverrideKey(targetId, ClipTransformMath.PROP_OPACITY), v)
                        val committed = transientMutationManager.commit()
                        onCommitOverrides(TransientOverrideMap.of(committed))
                        onTransientOverridesChanged(TransientOverrideMap.EMPTY)
                    }
                },
            )
            // inline opacity keyframe toggle
            KeyframeToggleButton(
                initialTransform = initialTransform,
                channelKey = TransformCurveKeys.OPACITY,
                playheadUsProvider = playheadUsProvider,
                onToggle = onToggleTransformKeyframe,
            )
        }

        // Row6: quick actions
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            QuickActionPill("Reset") {
                // handled by caller via onCommit identity
                if (targetId.isNotEmpty()) {
                    val identity =
                        TransientOverrideMap.of(
                            mapOf(
                                OverrideKey(targetId, ClipTransformMath.PROP_POS_X) to 0f,
                                OverrideKey(targetId, ClipTransformMath.PROP_POS_Y) to 0f,
                                OverrideKey(targetId, ClipTransformMath.PROP_SCALE_X) to 1f,
                                OverrideKey(targetId, ClipTransformMath.PROP_SCALE_Y) to 1f,
                                OverrideKey(targetId, ClipTransformMath.PROP_ROTATION_Z) to 0f,
                                OverrideKey(targetId, ClipTransformMath.PROP_ANCHOR_X) to 0f,
                                OverrideKey(targetId, ClipTransformMath.PROP_ANCHOR_Y) to 0f,
                                OverrideKey(targetId, ClipTransformMath.PROP_OPACITY) to 1f,
                            ),
                        )
                    onCommitOverrides(identity)
                }
            }
            QuickActionPill("Fit") {
                if (targetId.isNotEmpty()) {
                    onCommitOverrides(
                        TransientOverrideMap.of(
                            mapOf(
                                OverrideKey(targetId, ClipTransformMath.PROP_SCALE_X) to 1f,
                                OverrideKey(targetId, ClipTransformMath.PROP_SCALE_Y) to 1f,
                                OverrideKey(targetId, ClipTransformMath.PROP_POS_X) to 0f,
                                OverrideKey(targetId, ClipTransformMath.PROP_POS_Y) to 0f,
                            ),
                        ),
                    )
                }
            }
            QuickActionPill("Fill") {
                if (targetId.isNotEmpty()) {
                    val targetFill = fillScale.takeIf { it.isFinite() && it > 0f } ?: 1f
                    onCommitOverrides(
                        TransientOverrideMap.of(
                            mapOf(
                                OverrideKey(targetId, ClipTransformMath.PROP_SCALE_X) to targetFill,
                                OverrideKey(targetId, ClipTransformMath.PROP_SCALE_Y) to targetFill,
                                OverrideKey(targetId, ClipTransformMath.PROP_POS_X) to 0f,
                                OverrideKey(targetId, ClipTransformMath.PROP_POS_Y) to 0f,
                            ),
                        ),
                    )
                }
            }
            QuickActionPill("Flip H") { onFlipH?.invoke() }
            QuickActionPill("Flip V") { onFlipV?.invoke() }
            QuickActionPill("Edge: ${initialTransform.edgeMode.name}") { onCycleEdge?.invoke() }
        }

        // Row7: axis readouts
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ThirdAxisChip(label = thirdAxis.label)
            PrecisionValuePill(
                label = "X",
                valueText = "%.2f".format(liveX),
                enabled = effectiveTargetId.isNotEmpty() && xPropertyPath.isNotEmpty(),
                onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
                onCommit = { text ->
                    val v = text.toFloatOrNull()
                    if (v != null && v.isFinite() && effectiveTargetId.isNotEmpty() && xPropertyPath.isNotEmpty()) {
                        transientMutationManager.set(OverrideKey(effectiveTargetId, xPropertyPath), v)
                        val committed = transientMutationManager.commit()
                        onCommitOverrides(TransientOverrideMap.of(committed))
                        onTransientOverridesChanged(TransientOverrideMap.EMPTY)
                    }
                },
            )
            PrecisionValuePill(
                label = "Y",
                valueText = "%.2f".format(liveY),
                enabled = effectiveTargetId.isNotEmpty() && yPropertyPath.isNotEmpty(),
                onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
                onCommit = { text ->
                    val v = text.toFloatOrNull()
                    if (v != null && v.isFinite() && effectiveTargetId.isNotEmpty() && yPropertyPath.isNotEmpty()) {
                        transientMutationManager.set(OverrideKey(effectiveTargetId, yPropertyPath), v)
                        val committed = transientMutationManager.commit()
                        onCommitOverrides(TransientOverrideMap.of(committed))
                        onTransientOverridesChanged(TransientOverrideMap.EMPTY)
                    }
                },
            )
            PrecisionValuePill(
                label = "Z",
                valueText = "%.2f".format(thirdAxisValue),
                enabled = effectiveTargetId.isNotEmpty() || (mode == OmniTrackpadMode.PEN && hasActivePolygon),
                onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
                onCommit = { text ->
                    val v = text.toFloatOrNull()
                    if (v != null && v.isFinite()) emitThirdAxisUpdate(v, commit = true)
                },
            )
        }
        Spacer(Modifier.height(2.dp))
    }
}

@Composable
private fun QuickActionPill(
    text: String,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
            .clickable(role = Role.Button) {
                onClick()
            }.padding(horizontal = 8.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = LocalKinetixColors.current.inkPrimary,
            maxLines = 1,
            softWrap = false,
            fontSize = 11.sp,
        )
    }
}

@Composable
private fun KeyframeToggleButton(
    initialTransform: TransformBlock,
    channelKey: String,
    playheadUsProvider: () -> Long,
    onToggle: (String, Float, Long) -> Unit,
) {
    // Leaf isolation is handled by caller strip; this button reads provider only on click via onToggle params computed in caller? Here we need value at click: use provider inside click (non-composition).
    Box(
        Modifier
            .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
            .clickable(role = Role.Button) {
                val resolved =
                    ClipTransformMath.resolveTransform(
                        initialTransform,
                        TransientOverrideMap.EMPTY,
                        "",
                        playheadUsProvider(),
                    )
                val v =
                    when (channelKey) {
                        TransformCurveKeys.POS_X -> resolved.posX
                        TransformCurveKeys.POS_Y -> resolved.posY
                        TransformCurveKeys.SCALE_X -> resolved.scaleX
                        TransformCurveKeys.SCALE_Y -> resolved.scaleY
                        TransformCurveKeys.ROTATION_DEG -> resolved.rotationZDeg
                        TransformCurveKeys.ANCHOR_X -> resolved.anchorX
                        TransformCurveKeys.ANCHOR_Y -> resolved.anchorY
                        else -> resolved.opacity
                    }
                onToggle(channelKey, v, playheadUsProvider())
            }.semantics(mergeDescendants = true) { contentDescription = "Toggle keyframe for $channelKey" }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = StudioIcons.KeyframeDiamond,
            contentDescription = null,
            tint = LocalKinetixColors.current.accentPrimary,
            modifier = Modifier.size(12.dp),
        )
    }
}

@Composable
private fun TrackpadKeyframeStripLeaf(
    initialTransform: TransformBlock,
    playheadUsProvider: () -> Long,
    onSeek: (Long) -> Unit,
    onToggleKeyframe: (String, Float, Long) -> Unit,
    mode: OmniTrackpadMode = OmniTrackpadMode.MOVE,
) {
    val channelKey: String? =
        when (mode) {
            OmniTrackpadMode.MOVE -> TransformCurveKeys.POS_X
            OmniTrackpadMode.PIVOT -> TransformCurveKeys.ANCHOR_X
            OmniTrackpadMode.ROTATE -> TransformCurveKeys.ROTATION_DEG
            OmniTrackpadMode.SCALE -> TransformCurveKeys.SCALE_X
            OmniTrackpadMode.CAMERA, OmniTrackpadMode.PEN -> null
        }

    fun resolvedChannel(
        resolved: com.kinetix3d.render.ResolvedClipTransform,
        key: String,
    ): Float =
        when (key) {
            TransformCurveKeys.ANCHOR_X -> resolved.anchorX
            TransformCurveKeys.ROTATION_DEG -> resolved.rotationZDeg
            TransformCurveKeys.SCALE_X -> resolved.scaleX
            else -> resolved.posX
        }
    val provider by rememberUpdatedState(playheadUsProvider)
    val derived by remember(initialTransform, channelKey) {
        derivedStateOf {
            // CAMERA/PEN have no transform channel: never fall back to POS_X.
            val key = channelKey ?: return@derivedStateOf Triple(-1, null, null)
            val t = provider()
            val c = initialTransform.curves[key]
            val near = if (c != null && !c.isEmpty) GraphEditorMath.hasKeyframeNear(c, t) else -1
            val prev = if (c != null && !c.isEmpty) GraphEditorMath.prevKeyframeTimeUs(c, t) else null
            val next = if (c != null && !c.isEmpty) GraphEditorMath.nextKeyframeTimeUs(c, t) else null
            Triple(near, prev, next)
        }
    }
    val (nearIdx, prevUs, nextUs) = derived
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier
                .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                .clickable(
                    role = Role.Button,
                    enabled =
                        prevUs != null,
                ) { prevUs?.let(onSeek) }
                .clearAndSetSemantics {
                    role = Role.Button
                    contentDescription = "Previous keyframe"
                }.padding(horizontal = 8.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) { Text(text = "<", color = LocalKinetixColors.current.inkPrimary, maxLines = 1, softWrap = false) }
        Box(
            Modifier
                .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                .testTag("trackpad_strip_keyframe")
                .clickable(role = Role.Button, enabled = channelKey != null) {
                    val key = channelKey ?: return@clickable
                    val t = provider()
                    val resolved =
                        ClipTransformMath.resolveTransform(
                            initialTransform,
                            TransientOverrideMap.EMPTY,
                            "",
                            t,
                        )
                    onToggleKeyframe(key, resolvedChannel(resolved, key), t)
                }.semantics(mergeDescendants = true) {
                    contentDescription = if (nearIdx >= 0) "Remove keyframe" else "Add keyframe"
                    stateDescription = if (nearIdx >= 0) "On keyframe" else "No keyframe"
                }.padding(horizontal = 8.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = StudioIcons.KeyframeDiamond,
                contentDescription = null,
                tint =
                    if (channelKey == null) {
                        LocalKinetixColors.current.inkMuted
                    } else if (nearIdx >= 0) {
                        LocalKinetixColors.current.accentPrimary
                    } else {
                        LocalKinetixColors.current.inkSecondary
                    },
            )
        }
        Box(
            Modifier
                .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                .clickable(
                    role = Role.Button,
                    enabled =
                        nextUs != null,
                ) { nextUs?.let(onSeek) }
                .clearAndSetSemantics {
                    role = Role.Button
                    contentDescription = "Next keyframe"
                }.padding(horizontal = 8.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) { Text(text = ">", color = LocalKinetixColors.current.inkPrimary, maxLines = 1, softWrap = false) }
    }
}

@Composable
private fun ThirdAxisChip(label: String) {
    Box(
        modifier =
            Modifier
                .defaultMinSize(
                    minWidth = 44.dp,
                    minHeight = 44.dp,
                ).background(LocalKinetixColors.current.surfaceElevated, RoundedCornerShape(StudioShapeTokens.radiusSm))
                .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color =
                if (axisIsCyan(
                        label,
                    )
                ) {
                    LocalKinetixColors.current.accentPrimary
                } else {
                    LocalKinetixColors.current.inkSecondary
                },
            style = studioTimecodeStyle().copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
        )
    }
}

private fun axisIsCyan(label: String): Boolean = label.isNotEmpty()
