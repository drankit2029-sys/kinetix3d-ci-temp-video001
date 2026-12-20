/*
 * Kinetix3D Studio — :ui-studio
 * Dedicated Text2D typography inspector editing TextClipPayload.textSource
 * (canonical 21-field TextSource) plus the kinetix.text2d range-animator node
 * params. Every control fits 231dp foldable / 320dp portrait containers via
 * full-width stacked rows.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.model.Color4f
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.TextAlignment
import com.kinetix3d.model.TextClipHelper
import com.kinetix3d.model.TextRangeMode
import com.kinetix3d.model.TextSource
import com.kinetix3d.model.Vec2
import com.kinetix3d.ui.inspector.InspectorParamSlider
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioCard
import com.kinetix3d.ui.theme.StudioShapeTokens
import kotlinx.coroutines.delay

private enum class TextColorField { FILL, STROKE, SHADOW, BACKGROUND }

@Composable
fun TextInspectorPanel(
    holder: StudioStateHolder,
    clipId: String,
    source: TextSource,
    modifier: Modifier = Modifier,
) {
    var pickerField by remember(clipId) { mutableStateOf<TextColorField?>(null) }
    var draftText by remember(clipId, source.text) { mutableStateOf(source.text) }
    var textFocused by remember(clipId) { mutableStateOf(false) }

    fun commit(transform: (TextSource) -> TextSource) {
        if (holder.timeline.isClipOnLockedTrack(clipId)) {
            holder.postStatusBanner("Unlock track to edit")
            return
        }
        commitTextSource(holder, clipId, transform)
    }

    // Focus cleanup: never leave the global text-input flag latched on dispose.
    DisposableEffect(clipId) {
        onDispose { holder.textInputFocusedRawState.value = false }
    }

    // Debounced backstop commit for typed text (focus-loss commits immediately).
    LaunchedEffect(draftText) {
        if (draftText != source.text) {
            delay(800L)
            if (draftText != source.text) {
                commit { it.copy(text = draftText) }
            }
        }
    }

    Column(modifier.fillMaxWidth().testTag("text_inspector_panel"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = "Text",
            color = LocalKinetixColors.current.inkPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.semantics { heading() },
        )
        // Multi-line title field.
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .background(
                        LocalKinetixColors.current.surfaceChrome,
                        RoundedCornerShape(StudioShapeTokens.radiusMd),
                    ).padding(horizontal = 10.dp, vertical = 10.dp),
        ) {
            if (draftText.isEmpty()) {
                Text("Title text", color = LocalKinetixColors.current.inkSecondary, fontSize = 13.sp, maxLines = 1)
            }
            BasicTextField(
                value = draftText,
                onValueChange = { draftText = it },
                textStyle = TextStyle(color = LocalKinetixColors.current.inkPrimary, fontSize = 14.sp),
                cursorBrush = SolidColor(LocalKinetixColors.current.accentPrimary),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("text_inspector_title_input")
                        .semantics { contentDescription = "Title text" }
                        .onFocusChanged { focus ->
                            val wasFocused = textFocused
                            textFocused = focus.isFocused
                            holder.textInputFocusedRawState.value = focus.isFocused
                            if (wasFocused && !focus.isFocused && draftText != source.text) {
                                commit { it.copy(text = draftText) }
                            }
                        },
            )
        }

        // Font family chips + B/I toggles.
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val families =
                listOf(
                    "Sans" to "sans-serif",
                    "Serif" to "serif",
                    "Mono" to "monospace",
                    "Condensed" to "sans-serif-condensed",
                    "Display" to "sans-serif-black",
                )
            for ((label, family) in families) {
                TextChip(
                    label = label,
                    selected = source.fontFamily == family,
                    modifier = Modifier.testTag("text_font_chip_${label.lowercase()}"),
                    onClick = { commit { it.copy(fontFamily = family) } },
                )
            }
            TextChip(
                label = "B",
                selected = source.bold,
                bold = true,
                accessibilityLabel = "Bold",
                onClickLabel = "Toggle Bold",
                modifier = Modifier.testTag("text_chip_bold"),
                onClick = { commit { it.copy(bold = !source.bold) } },
            )
            TextChip(
                label = "I",
                selected = source.italic,
                italic = true,
                accessibilityLabel = "Italic",
                onClickLabel = "Toggle Italic",
                modifier = Modifier.testTag("text_chip_italic"),
                onClick = { commit { it.copy(italic = !source.italic) } },
            )
        }

        ObsidianSegmentedBar(
            items = listOf("Left", "Center", "Right"),
            selectedIndex =
                when (source.alignment) {
                    TextAlignment.LEFT -> 0
                    TextAlignment.CENTER -> 1
                    TextAlignment.RIGHT -> 2
                },
            onSelect = { idx ->
                val alignment =
                    when (idx) {
                        0 -> TextAlignment.LEFT
                        2 -> TextAlignment.RIGHT
                        else -> TextAlignment.CENTER
                    }
                commit { it.copy(alignment = alignment) }
            },
            minTouchTarget = 48.dp,
            modifier = Modifier.fillMaxWidth().testTag("text_alignment_bar"),
        )

        TextSlider(
            tagKey = "text_font_size",
            label = "Font Size",
            value = source.fontSizeSp,
            min = 8f,
            max = 240f,
            valueText = OperatorInspectorModel.formatParamValue(source.fontSizeSp, null),
            onCommit = { v -> commit { it.copy(fontSizeSp = v) } },
            onPreview = { v -> previewTextOverride(holder, clipId, "fontSizeSp", v) },
            onReset = { commit { it.copy(fontSizeSp = DEFAULT_TEXT_FONT_SIZE_SP) } },
        )
        TextSlider(
            tagKey = "text_tracking",
            label = "Tracking",
            value = source.letterSpacingEm,
            min = -0.2f,
            max = 0.5f,
            valueText = OperatorInspectorModel.formatParamValue(source.letterSpacingEm, null),
            onCommit = { v -> commit { it.copy(letterSpacingEm = v) } },
        )
        TextSlider(
            tagKey = "text_line_height",
            label = "Line Height",
            value = source.lineHeightMultiplier,
            min = 0.8f,
            max = 2f,
            valueText = OperatorInspectorModel.formatParamValue(source.lineHeightMultiplier, null),
            onCommit = { v -> commit { it.copy(lineHeightMultiplier = v) } },
        )

        // Styling cards (full-width stacked).
        StudioCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                "Fill",
                color = LocalKinetixColors.current.inkPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            ColorRow(
                label = "Fill Color",
                color = source.fillColor,
                modifier = Modifier.testTag("text_color_row_fill"),
                onClick = { pickerField = TextColorField.FILL },
            )
        }
        StudioCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                "Stroke",
                color = LocalKinetixColors.current.inkPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            TextSlider(
                tagKey = "text_stroke_width",
                label = "Stroke Width",
                value = source.strokeWidthPx,
                min = 0f,
                max = 24f,
                valueText = OperatorInspectorModel.formatParamValue(source.strokeWidthPx, null),
                onCommit = { v -> commit { it.copy(strokeWidthPx = v) } },
            )
            ColorRow(
                label = "Stroke Color",
                color = source.strokeColor,
                modifier = Modifier.testTag("text_color_row_stroke"),
                onClick = { pickerField = TextColorField.STROKE },
            )
        }
        StudioCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                "Shadow",
                color = LocalKinetixColors.current.inkPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            TextSlider(
                tagKey = "text_shadow_x",
                label = "Shadow X",
                value = source.shadowOffset.x,
                min = -40f,
                max = 40f,
                valueText = OperatorInspectorModel.formatParamValue(source.shadowOffset.x, null),
                onCommit = { v -> commit { it.copy(shadowOffset = Vec2(v, source.shadowOffset.y)) } },
            )
            TextSlider(
                tagKey = "text_shadow_y",
                label = "Shadow Y",
                value = source.shadowOffset.y,
                min = -40f,
                max = 40f,
                valueText = OperatorInspectorModel.formatParamValue(source.shadowOffset.y, null),
                onCommit = { v -> commit { it.copy(shadowOffset = Vec2(source.shadowOffset.x, v)) } },
            )
            TextSlider(
                tagKey = "text_shadow_blur",
                label = "Shadow Blur",
                value = source.shadowBlurPx,
                min = 0f,
                max = 32f,
                valueText = OperatorInspectorModel.formatParamValue(source.shadowBlurPx, null),
                onCommit = { v -> commit { it.copy(shadowBlurPx = v) } },
            )
            ColorRow(
                label = "Shadow Color",
                color = source.shadowColor,
                modifier = Modifier.testTag("text_color_row_shadow"),
                onClick = { pickerField = TextColorField.SHADOW },
            )
        }
        StudioCard(modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Background",
                    color = LocalKinetixColors.current.inkPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                TextChip(
                    label = if (source.backgroundColor != null) "On" else "Off",
                    selected = source.backgroundColor != null,
                    accessibilityLabel = "Background",
                    onClickLabel = "Toggle Background",
                    modifier = Modifier.testTag("text_chip_background"),
                    onClick = {
                        commit {
                            it.copy(
                                backgroundColor =
                                    if (source.backgroundColor != null) {
                                        null
                                    } else {
                                        Color4f(0f, 0f, 0f, 0.75f)
                                    },
                            )
                        }
                    },
                )
            }
            if (source.backgroundColor != null) {
                TextSlider(
                    tagKey = "text_bg_padding",
                    label = "Bg Padding",
                    value = source.backgroundPaddingPx,
                    min = 0f,
                    max = 48f,
                    valueText = OperatorInspectorModel.formatParamValue(source.backgroundPaddingPx, null),
                    onCommit = { v -> commit { it.copy(backgroundPaddingPx = v) } },
                )
                TextSlider(
                    tagKey = "text_bg_radius",
                    label = "Bg Radius",
                    value = source.backgroundCornerRadiusPx,
                    min = 0f,
                    max = 32f,
                    valueText = OperatorInspectorModel.formatParamValue(source.backgroundCornerRadiusPx, null),
                    onCommit = { v -> commit { it.copy(backgroundCornerRadiusPx = v) } },
                )
                ColorRow(
                    label = "Bg Color",
                    color = source.backgroundColor ?: Color4f(0f, 0f, 0f, 0.75f),
                    modifier = Modifier.testTag("text_color_row_background"),
                    onClick = { pickerField = TextColorField.BACKGROUND },
                )
            }
        }

        // Range animator.
        StudioCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                "Range",
                color = LocalKinetixColors.current.inkPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            ObsidianSegmentedBar(
                items = listOf("Char", "Word", "Line"),
                selectedIndex =
                    when (source.rangeMode) {
                        TextRangeMode.CHARACTER -> 0
                        TextRangeMode.WORD -> 1
                        TextRangeMode.LINE -> 2
                    },
                onSelect = { idx ->
                    val mode =
                        when (idx) {
                            1 -> TextRangeMode.WORD
                            2 -> TextRangeMode.LINE
                            else -> TextRangeMode.CHARACTER
                        }
                    commit { it.copy(rangeMode = mode) }
                },
                minTouchTarget = 48.dp,
                modifier = Modifier.fillMaxWidth(),
            )
            TextSlider(
                tagKey = "text_range_start",
                label = "Range Start",
                value = source.rangeStart,
                min = 0f,
                max = 1f,
                valueText = OperatorInspectorModel.formatParamValue(source.rangeStart, null),
                onCommit = { v ->
                    commit {
                        val safeEnd = finiteOr(it.rangeEnd, 1f).coerceIn(0f, 1f)
                        val safeStart = sanitizeTextRangeStart(v, safeEnd)
                        it.copy(rangeStart = safeStart, rangeEnd = safeEnd)
                    }
                },
                onTextInputOrModalActiveChange = { holder.textInputFocusedRawState.value = it },
            )
            TextSlider(
                tagKey = "text_range_end",
                label = "Range End",
                value = source.rangeEnd,
                min = 0f,
                max = 1f,
                valueText = OperatorInspectorModel.formatParamValue(source.rangeEnd, null),
                onCommit = { v ->
                    commit {
                        val safeStart = finiteOr(it.rangeStart, 0f).coerceIn(0f, 1f)
                        val safeEnd = sanitizeTextRangeEnd(v, safeStart)
                        it.copy(rangeStart = safeStart, rangeEnd = safeEnd)
                    }
                },
                onTextInputOrModalActiveChange = { holder.textInputFocusedRawState.value = it },
            )
            val textNode =
                holder.timeline.demoState
                    .activeComposition()
                    .clips[clipId]
                    ?.nodeGraph
                    ?.nodes
                    ?.values
                    ?.firstOrNull { it.schemaId == "kinetix.text2d" }
            val rawStagger = textNode?.params?.get("staggerMode")?.value ?: 0f
            val staggerMode = (if (rawStagger.isFinite()) rawStagger.toInt() else 0).coerceIn(0, 2)
            ObsidianSegmentedBar(
                items = listOf("Forward", "Random", "Index"),
                selectedIndex = staggerMode,
                onSelect = { idx ->
                    commitTextNodeChannels(
                        holder,
                        clipId,
                        mapOf("staggerMode" to ParamChannel.constant(idx.toFloat())),
                    )
                },
                minTouchTarget = 48.dp,
                modifier = Modifier.fillMaxWidth(),
            )
            TextNodeSlider(
                tagKey = "selectorOffset",
                label = "Offset",
                value = textNode?.params?.get("selectorOffset")?.value ?: 0f,
                min = -1f,
                max = 1f,
                onCommit = { v ->
                    commitTextNodeChannels(
                        holder,
                        clipId,
                        mapOf("selectorOffset" to ParamChannel.constant(v)),
                    )
                },
            )
            TextNodeSlider(
                tagKey = "charOpacity",
                label = "Opacity",
                value = textNode?.params?.get("charOpacity")?.value ?: 1f,
                min = 0f,
                max = 1f,
                onCommit = { v ->
                    commitTextNodeChannels(
                        holder,
                        clipId,
                        mapOf("charOpacity" to ParamChannel.constant(v)),
                    )
                },
            )
            TextNodeSlider(
                tagKey = "charOffsetY",
                label = "Offset Y",
                value = textNode?.params?.get("charOffsetY")?.value ?: 0f,
                min = 0f,
                max = 0.5f,
                onCommit = { v ->
                    commitTextNodeChannels(
                        holder,
                        clipId,
                        mapOf("charOffsetY" to ParamChannel.constant(v)),
                    )
                },
            )
            TextNodeSlider(
                tagKey = "charScale",
                label = "Scale",
                value = textNode?.params?.get("charScale")?.value ?: 1f,
                min = 0.1f,
                max = 4f,
                onCommit = { v ->
                    commitTextNodeChannels(
                        holder,
                        clipId,
                        mapOf("charScale" to ParamChannel.constant(v)),
                    )
                },
            )
        }
    }

    val field = pickerField
    if (field != null) {
        val initial =
            when (field) {
                TextColorField.FILL -> source.fillColor
                TextColorField.STROKE -> source.strokeColor
                TextColorField.SHADOW -> source.shadowColor
                TextColorField.BACKGROUND -> source.backgroundColor ?: Color4f(0f, 0f, 0f, 0.75f)
            }
        ObsidianColorPickerSheet(
            visible = true,
            initialColor = initial,
            onDismiss = { pickerField = null },
            onApply = { picked ->
                commitTextSource(holder, clipId, { src ->
                    when (field) {
                        TextColorField.FILL -> src.copy(fillColor = picked)
                        TextColorField.STROKE -> src.copy(strokeColor = picked)
                        TextColorField.SHADOW -> src.copy(shadowColor = picked)
                        TextColorField.BACKGROUND -> src.copy(backgroundColor = picked)
                    }
                })
            },
            onTextInputOrModalActiveChange = { holder.textInputFocusedRawState.value = it },
        )
    }
}

@Composable
private fun TextChip(
    label: String,
    selected: Boolean,
    bold: Boolean = false,
    italic: Boolean = false,
    accessibilityLabel: String = label,
    onClickLabel: String = "Select $accessibilityLabel",
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier =
            modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .background(
                    if (selected) {
                        LocalKinetixColors.current.accentPrimary
                    } else {
                        LocalKinetixColors.current.surfaceControl
                    },
                    RoundedCornerShape(StudioShapeTokens.radiusSm),
                ).semantics(mergeDescendants = true) {
                    this.selected = selected
                    if (accessibilityLabel != label) contentDescription = accessibilityLabel
                }.clickable(role = Role.Button, onClickLabel = onClickLabel, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) LocalKinetixColors.current.onAccent else LocalKinetixColors.current.inkSecondary,
            fontSize = 12.sp,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.SemiBold,
            fontStyle =
                if (italic) {
                    androidx.compose.ui.text.font.FontStyle.Italic
                } else {
                    androidx.compose.ui.text.font.FontStyle.Normal
                },
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ColorRow(
    label: String,
    color: Color4f,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .semantics(mergeDescendants = true) {}
                .clickable(role = Role.Button, onClickLabel = "Edit $label", onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = LocalKinetixColors.current.inkPrimary,
            fontSize = 12.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Box(
            modifier =
                Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .background(
                        androidx.compose.ui.graphics.Color(
                            safeChannel(color.r),
                            safeChannel(color.g),
                            safeChannel(color.b),
                            safeChannel(color.a),
                        ),
                        RoundedCornerShape(StudioShapeTokens.radiusSm),
                    ),
        )
    }
}

/** Non-finite or out-of-range color channels collapse to a finite [0, 1] value. */
internal fun safeChannel(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

private fun finiteOr(
    value: Float,
    fallback: Float,
): Float = if (value.isFinite()) value else fallback

internal fun sanitizeTextRangeStart(
    value: Float,
    currentEnd: Float,
): Float {
    val safeEnd = finiteOr(currentEnd, 1f).coerceIn(0f, 1f)
    return finiteOr(value, 0f).coerceIn(0f, safeEnd)
}

internal fun sanitizeTextRangeEnd(
    value: Float,
    currentStart: Float,
): Float {
    val safeStart = finiteOr(currentStart, 0f).coerceIn(0f, 1f)
    return finiteOr(value, 1f).coerceIn(safeStart, 1f)
}

@Composable
internal fun TextSlider(
    tagKey: String,
    label: String,
    value: Float,
    min: Float,
    max: Float,
    valueText: String,
    onCommit: (Float) -> Unit,
    onPreview: (Float) -> Unit = {},
    onReset: (() -> Unit)? = null,
    showPrecisionInput: Boolean = false,
    onTextInputOrModalActiveChange: (Boolean) -> Unit = {},
) {
    val safeValue = finiteOr(value, min).coerceIn(minOf(min, max), maxOf(min, max))
    InspectorParamSlider(
        pointerKey = tagKey,
        tagKey = tagKey,
        label = label,
        valueText = valueText,
        min = min,
        max = max,
        currentValue = safeValue,
        isInt = false,
        keyframeTint = 0,
        showKeyframe = false,
        onPreview = onPreview,
        onCommit = onCommit,
        onReset = onReset ?: { onCommit(safeValue) },
        onToggleKeyframe = {},
        showPrecisionInput = showPrecisionInput,
        onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
    )
}

@Composable
internal fun TextNodeSlider(
    tagKey: String,
    label: String,
    value: Float,
    min: Float,
    max: Float,
    onCommit: (Float) -> Unit,
    onPreview: (Float) -> Unit = {},
    onReset: (() -> Unit)? = null,
    showPrecisionInput: Boolean = false,
    onTextInputOrModalActiveChange: (Boolean) -> Unit = {},
) {
    val safeValue = finiteOr(value, min).coerceIn(minOf(min, max), maxOf(min, max))
    InspectorParamSlider(
        pointerKey = tagKey,
        tagKey = tagKey,
        label = label,
        valueText = OperatorInspectorModel.formatParamValue(safeValue, null),
        min = min,
        max = max,
        currentValue = safeValue,
        isInt = false,
        keyframeTint = 0,
        showKeyframe = false,
        onPreview = onPreview,
        onCommit = onCommit,
        onReset = onReset ?: { onCommit(safeValue) },
        onToggleKeyframe = {},
        showPrecisionInput = showPrecisionInput,
        onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
    )
}

/** Schema default for the text font size (reset target). */
internal const val DEFAULT_TEXT_FONT_SIZE_SP: Float = 48f

/** Pushes a transient text2d channel value to the renderer (no graph mutation). */
internal fun previewTextOverride(
    holder: StudioStateHolder,
    clipId: String,
    channel: String,
    value: Float,
) {
    if (!value.isFinite()) return
    val clip =
        holder.timeline.demoState
            .activeComposition()
            .clips[clipId] ?: return
    val textNode =
        clip.nodeGraph.nodes.values
            .firstOrNull { it.schemaId == TextClipHelper.TEXT2D_SCHEMA_ID } ?: return
    holder.nodeGraph.transientMutationManager.setBatch(mapOf(OverrideKey(textNode.nodeId, channel) to value))
    holder.renderViewState.value?.setTransientOverrides(holder.nodeGraph.transientMutationManager.snapshot())
}
