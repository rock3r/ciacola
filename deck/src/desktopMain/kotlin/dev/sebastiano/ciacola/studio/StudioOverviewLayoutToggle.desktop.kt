package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.bnorm.storyboard.easel.overview.OverviewLayoutToggle
import dev.sebastiano.ciacola.ui.automationHandle
import dev.sebastiano.ciacola.ui.shortcut.keepsPlayheadArrows
import org.jetbrains.jewel.ui.component.SegmentedControl
import org.jetbrains.jewel.ui.component.SegmentedControlButtonData
import org.jetbrains.jewel.ui.component.Text

/** The Overview's `Strip | Grid` control as a stock Jewel [SegmentedControl] (#152). */
internal val StudioOverviewLayoutToggleSlot: @Composable (OverviewLayoutToggle) -> Unit = { StudioOverviewLayoutToggle(it) }

/**
 * Jewel's [SegmentedControl] for the Overview layout. It is one Tab stop, and `←` / `→` switch the
 * layout and keep the keyboard on the control. A pointer click switches the layout and gives the
 * keyboard to the slides, so the arrow keys move between slides at once, as before. The accessible
 * name is "Overview layout"; each option keeps its own label and its selection state.
 */
@Composable
internal fun StudioOverviewLayoutToggle(toggle: OverviewLayoutToggle, modifier: Modifier = Modifier) {
    val origin = remember { SelectionOrigin() }
    fun select(grid: Boolean) {
        val keyboard = origin.fromArrowKey
        origin.fromArrowKey = false
        if (grid != toggle.isGridMode) toggle.onSelectGridMode(grid)
        if (!keyboard) toggle.focusSlides()
    }
    val buttons = listOf(false, true).map { grid ->
        val selected = grid == toggle.isGridMode
        SegmentedControlButtonData(
            selected = selected,
            content = {
                Box {
                    Text(if (grid) "Grid" else "Strip", maxLines = 1, softWrap = false)
                    Box(
                        Modifier.matchParentSize()
                            .automationHandle(if (grid) "easel-overview-grid-toggle" else "easel-overview-strip-toggle", selected),
                    )
                }
            },
            onSelect = { select(grid) },
        )
    }
    // The wrapper keeps ← / → from the window's playhead binding, so the arrows change the layout.
    Box(modifier.keepsPlayheadArrows(), propagateMinConstraints = true) {
        SegmentedControl(
            buttons = buttons,
            modifier = Modifier
                .onPreviewKeyEvent { event ->
                    // Jewel selects the next option on the arrow's key-up. Only a key that moves the
                    // selection marks it, so a press past the first or last option leaves no mark behind.
                    if (event.type == KeyEventType.KeyUp) {
                        val movesSelection = when (event.key) {
                            Key.DirectionRight -> !toggle.isGridMode
                            Key.DirectionLeft -> toggle.isGridMode
                            else -> false
                        }
                        if (movesSelection) origin.fromArrowKey = true
                    }
                    false
                }
                // Jewel takes the key-up; the key-down must not reach the slides either.
                .onKeyEvent { event -> event.isArrow() && event.type == KeyEventType.KeyDown }
                .semantics { contentDescription = "Overview layout" }
                .testTag("ciacola-overview-layout"),
        )
    }
}

/** Whether the option Jewel selects next was chosen with an arrow key, not a pointer click. */
private class SelectionOrigin {
    var fromArrowKey: Boolean = false
}

private fun KeyEvent.isArrow(): Boolean = key == Key.DirectionLeft || key == Key.DirectionRight
