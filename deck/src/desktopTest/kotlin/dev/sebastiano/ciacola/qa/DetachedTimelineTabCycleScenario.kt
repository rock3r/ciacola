@file:OptIn(ComposeToolingApi::class)

package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.tooling.ComposeToolingApi
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.core.ComposeAutomator
import dev.sebastiano.spectre.core.RobotDriver
import java.awt.Component
import java.awt.Container
import java.awt.Frame
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.io.File
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.math.roundToInt
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * The scenario of [DetachedTimelineTabCycleSpectreTest]. It runs in its own JVM and starts the real
 * application (`main`). It opens the detached timeline window with `F6`, then walks that window
 * with Tab and with Shift+Tab, as [StudioTabCycleScenario] walks the Story window.
 *
 * Spectre's in-process automator sends its key presses to the Story window only. This scenario
 * does not use it for keys: it hands each key event straight to the Compose canvas of the window
 * it walks, as macOS sends keys to the key window. So it can drive the detached window, and the
 * test app never becomes the active app.
 *
 * The run fails when a walk does not come round, when it stays on one stop (a trap), when a stop
 * covers the whole window, or when a stop shows no focus (an invisible stop). Shift+Tab must visit
 * the same stops as Tab, in reverse.
 *
 * Arguments: the folder for the PNG crops. The JVM exits with 0 when every check passes.
 */
object DetachedTimelineTabCycleScenario {

    @JvmStatic
    fun main(args: Array<String>) {
        val run = DetachedTimelineTabCycleRun(File(args[0]))
        val failure = runCatching { runBlocking { withTimeout(200.seconds) { run.run() } } }.exceptionOrNull()
        run.results.forEach { (name, passed) -> println("detached-tab: CHECK $name = ${if (passed) "PASS" else "FAIL"}") }
        if (failure == null && run.results.isNotEmpty() && run.results.all { it.second }) {
            println(PASSED)
            exitProcess(0)
        }
        failure?.printStackTrace(System.out)
        exitProcess(1)
    }

    const val PASSED: String = "detached-timeline-tab-cycle-scenario: passed"
}

private class DetachedTimelineTabCycleRun(private val shots: File) {

    private val automator = ComposeAutomator.inProcess(robotDriver = RobotDriver.synthetic())
    val results = mutableListOf<Pair<String, Boolean>>()

    /** One Tab stop: the node that shows focus, or nothing when a bare focus target holds the keyboard. */
    private data class Stop(
        val tag: String?,
        val label: String,
        val bounds: Rect,
        val windowSized: Boolean,
        val hidden: Boolean,
        val inside: String? = null,
    ) {
        override fun toString(): String =
            "${tag ?: "(untagged${inside?.let { " in $it" }.orEmpty()})"} $label [${bounds.left.roundToInt()},${bounds.top.roundToInt()} " +
                "${bounds.width.roundToInt()}x${bounds.height.roundToInt()}]" +
                (if (windowSized) " WINDOW-SIZED" else "") + (if (hidden) " NO-FOCUS-SHOWN" else "")
    }

    private fun check(name: String, passed: Boolean, detail: String = "") {
        println("detached-tab: $name -> ${if (passed) "pass" else "FAIL"} $detail")
        results += name to passed
    }

