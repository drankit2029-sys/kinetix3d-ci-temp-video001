package com.kinetix3d.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.LocalLargeTouchTargets
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.StudioDialog
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioTimecodeStyle

/** Minimum touch target (>= 44.dp primary; >= 24.dp absolute floor). */
val PRECISION_PILL_MIN_TOUCH_TARGET: Dp = 48.dp

/** TASK-056: paste/typing DoS cap for the precision dialog field. */
internal const val MAX_PRECISION_INPUT_CHARS = 48

internal enum class PrecisionPillLayoutMode {
    VALUE_ONLY,
    COMPACT_STACKED,
    INLINE_LABELED,
}

internal fun resolvePrecisionPillLayout(
    showLabel: Boolean,
    compactStacked: Boolean,
): PrecisionPillLayoutMode =
    when {
        !showLabel -> PrecisionPillLayoutMode.VALUE_ONLY
        compactStacked -> PrecisionPillLayoutMode.COMPACT_STACKED
        else -> PrecisionPillLayoutMode.INLINE_LABELED
    }

/** A draft is committable only when it holds a finite number (incomplete forms are rejected). */
internal fun isCommittableNumericDraft(text: String): Boolean =
    text.isNotEmpty() && text != "-" && text != "." && text != "-." && text.toFloatOrNull()?.isFinite() == true

/**
 * Tappable Obsidian numeric pill ([studioTimecodeStyle()] `tnum`,
 * [LocalKinetixColors.current.surfaceElevated] tonal fill).
 *
 * Tapping opens a compact borderless OLED [StudioDialog] with keypad + field.
 * Exposes [onTextInputOrModalActiveChange]: emits `true` when open/focused,
 * `false` on commit/dismiss/dispose (so `4C` wires it into `hasModalDialog` &
 * `isTextInputFocused` guards).
 *
 * `label`, `valueText`, `modifier`, `onTextInputOrModalActiveChange` remain
 * source-compatible with the skeleton.
 */
