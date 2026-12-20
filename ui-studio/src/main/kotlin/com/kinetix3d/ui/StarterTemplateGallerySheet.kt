/*
 * Kinetix3D Studio — :ui-studio
 * Zero-permission cold-start starter template gallery (TASK-007H).
 *
 * TASK-007I-E §1: zero-recomposition leaf hosted directly in
 * KinetixStudioApp's root Box (NOT inside StudioDialogHost). The caller
 * passes `visibleState = holder.showStarterTemplatesState` (the
 * State<Boolean> itself, never `.value`), so toggling visibility never
 * recomposes StudioDialogHost or KinetixStudioApp. Visibility is read
 * only for the animateFloatAsState target / BackHandler enablement in
 * this leaf scope, inside placement-phase layout / draw-phase
 * graphicsLayer blocks, and by the one intentional exception below.
 * TASK-040 WS-2: the outer Box carries the sole intentional
 * visibility-conditional modifier,
 * `.then(if (!visibleState.value) Modifier.clearAndSetSemantics {} else Modifier)`,
 * which excludes the entire hidden subtree from accessibility services
 * (TalkBack) the moment the sheet is dismissed — including during the
 * 350 ms exit tween while progressState.value > 0f — and fully restores
 * it when visibleState.value == true. It draws nothing, so Roborazzi
 * pixels are unchanged. No other modifier is attached conditionally.
 * The outer Box sits at a constant zIndex(30f); when hidden it is
 * placement-phase parked at y = 100_000 (offscreen, zero hit-testing,
 * zero modifier-node teardown/recreation) with alpha = progress.
 * The 6 template cards live in a stateless
 * [StarterTemplateCardsContent] invoked through a remembered lambda,
 * so they compose once at startup and never recompose on open/close;
 * the scrim click and every Use Template button guard on
 * `visibleState.value` inside their callbacks. Reads zero playhead
 * state, so KinetixRecomp == 0.
 *
 * TASK-008A §0.5 DisplayList startup pre-warm: a non-delegated
 * `warmedState` flips to true after 2 idle frames at app launch. While
 * unwarmed (and hidden with zero progress) the sheet is placed at
 * (0, 0) with alpha 0.001f so RenderThread/Skia records and uploads all
 * 6 card display lists + glyph atlases at launch, NEVER during t1;
 * the pre-warm is non-interactive (the sheet pointer loop consumes
 * only while visible). After warming it parks at y = 100_000 with
 * alpha = progressState.value (0f) exactly as before.
 */

package com.kinetix3d.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.kinetix3d.model.StarterTemplate
import com.kinetix3d.model.StarterTemplateCatalog
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioCard
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens

@Composable
fun StarterTemplateGallerySheet(
    visibleState: State<Boolean>,
    templates: List<StarterTemplate> = StarterTemplateCatalog.ALL,
    onSelectTemplate: (StarterTemplate) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val progressState =
        animateFloatAsState(
            targetValue = if (visibleState.value) 1f else 0f,
            animationSpec = tween(durationMillis = 350),
            label = "starterSheet",
        )
    // TASK-008A §0.5: 2-frame idle startup pre-warm (never read in the
    // composition body; reads live only in the layout/graphicsLayer
    // phases below), so the first on-screen draw at t1 has every card
    // display list + glyph atlas already hot in RenderThread.
    // TASK-040 WS-2: the outer Box also carries the sole intentional
    // visibility-conditional modifier, .then(if (!visibleState.value)
    // Modifier.clearAndSetSemantics {} else Modifier), which excludes the
    // hidden subtree from accessibility services immediately on dismiss
    // (including during the 350 ms exit tween while progressState.value >
    // 0f) and restores it when visible. cardsContent stays remembered, so
    // the leaf cards still never recompose on open/close.
    val warmedState = remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withFrameNanos {}
        withFrameNanos {}
        warmedState.value = true
    }
    BackHandler(enabled = visibleState.value) { onDismiss() }

    // Guarded, identity-stable callbacks: the cards never see a visibility
    // parameter, so open/close cannot recompose them (guard reads live
    // state at click time, when the sheet is offscreen/hidden = no-op).
    val guardedOnSelect: (StarterTemplate) -> Unit =
        remember(onSelectTemplate, visibleState) {
            { template: StarterTemplate ->
                if (visibleState.value) {
                    onSelectTemplate(template)
                }
            }
        }
    // TASK-049 §4.3: aspect-ratio filter (index 0 = All keeps every existing test invariant).
    var selectedAspectIndex by rememberSaveable { mutableIntStateOf(0) }
    val aspectFilters = listOf("All", "9:16", "16:9", "1:1")
    val filteredTemplates =
        remember(templates, selectedAspectIndex) {
            if (selectedAspectIndex == 0) {
                templates
            } else {
                val aspect = aspectFilters[selectedAspectIndex]
                templates.filter { it.aspectLabel == aspect }
            }
        }
    val isWideLayout = LocalConfiguration.current.screenWidthDp >= 600
    // Remembered content lambda: same instance on every leaf recomposition,
    // so the pre-composed cards are invoked from the existing slot and
    // never recompose on open/close.
    val cardsContent: @Composable () -> Unit =
        remember(filteredTemplates, isWideLayout, guardedOnSelect) {
            { StarterTemplateCardsContent(filteredTemplates, isWideLayout, guardedOnSelect) }
        }

    val screenHeightDp = LocalConfiguration.current.screenHeightDp
    val bodyFraction = if (screenHeightDp < 480) 0.62f else 0.45f
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .zIndex(30f)
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width, placeable.height) {
                        placeable.placeRelative(
                            0,
                            if (visibleState.value || progressState.value > 0f || !warmedState.value) 0 else 100_000,
                        )
                    }
                }.graphicsLayer {
                    alpha =
                        if (!warmedState.value && !visibleState.value && progressState.value == 0f) {
                            0.001f
                        } else {
                            progressState.value
                        }
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                }
                // TASK-040 WS-2: the sole intentional visibility-conditional
                // modifier on the outer Box. clearAndSetSemantics {} drops the
                // whole subtree from the semantics tree the instant the sheet
                // is dismissed (even mid exit tween) and restores it when
                // visible; it has no visual effect.
                .then(if (!visibleState.value) Modifier.clearAndSetSemantics {} else Modifier),
    ) {
        // Constant scrim: always attached (no conditional clickable node);
        // hidden state is unreachable via the offscreen placement above,
        // and the guard makes any stray click a no-op.
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.62f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        if (visibleState.value) {
                            onDismiss()
                        }
                    },
        )
        Column(
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .then(if (isWideLayout) Modifier.widthIn(max = 640.dp).fillMaxWidth() else Modifier.fillMaxWidth())
                    .testTag("sheet_starter_templates")
                    .heightIn(max = (screenHeightDp * if (screenHeightDp < 480) 0.75f else 0.55f).dp)
                    .graphicsLayer { translationY = (1f - progressState.value) * 96.dp.toPx() }
                    .background(
                        LocalKinetixColors.current.surfaceChrome,
                        RoundedCornerShape(
                            topStart = StudioShapeTokens.radiusLg,
                            topEnd = StudioShapeTokens.radiusLg,
                        ),
                    ).navigationBarsPadding()
                    // Constant pointer consumption (no visibility-conditional
                    // modifier node): children (scroll, Use Template buttons)
                    // handle events first in the Main pass, then this loop
                    // consumes whatever reaches the Final pass so touches
                    // inside the open sheet never bleed through. While the
                    // sheet is hidden (incl. the 2-frame 0.001f startup
                    // pre-warm) NOTHING is consumed: the pre-warm is
                    // completely invisible and non-interactive.
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Final)
                                if (visibleState.value) {
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        }
                    }.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(top = 10.dp, bottom = 6.dp)
                        .width(36.dp)
                        .height(4.dp)
                        .background(
                            LocalKinetixColors.current.inkMuted,
                            RoundedCornerShape(StudioShapeTokens.radiusPill),
                        ),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Starter Templates",
                    color = LocalKinetixColors.current.inkPrimary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                ObsidianIconButton(
                    icon = StudioIcons.Close,
                    contentDescription = "Close starter templates",
                    onClick = { if (visibleState.value) onDismiss() },
                    minTouchTarget = 48.dp,
                )
            }
            ObsidianSegmentedBar(
                items = aspectFilters,
                selectedIndex = selectedAspectIndex,
                onSelect = { selectedAspectIndex = it },
                modifier = Modifier.fillMaxWidth(),
                minTouchTarget = 48.dp,
            )
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = minOf(360.dp, (screenHeightDp * bodyFraction).dp))
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                cardsContent()
            }
        }
    }
}