    suspend fun run() {
        thread(name = "ciacola-main", isDaemon = true) { dev.sebastiano.ciacola.main(emptyArray()) }
        checkNotNull(waitForTag("ciacola-app-bar-mode", timeoutMs = 60_000)) { "Studio did not open" }
        SwingUtilities.invokeAndWait {
            Window.getWindows().forEach { it.isAutoRequestFocus = false }
            storyWindow().setBounds(0, 30, 1500, 900)
        }
        delay(1500)
        waitForTag("ciacola-warmup-pause", timeoutMs = 3_000)?.let { automator.click(it) }
        delay(500)

        // F6 detaches the timeline into its own window, as the user does it.
        val stage = checkNotNull(waitForTag("ciacola-review-stage", timeoutMs = 5_000))
        automator.focusWindow(stage)
        automator.click(stage)
        delay(200)
        automator.pressKey(KeyEvent.VK_ESCAPE, 0)
        delay(300)
        pressKey(storyWindow(), KeyEvent.VK_F6, 0)
        val detached = waitForDetachedWindow(timeoutMs = 10_000)
        check("F6 opens the detached timeline window", detached != null)
        if (detached == null) return
        SwingUtilities.invokeAndWait {
            detached.isAutoRequestFocus = false
            detached.setBounds(0, 40, 1300, 520)
        }
        delay(1500)

        val opening = focusedStop(detached)
        println("detached-tab: the window opens on $opening")
        crop(detached, "0-window-on-open", null, padding = 0)

        val forward = walk(detached, shift = false)
        val backward = walk(detached, shift = true)
        forward.log()
        backward.log()

        for (walk in listOf(forward, backward)) {
            val cycle = walk.cycle
            check("${walk.name}: the walk comes round to a stop it visited", cycle != null, "after ${walk.stops.size} presses")
            if (cycle == null) continue
            check("${walk.name}: the keyboard moves on from every stop (no trap)", cycle.size > 1, "cycle=$cycle")
            check("${walk.name}: no stop covers the whole window", cycle.none { it.windowSized }, "${cycle.filter { it.windowSized }}")
            check("${walk.name}: every stop shows focus", cycle.none { it.hidden }, "${cycle.filter { it.hidden }}")
            check(
                "${walk.name}: the Dock in Main Window button is a stop",
                cycle.any { it.tag == DOCK_BUTTON || it.inside == DOCK_BUTTON },
                "${cycle.map { it.tag }}",
            )
        }
        val forwardCycle = forward.cycle.orEmpty()
        val backwardReversed = backward.cycle.orEmpty().reversed()
        check(
            "Shift+Tab visits the same stops as Tab, in reverse",
            forwardCycle.isNotEmpty() && forwardCycle.size == backwardReversed.size &&
                (forwardCycle + forwardCycle).windowed(forwardCycle.size).any { it == backwardReversed },
            "forward=$forwardCycle backward reversed=$backwardReversed",
        )
    }

    private class Walk(val name: String, val stops: List<Stop>, val cycle: List<Stop>?) {
        fun log() = stops.forEachIndexed { index, stop -> println("detached-tab: $name ${index + 1} $stop") }
    }

    /**
     * Presses Tab (or Shift+Tab) in [window] until the keyboard comes to a stop it already visited, or
     * [MAX_PRESSES] times. The stops from that stop's first visit on are the cycle.
     */
    private suspend fun walk(window: ComposeWindow, shift: Boolean): Walk {
        val name = if (shift) "backward" else "forward"
        println("detached-tab: $name starts on ${focusedStop(window)}")
        val stops = mutableListOf<Stop>()
        repeat(MAX_PRESSES) { press ->
            pressKey(window, KeyEvent.VK_TAB, if (shift) InputEvent.SHIFT_DOWN_MASK else 0)
            // A recovery that takes the keyboard back runs a frame or two after the press.
            delay(SETTLE_MS)
            val stop = focusedStop(window)
            val seen = stops.indexOf(stop)
            if (seen < 0 && press < MAX_CROPS) {
                val area = stop.bounds.takeUnless { stop.hidden || stop.windowSized }
                crop(window, "$name-${press + 1}-${stop.tag ?: "untagged"}", area, padding = 8)
            }
            stops += stop
            if (seen >= 0) return Walk(name, stops, stops.subList(seen, stops.size - 1).toList())
        }
        return Walk(name, stops, null)
    }

    /** The node that shows focus in [window], in its unmerged tree. */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun focusedStop(window: ComposeWindow): Stop {
        var stop = Stop(null, "(no node shows focus)", Rect.Zero, windowSized = false, hidden = true)
        SwingUtilities.invokeAndWait {
            fun focused(node: SemanticsNode): SemanticsNode? =
                if (node.config.getOrNull(SemanticsProperties.Focused) == true) node else node.children.firstNotNullOfOrNull(::focused)
            val roots = window.semanticsOwners.map { it.unmergedRootSemanticsNode }
            val node = roots.firstNotNullOfOrNull(::focused) ?: return@invokeAndWait
            val root = roots.first().boundsInWindow
            val bounds = node.boundsInWindow
            val label = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
                ?: node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
                ?: ""
            fun taggedAncestor(n: SemanticsNode?): String? =
                n?.let { it.config.getOrNull(SemanticsProperties.TestTag) ?: taggedAncestor(it.parent) }
            stop = Stop(
                inside = taggedAncestor(node.parent),
                tag = node.config.getOrNull(SemanticsProperties.TestTag),
                label = label,
                bounds = bounds,
                windowSized = bounds.width >= root.width * 0.9f && bounds.height >= root.height * 0.9f,
                hidden = false,
            )
        }
        return stop
    }

