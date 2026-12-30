package dev.sebastiano.ciacola.qa

import androidx.compose.ui.input.key.nativeKeyCode
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.core.ComposeAutomator
import dev.sebastiano.spectre.core.RobotDriver
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.Robot
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.io.File
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.jewel.foundation.shortcut.JewelAction

/**
 * The scenario of [PlayheadKeysSpectreTest]. It runs in its own JVM, because it starts the real
 * application (`main`), which reads system properties and ends with `exitProcess`.
 *
 * The test starts this JVM with the workspace properties on its command line. The only argument is
 * the Studio theme of the run (`dark` or `light`), which names the screenshots. The JVM exits with 0
 * when every check passes. Otherwise it prints the failure and exits with 1.
 */
object PlayheadKeysScenario {

    @JvmStatic
    fun main(args: Array<String>) {
        val theme = args.single()
        val failure = runCatching {
            runBlocking { withTimeout(SCENARIO_TIMEOUT) { PlayheadKeysRun(theme).run() } }
        }.exceptionOrNull()
        if (failure == null) {
            println(PASSED)
            exitProcess(0)
        }
        failure.printStackTrace(System.out)
        exitProcess(1)
    }

    /** The line the scenario prints when every check passes. */
    const val PASSED: String = "playhead-keys-scenario: passed"

    private val SCENARIO_TIMEOUT = 200.seconds
}

private class PlayheadKeysRun(private val theme: String) {

    private val robot = Robot()
    private val automator = ComposeAutomator.inProcess(robotDriver = RobotDriver())

    suspend fun run() {
        thread(name = "ciacola-main", isDaemon = true) { dev.sebastiano.ciacola.main(emptyArray()) }
        checkNotNull(waitForTag("ciacola-app-bar-mode", timeoutMs = 60_000)) { "Studio did not open" }
        SwingUtilities.invokeAndWait { studioWindow().setBounds(0, 30, 1500, 1000) }
        delay(1500)
        // The presentation warm-up notice covers the stage; pause it like a user would.
        waitForTag("ciacola-warmup-pause", timeoutMs = 3_000)?.let { click(it.centerOnScreen.x, it.centerOnScreen.y) }
        checkNotNull(waitForBreadcrumb { true }) { "No breadcrumb" }
        println("playhead-keys: windows at start: " + showingWindows().map { "${it.javaClass.simpleName} ${it.bounds}" })

        focusStage()
        press(StudioActions.Timeline)
        checkNotNull(waitForTag("ciacola-doc-timeline-panel", timeoutMs = 5_000)) { "The timeline did not open" }
        delay(800)
        goToSlide(2)

        // The stage: the arrows step the playhead, and the stage shows that it has the keyboard.
        focusTimeline()
        val stageEdgeUnfocused = edges(stageBounds())
        capture("stage-unfocused")
        focusStage()
        val stageEdgeFocused = edges(stageBounds())
        capture("stage-focused")
        val stageCue = difference(stageEdgeUnfocused, stageEdgeFocused)
        println("playhead-keys: stage edge change when it takes the keyboard: $stageCue")
        assertTrue(stageCue > EDGE_CHANGE, "The stage edge changes colour when the stage has the keyboard")
        assertArrowsMoveThePlayhead("the stage")

        // The timeline: the arrows step the playhead, and Space plays and pauses.
        val timelineEdgeUnfocused = edges(panelBounds())
        focusTimeline()
        val timelineEdgeFocused = edges(panelBounds())
        val timelineCue = difference(timelineEdgeUnfocused, timelineEdgeFocused)
        println("playhead-keys: timeline edge change when it takes the keyboard: $timelineCue")
        assertTrue(timelineCue > EDGE_CHANGE, "The timeline edge changes colour when the timeline has the keyboard")
        assertTrue(difference(stageEdgeFocused, edges(stageBounds())) > EDGE_CHANGE, "The stage loses its cue")
        capture("timeline-focused")
        assertArrowsMoveThePlayhead("the timeline")
        assertEquals("Play", playButton(), "The timeline starts paused")
        press(StudioActions.PlayPause)
        assertTrue(waitFor { playButton() == "Pause" }, "Space on the timeline starts playback")
        press(StudioActions.PlayPause)
        assertTrue(waitFor { playButton() == "Play" }, "Space on the timeline pauses playback")
        delay(600)

        // A text field in the inspector keeps the arrows.
        focusStage()
        press(StudioActions.RenameSlide)
        // The arrows below stay put only because the text field has them: with the stage still
        // focused they would move the playhead, as checked above.
        println("playhead-keys: focused text: ${focusedNodes().map { it.editableText }}")
        assertArrowsLeaveThePlayhead("typing in the inspector")
        press(StudioActions.Cancel)
        delay(400)

        // A popup keeps the arrows.
        focusStage()
        val windowsBefore = showingWindows()
        rightClickStageCorner()
        assertTrue(waitFor { showingWindows().size > windowsBefore.size }, "Right-clicking the stage opens its menu")
        println(
            "playhead-keys: popup windows: " + (showingWindows() - windowsBefore.toSet()).map {
                "${it.javaClass.simpleName} focusable=${it.focusableWindowState} focused=${it.isFocused} ${it.bounds}"
            },
        )
        capture("popup-open")
        assertArrowsLeaveThePlayhead("a popup menu")
        press(StudioActions.Cancel)
        delay(400)
    }

