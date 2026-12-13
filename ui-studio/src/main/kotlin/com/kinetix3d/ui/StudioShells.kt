/*
 * Kinetix3D Studio — :ui-studio
 * Adaptive shell router and form-factor shells.
 */

package com.kinetix3d.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.LocalReduceMotion
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioMotion
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioMotionSpec
import com.kinetix3d.ui.workspace.WorkspacePaneType

internal const val COMPACT_PORTRAIT_DOCK_ACTION_COUNT = 5

/**
 * TASK-007I-C §1.4 active-layer touch blocker for warm persistent panes: on the
 * active layer, consume every pointer change so touches on empty areas never
 * bleed through to the hidden (alpha 0, zIndex 0) pane underneath. Inactive
 * layers get no pointer input from this wrapper.
 */
internal fun Modifier.warmPaneTouchBlock(active: Boolean): Modifier =
    if (!active) {
        this
    } else {
        pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    awaitPointerEvent().changes.forEach { it.consume() }
                }
            }
        }
    }

/** TASK-012C PHONE_LANDSCAPE right-pane segment. */
enum class LandscapeRightSegment(
    val fullLabel: String,
    val compactLabel: String,
) {
    TIMELINE("Timeline", "Clips"),
    FX_COLOR("FX & Color", "FX"),
    AUDIO("Audio", "Audio"),
}

/** Clamp for the PHONE_LANDSCAPE split ratio: both panes keep >= 180.dp. */
internal fun computePhoneLandscapeSplitBounds(netWidthDp: Float): ClosedFloatingPointRange<Float> {
    if (netWidthDp <= 360f) return 0.50f..0.50f
    val minR = maxOf(0.42f, 180f / netWidthDp)
    val maxR = minOf(0.68f, (netWidthDp - 180f) / netWidthDp)
    return if (minR <= maxR) minR..maxR else 0.50f..0.50f
}

internal enum class LandscapeSubBarTier { FULL_TABS, COMPACT_TABS, DROPDOWN }

internal fun classifyLandscapeSubBarTier(
    rightPaneWidthDp: Float,
    fontScale: Float,
): LandscapeSubBarTier {
    val fs = fontScale.coerceAtLeast(1f)
    val tier1Min = 300f * fs
    val tier2Min = (216f * fs).coerceAtMost(248f)
    return when {
        rightPaneWidthDp >= tier1Min -> LandscapeSubBarTier.FULL_TABS
        rightPaneWidthDp >= tier2Min -> LandscapeSubBarTier.COMPACT_TABS
        else -> LandscapeSubBarTier.DROPDOWN
    }
}

