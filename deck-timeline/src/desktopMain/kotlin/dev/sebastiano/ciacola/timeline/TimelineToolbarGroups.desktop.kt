@file:OptIn(ExperimentalFoundationApi::class)

package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.Modifier
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.rememberRovingFocusState
import dev.sebastiano.ciacola.ui.rovingFocusGroup
import dev.sebastiano.ciacola.ui.rovingFocusItem
import org.jetbrains.jewel.ui.theme.outlinedSplitButtonStyle
import org.jetbrains.jewel.ui.component.styling.SplitButtonStyle
import org.jetbrains.jewel.ui.component.styling.ButtonStyle
import org.jetbrains.jewel.ui.component.styling.ButtonMetrics
import org.jetbrains.jewel.foundation.theme.JewelTheme
import androidx.compose.ui.unit.DpSize
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.rememberInspectorRowSegmentedStyle
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltip
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltipContent
import dev.sebastiano.ciacola.ui.shortcut.keepsPlayheadArrows
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.OutlinedSplitButton
import org.jetbrains.jewel.ui.component.SegmentedControl
import org.jetbrains.jewel.ui.component.SegmentedControlButtonData
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.ToggleableIconActionButton
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/*
 * The timeline toolbar's three groups (#156). Each group uses the Jewel idiom for what it does, so a
 * toggle, a choice and a command never look alike:
 * - playback toggles are icon buttons that stay pressed while on;
 * - the track scope is a segmented control with two self-describing options;
 * - Fit is a split button: the button fits the current scope, the menu fits the slide or the deck.
 * A vertical divider separates the groups.
 */

/** The names the toolbar uses for its two playback toggles, as tooltips, menu items and accessible names. */
internal object TimelineToolbarLabels {
    const val KeepOnSlide = "Keep playback on this slide"
    const val KeepOnSlideDetail = "Play, scrub and step stop at this slide's first and last build steps"
    const val PreviewLoops = "Preview ambient loops on stage"
    const val PreviewLoopsDetail = "Ambient loops play live on the stage while you edit"
    const val ThisSlide = "This Slide"
    const val AllSlides = "All Slides"
    const val Fit = "Fit"
    const val FitSlide = "Fit Slide"
    const val FitDeck = "Fit Deck"
}

/** A vertical divider between two toolbar groups. */
@Composable
internal fun TimelineToolbarGroupDivider() {
    Divider(Orientation.Vertical, Modifier.height(16.dp).padding(horizontal = 2.dp))
}

/**
 * The playback group: Keep playback on this slide, and Preview ambient loops. The pair is one Tab
 * stop: the arrow keys, `Home` and `End` move between the two toggles, and `Enter` or `Space` flips
 * the highlighted one.
 */
@Composable
internal fun TimelinePlaybackToggles(controller: DocumentTimelineController) {
    val roving = rememberRovingFocusState()
    val ring = rememberAccessibleFocusRingColor()
    val labels = listOf(TimelineToolbarLabels.KeepOnSlide, TimelineToolbarLabels.PreviewLoops)
    fun flip(index: Int) {
        roving.current = index
        if (index == 0) controller.playCurrentSlideOnly = !controller.playCurrentSlideOnly
        else controller.previewLoopsLive = !controller.previewLoopsLive
    }
    Row(
        modifier = Modifier
            .rovingFocusGroup(state = roving, count = labels.size, name = "Playback", itemLabel = { labels[it] }) { index, _ -> flip(index) }
            .testTag("ciacola-timeline-playback-toggles"),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ToggleableIconActionButton(
            key = AllIconsKeys.General.Pin,
            contentDescription = TimelineToolbarLabels.KeepOnSlide,
            value = controller.playCurrentSlideOnly,
            onValueChange = { flip(0) },
            focusable = false,
            modifier = Modifier.rovingFocusItem(roving, 0, ring).testTag("ciacola-timeline-this-slide-only").clipDisabledFilter(),
            tooltip = { ShortcutTooltipContent(TimelineToolbarLabels.KeepOnSlide, null, TimelineToolbarLabels.KeepOnSlideDetail) },
        )
        ToggleableIconActionButton(
            key = AllIconsKeys.General.InspectionsEye,
            contentDescription = TimelineToolbarLabels.PreviewLoops,
            value = controller.previewLoopsLive,
            onValueChange = { flip(1) },
            focusable = false,
            modifier = Modifier.rovingFocusItem(roving, 1, ring).testTag("ciacola-timeline-preview-loops").clipDisabledFilter(),
            tooltip = { ShortcutTooltipContent(TimelineToolbarLabels.PreviewLoops, null, TimelineToolbarLabels.PreviewLoopsDetail) },
        )
    }
}

