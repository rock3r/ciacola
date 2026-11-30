package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.ContextMenuState
import androidx.compose.foundation.LocalContextMenuRepresentation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput

/**
 * Drop-in replacement for Compose's `ContextMenuArea` that opens the menu when the secondary
 * button is **released**, not when it is pressed.
 *
 * Studio windows render Jewel popups in native `JDialog`s. A focusable dialog popup dismisses
 * itself on any mouse release in its owner window outside the dialog, and a menu opened on press
 * sits right next to the pointer, so the release of the same right-click closed the menu again.
 * Opening on release leaves no pending release for the dialog to see.
 *
 * Trade-off: on macOS, where native context menus open on press, press-drag-release onto an item
 * no longer picks it; the menu appears on release and the item is chosen with a second click.
 */
@Composable
fun CiacolaContextMenuArea(
    items: () -> List<ContextMenuItem>,
    state: ContextMenuState = remember { ContextMenuState() },
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier.contextMenuOpenOnRelease(state, enabled),
        propagateMinConstraints = true,
    ) {
        content()
        // Inside the detector box, like Compose's own ContextMenuArea: the menu is anchored to
        // this layout, so the local pointer position maps to the right spot on screen.
        LocalContextMenuRepresentation.current.Representation(state, items)
    }
}

private fun Modifier.contextMenuOpenOnRelease(state: ContextMenuState, enabled: Boolean): Modifier {
    // Like Compose's detector: inactive while this menu is already open.
    if (!enabled || state.status != ContextMenuState.Status.Closed) return this
    return pointerInput(state) {
        awaitEachGesture {
            val press = awaitPointerEvent()
            // A child that already handled the right-click (consumed it) keeps this menu closed.
            if (press.type != PointerEventType.Press || !press.buttons.isSecondaryPressed) return@awaitEachGesture
            if (press.changes.any { it.isConsumed }) return@awaitEachGesture
            val position = press.changes.first().position
            press.changes.forEach { it.consume() }
            while (true) {
                val event = awaitPointerEvent()
                if (event.buttons.isSecondaryPressed) continue
                // The secondary button is up: open only on a real release, never on a later event
                // after a release that was lost (window deactivated, pointer cancelled).
                if (event.type == PointerEventType.Release) {
                    event.changes.forEach { it.consume() }
                    state.status = ContextMenuState.Status.Open(Rect(position, 0f))
                }
                break
            }
        }
    }
}
