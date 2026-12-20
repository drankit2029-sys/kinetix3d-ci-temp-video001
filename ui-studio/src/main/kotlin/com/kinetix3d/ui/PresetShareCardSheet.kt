/*
 * Kinetix3D Studio — :ui-studio
 * Phase 7B preset share card & deep-link import sheet.
 *
 * Pure-Kotlin helper (100% JVM-testable without Compose runtime) consuming
 * TASK-007F's PresetShareCardCodec / PresetShareCardPayload /
 * NodeBreakdownFormatter, plus a two-tab Obsidian bottom sheet
 * (Share Card / Import Link). Clipboard uses the API 26+ framework
 * ClipboardManager (never deprecated LocalClipboardManager).
 */

package com.kinetix3d.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.KinetixPluginRegistry
import com.kinetix3d.model.NodeBreakdownFormatter
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeGraphTopologyHelper
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.PresetShareCardCodec
import com.kinetix3d.model.PresetShareCardPayload
import com.kinetix3d.model.QrMatrix
import com.kinetix3d.model.QrMatrixEncoder
import com.kinetix3d.model.Vec2
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioBottomSheet
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

sealed interface PresetEncodeState {
    data class Ready(
        val shareUrl: String,
        val payloadBytes: Int,
        val breakdownText: String,
        val payload: PresetShareCardPayload,
    ) : PresetEncodeState

    data class Error(
        val message: String,
    ) : PresetEncodeState
}

sealed interface PresetDecodeState {
    data object Idle : PresetDecodeState

    data class Preview(
        val payload: PresetShareCardPayload,
        val summaryLines: List<String>,
    ) : PresetDecodeState

    data class Error(
        val message: String,
    ) : PresetDecodeState
}

object PresetShareCardUiHelper {
    /** Single source of truth: delegates directly to [PresetShareCardCodec.sanitizeHandle]. */
    fun normalizeHandle(raw: String): String = PresetShareCardCodec.sanitizeHandle(raw)

    fun buildShareCard(
        title: String,
        creatorHandle: String,
        graph: NodeGraph,
        remixedFrom: String? = null,
        useAppScheme: Boolean = false,
        pluginRegistry: KinetixPluginRegistry = KinetixPluginRegistry.default,
    ): PresetEncodeState =
        try {
            val normalizedHandle = normalizeHandle(creatorHandle)
            val normalizedRemix =
                remixedFrom?.let { normalizeHandle(it) }?.ifEmpty { null }
            val payload =
                PresetShareCardCodec.fromNodeGraph(
                    title = title,
                    creatorHandle = normalizedHandle,
                    graph = graph,
                    remixedFrom = normalizedRemix,
                )
            val encoded =
                PresetShareCardCodec.encodePayload(payload).getOrElse { failure ->
                    return PresetEncodeState.Error(failure.message ?: "Could not encode preset share card")
                }
            val shareUrl =
                PresetShareCardCodec.encodeUrl(payload, useAppScheme = useAppScheme).getOrElse { failure ->
                    return PresetEncodeState.Error(failure.message ?: "Could not encode preset share card")
                }
            val breakdownText =
                NodeBreakdownFormatter.format(
                    graph = graph,
                    title = title,
                    creatorHandle = normalizedHandle,
                    remixedFrom = normalizedRemix,
                    registry = pluginRegistry,
                )
            PresetEncodeState.Ready(
                shareUrl = shareUrl,
                payloadBytes = encoded.length,
                breakdownText = breakdownText,
                payload = payload,
            )
        } catch (e: Exception) {
            PresetEncodeState.Error(e.message ?: "Could not encode preset share card")
        }

    fun parseImportInput(
        rawInput: String,
        pluginRegistry: KinetixPluginRegistry = KinetixPluginRegistry.default,
    ): PresetDecodeState {
        if (rawInput.isBlank()) return PresetDecodeState.Idle
        return PresetShareCardCodec.decode(rawInput.trim()).fold(
            onSuccess = { payload -> PresetDecodeState.Preview(payload, summaryLines(payload, pluginRegistry)) },
            onFailure = { failure ->
                PresetDecodeState.Error(failure.message ?: "Invalid preset link")
            },
        )
    }

