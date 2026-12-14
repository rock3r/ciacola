package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.SegmentedControl
import org.jetbrains.jewel.ui.component.SegmentedControlButtonData
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import dev.sebastiano.ciacola.ui.shortcut.TooltipAboveComponent
import org.jetbrains.jewel.ui.component.styling.SegmentedControlButtonMetrics
import org.jetbrains.jewel.ui.component.styling.SegmentedControlButtonStyle
import org.jetbrains.jewel.ui.icon.IconKey
import org.jetbrains.jewel.ui.theme.segmentedControlButtonStyle
import org.jetbrains.jewel.ui.theme.segmentedControlStyle

/**
 * A single choice for an inspector row. It shows a Jewel [SegmentedControl] when every option fits
 * at its natural width in the space the row gives it (then stretched to fill the row), and an
 * [InspectorMenuComboBox] with the same
 * options when it does not, so a segment is never clipped at any inspector width.
 *
 * The control measures the segmented control's natural width on every layout pass, so it switches
 * back to segments as soon as the inspector is wide enough again. Only the control on screen takes
 * focus and has semantics. [preferSegments] set to `false` always shows the dropdown. [fillWidth] set to
 * `false` keeps the segments at their natural width instead of stretching them across the row, for a
 * control that shares its row with other controls (a toolbar filter, say).
 *
 * [controlTag], when set, tags the segmented control `<controlTag>-segments` and the dropdown
 * `<controlTag>-menu`. [tag] tags each option's text, in both the segments and the dropdown menu. An unavailable option
 * (see [isAvailable]) is faded and inert in the segments, and disabled in the menu. [tooltip], when it
 * gives a text for an option, shows that text above the option's segment on hover.
 *
 * A segment merges its text into its own semantics, so an option's [tag] is only in the unmerged
 * tree. [tagSegmentsForWindowTests] set to `true` puts each segment's tag on an empty marker over its
 * text instead. The marker is its own semantics node, so the tag is also in the merged tree, where
 * window-level automation looks for it. The segment still reads its label.
 *
 * [icon], when it gives a key for an option, shows that icon in the option's segment instead of its
 * label, with [description] as its accessible name. The dropdown always shows the label text.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun <T> InspectorChoiceControl(
    options: List<T>,
    selected: T?,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = LocalInspectorEnabled.current,
    preferSegments: Boolean = true,
    fillWidth: Boolean = true,
    controlTag: String? = null,
    description: (T) -> String = label,
    tag: (T) -> String? = { null },
    isAvailable: (T) -> Boolean = { true },
    placeholder: String = "Default",
    textStyle: TextStyle = JewelTheme.defaultTextStyle,
    segmentedButtonStyle: SegmentedControlButtonStyle = JewelTheme.segmentedControlButtonStyle,
    tooltip: (T) -> String? = { null },
    tagSegmentsForWindowTests: Boolean = false,
    icon: (T) -> IconKey? = { null },
) {
    fun Modifier.optionTag(option: T): Modifier = tag(option)?.let { testTag(it) } ?: this

    @Composable
    fun SegmentLabel(option: T, probe: Boolean, tagged: Boolean) {
        // Jewel segments cannot be disabled one by one (and impose their own text colour):
        // an unavailable one is faded and inert.
        val labelModifier = if (probe) {
            Modifier
        } else {
            Modifier
                .alpha(if (isAvailable(option)) 1f else UNAVAILABLE_ALPHA)
                .semantics { contentDescription = description(option) }
                .then(if (tagged) Modifier.optionTag(option) else Modifier)
        }
        val key = icon(option)
        if (key != null) {
            // The semantics above name the icon: it adds no description of its own.
            Icon(key = key, contentDescription = null, modifier = labelModifier)
        } else {
            Text(label(option), maxLines = 1, softWrap = false, modifier = labelModifier)
        }
    }

    @Composable
    fun SegmentText(option: T, probe: Boolean) {
        if (!probe && tagSegmentsForWindowTests) {
            Box {
                SegmentLabel(option, probe = false, tagged = false)
                tag(option)?.let { optionTag ->
                    Spacer(Modifier.matchParentSize().semantics(mergeDescendants = true) {}.testTag(optionTag))
                }
            }
        } else {
            SegmentLabel(option, probe, tagged = true)
        }
    }

    @Composable
    fun Segments(probe: Boolean, extraPadding: Dp = 0.dp) {
        val buttonStyle = if (extraPadding > 0.dp) {
            remember(segmentedButtonStyle, extraPadding) { segmentedButtonStyle.withExtraHorizontalPadding(extraPadding) }
        } else {
            segmentedButtonStyle
        }
        SegmentedControl(
            enabled = enabled && !probe,
            buttonStyle = buttonStyle,
            textStyle = textStyle,
            // The probe only reports the natural width: it is never placed, focused or read out.
            modifier = when {
                probe -> Modifier.clearAndSetSemantics {}
                controlTag != null -> Modifier.testTag("$controlTag-segments")
                else -> Modifier
            },
            buttons = options.map { option ->
                SegmentedControlButtonData(
                    selected = option == selected,
                    content = { _ ->
                        val tip = if (probe) null else tooltip(option)
                        if (tip == null) {
                            SegmentText(option, probe)
                        } else {
                            Tooltip(tooltip = { Text(tip) }, tooltipPlacement = TooltipAboveComponent) { SegmentText(option, probe) }
                        }
                    },
                    onSelect = { if (!probe && option != selected && isAvailable(option)) onSelect(option) },
                )
            },
        )
    }


    @Composable
    fun Menu() {
        InspectorMenuComboBox(
            labelContent = { Text(selected?.let(label) ?: placeholder, style = textStyle, maxLines = 1) },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().then(if (controlTag != null) Modifier.testTag("$controlTag-menu") else Modifier),
            content = {
                for (option in options) {
                    selectableItem(
                        selected = option == selected,
                        enabled = isAvailable(option),
                        onClick = { if (option != selected) onSelect(option) },
                    ) {
                        Text(label(option), style = textStyle, modifier = Modifier.optionTag(option))
                    }
                }
            },
        )
    }

    SubcomposeLayout(modifier) { constraints ->
        val naturalWidth = if (preferSegments && constraints.hasBoundedWidth) {
            subcompose(ChoiceSlot.Probe) { Segments(probe = true) }.first().maxIntrinsicWidth(constraints.maxHeight)
        } else {
            0
        }
        val fits = preferSegments && (!constraints.hasBoundedWidth || naturalWidth <= constraints.maxWidth)
        // Segments fill the row, like every other control in the column: the spare width goes to
        // the segments' padding, and the control's border spans the whole row (#516).
        val stretch = fillWidth && fits && constraints.hasBoundedWidth
        val extraPadding = if (stretch) {
            ((constraints.maxWidth - naturalWidth) / (2 * options.size.coerceAtLeast(1))).toDp()
        } else {
            0.dp
        }
        val placeable = subcompose(if (fits) ChoiceSlot.Segments else ChoiceSlot.Menu) {
            if (fits) Segments(probe = false, extraPadding = extraPadding) else Menu()
        }.first().measure(if (stretch) constraints.copy(minWidth = constraints.maxWidth) else constraints.copy(minWidth = 0))
        val width = if (constraints.hasBoundedWidth && (fillWidth || !fits)) constraints.maxWidth else placeable.width
        layout(width, placeable.height) { placeable.placeRelative(0, 0) }
    }
}

/** This style with [extra] more padding at the start and end of each segment. */
private fun SegmentedControlButtonStyle.withExtraHorizontalPadding(extra: Dp): SegmentedControlButtonStyle {
    val padding = metrics.segmentedButtonPadding
    return SegmentedControlButtonStyle(
        colors = colors,
        metrics = SegmentedControlButtonMetrics(
            cornerSize = metrics.cornerSize,
            segmentedButtonPadding = PaddingValues(
                start = padding.calculateStartPadding(LayoutDirection.Ltr) + extra,
                top = padding.calculateTopPadding(),
                end = padding.calculateEndPadding(LayoutDirection.Ltr) + extra,
                bottom = padding.calculateBottomPadding(),
            ),
            minSize = metrics.minSize,
            borderWidth = metrics.borderWidth,
        ),
    )
}

