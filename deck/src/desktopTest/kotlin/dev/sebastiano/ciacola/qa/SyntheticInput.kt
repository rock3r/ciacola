package dev.sebastiano.ciacola.qa

import java.awt.Component
import java.awt.Container
import java.awt.KeyboardFocusManager
import java.awt.Window as AwtWindow
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.lang.reflect.InvocationTargetException
import javax.swing.SwingUtilities

/**
 * Reflective handle on Spectre's internal `SyntheticRobotAdapter` so tests can perform gestures
 * that hold modifier keys across wheel notches, drag with middle/secondary mouse buttons, or hold
 * `Space` / `Ctrl` during drags without touching real OS HID input or stealing focus.
 *
 * Keys go to the element that has the keyboard, as Spectre finds it. Spectre finds it only when
 * macOS makes the test app the active app, or when a Compose element in a window's main content
 * (not in a popup drawn in that window) has focus. The test windows never ask to become active, so
 * whether keys arrive otherwise depends on what else runs on the Mac. With a [rootWindow], a key
 * that Spectre has no recipient for goes to that window's Compose canvas instead, as macOS sends
 * keys to the key window. Compose then routes it to its own focused element, if any.
 */
class SyntheticInput(private val rootWindow: AwtWindow? = null) {
    private val adapter: Any = run {
        val cls = Class.forName("dev.sebastiano.spectre.core.SyntheticRobotAdapter")
        if (rootWindow != null) {
            cls.getConstructor(AwtWindow::class.java).newInstance(rootWindow)
        } else {
            cls.getConstructor().newInstance()
        }
    }

    private fun call(name: String, vararg args: Int) {
        val types = Array(args.size) { Int::class.javaPrimitiveType!! }
        adapter.javaClass.getMethod(name, *types).invoke(adapter, *args.toTypedArray())
    }

    fun mouseMove(x: Int, y: Int) = call("mouseMove", x, y)
    fun mousePress(buttons: Int = InputEvent.BUTTON1_DOWN_MASK) = call("mousePress", buttons)
    fun mouseRelease(buttons: Int = InputEvent.BUTTON1_DOWN_MASK) = call("mouseRelease", buttons)
    fun mouseWheel(notches: Int) = call("mouseWheel", notches)

    fun keyPress(keyCode: Int) {
        try {
            call("keyPress", keyCode)
        } catch (e: InvocationTargetException) {
            val canvas = keyCanvasOrRethrow(e)
            // Spectre drops a modifier it could not deliver; the key is down all the same.
            heldModifiers = heldModifiers or modifierMaskFor(keyCode)
            dispatchKey(canvas, KeyEvent.KEY_PRESSED, keyCode, printableChar(keyCode) ?: KeyEvent.CHAR_UNDEFINED)
            val typed = printableChar(keyCode)
            if (typed != null && heldModifiers and SHORTCUT_MODIFIERS == 0) {
                dispatchKey(canvas, KeyEvent.KEY_TYPED, KeyEvent.VK_UNDEFINED, typed)
            }
        }
    }

    fun keyRelease(keyCode: Int) {
        try {
            call("keyRelease", keyCode)
        } catch (e: InvocationTargetException) {
            // Spectre has already let the modifier go.
            val canvas = keyCanvasOrRethrow(e)
            dispatchKey(canvas, KeyEvent.KEY_RELEASED, keyCode, printableChar(keyCode) ?: KeyEvent.CHAR_UNDEFINED)
        }
    }

    /** Presses and releases [keyCode]. */
    fun tap(keyCode: Int) {
        keyPress(keyCode)
        keyRelease(keyCode)
    }

    /**
     * Presses and releases [keyCode] in the root window's Compose canvas, whatever element Spectre
     * would pick. Use it for a second window: Spectre otherwise sends keys to the first window whose
     * content has a focused element.
     */
    fun tapInRootWindow(keyCode: Int) {
        val root = checkNotNull(rootWindow) { "tapInRootWindow needs a root window" }
        val canvas = checkNotNull(onEdt { root.takeIf { it.isShowing }?.let(::findKeyListener) }) { "no key canvas in $root" }
        val char = printableChar(keyCode) ?: KeyEvent.CHAR_UNDEFINED
        dispatchKey(canvas, KeyEvent.KEY_PRESSED, keyCode, char)
        printableChar(keyCode)?.let { dispatchKey(canvas, KeyEvent.KEY_TYPED, KeyEvent.VK_UNDEFINED, it) }
        dispatchKey(canvas, KeyEvent.KEY_RELEASED, keyCode, char)
    }

    private var heldModifiers: Int
        get() = heldModifiersField.getInt(adapter)
        set(value) = heldModifiersField.setInt(adapter, value)

    private val heldModifiersField by lazy {
        adapter.javaClass.getDeclaredField("heldKeyModifiers").apply { isAccessible = true }
    }

    private fun keyCanvasOrRethrow(e: InvocationTargetException): Component {
        // Spectre wraps the failure once on the EDT hop, and reflection wraps it again.
        val noRecipient = generateSequence<Throwable>(e) { it.cause }.any {
            it is IllegalStateException && it.message.orEmpty().contains("no showing, enabled, focused key recipient")
        }
        val root = rootWindow
        if (!noRecipient || root == null) throw e
        return onEdt { root.takeIf { it.isShowing }?.let(::findKeyListener) } ?: throw e
    }

    private fun dispatchKey(target: Component, type: Int, keyCode: Int, keyChar: Char) {
        val modifiers = heldModifiers
        onEdt {
            val event = KeyEvent(target, type, System.currentTimeMillis(), modifiers, keyCode, keyChar)
            // As Spectre does: hand the event straight to the target, not to the absent focus owner.
            KeyboardFocusManager.getCurrentKeyboardFocusManager().redispatchEvent(target, event)
        }
    }

    private fun findKeyListener(component: Component): Component? {
        if (component.isShowing && component.isEnabled && component.keyListeners.isNotEmpty()) return component
        if (component !is Container) return null
        return component.components.firstNotNullOfOrNull(::findKeyListener)
    }

    private fun <T> onEdt(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return block()
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private fun modifierMaskFor(keyCode: Int): Int = when (keyCode) {
        KeyEvent.VK_SHIFT -> InputEvent.SHIFT_DOWN_MASK
        KeyEvent.VK_CONTROL -> InputEvent.CTRL_DOWN_MASK
        KeyEvent.VK_ALT -> InputEvent.ALT_DOWN_MASK
        KeyEvent.VK_META -> InputEvent.META_DOWN_MASK
        else -> 0
    }

    /** The character a US keyboard types for [keyCode], for the keys tests type. */
    private fun printableChar(keyCode: Int): Char? {
        val shift = heldModifiers and InputEvent.SHIFT_DOWN_MASK != 0
        return when (keyCode) {
            KeyEvent.VK_SPACE -> ' '
            KeyEvent.VK_ENTER -> '\n'
            in KeyEvent.VK_A..KeyEvent.VK_Z -> (if (shift) 'A' else 'a') + (keyCode - KeyEvent.VK_A)
            in KeyEvent.VK_0..KeyEvent.VK_9 -> if (shift) ")!@#$%^&*("[keyCode - KeyEvent.VK_0] else '0' + (keyCode - KeyEvent.VK_0)
            else -> null
        }
    }

    private companion object {
        const val SHORTCUT_MODIFIERS = InputEvent.META_DOWN_MASK or InputEvent.CTRL_DOWN_MASK or InputEvent.ALT_DOWN_MASK
    }
}
