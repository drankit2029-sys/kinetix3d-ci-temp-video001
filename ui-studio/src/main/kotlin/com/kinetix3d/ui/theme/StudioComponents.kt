package com.kinetix3d.ui.theme

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kinetix3d.render.RenderStats
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
fun StudioCard(
    modifier: Modifier = Modifier,
    containerColor: Color = LocalKinetixColors.current.surfaceElevated,
    shape: Shape = RoundedCornerShape(StudioShapeTokens.radiusLg),
    contentPadding: PaddingValues = PaddingValues(12.dp),
    onClick: (() -> Unit)? = null,
    role: Role? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val baseModifier =
        if (onClick != null) {
            modifier.studioSurfaceClickable(
                shape = shape,
                containerColor = containerColor,
                role = role,
                onClick = onClick,
            )
        } else {
            modifier
                .clip(shape)
                .background(containerColor, shape)
        }
    Column(
        modifier = baseModifier.padding(contentPadding),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

fun Modifier.studioSurfaceClickable(
    shape: Shape,
    containerColor: Color = Color.Unspecified,
    borderWidth: Dp = 0.dp,
    borderColor: Color = Color.Transparent,
    minTouchW: Dp = 0.dp,
    minTouchH: Dp = 0.dp,
    enabled: Boolean = true,
    role: Role? = null,
    interactionSource: MutableInteractionSource? = null,
    rippleColor: Color = Color.Unspecified,
    innerH: Dp = 0.dp,
    innerV: Dp = 0.dp,
    onClick: () -> Unit,
): Modifier {
    val base =
        this
            .then(
                if (minTouchW > 0.dp || minTouchH > 0.dp) {
                    Modifier.defaultMinSize(minWidth = minTouchW, minHeight = minTouchH)
                } else {
                    Modifier
                },
            ).clip(shape) // 2. CLIP strictly BEFORE background/clickable
            .then(
                if (containerColor != Color.Unspecified) {
                    Modifier.background(containerColor, shape)
                } else {
                    Modifier
                },
            ).then(
                if (borderWidth > 0.dp) {
                    Modifier.border(borderWidth, borderColor, shape)
                } else {
                    Modifier
                },
            ).clickable(
                enabled = enabled,
                role = role,
                interactionSource = interactionSource,
                indication = ripple(bounded = true, color = rippleColor),
                onClick = onClick,
            )
    return if (innerH > 0.dp || innerV > 0.dp) {
        base.padding(horizontal = innerH, vertical = innerV)
    } else {
        base
    }
}

@Composable
fun Modifier.studioTactilePressScale(interactionSource: InteractionSource): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scaleState =
        animateFloatAsState(
            targetValue = if (pressed) 0.965f else 1f,
            animationSpec = studioMotionSpec(StudioMotion.tactilePressSpring()),
            label = "studio_tactile_press_scale",
        )
    return this.graphicsLayer {
        val s = scaleState.value
        scaleX = s
        scaleY = s
    }
}

@Composable
fun StudioSliderTouchBox(
    minHeight: Dp = 48.dp,
    modifier: Modifier = Modifier,
    scrubPointerModifier: Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    // Explicitly non-clickable: expands vertical hit slop (4..6.dp top/bottom)
    // without interfering with horizontal scrub or double-tap reset gestures.
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = minHeight)
                .then(scrubPointerModifier),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

/**
 * TASK-012D §1.2.2: pure-Kotlin fill-span math for [StudioCapsuleSlider]. Unsigned sliders fill
 * from the track start; bipolar sliders fill from the zero origin outward to the value.
 */
internal fun sanitizeSliderRange(
    valueRange: ClosedFloatingPointRange<Float>,
): ClosedFloatingPointRange<Float> {
    val rawStart = if (valueRange.start.isFinite()) valueRange.start else 0f
    val rawEnd = if (valueRange.endInclusive.isFinite()) valueRange.endInclusive else rawStart + 1f
    val lo = minOf(rawStart, rawEnd)
    val hi = maxOf(rawStart, rawEnd)
    return if (hi > lo) {
        lo..hi
    } else if (lo < Float.MAX_VALUE) {
        lo..kotlin.math.nextUp(lo)
    } else {
        kotlin.math.nextDown(lo)..lo
    }
}

internal fun sanitizeSliderValue(
    value: Float,
    safeRange: ClosedFloatingPointRange<Float>,
): Float = if (value.isFinite()) value.coerceIn(safeRange.start, safeRange.endInclusive) else safeRange.start

internal fun computeCapsuleFillSpan(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    bipolar: Boolean,
): Pair<Float, Float> {
    val safeRange = sanitizeSliderRange(valueRange)
    val safeValue = sanitizeSliderValue(value, safeRange)
    val span = (safeRange.endInclusive.toDouble() - safeRange.start.toDouble()).coerceAtLeast(1e-6)
    val fraction = ((safeValue.toDouble() - safeRange.start.toDouble()) / span).toFloat().coerceIn(0f, 1f)
    if (!bipolar) return 0f to fraction
    val zeroFraction = ((0.0 - safeRange.start.toDouble()) / span).toFloat().coerceIn(0f, 1f)
    return minOf(zeroFraction, fraction) to maxOf(zeroFraction, fraction)
}

@Composable
fun StudioCapsuleSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    formattedValue: String,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    modifier: Modifier = Modifier,
    defaultValue: Float? = null,
    enabled: Boolean = true,
    onValueChangeCancelled: (() -> Unit)? = null,
    bipolar: Boolean = (valueRange.start < 0f && valueRange.endInclusive > 0f),
) {
    val colors = LocalKinetixColors.current
    val view = LocalView.current
    val safeRange = sanitizeSliderRange(valueRange)
    val safeValue = sanitizeSliderValue(value, safeRange)
    val safeDefault =
        defaultValue?.takeIf { it.isFinite() }?.coerceIn(safeRange.start, safeRange.endInclusive)
    val detentValue = safeDefault ?: if (0f in safeRange) 0f else null
    val currentValue by rememberUpdatedState(safeValue)
    val currentOnChange by rememberUpdatedState(onValueChange)
    val currentOnFinished by rememberUpdatedState(onValueChangeFinished)
    val currentOnCancelled by rememberUpdatedState(onValueChangeCancelled)
    val safeSpan = (safeRange.endInclusive.toDouble() - safeRange.start.toDouble()).coerceAtLeast(1e-6)
    val fraction =
        ((safeValue.toDouble() - safeRange.start.toDouble()) / safeSpan).toFloat().coerceIn(0f, 1f)
    val capsuleShape = RoundedCornerShape(StudioShapeTokens.radiusMd)
    StudioSliderTouchBox(
        minHeight = 48.dp,
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = StudioDensityTokens.paramRowHeight)
                .semantics(mergeDescendants = true) {
                    contentDescription = "$label: $formattedValue"
                    // NOTE: this Compose version has no Role.Slider (checked against the
                    // ui-android 1.13.1 API surface); progressBarRangeInfo + setProgress
                    // give TalkBack the adjustable-slider contract, matching Material3 Slider.
                    progressBarRangeInfo = ProgressBarRangeInfo(safeValue, safeRange)
                    if (!enabled) {
                        disabled()
                    } else {
                        setProgress { target ->
                            val clamped = sanitizeSliderValue(target, safeRange)
                            currentOnChange(clamped)
                            currentOnFinished()
                            true
                        }
                        if (safeDefault != null) {
                            customActions =
                                listOf(
                                    CustomAccessibilityAction("Reset to default") {
                                        val clamped =
                                            safeDefault.coerceIn(safeRange.start, safeRange.endInclusive)
                                        currentOnChange(clamped)
                                        currentOnFinished()
                                        true
                                    },
                                )
                        }
                    }
                },
        // Single unified .pointerInput loop (never chained on the same LayoutNode, because
        // PointerEventPass.Main dispatches bottom-up and an inner detectTapGestures would
        // consume down before an outer drag detector).
        scrubPointerModifier =
            Modifier.pointerInput(enabled, safeDefault, detentValue, safeRange) {
                if (!enabled) return@pointerInput
                var lastTapUpMillis = 0L
                var lastTapUpPos = Offset.Zero
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val downPos = down.position
                    val preDragValue = currentValue
                    var dragged = false
                    var cancelled = false
                    var gestureFinished = false
                    var lastCrossedSide: Int? =
                        detentValue?.let { d ->
                            when {
                                currentValue < d -> -1
                                currentValue > d -> 1
                                else -> 0
                            }
                        }
                    var upTimeMillis = 0L
                    var upPos = downPos
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                if (change.isConsumed) {
                                    cancelled = true
                                }
                                upTimeMillis = change.uptimeMillis
                                upPos = change.position
                                break
                            }
                            val dx = kotlin.math.abs(change.position.x - downPos.x)
                            val dy = kotlin.math.abs(change.position.y - downPos.y)
                            if (!dragged) {
                                if (dy > viewConfiguration.touchSlop && dx <= dy * 1.5f) {
                                    // Yield vertical scroll gesture cleanly to parent scrollable
                                    // (1.5f horizontal axis-lock ratio).
                                    lastTapUpMillis = 0L
                                    return@awaitEachGesture
                                }
                                if (dx > viewConfiguration.touchSlop && dx > dy * 1.5f) {
                                    dragged = true
                                }
                            }
                            if (dragged) {
                                change.consume()
                                val w = size.width.toFloat().coerceAtLeast(1f)
                                val nextFraction = (change.position.x / w).coerceIn(0f, 1f)
                                val next =
                                    (
                                        safeRange.start.toDouble() +
                                            nextFraction.toDouble() * safeSpan
                                    ).toFloat().coerceIn(safeRange.start, safeRange.endInclusive)
                                if (detentValue != null) {
                                    val nextSide =
                                        when {
                                            next < detentValue -> -1
                                            next > detentValue -> 1
                                            else -> 0
                                        }
                                    val prevSide = lastCrossedSide
                                    val crossed =
                                        prevSide != null &&
                                            nextSide != prevSide &&
                                            (nextSide == 0 || (prevSide != 0 && prevSide != nextSide))
                                    if (crossed) {
                                        view.performHapticFeedback(
                                            android.view.HapticFeedbackConstants.CLOCK_TICK,
                                        )
                                    }
                                    lastCrossedSide = nextSide
                                }
                                currentOnChange(next)
                            }
                        }
                        if (cancelled) {
                            if (dragged) {
                                currentOnChange(preDragValue)
                                currentOnCancelled?.invoke()
                            }
                            lastTapUpMillis = 0L
                        } else if (dragged) {
                            lastTapUpMillis = 0L
                            currentOnFinished()
                        } else if (safeDefault != null) {
                            val elapsed = upTimeMillis - lastTapUpMillis
                            val tapDist = (upPos - lastTapUpPos).getDistance()
                            if (lastTapUpMillis > 0L &&
                                elapsed in 0L..viewConfiguration.doubleTapTimeoutMillis &&
                                tapDist <= viewConfiguration.touchSlop * 2f
                            ) {
                                val clamped = safeDefault.coerceIn(safeRange.start, safeRange.endInclusive)
                                view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                                currentOnChange(clamped)
                                currentOnFinished()
                                lastTapUpMillis = 0L
                            } else {
                                lastTapUpMillis = upTimeMillis
                                lastTapUpPos = upPos
                            }
                        }
                        gestureFinished = true
                    } finally {
                        if (!gestureFinished && dragged) {
                            currentOnChange(preDragValue)
                            currentOnCancelled?.invoke()
                        }
                    }
                }
            },
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(36.dp)
                    .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
                    .clip(capsuleShape)
                    .drawBehind {
                        // TASK-012D §1.2.2: surfaceControl track, accentSoft fill span from the
                        // (bi)polar origin, 2.dp accentPrimary value indicator and a center detent.
                        val trackRadius = CornerRadius(StudioShapeTokens.radiusMd.toPx())
                        drawRoundRect(color = colors.surfaceControl, cornerRadius = trackRadius)
                        val (fillStart, fillEnd) =
                            computeCapsuleFillSpan(safeValue, safeRange, bipolar)
                        val left = size.width * fillStart
                        val right = size.width * fillEnd
                        if (right > left) {
                            drawRoundRect(
                                color = colors.accentSoft,
                                topLeft = Offset(left, 0f),
                                size = Size(right - left, size.height),
                                cornerRadius = trackRadius,
                            )
                        }
                        val indicatorW = 2.dp.toPx()
                        val indicatorX =
                            (size.width * fraction - indicatorW / 2f)
                                .coerceIn(0f, (size.width - indicatorW).coerceAtLeast(0f))
                        drawRoundRect(
                            color = colors.accentPrimary,
                            topLeft = Offset(indicatorX, 0f),
                            size = Size(indicatorW, size.height),
                            cornerRadius = CornerRadius(indicatorW / 2f),
                        )
                        if (bipolar) {
                            val zeroFraction =
                                ((0.0 - safeRange.start.toDouble()) / safeSpan).toFloat().coerceIn(0f, 1f)
                            val detentInset = 6.dp.toPx()
                            drawLine(
                                color = colors.inkMuted.copy(alpha = 0.70f),
                                start = Offset(size.width * zeroFraction, detentInset),
                                end = Offset(size.width * zeroFraction, size.height - detentInset),
                                strokeWidth = 1.dp.toPx(),
                            )
                        }
                    }.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = label,
                modifier = Modifier.weight(1f),
                color = colors.inkPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = formattedValue,
                color = colors.inkSecondary,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                style = TextStyle(fontFeatureSettings = "tnum"),
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/** TASK-025 §3.1: PHONE_LANDSCAPE + visible IME (mirrors StudioWindowLayout.kt:106). */
internal fun isCompactLandscapeIme(
    screenHeightDp: Int,
    imeBottomPx: Int,
): Boolean = screenHeightDp < 480 && imeBottomPx > 0