    private fun summaryLines(
        payload: PresetShareCardPayload,
        pluginRegistry: KinetixPluginRegistry = KinetixPluginRegistry.default,
    ): List<String> {
        val lines = mutableListOf<String>()
        lines += "Title: ${payload.title}"
        lines += "Creator: ${payload.creatorHandle}"
        payload.remixedFrom?.let { lines += "Remixed from $it" }
        lines += "Nodes: ${payload.nodes.size}"
        if (payload.nodes.isNotEmpty()) {
            val chain =
                payload.nodes.joinToString(" -> ") { entry ->
                    pluginRegistry.byId(entry.schemaId)?.displayName ?: entry.schemaId
                }
            lines += "Chain: $chain"
        }
        return lines
    }

    /**
     * Materializes a decoded [PresetShareCardPayload] into a valid acyclic [NodeGraph]
     * chaining `GROUP_INPUT -> CompactNodeEntry[0..n-1] -> GROUP_OUTPUT` via `"clipSource"`
     * [NodeInput.FromNode] sockets and [ParamChannel.constant] parameters.
     */
    fun toNodeGraph(payload: PresetShareCardPayload): NodeGraph {
        val nodes = linkedMapOf<String, GraphNode>()
        nodes[NodeSchemaIds.GROUP_INPUT] =
            GraphNode(NodeSchemaIds.GROUP_INPUT, NodeSchemaIds.GROUP_INPUT)

        var prevId = NodeSchemaIds.GROUP_INPUT
        payload.nodes.forEachIndexed { idx, entry ->
            val nodeId = "preset_node_$idx"
            nodes[nodeId] =
                GraphNode(
                    nodeId = nodeId,
                    schemaId = entry.schemaId,
                    inputs = persistentMapOf("clipSource" to NodeInput.FromNode(prevId)),
                    modeId = entry.modeId,
                    params = entry.params.mapValues { ParamChannel.constant(it.value) }.toPersistentMap(),
                    enabled = true,
                    canvasPosition =
                        Vec2(x = (idx + 1) * 280f * NodeGraphTopologyHelper.DEFAULT_WORLD_DENSITY_PX, y = 0f),
                )
            prevId = nodeId
        }

        nodes[NodeSchemaIds.GROUP_OUTPUT] =
            GraphNode(
                nodeId = NodeSchemaIds.GROUP_OUTPUT,
                schemaId = NodeSchemaIds.GROUP_OUTPUT,
                inputs = persistentMapOf("clipSource" to NodeInput.FromNode(prevId)),
                canvasPosition =
                    Vec2(
                        x = (payload.nodes.size + 1) * 280f * NodeGraphTopologyHelper.DEFAULT_WORLD_DENSITY_PX,
                        y = 0f,
                    ),
            )
        return NodeGraph(nodes = nodes.toPersistentMap(), outputNodeId = NodeSchemaIds.GROUP_OUTPUT)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PresetShareCardSheet(
    visible: Boolean,
    graph: NodeGraph,
    onDismiss: () -> Unit,
    onImportPayload: (PresetShareCardPayload) -> Unit,
    modifier: Modifier = Modifier,
    onTextInputOrModalActiveChange: (Boolean) -> Unit = {},
    pluginRegistry: KinetixPluginRegistry = KinetixPluginRegistry.default,
    // Test seams (defaulted: 100% source/binary compatible with existing callers).
    qrEncoder: (String) -> QrMatrix? = { runCatching { QrMatrixEncoder.encode(it) }.getOrNull() },
    pngRenderer: (Context, QrMatrix, String, String, String) -> File = { ctx, matrix, cardTitle, handle, url ->
        PresetShareCardPngRenderer.renderCardBitmap(ctx, matrix, cardTitle, handle, url)
    },
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentVisible by rememberUpdatedState(visible)
    val activeChangeState = rememberUpdatedState(onTextInputOrModalActiveChange)
    var fieldFocused by remember { mutableStateOf(false) }

    LaunchedEffect(visible, fieldFocused) {
        activeChangeState.value(visible || fieldFocused)
    }
    DisposableEffect(Unit) {
        onDispose { activeChangeState.value(false) }
    }

    fun dismiss() {
        activeChangeState.value(false)
        onDismiss()
    }

    // TASK-048 §4.3 / TASK-051 §4.1: single "Copied" feedback with a nonce so repeated
    // copies restart the 2 s auto-clear timer.
    var copiedFeedback by remember(visible) { mutableStateOf<String?>(null) }
    var copyNonce by remember { mutableIntStateOf(0) }
    LaunchedEffect(copiedFeedback, copyNonce) {
        if (copiedFeedback != null) {
            delay(2_000L)
            copiedFeedback = null
        }
    }
    DisposableEffect(Unit) {
        onDispose { copiedFeedback = null }
    }

    fun copyText(
        label: String,
        text: String,
        feedbackLabel: String,
    ) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
            copiedFeedback = feedbackLabel
            copyNonce++
        }
    }

