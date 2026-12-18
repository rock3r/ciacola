package dev.sebastiano.ciacola.qa

import androidx.compose.ui.input.key.nativeKeyCode
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.core.ComposeAutomator
import dev.sebastiano.spectre.core.RobotDriver
import java.awt.Component
import java.awt.Container
import java.awt.Dialog
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.KeyboardFocusManager
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Rectangle
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.skia.Canvas
import org.jetbrains.skiko.SkiaLayer
import org.jetbrains.skiko.SkikoRenderDelegate

/**
 * The scenario of [IdleFramesSpectreTest]. It runs in its own JVM and starts the real application,
 * so the real Studio root in `Main.kt` composes. It drives Studio with synthetic keys only.
 *
 * For each state (Edit with the inspector, without it, with the timeline tracks, with the Issues dock,
 * the Presenter window, Review and Present) it waits until Studio settles, then counts the frames each window draws while
 * nothing happens. It counts at the source: every Skia layer of every window gets a render delegate
 * that counts its calls. It prints one [LINE_PREFIX] line per state and window, and exits with 0.
 *
 * The only argument is unused; the app reads its decks from the system properties.
 */
object IdleFramesScenario {

    @JvmStatic
    fun main(args: Array<String>) {
        val failure = runCatching { runBlocking { withTimeout(240.seconds) { IdleFramesRun().run() } } }.exceptionOrNull()
        if (failure == null) {
            println(DONE)
            exitProcess(0)
        }
        failure.printStackTrace(System.out)
        exitProcess(1)
    }

    const val DONE: String = "idle-frames-scenario: done"
    const val LINE_PREFIX: String = "IDLE_FRAMES "

    /** How long each idle measurement lasts. */
    const val MEASURE_MS: Long = 4_000L
}

private class IdleFramesRun {

    private val automator = ComposeAutomator.inProcess(robotDriver = RobotDriver.synthetic())
    private val counters = IdentityHashMap<SkiaLayer, AtomicLong>()
    private val layerWindows = IdentityHashMap<SkiaLayer, Window>()

    suspend fun run() {
        thread(name = "ciacola-main", isDaemon = true) { dev.sebastiano.ciacola.main(emptyArray()) }
        checkNotNull(waitForTag("ciacola-app-bar-mode", timeoutMs = 60_000)) { "Studio did not open" }
        SwingUtilities.invokeAndWait {
            Window.getWindows().forEach { it.isAutoRequestFocus = false }
            storyWindow().bounds = awayFromPointer()
        }
        delay(SETTLE_MS)
        measure("edit-inspector")
        pressOnStory(StudioActions.PresenterView)
        measure("presenter-window")
        pressOnStory(StudioActions.PresenterView)
        pressOnStory(StudioActions.Inspector)
        measure("edit-no-inspector")
        pressOnStory(StudioActions.Inspector)
        pressOnStory(StudioActions.Timeline)
        measure("edit-timeline-tracks")
        pressOnStory(StudioActions.Timeline)
        pressOnStory(StudioActions.Issues)
        measure("edit-issues-dock")
        pressOnStory(StudioActions.Issues)
        pressOnStory(StudioActions.ReviewMode)
        measure("review")
        pressOnStory(StudioActions.PresentMode)
        measure("present")
        pressOnStory(StudioActions.EditMode)
        // Present may resize the window under the real pointer, so move it away again.
        onEdt { storyWindow().bounds = awayFromPointer() }
        measure("edit-again")
    }

    /** Waits for Studio to settle in the new state, then counts each window's frames. */
    private suspend fun measure(state: String) {
        delay(SETTLE_MS)
        val before = onEdt { hookWindows(); snapshot() }
        var pointerOver = false
        val end = System.currentTimeMillis() + IdleFramesScenario.MEASURE_MS
        while (System.currentTimeMillis() < end) {
            pointerOver = pointerOver || onEdt { isPointerOverAWindow() }
            delay(POINTER_POLL_MS)
        }
        val after = onEdt { snapshot() }
        val throttled = isStoryWindowThrottled()
        for ((window, frames) in after) {
            val drawn = frames - (before[window] ?: 0L)
            println(
                "${IdleFramesScenario.LINE_PREFIX}state=$state window=\"$window\" frames=$drawn " +
                    "ms=${IdleFramesScenario.MEASURE_MS} throttled=$throttled pointer=$pointerOver",
            )
        }
    }

    /**
     * Whether the real pointer is over a window of the app. A person who moves the mouse over Studio
     * makes it draw (hover states, tooltips), and that is input, not idle.
     */
    private fun isPointerOverAWindow(): Boolean {
        val pointer = MouseInfo.getPointerInfo()?.location ?: return false
        return Window.getWindows().any { it.isShowing && it.bounds.contains(pointer) }
    }

