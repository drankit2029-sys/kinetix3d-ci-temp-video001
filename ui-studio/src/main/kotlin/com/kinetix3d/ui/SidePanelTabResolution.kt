/*
 * Kinetix3D Studio — :ui-studio
 * Side-panel tab resolution extracted from StudioSidePanelHost.kt: preserves
 * STAGE_3D_GLSL_TAB = 8 and resolves compact deck tabs before the canonical
 * resolver, coercing a stale TRACKPAD_TAB = 4 to FX & Color (0).
 */

package com.kinetix3d.ui

import com.kinetix3d.ui.workspace.WorkspacePaneType

internal fun resolveEffectiveSidePanelTabWithStage3d(
    requestedTabId: Int,
    showDeckTabs: Boolean,
    allowCompactDeckTabs: Boolean = false,
): Pair<Int, Int> =
    when (requestedTabId) {
        STAGE_3D_GLSL_TAB -> {
            0 to STAGE_3D_GLSL_TAB
        }

        TRACKPAD_TAB -> {
            0 to 0
        }

        MASK_TAB -> {
            if (allowCompactDeckTabs || showDeckTabs) {
                0 to MASK_TAB
            } else {
                resolveEffectiveSidePanelTab(requestedTabId, showDeckTabs)
            }
        }

        CURVE_TAB -> {
            if (allowCompactDeckTabs || showDeckTabs) {
                0 to CURVE_TAB
            } else {
                resolveEffectiveSidePanelTab(requestedTabId, showDeckTabs)
            }
        }

        else -> {
            resolveEffectiveSidePanelTab(requestedTabId, showDeckTabs)
        }
    }

/** Contextual-bar inspector entries that route into the 4-pill inspector. */
enum class InspectorOpenEntry { FX, Transform, Color, Mask, Stage3dGlsl }

/** Pill index (0..3) targeted by each contextual-bar inspector entry. */
internal fun inspectorPillForOpenEntry(entry: InspectorOpenEntry): Int =
    when (entry) {
        InspectorOpenEntry.FX -> 0
        InspectorOpenEntry.Transform -> 1
        InspectorOpenEntry.Color, InspectorOpenEntry.Mask -> 2
        InspectorOpenEntry.Stage3dGlsl -> 3
    }

/** Portrait phones open the non-modal half-sheet; everything else docks INSPECTOR_FX. */
internal fun opensPortraitHalfSheet(formFactor: StudioFormFactor): Boolean =
    formFactor == StudioFormFactor.COMPACT_PORTRAIT || formFactor == StudioFormFactor.STANDARD_PORTRAIT

/** "Open in Node Comp" always routes to the Node Studio workspace pane. */
internal fun nodeCompEntryPane(): WorkspacePaneType = WorkspacePaneType.NODE_STUDIO
