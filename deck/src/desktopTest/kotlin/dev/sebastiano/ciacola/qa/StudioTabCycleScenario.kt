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
 * The scenario of [StudioTabCycleSpectreTest]. It runs in its own JVM and starts the real application
 * (`main`), so every part of the Studio window composes as it does for a user. It drives the window
 * with synthetic key events only, so it never takes the screen or the keyboard.
 *
 * From the stage, it presses Tab until the keyboard comes to a stop it already visited, and then
 * does the same with Shift+Tab. The run fails when a walk does not come round, when it stays on one
 * stop (a trap), when a stop covers the whole window or shows no focus (an invisible stop), or when
 * an App Bar part is not exactly one stop. Shift+Tab must visit the same stops as Tab, in reverse.
 *
 * Arguments: the folder for the PNG crops. The JVM exits with 0 when every check passes.
 */
object StudioTabCycleScenario {

    @JvmStatic
    fun main(args: Array<String>) {
        val run = StudioTabCycleRun(File(args[0]))
        val failure = runCatching { runBlocking { withTimeout(200.seconds) { run.run() } } }.exceptionOrNull()
        run.results.forEach { (name, passed) -> println("tab-cycle: CHECK $name = ${if (passed) "PASS" else "FAIL"}") }
        if (failure == null && run.results.isNotEmpty() && run.results.all { it.second }) {
            println(PASSED)
            exitProcess(0)
        }
        failure?.printStackTrace(System.out)
        exitProcess(1)
    }

    const val PASSED: String = "studio-tab-cycle-scenario: passed"

    /** The App Bar's three Tab stops (#701), in Tab order. */
    val AppBarStops: List<String> = listOf("ciacola-app-bar-left", "ciacola-app-bar-mode", "ciacola-app-bar-right")
}

private class StudioTabCycleRun(private val shots: File) {

    private val automator = ComposeAutomator.inProcess(robotDriver = RobotDriver.synthetic())
    val results = mutableListOf<Pair<String, Boolean>>()

    /** One Tab stop: the node that holds the keyboard, or a focus target with no node of its own. */
    private data class Stop(
        val tag: String?,
        val label: String,
        val bounds: Rect,
        val windowSized: Boolean,
        val inside: String? = null,
        /** No node shows focus: a bare focus target holds the keyboard, with no name and no ring. */
        val hidden: Boolean = false,
    ) {
        /** The App Bar part this stop belongs to, if any. */
        val appBarPart: String?
            get() = listOfNotNull(tag, inside).firstOrNull { it in StudioTabCycleScenario.AppBarStops }

        override fun toString(): String =
            "${tag ?: "(untagged${inside?.let { " in $it" }.orEmpty()})"} $label [${bounds.left.roundToInt()},${bounds.top.roundToInt()} " +
                "${bounds.width.roundToInt()}x${bounds.height.roundToInt()}]${if (windowSized) " WINDOW-SIZED" else ""}"
    }

    private fun check(name: String, passed: Boolean, detail: String = "") {
        println("tab-cycle: $name -> ${if (passed) "pass" else "FAIL"} $detail")
        results += name to passed
    }

