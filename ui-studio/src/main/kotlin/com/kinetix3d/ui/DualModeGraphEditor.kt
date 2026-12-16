package com.kinetix3d.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kinetix3d.evaluator.SpringConfig
import com.kinetix3d.model.Easing
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.platform.api.HapticsAndInputApiManager
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioTimecodeStyle
import kotlin.math.abs

/** Toggleable graph mode. */
enum class GraphEditorMode { VALUE, VELOCITY }

/** One-tap easing presets. */
data class EasingPreset(
    val label: String,
    val easing: Easing,
)

val GRAPH_EASING_PRESETS =
    listOf(
        EasingPreset("Linear", Easing.Linear),
        EasingPreset("Ease In/Out", Easing.CubicBezier(0.42f, 0f, 0.58f, 1f)),
        EasingPreset("Snap Out", Easing.CubicBezier(0.19f, 1f, 0.22f, 1f)),
        EasingPreset("Overshoot", Easing.CubicBezier(0.34f, 1.56f, 0.64f, 1f)),
        EasingPreset("Hold", Easing.Hold),
        EasingPreset("Spring", Easing.Spring(stiffness = 170f, damping = 26f)),
    )

/**
 * Toggleable Obsidian **Dual-Mode Graph Editor**.
 *
 * - [ObsidianSegmentedBar] header [GraphEditorMode.VALUE] vs
 *   [GraphEditorMode.VELOCITY].
 * - **Self-contained velocity sampling** via [GraphEditorMath.sampleValueCurve]
 *   / [GraphEditorMath.sampleVelocityCurve] (central finite difference, exact
 *   `0f` on [Easing.Hold], one-sided at boundaries).
 * - Interactive [Canvas]: keyframe diamonds + incoming/outgoing Bezier handles
 *   **>= 28.dp** hit radius, `x1,x2 in [0f,1f]`, unconstrained `y1,y2`
 *   (overshoot), snapping to `0.0/0.5/1.0` with `haptics.clickKeyframeSnap()`.
 * - Tabular monospace (`tnum`) axis labels.
 * - One-tap easing preset chips: `Linear`, `Ease In/Out`, `Snap Out`,
 *   `Overshoot`, `Hold`, `Spring`.
 * - Interactive **[AnalyticalSpringSolver] XY Pad** when [Easing.Spring] active
 *   (X -> stiffness `50..1200`, Y -> dampingRatio ζ `0.1..1.5`, live
 *   closed-form decay curve + `settleSeconds` readout).
 */
