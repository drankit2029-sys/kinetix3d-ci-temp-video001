package com.kinetix3d.ui.workspace

/**
 * The canonical BSP preset for every [WorkspaceFormFactor].
 *
 * Every preset uses pinned, deterministic ids: `pane-viewport`, `pane-timeline`,
 * `pane-inspector`, `pane-media`, `split-root`, `split-secondary` and (for
 * DESKTOP_EXPANDED) `split-tertiary`.
 */
fun defaultWorkspaceBspTree(formFactor: WorkspaceFormFactor): WorkspaceBspNode =
    when (formFactor) {
        WorkspaceFormFactor.COMPACT_PORTRAIT -> {
            portraitPreset(ratio = 0.44f)
        }

        WorkspaceFormFactor.STANDARD_PORTRAIT -> {
            portraitPreset(ratio = 0.46f)
        }

        WorkspaceFormFactor.PHONE_LANDSCAPE -> {
            landscapePreset(ratio = 0.56f)
        }

        WorkspaceFormFactor.FOLDABLE_UNFOLDED -> {
            WorkspaceBspNode.Split(
                splitId = "split-root",
                axis = BspSplitAxis.HORIZONTAL,
                ratio = 0.50f,
                first = viewportLeaf(),
                second =
                    WorkspaceBspNode.Split(
                        splitId = "split-secondary",
                        axis = BspSplitAxis.VERTICAL,
                        ratio = 0.52f,
                        first = timelineLeaf(),
                        second = inspectorLeaf(),
                    ),
            )
        }

        WorkspaceFormFactor.TABLET_PORTRAIT -> {
            WorkspaceBspNode.Split(
                splitId = "split-root",
                axis = BspSplitAxis.VERTICAL,
                ratio = 0.46f,
                first = viewportLeaf(),
                second =
                    WorkspaceBspNode.Split(
                        splitId = "split-secondary",
                        axis = BspSplitAxis.HORIZONTAL,
                        ratio = 0.60f,
                        first = timelineLeaf(),
                        second = inspectorLeaf(),
                    ),
            )
        }

        WorkspaceFormFactor.TABLET_LANDSCAPE -> {
            WorkspaceBspNode.Split(
                splitId = "split-root",
                axis = BspSplitAxis.HORIZONTAL,
                ratio = 0.48f,
                first = viewportLeaf(),
                second =
                    WorkspaceBspNode.Split(
                        splitId = "split-secondary",
                        axis = BspSplitAxis.VERTICAL,
                        ratio = 0.54f,
                        first = timelineLeaf(),
                        second = inspectorLeaf(),
                    ),
            )
        }

        WorkspaceFormFactor.DESKTOP_EXPANDED -> {
            WorkspaceBspNode.Split(
                splitId = "split-root",
                axis = BspSplitAxis.HORIZONTAL,
                ratio = 0.18f,
                first = mediaLeaf(),
                second =
                    WorkspaceBspNode.Split(
                        splitId = "split-secondary",
                        axis = BspSplitAxis.HORIZONTAL,
                        ratio = 0.54f,
                        first = viewportLeaf(),
                        second =
                            WorkspaceBspNode.Split(
                                splitId = "split-tertiary",
                                axis = BspSplitAxis.VERTICAL,
                                ratio = 0.54f,
                                first = timelineLeaf(),
                                second = inspectorLeaf(),
                            ),
                    ),
            )
        }
    }

private fun portraitPreset(ratio: Float): WorkspaceBspNode =
    WorkspaceBspNode.Split(
        splitId = "split-root",
        axis = BspSplitAxis.VERTICAL,
        ratio = ratio,
        first = viewportLeaf(),
        second = timelineLeaf(),
    )

private fun landscapePreset(ratio: Float): WorkspaceBspNode =
    WorkspaceBspNode.Split(
        splitId = "split-root",
        axis = BspSplitAxis.HORIZONTAL,
        ratio = ratio,
        first = viewportLeaf(),
        second = timelineLeaf(),
    )

private fun viewportLeaf(): WorkspaceBspNode.Leaf = WorkspaceBspNode.Leaf("pane-viewport", WorkspacePaneType.VIEWPORT)

private fun timelineLeaf(): WorkspaceBspNode.Leaf = WorkspaceBspNode.Leaf("pane-timeline", WorkspacePaneType.TIMELINE)

private fun inspectorLeaf(): WorkspaceBspNode.Leaf =
    WorkspaceBspNode.Leaf("pane-inspector", WorkspacePaneType.INSPECTOR_FX)

private fun mediaLeaf(): WorkspaceBspNode.Leaf = WorkspaceBspNode.Leaf("pane-media", WorkspacePaneType.MEDIA_POOL)
