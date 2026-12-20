/*
 * Kinetix3D Studio — :ui-studio
 * Chromatic HSV Lift/Gamma/Gain color wheels for the shared inspector:
 * hue-saturation radial gradient canvas, live drag puck motion, numeric
 * readout, master-level resync and the read-only locked-track guard.
 */

package com.kinetix3d.ui.inspector

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioDensityTokens
import com.kinetix3d.ui.theme.StudioShapeTokens
import kotlinx.coroutines.delay

/** One RGB(A) color wheel value in the 0f..2f working range used by CDL grading. */
internal data class ColorWheelRgb(
    val r: Float = 0f,
    val g: Float = 0f,
    val b: Float = 0f,
    val a: Float = 1f,
)

/** One wheel row: identity, live value, neutral default and the balance range. */
internal data class ColorWheelSpec(
    val key: String,
    val label: String,
    val value: ColorWheelRgb = ColorWheelRgb(),
    val default: ColorWheelRgb = ColorWheelRgb(),
    val range: Float = 0.8f,
)

/** Canonical Lift/Gamma/Gain neutrals (Lift 0, Gamma 0.5, Gain 1.0). */
internal object ColorWheelDefaults {
    val lift = ColorWheelSpec("lift", "Lift", default = ColorWheelRgb(0f, 0f, 0f), range = 0.8f)
    val gamma = ColorWheelSpec("gamma", "Gamma", default = ColorWheelRgb(0.5f, 0.5f, 0.5f), range = 0.8f)
    val gain = ColorWheelSpec("gain", "Gain", default = ColorWheelRgb(1f, 1f, 1f), range = 1.2f)
}

private fun safeFinite(
    v: Float,
    fallback: Float,
): Float = if (v.isFinite()) v else fallback

/** Maps a normalized wheel puck position (0f..1f) to a balanced RGB offset. */
internal fun colorWheelRgbFor(
    fx: Float,
    fy: Float,
    default: ColorWheelRgb,
    range: Float,
): ColorWheelRgb {
    val safeRange = safeFinite(range, 0.8f).coerceAtLeast(0.01f)
    val safeFx = safeFinite(fx, 0.5f).coerceIn(0f, 1f)
    val safeFy = safeFinite(fy, 0.5f).coerceIn(0f, 1f)
    val dx = (safeFx - 0.5f) * safeRange
    val dy = (safeFy - 0.5f) * safeRange
    return ColorWheelRgb(
        r = (safeFinite(default.r, 0f) + dx).coerceIn(0f, 2f),
        g = (safeFinite(default.g, 0f) - (dx + dy) * 0.5f).coerceIn(0f, 2f),
        b = (safeFinite(default.b, 0f) + dy).coerceIn(0f, 2f),
        a = safeFinite(default.a, 1f).coerceIn(0f, 1f),
    )
}

/** Inverse of [colorWheelRgbFor]: the normalized puck position for a live RGB value. */
internal fun colorWheelPuckFor(
    value: ColorWheelRgb,
    default: ColorWheelRgb,
    range: Float,
): Pair<Float, Float> {
    val safeRange = safeFinite(range, 0.8f).coerceAtLeast(0.01f)
    val fx = ((safeFinite(value.r, 0.5f) - safeFinite(default.r, 0.5f)) / safeRange + 0.5f).coerceIn(0f, 1f)
    val fy = ((safeFinite(value.b, 0.5f) - safeFinite(default.b, 0.5f)) / safeRange + 0.5f).coerceIn(0f, 1f)
    return fx to fy
}

/** Full hue ring for the chromatic wheel (computed HSV, never hardcoded hex). */
private fun hueRing(steps: Int = 24): List<Color> =
    (0..steps).map { index -> Color.hsv((index * 360f / steps) % 360f, 1f, 1f) }

