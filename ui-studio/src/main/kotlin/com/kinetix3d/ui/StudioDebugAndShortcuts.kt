/*
 * Kinetix3D Studio — :ui-studio
 * Extracted Obsidian sheets/panels/dialogs from KinetixStudioApp.kt: side panel,
 * portrait bottom sheet, timeline deck, compact bottom dock, media-pool column,
 * and every modal dialog (shortcuts, markers, media, tags, projects, EQ, settings).
 */

package com.kinetix3d.ui

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.kinetix3d.evaluator.KeyframeEvaluator
import com.kinetix3d.media.AudioTrackExtractor
import com.kinetix3d.media.ExtractAudioResult
import com.kinetix3d.media.ProxyDecisionPolicy
import com.kinetix3d.media.ScheduledClip
import com.kinetix3d.model.AudioBusSpec
import com.kinetix3d.model.AudioClipPayload
import com.kinetix3d.model.BlendMode
import com.kinetix3d.model.BuiltInTransitions
import com.kinetix3d.model.ClipAudioSpec
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CurveClipboardKind
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.DirtyRenderLock
import com.kinetix3d.model.ExtractedAudioProjectHelper
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.HardwareTier
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeGraphTopologyHelper
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.ProjectEditor
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.StudioClipboardHelper
import com.kinetix3d.model.TextClipPayload
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.model.VideoClipPayload
import com.kinetix3d.model.displayName
import com.kinetix3d.platform.api.PlatformApi
import com.kinetix3d.platform.project.PortableProjectArchive
import com.kinetix3d.platform.project.ProjectSummary
import com.kinetix3d.render.BlendModeMapper
import com.kinetix3d.render.KinetixRenderView
import com.kinetix3d.render.LoupeSpec
import com.kinetix3d.render.RenderStats
import com.kinetix3d.render.demoClipGraph
import com.kinetix3d.render.demoCompositeGraph
import com.kinetix3d.render.demoEffectsGraph
import com.kinetix3d.render.demoKernelGraph
import com.kinetix3d.render.glsl.BuiltinGlslRecipes
import com.kinetix3d.render.glsl.GlslSandboxValidator
import com.kinetix3d.render.glsl.GlslValidationResult
import com.kinetix3d.ui.state.NodeGraphCoordinator
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioThemeId
import com.kinetix3d.ui.workspace.WorkspacePaneType
import com.kinetix3d.ui.workspace.classifyWorkspaceFormFactor
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------
// Debug automation (FLAG_DEBUGGABLE-gated test harness)
// ---------------------------------------------------------------------------

internal fun shouldAdoptImportedAspect(importMode: String?): Boolean = importMode != "overlay_v2"

internal fun isAudioMixerDebugAction(debugFx: String?): Boolean = debugFx == "audio_mixer"

internal fun resolveOverlayDebugEffects(existingEffects: List<String>): List<String> =
    existingEffects.filter { it.isNotBlank() && it != "composite" }.ifEmpty { listOf("composite") }

internal fun debugFxSchemaId(effectToken: String): String? =
    when (effectToken.trim().lowercase()) {
        "color" -> "kinetix.color-suite"
        "warp" -> "kinetix.warp"
        "glitch" -> "kinetix.glitch"
        "vectorify" -> "kinetix.vectorify"
        "keyer" -> "kinetix.keyer"
        "oscillate" -> "kinetix.oscillate"
        "optics" -> "kinetix.optics"
        "style" -> "kinetix.layer-style"
        "corner" -> "kinetix.corner-pin"
        "composite" -> "kinetix.composite"
        else -> null
    }

internal fun spliceDebugEffectsIntoClipGraph(
    existingGraph: NodeGraph,
    effects: List<String>,
): NodeGraph {
    var updated = existingGraph
    effects.forEachIndexed { index, effect ->
        val schemaId = debugFxSchemaId(effect) ?: return@forEachIndexed
        val alreadyPresent = updated.nodes.values.any { it.schemaId == schemaId }
        if (!alreadyPresent) {
            updated =
                NodeGraphTopologyHelper.insertOperatorAutoSplice(
                    graph = updated,
                    schemaId = schemaId,
                    modeId = null,
                    newNodeId = "debug_fx_${effect.trim().lowercase()}_${updated.nodes.size}_$index",
                )
        }
    }
    return updated
}

internal fun dismissAllModals(holder: StudioStateHolder) {
    holder.showSettingsState.value = false
    holder.showProjectsState.value = false
    holder.showMediaState.value = false
    holder.showMarkersState.value = false
    holder.showShortcutsState.value = false
    holder.showEqState.value = false
    holder.showPortraitSheetState.value = false
    holder.showOperatorSearchState.value = false
    holder.operatorSearchActiveState.value = false
    holder.tagAssetIdState.value = null
    holder.precisionPillActiveState.value = false
    holder.nodeGraph.showPresetManagerState.value = false
    holder.export.showExportSheetState.value = false
    holder.nodeGraph.showGlslEditorState.value = false
    holder.showPresetShareSheetState.value = false
    holder.showPrivacySheetState.value = false
    holder.showStarterTemplatesState.value = false
    holder.showPermissionsHubState.value = false
    holder.showOssLicensesState.value = false
    holder.showSaveWorkspacePresetDialogState.value = false
    holder.showTrackpadSheetState.value = false
    holder.bspController.exitSplitMode()
}

