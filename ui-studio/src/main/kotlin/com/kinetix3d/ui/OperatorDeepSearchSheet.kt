/*
 * Kinetix3D Studio — :ui-studio
 * Obsidian NLE **OperatorDeepSearchSheet**: dark instant prefix/fuzzy operator
 * search powered directly by 5A's [OperatorSearchIndex].
 *
 * - Instant search field with Modifier.onFocusChanged wired to
 *   onTextInputOrModalActiveChange: (Boolean) -> Unit — emits true while the
 *   sheet / field is active, false on dismiss / dispose (ready for 5D's
 *   hasModalDialog & isTextInputFocused guard).
 * - Horizontally scrollable category filter bar (ObsidianSegmentedBar).
 * - Mode-aware result rows: operator name + matched-mode ObsidianPillBadge
 *   (e.g. "Blur" + "Bokeh DoF"); 1-tap onInsertOperator(schemaId, modeId?).
 * - StudioBottomSheet or side-panel hostable; zero Android Activity coupling.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.model.OperatorCategory
import com.kinetix3d.model.OperatorSearchHit
import com.kinetix3d.model.OperatorSearchIndex
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioBottomSheet
import com.kinetix3d.ui.theme.StudioCard
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens

/** Category filter; null = All. */
data class OperatorCategoryFilter(
    val label: String,
    val category: OperatorCategory?,
)

/** All + every [OperatorCategory]. */
fun operatorCategoryFilters(): List<OperatorCategoryFilter> =
    buildList {
        add(OperatorCategoryFilter("All", null))
        OperatorCategory.values().forEach {
            add(
                OperatorCategoryFilter(
                    it.name.lowercase().replaceFirstChar { c ->
                        c.uppercase()
                    },
                    it,
                ),
            )
        }
    }

/** Search + optional category filter; pure. */
fun searchOperators(
    searchIndex: OperatorSearchIndex,
    query: String,
    category: OperatorCategory?,
): List<OperatorSearchHit> {
    val hits = searchIndex.search(query)
    return if (category == null) hits else hits.filter { it.schema.category == category }
}

/** Matched-mode label for [hit]; null if operator-level match. */
fun matchedModeLabel(hit: OperatorSearchHit): String? {
    val modeId = hit.matchedModeId ?: return null
    return hit.schema.modes
        .firstOrNull { it.modeId == modeId }
        ?.label ?: modeId
}

/**
 * Obsidian operator deep-search sheet.
 *
 * @param searchIndex 5A [OperatorSearchIndex]
 * @param onInsertOperator (schemaId, modeId?) 1-tap
 * @param onDismiss dismiss; always emits onTextInputOrModalActiveChange(false)
 * @param onTextInputOrModalActiveChange true while sheet/field active, false on dismiss/dispose
 * @param visible StudioBottomSheet show flag; side-panel hosts can pass true
 * @param sheetHosted wrap in StudioBottomSheet; false = raw panel content
 */