    private data class Location(val slide: Int, val count: Int, val build: Int)

    /** Where the playhead is: the breadcrumb, and the timeline's own time readout. */
    private data class Playhead(val location: Location?, val readout: String)

    private fun playhead(): Playhead {
        automator.refreshWindows()
        return Playhead(breadcrumb(), texts(node("ciacola-doc-timeline-playhead-readout")).joinToString(" "))
    }

    private suspend fun settledPlayhead(): Playhead {
        delay(900)
        return playhead()
    }

    private suspend fun assertArrowsMoveThePlayhead(where: String) {
        val start = settledPlayhead()
        press(StudioActions.PlayheadNextStep)
        val next = settledPlayhead()
        assertNotEquals(start, next, "→ on $where moves the playhead")
        press(StudioActions.PlayheadPreviousStep)
        assertEquals(start, settledPlayhead(), "← on $where moves the playhead back")
        println("playhead-keys: $where: $start -> $next -> back")
    }

    private suspend fun assertArrowsLeaveThePlayhead(where: String) {
        val start = settledPlayhead()
        press(StudioActions.PlayheadNextStep)
        press(StudioActions.PlayheadNextStep)
        assertEquals(start, settledPlayhead(), "→ while $where leaves the playhead alone")
        press(StudioActions.PlayheadPreviousStep)
        assertEquals(start, settledPlayhead(), "← while $where leaves the playhead alone")
        println("playhead-keys: $where: stays at $start")
    }

    private fun studioWindow(): Window = Window.getWindows()
        .filter { it.isShowing && it is Frame && it.title.endsWith(" - Story") }
        .maxBy { it.width * it.height }

    private fun showingWindows(): List<Window> = Window.getWindows().filter { it.isShowing }

    private fun node(tag: String): AutomatorNode? = runCatching { automator.findOneByTestTag(tag) }.getOrNull()

    private fun focusedNodes(): List<AutomatorNode> {
        automator.refreshWindows()
        return automator.allNodes().filter { it.isFocused }
    }

    private fun stageBounds(): Rectangle = checkNotNull(node("ciacola-review-stage")).boundsOnScreen