@Composable
internal fun StudioDebugAutomationEffect(
    holder: StudioStateHolder,
    debugAutomation: DebugAutomationConfig?,
    effectiveNodeGraph: NodeGraph,
    overlayClipProvider: () -> TimelineClipUi?,
    overlaySourcePathProvider: () -> String?,
    debugImportCompletedNonce: Long = 0L,
    platformApi: PlatformApi? = null,
    onFlushBeforeExport: suspend () -> Unit = {},
    timingCardExpandedState: MutableState<Boolean>? = null,
    onDebugThemeSelect: (StudioThemeId) -> Unit = {},
) {
    val timeline = holder.timeline
    val media = holder.mediaImport
    val nodeGraph = holder.nodeGraph
    val export = holder.export
    val dbgAutomationContext = LocalContext.current
    val dbgConfiguration = LocalConfiguration.current
    val dbgDensity = LocalDensity.current
    val dbgWindowSize = LocalWindowInfo.current.containerSize
    // The intent handlers below outlive composition; keep them on the latest
    // configuration/window without restarting the effect (which would re-apply intents).
    val currentDbgConfiguration by rememberUpdatedState(dbgConfiguration)
    val currentDbgDensity by rememberUpdatedState(dbgDensity)
    val currentDbgWindowSize by rememberUpdatedState(dbgWindowSize)

    // TASK-020 §3.4: prefer the real window box; configuration is a cold-start fallback only.
    fun windowSizeDp(): Pair<Int, Int> {
        val size = currentDbgWindowSize
        val configuration = currentDbgConfiguration
        return if (size.width > 0 && size.height > 0) {
            with(currentDbgDensity) {
                (size.width / density).toInt() to (size.height / density).toInt()
            }
        } else {
            configuration.screenWidthDp to configuration.screenHeightDp
        }
    }
    val dbgScope = rememberCoroutineScope()
    val (dbgWindowWidthDp, dbgWindowHeightDp) = windowSizeDp()
    val dbgLayoutMode = classifyStudioLayout(dbgWindowWidthDp, dbgWindowHeightDp)
    val currentOnDebugThemeSelect by rememberUpdatedState(onDebugThemeSelect)
    val isDebuggable =
        (dbgAutomationContext.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    fun applyDebugTheme(intent: android.content.Intent?) {
        if (!isDebuggable) return
        intent
            ?.getStringExtra("kinetix_debug_theme")
            ?.let { key -> currentOnDebugThemeSelect(StudioThemeId.fromStorageKey(key)) }
    }

    fun applyBspIntent(intent: android.content.Intent?) {
        if (!isDebuggable || intent == null) return
        val controller = holder.bspController
        // The controller boots at STANDARD_PORTRAIT and only adopts the real
        // form factor on the first layout pass; debug intents must mutate the
        // same tree the renderer will classify, not the startup placeholder.
        val (windowWidthDp, windowHeightDp) = windowSizeDp()
        val classifiedFormFactor =
            classifyWorkspaceFormFactor(windowWidthDp, windowHeightDp)
        if (controller.formFactorState.value != classifiedFormFactor) {
            controller.onFormFactorChanged(classifiedFormFactor)
        }
        if (intent.getBooleanExtra("kinetix_bsp_reset", false)) {
            controller.resetLayout()
        }
        intent.getStringExtra("kinetix_bsp_swap")?.let { spec ->
            val parts = spec.split(":", limit = 2)
            if (parts.size == 2) {
                val requestedType =
                    if (parts[1] == "STAGE_3D_GLSL") {
                        WorkspacePaneType.INSPECTOR_FX
                    } else {
                        WorkspacePaneType.entries.firstOrNull { it.name == parts[1] }
                    }
                requestedType?.let { controller.swapPaneType(parts[0], it) }
            }
        }
        intent.getStringExtra("kinetix_bsp_ratio")?.let { spec ->
            val parts = spec.split(":", limit = 2)
            val ratio = parts.getOrNull(1)?.toFloatOrNull()
            if (parts.isNotEmpty() && ratio != null) {
                controller.updateLiveSashRatio(parts[0], ratio)
                controller.commitSashRatio(parts[0])
            }
        }
        intent.getStringExtra("kinetix_bsp_preset_save")?.let { controller.saveCustomPreset(it) }
        intent.getStringExtra("kinetix_bsp_preset_apply")?.let { controller.applyCustomPreset(it) }
        intent.getStringExtra("kinetix_bsp_preset_delete")?.let { controller.deleteCustomPreset(it) }
        if (intent.getBooleanExtra("kinetix_bsp_split", false)) {
            controller.focusedPaneIdState.value?.let { controller.splitPane(it) }
        }
        if (intent.getBooleanExtra("kinetix_bsp_join", false)) {
            controller.focusedPaneIdState.value?.let { controller.joinPane(it) }
        }
        if (intent.getBooleanExtra("kinetix_bsp_split_mode", false)) {
            controller.enterSplitMode()
        }
        intent.getStringExtra("kinetix_debug_lower_deck")?.let { deck ->
            val pane =
                when (deck.lowercase(java.util.Locale.US)) {
                    "fx" -> WorkspacePaneType.INSPECTOR_FX
                    "audio" -> WorkspacePaneType.AUDIO_MIXER
                    "media" -> WorkspacePaneType.MEDIA_POOL
                    "timeline" -> WorkspacePaneType.TIMELINE
                    else -> null
                }
            pane?.let { controller.setPortraitBottomPaneType(it) }
        }
        if (intent.getBooleanExtra("kinetix_debug_open_settings", false)) {
            holder.showSettingsState.value = true
        }
        if (intent.getBooleanExtra("kinetix_debug_select_first_clip", false)) {
            val firstClipId =
                holder.timeline.demoState
                    .activeComposition()
                    .clips.keys
                    .firstOrNull()
                    ?: run {
                        TextClipFactory.appendTextClip(holder, holder.playheadUsState.longValue)
                        holder.timeline.demoState
                            .activeComposition()
                            .clips.keys
                            .firstOrNull()
                    }
            holder.selectedClipIdState.value = firstClipId
        }
        if (intent.getBooleanExtra("kinetix_debug_autoplay", false)) {
            holder.playback.isPlayingState.value = true
        }
    }

    // Cold start can report IntSize.Zero for one frame: wait for the real window
    // box before applying debug BSP intents so 900x490 never misclassifies.
    var initialBspIntentApplied by remember(dbgAutomationContext) { mutableStateOf(false) }
    LaunchedEffect(dbgWindowSize) {
        if (dbgWindowSize.width > 0 && dbgWindowSize.height > 0 && !initialBspIntentApplied) {
            initialBspIntentApplied = true
            applyBspIntent((dbgAutomationContext as? android.app.Activity)?.intent)
        }
    }
    DisposableEffect(dbgAutomationContext) {
        val activity = dbgAutomationContext as? androidx.activity.ComponentActivity
        applyDebugTheme((dbgAutomationContext as? android.app.Activity)?.intent)
        val listener =
            androidx.core.util.Consumer<android.content.Intent> { newIntent ->
                applyDebugTheme(newIntent)
                applyBspIntent(newIntent)
            }
        activity?.addOnNewIntentListener(listener)
        onDispose {
            activity?.removeOnNewIntentListener(listener)
        }
    }
    LaunchedEffect(debugAutomation, debugImportCompletedNonce) {
        val cfg = debugAutomation ?: return@LaunchedEffect
        if (cfg.importUri != null && debugImportCompletedNonce != cfg.nonce) return@LaunchedEffect
        if (cfg.openProjects || cfg.openSettings || cfg.openExportSheet ||
            cfg.simulateThermalLevel != null || cfg.importArchivePath != null ||
            cfg.openNodeStudio || cfg.openGraphEditor || cfg.openStage3D || cfg.openFxSheet
        ) {
            dismissAllModals(holder)
        }
        // TASK-046: archive import runs first so later hooks (seek/FX/text/export) see
        // the imported project; a rejected archive must never crash or open a dialog.
        cfg.importArchivePath?.let { archivePath ->
            withContext(Dispatchers.IO) {
                val targetDir =
                    File(dbgAutomationContext.filesDir, "projects/debug-imported-${System.nanoTime()}")
                        .apply { mkdirs() }
                try {
                    val result =
                        FileInputStream(File(archivePath)).use { stream ->
                            PortableProjectArchive.importArchiveFromStream(
                                inputStream = stream,
                                targetProjectDir = targetDir,
                            )
                        }
                    timeline.applyEdit(result.projectState)
                    timeline.clipDuckingByClipIdState.value = emptyMap()
                    holder.postStatusBanner("Archive imported")
                    runCatching {
                        Log.i(
                            "KinetixDebug",
                            "archive_import_result status=ok projectId=${result.projectState.projectId}",
                        )
                    }
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    targetDir.deleteRecursively()
                    // Non-blocking banner only: Phase 4 fuzzes malformed archives, so a
                    // blocking dialog_archive_error would wedge the soak.
                    holder.postStatusBanner("Archive rejected")
                    runCatching {
                        Log.i("KinetixDebug", "archive_import_result status=rejected reason=${t.message}")
                    }
                }
            }
        }
        cfg.simulateThermalLevel?.let { holder.thermalOverrideForDebugState.value = it }
        cfg.sidePanelTab?.let { holder.sidePanelTabState.intValue = it.coerceIn(0, STAGE_3D_GLSL_TAB) }
        if (cfg.openProjects) {
            holder.showProjectsState.value = true
        }
        if (cfg.openSettings) {
            holder.showSettingsState.value = true
        }
        if (cfg.detectBeats) {
            holder.launchBeatDetection(dbgScope, dbgAutomationContext)
        }
        val importedAsset =
            cfg.importPath?.let { path ->
                media.importMediaFile(File(path), persistToPrefs = false)?.also { asset ->
                    if (!shouldAdoptImportedAspect(cfg.importMode)) {
                        // P0-B: V2 overlay PiP composite - never replaces V1 or mutates canvas aspect ratio
                        val priorEffects = nodeGraph.selectedEffectsState.value
                        val beforeIds =
                            timeline.demoState
                                .activeComposition()
                                .clips.keys
                        timeline.addOverlay(
                            playheadUs = holder.playheadUsState.longValue,
                            activeMediaPath = asset.uri,
                        )
                        val afterComp = timeline.demoState.activeComposition()
                        val newV2Id =
                            (afterComp.clips.keys - beforeIds).firstOrNull()
                                ?: afterComp.clips.values
                                    .lastOrNull {
                                        it.trackId != "V1" && (it.payload is VideoClipPayload || it.assetId != null)
                                    }?.clipId
                        if (newV2Id != null) {
                            val compositeGraph =
                                demoCompositeGraph(nodeGraph.compositeBlendModeState.intValue.toFloat())
                            timeline.updateClipNodeGraph(
                                newV2Id,
                                compositeGraph,
                                status = "V2 overlay composite attached",
                            )
                            syncNodeGraphFromClip(nodeGraph, compositeGraph)
                            // Preserve any non-composite FX (e.g., "color") already active before overlay_v2 attach
                            nodeGraph.selectedEffectsState.value = resolveOverlayDebugEffects(priorEffects)
                            timeline.selectedClipIdState.value = newV2Id
                        }
                    } else {
                        // P0-D: Primary V1 preview import + CanvasAspectPreset & 1080p export dimension adoption
                        media.selectAssetForPreview(asset, persistToPrefs = false, persistToStore = false)
                        val adoptedPreset =
                            when {
                                asset.height > asset.width && asset.width > 0 -> CanvasAspectPreset.RATIO_9_16
                                asset.width > 0 && asset.width == asset.height -> CanvasAspectPreset.RATIO_1_1
                                else -> CanvasAspectPreset.RATIO_16_9
                            }
                        val presets = exportResolutionPresetsFor(adoptedPreset)
                        val default1080p = presets.getOrNull(1) ?: presets.first()
                        // Adaptation: the contract's timeline.updateCanvasAspectPreset(adoptedPreset)
                        // has no counterpart in this codebase; the export dimensions carry the
                        // adopted preset exactly as P0-D shipped it.
                        export.exportWidthState.intValue = default1080p.width
                        export.exportHeightState.intValue = default1080p.height
                    }
                }
            }
        if (cfg.fullscreen) {
            holder.previewFullscreenState.value = true
        }
        if (cfg.autoPlay) {
            holder.playback.isPlayingState.value = true
        }
        if (cfg.openTrackpad) {
            holder.showTrackpadSheetState.value = true
        }
        if (cfg.openGraphEditor) {
            if (holder.viewportOverlayModeState.value == ViewportOverlayMode.POLYGON_PEN) {
                holder.viewportOverlayModeState.value = ViewportOverlayMode.NONE
            }
            holder.sidePanelTabState.intValue = CURVE_TAB
            holder.lowerDeckTabState.intValue = LOWER_DECK_CURVE
            // TASK-046: CURVE_TAB is coerced to FX inside StudioBottomSheetHost
            // (showDeckTabs=false), so mount the curve editor in the lower BSP pane.
            holder.showPortraitSheetState.value = false
            holder.showLandscapeFxDrawerState.value = false
            holder.bspController.focusOrSwapWorkspacePane(WorkspacePaneType.CURVE_EDITOR)
        }
        if (cfg.enableOnionSkin) {
            holder.onionSkinEnabledState.value = true
            runCatching { Log.i("KinetixWorkflow", "event=viewport_toggle tool=onion_skin enabled=true") }
        }
        if (cfg.enablePolygonPen) {
            holder.showLandscapeFxDrawerState.value = false
            holder.viewportOverlayModeState.value = ViewportOverlayMode.POLYGON_PEN
        }
        // Phase 5D Node Studio workspace (clock stays hoisted across the swap)
        if (cfg.openNodeStudio) {
            holder.showPortraitSheetState.value = false
            holder.showLandscapeFxDrawerState.value = false
            holder.workspaceModeState.value = StudioWorkspaceMode.NODE_STUDIO
            // TASK-046: also swap the lower BSP pane so the canvas mounts even
            // after a prior CUJ swapped it to CURVE_EDITOR.
            holder.bspController.focusOrSwapWorkspacePane(WorkspacePaneType.NODE_STUDIO)
        }
        // Phase 5D operator deep search sheet
        if (cfg.openOperatorSearch) {
            holder.showOperatorSearchState.value = true
        }
        // Phase 5D A/B viewer split: switch workspace back to TIMELINE, show preview,
        // close any open modal/search sheet BEFORE enabling split so it is never occluded.
        if (cfg.enableViewerSplit) {
            holder.workspaceModeState.value = StudioWorkspaceMode.TIMELINE
            holder.previewVisibleState.value = true
            holder.previewFullscreenState.value = false
            holder.showOperatorSearchState.value = false
            holder.operatorSearchActiveState.value = false
            nodeGraph.showPresetManagerState.value = false
            holder.showShortcutsState.value = false
            holder.showSettingsState.value = false
            holder.showOssLicensesState.value = false
            holder.showProjectsState.value = false
            holder.showMediaState.value = false
            holder.showMarkersState.value = false
            holder.showEqState.value = false
            holder.showPortraitSheetState.value = false
            holder.tagAssetIdState.value = null
            holder.precisionPillActiveState.value = false
            // mutually exclusive with pen/loupe
            if (holder.viewportOverlayModeState.value == ViewportOverlayMode.POLYGON_PEN) {
                holder.viewportOverlayModeState.value = ViewportOverlayMode.NONE
            }
            holder.loupeActiveState.value = false
            holder.renderViewState.value?.setLoupeSpec(LoupeSpec())
            holder.compareNodeIdState.value =
                holder.compareNodeIdState.value
                    ?: effectiveNodeGraph.nodes.keys.firstOrNull { it != effectiveNodeGraph.outputNodeId }
            holder.viewportOverlayModeState.value = ViewportOverlayMode.VIEWER_SPLIT
            runCatching { Log.i("KinetixWorkflow", "event=viewport_toggle tool=ab_split enabled=true") }
            holder.renderViewState.value?.setViewerSplit(
                compareNodeId =
                    holder.compareNodeIdState.value ?: effectiveNodeGraph.nodes.keys.firstOrNull {
                        it != effectiveNodeGraph.outputNodeId
                    },
                splitFraction = holder.splitFractionState.floatValue,
            )
        }
        // Phase 6D: export studio sheet
        if (cfg.openExportSheet) {
            export.showExportSheetState.value = true
        }
        // Phase 6D: 3D stage preview must never be occluded by a modal/workspace swap.
        if (cfg.openStage3D) {
            export.showExportSheetState.value = false
            nodeGraph.showGlslEditorState.value = false
            holder.workspaceModeState.value = StudioWorkspaceMode.TIMELINE
            holder.previewVisibleState.value = true
            val g = effectiveNodeGraph
            if (g.nodes.values.none { it.schemaId == Stage3DAndSimSchemas.STAGE3D_ID }) {
                val stageId = "stage3d-preview"
                val inputId = g.nodes[NodeSchemaIds.GROUP_INPUT]?.nodeId
                val outputId = g.nodes[NodeSchemaIds.GROUP_OUTPUT]?.nodeId
                var nodes =
                    g.nodes.put(
                        stageId,
                        GraphNode(
                            nodeId = stageId,
                            schemaId = Stage3DAndSimSchemas.STAGE3D_ID,
                            inputs =
                                if (inputId != null) {
                                    persistentMapOf("clipSource" to NodeInput.FromNode(inputId))
                                } else {
                                    persistentMapOf()
                                },
                        ),
                    )
                if (outputId != null) {
                    val outNode = nodes.getValue(outputId)
                    nodes =
                        nodes.put(
                            outputId,
                            outNode.copy(inputs = outNode.inputs.put("clipSource", NodeInput.FromNode(stageId))),
                        )
                }
                // TASK-P0D §2.4: chain WBOIT Particles3D after Stage3D so the capture
                // exercises Filament alpha-over + WBOIT particles over live video.
                val particlesId = "particles3d-preview"
                if (nodes.values.none { it.schemaId == Stage3DAndSimSchemas.PARTICLES3D_ID }) {
                    var pNodes =
                        nodes.put(
                            particlesId,
                            GraphNode(
                                nodeId = particlesId,
                                schemaId = Stage3DAndSimSchemas.PARTICLES3D_ID,
                                inputs = persistentMapOf("clipSource" to NodeInput.FromNode(stageId)),
                                params =
                                    persistentMapOf(
                                        "transparencyMode" to ParamChannel.constant(2f),
                                        "wboitEnabled" to ParamChannel.constant(1f),
                                        "count" to ParamChannel.constant(1_000f),
                                        "exportCount" to ParamChannel.constant(2_000f),
                                    ),
                            ),
                        )
                    if (outputId != null) {
                        val outNode2 = pNodes.getValue(outputId)
                        pNodes =
                            pNodes.put(
                                outputId,
                                outNode2.copy(
                                    inputs = outNode2.inputs.put("clipSource", NodeInput.FromNode(particlesId)),
                                ),
                            )
                    }
                    nodes = pNodes
                }
                nodeGraph.nodeStudioGraphState.value = g.copy(nodes = nodes)
            }
            holder.viewportOverlayModeState.value = ViewportOverlayMode.STAGE_3D_CAMERA
            // TASK-046: STAGE_3D_GLSL_TAB (8) survives showDeckTabs=false, so the
            // portrait sheet mounts Stage3DInspectorPanel (stage3d_reset_camera).
            if (dbgLayoutMode == StudioLayoutMode.COMPACT_PORTRAIT) {
                holder.sidePanelTabState.intValue = STAGE_3D_GLSL_TAB
                holder.showPortraitSheetState.value = true
                holder.showLandscapeFxDrawerState.value = false
            }
        }
        // Phase 6D: live GLSL editor (export sheet closes first).
        if (cfg.openGlslEditor) {
            export.showExportSheetState.value = false
            nodeGraph.showGlslEditorState.value = true
        }
        // TASK-006F: deterministic paused-frame debug extras (Gate B). Forced last
        // so it always wins over autoplay: exact pts + exact FX selection.
        if (isAudioMixerDebugAction(cfg.debugFx)) {
            export.showExportSheetState.value = false
            holder.playback.isPlayingState.value = false
            if (holder.selectedClipIdState.value == null) {
                val compNow = timeline.demoState.activeComposition()
                holder.selectedClipIdState.value =
                    compNow.clips.values
                        .firstOrNull { it.sourceOutUs > it.sourceInUs }
                        ?.clipId
                        ?: compNow.clips.values
                            .firstOrNull()
                            ?.clipId
            }
            holder.showEqState.value = true
            runCatching { Log.i("KinetixWorkflow", "event=audio_mixer_open") }
        } else if (cfg.debugFx != null || cfg.seekUs >= 0L) {
            if (cfg.debugFx != null || !cfg.autoPlay) {
                holder.playback.isPlayingState.value = false
            }
            holder.playback.onPlayheadChange(cfg.seekUs.takeIf { it >= 0L } ?: 2_000_000L)
            if (cfg.debugFx == null && cfg.autoPlay) {
                holder.playback.isPlayingState.value = true
            }
            cfg.debugFx?.let { fx ->
                val requestedEffects =
                    if (fx == "clean") {
                        emptyList()
                    } else {
                        fx.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    }
                val selectedClipId = timeline.selectedClipIdState.value
                val existingClipGraph =
                    selectedClipId?.let {
                        timeline.demoState
                            .activeComposition()
                            .clips[it]
                            ?.nodeGraph
                    }
                if (
                    selectedClipId != null &&
                    existingClipGraph != null &&
                    existingClipGraph.nodes.containsKey(existingClipGraph.outputNodeId) &&
                    StudioClipboardHelper.countEffects(existingClipGraph) > 0 &&
                    requestedEffects.isNotEmpty()
                ) {
                    val updatedGraph = spliceDebugEffectsIntoClipGraph(existingClipGraph, requestedEffects)
                    timeline.updateClipNodeGraph(
                        clipId = selectedClipId,
                        updatedGraph = updatedGraph,
                        status = "Debug FX ${cfg.debugFx}",
                    )
                    syncNodeGraphFromClip(nodeGraph, updatedGraph)
                } else {
                    nodeGraph.nodeStudioGraphState.value = null
                    nodeGraph.selectedEffectsState.value = requestedEffects
                }
            }
        }
        // TASK-046 E2E hooks: strictly after seek/debugFx (so FX lands on V1, not the new
        // TextClip) and strictly before the export block.
        if (cfg.splitAtPlayhead) {
            val playheadUs = holder.playheadUsState.longValue
            val targetId =
                holder.timeline.selectedClipIdState.value
                    ?: holder.timeline.demoState
                        .activeComposition()
                        .clips
                        .values
                        .firstOrNull { playheadUs in (it.timelineInUs + 1L)..(it.timelineOutUs - 1L) }
                        ?.clipId
            if (targetId != null) {
                holder.timeline.splitClip(targetId, playheadUs)
            } else {
                holder.timeline.splitAll(playheadUs)
            }
            runCatching { Log.i("KinetixDebug", "split_done playheadUs=$playheadUs targetId=$targetId") }
        }
        cfg.trimEndUs?.let { newOutUs ->
            val targetId =
                holder.timeline.selectedClipIdState.value
                    ?: holder.timeline.demoState
                        .activeComposition()
                        .clips
                        .values
                        .firstOrNull { it.payload !is AudioClipPayload }
                        ?.clipId
            val clip =
                targetId?.let {
                    holder.timeline.demoState
                        .activeComposition()
                        .clips[it]
                }
            if (clip != null && newOutUs > clip.timelineInUs) {
                holder.timeline.commitTrim(clip.clipId, clip.timelineInUs, newOutUs)
                runCatching { Log.i("KinetixDebug", "trim_done clipId=${clip.clipId} newOutUs=$newOutUs") }
            }
        }
        cfg.addText2d?.let { text ->
            TextClipFactory.appendTextClip(holder, holder.playheadUsState.longValue, text.ifBlank { "Title" })
            runCatching {
                Log.i("KinetixDebug", "text2d_added clipId=${holder.timeline.selectedClipIdState.value}")
            }
        }
        if (cfg.exportInUs >= 0L && cfg.exportOutUs > cfg.exportInUs) {
            holder.inPointUsState.longValue = cfg.exportInUs
            holder.outPointUsState.longValue = cfg.exportOutUs
            val sourceUri = importedAsset?.uri ?: media.activeMediaPathState.value
            val activeOverlayClip = overlayClipProvider()
            val resolvedOverlayPath =
                if (activeOverlayClip != null || nodeGraph.selectedEffectsState.value == listOf("composite")) {
                    overlaySourcePathProvider()
                } else {
                    null
                }
            val resolvedOverlayPtsOffsetUs =
                if (resolvedOverlayPath != null) {
                    activeOverlayClip?.let { it.sourceInUs - it.startUs } ?: 0L
                } else {
                    0L
                }
            if (sourceUri != null) {
                val dbgContext = dbgAutomationContext
                export.snapshotContextProvider = { dbgContext }
                export.snapshotProjectProvider = { holder.timeline.demoState }
                val dbgExportRequest =
                    export.buildExportRequest(
                        sourcePath = sourceUri,
                        startUs = cfg.exportInUs,
                        durationUs = cfg.exportOutUs - cfg.exportInUs,
                        width = export.exportWidthState.intValue,
                        height = export.exportHeightState.intValue,
                        fps = timeline.demoState.settings.fps,
                        effects = nodeGraph.selectedEffectsState.value,
                        overlayPath = resolvedOverlayPath,
                        overlayPtsOffsetUs = resolvedOverlayPtsOffsetUs,
                        bitRate = export.exportBitRateState.intValue,
                        format =
                            cfg.exportFormat
                                ?.let { name -> runCatching { ExportFormat.valueOf(name) }.getOrNull() }
                                ?: ExportFormat.MP4_H264,
                        projectId = timeline.demoState.projectId,
                    )
                onFlushBeforeExport()
                export.dispatchExport(dbgExportRequest)
                if (cfg.cancelAfterMs > 0L) {
                    delay(cfg.cancelAfterMs)
                    export.onCancelExport()
                }
            }
        }
        // TASK-012A automation hooks (run strictly after the gated SAF import).
        cfg.importGlbPath?.let { path ->
            media.handleGlbImportFile(File(path)).join()
        }
        cfg.applyAudioReactivePreset?.let { preset ->
            applyAudioPreset(holder, resolveAiTargetClipId(holder), preset)
        }
        cfg.runMotionTrack?.let { trackMode ->
            val targetId = resolveAiTargetClipId(holder)
            if (targetId != null) {
                val normalizedMode =
                    if (trackMode.trim().lowercase() == "planar") "planar" else "point"
                launchMotionTracking(holder, dbgAutomationContext, targetId, normalizedMode)
                holder.motionTrackJob?.join()
            } else {
                holder.trackingStatusMessageState.value = "Select a video clip first"
                holder.postStatusBanner("Select a video clip first")
            }
        }
        if (cfg.runSubjectMatte) {
            val targetId = resolveAiTargetClipId(holder)
            if (targetId != null) {
                launchAutoCutout(holder, dbgAutomationContext, targetId, platformApi)
                holder.matteGenJob?.join()
            } else {
                holder.matteStatusMessageState.value = "Select a video clip first"
                holder.postStatusBanner("Select a video clip first")
            }
        }
        if (cfg.openFxSheet) {
            dismissAllModals(holder)
            holder.sidePanelTabState.intValue = 0
            when (dbgLayoutMode) {
                StudioLayoutMode.COMPACT_LANDSCAPE -> {
                    holder.showLandscapeFxDrawerState.value = true
                    holder.showPortraitSheetState.value = false
                }

                StudioLayoutMode.COMPACT_PORTRAIT -> {
                    holder.showPortraitSheetState.value = true
                    holder.showLandscapeFxDrawerState.value = false
                }

                StudioLayoutMode.MEDIUM_FOLDABLE, StudioLayoutMode.EXPANDED_DESKTOP -> {
                    holder.showPortraitSheetState.value = false
                    holder.showLandscapeFxDrawerState.value = false
                }
            }
            runCatching {
                Log.i("KinetixDebug", "event=open_fx_sheet tab=0 layoutMode=${dbgLayoutMode.name}")
            }
        }
        // TASK-012B automation hooks (deterministic target-clip / adjacent-pair fallbacks).
        cfg.applyBlendMode?.let { modeName ->
            val compNow = timeline.demoState.activeComposition()
            val clipId =
                resolveFxTargetClipId(timeline.demoState, holder.selectedClipIdState.value, null)
                    ?: compNow.clips.values
                        .firstOrNull { it.payload !is AudioClipPayload }
                        ?.clipId
            val normalizedMode = modeName.trim().replace(' ', '_').replace('-', '_')
            val mode =
                BlendMode.entries.firstOrNull {
                    it.name.equals(normalizedMode, ignoreCase = true) ||
                        it.canonical().name.equals(normalizedMode, ignoreCase = true)
                }
            if (clipId != null && mode != null) {
                if (timeline.setClipBlendMode(clipId, mode)) {
                    timeline.demoState.activeComposition().clips[clipId]?.let { updatedClip ->
                        syncNodeGraphFromClip(nodeGraph, updatedClip.nodeGraph)
                    }
                    nodeGraph.compositeBlendModeState.intValue = BlendModeMapper.toShaderMode(mode)
                    holder.postStatusBanner("Blend: ${BlendModeMapper.displayLabel(mode)}")
                    runCatching {
                        Log.i(
                            "KinetixWorkflow",
                            "event=blend_mode mode=${BlendModeMapper.displayLabel(mode)} clipId=$clipId",
                        )
                    }
                }
            } else {
                holder.postStatusBanner("Select a video clip first")
            }
        }
        cfg.applyTransition?.let { presetName ->
            val compNow = timeline.demoState.activeComposition()
            val preset =
                BuiltInTransitions.all.firstOrNull { it.name.equals(presetName.trim(), ignoreCase = true) }
            val videoClips =
                compNow.clips.values
                    .filter { it.payload !is AudioClipPayload }
                    .sortedBy { it.timelineInUs }
            val pair =
                videoClips.zipWithNext().firstOrNull {
                    kotlin.math.abs(it.second.timelineInUs - it.first.timelineOutUs) <= 50_000L
                }
            val transition =
                if (preset != null && pair != null) {
                    timeline.applyCutTransition(pair.first.clipId, pair.second.clipId, preset)
                } else {
                    null
                }
            if (transition != null) {
                runCatching {
                    Log.i(
                        "KinetixWorkflow",
                        "event=cut_transition preset=${preset?.name} " +
                            "from=${pair?.first?.clipId} to=${pair?.second?.clipId}",
                    )
                }
            } else {
                holder.postStatusBanner("Place two adjacent video clips to add a transition")
            }
        }
        if (cfg.toggleReverse) {
            val compNow = timeline.demoState.activeComposition()
            val clipId =
                resolveFxTargetClipId(timeline.demoState, holder.selectedClipIdState.value, null)
                    ?: compNow.clips.values
                        .firstOrNull { it.payload !is AudioClipPayload }
                        ?.clipId
            if (clipId != null && timeline.toggleReverseClip(clipId)) {
                runCatching { Log.i("KinetixWorkflow", "event=toggle_reverse clipId=$clipId") }
            }
        }
        if (cfg.insertFreeze) {
            val compNow = timeline.demoState.activeComposition()
            val clipId =
                resolveFxTargetClipId(timeline.demoState, holder.selectedClipIdState.value, null)
                    ?: compNow.clips.values
                        .firstOrNull { it.payload !is AudioClipPayload }
                        ?.clipId
            if (clipId != null) {
                val freeze = timeline.insertFreezeFrame(clipId, holder.playheadUsState.longValue)
                if (freeze != null) {
                    runCatching {
                        Log.i(
                            "KinetixWorkflow",
                            "event=insert_freeze clipId=${freeze.clipId} at=${freeze.timelineInUs}",
                        )
                    }
                }
            }
        }
        if (cfg.expandTimingCard) {
            timingCardExpandedState?.value = true
            runCatching { Log.i("KinetixDebug", "event=expand_timing_card") }
        }
    }
}

/** Hardware keyboard shortcuts for the studio shell (extracted from the root). */
internal fun Modifier.studioKeyboardShortcuts(
    holder: StudioStateHolder,
    isTextInputFocused: Boolean,
    durationUsProvider: () -> Long,
    // TASK-008C §4.2: permission guide visibility without a root recomposition
    // (the .value read happens only inside the key-event lambda below).
    permissionGuideVisible: () -> Boolean = { false },
    // TASK-009A §1.4: Key.D runs real audio extraction (legacy detach by default
    // keeps every existing caller source-compatible).
    onExtractAudio: (String) -> Unit = { holder.timeline.detachAudio(it) },
    archiveModalVisible: () -> Boolean = { false },
): Modifier {
    val timeline = holder.timeline
    return onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        // TASK-013B §1.4: Escape exits Interactive Split Mode before the modal gate.
        if (event.key == Key.Escape && holder.bspController.splitModeActiveState.value) {
            holder.bspController.exitSplitMode()
            return@onPreviewKeyEvent true
        }
        val hasModalDialog =
            holder.tagAssetIdState.value != null ||
                holder.showSettingsState.value ||
                holder.showProjectsState.value ||
                holder.showMediaState.value ||
                holder.showMarkersState.value ||
                holder.showShortcutsState.value ||
                holder.showEqState.value ||
                holder.showPortraitSheetState.value ||
                holder.precisionPillActiveState.value ||
                holder.bspController.splitModeActiveState.value ||
                holder.showTrackpadSheetState.value ||
                // Phase 5D: operator search sheet + preset manager suppress hw keys
                holder.showOperatorSearchState.value ||
                holder.operatorSearchActiveState.value ||
                holder.nodeGraph.showPresetManagerState.value ||
                // Phase 6D: export studio + live GLSL editor
                holder.export.showExportSheetState.value ||
                holder.nodeGraph.showGlslEditorState.value ||
                // Phase 7B: preset share card + privacy sheets
                holder.showPresetShareSheetState.value ||
                holder.showPrivacySheetState.value ||
                // Phase 7H: cold-start starter templates gallery
                holder.showStarterTemplatesState.value ||
                // TASK-008C: permissions hub + permission guide overlay
                holder.showPermissionsHubState.value ||
                holder.showOssLicensesState.value ||
                archiveModalVisible() ||
                permissionGuideVisible()
        if (isTextInputFocused || hasModalDialog) {
            return@onPreviewKeyEvent false
        }
        val stepFrameUs = frameDurationUs(timeline.demoState.settings.fps)
        if ((event.isCtrlPressed || event.isMetaPressed) && event.key == Key.Z) {
            if (event.isShiftPressed) timeline.redo() else timeline.undo()
            return@onPreviewKeyEvent true
        }
        if ((event.isCtrlPressed || event.isMetaPressed) && event.key == Key.Y) {
            timeline.redo()
            return@onPreviewKeyEvent true
        }
        when (event.key) {
            Key.B -> {
                if (event.isShiftPressed) {
                    timeline.splitAll(holder.playheadUsState.longValue)
                } else {
                    holder.selectedClipIdState.value?.let {
                        timeline.splitClip(it, holder.playheadUsState.longValue)
                    } ?: timeline.splitAll(holder.playheadUsState.longValue)
                }
                true
            }

            Key.J -> {
                holder.playback.isPlayingState.value = false
                holder.playback.onPlayheadChange(
                    (holder.playheadUsState.longValue - stepFrameUs).coerceAtLeast(0L),
                )
                true
            }

            Key.K -> {
                holder.playback.isPlayingState.value = false
                true
            }

            Key.L -> {
                if (!holder.playback.isPlayingState.value) {
                    holder.playback.setPlaying(true)
                } else {
                    holder.playback.onPlayheadChange(
                        (holder.playheadUsState.longValue + stepFrameUs).coerceAtMost(durationUsProvider()),
                    )
                }
                true
            }

            Key.M -> {
                timeline.addMarker(holder.playheadUsState.longValue)
                true
            }

            Key.C -> {
                timeline.cycleClip()
                true
            }

            Key.S -> {
                if (event.isShiftPressed) {
                    timeline.splitAll(holder.playheadUsState.longValue)
                } else {
                    holder.selectedClipIdState.value?.let {
                        timeline.splitClip(it, holder.playheadUsState.longValue)
                    }
                }
                true
            }

            Key.R -> {
                holder.selectedClipIdState.value?.let {
                    timeline.rippleTrim(
                        it,
                        KEY_SEEK_STEP_US,
                    )
                }
                true
            }

            Key.D -> {
                holder.selectedClipIdState.value?.let(onExtractAudio)
                true
            }

            Key.Comma -> {
                holder.selectedClipIdState.value?.let {
                    timeline.slipClip(
                        it,
                        -KEY_SEEK_STEP_US,
                    )
                }
                true
            }

            Key.Period -> {
                holder.selectedClipIdState.value?.let {
                    timeline.slipClip(
                        it,
                        KEY_SEEK_STEP_US,
                    )
                }
                true
            }

            Key.Semicolon -> {
                holder.selectedClipIdState.value?.let {
                    timeline.slideClip(
                        it,
                        -KEY_SEEK_STEP_US,
                    )
                }
                true
            }

            Key.Apostrophe -> {
                holder.selectedClipIdState.value?.let {
                    timeline.slideClip(
                        it,
                        KEY_SEEK_STEP_US,
                    )
                }
                true
            }

            Key.I -> {
                holder.inPointUsState.longValue = holder.playheadUsState.longValue
                true
            }

            Key.O -> {
                holder.outPointUsState.longValue = holder.playheadUsState.longValue
                true
            }

            Key.Delete, Key.Backspace -> {
                holder.selectedClipIdState.value?.let {
                    timeline.deleteClip(
                        it,
                        ripple = holder.rippleModeState.value,
                        syncAllTracks = holder.syncLockState.value,
                    )
                }
                true
            }

            Key.Spacebar -> {
                holder.playback.togglePlayback()
                true
            }

            Key.MoveHome -> {
                holder.playback.onPlayheadChange(0L)
                true
            }

            Key.DirectionLeft -> {
                when {
                    event.isShiftPressed -> {
                        timeline.moveSelected(-KEY_SEEK_STEP_US)
                    }

                    event.isCtrlPressed || event.isMetaPressed -> {
                        holder.playback.onPlayheadChange(
                            (holder.playheadUsState.longValue - KEY_SEEK_STEP_US).coerceAtLeast(0L),
                        )
                    }

                    !holder.playback.isPlayingState.value -> {
                        holder.playback.onPlayheadChange(
                            (holder.playheadUsState.longValue - stepFrameUs).coerceAtLeast(0L),
                        )
                    }

                    else -> {
                        holder.playback.onPlayheadChange(
                            (holder.playheadUsState.longValue - KEY_SEEK_STEP_US).coerceAtLeast(0L),
                        )
                    }
                }
                true
            }

            Key.DirectionRight -> {
                when {
                    event.isShiftPressed -> {
                        timeline.moveSelected(KEY_SEEK_STEP_US)
                    }

                    event.isCtrlPressed || event.isMetaPressed -> {
                        holder.playback.onPlayheadChange(
                            (holder.playheadUsState.longValue + KEY_SEEK_STEP_US)
                                .coerceAtMost(durationUsProvider()),
                        )
                    }

                    !holder.playback.isPlayingState.value -> {
                        holder.playback.onPlayheadChange(
                            (holder.playheadUsState.longValue + stepFrameUs)
                                .coerceAtMost(durationUsProvider()),
                        )
                    }

                    else -> {
                        holder.playback.onPlayheadChange(
                            (holder.playheadUsState.longValue + KEY_SEEK_STEP_US)
                                .coerceAtMost(durationUsProvider()),
                        )
                    }
                }
                true
            }

            else -> {
                false
            }
        }
    }
}
