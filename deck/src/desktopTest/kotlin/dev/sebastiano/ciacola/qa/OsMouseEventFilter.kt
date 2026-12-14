package dev.sebastiano.ciacola.qa

import java.awt.AWTEvent
import java.awt.EventQueue
import java.awt.Toolkit
import java.awt.event.MouseEvent
import kotlin.time.Duration.Companion.seconds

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
        /**
         * Runs [block] with OS mouse events dropped, then puts the previous event queue back.
         *
         * The swap runs on the event dispatch thread. `push` and `pop` hand the dispatch thread from
         * one queue to the other. From another thread they can race with that thread while it stops
         * because AWT found it idle: the queue then keeps a thread that is no longer the one that
         * dispatches. After that, a second thread dispatches events, `EventQueue.isDispatchThread()`
         * is false on it, and Compose fails every Swing call it makes from there. Later tests in the
         * same JVM then see windows that never open or take no input. On the dispatch thread itself
         * the swap cannot race with it.
         */
        fun <T> isolate(block: () -> T): T {
            val filter = OsMouseEventFilter()
            onEdt("install") { Toolkit.getDefaultToolkit().systemEventQueue.push(filter) }
            try {
                return block()
            } finally {
                onEdt("remove") { filter.uninstall() }
            }
        }

        private fun onEdt(what: String, action: () -> Unit) {
            checkNotNull(runOnEdtWithin(EDT_SWAP_TIMEOUT, action)) {
                "The event dispatch thread did not $what the mouse event filter within $EDT_SWAP_TIMEOUT"
            }
        }

        private val EDT_SWAP_TIMEOUT = 10.seconds
    }
}