@Composable
fun DualModeGraphEditor(
    modifier: Modifier = Modifier,
    mode: GraphEditorMode = GraphEditorMode.VALUE,
    onModeChange: (GraphEditorMode) -> Unit = {},
    curve: KeyframeCurve<Float> =
        KeyframeCurve(
            listOf(
                Keyframe(0L, 0f, Easing.Linear),
                Keyframe(1_000_000L, 1f, Easing.Linear),
            ),
        ),
    onCurveChanged: (KeyframeCurve<Float>) -> Unit = {},
    onCurveCommit: (KeyframeCurve<Float>, String) -> Unit = { _, _ -> },
    easing: Easing = Easing.Linear,
    onEasingChanged: (Easing) -> Unit = {},
    onEasingCommit: (Easing) -> Unit = onEasingChanged,
    hapticsAndInput: HapticsAndInputApiManager? = null,
    paramOptions: List<CurveParamTarget> = emptyList(),
    selectedParam: CurveParamTarget? = null,
    onSelectParam: (CurveParamTarget) -> Unit = {},
    keyframedOnly: Boolean = false,
    onToggleKeyframedOnly: (() -> Unit)? = null,
    canMutateKeyframes: Boolean = !(mode == GraphEditorMode.VALUE && keyframedOnly && paramOptions.isEmpty()),
    // TASK-009A §2.3: curve clipboard hooks.
    onCopyCurve: (() -> Unit)? = null,
    onPasteCurve: (() -> Unit)? = null,
    canCopyCurve: Boolean = true,
    canPasteCurve: Boolean = false,
    onResetSpeedToConstant: (() -> Unit)? = null,
    emptyMessage: String? = null,
    playheadUsProvider: () -> Long = { 0L },
    clipDurationUs: Long = 1_000_000L,
    valueBounds: CurveValueBounds = CurveValueBounds(-1f, 1f),
    selectedKeyIndex: Int = 0,
    selectedSegmentIndex: Int = 0,
    onSelectKey: (Int) -> Unit = {},
    onSelectSegment: (Int) -> Unit = {},
    onSegmentEasingCommit: (Int, Easing) -> Unit = { _, _ -> },
    onApplyEasingToAll: (Easing) -> Unit = {},
    onScrubPlayhead: (Long) -> Unit = {},
    onSeekPlayhead: (Long) -> Unit = {},
) {
    var localMode by remember(mode) { mutableStateOf(mode) }
    val currentMode = localMode
    val effectiveCanMutate =
        canMutateKeyframes &&
            !(currentMode == GraphEditorMode.VALUE && keyframedOnly && paramOptions.isEmpty())
    val isSpeedChannel = currentMode == GraphEditorMode.VELOCITY || selectedParam?.kind == CurveTargetKind.SPEED_CHANNEL
    val haptics = hapticsAndInput ?: rememberHapticsAndInputApiManager()
    val density = LocalDensity.current.density
    val handleHitRadiusPx = GraphEditorMath.bezierHandleHitRadiusPx(density)
    val isCompactLandscape =
        LocalWindowInfo.current.containerSize.height.let { h ->
            with(LocalDensity.current) {
                (if (h > 0) h.toDp() else LocalConfiguration.current.screenHeightDp.dp) < 500.dp
            }
        }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val compactHeight = maxHeight < 360.dp || isCompactLandscape
        // Ultra-short panes (e.g. a bottom-edge curve pane below a 48 dp BSP header
        // on a 490 dp landscape screen) must spend every dp on content: any chrome
        // above the keyframe nav row pushes its touch bounds under the nav bar.
        val veryCompactHeight = maxHeight < 160.dp
        val rulerHeight = if (isCompactLandscape) 32.dp else 44.dp
        val canvasHeight = if (compactHeight) 80.dp else 140.dp
        val rootPadding =
            when {
                veryCompactHeight -> 0.dp
                compactHeight -> 6.dp
                else -> 12.dp
            }
        // D-18 filter + parameter strip. Hoisted above the canvas in short panes so
        // the chip row never clips against the pane's bottom edge / gesture inset.
        val paramStrip: @Composable () -> Unit = {
            if (currentMode == GraphEditorMode.VALUE && (paramOptions.isNotEmpty() || keyframedOnly)) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onToggleKeyframedOnly != null) {
                        EasingChip(
                            label = if (keyframedOnly) "Keyframed Only" else "All Keyframes",
                            selected = keyframedOnly,
                            onClick = onToggleKeyframedOnly,
                            modifier =
                                Modifier.semantics {
                                    testTag = "curve_keyframed_filter_chip"
                                    text = AnnotatedString(if (keyframedOnly) "Keyframed Only" else "All Keyframes")
                                    contentDescription = if (keyframedOnly) "Keyframed Only" else "All Keyframes"
                                    selected = keyframedOnly
                                },
                        )
                    }
                    paramOptions.forEach { target ->
                        EasingChip(
                            label = CurveGraphBinding.formatParamChipLabel(target),
                            selected =
                                selectedParam != null &&
                                    selectedParam.kind == target.kind &&
                                    selectedParam.nodeId == target.nodeId &&
                                    selectedParam.paramKey == target.paramKey,
                            onClick = { onSelectParam(target) },
                        )
                    }
                }
            }
        }
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(
                        LocalKinetixColors.current.surfaceChrome,
                        RoundedCornerShape(StudioShapeTokens.radiusMd),
                    ).verticalScroll(rememberScrollState())
                    .padding(rootPadding),
            verticalArrangement = Arrangement.spacedBy(if (veryCompactHeight) 0.dp else 4.dp),
        ) {
            // TASK-009A §2.3: responsive header so VALUE | VELOCITY + Copy/Paste never
            // clip on narrow side panels (251 dp foldable inner, 296 dp landscape drawer).
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val segmented: @Composable (Modifier) -> Unit = { barModifier ->
                    ObsidianSegmentedBar(
                        items = listOf("VALUE", "VELOCITY"),
                        selectedIndex = if (currentMode == GraphEditorMode.VALUE) 0 else 1,
                        onSelect = { idx ->
                            val m = if (idx == 0) GraphEditorMode.VALUE else GraphEditorMode.VELOCITY
                            localMode = m
                            onModeChange(m)
                        },
                        minTouchTarget = 44.dp,
                        modifier = barModifier,
                    )
                }
                if (maxWidth >= 300.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        segmented(Modifier.weight(1f))
                        if (onCopyCurve != null) {
                            TextButton(
                                onClick = onCopyCurve,
                                enabled = canCopyCurve,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                modifier = Modifier.defaultMinSize(minWidth = 44.dp, minHeight = 44.dp),
                            ) {
                                Text("Copy", maxLines = 1, softWrap = false)
                            }
                        }
                        if (onPasteCurve != null) {
                            TextButton(
                                onClick = onPasteCurve,
                                enabled = canPasteCurve,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                modifier = Modifier.defaultMinSize(minWidth = 44.dp, minHeight = 44.dp),
                            ) {
                                Text("Paste", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        segmented(Modifier.fillMaxWidth())
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (onCopyCurve != null) {
                                TextButton(
                                    onClick = onCopyCurve,
                                    enabled = canCopyCurve,
                                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 44.dp),
                                ) {
                                    Text("Copy", maxLines = 1, softWrap = false)
                                }
                            }
                            if (onPasteCurve != null) {
                                TextButton(
                                    onClick = onPasteCurve,
                                    enabled = canPasteCurve,
                                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 44.dp),
                                ) {
                                    Text("Paste", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }
            }

            if (compactHeight) paramStrip()

            // Keyframe nav bar (leaf derivedStateOf isolation)
            GraphKeyframeNavLeaf(
                curve = curve,
                playheadUsProvider = playheadUsProvider,
                clipDurationUs = clipDurationUs,
                onSeekPlayhead = onSeekPlayhead,
                onCurveCommit = onCurveCommit,
                onCurveChanged = onCurveChanged,
                canMutateKeyframes = effectiveCanMutate,
            )

            // Dedicated scrubbable time ruler (44dp primary / 32dp compact landscape)
            GraphTimeRuler(
                curve = curve,
                clipDurationUs = clipDurationUs,
                rulerHeight = rulerHeight,
                playheadUsProvider = playheadUsProvider,
                onScrubPlayhead = onScrubPlayhead,
            )

            // canvas + axis labels
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(canvasHeight)
                        .semantics { contentDescription = "curve_graph_canvas" }
                        .background(LocalKinetixColors.current.canvas, RoundedCornerShape(StudioShapeTokens.radiusSm)),
            ) {
                GraphCanvas(
                    modifier = Modifier.matchParentSize().testTag("curve_graph_canvas"),
                    curve = curve,
                    mode = currentMode,
                    easing = easing,
                    handleHitRadiusPx = handleHitRadiusPx,
                    haptics = haptics,
                    onCurveChanged = onCurveChanged,
                    onCurveCommit = onCurveCommit,
                    playheadUsProvider = playheadUsProvider,
                    clipDurationUs = clipDurationUs,
                    valueBounds = valueBounds,
                    selectedKeyIndex = selectedKeyIndex,
                    selectedSegmentIndex = selectedSegmentIndex,
                    onSelectKey = onSelectKey,
                    onSelectSegment = onSelectSegment,
                    canMutateKeyframes = effectiveCanMutate,
                )
                // tabular monospace axis labels
                Text(
                    text = "t (s)",
                    color = LocalKinetixColors.current.inkSecondary,
                    style = studioTimecodeStyle(),
                    modifier = Modifier.align(Alignment.BottomStart).padding(4.dp),
                )
                Text(
                    text = if (isSpeedChannel) "speed ×" else "value",
                    color = LocalKinetixColors.current.inkSecondary,
                    style = studioTimecodeStyle(),
                    modifier = Modifier.align(Alignment.TopStart).padding(4.dp),
                )
            }

            // parameter selector strip (VALUE mode): choose which real
            // ParamChannel curve this editor binds to.
            if (!compactHeight) paramStrip()

            if (!emptyMessage.isNullOrBlank()) {
                Text(
                    text = emptyMessage,
                    color = LocalKinetixColors.current.inkSecondary,
                    style = studioTimecodeStyle(),
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            // one-tap easing preset chips (horizontally scrollable on compact phones)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GRAPH_EASING_PRESETS.forEach { preset ->
                    EasingChip(
                        label = preset.label,
                        // exact Easing value equality (only active preset highlights)
                        selected = easing == preset.easing,
                        onClick = {
                            onEasingChanged(preset.easing)
                            onSegmentEasingCommit(selectedSegmentIndex, preset.easing)
                        },
                        enabled = effectiveCanMutate,
                    )
                }
                EasingChip(
                    label = "Apply All",
                    selected = false,
                    onClick = { onApplyEasingToAll(easing) },
                    enabled = effectiveCanMutate,
                )
                if (isSpeedChannel && onResetSpeedToConstant != null) {
                    TextButton(
                        onClick = onResetSpeedToConstant,
                        modifier = Modifier.defaultMinSize(minWidth = 44.dp, minHeight = 44.dp),
                    ) {
                        Text(
                            "Reset 1x",
                            color = LocalKinetixColors.current.accentPrimary,
                            style = studioTimecodeStyle(),
                            maxLines = 1,
                        )
                    }
                }
            }

            // interactive AnalyticalSpringSolver XY pad when Spring active
            if (easing is Easing.Spring) {
                SpringXyPad(
                    easing = easing,
                    onSpringChanged = { onEasingChanged(it) },
                    onSpringCommit = { seg -> onSegmentEasingCommit(selectedSegmentIndex, seg) },
                    haptics = haptics,
                    enabled = effectiveCanMutate,
                )
            }
        }
    }
}

