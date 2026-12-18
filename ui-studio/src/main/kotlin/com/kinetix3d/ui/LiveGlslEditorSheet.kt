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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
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
import com.kinetix3d.ui.theme.StudioCapsuleSlider
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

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

private val ParamValuesSaver =
    mapSaver<Map<String, FloatArray>>(
        save = { map -> map.mapValues { (_, arr) -> arr.toList() } },
        restore = { restored ->
            restored.mapValues { (_, v) ->
                (v as? List<*>)?.mapNotNull { (it as? Number)?.toFloat() }?.toFloatArray() ?: FloatArray(0)
            }
        },
    )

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
    var draftValue by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(source))
    }
    var lastSyncedSource by rememberSaveable { mutableStateOf(source) }
    var fieldFocused by remember { mutableStateOf(false) }
    val activeChangeState = rememberUpdatedState(onTextInputOrModalActiveChange)
    val configuration = LocalConfiguration.current
    val screenHeightDp = configuration.screenHeightDp
    val screenWidthDp = configuration.screenWidthDp
    val gesturesEnabled = liveGlslSheetGesturesEnabled(layoutMode, screenHeightDp)

    // External source changes (recipe/reset/host) resync the draft.
    LaunchedEffect(source) {
        if (source != lastSyncedSource) {
            lastSyncedSource = source
            if (draftValue.text != source) {
                draftValue = TextFieldValue(source, selection = TextRange(source.length))
            }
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
    // 150 ms debounce + off-main validation: keystrokes never block the UI thread.
    var validation by remember { mutableStateOf(GlslValidationUi(null, emptyList())) }
    var hasValidated by remember { mutableStateOf(false) }
    LaunchedEffect(draft) {
        delay(150L)
        validation = withContext(Dispatchers.Default) { validateState.value(draft) }
        hasValidated = true
    }
    val activeError = compileError ?: validation.error
    // Preserve already-edited @param values across code edits; hydrate new params.
    var paramValues by rememberSaveable(stateSaver = ParamValuesSaver) {
        mutableStateOf(emptyMap<String, FloatArray>())
    }
    LaunchedEffect(validation.params, hasValidated) {
        if (!hasValidated) return@LaunchedEffect
        paramValues =
            validation.params.associate { param ->
                param.name to (paramValues[param.name] ?: param.defaultValue.toFloatArray())
            }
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

    val content: @Composable (Boolean, Boolean) -> Unit = { compactOuterScroll, boundedHeight ->
        Column(modifier = Modifier.fillMaxWidth()) {
            // Pinned header.
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!gesturesEnabled) {
                    ObsidianIconButton(
                        icon = StudioIcons.Close,
                        contentDescription = "Close",
                        onClick = ::dismiss,
                        minTouchTarget = 48.dp,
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

            // Scrollable body: never nested under the host's outer scroll, and never
            // measured with an unbounded vertical scroll under Constraints.Infinity.
            Column(
                modifier =
                    if (boundedHeight && !compactOuterScroll) {
                        Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                    } else {
                        Modifier
                    },
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // 1-tap horizontal recipe strip above the code editor.
                if (recipes.isNotEmpty()) {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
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
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(GLSL_SYMBOLS) { symbol ->
                        GlslRecipeChip(label = symbol, onClick = { insertSymbol(symbol) })
                    }
                }

                // Code editor: shared vertical scroll (gutter + field), field scrolls horizontally.
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 220.dp)
                            .background(
                                if (activeError != null) {
                                    LocalKinetixColors.current.semanticDanger.copy(alpha = 0.10f)
                                } else {
                                    LocalKinetixColors.current.canvas
                                },
                                RoundedCornerShape(StudioShapeTokens.radiusMd),
                            ),
                ) {
                    // Gutter + field share one vertical scroll so line numbers never drift.
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(10.dp),
                    ) {
                        Column(
                            modifier =
                                Modifier.width(
                                    if (LocalDensity.current.fontScale > 1.2f) 48.dp else 34.dp,
                                ),
                        ) {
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
                                if (components == 1) {
                                    param.name
                                } else {
                                    "${param.name}.${"xyzw".getOrElse(ci) { 'x' }}"
                                }
                            val safeMin = if (param.min.isFinite()) param.min else 0f
                            val safeMax = if (param.max.isFinite()) param.max else safeMin + 1f
                            val lo = minOf(safeMin, safeMax)
                            val maxBound = maxOf(safeMin, safeMax)
                            val hi =
                                when {
                                    maxBound > lo -> maxBound
                                    lo < Float.MAX_VALUE -> java.lang.Math.nextUp(lo)
                                    else -> lo
                                }
                            val rawVal = values.getOrElse(ci) { lo }
                            val safeVal = if (rawVal.isFinite()) rawVal.coerceIn(lo, hi) else lo
                            StudioCapsuleSlider(
                                label = compLabel,
                                value = safeVal,
                                valueRange = lo..hi,
                                formattedValue = String.format(java.util.Locale.US, "%.3f", safeVal),
                                onValueChange = { newVal ->
                                    val updated =
                                        if (ci < values.size) {
                                            values.copyOf()
                                        } else {
                                            FloatArray(ci + 1) { if (it < values.size) values[it] else lo }
                                        }
                                    updated[ci] = newVal
                                    paramValues = paramValues + (param.name to updated)
                                    previewState.value(param.name, updated)
                                },
                                onValueChangeFinished = {
                                    val latest = paramValues[param.name] ?: values
                                    commitState.value(param.name, latest.copyOf())
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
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
                    onClick = { if (activeError == null) onApply(draft) },
                    modifier = Modifier.weight(1f),
                    accent = activeError == null,
                    enabled = activeError == null,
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
            maxHeightFraction = if (screenHeightDp < 480) 0.75f else 0.55f,
        ) {
            // Measure inside the sheet's own Dialog window, never outside StudioBottomSheet.
            BoxWithConstraints(modifier = modifier) {
                val boundedHeight = maxHeight != Dp.Infinity
                val compactOuterScroll = boundedHeight && maxHeight < 220.dp
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .then(if (compactOuterScroll) Modifier.verticalScroll(rememberScrollState()) else Modifier),
                ) {
                    content(compactOuterScroll, boundedHeight)
                }
            }
        }
    } else {
        if (!visible) return
        BoxWithConstraints(modifier = modifier.imePadding().fillMaxWidth()) {
            val boundedHeight = maxHeight != Dp.Infinity
            val compactOuterScroll = boundedHeight && maxHeight < 320.dp
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(LocalKinetixColors.current.surfaceChrome)
                        .then(if (compactOuterScroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                        .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(title, color = LocalKinetixColors.current.inkPrimary, fontWeight = FontWeight.SemiBold)
                content(compactOuterScroll, boundedHeight)
            }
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
                .defaultMinSize(minHeight = 48.dp)
                .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                .background(LocalKinetixColors.current.surfaceControl)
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
                .background(
                    LocalKinetixColors.current.semanticDanger.copy(alpha = 0.16f),
                    RoundedCornerShape(StudioShapeTokens.radiusMd),
                ).padding(8.dp),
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
    enabled: Boolean = true,
    minTouchTarget: Dp = GLSL_ACTION_MIN_TARGET,
) {
    Box(
        modifier =
            modifier
                .defaultMinSize(minHeight = minTouchTarget)
                .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                .background(
                    if (accent) LocalKinetixColors.current.accentPrimary else LocalKinetixColors.current.surfaceControl,
                ).clickable(role = Role.Button, enabled = enabled, onClick = onClick)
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
