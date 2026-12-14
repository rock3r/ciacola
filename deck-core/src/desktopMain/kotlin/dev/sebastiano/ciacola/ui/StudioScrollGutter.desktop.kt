package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.ui.component.VerticalScrollbar

/**
 * One scroll gutter for Studio's vertically scrolling panels (#220).
 *
 * Studio panels draw Jewel's overlay [VerticalScrollbar] over the end edge of their content. The
 * content keeps [ContentEnd] free at its end, and the scrollbar sits [ScrollbarHorizontalInset]
 * from the panel edge and [ScrollbarVerticalInset] from its top and bottom. With one value for
 * every panel, the text edge does not move when the user switches between them.
 */
object StudioScrollGutter {
    /** The space that content leaves at its end for the overlay scrollbar. */
    val ContentEnd: Dp = 8.dp

    /** The gap between the scrollbar and the panel's end edge. */
    val ScrollbarHorizontalInset: Dp = 2.dp

    /** The gap between the scrollbar and the panel's top and bottom edges. */
    val ScrollbarVerticalInset: Dp = 4.dp
}

/**
 * Jewel's [VerticalScrollbar] at the end edge of a scrolling Studio panel, placed with the
 * [StudioScrollGutter] insets. Call it last inside the `Box` that holds the scrolling content.
 * [modifier] applies to the scrollbar itself, inside the insets, so a test tag on it measures the bar.
 */
@Composable
fun BoxScope.StudioVerticalScrollbar(scrollState: ScrollableState, modifier: Modifier = Modifier) {
    VerticalScrollbar(
        scrollState = scrollState,
        modifier = Modifier
            .align(Alignment.CenterEnd)
            .fillMaxHeight()
            .padding(
                horizontal = StudioScrollGutter.ScrollbarHorizontalInset,
                vertical = StudioScrollGutter.ScrollbarVerticalInset,
            )
            .then(modifier),
    )
}
