/*
 * Kinetix3D Studio — :ui-studio
 * Obsidian live GLSL editor sheet, DECOUPLED from :engine-render: validation
 * and @param extraction arrive through the host-supplied [validateGlsl]
 * callback returning pure-UI models. Pinned header/footer, scrollable body,
 * synchronized line-number gutter, horizontal code scroll, symbol bar and
 * auto-generated @param controls.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.StudioBottomSheet
import com.kinetix3d.ui.theme.StudioIcons

/**
 * Pure-UI compile error: line number + message. Defined inside :ui-studio so
 * no :engine-render import leaks into the editor sheet.
 */
data class GlslCompileErrorUi(
    val lineNumber: Int,
    val message: String,
)

/** Pure-UI @param descriptor fed to auto-generated sliders. */
data class GlslParamUi(
    val name: String,
    val glslType: String,
    val defaultValue: List<Float>,
    val min: Float = 0f,
    val max: Float = 1f,
)

/** Decoupled validation result supplied by the host via `validateGlsl`. */
data class GlslValidationUi(
    val error: GlslCompileErrorUi?,
    val params: List<GlslParamUi>,
)

/** Portrait/compact-height sheets disable drag gestures so code scrolling stays authoritative. */
fun liveGlslSheetGesturesEnabled(
    layoutMode: StudioLayoutMode,
    screenHeightDp: Int = Int.MAX_VALUE,
): Boolean = layoutMode != StudioLayoutMode.COMPACT_PORTRAIT && screenHeightDp >= 500

/** Minimum touch target for the Reset / Apply actions. */
val GLSL_ACTION_MIN_TARGET = 44.dp

/**
 * Lightweight recipe UI model. Defined inside :ui-studio so the editor sheet
 * stays DECOUPLED from :engine-render (no GlslRecipe import leaks in).
 */
data class GlslRecipeUi(
    val id: String,
    val name: String,
    val source: String,
)

private val GLSL_SYMBOLS = listOf("vec2", "vec3", "float", "uTime", "uTexture", "@param", ";", "{}")

/**
 * Obsidian live GLSL editor, hostable in [StudioBottomSheet] or a side panel.
 *
 * @param validateGlsl decoupled validator (host bridges :engine-render here)
 * @param onParamPreview transient @param slider preview (name -> components)
 * @param onParamCommit 1-Undo @param commit on slider release
 */
