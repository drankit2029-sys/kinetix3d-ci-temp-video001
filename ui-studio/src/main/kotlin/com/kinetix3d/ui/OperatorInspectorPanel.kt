/*
 * Kinetix3D Studio — :ui-studio
 * Schema-driven operator inspector: compact 2-action header + More overflow,
 * mode chips, pointer-stable sliders (transient preview, 1-Undo commit),
 * inline ColorSuite Lift/Gamma/Gain wheels, keyframe diamonds.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.model.Color4f
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.KinetixOperatorSchema
import com.kinetix3d.model.KinetixPluginRegistry
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.ParamSpec
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.UnitType
import com.kinetix3d.ui.inspector.InspectorParamSlider
import com.kinetix3d.ui.inspector.contrastInkFor
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioCapsuleSlider
import com.kinetix3d.ui.theme.StudioDensityTokens
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val KEYFRAME_TINT_NONE = 0
private const val KEYFRAME_TINT_AMBER = 1
private const val KEYFRAME_TINT_CYAN = 2

@Composable
fun OperatorInspectorPanel(
    node: GraphNode,
    modifier: Modifier = Modifier,
    playheadUsProvider: () -> Long = { 0L },
    onSelectNode: (String) -> Unit = {},
    onToggleBypass: (String) -> Unit = {},
    onDeleteNode: (String) -> Unit = {},
    onMoveNode: (String, Int) -> Unit = { _, _ -> },
    onCopyFx: (String) -> Unit = {},
    onResetParams: (String) -> Unit = {},
    onModeChanged: (String, String?) -> Unit = { _, _ -> },
    onOpenGlslEditor: () -> Unit = {},
    onSplineAction: () -> Unit = {},
    onPreviewOverrides: (Map<OverrideKey, Float>) -> Unit = {},
    onCancelPreviewOverrides: () -> Unit = {},
    onCommitChannels: (String, Map<String, ParamChannel>) -> Unit = { _, _ -> },
    onToggleKeyframe: (String, String, Float) -> Unit = { _, _, _ -> },
    onColorPickRequest: (Color4f, (Color4f) -> Unit, (Color4f) -> Unit) -> Unit = { _, _, _ -> },
    onTextInputOrModalActiveChange: (Boolean) -> Unit = {},
    showHeader: Boolean = true,
    pluginRegistry: KinetixPluginRegistry = KinetixPluginRegistry.default,
) {
    val schema = pluginRegistry.byId(node.schemaId)
    var menuOpen by remember(node.nodeId) { mutableStateOf(false) }
    Column(
        modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(StudioDensityTokens.childRowGap),
    ) {
        if (showHeader) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = schema?.displayName ?: node.schemaId,
                    color = LocalKinetixColors.current.inkPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                ObsidianIconButton(
                    icon = if (node.enabled) StudioIcons.EyeOpen else StudioIcons.EyeClosed,
                    contentDescription =
                        if (node.enabled) {
                            "Bypass ${schema?.displayName ?: node.schemaId}"
                        } else {
                            "Enable ${schema?.displayName ?: node.schemaId}"
                        },
                    onClick = { onToggleBypass(node.nodeId) },
                    minTouchTarget = 48.dp,
                    tint =
                        if (node.enabled) {
                            LocalKinetixColors.current.accentPrimary
                        } else {
                            LocalKinetixColors.current.inkSecondary
                        },
                )
                Box {
                    ObsidianIconButton(
                        icon = StudioIcons.MoreVert,
                        contentDescription = "More actions",
                        onClick = { menuOpen = true },
                        minTouchTarget = 48.dp,
                    )
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                        modifier = Modifier.semantics { testTagsAsResourceId = true },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Move Up", maxLines = 1) },
                            onClick = {
                                menuOpen = false
                                onMoveNode(node.nodeId, -1)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Move Down", maxLines = 1) },
                            onClick = {
                                menuOpen = false
                                onMoveNode(node.nodeId, 1)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Copy FX", maxLines = 1) },
                            onClick = {
                                menuOpen = false
                                onCopyFx(node.nodeId)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Reset Defaults", maxLines = 1) },
                            onClick = {
                                menuOpen = false
                                onResetParams(node.nodeId)
                            },
                        )
                        if (node.schemaId == Stage3DAndSimSchemas.GLSL_SANDBOX_ID) {
                            DropdownMenuItem(
                                text = { Text("GLSL Code", maxLines = 1) },
                                onClick = {
                                    menuOpen = false
                                    onOpenGlslEditor()
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Delete", color = LocalKinetixColors.current.semanticDanger, maxLines = 1) },
                            onClick = {
                                menuOpen = false
                                onDeleteNode(node.nodeId)
                            },
                        )
                    }
                }
            }
        }

        if (node.schemaId == Stage3DAndSimSchemas.GLSL_SANDBOX_ID) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                        .background(
                            LocalKinetixColors.current.accentSoft,
                            RoundedCornerShape(StudioShapeTokens.radiusMd),
                        ).clickable(role = Role.Button, onClick = onOpenGlslEditor)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        StudioIcons.Code,
                        contentDescription = null,
                        tint = LocalKinetixColors.current.accentPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        "GLSL Code",
                        color = LocalKinetixColors.current.accentPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        if (schema == null) {
            Text(
                node.schemaId,
                color = LocalKinetixColors.current.inkSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                softWrap = false,
            )
            return@Column
        }

        val activeModeId = node.modeId ?: schema.modes.firstOrNull()?.modeId
        if (schema.modes.size > 1) {
            val labels = schema.modes.map { it.label }
            val selected = schema.modes.indexOfFirst { it.modeId == activeModeId }.coerceAtLeast(0)
            ObsidianSegmentedBar(
                items = labels,
                selectedIndex = selected,
                onSelect = { idx -> onModeChanged(node.nodeId, schema.modes[idx].modeId) },
                minTouchTarget = 48.dp,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (node.schemaId == "kinetix.color-suite" && activeModeId == "cdl") {
            ColorSuiteWheels(
                node = node,
                onPreviewOverrides = onPreviewOverrides,
                onCommitChannels = onCommitChannels,
                onCancelPreviewOverrides = onCancelPreviewOverrides,
            )
        }

        val controls = OperatorInspectorModel.controlSpecsFor(schema, node.modeId)
        for (control in controls) {
            InspectorControl(
                node = node,
                schema = schema,
                control = control,
                playheadUsProvider = playheadUsProvider,
                onSelectNode = onSelectNode,
                onSplineAction = onSplineAction,
                onPreviewOverrides = onPreviewOverrides,
                onCommitChannels = onCommitChannels,
                onToggleKeyframe = onToggleKeyframe,
                onColorPickRequest = onColorPickRequest,
                onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
                onCancelPreviewOverrides = onCancelPreviewOverrides,
            )
        }
    }
}

@Composable
internal fun VecComponentSlider(
    nodeId: String,
    tagKey: String,
    label: String,
    value: Float,
    unit: UnitType?,
    overrideKey: String = tagKey,
    defaultValue: Float = 0f,
    onPreviewOverrides: (Map<OverrideKey, Float>) -> Unit,
    onCommitChannels: (String, Map<String, ParamChannel>) -> Unit,
    channelsFor: (Float) -> Map<String, ParamChannel>,
    onCancel: () -> Unit = {},
    onTextInputOrModalActiveChange: (Boolean) -> Unit,
) {
    // Euler angles span the full -180..180 range; other vectors keep the local +/-1 window.
    val eulerRange = eulerSliderRange(value, unit, defaultValue)
    val rangeMin = eulerRange.start
    val rangeMax = eulerRange.endInclusive
    com.kinetix3d.ui.inspector.VecComponentSlider(
        pointerKey = nodeId to tagKey,
        tagKey = tagKey,
        label = label,
        value = value,
        min = rangeMin,
        max = rangeMax,
        unit = unit,
        defaultValue = defaultValue,
        onPreview = { v -> onPreviewOverrides(mapOf(OverrideKey(nodeId, overrideKey) to v)) },
        onCommit = { v -> onCommitChannels(nodeId, channelsFor(v)) },
        onReset = { onCommitChannels(nodeId, channelsFor(defaultValue)) },
        onCancel = onCancel,
        onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
    )
}

internal fun specByKey(
    schema: KinetixOperatorSchema,
    key: String,
): ParamSpec? = schema.params.firstOrNull { it.key == key }

internal fun readColor(
    node: GraphNode,
    control: InspectorControlSpec.ColorSwatchControl,
): Color4f =
    Color4f(
        node.params["${control.key}.r"]?.value ?: control.defaultR,
        node.params["${control.key}.g"]?.value ?: control.defaultG,
        node.params["${control.key}.b"]?.value ?: control.defaultB,
        node.params["${control.key}.a"]?.value ?: control.defaultA,
    )

@Composable
internal fun keyframeTint(
    node: GraphNode,
    key: String,
    playheadUsProvider: () -> Long,
): Int {
    val provider = rememberUpdatedState(playheadUsProvider)
    val playhead = provider.value()
    val curve = node.params[key]?.curve
    if (curve == null || curve.isEmpty) return KEYFRAME_TINT_NONE
    val near = curve.keyframes.any { abs(it.timeUs - playhead) <= 16_667L }
    return if (near) KEYFRAME_TINT_CYAN else KEYFRAME_TINT_AMBER
}

/** Binds the shared ColorWheelsSection to ColorSuite's lift/gamma/gain channels. */
@Composable
private fun ColorSuiteWheels(
    node: GraphNode,
    onPreviewOverrides: (Map<OverrideKey, Float>) -> Unit,
    onCommitChannels: (String, Map<String, ParamChannel>) -> Unit,
    onCancelPreviewOverrides: () -> Unit = {},
) {
    com.kinetix3d.ui.inspector.ColorWheelsSection(
        nodeId = node.nodeId,
        wheels = colorWheelSpecsFor(node),
        onPreview = { wheelKey, rgb ->
            onPreviewOverrides(
                OperatorInspectorModel.colorOverrideValues(node.nodeId, wheelKey, rgb.r, rgb.g, rgb.b, rgb.a),
            )
        },
        onCommit = { wheelKey, rgb ->
            onCommitChannels(node.nodeId, OperatorInspectorModel.colorChannels(wheelKey, rgb.r, rgb.g, rgb.b, rgb.a))
        },
        onCancel = onCancelPreviewOverrides,
    )
}

