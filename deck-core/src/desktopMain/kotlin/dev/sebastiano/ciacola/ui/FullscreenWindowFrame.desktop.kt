package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.awt.ComposeWindow
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import java.awt.Container
import java.awt.Dimension
import java.awt.EventQueue
import java.awt.Window
import java.awt.event.WindowListener
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle
import javax.swing.JMenuBar

/**
 * Hides the title bar and the menu bar of [window] while it is full screen, so that the audience sees only the slides.
 *
 * On Windows, the full-screen mode of Java only makes the window as large as the screen. Java can only remove the title
 * bar of a window that is closed, so this asks Windows. On Linux, the desktop removes the title bar, but the menu bar
 * is a part of the window. macOS does both by itself.
 *
 * On Windows, Java also keeps its full screen window above all others, and minimizes it when it loses the focus. Then
 * the slides would go away when the presenter clicks in the presenter view, and a presenter view on the same screen
 * would be behind them. So this makes it an ordinary window without a frame.
 */
@Composable
internal fun HideWindowFrameInFullscreen(window: ComposeWindow, isFullscreen: Boolean) {
    DisposableEffect(window, isFullscreen) {
        val osName = System.getProperty("os.name").orEmpty()
        if (!isFullscreen || osName.startsWith("Mac")) return@DisposableEffect onDispose {}
        val menuBar = window.jMenuBar
        menuBar?.collapse()
        val frame = if (osName.startsWith("Windows")) {
            // Java adds its listener after the events that already wait, so this comes after it.
            EventQueue.invokeLater { window.keepOpenWithoutFocus { it.javaClass.name == JAVA_MINIMIZING_LISTENER } }
            WindowsFrame.hide(window.windowHandle)
        } else {
            null
        }
        window.layOutAgain(menuBar)
        onDispose {
            menuBar?.expand()
            frame?.restore()
            if (window.isDisplayable) window.layOutAgain(menuBar)
        }
    }
}

/** The listener with which Java minimizes its full screen window on Windows. It is internal, so only its name is known. */
internal const val JAVA_MINIMIZING_LISTENER = "sun.awt.Win32GraphicsDevice\$Win32FSWindowAdapter"

/** Takes the listeners away that match [isMinimizing]. Java does not mind: it only removes them itself later. */
internal fun Window.keepOpenWithoutFocus(isMinimizing: (WindowListener) -> Boolean) {
    windowListeners.filter(isMinimizing).forEach(::removeWindowListener)
}

/** Takes the height away. The shortcuts of a menu bar that is not visible do not work, so it stays visible. */
internal fun JMenuBar.collapse() {
    preferredSize = Dimension(0, 0)
}

internal fun JMenuBar.expand() {
    preferredSize = null
}

/**
 * Gives [menuBar] its new height. The root pane between the window and the menu bar does its own layout, and skips it
 * unless the menu bar asks for it. A window that also changes its size does not need this, but on Linux the size
 * changes before the height of the menu bar.
 */
internal fun Container.layOutAgain(menuBar: JMenuBar?) {
    menuBar?.invalidate()
    invalidate()
    validate()
}

/** The title bar and the borders that [hide] took from the window [handle]. */
private class WindowsFrame(private val calls: Calls, private val handle: Long, private val removed: Long) {

    fun restore() = calls.changeStyle(handle) { it or removed }

    class Calls(private val getStyle: MethodHandle, private val setStyle: MethodHandle, private val setPosition: MethodHandle) {
        /** Does nothing for a window that is closed: Windows then only returns an error. */
        fun changeStyle(handle: Long, change: (Long) -> Long) {
            val style = style(handle)
            if (style == 0L) return
            val previous = setStyle.invokeExact(handle, GWL_STYLE, change(style)) as Long
            val isDone = setPosition.invokeExact(handle, 0L, 0, 0, 0, 0, ONLY_THE_FRAME) as Int
            if (previous == 0L || isDone == 0) CiacolaLoggers.Present.warn("Windows did not change the frame of the window")
        }

        /** Lets other windows come in front of this one. */
        fun allowOthersInFront(handle: Long) {
            val isDone = setPosition.invokeExact(handle, HWND_NOTOPMOST, 0, 0, 0, 0, ONLY_THE_ORDER) as Int
            if (isDone == 0) CiacolaLoggers.Present.warn("Windows did not change the order of the windows")
        }

        fun style(handle: Long): Long = getStyle.invokeExact(handle, GWL_STYLE) as Long
    }

    companion object {
        private const val GWL_STYLE = -16
        private const val WS_CAPTION = 0x00C00000L
        private const val WS_THICKFRAME = 0x00040000L

        /** `SWP_NOSIZE`, `SWP_NOMOVE`, `SWP_NOZORDER`, `SWP_NOACTIVATE` and `SWP_FRAMECHANGED`. */
        private const val ONLY_THE_FRAME = 0x1 or 0x2 or 0x4 or 0x10 or 0x20

        private const val HWND_NOTOPMOST = -2L

        /** `SWP_NOSIZE`, `SWP_NOMOVE` and `SWP_NOACTIVATE`. */
        private const val ONLY_THE_ORDER = 0x1 or 0x2 or 0x10

        private val calls: Calls? by lazy {
            runCatching {
                val int = ValueLayout.JAVA_INT
                // A window handle and a style are as large as a pointer. Studio only runs on 64-bit systems.
                val long = ValueLayout.JAVA_LONG
                val linker = Linker.nativeLinker()
                val user32 = SymbolLookup.libraryLookup("user32", Arena.global())
                fun call(name: String, types: FunctionDescriptor) = linker.downcallHandle(user32.find(name).orElseThrow(), types)
                Calls(
                    getStyle = call("GetWindowLongPtrW", FunctionDescriptor.of(long, long, int)),
                    setStyle = call("SetWindowLongPtrW", FunctionDescriptor.of(long, long, int, long)),
                    setPosition = call("SetWindowPos", FunctionDescriptor.of(int, long, long, int, int, int, int, int)),
                )
            }.onFailure { CiacolaLoggers.Present.warn("Could not load the window calls of Windows: {}", it::class.simpleName) }.getOrNull()
        }

        fun hide(handle: Long): WindowsFrame? {
            val calls = calls ?: return null
            calls.allowOthersInFront(handle)
            val removed = calls.style(handle) and (WS_CAPTION or WS_THICKFRAME)
            if (removed == 0L) return null
            calls.changeStyle(handle) { it and removed.inv() }
            return WindowsFrame(calls, handle, removed)
        }
    }
}
