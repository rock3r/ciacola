package dev.sebastiano.ciacola.qa

import java.awt.AWTEvent
import java.awt.EventQueue
import java.awt.Toolkit
import java.awt.event.MouseEvent

/**
 * Keeps the real mouse out of Spectre tests.
 *
 * Spectre drives the test windows with synthetic AWT mouse events. It hands each one straight to a
 * component from an `invokeLater` task, so they never pass through the AWT event queue as mouse
 * events. The real cursor still makes macOS post mouse events through that queue: entered, exited
 * and moved events, whenever the cursor rests over a test window or a window opens, closes or moves
 * under it. These events have no button down.
 *
 * Compose reads such an event in the middle of a synthetic drag as the button going up. It sends a
 * Release, and the gesture ends early. The next synthetic drag event then counts as a new press, so
 * the rest of the move is lost when it is shorter than the touch slop.
 *
 * While this queue is installed, it drops every mouse event that reaches the AWT event queue, so
 * only the test's synthetic input moves the pointer.
 */
internal class OsMouseEventFilter private constructor() : EventQueue() {

    override fun dispatchEvent(event: AWTEvent) {
        if (event is MouseEvent) return
        super.dispatchEvent(event)
    }

    private fun uninstall() = pop()

    companion object {
        /** Runs [block] with OS mouse events dropped, then puts the previous event queue back. */
        fun <T> isolate(block: () -> T): T {
            val filter = OsMouseEventFilter()
            Toolkit.getDefaultToolkit().systemEventQueue.push(filter)
            try {
                return block()
            } finally {
                filter.uninstall()
            }
        }
    }
}