@Composable
private fun GraphKeyframeNavLeaf(
    curve: KeyframeCurve<Float>,
    playheadUsProvider: () -> Long,
    clipDurationUs: Long,
    onSeekPlayhead: (Long) -> Unit,
    onCurveCommit: (KeyframeCurve<Float>, String) -> Unit,
    onCurveChanged: (KeyframeCurve<Float>) -> Unit,
    canMutateKeyframes: Boolean = true,
) {
    val provider by rememberUpdatedState(playheadUsProvider)
    val nearKeyIdxState = remember(curve) { derivedStateOf { GraphEditorMath.hasKeyframeNear(curve, provider()) } }
    val canPrevState =
        remember(curve) { derivedStateOf { GraphEditorMath.prevKeyframeTimeUs(curve, provider()) != null } }
    val canNextState =
        remember(curve) { derivedStateOf { GraphEditorMath.nextKeyframeTimeUs(curve, provider()) != null } }
    val nearKeyIdx = nearKeyIdxState.value
    val canPrev = canPrevState.value
    val canNext = canNextState.value
    val currentCurve by rememberUpdatedState(curve)
    val currentCommit by rememberUpdatedState(onCurveCommit)
    val currentChanged by rememberUpdatedState(onCurveChanged)
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .defaultMinSize(
                    minWidth = 44.dp,
                    minHeight = 44.dp,
                ).clickable(role = Role.Button, enabled = canPrev) {
                    GraphEditorMath.prevKeyframeTimeUs(currentCurve, provider())?.let(onSeekPlayhead)
                }.semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = "Previous keyframe"
                }.padding(horizontal = 8.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "<",
                color = LocalKinetixColors.current.inkPrimary,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
        Box(
            Modifier
                .defaultMinSize(minWidth = 64.dp, minHeight = 44.dp)
                .testTag("curve_key_toggle")
                .clickable(role = Role.Button, enabled = canMutateKeyframes) {
                    val t = provider()
                    val updated =
                        if (nearKeyIdx >= 0 && currentCurve.keyframes.size > 1) {
                            GraphEditorMath.deleteKeyframeAt(currentCurve, nearKeyIdx)
                        } else {
                            val v =
                                runCatching {
                                    com.kinetix3d.evaluator.KeyframeEvaluator.evaluateFloat(
                                        currentCurve,
                                        t,
                                    )
                                }.getOrElse { 0f }
                            GraphEditorMath.addOrUpdateKeyframe(currentCurve, t, v, clipDurationUs)
                        }
                    currentChanged(updated)
                    currentCommit(updated, "key_toggle")
                }.semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription =
                        if (nearKeyIdx >= 0 && curve.keyframes.size > 1) "Remove keyframe" else "Add keyframe"
                }.padding(horizontal = 8.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text =
                    if (nearKeyIdx >= 0 &&
                        curve.keyframes.size > 1
                    ) {
                        "− Key"
                    } else {
                        "+ Key"
                    },
                color = LocalKinetixColors.current.inkPrimary.copy(alpha = if (canMutateKeyframes) 1f else 0.38f),
                maxLines = 1,
                softWrap = false,
            )
        }
        Box(
            Modifier
                .defaultMinSize(
                    minWidth = 44.dp,
                    minHeight = 44.dp,
                ).clickable(role = Role.Button, enabled = canNext) {
                    GraphEditorMath.nextKeyframeTimeUs(currentCurve, provider())?.let(onSeekPlayhead)
                }.semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = "Next keyframe"
                }.padding(horizontal = 8.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = ">",
                color = LocalKinetixColors.current.inkPrimary,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
        // selected keyframe readout (reads provider only via derived above; format from near key if any)
        val readoutText =
            if (nearKeyIdx >= 0) {
                val k = curve.keyframes.getOrNull(nearKeyIdx)
                if (k != null) "%.2fs · %.2f".format(k.timeUs / 1_000_000f, k.value) else ""
            } else {
                ""
            }
        if (readoutText.isNotEmpty()) {
            Box(
                Modifier
                    .defaultMinSize(
                        minWidth = 104.dp,
                        minHeight = 44.dp,
                    ).padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = readoutText,
                    color = LocalKinetixColors.current.inkSecondary,
                    style = studioTimecodeStyle().copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip,
                )
            }
        }
    }
}