/**
 * Lift/Gamma/Gain color wheel section: 3-way switcher, chromatic HSV wheel,
 * live R/G/B readout and master level, all guarded read-only when locked.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColorWheelsSection(
    nodeId: String,
    wheels: List<ColorWheelSpec>,
    modifier: Modifier = Modifier,
    minTouchTarget: Dp = 44.dp,
    initialWheelIndex: Int = 1,
    isLocked: Boolean = false,
    onPreview: (wheelKey: String, value: ColorWheelRgb) -> Unit = { _, _ -> },
    onCommit: (wheelKey: String, value: ColorWheelRgb) -> Unit = { _, _ -> },
    onCancel: () -> Unit = {},
    onLockedAttempt: () -> Unit = {},
) {
    if (wheels.isEmpty()) return
    val colors = LocalKinetixColors.current
    val fontScale = LocalDensity.current.fontScale
    val compactHeight = LocalConfiguration.current.screenHeightDp < 480
    var wheelFeedback by remember(nodeId) { mutableStateOf<String?>(null) }
    var feedbackNonce by remember { mutableIntStateOf(0) }
    LaunchedEffect(wheelFeedback, feedbackNonce) {
        if (wheelFeedback != null) {
            delay(2_000L)
            wheelFeedback = null
        }
    }
    DisposableEffect(Unit) {
        onDispose { wheelFeedback = null }
    }
    var wheelIndex by remember(nodeId) { mutableIntStateOf(initialWheelIndex.coerceIn(0, wheels.lastIndex)) }
    val safeIndex = wheelIndex.coerceIn(0, wheels.lastIndex)
    val wheel = wheels[safeIndex]
    val defaults =
        ColorWheelRgb(
            safeFinite(wheel.default.r, 0f),
            safeFinite(wheel.default.g, 0f),
            safeFinite(wheel.default.b, 0f),
            safeFinite(wheel.default.a, 1f).coerceIn(0f, 1f),
        )
    val range = safeFinite(wheel.range, 0.8f).coerceAtLeast(0.01f)
    val current =
        ColorWheelRgb(
            safeFinite(wheel.value.r, defaults.r).coerceIn(0f, 2f),
            safeFinite(wheel.value.g, defaults.g).coerceIn(0f, 2f),
            safeFinite(wheel.value.b, defaults.b).coerceIn(0f, 2f),
            safeFinite(wheel.value.a, defaults.a).coerceIn(0f, 1f),
        )
    var dragFx by remember(nodeId, wheel.key) { mutableFloatStateOf(Float.NaN) }
    var dragFy by remember(nodeId, wheel.key) { mutableFloatStateOf(Float.NaN) }
    val dragging = !dragFx.isNaN() && !dragFy.isNaN()
    val derivedPuck = colorWheelPuckFor(current, defaults, range)
    val puckFx = if (dragging) dragFx else derivedPuck.first
    val puckFy = if (dragging) dragFy else derivedPuck.second
    val previewState by rememberUpdatedState(onPreview)
    val commitState by rememberUpdatedState(onCommit)
    val cancelState by rememberUpdatedState(onCancel)
    val lockedAttemptState by rememberUpdatedState(onLockedAttempt)

    // Master level resync: never fight the finger while the master slider is active.
    var masterStart by remember(nodeId, wheel.key) { mutableStateOf(Triple(current.r, current.g, current.b)) }
    var masterDragging by remember(nodeId, wheel.key) { mutableStateOf(false) }
    LaunchedEffect(nodeId, wheel.key, current.r, current.g, current.b) {
        if (!masterDragging) masterStart = Triple(current.r, current.g, current.b)
    }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                .background(colors.surfaceControl)
                .padding(StudioDensityTokens.groupPaddingH)
                .semantics {
                    if (fontScale < 1.5f) {
                        contentDescription = "Color Wheels"
                        heading()
                    }
                    if (isLocked) stateDescription = "Locked"
                },
        verticalArrangement = Arrangement.spacedBy(StudioDensityTokens.childRowGap),
    ) {
        if (fontScale >= 1.5f) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Color Wheels",
                    color = colors.inkPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    softWrap = true,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = "${wheel.label} · ${if (isLocked) "Locked" else "Active"}",
                    color = colors.inkSecondary,
                    fontSize = 11.sp,
                    maxLines = 2,
                    softWrap = true,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        ObsidianSegmentedBar(
            items = wheels.map { it.label },
            selectedIndex = safeIndex,
            onSelect = { index ->
                wheelIndex = index
                dragFx = Float.NaN
                dragFy = Float.NaN
            },
            minTouchTarget = minTouchTarget,
            equalWeight = fontScale >= 1.5f,
            itemContentDescriptions = wheels.map { "Select ${it.label} color wheel" },
            modifier = Modifier.fillMaxWidth(),
        )
        ColorWheelCanvas(
            wheelKey = wheel.key,
            puckFx = puckFx,
            puckFy = puckFy,
            enabled = !isLocked,
            modifier = Modifier.align(Alignment.CenterHorizontally),
            onDrag = { fx, fy ->
                dragFx = fx
                dragFy = fy
                previewState(wheel.key, colorWheelRgbFor(fx, fy, defaults, range))
            },
            onDragEnd = {
                if (!dragFx.isNaN() && !dragFy.isNaN()) {
                    commitState(wheel.key, colorWheelRgbFor(dragFx, dragFy, defaults, range))
                }
                dragFx = Float.NaN
                dragFy = Float.NaN
            },
            onDragCancel = {
                dragFx = Float.NaN
                dragFy = Float.NaN
                cancelState()
            },
            onLockedAttempt = { lockedAttemptState() },
            wheelSize = if (compactHeight) 112.dp else 136.dp,
            onReset = {
                if (!isLocked) {
                    wheelFeedback = "${wheel.label} wheel reset"
                    feedbackNonce++
                }
            },
        )
        Row(
            modifier = Modifier.fillMaxWidth().testTag("color_wheel_readout_${wheel.key}"),
            horizontalArrangement = Arrangement.spacedBy(if (LocalDensity.current.fontScale > 1.25f) 4.dp else 8.dp),
        ) {
            ColorWheelReadoutCell("R", current.r, Modifier.weight(1f))
            ColorWheelReadoutCell("G", current.g, Modifier.weight(1f))
            ColorWheelReadoutCell("B", current.b, Modifier.weight(1f))
        }
        if (isLocked) {
            InspectorLockedTrackBanner()
        }
        InspectorParamSlider(
            pointerKey = nodeId to "${wheel.key}.master",
            tagKey = "${wheel.key}.master",
            label = "${wheel.label} Master",
            valueText = formatInspectorValue(current.g, isInt = false),
            min = defaults.g - range,
            max = defaults.g + range,
            currentValue = current.g,
            isInt = false,
            enabled = !isLocked,
            defaultValue = defaults.g,
            showReset = true,
            minTouchTarget = minTouchTarget,
            onPreview = { value ->
                masterDragging = true
                val delta = value - masterStart.second
                previewState(
                    wheel.key,
                    ColorWheelRgb(
                        r = (masterStart.first + delta).coerceIn(0f, 2f),
                        g = value.coerceIn(0f, 2f),
                        b = (masterStart.third + delta).coerceIn(0f, 2f),
                        a = current.a,
                    ),
                )
            },
            onCommit = { value ->
                val delta = value - masterStart.second
                val nextR = (masterStart.first + delta).coerceIn(0f, 2f)
                val nextG = value.coerceIn(0f, 2f)
                val nextB = (masterStart.third + delta).coerceIn(0f, 2f)
                commitState(wheel.key, ColorWheelRgb(r = nextR, g = nextG, b = nextB, a = current.a))
                masterStart = Triple(nextR, nextG, nextB)
                masterDragging = false
            },
            onCancel = {
                masterDragging = false
                cancelState()
            },
            onReset = {
                if (isLocked) {
                    lockedAttemptState()
                } else {
                    masterDragging = false
                    commitState(wheel.key, defaults.copy(a = current.a))
                    wheelFeedback = "${wheel.label} wheel reset"
                    feedbackNonce++
                }
            },
        )
        wheelFeedback?.let { msg ->
            Text(
                text = msg,
                color = colors.accentPrimary,
                fontSize = 11.sp,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

@Composable
internal fun ColorWheelReadoutCell(
    channel: String,
    value: Float,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    val fontScale = LocalDensity.current.fontScale
    val tight = fontScale > 1.25f
    // TASK-025 §3.4: scale the readout down past 1.25x so 3 equal cells stay readable at 1.5x.
    val downscale = if (tight) 1.25f / fontScale else 1f
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(if (tight) 2.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = channel,
            color = colors.inkMuted,
            fontSize = (10f * downscale).sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
        )
        Text(
            text = formatInspectorValue(value, isInt = false),
            color = colors.inkPrimary,
            fontSize = (11f * downscale).sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

@Composable
private fun ColorWheelCanvas(
    wheelKey: String,
    puckFx: Float,
    puckFy: Float,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onDrag: (Float, Float) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit = {},
    onLockedAttempt: () -> Unit,
    wheelSize: Dp = 136.dp,
    onReset: () -> Unit = {},
) {
    val colors = LocalKinetixColors.current
    val safeFx = safeFinite(puckFx, 0.5f).coerceIn(0f, 1f)
    val safeFy = safeFinite(puckFy, 0.5f).coerceIn(0f, 1f)
    val dragState by rememberUpdatedState(onDrag)
    val dragEndState by rememberUpdatedState(onDragEnd)
    val dragCancelState by rememberUpdatedState(onDragCancel)
    val lockedState by rememberUpdatedState(onLockedAttempt)
    val resetState by rememberUpdatedState(onReset)
    Box(
        modifier =
            modifier
                .size(wheelSize)
                .testTag("color_wheel_$wheelKey")
                .semantics(mergeDescendants = true) {
                    contentDescription = "${wheelKey.replaceFirstChar { it.uppercase() }} color wheel"
                    stateDescription =
                        if (!enabled) "Locked" else "X ${(safeFx * 100).toInt()}%, Y ${(safeFy * 100).toInt()}%"
                    val nudge = { dx: Float, dy: Float ->
                        if (enabled) {
                            dragState((safeFx + dx).coerceIn(0f, 1f), (safeFy + dy).coerceIn(0f, 1f))
                            dragEndState()
                        } else {
                            lockedState()
                        }
                        true
                    }
                    customActions =
                        listOf(
                            CustomAccessibilityAction("Reset $wheelKey") {
                                if (enabled) {
                                    dragState(0.5f, 0.5f)
                                    dragEndState()
                                    resetState()
                                } else {
                                    lockedState()
                                }
                                true
                            },
                            CustomAccessibilityAction("Shift right") { nudge(0.05f, 0f) },
                            CustomAccessibilityAction("Shift left") { nudge(-0.05f, 0f) },
                            CustomAccessibilityAction("Shift up") { nudge(0f, -0.05f) },
                            CustomAccessibilityAction("Shift down") { nudge(0f, 0.05f) },
                        )
                }.pointerInput(wheelKey, enabled) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        if (!enabled) {
                            lockedState()
                            return@awaitEachGesture
                        }

                        fun applyAt(position: Offset) {
                            val fx = (position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                            val fy = (position.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                            dragState(fx, fy)
                        }
                        applyAt(down.position)
                        var cancelled = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.pressed }
                            if (change == null) {
                                cancelled = event.changes.any { it.isConsumed }
                                break
                            }
                            applyAt(change.position)
                            change.consume()
                        }
                        if (cancelled) dragCancelState() else dragEndState()
                    }
                },
    ) {
        Canvas(Modifier.matchParentSize()) {
            val radius = size.minDimension / 2f
            drawCircle(brush = Brush.sweepGradient(hueRing(), center = center), radius = radius, center = center)
            drawCircle(
                brush =
                    Brush.radialGradient(
                        colors = listOf(Color(1f, 1f, 1f), Color(1f, 1f, 1f, 0f)),
                        center = center,
                        radius = radius,
                    ),
                radius = radius,
                center = center,
            )
            drawCircle(
                color = colors.surfaceChrome,
                radius = radius,
                center = center,
                style = Stroke(width = 1.dp.toPx()),
            )
            drawLine(
                color = colors.dividerHairline,
                start = Offset(center.x, 0f),
                end = Offset(center.x, size.height),
                strokeWidth = 1f,
            )
            drawLine(
                color = colors.dividerHairline,
                start = Offset(0f, center.y),
                end = Offset(size.width, center.y),
                strokeWidth = 1f,
            )
            val puck = Offset(safeFx * size.width, safeFy * size.height)
            drawCircle(color = colors.accentPrimary, radius = 3.5.dp.toPx(), center = puck)
            drawCircle(color = colors.onAccent, radius = 1.5.dp.toPx(), center = puck)
        }
    }
}
