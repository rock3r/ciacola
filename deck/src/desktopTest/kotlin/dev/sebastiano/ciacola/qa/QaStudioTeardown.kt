package dev.sebastiano.ciacola.qa

import androidx.compose.ui.awt.ComposeWindow
import java.awt.Component
import java.awt.Container
import java.awt.EventQueue
import java.awt.Window
import kotlin.time.Duration.Companion.seconds

internal fun detachSwingMouseListeners(root: Component) {
    root.mouseListeners.forEach { root.removeMouseListener(it) }
    root.mouseMotionListeners.forEach { root.removeMouseMotionListener(it) }
    root.mouseWheelListeners.forEach { root.removeMouseWheelListener(it) }
    if (root is Container) {
        root.components.forEach { child -> detachSwingMouseListeners(child) }
    }
}

internal fun detachWindowSwingListenersOnEdt(win: ComposeWindow?) {
    if (win == null) return
    runCatching {
        if (EventQueue.isDispatchThread()) {
            detachSwingMouseListeners(win)
        } else {
            EventQueue.invokeAndWait { detachSwingMouseListeners(win) }
        }
    }
}

/**
 * Closes the windows of one QA studio. It hides them, asks the application to exit, and then
 * disposes them and every window they own, such as dialogs and popups. It returns when none of them
 * is displayable, or fails after a bounded wait. Every EDT call has a time limit, so a blocked EDT
 * cannot hang the test JVM.
 */
internal fun closeQaWindowsSafely(
    windows: List<ComposeWindow>,
    exitApp: (() -> Unit)?,
    appThread: Thread,
) {
    val toDispose = runOnEdtWithin(TEARDOWN_EDT_TIMEOUT) {
        val all = windows.flatMap { it.withOwnedWindows() }.distinct()
        windows.forEach { win ->
            runCatching { detachSwingMouseListeners(win) }
            runCatching { win.isVisible = false }
        }
        runCatching { exitApp?.invoke() }
        all
    } ?: windows
    // The application returns only after its composition is disposed. Wait for that, so its
    // dispose callbacks do not still run on the event thread when the next test starts.
    appThread.join(APP_EXIT_TIMEOUT_MS)
    disposeWindowsAndAwait(toDispose, WINDOW_DISPOSE_TIMEOUT, what = "the QA studio windows")
    if (appThread.isAlive) appThread.join(APP_EXIT_TIMEOUT_MS)
    check(!appThread.isAlive) {
        "Teardown: the QA application did not exit within ${2 * APP_EXIT_TIMEOUT_MS} ms (state ${appThread.state})"
    }
}

private fun Window.withOwnedWindows(): List<Window> = listOf(this) + ownedWindows.flatMap { it.withOwnedWindows() }

private val TEARDOWN_EDT_TIMEOUT = 5.seconds
private const val APP_EXIT_TIMEOUT_MS = 10_000L