/**
 * Source-compatible Boolean overload: wraps the plain value in an updated
 * State so existing callers keep working. Reads [visible] only inside the
 * updated-state holder, never in the leaf cards.
 */
@Composable
fun StarterTemplateGallerySheet(
    visible: Boolean,
    templates: List<StarterTemplate> = StarterTemplateCatalog.ALL,
    onSelectTemplate: (StarterTemplate) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visibleState = rememberUpdatedState(visible)
    StarterTemplateGallerySheet(
        visibleState = visibleState,
        templates = templates,
        onSelectTemplate = onSelectTemplate,
        onDismiss = onDismiss,
        modifier = modifier,
    )
}

/**
 * Stateless pre-composed template cards (never a LazyColumn). Has zero
 * visibility parameter: it composes once at startup and is never
 * recomposed on open/close. [onSelect] is the guarded callback from the
 * sheet, which no-ops while hidden.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StarterTemplateCardsContent(
    templates: List<StarterTemplate>,
    isWideLayout: Boolean,
    onSelect: (StarterTemplate) -> Unit,
) {
    Text(
        text = "No permissions needed — pick a look and make it yours.",
        color = LocalKinetixColors.current.inkSecondary,
        fontSize = 12.sp,
    )
    // TASK-049 §4.3: 2-column card grid on wide screens (odd count keeps a spacer).
    if (isWideLayout) {
        templates.chunked(2).forEach { pair ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                pair.forEach { template ->
                    Box(modifier = Modifier.weight(1f)) { StarterTemplateCard(template, onSelect) }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    } else {
        templates.forEach { template -> StarterTemplateCard(template, onSelect) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StarterTemplateCard(
    template: StarterTemplate,
    onSelect: (StarterTemplate) -> Unit,
) {
    StudioCard(modifier = Modifier.fillMaxWidth()) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            ObsidianPillBadge(text = template.aspectLabel)
            ObsidianPillBadge(text = template.category)
            Text(
                text = starterTemplateDurationLabel(template.durationUs),
                color = LocalKinetixColors.current.inkSecondary,
                fontSize = 11.sp,
            )
        }
        Text(
            text = template.name,
            color = LocalKinetixColors.current.inkPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = template.description,
            color = LocalKinetixColors.current.inkSecondary,
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                    .background(LocalKinetixColors.current.accentPrimary)
                    .clickable(role = Role.Button) { onSelect(template) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Use Template",
                color = LocalKinetixColors.current.onAccent,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun starterTemplateDurationLabel(durationUs: Long): String {
    val seconds = durationUs / 1_000_000L
    val remainder = durationUs % 1_000_000L
    return if (remainder == 0L) "${seconds}s" else "$seconds.${remainder / 100_000L}s"
}