/** TASK-025 §3.1: compact-landscape keeps >= 85% (<= 88%); otherwise the historical 30%..75% clamp. */
internal fun computeEffectiveSheetFraction(
    maxHeightFraction: Float,
    compactLandscape: Boolean,
): Float {
    val safeFraction = if (maxHeightFraction.isFinite()) maxHeightFraction else 0.55f
    return if (compactLandscape) {
        maxOf(safeFraction, 0.85f).coerceAtMost(0.88f)
    } else {
        safeFraction.coerceIn(0.30f, 0.75f)
    }
}

@Composable
fun StudioBottomSheet(
    show: Boolean,
    onDismiss: () -> Unit,
    title: String,
    sheetGesturesEnabled: Boolean = true,
    shouldDismissOnBackPress: Boolean = true,
    maxHeightFraction: Float = 0.55f,
    content: @Composable ColumnScope.() -> Unit,
) {
    // Full-screen Compose Dialog modal host replacing Material 3 ModalBottomSheet:
    // 1) Guarantees full-screen modal containment even at non-root call sites (e.g. KinetixStudioApp.kt:1615).
    // 2) Provides native OS window-level TalkBack focus trapping (underlying L0-L2 workspace is
    //    traversal-hidden automatically).
    // 3) Strictly honors LocalReduceMotion via studioMotionSpec(...) + snap() while staying mounted
    //    through exit animation.
    // 4) Caps sheet height at 88% of viewport so >= 12% tappable scrim band stays visible even for
    //    fillMaxSize() content, and bridges child overscroll via NestedScrollConnection + a single
    //    unified .pointerInput drag/tap-absorber.
    val visibleState = remember { MutableTransitionState(false) }
    val dragOffsetYState = remember { mutableFloatStateOf(0f) }
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val reduceMotion = LocalReduceMotion.current
    val coroutineScope = rememberCoroutineScope()
    val snapBackJobRef = remember { arrayOfNulls<Job>(1) }
    val dismissThresholdPx = with(density) { 96.dp.toPx() }
    // TASK-025 §3.1: compact-landscape is IME-gated; without the IME the historical fraction applies.
    val compactLandscape = isCompactLandscapeIme(configuration.screenHeightDp, WindowInsets.ime.getBottom(density))
    val effectiveFraction = computeEffectiveSheetFraction(maxHeightFraction, compactLandscape)
    // TASK-012D §4.1: height-capped compact sheet (no skipPartiallyExpanded full-screen takeover).
    val maxSheetHeight = (configuration.screenHeightDp * effectiveFraction).dp
    val sheetNestedScrollConnection =
        remember(dismissThresholdPx, reduceMotion) {
            object : NestedScrollConnection {
                override fun onPreScroll(
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset {
                    if (source == NestedScrollSource.UserInput &&
                        dragOffsetYState.floatValue > 0f &&
                        available.y < 0f
                    ) {
                        snapBackJobRef[0]?.cancel()
                        val prev = dragOffsetYState.floatValue
                        val next = (prev + available.y).coerceAtLeast(0f)
                        dragOffsetYState.floatValue = next
                        return Offset(0f, next - prev)
                    }
                    return Offset.Zero
                }

                override fun onPostScroll(
                    consumed: Offset,
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset {
                    if (source == NestedScrollSource.UserInput && available.y > 0f) {
                        snapBackJobRef[0]?.cancel()
                        dragOffsetYState.floatValue =
                            (dragOffsetYState.floatValue + available.y).coerceAtLeast(0f)
                        return Offset(0f, available.y)
                    }
                    return Offset.Zero
                }

                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (dragOffsetYState.floatValue > 0f) {
                        snapBackJobRef[0]?.cancel()
                        if (dragOffsetYState.floatValue > dismissThresholdPx || available.y > 1200f) {
                            currentOnDismiss()
                        } else {
                            val job =
                                coroutineScope.launch {
                                    animate(
                                        initialValue = dragOffsetYState.floatValue,
                                        targetValue = 0f,
                                        animationSpec =
                                            if (reduceMotion) snap() else StudioMotion.spatialReflowSpring(),
                                    ) { value, _ ->
                                        dragOffsetYState.floatValue = value
                                    }
                                }
                            snapBackJobRef[0] = job
                            job.join()
                        }
                        return available
                    }
                    return Velocity.Zero
                }
            }
        }
    LaunchedEffect(show) {
        if (show) {
            snapBackJobRef[0]?.cancel()
            dragOffsetYState.floatValue = 0f
        }
        visibleState.targetState = show
    }
    if (!show && !visibleState.currentState && visibleState.isIdle) return

    Dialog(
        onDismissRequest = {
            if (shouldDismissOnBackPress) {
                snapBackJobRef[0]?.cancel()
                currentOnDismiss()
            }
        },
        properties =
            DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
                dismissOnBackPress = shouldDismissOnBackPress,
                dismissOnClickOutside = false,
            ),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .semantics {
                        isTraversalGroup = true
                        testTagsAsResourceId = true
                    },
            contentAlignment = Alignment.BottomCenter,
        ) {
            val colors = LocalKinetixColors.current
            AnimatedVisibility(
                visibleState = visibleState,
                enter =
                    fadeIn(
                        studioMotionSpec(tween(StudioMotion.SHEET_IN_MS, easing = StudioMotion.EnterEasing)),
                    ),
                exit =
                    fadeOut(
                        studioMotionSpec(tween(StudioMotion.SHEET_OUT_MS, easing = StudioMotion.ExitEasing)),
                    ),
            ) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .background(colors.scrimModal)
                            .semantics {
                                if (shouldDismissOnBackPress) {
                                    contentDescription = "Dismiss $title"
                                }
                            }.clickable(
                                enabled = shouldDismissOnBackPress,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {
                                    snapBackJobRef[0]?.cancel()
                                    currentOnDismiss()
                                },
                            ),
                )
            }
            AnimatedVisibility(
                visibleState = visibleState,
                enter =
                    slideInVertically(
                        animationSpec =
                            studioMotionSpec(tween(StudioMotion.SHEET_IN_MS, easing = StudioMotion.EnterEasing)),
                        initialOffsetY = { it },
                    ),
                exit =
                    slideOutVertically(
                        animationSpec =
                            studioMotionSpec(tween(StudioMotion.SHEET_OUT_MS, easing = StudioMotion.ExitEasing)),
                        targetOffsetY = { it },
                    ),
            ) {
                val sheetShape =
                    RoundedCornerShape(
                        topStart = StudioShapeTokens.radiusLg,
                        topEnd = StudioShapeTokens.radiusLg,
                    )
                Column(
                    modifier =
                        Modifier
                            .widthIn(max = 640.dp)
                            .fillMaxWidth()
                            .windowInsetsPadding(
                                WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom),
                            ).windowInsetsPadding(
                                WindowInsets.statusBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top),
                            ).windowInsetsPadding(
                                WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal),
                            ).heightIn(max = maxSheetHeight)
                            .graphicsLayer { translationY = dragOffsetYState.floatValue }
                            .clip(sheetShape)
                            .background(colors.surfaceElevated, sheetShape)
                            .then(
                                if (sheetGesturesEnabled) {
                                    Modifier.nestedScroll(sheetNestedScrollConnection)
                                } else {
                                    Modifier
                                },
                            )
                            // Single unified .pointerInput loop (zero chained .pointerInput on this LayoutNode):
                            // On Main pass, children run first (bottom-up); unconsumed down/up on sheet background
                            // is absorbed so taps never fall through to the scrim behind it, while downward drag
                            // translates the sheet and dismisses past 96.dp (or springs back to 0f).
                            .pointerInput(sheetGesturesEnabled, dismissThresholdPx, reduceMotion) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    snapBackJobRef[0]?.cancel()
                                    if (down.isConsumed) return@awaitEachGesture
                                    down.consume()
                                    val downPos = down.position
                                    var dragged = false
                                    var cancelled = false
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) {
                                            if (!dragged) {
                                                change.consume()
                                            }
                                            break
                                        }
                                        if (!dragged && change.isConsumed) {
                                            // Child scrollable claimed the drag; nestedScroll handles overscroll.
                                            return@awaitEachGesture
                                        }
                                        if (sheetGesturesEnabled) {
                                            val dx = kotlin.math.abs(change.position.x - downPos.x)
                                            val dyTotal = change.position.y - downPos.y
                                            if (!dragged && dyTotal > viewConfiguration.touchSlop && dyTotal > dx) {
                                                dragged = true
                                            }
                                            if (dragged) {
                                                val dy = change.position.y - change.previousPosition.y
                                                change.consume()
                                                dragOffsetYState.floatValue =
                                                    (dragOffsetYState.floatValue + dy).coerceAtLeast(0f)
                                            }
                                        }
                                    }
                                    if (dragged) {
                                        snapBackJobRef[0]?.cancel()
                                        if (!cancelled && dragOffsetYState.floatValue > dismissThresholdPx) {
                                            currentOnDismiss()
                                        } else {
                                            snapBackJobRef[0] =
                                                coroutineScope.launch {
                                                    animate(
                                                        initialValue = dragOffsetYState.floatValue,
                                                        targetValue = 0f,
                                                        animationSpec =
                                                            if (reduceMotion) {
                                                                snap()
                                                            } else {
                                                                StudioMotion.spatialReflowSpring()
                                                            },
                                                    ) { value, _ ->
                                                        dragOffsetYState.floatValue = value
                                                    }
                                                }
                                        }
                                    }
                                }
                            }.padding(
                                start = 16.dp,
                                end = 16.dp,
                                top = if (compactLandscape) 4.dp else 8.dp,
                                bottom = if (compactLandscape) 4.dp else 10.dp,
                            ),
                    verticalArrangement = Arrangement.spacedBy(if (compactLandscape) 4.dp else 8.dp),
                ) {
                    if (!compactLandscape) {
                        Box(
                            modifier =
                                Modifier
                                    .align(Alignment.CenterHorizontally)
                                    .padding(top = 6.dp, bottom = 4.dp)
                                    .width(36.dp)
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(StudioShapeTokens.radiusPill))
                                    .background(colors.inkMuted)
                                    .testTag("studio_bottom_sheet_drag_handle"),
                        )
                    }
                    Text(
                        text = title,
                        color = colors.inkPrimary,
                        fontSize = 16.sp,
                        lineHeight = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = if (compactLandscape) 1 else Int.MAX_VALUE,
                        softWrap = !compactLandscape,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() },
                    )
                    Box(
                        modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            content()
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun StudioSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = LocalKinetixColors.current
    val interactionSource = remember { MutableInteractionSource() }
    val trackColorState =
        animateColorAsState(
            targetValue = if (checked) colors.accentPrimary else colors.surfaceControl,
            animationSpec = studioMotionSpec(tween(180, easing = StudioMotion.StandardEasing)),
            label = "switchTrack",
        )
    val thumbColorState =
        animateColorAsState(
            targetValue = if (checked) colors.onAccent else colors.inkPrimary,
            animationSpec = studioMotionSpec(tween(180, easing = StudioMotion.StandardEasing)),
            label = "switchThumbColor",
        )
    val thumbOffsetState =
        animateDpAsState(
            targetValue = if (checked) 16.dp else 0.dp,
            animationSpec = studioMotionSpec(tween(180, easing = StudioMotion.StandardEasing)),
            label = "switchThumb",
        )
    Box(
        modifier =
            modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Switch,
                    interactionSource = interactionSource,
                    indication = null,
                    onValueChange = onCheckedChange,
                ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .size(width = 36.dp, height = 20.dp)
                    .clip(RoundedCornerShape(StudioShapeTokens.radiusPill))
                    .drawBehind {
                        drawRoundRect(
                            color = trackColorState.value,
                            cornerRadius = CornerRadius(size.height / 2f, size.height / 2f),
                        )
                    }.indication(interactionSource, ripple(bounded = true))
                    .padding(2.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(16.dp)
                        .graphicsLayer { translationX = thumbOffsetState.value.toPx() }
                        .clip(CircleShape)
                        .drawBehind { drawCircle(color = thumbColorState.value) },
            )
        }
    }
}