@Composable
private fun GraphTimeRuler(
    curve: KeyframeCurve<Float>,
    clipDurationUs: Long,
    rulerHeight: androidx.compose.ui.unit.Dp,
    playheadUsProvider: () -> Long,
    onScrubPlayhead: (Long) -> Unit,
) {
    val currentOnScrub by rememberUpdatedState(onScrubPlayhead)
    val currentProvider by rememberUpdatedState(playheadUsProvider)
    val currentDuration by rememberUpdatedState(clipDurationUs)
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(rulerHeight)
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        var scrubbing = false
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull() ?: continue
                                val w = size.width.toFloat()
                                if (w <= 0f) continue
                                when (event.type) {
                                    PointerEventType.Press -> {
                                        scrubbing = true
                                        change.consume()
                                        val frac = (change.position.x / w).coerceIn(0f, 1f)
                                        currentOnScrub((frac * currentDuration).toLong())
                                    }

                                    PointerEventType.Move -> {
                                        if (scrubbing) {
                                            change.consume()
                                            val frac = (change.position.x / w).coerceIn(0f, 1f)
                                            currentOnScrub((frac * currentDuration).toLong())
                                        }
                                    }

                                    PointerEventType.Release -> {
                                        scrubbing = false
                                        change.consume()
                                    }

                                    else -> {}
                                }
                            }
                        } finally {
                            scrubbing = false
                        }
                    }
                },
    ) {
        val scrubColors = LocalKinetixColors.current
        Canvas(modifier = Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            val tickColor = scrubColors.dividerHairline
            val cy = h / 2f
            drawLine(
                tickColor,
                androidx.compose.ui.geometry
                    .Offset(0f, cy),
                androidx.compose.ui.geometry
                    .Offset(w, cy),
                strokeWidth = 1f,
            )
            val ticks = 10
            for (i in 0..ticks) {
                val x = w * i / ticks
                drawLine(
                    tickColor,
                    androidx.compose.ui.geometry
                        .Offset(x, cy - 4.dp.toPx()),
                    androidx.compose.ui.geometry.Offset(
                        x,
                        cy + 4.dp.toPx(),
                    ),
                    strokeWidth = 1f,
                )
            }
            val dur = currentDuration.coerceAtLeast(1L)
            val frac = (currentProvider().toFloat() / dur).coerceIn(0f, 1f)
            drawLine(
                scrubColors.accentPrimary,
                androidx.compose.ui.geometry
                    .Offset(w * frac, 2.dp.toPx()),
                androidx.compose.ui.geometry
                    .Offset(w * frac, h - 2.dp.toPx()),
                strokeWidth = 2.dp.toPx(),
            )
        }
    }
}

private enum class GraphDragTarget { NONE, KEYFRAME, OUT_HANDLE, IN_HANDLE }

/** Plotted Y value of [k]: velocity (dv/dt) in VELOCITY mode, else the authored value. */
private fun keyframePlotY(
    curve: KeyframeCurve<Float>,
    k: Keyframe<Float>,
    mode: GraphEditorMode,
): Float = if (mode == GraphEditorMode.VELOCITY) GraphEditorMath.sampleVelocityCurve(curve, k.timeUs) else k.value

