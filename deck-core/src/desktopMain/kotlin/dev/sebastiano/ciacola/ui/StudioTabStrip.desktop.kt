package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltip
import dev.sebastiano.ciacola.ui.shortcut.keepsPlayheadArrows
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.SimpleTabContent
import org.jetbrains.jewel.ui.component.TabData
import org.jetbrains.jewel.ui.component.TabStrip
import org.jetbrains.jewel.ui.component.styling.TabColors
import org.jetbrains.jewel.ui.component.styling.TabMetrics
import org.jetbrains.jewel.ui.component.styling.TabStyle
import org.jetbrains.jewel.ui.focusOutline
import org.jetbrains.jewel.ui.theme.defaultTabStyle

/**
 * One tab of a [StudioTabStrip]. A `null` [tooltip] shows no tooltip: use it when the tooltip would
 * only repeat the label and there is no [shortcut] to show.
 */
@Immutable
class StudioTab(
    val label: String,
    val selected: Boolean,
    val tooltip: String?,
    val testTag: String,
    val shortcut: String? = null,
    /** Extra test tags that resolve to this tab, for automation written against older tag names. */
    val aliasTags: List<String> = emptyList(),
    /** A change cue on this tab (#514), or `null`. The strip draws it over the whole tab, above the underline. */
    val cue: StudioChangeCue<*>? = null,
    val onClick: () -> Unit,
)

/**
 * Jewel's stock [TabStrip] with [SimpleTabContent] tabs that cannot be closed (#152). The strip is
 * one Tab stop. `←` and `→` move the selection, and `Home` and `End` jump to the first and last tab.
 *
 * The selected tab shows Jewel's underline. Keyboard focus shows Jewel's focus outline around the
 * whole strip, so focus and selection never look the same. The strip's accessible name is
 * [contentDescription], and its state names the selected tab and its position. Each tab keeps its
 * own name; the selection is in its semantics, never in its name.
 */
@Composable
fun StudioTabStrip(
    tabs: List<StudioTab>,
    contentDescription: String,
    testTag: String,
    modifier: Modifier = Modifier,
    tabHeight: Dp = 30.dp,
) {
    val base = JewelTheme.defaultTabStyle
    val style = remember(base, tabHeight) { base.forStudioPanel(tabHeight) }
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val selectedIndex = tabs.indexOfFirst { it.selected }
    val cueAccent = studioChangeCueAccent()
    val data = tabs.map { tab ->
        TabData.Default(
            selected = tab.selected,
            closable = false,
            onClick = tab.onClick,
            content = { state ->
                val cue = tab.cue
                Box(if (cue == null) Modifier else Modifier.tabChangeCue(cue, cueAccent, style.metrics)) {
                    // Hidden after a click until the pointer leaves the tab, so it never lingers over
                    // the pane the click just opened (#199).
                    val tooltip = tab.tooltip
                    if (tooltip == null) {
                        SimpleTabContent(label = tab.label, state = state)
                    } else {
                        ShortcutTooltip(tooltip, tab.shortcut, hideAfterClick = true) {
                            SimpleTabContent(label = tab.label, state = state)
                        }
                    }
                    for (tag in listOf(tab.testTag) + tab.aliasTags) {
                        Box(Modifier.matchParentSize().automationHandle(tag, tab.selected))
                    }
                }
            },
        )
    }
    // The wrapper keeps ← / → from the window's playhead binding, so the strip itself moves with them.
    Box(modifier.keepsPlayheadArrows(), propagateMinConstraints = true) {
        TabStrip(
            tabs = data,
            style = style,
            interactionSource = interaction,
            modifier = Modifier
                .focusOutline(showOutline = focused, outlineShape = RoundedCornerShape(4.dp))
                .semantics {
                    this.contentDescription = contentDescription
                    tabs.getOrNull(selectedIndex)?.let { stateDescription = "${it.label}, ${selectedIndex + 1} of ${tabs.size}" }
                }
                .testTag(testTag),
        )
    }
}

/**
 * Draws [cue] over the whole tab that holds this content: Jewel pads the content inside the tab, so
 * the fill reaches out by the tab's padding and stops above the selection underline. It only draws.
 */
private fun Modifier.tabChangeCue(cue: StudioChangeCue<*>, accent: Color, metrics: TabMetrics): Modifier = drawBehind {
    val alpha = cue.alpha
    if (alpha <= 0f) return@drawBehind
    val left = metrics.tabPadding.calculateLeftPadding(layoutDirection).toPx()
    val right = metrics.tabPadding.calculateRightPadding(layoutDirection).toPx()
    val tabHeight = metrics.tabHeight.toPx()
    val top = (size.height - tabHeight) / 2f
    drawRect(
        color = accent.copy(alpha = StudioChangeCue.FILL_ALPHA * alpha),
        topLeft = Offset(-left, top),
        size = Size(size.width + left + right, tabHeight - metrics.underlineThickness.toPx()),
    )
}

/**
 * [this] style for a Studio panel header: tabs [height] tall (Jewel's default tab is 40dp, taller
 * than Studio's panel headers) and colours from [studioPanelTabColors].
 */
private fun TabStyle.forStudioPanel(height: Dp): TabStyle = TabStyle(
    colors = studioPanelTabColors(colors),
    metrics = TabMetrics(
        underlineThickness = metrics.underlineThickness,
        tabPadding = metrics.tabPadding,
        tabHeight = height,
        tabContentSpacing = metrics.tabContentSpacing,
        closeContentGap = metrics.closeContentGap,
    ),
    icons = icons,
    contentAlpha = contentAlpha,
    scrollbarStyle = scrollbarStyle,
)

/**
 * [base] with no fill behind a tab at rest, selected or disabled, like a tool window's tabs in the
 * IDE: the panel shows through, and the underline alone marks the selected tab. Jewel's light
 * default fills the whole strip white, a block on Studio's grey panels; its dark default already
 * has no fill there, so the dark strip does not change. Hover and press keep Jewel's fill.
 */
internal fun studioPanelTabColors(base: TabColors): TabColors = TabColors(
    background = Color.Unspecified,
    backgroundDisabled = Color.Unspecified,
    backgroundPressed = base.backgroundPressed,
    backgroundHovered = base.backgroundHovered,
    backgroundSelected = Color.Unspecified,
    content = base.content,
    contentDisabled = base.contentDisabled,
    contentPressed = base.contentPressed,
    contentHovered = base.contentHovered,
    contentSelected = base.contentSelected,
    underline = base.underline,
    underlineDisabled = base.underlineDisabled,
    underlinePressed = base.underlinePressed,
    underlineHovered = base.underlineHovered,
    underlineSelected = base.underlineSelected,
)

/**
 * A test handle inside a Jewel control that merges its content's semantics, where a plain
 * [testTag] would be invisible in the merged tree. The handle is its own merge boundary that
 * carries [tag] and the [selected] state, and it is hidden from assistive technology, so screen
 * readers still read only the Jewel control (its role, its label and its selection).
 */
fun Modifier.automationHandle(tag: String, selected: Boolean): Modifier =
    testTag(tag).semantics(mergeDescendants = true) {
        this.selected = selected
        hideFromAccessibility()
    }
