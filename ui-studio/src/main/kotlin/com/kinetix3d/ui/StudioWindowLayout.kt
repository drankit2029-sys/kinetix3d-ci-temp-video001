/*
 * Kinetix3D Studio — :ui-studio
 * Pure layout classifier for adaptive multi-form-factor shells.
 */

package com.kinetix3d.ui

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class StudioLayoutMode {
    COMPACT_LANDSCAPE,
    COMPACT_PORTRAIT,
    MEDIUM_FOLDABLE,
    EXPANDED_DESKTOP,
}

enum class StudioFocusMode {
    BALANCED,
    FOCUS_TIMELINE,
    FOCUS_PREVIEW,
    FOCUS_DECK,
}

/**
 * Phase 5D workspace mode. TIMELINE keeps the classic NLE shell; NODE_STUDIO
 * swaps the timeline slot for the Obsidian [NodeStudioCanvas] while keeping
 * the single permanently mounted preview surface (0x0 parking, zero
 * SurfaceView detach / EGL teardown) and the hoisted PlaybackClock intact.
 */
enum class StudioWorkspaceMode {
    TIMELINE,
    NODE_STUDIO,
}

/**
 * Phase 6D: single mutually-exclusive Layer-1 viewport overlay mode. Replaces
 * Phase 5D's independent boolean flags so at most one interactive overlay owns
 * the preview surface at a time.
 */
enum class ViewportOverlayMode {
    NONE,
    POLYGON_PEN,
    VIEWER_SPLIT,
    STAGE_3D_CAMERA,
}

/**
 * TASK-020 §3.4: single source of truth. Legacy routing is always derived from
 * [classifyStudioFormFactor] so the two classifiers can never disagree.
 */
fun classifyStudioLayout(
    widthDp: Int,
    heightDp: Int,
): StudioLayoutMode = classifyStudioFormFactor(widthDp, heightDp).toLegacyLayoutMode()

/**
 * TASK-012C: contiguous 6-bucket form-factor classifier (zero (w, h) gaps).
 * Phone-first: COMPACT_PORTRAIT keeps the smallest chrome, PHONE_LANDSCAPE is the
 * 560..839 x 340..479 two-pane split bucket, and foldables/tablets/desktop share 48.dp
 * touch targets.
 */
enum class StudioFormFactor {
    COMPACT_PORTRAIT,
    STANDARD_PORTRAIT,
    PHONE_LANDSCAPE,
    FOLDABLE_UNFOLDED,
    TABLET_LANDSCAPE,
    DESKTOP_EXPANDED,
    ;

    val timelineTrackHeightDp: Dp
        get() = if (this == COMPACT_PORTRAIT) 44.dp else 48.dp

    val paneSubBarHeightDp: Dp
        get() = if (this == COMPACT_PORTRAIT) 28.dp else 36.dp

    val minTouchTargetDp: Dp
        get() = if (this == COMPACT_PORTRAIT || this == PHONE_LANDSCAPE) 36.dp else 48.dp

    fun toLegacyLayoutMode(): StudioLayoutMode =
        when (this) {
            COMPACT_PORTRAIT, STANDARD_PORTRAIT -> StudioLayoutMode.COMPACT_PORTRAIT
            PHONE_LANDSCAPE -> StudioLayoutMode.COMPACT_LANDSCAPE
            FOLDABLE_UNFOLDED -> StudioLayoutMode.MEDIUM_FOLDABLE
            TABLET_LANDSCAPE, DESKTOP_EXPANDED -> StudioLayoutMode.EXPANDED_DESKTOP
        }
}

/**
 * TASK-020 §3.4: [widthDp]/[heightDp] are pre-inset window dimensions while
 * [safeHeightDp] is the post-inset content height. Keeping them separate means a
 * tall window under a huge status/navigation inset can still downgrade to
 * COMPACT_PORTRAIT without corrupting the landscape/tablet classification.
 */
fun classifyStudioFormFactor(
    widthDp: Int,
    heightDp: Int,
    safeHeightDp: Int = heightDp,
): StudioFormFactor {
    val width = widthDp.coerceAtLeast(0)
    val height = heightDp.coerceAtLeast(0)
    val safeH = safeHeightDp.coerceAtLeast(0)
    return when {
        width >= 1440 && height >= 480 -> StudioFormFactor.DESKTOP_EXPANDED
        width > height && height < 480 && width >= 480 -> StudioFormFactor.PHONE_LANDSCAPE
        width >= 840 && height >= 480 -> StudioFormFactor.TABLET_LANDSCAPE
        width >= 600 && height >= 480 -> StudioFormFactor.FOLDABLE_UNFOLDED
        width in 360..599 && height >= 480 && safeH >= 434 -> StudioFormFactor.STANDARD_PORTRAIT
        else -> StudioFormFactor.COMPACT_PORTRAIT
    }
}

fun useCompactTimelineChrome(
    layoutMode: StudioLayoutMode,
    heightDp: Int,
): Boolean =
    layoutMode == StudioLayoutMode.COMPACT_LANDSCAPE ||
        (layoutMode == StudioLayoutMode.COMPACT_PORTRAIT && heightDp < 480)

data class StudioLayoutMetrics(
    val topBarHeight: Dp,
    val timelineTrackHeight: Dp,
    val timelineRulerHeight: Dp,
    val minTouchTarget: Dp,
    val compactChrome: Boolean,
)

fun studioLayoutMetrics(
    layoutMode: StudioLayoutMode,
    heightDp: Int,
): StudioLayoutMetrics {
    val compact = useCompactTimelineChrome(layoutMode, heightDp)
    return StudioLayoutMetrics(
        topBarHeight = if (layoutMode == StudioLayoutMode.COMPACT_LANDSCAPE) 0.dp else 44.dp,
        timelineTrackHeight = if (compact) 40.dp else 44.dp,
        timelineRulerHeight = 28.dp,
        minTouchTarget = if (compact) 32.dp else 44.dp,
        compactChrome = compact,
    )
}