@Composable
private fun GraphCanvas(
    modifier: Modifier,
    curve: KeyframeCurve<Float>,
    mode: GraphEditorMode,
    easing: Easing,
    handleHitRadiusPx: Float,
    haptics: HapticsAndInputApiManager,
    onCurveChanged: (KeyframeCurve<Float>) -> Unit,
    onCurveCommit: (KeyframeCurve<Float>, String) -> Unit = { _, _ -> },
    playheadUsProvider: () -> Long = { 0L },
    clipDurationUs: Long = 1_000_000L,
    valueBounds: CurveValueBounds = CurveValueBounds(-1f, 1f),
    selectedKeyIndex: Int = 0,
    selectedSegmentIndex: Int = 0,
    onSelectKey: (Int) -> Unit = {},
    onSelectSegment: (Int) -> Unit = {},
    canMutateKeyframes: Boolean = true,
) {
    val drag =
        remember {
            object {
                var target: GraphDragTarget = GraphDragTarget.NONE
                var keyIndex = -1
                var segmentIndex = -1
            }
        }
    val currentCurve by rememberUpdatedState(curve)
    val currentMode by rememberUpdatedState(mode)
    val currentCanMutate by rememberUpdatedState(canMutateKeyframes)
    val currentHandleHitRadiusPx by rememberUpdatedState(handleHitRadiusPx)
    val currentOnCurveChanged by rememberUpdatedState(onCurveChanged)
    val currentOnCurveCommit by rememberUpdatedState(onCurveCommit)
    val currentProvider by rememberUpdatedState(playheadUsProvider)
    val currentDuration by rememberUpdatedState(clipDurationUs)
    val currentBounds by rememberUpdatedState(valueBounds)
    val currentSelectedSegment by rememberUpdatedState(selectedSegmentIndex)
    val currentOnSelectKey by rememberUpdatedState(onSelectKey)
    val currentOnSelectSegment by rememberUpdatedState(onSelectSegment)
    val currentSelectedKey by rememberUpdatedState(selectedKeyIndex)

    fun yRangeFor(
        c: KeyframeCurve<Float>,
        m: GraphEditorMode,
    ): Pair<Float, Float> {
        val b = currentBounds
        return GraphEditorMath.computeDynamicYRange(c, b, m)
    }

    fun valueToYLocal(
        v: Float,
        h: Float,
        yMin: Float,
        yMax: Float,
    ): Float {
        val range = (yMax - yMin).coerceAtLeast(1e-4f)
        return h * (1f - ((v - yMin) / range).coerceIn(0f, 1f))
    }

    fun yToValueLocal(
        py: Float,
        h: Float,
        yMin: Float,
        yMax: Float,
    ): Float {
        val range = (yMax - yMin).coerceAtLeast(1e-4f)
        return yMin + (1f - (py / h).coerceIn(0f, 1f)) * range
    }

    val graphColors = LocalKinetixColors.current
    Canvas(
        modifier =
            modifier.pointerInput(Unit) {
                awaitPointerEventScope {
                    var pendingCurve: KeyframeCurve<Float>? = null
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull() ?: continue
                            val w = size.width.toFloat()
                            val h = size.height.toFloat()
                            if (w <= 0f || h <= 0f) continue
                            val hitRadiusPx = currentHandleHitRadiusPx
                            val liveCurve = currentCurve
                            val (yMin, yMax) = yRangeFor(liveCurve, currentMode)
                            val duration = currentDuration.coerceAtLeast(1L)

                            fun xForTime(t: Long): Float = (t.toFloat() / duration) * w

                            fun timeForX(x: Float): Long = ((x / w).coerceIn(0f, 1f) * duration).toLong()
                            when (event.type) {
                                PointerEventType.Press -> {
                                    pendingCurve = null
                                    drag.target = GraphDragTarget.NONE
                                    if (!currentCanMutate) continue
                                    if (liveCurve.keyframes.isEmpty()) continue
                                    // 1. handles of selected segment
                                    val segIdx =
                                        currentSelectedSegment.coerceIn(
                                            0,
                                            (liveCurve.keyframes.size - 2).coerceAtLeast(0),
                                        )
                                    val segEasing =
                                        if (liveCurve.keyframes.size >=
                                            2
                                        ) {
                                            liveCurve.segmentEasing(segIdx)
                                        } else {
                                            Easing.Linear
                                        }
                                    if (segEasing is Easing.CubicBezier && liveCurve.keyframes.size >= 2) {
                                        val k0 = liveCurve.keyframes[segIdx]
                                        val k1 = liveCurve.keyframes[segIdx + 1]
                                        val x0 = xForTime(k0.timeUs)
                                        val y0 = valueToYLocal(keyframePlotY(liveCurve, k0, currentMode), h, yMin, yMax)
                                        val x1 = xForTime(k1.timeUs)
                                        val y1 = valueToYLocal(keyframePlotY(liveCurve, k1, currentMode), h, yMin, yMax)
                                        val handles = GraphEditorMath.computeBezierHandles(x0, y0, x1, y1, segEasing, h)
                                        val outPos =
                                            androidx.compose.ui.geometry
                                                .Offset(handles.outX, handles.outY)
                                        val inPos =
                                            androidx.compose.ui.geometry
                                                .Offset(handles.inX, handles.inY)
                                        if (kotlin.math.hypot(
                                                (change.position.x - outPos.x).toDouble(),
                                                (
                                                    change.position.y -
                                                        outPos.y
                                                ).toDouble(),
                                            ) <=
                                            hitRadiusPx
                                        ) {
                                            drag.target = GraphDragTarget.OUT_HANDLE
                                            drag.segmentIndex = segIdx
                                            drag.keyIndex =
                                                segIdx
                                            currentOnSelectSegment(segIdx)
                                            currentOnSelectKey(segIdx)
                                        } else if (kotlin.math.hypot(
                                                (change.position.x - inPos.x).toDouble(),
                                                (
                                                    change.position.y -
                                                        inPos.y
                                                ).toDouble(),
                                            ) <=
                                            hitRadiusPx
                                        ) {
                                            drag.target = GraphDragTarget.IN_HANDLE
                                            drag.segmentIndex = segIdx
                                            drag.keyIndex =
                                                segIdx + 1
                                            currentOnSelectSegment(segIdx)
                                            currentOnSelectKey(segIdx + 1)
                                        }
                                    }
                                    // 2. keyframe diamonds
                                    if (drag.target == GraphDragTarget.NONE) {
                                        var bestIdx = -1
                                        var bestDist = hitRadiusPx
                                        liveCurve.keyframes.forEachIndexed { idx, k ->
                                            val px = xForTime(k.timeUs)
                                            val py =
                                                valueToYLocal(keyframePlotY(liveCurve, k, currentMode), h, yMin, yMax)
                                            val d =
                                                kotlin.math
                                                    .hypot(
                                                        (change.position.x - px).toDouble(),
                                                        (
                                                            change.position.y -
                                                                py
                                                        ).toDouble(),
                                                    ).toFloat()
                                            if (d <= bestDist) {
                                                bestDist = d
                                                bestIdx = idx
                                            }
                                        }
                                        if (bestIdx >= 0) {
                                            drag.target = GraphDragTarget.KEYFRAME
                                            drag.keyIndex = bestIdx
                                            val seg =
                                                if (bestIdx <
                                                    liveCurve.keyframes.size - 1
                                                ) {
                                                    bestIdx
                                                } else {
                                                    (bestIdx - 1).coerceAtLeast(0)
                                                }
                                            drag.segmentIndex = seg
                                            currentOnSelectKey(bestIdx)
                                            currentOnSelectSegment(seg)
                                        }
                                    }
                                    if (drag.target != GraphDragTarget.NONE) change.consume()
                                }

                                PointerEventType.Move -> {
                                    if (drag.target != GraphDragTarget.NONE) change.consume()
                                    when (drag.target) {
                                        GraphDragTarget.OUT_HANDLE, GraphDragTarget.IN_HANDLE -> {
                                            val segIdx =
                                                drag.segmentIndex.coerceIn(
                                                    0,
                                                    (liveCurve.keyframes.size - 2).coerceAtLeast(0),
                                                )
                                            if (liveCurve.keyframes.size >= 2) {
                                                val segEasing = liveCurve.segmentEasing(segIdx)
                                                val bezier = segEasing as? Easing.CubicBezier ?: Easing.CubicBezier()
                                                val k0 = liveCurve.keyframes[segIdx]
                                                val k1 =
                                                    liveCurve.keyframes[
                                                        segIdx +
                                                            1,
                                                    ]
                                                val x0 = xForTime(k0.timeUs)
                                                val y0 =
                                                    valueToYLocal(
                                                        keyframePlotY(liveCurve, k0, currentMode),
                                                        h,
                                                        yMin,
                                                        yMax,
                                                    )
                                                val x1 = xForTime(k1.timeUs)
                                                val y1 =
                                                    valueToYLocal(
                                                        keyframePlotY(liveCurve, k1, currentMode),
                                                        h,
                                                        yMin,
                                                        yMax,
                                                    )
                                                val (updatedBezier, snapped) =
                                                    GraphEditorMath.bezierFromHandleDrag(
                                                        x0,
                                                        y0,
                                                        x1,
                                                        y1,
                                                        change.position.x,
                                                        change.position.y,
                                                        drag.target == GraphDragTarget.OUT_HANDLE,
                                                        bezier,
                                                        h,
                                                    )
                                                if (snapped) haptics.clickKeyframeSnap()
                                                val updatedCurve =
                                                    CurveGraphBinding.applyEasingToSegment(
                                                        liveCurve,
                                                        segIdx,
                                                        updatedBezier,
                                                    )
                                                pendingCurve = updatedCurve
                                                currentOnCurveChanged(updatedCurve)
                                            }
                                        }

                                        GraphDragTarget.KEYFRAME -> {
                                            val idx = drag.keyIndex
                                            if (idx in liveCurve.keyframes.indices) {
                                                val newTime = timeForX(change.position.x)
                                                val newValue =
                                                    if (currentMode == GraphEditorMode.VELOCITY) {
                                                        // Velocity pixels are dv/dt, never Keyframe.value.
                                                        liveCurve.keyframes[idx].value
                                                    } else {
                                                        yToValueLocal(change.position.y, h, yMin, yMax)
                                                    }
                                                val updatedCurve =
                                                    GraphEditorMath.retimeAndSetKeyframe(
                                                        liveCurve,
                                                        idx,
                                                        newTime,
                                                        newValue,
                                                        duration,
                                                    )
                                                pendingCurve = updatedCurve
                                                currentOnCurveChanged(updatedCurve)
                                            }
                                        }

                                        else -> {}
                                    }
                                }

                                PointerEventType.Release -> {
                                    if (drag.target != GraphDragTarget.NONE || pendingCurve != null) change.consume()
                                    val src =
                                        if (drag.target == GraphDragTarget.OUT_HANDLE ||
                                            drag.target == GraphDragTarget.IN_HANDLE
                                        ) {
                                            "handle_drag"
                                        } else {
                                            "key_drag"
                                        }
                                    pendingCurve?.let { currentOnCurveCommit(it, src) }
                                    pendingCurve = null
                                    drag.target = GraphDragTarget.NONE
                                }

                                else -> {}
                            }
                        }
                    } finally {
                        drag.target = GraphDragTarget.NONE
                    }
                }
            },
    ) {
        val w = size.width
        val h = size.height
        drawRect(graphColors.canvas)
        val (dynMin, dynMax) = GraphEditorMath.computeDynamicYRange(curve, valueBounds, mode)
        val grid = graphColors.dividerHairline
        for (i in 1..3) {
            val yy = h * i / 4f
            drawLine(grid, Offset(0f, yy), Offset(w, yy), strokeWidth = 1f)
        }
        // Y tick labels drawn as small rects fallback (text in overlays handled by parent); draw tick lines
        val keys = curve.keyframes
        if (keys.isNotEmpty()) {
            val duration = clipDurationUs.coerceAtLeast(1L)

            fun xFor(t: Long): Float = (t.toFloat() / duration) * w

            fun yFor(v: Float): Float {
                val range = (dynMax - dynMin).coerceAtLeast(1e-4f)
                return h * (1f - ((v - dynMin) / range).coerceIn(0f, 1f))
            }
            // segments
            for (seg in 0 until keys.size - 1) {
                val path = Path()
                val steps = 48
                val isActive = seg == selectedSegmentIndex
                for (i in 0..steps) {
                    val t = keys[seg].timeUs + (keys[seg + 1].timeUs - keys[seg].timeUs) * i / steps
                    val v =
                        if (mode ==
                            GraphEditorMode.VALUE
                        ) {
                            GraphEditorMath.sampleValueCurve(curve, t)
                        } else {
                            GraphEditorMath.sampleVelocityCurve(curve, t)
                        }
                    val dynamicV = if (mode == GraphEditorMode.VELOCITY) v else v
                    val px = xFor(t)
                    val py = yFor(dynamicV)
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                drawPath(
                    path,
                    if (isActive) graphColors.accentPrimary else graphColors.accentPrimary.copy(alpha = 0.55f),
                    style = Stroke(width = if (isActive) 2.5.dp.toPx() else 1.8.dp.toPx()),
                )
            }
            // handles for selected segment (and all bezier segments faint)
            for (seg in 0 until keys.size - 1) {
                val e = curve.segmentEasing(seg)
                if (e is Easing.CubicBezier) {
                    val k0 = keys[seg]
                    val k1 = keys[seg + 1]
                    val x0 = xFor(k0.timeUs)
                    val y0 = yFor(keyframePlotY(curve, k0, mode))
                    val x1 = xFor(k1.timeUs)
                    val y1 = yFor(keyframePlotY(curve, k1, mode))
                    val handles = GraphEditorMath.computeBezierHandles(x0, y0, x1, y1, e, h)
                    drawLine(
                        graphColors.accentPrimary.copy(alpha = 0.5f),
                        Offset(x0, y0),
                        Offset(handles.outX, handles.outY),
                        strokeWidth = 1f,
                    )
                    drawLine(
                        graphColors.accentPrimary.copy(alpha = 0.5f),
                        Offset(x1, y1),
                        Offset(handles.inX, handles.inY),
                        strokeWidth = 1f,
                    )
                    val r = if (seg == selectedSegmentIndex) 6.dp.toPx() else 4.dp.toPx()
                    drawCircle(graphColors.accentPrimary, r, Offset(handles.outX, handles.outY))
                    drawCircle(graphColors.accentPrimary, r, Offset(handles.inX, handles.inY))
                    if (seg == selectedSegmentIndex) {
                        drawCircle(
                            graphColors.inkPrimary,
                            r,
                            Offset(handles.outX, handles.outY),
                            style = Stroke(width = 1.dp.toPx()),
                        )
                        drawCircle(
                            graphColors.inkPrimary,
                            r,
                            Offset(handles.inX, handles.inY),
                            style = Stroke(width = 1.dp.toPx()),
                        )
                    }
                }
            }
            if (keys.size == 1) {
                // single keyframe: constant-value guide so the curve stays on screen
                val onlyY = yFor(keyframePlotY(curve, keys[0], mode))
                drawLine(
                    graphColors.accentPrimary.copy(alpha = 0.55f),
                    Offset(0f, onlyY),
                    Offset(w, onlyY),
                    strokeWidth = 1.8.dp.toPx(),
                )
            }
            // diamonds
            keys.forEachIndexed { i, k ->
                val px = xFor(k.timeUs)
                val py = yFor(keyframePlotY(curve, k, mode))
                val r = 5.dp.toPx()
                val diamond = Path()
                diamond.moveTo(px, py - r)
                diamond.lineTo(px + r, py)
                diamond.lineTo(px, py + r)
                diamond.lineTo(px - r, py)
                diamond.close()
                drawPath(diamond, graphColors.accentPrimary)
                if (i == selectedKeyIndex) {
                    drawCircle(
                        graphColors.inkPrimary,
                        r + 2.dp.toPx(),
                        Offset(px, py),
                        style = Stroke(width = 1.dp.toPx()),
                    )
                }
            }
            // playhead line (read provider inside draw scope only)
            val ph = playheadUsProvider().toFloat()
            val phX = (ph / duration) * w
            if (phX in 0f..w) {
                drawLine(
                    graphColors.semanticWarn,
                    Offset(phX, 0f),
                    Offset(phX, h),
                    strokeWidth = 2.dp.toPx(),
                )
            }
        }
    }
}

