/*
 * Kinetix3D Studio — :ui-studio
 * + Add FX browser sheet: instant search, horizontally scrollable category
 * pills, operator cards with mode badges and an inline "Edit Parameters"
 * affordance. Single tap inserts (1-Undo + 1-Persist in the caller),
 * dismisses the sheet and expands the new FX stack card; track-lock guarded.
 */

package com.kinetix3d.ui.inspector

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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.StudioBottomSheet
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioTouchTarget
import java.util.Locale

/** One insertable operator row rendered by [AddFxBrowserSheetHost]. */
internal data class AddFxOperatorItem(
    val id: String,
    val displayName: String,
    val category: String,
    val modeBadge: String? = null,
    val summary: String = "",
)

/** Canonical Add FX category pills (All first). */
internal val AddFxCategoryLabels = listOf("All", "Color", "Blur", "Shader", "3D", "Particle", "Mask", "Text")

/** Pure search + category filter used by [AddFxBrowserSheetHost]. */
internal fun filterAddFxItems(
    items: List<AddFxOperatorItem>,
    query: String,
    category: String,
): List<AddFxOperatorItem> {
    val normalizedQuery = query.trim().lowercase(Locale.US)
    return items.filter { item ->
        val categoryMatches = category == "All" || item.category.equals(category, ignoreCase = true)
        val queryMatches =
            normalizedQuery.isEmpty() ||
                item.displayName.lowercase(Locale.US).contains(normalizedQuery) ||
                item.id.lowercase(Locale.US).contains(normalizedQuery) ||
                item.summary.lowercase(Locale.US).contains(normalizedQuery) ||
                item.modeBadge?.lowercase(Locale.US)?.contains(normalizedQuery) == true
        categoryMatches && queryMatches
    }
}

/**
 * 55–60% + Add FX browser sheet.
 *
 * @param items operator rows supplied by the caller (already mapped from the catalog).
 * @param onInsertOperator single-tap insert; the caller owns the 1-Undo + 1-Persist
 *   commit, the `fx_stack_card_${node.nodeId}` expansion and the sheet state.
 */
@Composable
internal fun AddFxBrowserSheetHost(
    visible: Boolean,
    onDismiss: () -> Unit,
    items: List<AddFxOperatorItem>,
    onInsertOperator: (AddFxOperatorItem) -> Unit,
    modifier: Modifier = Modifier,
    isLocked: Boolean = false,
    onLockedAttempt: () -> Unit = {},
    onTextInputOrModalActiveChange: (Boolean) -> Unit = {},
) {
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf(AddFxCategoryLabels.first()) }
    var searchFocused by remember { mutableStateOf(false) }
    val activeChangeState by rememberUpdatedState(onTextInputOrModalActiveChange)
    val insertState by rememberUpdatedState(onInsertOperator)
    val lockedAttemptState by rememberUpdatedState(onLockedAttempt)
    val dismissState by rememberUpdatedState(onDismiss)
    val filtered = remember(items, query, category) { filterAddFxItems(items, query, category) }

    LaunchedEffect(visible, searchFocused) {
        activeChangeState(visible || searchFocused)
    }
    DisposableEffect(Unit) {
        onDispose { activeChangeState(false) }
    }

    StudioBottomSheet(
        show = visible,
        onDismiss = onDismiss,
        title = "Add FX",
        maxHeightFraction = 0.58f,
    ) {
        AddFxBrowserSheetBody(
            filtered = filtered,
            query = query,
            onQueryChange = { query = it },
            onFocusChange = { searchFocused = it },
            category = category,
            onCategorySelected = { category = it },
            isLocked = isLocked,
            onActivate = { item ->
                if (isLocked) {
                    lockedAttemptState()
                } else {
                    insertState(item)
                    dismissState()
                }
            },
            // ColumnScope weight lives ONLY here (never on the inner Column inside BoxWithConstraints).
            modifier = modifier.fillMaxWidth().weight(1f, fill = false),
        )
    }
}

/**
 * TASK-025 §3.2: sheet body extracted from [AddFxBrowserSheetHost] so tests can mount it directly
 * inside a bounded Box (no Dialog window escape). [modifier] is applied to [BoxWithConstraints];
 * when the bounded height is compact (< 220.dp, e.g. phone landscape + IME) the inner Column
 * scrolls and the operator list gets a fixed bounded height instead of collapsing to 0.dp.
 */