    /**
     * The pixels in a thin band around the four edges of [bounds], where the focus hairline is drawn.
     * Pixels are read in screen points, so one band covers the 1 dp line wherever it lands.
     */
    private fun edges(bounds: Rectangle): List<Int> {
        val screen = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
        val area = Rectangle(bounds.x - EDGE, bounds.y - EDGE, bounds.width + 2 * EDGE, bounds.height + 2 * EDGE)
            .intersection(screen)
        val image = robot.createScreenCapture(area)
        val pixels = mutableListOf<Int>()
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                val nearEdge = x < 2 * EDGE || y < 2 * EDGE || x >= image.width - 2 * EDGE || y >= image.height - 2 * EDGE
                if (nearEdge) pixels += image.getRGB(x, y)
            }
        }
        return pixels
    }

    /** The largest per-channel change among the edge pixels that changed most: the hairline. */
    private fun difference(a: List<Int>, b: List<Int>): Int {
        val changes = a.zip(b).map { (p, q) ->
            maxOf(
                Math.abs((p shr 16 and 255) - (q shr 16 and 255)),
                Math.abs((p shr 8 and 255) - (q shr 8 and 255)),
                Math.abs((p and 255) - (q and 255)),
            )
        }.sortedDescending()
        // The 200th largest change: a whole edge changes, not a few pixels of a cursor or a caret.
        return changes.getOrElse(EDGE_PIXELS) { 0 }
    }

    private fun panelBounds(): Rectangle = checkNotNull(node("ciacola-doc-timeline-panel")).boundsOnScreen

    private fun playButton(): String? {
        automator.refreshWindows()
        return node("ciacola-timeline-play")?.contentDescription
    }

    private suspend fun waitFor(timeoutMs: Long = 4_000, condition: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (condition()) return true
            delay(100)
        }
        return condition()
    }

    private suspend fun waitForTag(tag: String, timeoutMs: Long): AutomatorNode? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            automator.refreshWindows()
            node(tag)?.let { return it }
            delay(100)
        }
        return null
    }

    private fun texts(n: AutomatorNode?): List<String> = if (n == null) emptyList() else n.texts + n.children.flatMap(::texts)

    private fun breadcrumb(): Location? {
        automator.refreshWindows()
        val text = texts(node("ciacola-app-bar-breadcrumb")).joinToString(" ")
        val slide = BREADCRUMB.find(text) ?: return null
        val build = BUILD.find(text)?.groupValues?.get(1)?.toInt() ?: 1
        return Location(slide.groupValues[1].toInt(), slide.groupValues[2].toInt(), build)
    }

    private suspend fun waitForBreadcrumb(timeoutMs: Long = 30_000, accept: (Location) -> Boolean): Location? {
        val end = System.currentTimeMillis() + timeoutMs
        var last: Location? = null
        while (System.currentTimeMillis() < end) {
            last = breadcrumb()
            if (last != null && accept(last)) return last
            delay(100)
        }
        return last
    }

    /** An empty corner of the stage: takes the keyboard without selecting an element. */
    private suspend fun focusStage() {
        val stage = checkNotNull(waitForTag("ciacola-review-stage", timeoutMs = 5_000)).boundsOnScreen
        click(stage.x + 6, stage.y + stage.height - 6)
        press(StudioActions.Cancel)
        delay(300)
    }

    /** The empty area below the timeline's rows, at the left. */
    private suspend fun focusTimeline() {
        val panel = panelBounds()
        click(panel.x + 40, panel.y + panel.height - 12)
        delay(300)
    }

    private suspend fun rightClickStageCorner() {
        val stage = checkNotNull(node("ciacola-review-stage")).boundsOnScreen
        robot.mouseMove(stage.x + 6, stage.y + stage.height - 6)
        delay(120)
        robot.mousePress(InputEvent.BUTTON3_DOWN_MASK)
        delay(60)
        robot.mouseRelease(InputEvent.BUTTON3_DOWN_MASK)
        delay(600)
    }

    /** Steps the stage with the arrow keys to the first build of [slide]. */
    private suspend fun goToSlide(slide: Int) {
        focusStage()
        repeat(20) {
            val at = checkNotNull(breadcrumb()) { "No breadcrumb" }
            when {
                at.slide < slide -> press(StudioActions.PlayheadNextStep)
                at.slide > slide || at.build > 1 -> press(StudioActions.PlayheadPreviousStep)
                else -> {
                    delay(800)
                    return
                }
            }
            delay(900)
        }
        error("Could not reach slide $slide")
    }

    private suspend fun click(x: Int, y: Int) {
        robot.mouseMove(x, y)
        delay(120)
        robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
        delay(60)
        robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
        delay(250)
    }

    /** Presses the app's own binding for [action], read from the keymap the app uses. */
    private suspend fun press(action: JewelAction) {
        val stroke = checkNotNull(StudioKeymap.Default.strokeFor(action)) { "${action.id} has no key binding" }
        val modifiers = buildList {
            if (stroke.ctrl) add(KeyEvent.VK_CONTROL)
            if (stroke.meta) add(KeyEvent.VK_META)
            if (stroke.alt) add(KeyEvent.VK_ALT)
            if (stroke.shift) add(KeyEvent.VK_SHIFT)
        }
        modifiers.forEach {
            robot.keyPress(it)
            delay(30)
        }
        val code = stroke.key.nativeKeyCode
        robot.keyPress(code)
        delay(50)
        robot.keyRelease(code)
        modifiers.reversed().forEach {
            delay(20)
            robot.keyRelease(it)
        }
        delay(30)
    }

    /** The on-screen part of the Studio window, saved to `CIACOLA_SPECTRE_CAPTURE_DIR` when it is set. */
    private fun capture(name: String) {
        val dir = defaultSpectreCaptureDir() ?: return
        val window = studioWindow()
        val shown = Rectangle(window.locationOnScreen, window.size)
            .intersection(GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds)
        ImageIO.write(robot.createScreenCapture(shown), "png", File(dir, "playhead-keys-$theme-$name.png"))
    }

    private companion object {
        val BREADCRUMB = Regex("Slide (\\d+) of (\\d+)")
        val BUILD = Regex("Build Step (\\d+) of \\d+")

        /** How far outside and inside the bounds to look for the focus hairline, in points. */
        const val EDGE = 3

        /** How many edge pixels must change: far fewer than the hairline holds. */
        const val EDGE_PIXELS = 200

        /** The smallest change of colour that counts as the focus cue appearing or going away. */
        const val EDGE_CHANGE = 24
    }
}