@Composable
fun ObsidianSegmentedBar(
    items: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    minTouchTarget: Dp = 44.dp,
    /** Equal-weight, non-scrolling cells so every label stays on-screen (Display 0 export). */
    equalWeight: Boolean = false,
    itemContentDescriptions: List<String?> = emptyList(),
) {
    val colors = LocalKinetixColors.current
    val verticalPadding = if (minTouchTarget < 40.dp) 4.dp else 8.dp
    Row(
        modifier =
            modifier
                .background(colors.surfaceChrome, RoundedCornerShape(StudioShapeTokens.radiusSm))
                .padding(3.dp)
                .then(if (equalWeight) Modifier else Modifier.horizontalScroll(rememberScrollState())),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            val bg = if (selected) colors.surfaceControl else Color.Transparent
            val fg = if (selected) colors.accentPrimary else colors.inkSecondary
            val itemHorizontalPadding =
                if (equalWeight) {
                    2.dp
                } else if (minTouchTarget < 40.dp) {
                    8.dp
                } else {
                    12.dp
                }
            Box(
                modifier =
                    Modifier
                        .then(if (equalWeight) Modifier.weight(1f) else Modifier)
                        .widthIn(min = minTouchTarget)
                        .defaultMinSize(minWidth = minTouchTarget, minHeight = minTouchTarget)
                        .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                        .background(bg)
                        .semantics {
                            this.selected = selected
                            itemContentDescriptions.getOrNull(index)?.let { contentDescription = it }
                        }.clickable(role = Role.Tab) { onSelect(index) }
                        .padding(
                            horizontal = itemHorizontalPadding,
                            vertical = verticalPadding,
                        ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    color = fg,
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    style =
                        if (label.any { it.isDigit() }) {
                            MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum")
                        } else {
                            MaterialTheme.typography.labelLarge
                        },
                )
            }
        }
    }
}