@Composable
internal fun SpringXyPad(
    easing: Easing.Spring,
    onSpringChanged: (Easing.Spring) -> Unit,
    onSpringCommit: (Easing.Spring) -> Unit = onSpringChanged,
    haptics: HapticsAndInputApiManager,
    enabled: Boolean = true,
) {
    val density = LocalDensity.current.density
    // Local preview state: drags update only this (plus the live-preview
    // callback); the single graph commit fires once on release so a 60 Hz
    // drag never floods the undo stack / onPersist.
    var previewSpring by remember(easing) { mutableStateOf(easing) }
    val latestSpring = remember { arrayOf(easing) }
    latestSpring[0] = previewSpring
    // current normalized positions (from the live preview spring)
    val stiffness = previewSpring.stiffness
    val omega = kotlin.math.sqrt(stiffness.coerceAtLeast(1e-4f))
    val zeta =
        (previewSpring.damping / (2f * omega)).coerceIn(
            GraphEditorMath.SPRING_DAMPING_RATIO_MIN,
            GraphEditorMath.SPRING_DAMPING_RATIO_MAX,
        )
    val xNorm =
        (
            (stiffness - GraphEditorMath.SPRING_STIFFNESS_MIN) /
                (GraphEditorMath.SPRING_STIFFNESS_MAX - GraphEditorMath.SPRING_STIFFNESS_MIN)
        ).coerceIn(0f, 1f)
    val yNorm =
        (
            (zeta - GraphEditorMath.SPRING_DAMPING_RATIO_MIN) /
                (GraphEditorMath.SPRING_DAMPING_RATIO_MAX - GraphEditorMath.SPRING_DAMPING_RATIO_MIN)
        ).coerceIn(0f, 1f)

    val config = SpringConfig(stiffness, previewSpring.damping)
    val settleSeconds = GraphEditorMath.settleSeconds(config)
    val currentOnSpringChanged by rememberUpdatedState(onSpringChanged)
    val currentOnSpringCommit by rememberUpdatedState(onSpringCommit)
    val currentEnabled by rememberUpdatedState(enabled)

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("SPRING XY", color = LocalKinetixColors.current.inkPrimary, style = studioTimecodeStyle())
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(120.dp)
                    .background(LocalKinetixColors.current.canvas, RoundedCornerShape(StudioShapeTokens.radiusSm))
                    .testTag("spring_xy_pad")
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                // Locked track: keep looping (never return) so unlocking re-enables the pad.
                                if (!currentEnabled) continue
                                val change = event.changes.firstOrNull() ?: continue
                                val w = size.width.toFloat()
                                val h = size.height.toFloat()
                                if (w <= 0f || h <= 0f) continue
                                if (event.type == PointerEventType.Press ||
                                    (event.type == PointerEventType.Move && change.pressed)
                                ) {
                                    change.consume()
                                    val nx = (change.position.x / w).coerceIn(0f, 1f)
                                    val ny = (change.position.y / h).coerceIn(0f, 1f)
                                    // screen Y down; invert so top = high damping
                                    val spring = GraphEditorMath.easingSpringFromXY(nx, 1f - ny)
                                    // Live preview only: local state + preview callback,
                                    // synchronously mirrored so release never sees stale.
                                    previewSpring = spring
                                    latestSpring[0] = spring
                                    currentOnSpringChanged(spring)
                                } else if (event.type == PointerEventType.Release) {
                                    change.consume()
                                    // Single commit per gesture with the latest preview spring.
                                    currentOnSpringCommit(latestSpring[0])
                                }
                            }
                        }
                    },
        ) {
            val springColors = LocalKinetixColors.current
            Canvas(modifier = Modifier.matchParentSize()) {
                val w = size.width
                val h = size.height
                // live closed-form decay curve
                val path = Path()
                val steps = 80
                for (i in 0..steps) {
                    val t = 6f * i / steps
                    val v = GraphEditorMath.springSample(config, 1f, 0f, 0f, t)
                    val px = w * i / steps
                    val py = h * 0.5f - v * h * 0.4f
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                drawPath(path, springColors.accentPrimary, style = Stroke(width = 2.dp.toPx()))
                // current handle
                drawCircle(springColors.accentPrimary, 6.dp.toPx(), Offset(w * xNorm, h * (1f - yNorm)))
            }
        }
        // settleSeconds readout (tnum)
        Text(
            text = "stiffness %.0f · ζ %.2f · settle %.2fs".format(stiffness, zeta, settleSeconds),
            color = LocalKinetixColors.current.inkSecondary,
            style = studioTimecodeStyle(),
        )
    }
}

