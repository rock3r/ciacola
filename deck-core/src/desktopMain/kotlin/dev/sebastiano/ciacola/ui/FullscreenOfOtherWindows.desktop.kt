package dev.sebastiano.ciacola.ui

import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import java.awt.AWTEvent
import java.awt.Component
import java.awt.GraphicsEnvironment
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.ComponentEvent
import java.awt.event.ComponentListener
import javax.swing.Timer

private const val CHECK_AGAIN_MS = 250

/** The listener that Skiko adds to each window it draws in. It is internal, so only its name is known here. */
internal const val SKIKO_FULLSCREEN_LISTENER = "org.jetbrains.skiko.FullscreenAdapter"

private val install: Unit by lazy {
    val isMacOs = System.getProperty("os.name").orEmpty().startsWith("Mac")
    if (isMacOs || GraphicsEnvironment.isHeadless()) return@lazy
    Toolkit.getDefaultToolkit().addAWTEventListener(
        { event ->
            val window = event.source as? Window
            if (event.id == ComponentEvent.COMPONENT_SHOWN && window != null) {
                holdBackFullscreenListeners(
                    window = window,
                    isHeld = { isOtherWindowFullscreenOnScreenOf(window) },
                    isListener = { it.javaClass.name == SKIKO_FULLSCREEN_LISTENER },
                    checkAgain = ::checkUntilDone,
                )
            }
        },
        AWTEvent.COMPONENT_EVENT_MASK,
    )
}

/**
 * Keeps the slides full screen when another window opens on their screen, such as a dialog, a menu or the presenter
 * view.
 *
 * On Windows and Linux, Java keeps one full screen window for each screen. When a window appears, Skiko applies the full
 * screen state of that window. For a normal window, it does so by removing the full screen window of the screen, also
 * when that is a different window. Call this before the first window opens. It does nothing on macOS, where each window
 * has its own full screen state.
 */
internal fun keepFullscreenOfOtherWindows() = install

private fun isOtherWindowFullscreenOnScreenOf(window: Window): Boolean {
    val fullscreen = window.graphicsConfiguration?.device?.fullScreenWindow
    return fullscreen != null && fullscreen !== window
}

private fun checkUntilDone(isDone: () -> Boolean) {
    Timer(CHECK_AGAIN_MS) { if (isDone()) (it.source as Timer).stop() }.start()
}

/**
 * Takes the listeners that match [isListener] from a [window] that is about to hear that it is shown, while [isHeld]. They
 * come back, and hear that the window is shown, when [isHeld] ends. The window can go full screen only after that.
 *
 * AWT tells its own event listeners about an event before the listeners of the window, so this is in time.
 */
internal fun holdBackFullscreenListeners(
    window: Component,
    isHeld: () -> Boolean,
    isListener: (ComponentListener) -> Boolean,
    checkAgain: (isDone: () -> Boolean) -> Unit,
) {
    if (!isHeld()) return
    val held = window.componentListeners.filter(isListener).distinct()
    if (held.isEmpty()) return
    held.forEach { listener ->
        while (listener in window.componentListeners) window.removeComponentListener(listener)
    }
    checkAgain {
        when {
            // Skiko adds its listener again when a closed window opens again.
            !window.isDisplayable -> true
            window.isShowing && isHeld() -> false
            else -> {
                held.filter { it !in window.componentListeners }.forEach { giveBack(window, it) }
                true
            }
        }
    }
}

private fun giveBack(window: Component, listener: ComponentListener) {
    if (window.isShowing) {
        // Skiko's listener fails when its drawing surface left the window in the meantime. It is of no use then.
        runCatching { listener.componentShown(ComponentEvent(window, ComponentEvent.COMPONENT_SHOWN)) }
            .onFailure {
                CiacolaLoggers.Present.debug("A window lost its drawing surface before it could go full screen")
                return
            }
    }
    window.addComponentListener(listener)
}