@Composable
fun ObsidianIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    minTouchTarget: Dp = 44.dp,
    tint: Color = LocalKinetixColors.current.inkPrimary,
    enabled: Boolean = true,
) {
    val colors = LocalKinetixColors.current
    val actualTint = if (enabled) tint else colors.inkMuted
    Box(
        modifier =
            modifier
                .defaultMinSize(minWidth = minTouchTarget, minHeight = minTouchTarget)
                .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = actualTint,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
fun ObsidianPillBadge(
    text: String,
    modifier: Modifier = Modifier,
    statusColor: Color? = null,
    onClick: (() -> Unit)? = null,
) {
    val colors = LocalKinetixColors.current
    val shape = RoundedCornerShape(StudioShapeTokens.radiusPill)
    val base =
        modifier
            .clip(shape) // Clip strictly before background/clickable so the ripple is contained.
            .background(colors.glassSurface, shape)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    val clickableMod = if (onClick != null) base.clickable(role = Role.Button, onClick = onClick) else base
    Row(
        modifier = clickableMod,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (statusColor != null) {
            Box(Modifier.size(6.dp).background(statusColor, CircleShape))
        }
        Text(
            text = text,
            color = colors.inkPrimary,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
        )
    }
}

internal fun sanitizeTelemetryDisplayName(rawName: String): String {
    val stem = rawName.substringBeforeLast('.').trim()
    if (stem.isEmpty()) return "Clip"
    val hexPrefix = stem.substringBefore('_')
    val isHashLike =
        hexPrefix.length >= 24 &&
            hexPrefix.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    return if (isHashLike) "Clip" else stem
}

@Composable
fun PreviewTelemetryPill(
    statsProvider: () -> RenderStats,
    displayName: String,
    isProxy: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    // Read stats strictly in this leaf scope so 4Hz updates don't recompose the app root.
    val stats = statsProvider()
    val fps = stats.fps.toInt().coerceAtLeast(0)
    val quality = if (isProxy) "PROXY" else "LIVE"
    val label = "${displayName.take(22)} · $fps fps · $quality"
    ObsidianPillBadge(
        text = label,
        statusColor =
            if (fps >= 50) {
                colors.accentPrimary
            } else if (fps > 0) {
                colors.semanticWarn
            } else {
                colors.inkMuted
            },
        onClick = onClick,
        modifier = modifier,
    )
}

/**
 * TASK-012D §1.2.3: compact borderless OLED dialog replacing stock Material AlertDialog at all
 * 13 call sites. Max 360.dp wide, <= 0.52f scrollable body cap, brandless tonal elevation.
 */
@Composable
fun StudioDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    text: @Composable (() -> Unit)? = null,
    confirmButton: @Composable (() -> Unit)? = null,
    dismissButton: @Composable (() -> Unit)? = null,
) {
    val colors = LocalKinetixColors.current
    val configuration = LocalConfiguration.current
    // TASK-023 IME-01: keep the body cap responsive for compact heights (PHONE_LANDSCAPE).
    val maxBodyHeight = (configuration.screenHeightDp * if (configuration.screenHeightDp < 480) 0.34f else 0.52f).dp
    // TASK-025 §3.1: IME-gated compact-landscape guard; zero IME leaves every golden untouched.
    val compactDialogLandscape =
        isCompactLandscapeIme(configuration.screenHeightDp, WindowInsets.ime.getBottom(LocalDensity.current))
    val dialogScrollModifier = if (compactDialogLandscape) Modifier.verticalScroll(rememberScrollState()) else Modifier
    val visibleState = remember { MutableTransitionState(false) }
    LaunchedEffect(Unit) { visibleState.targetState = true }
    Dialog(
        onDismissRequest = onDismissRequest,
        properties =
            DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .semantics {
                        isTraversalGroup = true
                        testTagsAsResourceId = true
                    },
            contentAlignment = Alignment.Center,
        ) {
            AnimatedVisibility(
                visibleState = visibleState,
                enter =
                    fadeIn(
                        studioMotionSpec(tween(StudioMotion.MEDIUM_MS, easing = StudioMotion.EnterEasing)),
                    ),
                exit =
                    fadeOut(
                        studioMotionSpec(tween(StudioMotion.SHORT_MS, easing = StudioMotion.ExitEasing)),
                    ),
            ) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .background(colors.scrimModal)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onDismissRequest,
                            ),
                )
            }
            AnimatedVisibility(
                visibleState = visibleState,
                enter =
                    fadeIn(
                        studioMotionSpec(tween(StudioMotion.MEDIUM_MS, easing = StudioMotion.EnterEasing)),
                    ),
                exit =
                    fadeOut(
                        studioMotionSpec(tween(StudioMotion.SHORT_MS, easing = StudioMotion.ExitEasing)),
                    ),
            ) {
                Column(
                    modifier =
                        modifier
                            .widthIn(max = 360.dp)
                            .fillMaxWidth(0.92f)
                            .wrapContentHeight()
                            .imePadding()
                            .then(
                                if (compactDialogLandscape) {
                                    Modifier.windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top))
                                } else {
                                    Modifier
                                },
                            ).clip(RoundedCornerShape(StudioShapeTokens.radiusLg))
                            .background(colors.surfaceElevated)
                            .padding(horizontal = 16.dp, vertical = if (compactDialogLandscape) 6.dp else 16.dp)
                            .then(dialogScrollModifier),
                    verticalArrangement = Arrangement.spacedBy(if (compactDialogLandscape) 4.dp else 12.dp),
                ) {
                    CompositionLocalProvider(
                        LocalContentColor provides colors.inkPrimary,
                        LocalTextStyle provides MaterialTheme.typography.titleMedium,
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .semantics { heading() },
                        ) {
                            title()
                        }
                    }
                    if (text != null) {
                        CompositionLocalProvider(
                            LocalContentColor provides colors.inkSecondary,
                            LocalTextStyle provides MaterialTheme.typography.bodyMedium,
                        ) {
                            Column(
                                modifier =
                                    if (compactDialogLandscape) {
                                        // No weight()/heightIn/nested verticalScroll inside the outer scroll.
                                        Modifier.fillMaxWidth()
                                    } else {
                                        Modifier
                                            .weight(1f, fill = false)
                                            .fillMaxWidth()
                                            .heightIn(max = maxBodyHeight)
                                            .verticalScroll(rememberScrollState())
                                    },
                            ) {
                                text()
                            }
                        }
                    }
                    if (confirmButton != null || dismissButton != null) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            dismissButton?.invoke()
                            confirmButton?.invoke()
                        }
                    }
                }
            }
        }
    }
}