@Composable
fun OperatorDeepSearchSheet(
    searchIndex: OperatorSearchIndex,
    onInsertOperator: (schemaId: String, modeId: String?) -> Unit,
    onDismiss: () -> Unit,
    onTextInputOrModalActiveChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
    sheetHosted: Boolean = true,
    title: String = "Add Operator",
) {
    val activeChangeState = rememberUpdatedState(onTextInputOrModalActiveChange)
    var query by rememberSaveable { mutableStateOf("") }
    var fieldFocused by remember { mutableStateOf(false) }
    var categoryFilter by rememberSaveable { mutableStateOf<OperatorCategory?>(null) }
    // TASK-049 §4.1: reopening after dismiss starts clean; an initial visible = true mount keeps state.
    var prevVisible by remember { mutableStateOf(visible) }

    fun emitActive() {
        activeChangeState.value(visible || fieldFocused)
    }

    // true while sheet active
    LaunchedEffect(visible) {
        if (visible && !prevVisible) {
            query = ""
            categoryFilter = null
        }
        prevVisible = visible
        activeChangeState.value(visible || fieldFocused)
    }
    // false on dispose
    DisposableEffect(Unit) {
        onDispose { activeChangeState.value(false) }
    }

    fun dismiss() {
        query = ""
        categoryFilter = null
        activeChangeState.value(false)
        onDismiss()
    }

    val filters = remember { operatorCategoryFilters() }
    val selectedCategoryIndex = filters.indexOfFirst { it.category == categoryFilter }.coerceAtLeast(0)
    val results = remember(query, categoryFilter, searchIndex) { searchOperators(searchIndex, query, categoryFilter) }

    val content: @Composable () -> Unit = {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val compactHeight = maxHeight < 220.dp
            val maxResultsHeight =
                minOf(300.dp, (LocalConfiguration.current.screenHeightDp * 0.38f).dp)
            val header: @Composable () -> Unit = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // instant prefix/fuzzy search field + onFocusChanged
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .background(
                                    LocalKinetixColors.current.surfaceChrome,
                                    RoundedCornerShape(StudioShapeTokens.radiusMd),
                                ).padding(horizontal = 10.dp, vertical = 8.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = StudioIcons.Search,
                                contentDescription = null,
                                tint = LocalKinetixColors.current.inkSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Box(modifier = Modifier.weight(1f)) {
                                if (query.isEmpty()) {
                                    Text(
                                        "Search operators…",
                                        color = LocalKinetixColors.current.inkMuted,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                BasicTextField(
                                    value = query,
                                    onValueChange = { query = it },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                    keyboardActions =
                                        KeyboardActions(
                                            onSearch = {
                                                results.firstOrNull()?.let {
                                                    onInsertOperator(
                                                        it.schema.id,
                                                        it.matchedModeId,
                                                    )
                                                }
                                            },
                                        ),
                                    textStyle =
                                        TextStyle(
                                            color = LocalKinetixColors.current.inkPrimary,
                                            fontSize = 13.sp,
                                        ),
                                    cursorBrush = SolidColor(LocalKinetixColors.current.accentPrimary),
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .semantics { contentDescription = "Operator search field" }
                                            .onFocusChanged { focus ->
                                                fieldFocused = focus.isFocused
                                                emitActive()
                                            },
                                )
                            }
                            if (query.isNotEmpty()) {
                                ObsidianIconButton(
                                    icon = StudioIcons.Close,
                                    contentDescription = "Clear operator search",
                                    minTouchTarget = 48.dp,
                                    onClick = { query = "" },
                                )
                            }
                        }
                    }

                    // horizontally scrollable category filter bar
                    ObsidianSegmentedBar(
                        items = filters.map { it.label },
                        selectedIndex = selectedCategoryIndex,
                        onSelect = { index -> categoryFilter = filters[index].category },
                        modifier = Modifier.fillMaxWidth(),
                        minTouchTarget = 48.dp,
                    )
                    // TASK-049 §4.1: TalkBack announces filtered result counts.
                    Text(
                        text = if (results.size == 1) "1 operator" else "${results.size} operators",
                        color = LocalKinetixColors.current.inkSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
            // mode-aware results, capped to the compact sheet body budget
            val resultsList: @Composable (Modifier) -> Unit = { listModifier ->
                LazyColumn(
                    modifier = listModifier,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(results, key = { it.schema.id + ":" + (it.matchedModeId ?: "") }) { hit ->
                        OperatorResultRow(
                            hit = hit,
                            onInsert = { onInsertOperator(hit.schema.id, hit.matchedModeId) },
                        )
                    }
                    if (results.isEmpty()) {
                        item {
                            Column(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 16.dp, horizontal = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = StudioIcons.Search,
                                    contentDescription = null,
                                    tint = LocalKinetixColors.current.inkMuted,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text =
                                        if (query.isBlank()) {
                                            "Search effects, color, audio and 3D operators"
                                        } else {
                                            "No operators match \"$query\""
                                        },
                                    color = LocalKinetixColors.current.inkMuted,
                                    fontSize = 12.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
            // Compact heights get one outer scroll plus a bounded results list so neither
            // the header nor the results collapse; taller hosts keep a single LazyColumn.
            if (compactHeight) {
                Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    header()
                    resultsList(Modifier.fillMaxWidth().height(140.dp))
                }
            } else {
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    header()
                    resultsList(
                        Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = maxResultsHeight),
                    )
                }
            }
        }
    }

    if (sheetHosted) {
        StudioBottomSheet(
            show = visible,
            onDismiss = ::dismiss,
            title = title,
            maxHeightFraction = if (LocalConfiguration.current.screenHeightDp < 480) 0.75f else 0.55f,
        ) {
            Box(modifier = modifier) { content() }
        }
    } else {
        if (!visible) return
        Column(
            modifier =
                modifier
                    .fillMaxWidth()
                    .then(if (!sheetHosted) Modifier.imePadding() else Modifier)
                    .background(LocalKinetixColors.current.surfaceChrome)
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, color = LocalKinetixColors.current.inkPrimary, fontWeight = FontWeight.SemiBold)
            content()
            Spacer(Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OperatorResultRow(
    hit: OperatorSearchHit,
    onInsert: () -> Unit,
) {
    val modeLabel = matchedModeLabel(hit)
    StudioCard(
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .semantics(mergeDescendants = true) {}
                .clickable(role = Role.Button, onClickLabel = "Insert ${hit.schema.displayName}", onClick = onInsert),
    ) {
        // TASK-049 §4.1: FlowRow lets the mode badge wrap under the title at narrow widths
        // and large font scales instead of crushing displayName.
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.widthIn(min = 120.dp)) {
                Text(
                    text = hit.schema.displayName,
                    color = LocalKinetixColors.current.inkPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = hit.schema.category.name,
                    color = LocalKinetixColors.current.inkSecondary,
                    fontSize = 10.sp,
                    maxLines = 1,
                )
            }
            if (modeLabel != null) {
                // matched mode badge (e.g. Blur -> Bokeh DoF)
                ObsidianPillBadge(text = modeLabel, statusColor = LocalKinetixColors.current.accentPrimary)
            }
        }
    }
}