@Composable
private fun EasingChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Box(
        modifier =
            modifier
                .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                .background(
                    if (selected) {
                        LocalKinetixColors.current.surfaceElevated
                    } else {
                        androidx.compose.ui.graphics.Color.Transparent
                    },
                    RoundedCornerShape(StudioShapeTokens.radiusSm),
                ).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = 8.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color =
                (
                    if (selected) {
                        LocalKinetixColors.current.accentPrimary
                    } else {
                        LocalKinetixColors.current.inkSecondary
                    }
                ).copy(alpha = if (enabled) 1f else 0.38f),
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
        )
    }
}

private fun valueToY(
    v: Float,
    h: Float,
    mode: GraphEditorMode,
): Float {
    if (mode == GraphEditorMode.VELOCITY) {
        // Speed multipliers map linearly over 0..4 so the plotted curve and
        // the keyframe diamonds (both routed through here) align 1:1.
        return h * (1f - (v / 4f).coerceIn(0f, 1f))
    }
    val nv = (v / 1f).coerceIn(-1f, 1f)
    return h * (1f - (nv + 1f) / 2f)
}

private fun nearestKeyIndex(
    keys: List<Keyframe<Float>>,
    startUs: Long,
    endUs: Long,
    nx: Float,
): Int {
    if (keys.isEmpty()) return 0
    var best = 0
    var bestDist = Float.MAX_VALUE
    keys.forEachIndexed { i, k ->
        val kn = ((k.timeUs - startUs).toFloat() / (endUs - startUs)).coerceIn(0f, 1f)
        val d = kotlin.math.abs(kn - nx)
        if (d < bestDist) {
            bestDist = d
            best = i
        }
    }
    return best
}