@Composable
fun LiveGlslEditorSheet(
    source: String,
    onSourceChange: (String) -> Unit,
    onApply: (String) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
    onTextInputOrModalActiveChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
    sheetHosted: Boolean = true,
    compileError: GlslCompileErrorUi? = null,
    layoutMode: StudioLayoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
    title: String = "Live GLSL",
    recipes: List<GlslRecipeUi> = emptyList(),
    validateGlsl: (String) -> GlslValidationUi = { GlslValidationUi(null, emptyList()) },
    onParamPreview: (String, FloatArray) -> Unit = { _, _ -> },
    onParamCommit: (String, FloatArray) -> Unit = { _, _ -> },
) {
    val touchTarget = Stage3DViewportMath.touchTarget(layoutMode, 0)
    val actionTarget = maxOf(GLSL_ACTION_MIN_TARGET, touchTarget)
    var draftValue by remember { mutableStateOf(TextFieldValue(source)) }
    var fieldFocused by remember { mutableStateOf(false) }
    val activeChangeState = rememberUpdatedState(onTextInputOrModalActiveChange)
    val configuration = LocalConfiguration.current
    val screenHeightDp = configuration.screenHeightDp
    val screenWidthDp = configuration.screenWidthDp
    val gesturesEnabled = liveGlslSheetGesturesEnabled(layoutMode, screenHeightDp)

    // External source changes (recipe/reset/host) resync the draft.
    LaunchedEffect(source) {
        if (draftValue.text != source) {
            draftValue = TextFieldValue(source, selection = TextRange(source.length))
        }
    }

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

    val draft = draftValue.text
    val validateState = rememberUpdatedState(validateGlsl)
    val validation = remember(draft) { validateState.value(draft) }
    val activeError = compileError ?: validation.error
    var paramValues by remember(validation.params) {
        mutableStateOf(validation.params.associate { it.name to it.defaultValue.toFloatArray() })
    }
    val previewState = rememberUpdatedState(onParamPreview)
    val commitState = rememberUpdatedState(onParamCommit)

    fun insertSymbol(symbol: String) {
        val sel = draftValue.selection
        val inserted =
            when (symbol) {
                "{}" -> "{}"
                else -> symbol
            }
        val newText =
            draftValue.text.substring(0, sel.start) + inserted + draftValue.text.substring(sel.end)
        val cursor = sel.start + inserted.length
        val newValue =
            TextFieldValue(
                text = newText,
                selection = if (symbol == "{}") TextRange(sel.start + 1) else TextRange(cursor),
            )
        draftValue = newValue
        onSourceChange(newText)
    }

    val content: @Composable () -> Unit = {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Pinned header.
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!gesturesEnabled) {
                    ObsidianIconButton(
                        icon = StudioIcons.Close,
                        contentDescription = "Close",
                        onClick = ::dismiss,
                        minTouchTarget = 44.dp,
                    )
                }
                Row(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ObsidianPillBadge(text = "GLSL ES 3.00", statusColor = LocalKinetixColors.current.accentPrimary)
                    if (screenWidthDp >= 360) {
                        ObsidianPillBadge(
                            text = if (gesturesEnabled) "SHEET DRAG" else "SCROLL LOCKED",
                            statusColor =
                                if (gesturesEnabled) {
                                    LocalKinetixColors.current.inkMuted
                                } else {
                                    LocalKinetixColors.current.accentPrimary
                                },
                        )
                    }
                }
            }

            // Scrollable body.
            Column(
                modifier =
                    Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // 1-tap horizontal recipe strip above the code editor.
                if (recipes.isNotEmpty()) {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(recipes, key = { it.id }) { recipe ->
                            GlslRecipeChip(
                                label = recipe.name,
                                onClick = {
                                    draftValue =
                                        TextFieldValue(recipe.source, selection = TextRange(recipe.source.length))
                                    onSourceChange(recipe.source)
                                    onApply(recipe.source)
                                },
                            )
                        }
                    }
                }

                // Quick-symbol accessory row.
                LazyRow(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(GLSL_SYMBOLS) { symbol ->
                        GlslRecipeChip(label = symbol, onClick = { insertSymbol(symbol) })
                    }
                }

                // Code editor: shared vertical scroll (gutter + field), field scrolls horizontally.
                val codeMinMax =
                    if (screenHeightDp < 500) {
                        120.dp to 160.dp
                    } else {
                        180.dp to 280.dp
                    }
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = codeMinMax.first, max = codeMinMax.second)
                            .background(LocalKinetixColors.current.canvas, RoundedCornerShape(8.dp))
                            .border(
                                1.dp,
                                if (activeError !=
                                    null
                                ) {
                                    LocalKinetixColors.current.semanticDanger
                                } else {
                                    LocalKinetixColors.current.dividerHairline
                                },
                                RoundedCornerShape(8.dp),
                            ),
                ) {
                    Row(
                        modifier =
                            Modifier
                                .matchParentSize()
                                .verticalScroll(rememberScrollState())
                                .padding(10.dp),
                    ) {
                        Column(modifier = Modifier.width(34.dp)) {
                            val lineCount = maxOf(1, draft.lines().size)
                            for (idx in 1..lineCount) {
                                val isError = activeError?.lineNumber == idx
                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .background(
                                                if (isError) {
                                                    LocalKinetixColors.current.semanticDanger.copy(
                                                        alpha = 0.16f,
                                                    )
                                                } else {
                                                    Color.Transparent
                                                },
                                            ),
                                ) {
                                    Text(
                                        text = idx.toString(),
                                        color =
                                            if (isError) {
                                                LocalKinetixColors.current.inkPrimary
                                            } else {
                                                LocalKinetixColors.current.inkMuted
                                            },
                                        style =
                                            TextStyle(
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 12.sp,
                                                lineHeight = 17.sp,
                                                fontFeatureSettings = "tnum",
                                            ),
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        BasicTextField(
                            value = draftValue,
                            onValueChange = { newValue ->
                                draftValue = newValue
                                onSourceChange(newValue.text)
                            },
                            textStyle =
                                TextStyle(
                                    color = LocalKinetixColors.current.inkPrimary,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontFeatureSettings = "tnum",
                                ),
                            cursorBrush = SolidColor(LocalKinetixColors.current.accentPrimary),
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .horizontalScroll(rememberScrollState())
                                    .onFocusChanged { focus ->
                                        fieldFocused = focus.isFocused
                                        activeChangeState.value(visible || focus.isFocused)
                                    },
                        )
                    }
                }

                if (activeError != null) {
                    GlslErrorBanner(error = activeError, draft = draft)
                }

                // Auto-generated @param controls.
                if (validation.params.isNotEmpty()) {
                    Text(
                        text = "Parameters",
                        color = LocalKinetixColors.current.inkPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    for (param in validation.params) {
                        val values = paramValues[param.name] ?: param.defaultValue.toFloatArray()
                        val components = maxOf(1, values.size)
                        for (ci in 0 until components) {
                            val compLabel =
                                if (components == 1) param.name else "${param.name}.${"xyzw".getOrElse(ci) { 'x' }}"
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = compLabel,
                                    color = LocalKinetixColors.current.inkSecondary,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.width(110.dp),
                                )
                                Slider(
                                    value = values.getOrElse(ci) { 0f }.coerceIn(param.min, param.max),
                                    onValueChange = { newVal ->
                                        val updated = values.copyOf()
                                        updated[ci] = newVal
                                        paramValues = paramValues + (param.name to updated)
                                        previewState.value(param.name, updated)
                                    },
                                    onValueChangeFinished = {
                                        val latest = paramValues[param.name] ?: values
                                        commitState.value(param.name, latest.copyOf())
                                    },
                                    valueRange = param.min..param.max,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }

            // Pinned footer.
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                GlslActionButton(
                    label = "Reset",
                    onClick = {
                        draftValue = TextFieldValue(source, selection = TextRange(source.length))
                        onReset()
                    },
                    modifier = Modifier.weight(1f),
                    minTouchTarget = actionTarget,
                )
                GlslActionButton(
                    label = "Apply",
                    onClick = { onApply(draft) },
                    modifier = Modifier.weight(1f),
                    accent = true,
                    minTouchTarget = actionTarget,
                )
            }
        }
    }

    if (sheetHosted) {
        StudioBottomSheet(
            show = visible,
            onDismiss = ::dismiss,
            title = title,
            sheetGesturesEnabled = gesturesEnabled,
        ) {
            Box(modifier = modifier) { content() }
        }
    } else {
        if (!visible) return
        Column(
            modifier =
                modifier
                    .fillMaxWidth()
                    .background(LocalKinetixColors.current.surfaceChrome)
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, color = LocalKinetixColors.current.inkPrimary, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
private fun GlslRecipeChip(
    label: String,
    onClick: () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .defaultMinSize(minHeight = 44.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(LocalKinetixColors.current.surfaceControl)
                .border(1.dp, LocalKinetixColors.current.accentPrimary, RoundedCornerShape(8.dp))
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = LocalKinetixColors.current.inkPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun GlslErrorBanner(
    error: GlslCompileErrorUi,
    draft: String,
) {
    val offendingLine = draft.lines().getOrNull(error.lineNumber - 1)
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(LocalKinetixColors.current.semanticDanger.copy(alpha = 0.16f), RoundedCornerShape(8.dp))
                .border(1.dp, LocalKinetixColors.current.semanticDanger, RoundedCornerShape(8.dp))
                .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ObsidianPillBadge(text = "L${error.lineNumber}", statusColor = LocalKinetixColors.current.semanticDanger)
            Text(
                text = error.message,
                color = LocalKinetixColors.current.inkPrimary,
                fontSize = 10.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (offendingLine != null) {
            Text(
                text = "${error.lineNumber}: $offendingLine",
                color = LocalKinetixColors.current.inkSecondary,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun GlslActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    minTouchTarget: Dp = GLSL_ACTION_MIN_TARGET,
) {
    Box(
        modifier =
            modifier
                .defaultMinSize(minHeight = minTouchTarget)
                .clip(RoundedCornerShape(8.dp))
                .background(
                    if (accent) LocalKinetixColors.current.accentPrimary else LocalKinetixColors.current.surfaceControl,
                ).border(
                    1.dp,
                    if (accent) {
                        LocalKinetixColors.current.accentPrimary
                    } else {
                        LocalKinetixColors.current.dividerHairline
                    },
                    RoundedCornerShape(8.dp),
                ).clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (accent) LocalKinetixColors.current.onAccent else LocalKinetixColors.current.inkPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
        )
    }
}