/**
 * The track scope: a Jewel segmented control, `This Slide | All Slides`. It is one Tab stop, and the
 * arrow keys move between the two options without moving the playhead.
 */
@Composable
internal fun TimelineTrackScopeControl(controller: DocumentTimelineController, surface: TimelineSurface) {
    val isSlideScope = controller.trackFilterMode == TimelineTrackFilterMode.CurrentSlide
    fun select(mode: TimelineTrackFilterMode) {
        if (controller.trackFilterMode == mode) return
        controller.viewport.markSurfaceActive(surface)
        controller.setTrackFilter(mode)
    }
    SegmentedControl(
        buttons = listOf(
            scopeButton(
                label = TimelineToolbarLabels.ThisSlide,
                tooltip = if (isSlideScope) "Showing this slide's tracks" else "Show this slide's tracks",
                selected = isSlideScope,
                tag = "ciacola-timeline-filter-current",
            ) { select(TimelineTrackFilterMode.CurrentSlide) },
            scopeButton(
                label = TimelineToolbarLabels.AllSlides,
                tooltip = if (isSlideScope) "Show every slide's tracks" else "Showing every slide's tracks",
                selected = !isSlideScope,
                tag = "ciacola-timeline-filter-all",
            ) { select(TimelineTrackFilterMode.AllSlides) },
        ),
        buttonStyle = rememberInspectorRowSegmentedStyle(),
        textStyle = studioLabelStyle(),
        modifier = Modifier
            .keepsPlayheadArrows()
            .semantics { contentDescription = "Track scope" }
            .testTag("ciacola-timeline-track-scope"),
    )
}

private fun scopeButton(
    label: String,
    tooltip: String,
    selected: Boolean,
    tag: String,
    onSelect: () -> Unit,
) = SegmentedControlButtonData(
    selected = selected,
    content = { _ ->
        ShortcutTooltip(tooltip, shortcut = null) {
            Box {
                // The text stays part of the segment's own merged semantics, so the segment reads
                // as "This Slide" or "All Slides". The empty marker on top carries the test tag
                // into the merged tree, where window-level automation looks for it.
                Text(label, maxLines = 1, softWrap = false)
                Spacer(Modifier.matchParentSize().semantics(mergeDescendants = true) {}.testTag(tag))
            }
        }
    },
    onSelect = onSelect,
)

/**
 * The Fit command: the button fits the current scope (the slide in This Slide, the deck in All
 * Slides), and its menu offers both fits by name.
 */
@Composable
internal fun TimelineFitSplitButton(
    isSlideScope: Boolean,
    onFitScope: () -> Unit,
    onFitSlide: () -> Unit,
    onFitDeck: () -> Unit,
) {
    ShortcutTooltip(
        description = if (isSlideScope) TimelineToolbarLabels.FitSlide else TimelineToolbarLabels.FitDeck,
        shortcut = StudioKeymap.Default.shortcutText(StudioActions.TimelineFit),
    ) {
        OutlinedSplitButton(
            onClick = onFitScope,
            style = rememberToolbarSplitButtonStyle(),
            textStyle = studioLabelStyle(),
            modifier = Modifier.testTag("ciacola-doc-timeline-fit-all").clipDisabledFilter(),
            content = { Text(TimelineToolbarLabels.Fit, maxLines = 1, softWrap = false) },
            menuContent = {
                selectableItem(selected = false, onClick = onFitSlide) {
                    Text(TimelineToolbarLabels.FitSlide, style = studioLabelStyle(), modifier = Modifier.testTag("ciacola-doc-timeline-fit-slide"))
                }
                selectableItem(selected = false, onClick = onFitDeck) {
                    Text(TimelineToolbarLabels.FitDeck, style = studioLabelStyle(), modifier = Modifier.testTag("ciacola-doc-timeline-fit-deck"))
                }
            },
        )
    }
}

/**
 * The stock outlined split button style with less vertical padding. The default padding leaves only
 * 12 dp for the label in the 24 dp toolbar row, which cuts off a 12 sp label.
 */
@Composable
private fun rememberToolbarSplitButtonStyle(): SplitButtonStyle {
    val base = JewelTheme.outlinedSplitButtonStyle
    return remember(base) {
        val metrics = base.button.metrics
        SplitButtonStyle(
            button = ButtonStyle(
                colors = base.button.colors,
                metrics = ButtonMetrics(
                    cornerSize = metrics.cornerSize,
                    padding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    minSize = DpSize(metrics.minSize.width, STUDIO_CONTROL_HEIGHT),
                    borderWidth = metrics.borderWidth,
                    focusOutlineExpand = metrics.focusOutlineExpand,
                ),
                focusOutlineAlignment = base.button.focusOutlineAlignment,
            ),
            colors = base.colors,
            metrics = base.metrics,
        )
    }
}
