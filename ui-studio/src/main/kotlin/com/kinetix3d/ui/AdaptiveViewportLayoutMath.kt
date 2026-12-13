/*
 * Kinetix3D Studio — :ui-studio
 * Pure-JVM adaptive shell weights and safe-content geometry for FIX-005.
 * Zero Compose/Android imports so this is unit-testable on the JVM.
 */

package com.kinetix3d.ui

/** Balanced shell proportions (fractions, not dp) for one form factor + focus mode. */
data class AdaptiveShellWeights(
    val previewHeightWeight: Float,
    val timelineHeightWeight: Float,
    val previewWidthWeight: Float,
    val sidePanelWidthWeight: Float,
    val topBarHeightDp: Int,
)

/** Screen rect remaining after system-bar / display-cutout insets are removed. */
data class SafeContentRect(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
)

object AdaptiveViewportLayoutMath {
    /**
     * Exact balanced proportions per form factor. Vertical weights always sum
     * to 1f. Medium foldable and expanded desktop intentionally ignore
     * [focusMode] (their vertical split is fixed; the side panel / media pool
     * rails stay pinned in the shells).
     *
     * [inlineInspectorActive] (TASK-012D) guarantees the Portrait live preview
     * keeps >= 42% of the height when the lower BSP pane hosts the FX/Audio/3D
     * inspector, while preserving the exact legacy weights otherwise.
     */
    fun weightsFor(
        layoutMode: StudioLayoutMode,
        focusMode: StudioFocusMode,
        inlineInspectorActive: Boolean = false,
    ): AdaptiveShellWeights {
        val weights = balancedWeightsFor(layoutMode, focusMode)
        if (!inlineInspectorActive || layoutMode != StudioLayoutMode.COMPACT_PORTRAIT) return weights
        val clampedPreview = weights.previewHeightWeight.coerceAtLeast(0.42f)
        return weights.copy(
            previewHeightWeight = clampedPreview,
            timelineHeightWeight = (1f - clampedPreview).coerceAtLeast(0f),
        )
    }

    private fun balancedWeightsFor(
        layoutMode: StudioLayoutMode,
        focusMode: StudioFocusMode,
    ): AdaptiveShellWeights =
        when (layoutMode) {
            StudioLayoutMode.COMPACT_PORTRAIT -> {
                when (focusMode) {
                    StudioFocusMode.BALANCED -> {
                        AdaptiveShellWeights(
                            previewHeightWeight = 0.46f,
                            timelineHeightWeight = 0.54f,
                            previewWidthWeight = 1f,
                            sidePanelWidthWeight = 0f,
                            topBarHeightDp = 44,
                        )
                    }

                    StudioFocusMode.FOCUS_PREVIEW -> {
                        AdaptiveShellWeights(
                            previewHeightWeight = 0.56f,
                            timelineHeightWeight = 0.44f,
                            previewWidthWeight = 1f,
                            sidePanelWidthWeight = 0f,
                            topBarHeightDp = 44,
                        )
                    }

                    StudioFocusMode.FOCUS_TIMELINE -> {
                        AdaptiveShellWeights(
                            previewHeightWeight = 0.34f,
                            timelineHeightWeight = 0.66f,
                            previewWidthWeight = 1f,
                            sidePanelWidthWeight = 0f,
                            topBarHeightDp = 44,
                        )
                    }

                    StudioFocusMode.FOCUS_DECK -> {
                        AdaptiveShellWeights(
                            previewHeightWeight = 0.28f,
                            timelineHeightWeight = 0.72f,
                            previewWidthWeight = 1f,
                            sidePanelWidthWeight = 0f,
                            topBarHeightDp = 44,
                        )
                    }
                }
            }

            StudioLayoutMode.COMPACT_LANDSCAPE -> {
                // TASK-008E §4.2: uniform phone-landscape weights across ALL focus
                // modes: preview takes the full width (side panel is an overlay
                // drawer), 32.dp top bar, 0.42/0.58 balanced split.
                when (focusMode) {
                    StudioFocusMode.BALANCED -> {
                        AdaptiveShellWeights(
                            previewHeightWeight = 0.42f,
                            timelineHeightWeight = 0.58f,
                            previewWidthWeight = 1f,
                            sidePanelWidthWeight = 0f,
                            topBarHeightDp = 32,
                        )
                    }

                    StudioFocusMode.FOCUS_PREVIEW -> {
                        AdaptiveShellWeights(
                            previewHeightWeight = 0.64f,
                            timelineHeightWeight = 0.36f,
                            previewWidthWeight = 1f,
                            sidePanelWidthWeight = 0f,
                            topBarHeightDp = 32,
                        )
                    }

                    StudioFocusMode.FOCUS_TIMELINE, StudioFocusMode.FOCUS_DECK -> {
                        AdaptiveShellWeights(
                            previewHeightWeight = 0.28f,
                            timelineHeightWeight = 0.72f,
                            previewWidthWeight = 1f,
                            sidePanelWidthWeight = 0f,
                            topBarHeightDp = 32,
                        )
                    }
                }
            }

            StudioLayoutMode.MEDIUM_FOLDABLE -> {
                AdaptiveShellWeights(
                    previewHeightWeight = 0.58f,
                    timelineHeightWeight = 0.42f,
                    previewWidthWeight = 0.58f,
                    sidePanelWidthWeight = 0.42f,
                    topBarHeightDp = 44,
                )
            }

            StudioLayoutMode.EXPANDED_DESKTOP -> {
                AdaptiveShellWeights(
                    previewHeightWeight = 0.58f,
                    timelineHeightWeight = 0.42f,
                    previewWidthWeight = 0.54f,
                    sidePanelWidthWeight = 0.28f,
                    topBarHeightDp = 44,
                )
            }
        }

    /**
     * Clamps negative insets to 0, caps origins at the screen bounds, and
     * guarantees `width >= 0` / `height >= 0` without Int overflow: every
     * subtraction is between values already coerced into `0..screenSize`.
     */
    fun computeSafeContentRect(
        screenWidth: Int,
        screenHeight: Int,
        insetLeft: Int,
        insetTop: Int,
        insetRight: Int,
        insetBottom: Int,
    ): SafeContentRect {
        val safeWidth = screenWidth.coerceAtLeast(0)
        val safeHeight = screenHeight.coerceAtLeast(0)
        val left = insetLeft.coerceAtLeast(0).coerceAtMost(safeWidth)
        val top = insetTop.coerceAtLeast(0).coerceAtMost(safeHeight)
        val width =
            (safeWidth - left).coerceAtLeast(0).let { remaining ->
                (remaining - insetRight.coerceAtLeast(0)).coerceAtLeast(0)
            }
        val height =
            (safeHeight - top).coerceAtLeast(0).let { remaining ->
                (remaining - insetBottom.coerceAtLeast(0)).coerceAtLeast(0)
            }
        return SafeContentRect(left = left, top = top, width = width, height = height)
    }
}