private enum class ChoiceSlot { Probe, Segments, Menu }

private const val UNAVAILABLE_ALPHA = 0.4f

/**
 * Jewel's own segmented button style, sized for a Design pane row: the whole control is exactly
 * [InspectorTokens.RowHeight] tall, like every other control in the row grid, and segments are
 * tighter so a row fits the narrowest inspector.
 *
 * The default style pads each segment by 6dp above and below the text, so the control is about
 * 30dp tall. In a 24dp row (see `InspectorLabeledRow`) that leaves the text 10dp of its 16dp line,
 * and the label draws cut through. Here the segment has no vertical padding: its minimum height
 * (the row height minus the control's border) centres the text instead.
 */
@Composable
fun rememberInspectorRowSegmentedStyle(): SegmentedControlButtonStyle {
    val baseStyle = JewelTheme.segmentedControlButtonStyle
    // The control insets its segments by its own border width.
    val controlBorder = JewelTheme.segmentedControlStyle.metrics.borderWidth
    return remember(baseStyle, controlBorder) {
        val metrics = baseStyle.metrics
        SegmentedControlButtonStyle(
            colors = baseStyle.colors,
            metrics = SegmentedControlButtonMetrics(
                cornerSize = metrics.cornerSize,
                segmentedButtonPadding = PaddingValues(horizontal = 8.dp),
                minSize = DpSize(metrics.minSize.width, InspectorTokens.RowHeight - controlBorder * 2),
                borderWidth = metrics.borderWidth,
            ),
        )
    }
}