    suspend fun run() {
        thread(name = "ciacola-main", isDaemon = true) { dev.sebastiano.ciacola.main(emptyArray()) }
        checkNotNull(waitForTag("ciacola-app-bar-mode", timeoutMs = 60_000)) { "Studio did not open" }
        SwingUtilities.invokeAndWait {
            Window.getWindows().forEach { it.isAutoRequestFocus = false }
            storyWindow().setBounds(0, 30, 1500, 1000)
        }
        delay(1500)
        waitForTag("ciacola-warmup-pause", timeoutMs = 3_000)?.let { automator.click(it) }
        delay(500)

        val forward = walk(shift = false)
        val backward = walk(shift = true)
        forward.log()
        backward.log()

        for (walk in listOf(forward, backward)) {
            val cycle = walk.cycle
            check("${walk.name}: the walk comes round to a stop it visited", cycle != null, "after ${walk.stops.size} presses")
            if (cycle == null) continue
            check("${walk.name}: the keyboard moves on from every stop (no trap)", cycle.size > 1, "cycle=$cycle")
            check("${walk.name}: no stop covers the whole window", cycle.none { it.windowSized }, "${cycle.filter { it.windowSized }}")
            // The stage viewport (Easel's story navigation target, which the stage's focus hairline
            // marks) is a focus target with no node of its own, just before the stage itself. Any
            // other stop must be a node that shows focus.
            val hidden = cycle.indices.filter { cycle[it].hidden }
            val beforeStage = hidden.filter { cycle[(it + if (walk.name == "forward") 1 else cycle.size - 1) % cycle.size].tag == STAGE }
            check(
                "${walk.name}: every stop shows focus, but for the stage viewport",
                hidden.size <= 1 && hidden == beforeStage,
                "${hidden.map { cycle[it] }}",
            )
            check("${walk.name}: the stage is a stop", cycle.any { it.tag == STAGE }, "")
            for (part in StudioTabCycleScenario.AppBarStops) {
                check("${walk.name}: $part is one stop", cycle.count { it.appBarPart == part } == 1, "${cycle.map { it.appBarPart ?: it.tag }}")
            }
        }
        // The slide arrows over the stage hide by themselves two seconds after the last pointer event,
        // so one walk may pass them and the other not.
        fun Walk.lastingStops() = cycle.orEmpty().filterNot { it.tag.orEmpty().startsWith("easel-overlay-nav-") }
        val forwardCycle = forward.lastingStops()
        val backwardReversed = backward.lastingStops().reversed()
        check(
            "Shift+Tab visits the same stops as Tab, in reverse",
            forwardCycle.isNotEmpty() && forwardCycle.size == backwardReversed.size &&
                (forwardCycle + forwardCycle).windowed(forwardCycle.size).any { it == backwardReversed },
            "forward=$forwardCycle backward reversed=$backwardReversed",
        )
    }

    private class Walk(val name: String, val stops: List<Stop>, val cycle: List<Stop>?) {
        fun log() = stops.forEachIndexed { index, stop -> println("tab-cycle: $name ${index + 1} $stop") }
    }

    /**
     * From the stage, presses Tab (or Shift+Tab) until the keyboard comes to a stop it already
     * visited, or [MAX_PRESSES] times. The stops from that stop's first visit on are the cycle.
     */
    private suspend fun walk(shift: Boolean): Walk {
        val name = if (shift) "backward" else "forward"
        focusStage()
        println("tab-cycle: $name starts on ${focusedStop()}")
        val stops = mutableListOf<Stop>()
        repeat(MAX_PRESSES) {
            pressTab(shift)
            // A recovery that takes the keyboard back runs a frame or two after the press.
            delay(SETTLE_MS)
            val stop = focusedStop()
            if (stops.isEmpty()) crop("$name-1-app-bar", tagBounds("ciacola-studio-app-bar"), padding = 0)
            val part = stop.appBarPart
            if (part != null && stops.none { it.appBarPart == part }) crop("$name-$part", stop.bounds, padding = 8)
            val seen = stops.indexOf(stop)
            stops += stop
            if (seen >= 0) return Walk(name, stops, stops.subList(seen, stops.size - 1).toList())
        }
        return Walk(name, stops, null)
    }