private fun colorWheelSpecsFor(node: GraphNode): List<com.kinetix3d.ui.inspector.ColorWheelSpec> =
    listOf(
        com.kinetix3d.ui.inspector.ColorWheelDefaults.lift,
        com.kinetix3d.ui.inspector.ColorWheelDefaults.gamma,
        com.kinetix3d.ui.inspector.ColorWheelDefaults.gain,
    ).map { spec ->
        spec.copy(
            value =
                com.kinetix3d.ui.inspector.ColorWheelRgb(
                    r = node.params["${spec.key}.r"]?.value ?: spec.default.r,
                    g = node.params["${spec.key}.g"]?.value ?: spec.default.g,
                    b = node.params["${spec.key}.b"]?.value ?: spec.default.b,
                    a = node.params["${spec.key}.a"]?.value ?: 1f,
                ),
        )
    }

/** Explicit slider window: full -180..180 for Euler degrees, local +/-1 around value and default otherwise. */
internal fun eulerSliderRange(
    value: Float,
    unit: UnitType?,
    defaultValue: Float = value,
): ClosedFloatingPointRange<Float> =
    if (unit == UnitType.DEGREES) {
        -180f..180f
    } else {
        (minOf(defaultValue, value) - 1f)..(maxOf(defaultValue, value) + 1f)
    }

/**
 * Leaf keyframe diamond: isolates the playhead read (and its recomposition) to a
 * single button so playback ticks never recompose the whole inspector panel.
 */
@Composable
internal fun KeyframeDiamondButton(
    node: GraphNode,
    paramKey: String,
    label: String,
    playheadUsProvider: () -> Long,
    onToggleKeyframe: () -> Unit,
    enabled: Boolean = true,
) {
    val colors = LocalKinetixColors.current
    val tint =
        if (node.params[paramKey]?.curve?.isEmpty == false) {
            when (keyframeTint(node, paramKey, playheadUsProvider)) {
                KEYFRAME_TINT_CYAN -> colors.accentPrimary
                KEYFRAME_TINT_AMBER -> colors.semanticWarn
                else -> colors.inkSecondary
            }
        } else {
            colors.inkSecondary
        }
    ObsidianIconButton(
        icon = StudioIcons.KeyframeDiamond,
        contentDescription = "Toggle keyframe for $label",
        onClick = onToggleKeyframe,
        minTouchTarget = 44.dp,
        enabled = enabled,
        tint = tint,
    )
}