@Composable
fun PrecisionValuePill(
    label: String,
    valueText: String,
    modifier: Modifier = Modifier,
    onTextInputOrModalActiveChange: (Boolean) -> Unit = {},
    onCommit: (String) -> Unit = {},
    minTouchTarget: Dp = PRECISION_PILL_MIN_TOUCH_TARGET,
    showLabel: Boolean = true,
    compactStacked: Boolean = false,
    /** When false the pill renders tonally but never opens the keypad dialog. */
    enabled: Boolean = true,
) {
    var open by remember { mutableStateOf(false) }
    var draft by remember(valueText) { mutableStateOf(sanitizeNumeric(valueText)) }

    fun emitActive(active: Boolean) = onTextInputOrModalActiveChange(active)

    DisposableEffect(Unit) {
        onDispose { onTextInputOrModalActiveChange(false) }
    }

    // pill
    val layoutMode = resolvePrecisionPillLayout(showLabel, compactStacked)
    // TASK-025 §3.4: cap the effective font scale at 1.25x so readouts never clip at fontScale 1.5f
    // (StudioDialog already owns the single .imePadding(); nothing is added here).
    val fontScale = LocalDensity.current.fontScale
    val downscale = if (fontScale > 1.25f) 1.25f / fontScale else 1f
    val baseTimecode = studioTimecodeStyle()
    val timecode =
        if (downscale < 1f) {
            baseTimecode.copy(
                fontSize = baseTimecode.fontSize * downscale,
                lineHeight = baseTimecode.lineHeight * downscale,
            )
        } else {
            baseTimecode
        }
    val effectiveMinTouchTarget =
        if (LocalLargeTouchTargets.current) minTouchTarget.coerceAtLeast(48.dp) else minTouchTarget
    val pillModifier =
        modifier
            .defaultMinSize(minWidth = effectiveMinTouchTarget, minHeight = effectiveMinTouchTarget)
            .background(LocalKinetixColors.current.surfaceElevated, RoundedCornerShape(StudioShapeTokens.radiusMd))
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = "Edit $label") {
                draft = sanitizeNumeric(valueText)
                open = true
                emitActive(true)
            }.semantics(mergeDescendants = true) {
                testTagsAsResourceId = true
                if (layoutMode == PrecisionPillLayoutMode.VALUE_ONLY) contentDescription = "$label: $valueText"
            }.testTag("precision_pill")
            .padding(
                horizontal = if (layoutMode == PrecisionPillLayoutMode.COMPACT_STACKED) 6.dp else 10.dp,
                vertical = if (layoutMode == PrecisionPillLayoutMode.COMPACT_STACKED) 4.dp else 6.dp,
            )

    when (layoutMode) {
        PrecisionPillLayoutMode.VALUE_ONLY -> {
            Box(modifier = pillModifier, contentAlignment = Alignment.Center) {
                Text(
                    text = valueText,
                    color = LocalKinetixColors.current.inkPrimary,
                    style = timecode,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        PrecisionPillLayoutMode.COMPACT_STACKED -> {
            Column(
                modifier = pillModifier,
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = label,
                    color = LocalKinetixColors.current.inkSecondary,
                    style =
                        timecode.copy(
                            color = LocalKinetixColors.current.inkSecondary,
                            fontSize = (10f * downscale).sp,
                        ),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = valueText,
                    color = LocalKinetixColors.current.inkPrimary,
                    style = timecode.copy(fontSize = (11f * downscale).sp),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        PrecisionPillLayoutMode.INLINE_LABELED -> {
            Row(
                modifier = pillModifier,
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = label,
                    color = LocalKinetixColors.current.inkSecondary,
                    style = timecode.copy(color = LocalKinetixColors.current.inkSecondary),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    text = valueText,
                    color = LocalKinetixColors.current.inkPrimary,
                    style = timecode,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    if (open) {
        val compactLandscape = LocalConfiguration.current.screenHeightDp < 480
        val canCommit = isCommittableNumericDraft(draft)
        val errorText =
            if (canCommit) {
                null
            } else if (draft.isEmpty() || draft == "-" || draft == "." || draft == "-.") {
                "Enter a number"
            } else {
                "Enter a finite number"
            }
        val commitDraft = {
            if (canCommit) {
                val out = draft
                open = false
                emitActive(false)
                onCommit(out)
            }
        }
        val okTint =
            if (canCommit) {
                LocalKinetixColors.current.accentPrimary
            } else {
                LocalKinetixColors.current.inkMuted.copy(alpha = 0.38f)
            }
        StudioDialog(
            onDismissRequest = {
                open = false
                emitActive(false)
            },
            title = {
                Text(
                    label,
                    color = LocalKinetixColors.current.inkPrimary,
                    style = LocalTextStyle.current.scaledBy(downscale),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(if (compactLandscape) 6.dp else 10.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        // dark numeric field
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .background(
                                        LocalKinetixColors.current.surfaceChrome,
                                        RoundedCornerShape(StudioShapeTokens.radiusSm),
                                    ).padding(horizontal = 12.dp),
                            contentAlignment = Alignment.CenterEnd,
                        ) {
                            BasicTextField(
                                value = draft,
                                onValueChange = { next ->
                                    if (draft.length >= MAX_PRECISION_INPUT_CHARS && next.length == draft.length + 1) {
                                        draft
                                    } else {
                                        draft = filterNumeric(next)
                                    }
                                },
                                singleLine = true,
                                textStyle = timecode.copy(textAlign = TextAlign.End),
                                cursorBrush = SolidColor(LocalKinetixColors.current.accentPrimary),
                                keyboardOptions =
                                    KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = { commitDraft() }),
                                modifier =
                                    Modifier.fillMaxWidth().testTag("precision_dialog_input").semantics {
                                        contentDescription = "$label value"
                                        if (errorText != null) error(errorText)
                                    },
                            )
                        }
                        if (errorText != null) {
                            Text(
                                text = errorText,
                                color = LocalKinetixColors.current.inkMuted,
                                fontSize = (11f * downscale).sp,
                                lineHeight = (13f * downscale).sp,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier =
                                    Modifier
                                        .heightIn(min = if (compactLandscape) 18.dp else 20.dp)
                                        .testTag("precision_dialog_error")
                                        .clearAndSetSemantics {},
                            )
                        }
                    }
                    NumericKeypad(
                        textStyle = timecode,
                        onDigit = { draft = filterNumeric(draft + it) },
                        onDot = { if (!draft.contains('.')) draft = filterNumeric("$draft.") },
                        onBackspace = { draft = draft.dropLast(1) },
                        onClear = { draft = "" },
                        onNegate = { draft = toggleSign(draft) },
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = commitDraft,
                    enabled = canCommit,
                    modifier =
                        Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("precision_dialog_ok")
                            .semantics { if (errorText != null) stateDescription = errorText },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            StudioIcons.Check,
                            contentDescription = null,
                            tint = okTint,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            "OK",
                            color = okTint,
                            style = LocalTextStyle.current.scaledBy(downscale),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        open = false
                        emitActive(false)
                    },
                    modifier =
                        Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("precision_dialog_cancel"),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            StudioIcons.Close,
                            contentDescription = null,
                            tint = LocalKinetixColors.current.inkSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            "Cancel",
                            color = LocalKinetixColors.current.inkSecondary,
                            style = LocalTextStyle.current.scaledBy(downscale),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            },
        )
    }
}

/** TASK-056: scales typography down at fontScale > 1.25f while leaving Unspecified sizes intact. */
private fun TextStyle.scaledBy(factor: Float): TextStyle =
    if (factor < 1f) {
        copy(
            fontSize = if (fontSize.isSpecified) fontSize * factor else fontSize,
            lineHeight = if (lineHeight.isSpecified) lineHeight * factor else lineHeight,
        )
    } else {
        this
    }

@Composable
private fun NumericKeypad(
    textStyle: TextStyle,
    onDigit: (String) -> Unit,
    onDot: () -> Unit,
    onBackspace: () -> Unit,
    onClear: () -> Unit,
    onNegate: () -> Unit,
) {
    val keys =
        listOf(
            listOf("7", "8", "9"),
            listOf("4", "5", "6"),
            listOf("1", "2", "3"),
            listOf("0", ".", "-"),
        )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        keys.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                row.forEach { key ->
                    val keyTag =
                        when (key) {
                            "." -> "dot"
                            "-" -> "neg"
                            else -> key
                        }
                    KeypadButton(
                        label = key,
                        modifier = Modifier.weight(1f),
                        textStyle = textStyle,
                        testTag = "precision_key_$keyTag",
                        onClickLabel = if (key == "-") "Toggle sign" else "Enter $key",
                        onClick = {
                            when (key) {
                                "." -> onDot()
                                "-" -> onNegate()
                                else -> onDigit(key)
                            }
                        },
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            KeypadButton(
                label = "CLR",
                modifier = Modifier.weight(1f),
                textStyle = textStyle,
                testTag = "precision_key_clr",
                onClickLabel = "Clear value",
                onClick = onClear,
            )
            // backspace
            ObsidianIconButton(
                icon = StudioIcons.Delete,
                contentDescription = "Backspace",
                onClick = onBackspace,
                minTouchTarget = 48.dp,
                modifier = Modifier.weight(1f).testTag("precision_key_backspace"),
            )
        }
    }
}

@Composable
private fun KeypadButton(
    label: String,
    modifier: Modifier = Modifier,
    textStyle: TextStyle = studioTimecodeStyle(),
    testTag: String? = null,
    onClickLabel: String = "Enter $label",
    onClick: () -> Unit,
) {
    Box(
        modifier =
            modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .background(LocalKinetixColors.current.surfaceElevated, RoundedCornerShape(StudioShapeTokens.radiusMd))
                .semantics(mergeDescendants = true) {}
                .clickable(role = Role.Button, onClickLabel = onClickLabel, onClick = onClick)
                .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
                .padding(8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = LocalKinetixColors.current.inkPrimary,
            style = textStyle,
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun sanitizeNumeric(text: String): String {
    val t = text.trim()
    return if (t.isEmpty()) "" else filterNumeric(t)
}

/** ASCII-only numeric filter: one dot, a leading minus, capped at [MAX_PRECISION_INPUT_CHARS]. */
internal fun filterNumeric(text: String): String {
    val trimmed = text.trimStart()
    val out = StringBuilder()
    var seenDot = false
    for ((idx, c) in trimmed.withIndex()) {
        if (out.length >= MAX_PRECISION_INPUT_CHARS) break
        when {
            c in '0'..'9' -> {
                out.append(c)
            }

            c == '.' && !seenDot -> {
                seenDot = true
                out.append(c)
            }

            c == '-' && idx == 0 -> {
                out.append(c)
            }
        }
    }
    return out.toString()
}

private fun toggleSign(text: String): String =
    when {
        text.startsWith("-") -> text.removePrefix("-")
        text.length >= MAX_PRECISION_INPUT_CHARS -> text
        text.isEmpty() -> "-"
        else -> "-$text"
    }
