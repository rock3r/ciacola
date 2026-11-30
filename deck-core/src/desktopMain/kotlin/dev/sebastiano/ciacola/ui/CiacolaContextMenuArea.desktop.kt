package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.ContextMenuState
import androidx.compose.foundation.LocalContextMenuRepresentation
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
    if (!enabled) return this
    return pointerInput(state) {
        awaitPointerEventScope {
            while (true) {
                val press = awaitPointerEvent()
                if (press.type != PointerEventType.Press || !press.buttons.isSecondaryPressed) continue
                val position = press.changes.first().position
                press.changes.forEach { it.consume() }
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.type == PointerEventType.Release && !event.buttons.isSecondaryPressed) {
                        event.changes.forEach { it.consume() }
                        state.status = ContextMenuState.Status.Open(Rect(position, 0f))
                        break
                    }
                }
            }
        }
    }
}