    /** The node that holds the keyboard, in the unmerged tree of the Story window. */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun focusedStop(): Stop {
        var stop = Stop(null, "(nothing)", Rect.Zero, windowSized = false, hidden = true)
        SwingUtilities.invokeAndWait {
            val window = storyWindow() as ComposeWindow
            fun focused(node: SemanticsNode): SemanticsNode? =
                if (node.config.getOrNull(SemanticsProperties.Focused) == true) node else node.children.firstNotNullOfOrNull(::focused)
            val roots = window.semanticsOwners.map { it.unmergedRootSemanticsNode }
            val node = roots.firstNotNullOfOrNull(::focused) ?: run {
                stop = Stop(null, "(no node shows focus: ${activeFocusTarget(roots.first())})", Rect.Zero, windowSized = false, hidden = true)
                return@invokeAndWait
            }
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
            )
        }
        return stop
    }

    /**
     * Names the modifier node that holds the keyboard when no semantics node shows focus. This is
     * for the log only: it reads Compose internals, so it may stop working after an upgrade.
     */
    private fun activeFocusTarget(root: SemanticsNode): String = runCatching {
        fun call(target: Any, prefix: String): Any? =
            target.javaClass.methods.first { it.name.startsWith(prefix) && it.parameterCount == 0 }
                .also { it.isAccessible = true }.invoke(target)
        val owner = checkNotNull(call(root.layoutInfo, "getOwner"))
        val focusOwner = checkNotNull(call(owner, "getFocusOwner"))
        val active = call(focusOwner, "getActiveFocusTargetNode") ?: return@runCatching "none"
        (active as androidx.compose.ui.Modifier.Node).node.javaClass.simpleName
    }.getOrElse { "unknown" }

    /** The bounds of the node with [tag], in window pixels. */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun tagBounds(tag: String): Rect {
        var bounds = Rect.Zero
        SwingUtilities.invokeAndWait {
            fun find(node: SemanticsNode): SemanticsNode? =
                if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) node else node.children.firstNotNullOfOrNull(::find)
            val window = storyWindow() as ComposeWindow
            bounds = window.semanticsOwners.firstNotNullOfOrNull { find(it.unmergedRootSemanticsNode) }?.boundsInWindow ?: Rect.Zero
        }
        return bounds
    }

    /** Saves a crop of the Story window around [area] (in window coordinates, in pixels). */
    private suspend fun crop(name: String, area: Rect, padding: Int) {
        val window = storyWindow() as ComposeWindow
        val image = screenshot(window)
        // Semantics bounds are in pixels already; the screenshot is in device pixels too.
        val left = (area.left.roundToInt() - padding).coerceIn(0, image.width - 1)
        val top = (area.top.roundToInt() - padding).coerceIn(0, image.height - 1)
        val right = (area.right.roundToInt() + padding).coerceIn(left + 1, image.width)
        val bottom = (area.bottom.roundToInt() + padding).coerceIn(top + 1, image.height)
        shots.mkdirs()
        val file = File(shots, "tab-cycle-$name.png")
        ImageIO.write(image.getSubimage(left, top, right - left, bottom - top), "png", file)
        println("tab-cycle: EVIDENCE ${file.absolutePath}")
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

    /** Gives the stage the keyboard without selecting an element. */
    private suspend fun focusStage() {
        val stage = checkNotNull(waitForTag("ciacola-review-stage", timeoutMs = 5_000))
        automator.focusWindow(stage)
        automator.click(stage)
        delay(200)
        automator.pressKey(KeyEvent.VK_ESCAPE, 0)
        delay(300)
    }

    /**
     * Sends Tab (or Shift+Tab) straight to the Story window's Compose canvas, as macOS sends keys to
     * the key window. The test app never becomes the active app.
     */
    private fun pressTab(shift: Boolean) {
        val modifiers = if (shift) InputEvent.SHIFT_DOWN_MASK else 0
        SwingUtilities.invokeAndWait {
            val canvas = checkNotNull(keyListener(storyWindow())) { "The Story window has no key recipient" }
            val focus = KeyboardFocusManager.getCurrentKeyboardFocusManager()
            val now = System.currentTimeMillis()
            focus.redispatchEvent(canvas, KeyEvent(canvas, KeyEvent.KEY_PRESSED, now, modifiers, KeyEvent.VK_TAB, '\t'))
            focus.redispatchEvent(canvas, KeyEvent(canvas, KeyEvent.KEY_TYPED, now, modifiers, KeyEvent.VK_UNDEFINED, '\t'))
            focus.redispatchEvent(canvas, KeyEvent(canvas, KeyEvent.KEY_RELEASED, now, modifiers, KeyEvent.VK_TAB, '\t'))
        }
    }

    private fun keyListener(component: Component): Component? {
        if (component.isShowing && component.isEnabled && component.keyListeners.isNotEmpty()) return component
        if (component !is Container) return null
        return component.components.firstNotNullOfOrNull(::keyListener)
    }

    private companion object {
        const val MAX_PRESSES = 60
        const val SETTLE_MS = 400L
        const val STAGE = "ciacola-review-stage"
    }
}