/**
 * TASK-012D §1.2.1: 3-level OLED tonal hierarchy primitive (parent section -> indented child
 * container -> parameter rows), with a leading tonal rail instead of border boxes.
 */
@Composable
fun StudioCollapsibleSection(
    title: String,
    modifier: Modifier = Modifier,
    initiallyExpanded: Boolean = true,
    activeCount: Int? = null,
    statusText: String? = null,
    active: Boolean = false,
    trailingActions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalKinetixColors.current
    var expanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(StudioDensityTokens.sectionGap),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                    .background(colors.surfaceChrome)
                    .padding(
                        horizontal = StudioDensityTokens.groupPaddingH,
                        vertical = StudioDensityTokens.groupPaddingV,
                    ),
            verticalArrangement = Arrangement.spacedBy(StudioDensityTokens.childRowGap),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = StudioDensityTokens.parentHeaderMinHeight)
                        .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                        .clickable(role = Role.Button) { expanded = !expanded }
                        .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (expanded) StudioIcons.ArrowDown else StudioIcons.ArrowRight,
                    contentDescription = null,
                    tint = colors.inkSecondary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val badgeText = statusText ?: activeCount?.takeIf { it > 0 }?.toString()
                if (!badgeText.isNullOrBlank()) {
                    Box(
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(StudioShapeTokens.radiusPill))
                                .background(colors.accentSoft)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = badgeText,
                            color = colors.accentPrimary,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                trailingActions?.invoke(this)
            }
            if (expanded) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(start = StudioDensityTokens.childIndent, top = 6.dp)
                            .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                            .background(colors.surfaceControl)
                            .drawBehind {
                                val railW = 2.dp.toPx()
                                drawRoundRect(
                                    color = if (active) colors.accentPrimary else colors.dividerHairline,
                                    size = Size(railW, size.height),
                                    cornerRadius = CornerRadius(railW / 2f),
                                )
                            }.padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(StudioDensityTokens.childRowGap),
                    content = content,
                )
            }
        }
    }
}
