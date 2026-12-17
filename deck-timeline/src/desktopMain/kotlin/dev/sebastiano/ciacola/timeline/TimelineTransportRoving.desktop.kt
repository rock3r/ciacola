package dev.sebastiano.ciacola.timeline

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import dev.sebastiano.ciacola.ui.RovingFocusState
import dev.sebastiano.ciacola.ui.rovingFocusGroup
import dev.sebastiano.ciacola.ui.rovingFocusItem

/**
 * The plain buttons of the timeline transport bar that take part in its keyboard groups (#240).
 *
 * The bar has two button groups, and each one is a single Tab stop:
 * - the transport group: Back to Slide Timeline or Previous Build Step, Play or Pause, Next Build
 *   Step, the playhead readout (when it opens Go to Slide), and Undo and Redo when they show inline;
 * - the zoom group: Zoom out and Zoom in.
 *
 * The other controls keep their own Tab stop: the playback toggles (a group of their own), the track
 * filter field or its icon, the `This Slide | All Slides` scope, the zoom slider, the Fit split
 * button (its menu needs its own keys), the zoom menu button, and the expand toggle.
 */
internal enum class TransportItem {
    BackToSlide,
    Previous,
    PlayPause,
    Next,
    Readout,
    Undo,
    Redo,
    ZoomOut,
    ZoomIn,
}

/**
 * One control of a transport bar group: [label] is what a screen reader reads when the group
 * highlights it, and [run] does what a click does. A control that is not [enabled] is skipped by
 * the arrow keys.
 */
internal class TransportGroupItem(
    val item: TransportItem,
    val label: String,
    val enabled: Boolean = true,
    val run: () -> Unit,
)

/**
 * Makes this node the single Tab stop of a transport bar group of [items] held by [state]. The
 * arrow keys, `Home` and `End` move the highlight and skip a disabled control, and `Enter` or
 * `Space` runs the highlighted control, as a click does.
 *
 * The group claims these keys only while it has focus itself. Tab back into the group lands on the
 * control used last.
 */
internal fun Modifier.transportGroup(
    state: RovingFocusState,
    items: List<TransportGroupItem>,
    name: String,
): Modifier = rovingFocusGroup(
    state = state,
    count = items.size,
    name = name,
    startIndex = { state.current },
    isItemEnabled = { items.getOrNull(it)?.enabled == true },
    itemKeys = items.map { it.item },
    itemLabel = { items.getOrNull(it)?.label.orEmpty() },
) { index, _ -> items.getOrNull(index)?.let { state.runTransportItem(index, it) } }

/** Highlights [item] at [index] and runs it, so a click and the keyboard agree on the current control. */
internal fun RovingFocusState.runTransportItem(index: Int, item: TransportGroupItem) {
    if (index >= 0) current = index
    item.run()
}

/**
 * Marks this control as [item] of the group of [items] held by [state]: never a Tab stop, and ringed
 * in [ringColor] while the group has focus and highlights it. A control that is not in [items]
 * stays as it is.
 */
internal fun Modifier.transportItem(
    state: RovingFocusState,
    items: List<TransportGroupItem>,
    item: TransportItem,
    ringColor: Color,
): Modifier {
    val index = items.indexOfFirst { it.item == item }
    return if (index < 0) this else rovingFocusItem(state, index, ringColor)
}

/** Runs [item] of [items] as a click on it does: it also moves the group's highlight there. */
internal fun RovingFocusState.clickTransportItem(items: List<TransportGroupItem>, item: TransportItem) {
    val index = items.indexOfFirst { it.item == item }
    if (index >= 0) runTransportItem(index, items[index])
}