    /**
     * Whether macOS slows the Story window down, as it does for a window that others cover. Then a
     * window that asks for frames all the time draws only about three a second. The idle check still
     * holds: an idle window draws none either way.
     */
    private suspend fun isStoryWindowThrottled(): Boolean {
        val layer = onEdt { layers(storyWindow()).firstOrNull() } ?: return false
        val counter = onEdt { counters[layer] } ?: return false
        val start = counter.get()
        val end = System.nanoTime() + 500_000_000L
        while (System.nanoTime() < end) {
            SwingUtilities.invokeLater { layer.needRender() }
            delay(4)
        }
        return counter.get() - start < 20
    }

    /**
     * Window bounds on the half of the screen without the real pointer. A pointer over the window
     * hovers controls, and a hover shows a tooltip after a delay: that is input, not idle.
     */
    private fun awayFromPointer(): Rectangle {
        val screen = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
        val pointer = MouseInfo.getPointerInfo()?.location ?: Point(screen.x, screen.y)
        val width = minOf(WINDOW_WIDTH, screen.width / 2)
        val height = minOf(WINDOW_HEIGHT, screen.height)
        val x = if (pointer.x < screen.centerX) screen.x + screen.width - width else screen.x
        return Rectangle(x, screen.y, width, height)
    }

    /** Frames drawn so far, by window title. */
    private fun snapshot(): Map<String, Long> {
        val out = LinkedHashMap<String, Long>()
        for ((layer, counter) in counters) {
            val window = layerWindows[layer] ?: continue
            if (!window.isShowing) continue
            val name = title(window)
            out[name] = (out[name] ?: 0L) + counter.get()
        }
        return out
    }

    private fun hookWindows() {
        for (window in Window.getWindows()) {
            if (!window.isDisplayable) continue
            for (layer in layers(window)) {
                if (counters.containsKey(layer)) continue
                val original = layer.renderDelegate ?: continue
                val counter = AtomicLong()
                counters[layer] = counter
                layerWindows[layer] = window
                layer.renderDelegate = object : SkikoRenderDelegate {
                    override fun onRender(canvas: Canvas, width: Int, height: Int, nanoTime: Long) {
                        counter.incrementAndGet()
                        original.onRender(canvas, width, height, nanoTime)
                    }
                }
            }
        }
    }

    private fun layers(component: Component): List<SkiaLayer> = buildList {
        fun walk(c: Component) {
            if (c is SkiaLayer) add(c)
            if (c is Container) c.components.forEach(::walk)
        }
        walk(component)
    }

    private fun title(window: Window): String =
        ((window as? Frame)?.title ?: (window as? Dialog)?.title)?.takeIf(String::isNotBlank) ?: window.javaClass.simpleName

    private suspend fun <T> onEdt(block: () -> T): T {
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun storyWindow(): Window = Window.getWindows()
        .filter { it.isShowing && it is Frame && it.title.endsWith(" - Story") }
        .maxBy { it.width * it.height }

    private fun node(tag: String): AutomatorNode? = runCatching { automator.findOneByTestTag(tag) }.getOrNull()

    private suspend fun waitForTag(tag: String, timeoutMs: Long): AutomatorNode? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            automator.refreshWindows()
            node(tag)?.let { return it }
            delay(100)
        }
        return null
    }

    /** Sends the binding for [action] straight to the Story window's Compose canvas. */
    private fun pressOnStory(action: JewelAction) {
        val stroke = checkNotNull(StudioKeymap.Default.strokeFor(action)) { "${action.id} has no key binding" }
        var modifiers = 0
        if (stroke.ctrl) modifiers = modifiers or InputEvent.CTRL_DOWN_MASK
        if (stroke.meta) modifiers = modifiers or InputEvent.META_DOWN_MASK
        if (stroke.alt) modifiers = modifiers or InputEvent.ALT_DOWN_MASK
        if (stroke.shift) modifiers = modifiers or InputEvent.SHIFT_DOWN_MASK
        val code = stroke.key.nativeKeyCode
        SwingUtilities.invokeAndWait {
            val canvas = checkNotNull(keyListener(storyWindow())) { "The Story window has no key recipient" }
            val focus = KeyboardFocusManager.getCurrentKeyboardFocusManager()
            for (type in listOf(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED)) {
                focus.redispatchEvent(canvas, KeyEvent(canvas, type, System.currentTimeMillis(), modifiers, code, KeyEvent.CHAR_UNDEFINED))
            }
        }
    }

    private fun keyListener(component: Component): Component? {
        if (component.isShowing && component.isEnabled && component.keyListeners.isNotEmpty()) return component
        if (component !is Container) return null
        return component.components.firstNotNullOfOrNull(::keyListener)
    }

    private companion object {
        /** Long enough for every transient animation, and the loop clock's one second, to end. */
        const val SETTLE_MS = 3_000L
        const val WINDOW_WIDTH = 1280
        const val WINDOW_HEIGHT = 860
        const val POINTER_POLL_MS = 100L
    }
}