    /** Saves a crop of [window] around [area] (window pixels), or the whole window when [area] is `null`. */
    private suspend fun crop(window: ComposeWindow, name: String, area: Rect?, padding: Int) {
        val image = screenshot(window)
        val left = ((area?.left?.roundToInt() ?: 0) - padding).coerceIn(0, image.width - 1)
        val top = ((area?.top?.roundToInt() ?: 0) - padding).coerceIn(0, image.height - 1)
        val right = ((area?.right?.roundToInt() ?: image.width) + padding).coerceIn(left + 1, image.width)
        val bottom = ((area?.bottom?.roundToInt() ?: image.height) + padding).coerceIn(top + 1, image.height)
        shots.mkdirs()
        val file = File(shots, "detached-tab-$name.png")
        ImageIO.write(image.getSubimage(left, top, right - left, bottom - top), "png", file)
        println("detached-tab: EVIDENCE ${file.absolutePath}")
    }

    private fun storyWindow(): Window = Window.getWindows()
        .filter { it.isShowing && it is Frame && it.title.endsWith(" - Story") }
        .maxBy { it.width * it.height }

    /** The showing window, other than the Story window, that holds the timeline. */
    @OptIn(ExperimentalComposeUiApi::class)
    private suspend fun waitForDetachedWindow(timeoutMs: Long): ComposeWindow? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            var found: ComposeWindow? = null
            SwingUtilities.invokeAndWait {
                val story = storyWindow()
                found = Window.getWindows().filterIsInstance<ComposeWindow>().firstOrNull { window ->
                    window !== story && window.isShowing && window.semanticsOwners.any { hasTag(it.unmergedRootSemanticsNode, PANEL) }
                }
            }
            found?.let { return it }
            delay(100)
        }
        return null
    }

    private fun hasTag(node: SemanticsNode, tag: String): Boolean =
        node.config.getOrNull(SemanticsProperties.TestTag) == tag || node.children.any { hasTag(it, tag) }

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

    /** Sends one key straight to the Compose canvas of [window], with no need for it to be the key window. */
    private fun pressKey(window: Window, keyCode: Int, modifiers: Int) {
        val char = if (keyCode == KeyEvent.VK_TAB) '\t' else KeyEvent.CHAR_UNDEFINED
        SwingUtilities.invokeAndWait {
            val canvas = checkNotNull(keyListener(window)) { "The window '${(window as? Frame)?.title}' has no key recipient" }
            val focus = KeyboardFocusManager.getCurrentKeyboardFocusManager()
            val now = System.currentTimeMillis()
            focus.redispatchEvent(canvas, KeyEvent(canvas, KeyEvent.KEY_PRESSED, now, modifiers, keyCode, char))
            if (char != KeyEvent.CHAR_UNDEFINED) {
                focus.redispatchEvent(canvas, KeyEvent(canvas, KeyEvent.KEY_TYPED, now, modifiers, KeyEvent.VK_UNDEFINED, char))
            }
            focus.redispatchEvent(canvas, KeyEvent(canvas, KeyEvent.KEY_RELEASED, now, modifiers, keyCode, char))
        }
    }

    private fun keyListener(component: Component): Component? {
        if (component.isShowing && component.isEnabled && component.keyListeners.isNotEmpty()) return component
        if (component !is Container) return null
        return component.components.firstNotNullOfOrNull(::keyListener)
    }

    private companion object {
        const val MAX_PRESSES = 60
        const val MAX_CROPS = 24
        const val SETTLE_MS = 400L
        const val PANEL = "ciacola-doc-timeline-panel"
        const val DOCK_BUTTON = "ciacola-timeline-dock-in-main-window"
    }
}