@Composable
internal fun AddFxBrowserSheetBody(
    filtered: List<AddFxOperatorItem>,
    query: String,
    onQueryChange: (String) -> Unit,
    onFocusChange: (Boolean) -> Unit,
    category: String,
    onCategorySelected: (String) -> Unit,
    isLocked: Boolean,
    onActivate: (AddFxOperatorItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier) {
        // Infinity (outer scroll) keeps the historical non-nested layout; only a real bound is compact.
        val compactHeight = maxHeight != Dp.Infinity && maxHeight < 220.dp
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .semantics {
                        testTagsAsResourceId = true
                        if (isLocked) stateDescription = "Locked"
                    }.testTag("add_fx_browser_sheet")
                    .then(if (compactHeight) Modifier.verticalScroll(rememberScrollState()) else Modifier),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AddFxSearchField(
                query = query,
                onQueryChange = onQueryChange,
                onFocusChange = onFocusChange,
            )
            AddFxCategoryPills(
                selectedCategory = category,
                onCategorySelected = onCategorySelected,
            )
            if (isLocked) {
                InspectorLockedTrackBanner()
            }
            LazyColumn(
                modifier =
                    if (compactHeight) {
                        // Bounded height keeps LazyColumn legal inside the outer verticalScroll.
                        Modifier.fillMaxWidth().height(140.dp)
                    } else {
                        Modifier.fillMaxWidth().weight(1f)
                    },
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(filtered, key = { it.id }) { item ->
                    AddFxOperatorCard(item = item, onActivate = { onActivate(item) })
                }
                if (filtered.isEmpty()) {
                    item {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp, horizontal = 4.dp),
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
                                        "No effects in this category"
                                    } else {
                                        "No effects match \"$query\""
                                    },
                                color = LocalKinetixColors.current.inkMuted,
                                fontSize = 12.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier =
                                    Modifier
                                        .testTag("add_fx_empty_state")
                                        .semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AddFxSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onFocusChange: (Boolean) -> Unit,
) {
    val colors = LocalKinetixColors.current
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = studioTouchTarget(44.dp))
                .background(colors.surfaceChrome, RoundedCornerShape(StudioShapeTokens.radiusMd))
                .testTag("add_fx_search_container")
                .padding(horizontal = 10.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = StudioIcons.Search,
                contentDescription = null,
                tint = colors.inkSecondary,
                modifier = Modifier.size(18.dp),
            )
            Box(modifier = Modifier.width(8.dp))
            Box(modifier = Modifier.weight(1f).padding(vertical = 8.dp)) {
                if (query.isEmpty()) {
                    Text(
                        text = "Search effects",
                        color = colors.inkMuted,
                        fontSize = 13.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = TextStyle(color = colors.inkPrimary, fontSize = 13.sp),
                    cursorBrush = SolidColor(colors.accentPrimary),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("add_fx_search_field")
                            .semantics { contentDescription = "Search effects" }
                            .onFocusChanged { onFocusChange(it.isFocused) },
                )
            }
            if (query.isNotEmpty()) {
                Box(
                    modifier =
                        Modifier
                            .size(studioTouchTarget(36.dp))
                            .clickable(role = Role.Button) { onQueryChange("") }
                            .semantics { contentDescription = "Clear search" }
                            .testTag("add_fx_search_clear"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = StudioIcons.Close,
                        contentDescription = null,
                        tint = colors.inkSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AddFxCategoryPills(
    selectedCategory: String,
    onCategorySelected: (String) -> Unit,
) {
    val colors = LocalKinetixColors.current
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AddFxCategoryLabels.forEach { label ->
            val isSelected = label == selectedCategory
            Box(
                modifier =
                    Modifier
                        .defaultMinSize(
                            minWidth = studioTouchTarget(44.dp),
                            minHeight = studioTouchTarget(44.dp),
                        )
                        .clickable(role = Role.Tab) { onCategorySelected(label) }
                        .semantics {
                            selected = isSelected
                            contentDescription = "$label effects"
                        }.testTag("add_fx_category_${label.lowercase(Locale.US)}"),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier =
                        Modifier
                            .heightIn(min = 28.dp)
                            .background(
                                if (isSelected) colors.accentSoft else colors.surfaceControl,
                                RoundedCornerShape(StudioShapeTokens.radiusPill),
                            ).padding(horizontal = 10.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        color = if (isSelected) colors.accentPrimary else colors.inkSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun AddFxOperatorCard(
    item: AddFxOperatorItem,
    onActivate: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = studioTouchTarget(44.dp))
                .background(colors.surfaceControl, RoundedCornerShape(StudioShapeTokens.radiusMd))
                .clickable(role = Role.Button, onClick = onActivate)
                .padding(horizontal = 10.dp, vertical = 8.dp)
                .testTag("add_fx_item_${item.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = item.displayName,
                    color = colors.inkPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                item.modeBadge?.let { badge -> ObsidianPillBadge(text = badge) }
            }
            if (item.summary.isNotBlank()) {
                Text(
                    text = item.summary,
                    color = colors.inkSecondary,
                    fontSize = 10.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val fontScale = LocalDensity.current.fontScale
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            modifier = if (fontScale > 1.5f) Modifier.widthIn(max = 120.dp) else Modifier,
        ) {
            Text(
                text = "Edit Parameters",
                color = colors.accentPrimary,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = if (fontScale > 1.5f) Modifier.weight(1f, fill = false) else Modifier,
            )
            Icon(
                imageVector = StudioIcons.ArrowRight,
                contentDescription = null,
                tint = colors.accentPrimary,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}