@Composable
fun StudioShellRouter(
    layoutMode: StudioLayoutMode,
    heightDp: Int,
    focusMode: StudioFocusMode,
    onToggleFocusMode: () -> Unit,
    previewSlot: @Composable (Modifier) -> Unit,
    timelineSlot: @Composable (Modifier) -> Unit,
    topBarSlot: @Composable (Modifier) -> Unit,
    sidePanelSlot: @Composable (Modifier) -> Unit,
    telemetrySlot: @Composable (Modifier) -> Unit = {},
    bottomSheetSlot: @Composable () -> Unit = {},
    mediaPoolSlot: @Composable (Modifier) -> Unit = {},
    bottomDockSlot: (@Composable (Modifier) -> Unit)? = null,
    workspaceMode: StudioWorkspaceMode = StudioWorkspaceMode.TIMELINE,
    nodeStudioSlot: @Composable (Modifier) -> Unit = {},
    formFactor: StudioFormFactor = StudioFormFactor.STANDARD_PORTRAIT,
    audioMixerSlot: @Composable (Modifier) -> Unit = {},
    splitFractionState: FloatState = remember { mutableFloatStateOf(0.56f) },
    onSplitFractionChange: (Float) -> Unit = {},
    onResetSplitFraction: () -> Unit = {},
    sashDraggingState: State<Boolean> = remember { mutableStateOf(false) },
    sashClampedState: State<Boolean> = remember { mutableStateOf(false) },
    onNetWidthDpChanged: (Float) -> Unit = {},
    activeSegment: LandscapeRightSegment = LandscapeRightSegment.TIMELINE,
    onSelectSegment: (LandscapeRightSegment) -> Unit = {},
    onOpenNodeStudio: () -> Unit = {},
    onOpenCurveEditor: () -> Unit = {},
    onOpen3dGlsl: () -> Unit = {},
    onOpenMediaPool: () -> Unit = {},
) {
    val compactChrome = useCompactTimelineChrome(layoutMode, heightDp)
    val nodeStudioActive = workspaceMode == StudioWorkspaceMode.NODE_STUDIO
    // TASK-007I-C §1.4: Timeline and Node Studio stay warm-mounted in a
    // persistent Box across every shell; preview stays mounted. The shell's
    // Modifier.weight(...) applies to the outer Box(mod); both panes receive
    // matchParentSize and toggle via zIndex + alpha + opaque canvas + the active
    // touch blocker, so a workspace switch is a single GPU composite frame with
    // zero freezes.
    val effectiveTimelineSlot: @Composable (Modifier) -> Unit = { mod ->
        Box(mod) {
            Box(
                Modifier
                    .matchParentSize()
                    .zIndex(if (nodeStudioActive) 0f else 1f)
                    .graphicsLayer { alpha = if (nodeStudioActive) 0f else 1f }
                    .background(LocalKinetixColors.current.canvas)
                    .warmPaneTouchBlock(!nodeStudioActive),
            ) {
                timelineSlot(Modifier.matchParentSize())
            }
            Box(
                Modifier
                    .matchParentSize()
                    .zIndex(if (nodeStudioActive) 1f else 0f)
                    .graphicsLayer { alpha = if (nodeStudioActive) 1f else 0f }
                    .background(LocalKinetixColors.current.canvas)
                    .warmPaneTouchBlock(nodeStudioActive),
            ) {
                nodeStudioSlot(Modifier.matchParentSize())
            }
        }
    }
    when (layoutMode) {
        StudioLayoutMode.COMPACT_LANDSCAPE -> {
            PhoneLandscapeSplitLayout(
                splitFractionState = splitFractionState,
                onSplitFractionChange = onSplitFractionChange,
                onResetSplitFraction = onResetSplitFraction,
                activeSegment = activeSegment,
                onSelectSegment = onSelectSegment,
                previewSlot = previewSlot,
                timelineSlot = effectiveTimelineSlot,
                fxInspectorSlot = sidePanelSlot,
                audioMixerSlot = audioMixerSlot,
                topBarSlot = topBarSlot,
                sashDraggingState = sashDraggingState,
                sashClampedState = sashClampedState,
                onNetWidthDpChanged = onNetWidthDpChanged,
                onOpenNodeStudio = onOpenNodeStudio,
                onOpenCurveEditor = onOpenCurveEditor,
                onOpen3dGlsl = onOpen3dGlsl,
                onOpenMediaPool = onOpenMediaPool,
            )
        }

        StudioLayoutMode.COMPACT_PORTRAIT -> {
            CompactPortraitShell(
                compactChrome = compactChrome,
                compactPortraitChrome = formFactor == StudioFormFactor.COMPACT_PORTRAIT,
                focusMode = focusMode,
                previewSlot = previewSlot,
                timelineSlot = effectiveTimelineSlot,
                topBarSlot = topBarSlot,
                telemetrySlot = telemetrySlot,
                bottomSheetSlot = bottomSheetSlot,
                bottomDockSlot = bottomDockSlot,
            )
        }

        StudioLayoutMode.MEDIUM_FOLDABLE -> {
            MediumFoldableShell(
                previewSlot = previewSlot,
                timelineSlot = effectiveTimelineSlot,
                sidePanelSlot = sidePanelSlot,
                topBarSlot = topBarSlot,
            )
        }

        StudioLayoutMode.EXPANDED_DESKTOP -> {
            ExpandedDesktopShell(
                previewSlot = previewSlot,
                timelineSlot = effectiveTimelineSlot,
                sidePanelSlot = sidePanelSlot,
                topBarSlot = topBarSlot,
                mediaPoolSlot = mediaPoolSlot,
            )
        }
    }
}

