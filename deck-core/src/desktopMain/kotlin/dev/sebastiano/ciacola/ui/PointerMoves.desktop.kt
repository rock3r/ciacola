package dev.sebastiano.ciacola.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput

/**
 * Calls [onMove] with the pointer's position each time the pointer itself moves over this element.
 *
 * Compose also sends events when the content under a pointer at rest changes, for example when a list
 * scrolls after an arrow key or shows new results. Those are ignored, so such a row does not take over
 * the selection. [onMove] is captured until [key] changes.
 */
fun Modifier.onPointerMoved(key: Any?, onMove: (Offset) -> Unit): Modifier = pointerInput(key) {
    var last: Offset? = null
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type == PointerEventType.Exit) last = null
            if (event.type != PointerEventType.Move && event.type != PointerEventType.Enter) continue
            val position = event.changes.firstOrNull()?.position ?: continue
            if (position == last) continue
            last = position
            onMove(position)
        }
    }
}