    var selectedTab by rememberSaveable(visible) { mutableIntStateOf(0) }
    var title by rememberSaveable(visible) { mutableStateOf("Untitled preset") }
    var creatorHandle by rememberSaveable(visible) { mutableStateOf("@kinetix_creator") }
    var remixedFrom by rememberSaveable(visible) { mutableStateOf("") }
    var importInput by rememberSaveable(visible) { mutableStateOf("") }

    val encodeState =
        remember(title, creatorHandle, remixedFrom, graph, pluginRegistry, pluginRegistry.revision) {
            PresetShareCardUiHelper.buildShareCard(
                title = title,
                creatorHandle = creatorHandle,
                graph = graph,
                remixedFrom = remixedFrom.ifBlank { null },
                useAppScheme = true,
                pluginRegistry = pluginRegistry,
            )
        }
    val decodeState =
        remember(importInput, pluginRegistry, pluginRegistry.revision) {
            PresetShareCardUiHelper.parseImportInput(importInput, pluginRegistry)
        }

    val screenHeightDp = LocalConfiguration.current.screenHeightDp
    var dismissedEncodeError by remember { mutableStateOf<String?>(null) }
    var dismissedDecodeError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(encodeState) {
        if (encodeState !is PresetEncodeState.Error) dismissedEncodeError = null
    }
    LaunchedEffect(decodeState) {
        if (decodeState !is PresetDecodeState.Error) dismissedDecodeError = null
    }
    var pngError by rememberSaveable(visible) { mutableStateOf<String?>(null) }
    var isExportingPng by remember(visible) { mutableStateOf(false) }
    var activeExportJob by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(visible) {
        onDispose {
            activeExportJob?.cancel()
            activeExportJob = null
        }
    }
    LaunchedEffect(visible) {
        if (!visible) {
            activeExportJob?.cancel()
            activeExportJob = null
            isExportingPng = false
            copiedFeedback = null
        }
    }
    StudioBottomSheet(
        show = visible,
        onDismiss = ::dismiss,
        title = "Preset share card",
        sheetGesturesEnabled = screenHeightDp >= 500,
        maxHeightFraction = if (screenHeightDp < 500) 0.85f else 0.55f,
    ) {
        Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (screenHeightDp < 500) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ObsidianIconButton(
                        icon = StudioIcons.Close,
                        contentDescription = "Close",
                        onClick = ::dismiss,
                        minTouchTarget = 48.dp,
                    )
                }
            }
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (screenHeightDp >= 500) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ObsidianIconButton(
                            icon = StudioIcons.Close,
                            contentDescription = "Close",
                            onClick = ::dismiss,
                            minTouchTarget = 48.dp,
                        )
                    }
                }
                ObsidianSegmentedBar(
                    items = listOf("Share Card", "Import Link"),
                    selectedIndex = selectedTab,
                    onSelect = { selectedTab = it },
                    modifier = Modifier.fillMaxWidth(),
                    minTouchTarget = 48.dp,
                    equalWeight = true,
                )

                if (selectedTab == 0) {
                    PresetSheetTextField(
                        label = "Title",
                        value = title,
                        onValueChange = { title = it },
                        placeholder = "Preset title",
                        onFocusChanged = { fieldFocused = it },
                    )
                    PresetSheetTextField(
                        label = "Creator handle",
                        value = creatorHandle,
                        onValueChange = { creatorHandle = it },
                        placeholder = "@handle",
                        onFocusChanged = { fieldFocused = it },
                    )
                    PresetSheetTextField(
                        label = "Remixed from (optional)",
                        value = remixedFrom,
                        onValueChange = { remixedFrom = it },
                        placeholder = "@original creator",
                        onFocusChanged = { fieldFocused = it },
                    )

                    when (val state = encodeState) {
                        is PresetEncodeState.Ready -> {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                ObsidianPillBadge(
                                    text = "${state.payloadBytes} / ${PresetShareCardCodec.MAX_PAYLOAD_BYTES} B",
                                    statusColor = LocalKinetixColors.current.accentPrimary,
                                )
                                Text(
                                    text = "Scan to import this preset",
                                    color = LocalKinetixColors.current.inkSecondary,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 2,
                                    softWrap = true,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            val qrMatrix = remember(state.shareUrl, qrEncoder) { qrEncoder(state.shareUrl) }
                            if (qrMatrix != null) {
                                val qrSize = if (screenHeightDp < 500) 148.dp else 200.dp
                                Box(
                                    modifier = Modifier.fillMaxWidth(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Canvas(
                                        modifier =
                                            Modifier.size(qrSize).semantics {
                                                contentDescription =
                                                    "Preset share QR code"
                                            },
                                    ) {
                                        drawRect(Color.White)
                                        val quiet = 4
                                        val total = qrMatrix.size + 2 * quiet
                                        val cell = size.width / total
                                        for (yy in 0 until qrMatrix.size) {
                                            for (xx in 0 until qrMatrix.size) {
                                                if (qrMatrix[xx, yy]) {
                                                    drawRect(
                                                        color = Color.Black,
                                                        topLeft =
                                                            androidx.compose.ui.geometry.Offset(
                                                                (xx + quiet) * cell,
                                                                (yy + quiet) * cell,
                                                            ),
                                                        size =
                                                            androidx.compose.ui.geometry
                                                                .Size(cell, cell),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .background(
                                            LocalKinetixColors.current.surfaceControl,
                                            RoundedCornerShape(StudioShapeTokens.radiusMd),
                                        ).padding(10.dp),
                            ) {
                                SelectionContainer {
                                    Text(
                                        text = state.shareUrl,
                                        color = LocalKinetixColors.current.inkPrimary,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 4,
                                    )
                                }
                            }
                            pngError?.let { err ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = err,
                                        color = LocalKinetixColors.current.semanticDanger,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 3,
                                        softWrap = true,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier =
                                            Modifier
                                                .weight(1f)
                                                .semantics { liveRegion = LiveRegionMode.Polite },
                                    )
                                    DismissButton { pngError = null }
                                }
                            }
                            PresetSheetButton(
                                label = "Share Card PNG",
                                onClick = {
                                    if (!isExportingPng) {
                                        pngError = null
                                        val matrix = qrMatrix
                                        if (matrix == null) {
                                            pngError = "QR code is not ready to export"
                                        } else {
                                            isExportingPng = true
                                            activeExportJob =
                                                scope.launch {
                                                    val job = coroutineContext[Job]
                                                    try {
                                                        val file =
                                                            withContext(Dispatchers.IO) {
                                                                pngRenderer(
                                                                    context,
                                                                    matrix,
                                                                    title,
                                                                    creatorHandle,
                                                                    state.shareUrl,
                                                                )
                                                            }
                                                        if (currentVisible && isActive) {
                                                            PresetShareCardPngRenderer.shareCardPng(context, file)
                                                        }
                                                    } catch (e: CancellationException) {
                                                        throw e
                                                    } catch (t: Throwable) {
                                                        pngError = t.message ?: "Could not render share card PNG"
                                                    } finally {
                                                        if (activeExportJob === job) {
                                                            activeExportJob = null
                                                            isExportingPng = false
                                                        }
                                                    }
                                                }
                                        }
                                    }
                                },
                                enabled = !isExportingPng,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .semantics {
                                            stateDescription = if (isExportingPng) "Exporting PNG" else "Ready"
                                        },
                                accent = true,
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                PresetSheetButton(
                                    label = "Copy Link",
                                    onClick = {
                                        copyText(
                                            "Kinetix3D Studio Preset",
                                            state.shareUrl,
                                            "Copied share link",
                                        )
                                    },
                                    modifier = Modifier.widthIn(min = 120.dp),
                                    accent = true,
                                )
                                PresetSheetButton(
                                    label = "Copy Breakdown",
                                    onClick = {
                                        copyText(
                                            "Kinetix3D Studio Preset Breakdown",
                                            state.breakdownText,
                                            "Copied preset breakdown",
                                        )
                                    },
                                    modifier = Modifier.widthIn(min = 120.dp),
                                )
                            }
                            copiedFeedback?.let { feedback ->
                                Text(
                                    text = feedback,
                                    color = LocalKinetixColors.current.accentPrimary,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                )
                            }
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .background(
                                            LocalKinetixColors.current.surfaceControl,
                                            RoundedCornerShape(StudioShapeTokens.radiusMd),
                                        ).padding(10.dp),
                            ) {
                                SelectionContainer {
                                    Text(
                                        text = state.breakdownText,
                                        color = LocalKinetixColors.current.inkSecondary,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }

                        is PresetEncodeState.Error -> {
                            ObsidianPillBadge(
                                text = "0 / ${PresetShareCardCodec.MAX_PAYLOAD_BYTES} B",
                                statusColor = LocalKinetixColors.current.semanticWarn,
                            )
                            if (dismissedEncodeError != state.message) {
                                PresetErrorBanner(
                                    message = state.message,
                                    onDismiss = { dismissedEncodeError = state.message },
                                )
                            }
                            Text(
                                text = "Add a title and a creator handle such as @ankit to build a share link.",
                                color = LocalKinetixColors.current.inkMuted,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                } else {
                    PresetSheetTextField(
                        label = "Preset link",
                        value = importInput,
                        onValueChange = { importInput = it },
                        placeholder = "https://kx3d.app/p/v1/... or kinetix3d://p/v1/...",
                        onFocusChanged = { fieldFocused = it },
                        singleLine = false,
                    )
                    // TASK-048 §4.3: 1-tap paste from the system clipboard, always available.
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PresetSheetButton(
                            label = "Paste",
                            onClick = {
                                val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                                val pasted =
                                    if (clip != null && clip.itemCount > 0) {
                                        clip
                                            .getItemAt(0)
                                            .coerceToText(context)
                                            ?.toString()
                                            .orEmpty()
                                    } else {
                                        ""
                                    }
                                if (pasted.isNotBlank()) importInput = pasted.trim()
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    when (val state = decodeState) {
                        PresetDecodeState.Idle -> {
                            Text(
                                text = "Paste a Kinetix3D Studio preset link to preview it before importing.",
                                color = LocalKinetixColors.current.inkMuted,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }

                        is PresetDecodeState.Preview -> {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .background(
                                            LocalKinetixColors.current.surfaceControl,
                                            RoundedCornerShape(StudioShapeTokens.radiusMd),
                                        ).padding(10.dp),
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    state.summaryLines.forEach { line ->
                                        Text(
                                            text = line,
                                            color = LocalKinetixColors.current.inkPrimary,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight =
                                                if (line.startsWith(
                                                        "Title:",
                                                    )
                                                ) {
                                                    FontWeight.SemiBold
                                                } else {
                                                    FontWeight.Normal
                                                },
                                        )
                                    }
                                }
                            }
                            PresetSheetButton(
                                label = "Import Preset",
                                onClick = { onImportPayload(state.payload) },
                                modifier = Modifier.fillMaxWidth(),
                                accent = true,
                            )
                        }

                        is PresetDecodeState.Error -> {
                            if (dismissedDecodeError != state.message) {
                                PresetErrorBanner(
                                    message = state.message,
                                    onDismiss = { dismissedDecodeError = state.message },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PresetSheetTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    onFocusChanged: (Boolean) -> Unit,
    singleLine: Boolean = true,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            color = LocalKinetixColors.current.inkSecondary,
            style = MaterialTheme.typography.labelMedium,
        )
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .background(
                        LocalKinetixColors.current.surfaceControl,
                        RoundedCornerShape(StudioShapeTokens.radiusMd),
                    ).padding(horizontal = 10.dp, vertical = 10.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    color = LocalKinetixColors.current.inkMuted,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = if (singleLine) 1 else 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = singleLine,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = LocalKinetixColors.current.inkPrimary),
                cursorBrush = SolidColor(LocalKinetixColors.current.accentPrimary),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = label }
                        .onFocusChanged { focus -> onFocusChanged(focus.isFocused) },
            )
        }
    }
}

@Composable
private fun PresetSheetButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        modifier = modifier.defaultMinSize(minHeight = 48.dp),
        colors =
            ButtonDefaults.buttonColors(
                containerColor =
                    if (accent) {
                        LocalKinetixColors.current.accentPrimary
                    } else {
                        LocalKinetixColors.current.surfaceElevated
                    },
                contentColor =
                    if (accent) {
                        LocalKinetixColors.current.onAccent
                    } else {
                        LocalKinetixColors.current.accentPrimary
                    },
            ),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 2,
            softWrap = true,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PresetErrorBanner(
    message: String,
    onDismiss: (() -> Unit)? = null,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(
                    LocalKinetixColors.current.semanticDanger.copy(alpha = 0.14f),
                    RoundedCornerShape(StudioShapeTokens.radiusMd),
                ).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = message,
            color = LocalKinetixColors.current.semanticDanger,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 3,
            softWrap = true,
            overflow = TextOverflow.Ellipsis,
            modifier =
                Modifier
                    .weight(1f)
                    .semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (onDismiss != null) {
            DismissButton(onDismiss)
        }
    }
}

@Composable
private fun DismissButton(onClick: () -> Unit) {
    Box(
        modifier =
            Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "Dismiss",
            color = LocalKinetixColors.current.accentPrimary,
            style = MaterialTheme.typography.labelMedium,
        )
    }
}
