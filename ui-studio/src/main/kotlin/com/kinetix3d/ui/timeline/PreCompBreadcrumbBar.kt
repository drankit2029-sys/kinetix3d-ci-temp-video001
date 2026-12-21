package com.kinetix3d.ui.timeline

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.ui.state.PreCompCrumb
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.LocalLargeTouchTargets
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioSurfaceClickable
import com.kinetix3d.ui.theme.studioTouchTarget
import kotlinx.coroutines.flow.first

/**
 * TASK-061 WS-2: compact breadcrumb bar for nested pre-composition navigation.
 *
 * Renders nothing at depth 0 (a single root entry) so it never steals timeline space in the
 * common case. The active (rightmost) crumb is strictly non-clickable and is kept visible by
 * scrolling the trail to its end after every stack change or layout change.
 */
@Composable
fun PreCompBreadcrumbBar(
    entries: List<PreCompCrumb>,
    onBackClick: () -> Unit,
    onCrumbClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
) {
    if (entries.size <= 1) return
    val colors = LocalKinetixColors.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val fontScale = LocalDensity.current.fontScale
    val largeTouchTargets = LocalLargeTouchTargets.current
    val touchTarget = studioTouchTarget(compactDp = 32.dp)
    BoxWithConstraints(
        modifier = modifier.fillMaxWidth().background(colors.surfaceChrome),
    ) {
        val maxCrumbWidth = if (maxWidth <= 320.dp || fontScale >= 1.5f) 128.dp else 168.dp
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                        .testTag("precomp_breadcrumb_bar"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier =
                        Modifier
                            .studioSurfaceClickable(
                                shape = RoundedCornerShape(StudioShapeTokens.radiusMd),
                                minTouchW = touchTarget,
                                minTouchH = touchTarget,
                                role = Role.Button,
                                onClick = onBackClick,
                            ).semantics { contentDescription = "Back to parent composition" }
                            .testTag("precomp_back_button"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = StudioIcons.ArrowRight,
                        contentDescription = null,
                        tint = colors.inkPrimary,
                        modifier =
                            Modifier
                                .size(18.dp)
                                .graphicsLayer { scaleX = if (isRtl) 1f else -1f },
                    )
                }
                Box(
                    modifier = Modifier.weight(1f).height(IntrinsicSize.Min),
                ) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .horizontalScroll(scrollState)
                                .testTag("precomp_breadcrumb_scroll_row"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        entries.forEachIndexed { index, entry ->
                            if (index > 0) {
                                Icon(
                                    imageVector = StudioIcons.ChevronDown,
                                    contentDescription = null,
                                    tint = colors.inkMuted,
                                    modifier =
                                        Modifier
                                            .size(12.dp)
                                            .graphicsLayer { rotationZ = if (isRtl) 90f else -90f },
                                )
                            }
                            val isActive = index == entries.lastIndex
                            Box(
                                modifier =
                                    Modifier
                                        .defaultMinSize(minWidth = touchTarget, minHeight = touchTarget)
                                        .then(
                                            if (isActive) {
                                                Modifier.semantics(mergeDescendants = true) {
                                                    contentDescription = entry.label
                                                    stateDescription = "Current"
                                                }
                                            } else {
                                                Modifier.studioSurfaceClickable(
                                                    shape = RoundedCornerShape(StudioShapeTokens.radiusPill),
                                                    role = Role.Button,
                                                    onClick = { onCrumbClick(index) },
                                                )
                                            },
                                        ).testTag("precomp_crumb_$index"),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier =
                                        Modifier
                                            .clip(RoundedCornerShape(StudioShapeTokens.radiusPill))
                                            .background(
                                                if (isActive) colors.accentSoft else colors.surfaceControl,
                                            ).padding(horizontal = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = entry.label,
                                        color = if (isActive) colors.accentPrimary else colors.inkSecondary,
                                        fontSize = 12.sp,
                                        lineHeight = 16.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.widthIn(max = maxCrumbWidth),
                                    )
                                }
                            }
                        }
                    }
                    if (scrollState.value > 0) {
                        Box(
                            modifier =
                                Modifier
                                    .align(Alignment.CenterStart)
                                    .fillMaxHeight()
                                    .width(20.dp)
                                    .background(
                                        Brush.horizontalGradient(
                                            colorStops =
                                                *(
                                                    if (isRtl) {
                                                        arrayOf(
                                                            0f to Color.Transparent,
                                                            0.4f to colors.surfaceChrome,
                                                            1f to colors.surfaceChrome,
                                                        )
                                                    } else {
                                                        arrayOf(
                                                            0f to colors.surfaceChrome,
                                                            0.6f to colors.surfaceChrome,
                                                            1f to Color.Transparent,
                                                        )
                                                    }
                                                ),
                                        ),
                                    ).testTag("precomp_breadcrumb_overflow_cue"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = StudioIcons.ChevronDown,
                                contentDescription = null,
                                tint = colors.inkMuted,
                                modifier =
                                    Modifier
                                        .size(12.dp)
                                        .graphicsLayer { rotationZ = if (isRtl) -90f else 90f },
                            )
                        }
                    }
                    if (scrollState.value < scrollState.maxValue) {
                        Box(
                            modifier =
                                Modifier
                                    .align(Alignment.CenterEnd)
                                    .fillMaxHeight()
                                    .width(20.dp)
                                    .background(
                                        Brush.horizontalGradient(
                                            colorStops =
                                                *(
                                                    if (isRtl) {
                                                        arrayOf(
                                                            0f to colors.surfaceChrome,
                                                            0.6f to colors.surfaceChrome,
                                                            1f to Color.Transparent,
                                                        )
                                                    } else {
                                                        arrayOf(
                                                            0f to Color.Transparent,
                                                            0.4f to colors.surfaceChrome,
                                                            1f to colors.surfaceChrome,
                                                        )
                                                    }
                                                ),
                                        ),
                                    ).testTag("precomp_breadcrumb_trailing_overflow_cue"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = StudioIcons.ChevronDown,
                                contentDescription = null,
                                tint = colors.inkMuted,
                                modifier =
                                    Modifier
                                        .size(12.dp)
                                        .graphicsLayer { rotationZ = if (isRtl) 90f else -90f },
                            )
                        }
                    }
                }
            }
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(colors.dividerHairline),
            )
        }
        LaunchedEffect(
            entries.size,
            entries.lastOrNull()?.compId,
            maxWidth,
            fontScale,
            largeTouchTargets,
        ) {
            val prevMax = scrollState.maxValue
            withFrameNanos { }
            withFrameNanos { }
            if (scrollState.maxValue == prevMax || scrollState.maxValue == Int.MAX_VALUE) {
                snapshotFlow { scrollState.maxValue }.first { it < Int.MAX_VALUE }
            }
            scrollState.scrollTo(scrollState.maxValue)
        }
    }
}