@Composable
private fun VDivider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxHeight().width(1.dp).background(LocalKinetixColors.current.dividerHairline))
}

@Composable
private fun HDivider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(LocalKinetixColors.current.dividerHairline))
}

/**
 * TASK-012C PHONE_LANDSCAPE two-pane horizontal split:
 * 56% Left Live Viewport | 12.dp visual gutter pill (Layer A) | 44% Right Pane.
 *
 * Layer B (48.dp corridor drag + gutter double-tap reset) is hosted on the common
 * ancestor Box in KinetixStudioApp.kt so StudioViewportContainer is a true
 * descendant and left-24.dp viewport overhang drags reach it.
 */
@Composable
fun PhoneLandscapeSplitLayout(
    splitFractionState: FloatState,
    onSplitFractionChange: (Float) -> Unit,
    onResetSplitFraction: () -> Unit,
    activeSegment: LandscapeRightSegment,
    onSelectSegment: (LandscapeRightSegment) -> Unit,
    previewSlot: @Composable (Modifier) -> Unit,
    timelineSlot: @Composable (Modifier) -> Unit,
    fxInspectorSlot: @Composable (Modifier) -> Unit,
    audioMixerSlot: @Composable (Modifier) -> Unit,
    topBarSlot: @Composable (Modifier) -> Unit,
    sashDraggingState: State<Boolean> = remember { mutableStateOf(false) },
    sashClampedState: State<Boolean> = remember { mutableStateOf(false) },
    onNetWidthDpChanged: (Float) -> Unit = {},
    onOpenNodeStudio: () -> Unit = {},
    onOpenCurveEditor: () -> Unit = {},
    onOpen3dGlsl: () -> Unit = {},
    onOpenMediaPool: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    val density = LocalDensity.current
    val fontScale = density.fontScale
    // Non-delegated animation State<T> read strictly inside drawBehind (preserves KinetixRecomp == 0).
    // sashDraggingState & sashClampedState are hoisted from KinetixStudioApp so ancestor-Box Layer B
    // drag gestures drive the pill animation without recomposing KinetixStudioApp.
    val pillHeightState =
        animateDpAsState(
            targetValue = if (sashDraggingState.value) 54.dp else 36.dp,
            animationSpec = studioMotionSpec(tween(StudioMotion.SHORT_MS, easing = StudioMotion.StandardEasing)),
            label = "sashPillHeight",
        )
    val pillColorState =
        animateColorAsState(
            targetValue =
                when {
                    sashClampedState.value -> colors.semanticWarn
                    sashDraggingState.value -> colors.accentPrimary
                    else -> colors.inkMuted
                },
            animationSpec =
                studioMotionSpec(
                    tween(
                        durationMillis = if (sashClampedState.value) 120 else StudioMotion.SHORT_MS,
                        easing = StudioMotion.StandardEasing,
                    ),
                ),
            label = "sashPillColor",
        )

    // System-bar and display-cutout insets are already applied and consumed by
    // KinetixStudioApp (Scaffold WindowInsets.safeDrawing + .padding(innerPadding).consumeWindowInsets(innerPadding)).
    Column(
        modifier =
            modifier
                .fillMaxSize()
                .background(colors.canvas),
    ) {
        topBarSlot(Modifier.fillMaxWidth().height(38.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.dividerHairline))
        BoxWithConstraints(modifier = Modifier.fillMaxWidth().weight(1f)) {
            val totalW = maxWidth
            val bodyHeight = maxHeight
            val gutterDp = 12.dp
            val netW = (totalW - gutterDp).coerceAtLeast(1.dp)
            SideEffect { onNetWidthDpChanged(netW.value) }
            val bounds = computePhoneLandscapeSplitBounds(netW.value)
            // Read splitFractionState strictly inside BoxWithConstraints so KinetixStudioApp has 0 recompositions.
            val clamped = splitFractionState.floatValue.coerceIn(bounds.start, bounds.endInclusive)
            val leftW = netW * clamped
            val rightW = (netW - leftW).coerceAtLeast(0.dp)
            val subBarHeight = 36.dp
            val sashHeight = (bodyHeight - subBarHeight - 1.dp).coerceAtLeast(0.dp)
            val currentOnChange by rememberUpdatedState(onSplitFractionChange)
            val currentOnReset by rememberUpdatedState(onResetSplitFraction)

            Row(modifier = Modifier.fillMaxSize()) {
                // Left Pane: 100% Live Unoccluded Viewport
                Box(Modifier.width(leftW).fillMaxHeight().background(colors.canvas)) {
                    previewSlot(Modifier.fillMaxSize())
                }
                // Layer A — 12.dp Visual Sash Gutter. Zero pointerInput here: both the
                // 48.dp-corridor drag AND the 12.dp gutter double-tap reset run inside
                // Layer B's single unified awaitEachGesture loop on the common ancestor Box.
                Box(
                    modifier =
                        Modifier
                            .width(gutterDp)
                            .fillMaxHeight()
                            .background(colors.canvas)
                            .drawBehind {
                                val hairlineW = 1.dp.toPx()
                                drawRect(
                                    color = colors.dividerHairline,
                                    topLeft = Offset((size.width - hairlineW) / 2f, 0f),
                                    size = Size(hairlineW, size.height),
                                )
                                val pillW = 3.dp.toPx()
                                val pillH = pillHeightState.value.toPx()
                                val pillColor = pillColorState.value
                                drawRoundRect(
                                    color = pillColor,
                                    topLeft = Offset((size.width - pillW) / 2f, (size.height - pillH) / 2f),
                                    size = Size(pillW, pillH),
                                    cornerRadius = CornerRadius(pillW / 2f, pillW / 2f),
                                )
                            },
                ) {
                    // Semantics-only 48.dp-wide overhanging adjustable node (zero .pointerInput)
                    // placed at x = -24.dp (24.dp Left Viewport + 12.dp gutter + 12.dp right-pane
                    // leading margin = 48.dp exact, 0.dp spillover into interactive Right Pane).
                    // NOTE: this Compose version has no Role.Slider; progressBarRangeInfo +
                    // setProgress carry the adjustable-slider contract (same treatment as
                    // StudioCapsuleSlider in StudioComponents.kt).
                    Layout(
                        modifier = Modifier.offset(y = subBarHeight + 1.dp),
                        content = {
                            Box(
                                modifier =
                                    Modifier.semantics {
                                        contentDescription = "Resize viewport and editor split"
                                        progressBarRangeInfo = ProgressBarRangeInfo(clamped, bounds)
                                        setProgress { target ->
                                            currentOnChange(target.coerceIn(bounds.start, bounds.endInclusive))
                                            true
                                        }
                                        customActions =
                                            listOf(
                                                CustomAccessibilityAction("Reset split ratio") {
                                                    currentOnReset()
                                                    true
                                                },
                                            )
                                    },
                            )
                        },
                    ) { measurables, _ ->
                        val gutterPx = gutterDp.roundToPx()
                        val sashHeightPx = sashHeight.roundToPx().coerceAtLeast(0)
                        val hitW = maxOf(gutterPx, 48.dp.roundToPx())
                        val hitPlaceable = measurables[0].measure(Constraints.fixed(hitW, sashHeightPx))
                        layout(gutterPx, sashHeightPx) {
                            hitPlaceable.placeRelative(x = -24.dp.roundToPx(), y = 0)
                        }
                    }
                }
                // Right Pane: Segmented Sub-Bar (0.dp spillover) + Pane Body (12.dp leading margin)
                Column(
                    modifier = Modifier.width(rightW).fillMaxHeight().background(colors.surfaceChrome),
                ) {
                    LandscapeRightSubBar(
                        paneWidthDp = rightW.value,
                        fontScale = fontScale,
                        activeSegment = activeSegment,
                        onSelectSegment = onSelectSegment,
                        onOpenNodeStudio = onOpenNodeStudio,
                        onOpenCurveEditor = onOpenCurveEditor,
                        onOpen3dGlsl = onOpen3dGlsl,
                        onOpenMediaPool = onOpenMediaPool,
                        onResetSplitFraction = onResetSplitFraction,
                        modifier = Modifier.fillMaxWidth().height(subBarHeight),
                    )
                    Box(Modifier.fillMaxWidth().height(1.dp).background(colors.dividerHairline))
                    // 12.dp non-interactive leading margin strictly in Pane Body below the 36.dp sub-bar.
                    // Incoming segment body fades in over 120ms (EnterEasing, snap() under LocalReduceMotion)
                    // strictly in graphicsLayer { alpha } with zero layout/clipping flicker or Left Viewport touch.
                    val bodyAlpha = remember { Animatable(1f) }
                    var lastSegment by remember { mutableStateOf(activeSegment) }
                    val bodyFadeSpec =
                        studioMotionSpec(tween<Float>(120, easing = StudioMotion.EnterEasing))
                    val reduceMotion = LocalReduceMotion.current
                    LaunchedEffect(activeSegment) {
                        if (lastSegment == activeSegment) return@LaunchedEffect
                        lastSegment = activeSegment
                        if (reduceMotion) {
                            bodyAlpha.snapTo(1f)
                        } else {
                            bodyAlpha.snapTo(0f)
                            bodyAlpha.animateTo(1f, animationSpec = bodyFadeSpec)
                        }
                    }
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .padding(start = 12.dp)
                                .graphicsLayer { alpha = bodyAlpha.value },
                    ) {
                        when (activeSegment) {
                            LandscapeRightSegment.TIMELINE -> timelineSlot(Modifier.fillMaxSize())
                            LandscapeRightSegment.FX_COLOR -> fxInspectorSlot(Modifier.fillMaxSize())
                            LandscapeRightSegment.AUDIO -> audioMixerSlot(Modifier.fillMaxSize())
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LandscapeRightSubBar(
    paneWidthDp: Float,
    fontScale: Float,
    activeSegment: LandscapeRightSegment,
    onSelectSegment: (LandscapeRightSegment) -> Unit,
    onOpenNodeStudio: () -> Unit,
    onOpenCurveEditor: () -> Unit,
    onOpen3dGlsl: () -> Unit,
    onOpenMediaPool: () -> Unit,
    onResetSplitFraction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    val tier = classifyLandscapeSubBarTier(paneWidthDp, fontScale)
    var paneMenuExpanded by remember { mutableStateOf(false) }
    var segmentMenuExpanded by remember { mutableStateOf(false) }
    Row(
        modifier =
            modifier
                .semantics { heading() }
                .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        when (tier) {
            LandscapeSubBarTier.FULL_TABS,
            LandscapeSubBarTier.COMPACT_TABS,
            -> {
                LandscapeRightSegment.entries.forEach { segment ->
                    LandscapeSegmentPill(
                        segment = segment,
                        label = if (tier == LandscapeSubBarTier.FULL_TABS) segment.fullLabel else segment.compactLabel,
                        selected = segment == activeSegment,
                        onClick = { onSelectSegment(segment) },
                    )
                }
            }

            LandscapeSubBarTier.DROPDOWN -> {
                Box {
                    Box(
                        modifier =
                            Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 36.dp)
                                .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                                .background(colors.surfaceControl)
                                .semantics {
                                    contentDescription = "Active pane: ${activeSegment.fullLabel}"
                                }.clickable(role = Role.Button) { segmentMenuExpanded = true }
                                .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = activeSegment.compactLabel,
                                color = colors.inkPrimary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Icon(
                                imageVector = StudioIcons.ChevronDown,
                                contentDescription = null,
                                tint = colors.inkSecondary,
                                modifier = Modifier.width(16.dp).height(16.dp),
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = segmentMenuExpanded,
                        onDismissRequest = { segmentMenuExpanded = false },
                    ) {
                        LandscapeRightSegment.entries.forEach { segment ->
                            DropdownMenuItem(
                                text = { Text(segment.fullLabel) },
                                onClick = {
                                    segmentMenuExpanded = false
                                    onSelectSegment(segment)
                                },
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.weight(1f))
        Box {
            Box(
                modifier =
                    Modifier
                        .defaultMinSize(minWidth = 36.dp, minHeight = 36.dp)
                        .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                        .clickable(role = Role.Button) { paneMenuExpanded = true },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = StudioIcons.MoreVert,
                    contentDescription = "Pane menu",
                    tint = colors.inkSecondary,
                    modifier = Modifier.width(18.dp).height(18.dp),
                )
            }
            DropdownMenu(
                expanded = paneMenuExpanded,
                onDismissRequest = { paneMenuExpanded = false },
            ) {
                DropdownMenuItem(
                    text = { Text("Node Studio") },
                    onClick = {
                        paneMenuExpanded = false
                        onOpenNodeStudio()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Curve Editor") },
                    onClick = {
                        paneMenuExpanded = false
                        onOpenCurveEditor()
                    },
                )
                DropdownMenuItem(
                    text = { Text("3D & GLSL") },
                    onClick = {
                        paneMenuExpanded = false
                        onOpen3dGlsl()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Media Pool") },
                    onClick = {
                        paneMenuExpanded = false
                        onOpenMediaPool()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Reset split ratio") },
                    onClick = {
                        paneMenuExpanded = false
                        onResetSplitFraction()
                    },
                )
            }
        }
    }
}

@Composable
private fun LandscapeSegmentPill(
    segment: LandscapeRightSegment,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    // Non-delegated animateColorAsState read strictly inside drawBehind (zero by delegation).
    val tabColorState =
        animateColorAsState(
            targetValue = if (selected) colors.surfaceControl else Color.Transparent,
            animationSpec = studioMotionSpec(tween(StudioMotion.SHORT_MS, easing = StudioMotion.StandardEasing)),
            label = "landscape_tab_${segment.name}",
        )
    val shape = RoundedCornerShape(StudioShapeTokens.radiusSm)
    Box(
        modifier =
            Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 36.dp)
                .clip(shape)
                .drawBehind {
                    drawRoundRect(
                        color = tabColorState.value,
                        cornerRadius = CornerRadius(StudioShapeTokens.radiusSm.toPx()),
                    )
                }.semantics {
                    this.selected = selected
                    stateDescription = if (selected) "Active" else "Inactive"
                    contentDescription = segment.fullLabel
                }.clickable(role = Role.Tab) { onClick() }
                .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) colors.accentPrimary else colors.inkSecondary,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun CompactPortraitShell(
    compactChrome: Boolean,
    focusMode: StudioFocusMode,
    previewSlot: @Composable (Modifier) -> Unit,
    timelineSlot: @Composable (Modifier) -> Unit,
    topBarSlot: @Composable (Modifier) -> Unit,
    telemetrySlot: @Composable (Modifier) -> Unit = {},
    bottomSheetSlot: @Composable () -> Unit = {},
    bottomDockSlot: (@Composable (Modifier) -> Unit)? = null,
    compactPortraitChrome: Boolean = false,
) {
    val weights =
        AdaptiveViewportLayoutMath.weightsFor(StudioLayoutMode.COMPACT_PORTRAIT, focusMode)
    Column(modifier = Modifier.fillMaxSize()) {
        topBarSlot(
            Modifier
                .fillMaxWidth()
                .height(if (compactPortraitChrome) 40.dp else 48.dp),
        )
        HDivider()
        previewSlot(
            Modifier
                .fillMaxWidth()
                .weight(weights.previewHeightWeight),
        )
        HDivider()
        // TASK-012C: telemetrySlot intentionally not rendered in Portrait (kept as
        // an ignored defaulted parameter for backward compatibility) so Portrait
        // renders zero duplicate telemetry bars and restores the 496.dp safe-height budget.
        timelineSlot(
            Modifier
                .fillMaxWidth()
                .weight(weights.timelineHeightWeight),
        )
        bottomDockSlot?.let { dock ->
            HDivider()
            dock(
                Modifier
                    .fillMaxWidth()
                    .background(LocalKinetixColors.current.surfaceChrome)
                    .height(if (compactPortraitChrome) 48.dp else 56.dp),
            )
        }
    }
    bottomSheetSlot()
}

@Composable
fun MediumFoldableShell(
    previewSlot: @Composable (Modifier) -> Unit,
    timelineSlot: @Composable (Modifier) -> Unit,
    sidePanelSlot: @Composable (Modifier) -> Unit,
    topBarSlot: @Composable (Modifier) -> Unit,
) {
    // FIX-005: vertical/width split from AdaptiveViewportLayoutMath (focus-independent).
    val weights =
        AdaptiveViewportLayoutMath.weightsFor(StudioLayoutMode.MEDIUM_FOLDABLE, StudioFocusMode.BALANCED)
    Column(modifier = Modifier.fillMaxSize()) {
        topBarSlot(Modifier.fillMaxWidth().height(48.dp))
        HDivider()
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(weights.previewHeightWeight),
        ) {
            previewSlot(
                Modifier
                    .weight(weights.previewWidthWeight)
                    .fillMaxHeight(),
            )
            // Static 16.dp center spacer (zero androidx.window dep) + 1.dp hairline dividers on both panes.
            VDivider()
            Spacer(Modifier.width(16.dp).fillMaxHeight().background(LocalKinetixColors.current.surfaceChrome))
            VDivider()
            sidePanelSlot(
                Modifier
                    .weight(weights.sidePanelWidthWeight)
                    .fillMaxHeight(),
            )
        }
        HDivider()
        timelineSlot(
            Modifier
                .fillMaxWidth()
                .weight(weights.timelineHeightWeight),
        )
    }
}

@Composable
fun ExpandedDesktopShell(
    previewSlot: @Composable (Modifier) -> Unit,
    timelineSlot: @Composable (Modifier) -> Unit,
    sidePanelSlot: @Composable (Modifier) -> Unit,
    topBarSlot: @Composable (Modifier) -> Unit,
    mediaPoolSlot: @Composable (Modifier) -> Unit = {},
) {
    // FIX-005: vertical split from AdaptiveViewportLayoutMath; the fixed
    // 240.dp media pool / weight(1f) preview / 280.dp side rails are preserved.
    val weights =
        AdaptiveViewportLayoutMath.weightsFor(StudioLayoutMode.EXPANDED_DESKTOP, StudioFocusMode.BALANCED)
    Column(modifier = Modifier.fillMaxSize()) {
        topBarSlot(Modifier.fillMaxWidth().height(48.dp))
        HDivider()
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(weights.previewHeightWeight),
        ) {
            mediaPoolSlot(
                Modifier
                    .width(240.dp)
                    .fillMaxHeight(),
            )
            VDivider()
            previewSlot(
                Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
            VDivider()
            sidePanelSlot(
                Modifier
                    .width(280.dp)
                    .fillMaxHeight(),
            )
        }
        HDivider()
        timelineSlot(
            Modifier
                .fillMaxWidth()
                .weight(weights.timelineHeightWeight),
        )
    }
}

@Composable
fun FullscreenExitOverlay(
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    val shape = RoundedCornerShape(StudioShapeTokens.radiusPill)
    Box(
        modifier = modifier.fillMaxSize(),
    ) {
        TextButton(
            onClick = onExit,
            modifier =
                Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .displayCutoutPadding()
                    .padding(12.dp)
                    .height(48.dp)
                    .clip(shape)
                    .background(colors.scrimModal, shape),
        ) {
            Text("Exit", color = colors.inkPrimary)
        }
    }
}

/**
 * TASK-012D §2.2 active BSP shell: a single vertical stack hosting the studio
 * top bar, the BSP workspace (sash-resizable tree), Portrait contextual clip
 * bar + bottom dock, and the modal bottom-sheet host. The legacy
 * [StudioShellRouter] shells above stay intact for existing unit tests, but the
 * app no longer routes through the blocking landscape scrim drawer path.
 */
@Composable
fun BspWorkspaceShell(
    topBarSlot: @Composable (Modifier) -> Unit,
    bspContentSlot: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    portrait: Boolean = false,
    telemetrySlot: @Composable (Modifier) -> Unit = {},
    contextualClipBarSlot: (@Composable (Modifier) -> Unit)? = null,
    bottomDockSlot: (@Composable (Modifier) -> Unit)? = null,
    bottomSheetSlot: @Composable () -> Unit = {},
) {
    Column(modifier = modifier.fillMaxSize()) {
        topBarSlot(Modifier.fillMaxWidth())
        HDivider()
        if (portrait) {
            telemetrySlot(Modifier.fillMaxWidth())
            contextualClipBarSlot?.invoke(Modifier.fillMaxWidth())
        }
        bspContentSlot(Modifier.fillMaxWidth().weight(1f))
        if (portrait && bottomDockSlot != null) {
            HDivider()
            bottomDockSlot.invoke(
                Modifier
                    .fillMaxWidth()
                    .background(LocalKinetixColors.current.surfaceChrome),
            )
        }
    }
    bottomSheetSlot()
}

/**
 * TASK-012D §5.3: 1-tap contextual clip bar. Appears directly above the lower
 * BSP pane on Phone Portrait while a clip is selected; Reduce-Motion aware and
 * every chip keeps a >= 48.dp touch target.
 */
@Composable
internal fun StudioContextualClipBar(
    modifier: Modifier,
    holder: StudioStateHolder,
    minTouchTarget: Dp,
) {
    val colors = LocalKinetixColors.current
    val reduceMotion = LocalReduceMotion.current
    val clipId = holder.selectedClipIdState.value
    AnimatedVisibility(
        visible = clipId != null,
        enter = if (reduceMotion) EnterTransition.None else fadeIn(),
        exit = if (reduceMotion) ExitTransition.None else fadeOut(),
        modifier = modifier,
    ) {
        val currentClipId = clipId ?: return@AnimatedVisibility
        val clip =
            holder.timeline.demoState
                .activeComposition()
                .clips[currentClipId]
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(colors.surfaceChrome)
                    .heightIn(min = if (minTouchTarget <= 40.dp) 40.dp else 48.dp)
                    .padding(horizontal = 4.dp)
                    .semantics {
                        contentDescription = "Contextual Clip Bar"
                    }.testTag("contextual_clip_bar"),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            @Composable
            fun ClipChip(
                label: String,
                icon: androidx.compose.ui.graphics.vector.ImageVector,
                onClick: () -> Unit,
            ) {
                Column(
                    modifier =
                        Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                            .clickable(role = Role.Button, onClick = onClick)
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = label,
                        tint = colors.inkSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = label,
                        color = colors.inkSecondary,
                        fontSize = 9.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            ClipChip("Split", StudioIcons.Scissors) {
                holder.timeline.splitClip(currentClipId, holder.playheadUsState.longValue)
            }
            ClipChip("FX", StudioIcons.Sliders) {
                holder.sidePanelTabState.intValue = 0
                holder.bspController.togglePortraitBottomPane(WorkspacePaneType.INSPECTOR_FX)
            }
            ClipChip("Color", StudioIcons.Layers) {
                holder.sidePanelTabState.intValue = 0
                holder.bspController.togglePortraitBottomPane(WorkspacePaneType.INSPECTOR_FX)
            }
            ClipChip(
                if (clip?.audio?.isMuted == true) "Unmute" else "Mute",
                StudioIcons.VolumeUp,
            ) {
                if (clip != null) {
                    holder.timeline.applyEdit(
                        audioMixerUpdateClipAudio(
                            holder.timeline.demoState,
                            currentClipId,
                            clip.audio.copy(isMuted = !clip.audio.isMuted),
                        ),
                    )
                }
            }
            ClipChip("Speed", StudioIcons.Undo) {
                val rate = (clip?.timeRemap as? com.kinetix3d.model.TimeRemapSpec.ConstantRate)?.rate ?: 1f
                val next =
                    when {
                        rate <= 0.75f -> 1f
                        rate <= 1.5f -> 2f
                        else -> 0.5f
                    }
                holder.timeline.resetClipSpeedToConstant(currentClipId, next)
            }
            ClipChip("Delete", StudioIcons.Delete) {
                holder.timeline.deleteClip(currentClipId)
            }
            ClipChip("Close", StudioIcons.Close) {
                holder.selectedClipIdState.value = null
            }
        }
    }
}
