package dev.sebastiano.ciacola.qa

import androidx.compose.ui.input.key.nativeKeyCode
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.core.ComposeAutomator
import dev.sebastiano.spectre.core.RobotDriver
import dev.sebastiano.spectre.core.TextQuery
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.Robot
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.jewel.foundation.shortcut.JewelAction

/**
 * The scenario of [SlideCommandsShowTheirSlideSpectreTest]. It runs in its own JVM, because it starts
 * the real application (`main`), which reads system properties and ends with `exitProcess`.
 *
 * The test starts this JVM with the workspace properties (`user.dir`, `ciacola.home.dir`,
 * `ciacola.decks.dir`, `ciacola.deck`) on its command line. The only argument is the decks folder.
 * The JVM exits with 0 when every check passes. Otherwise it prints the failure and exits with 1.
 */
object SlideCommandsScenario {

    @JvmStatic
    fun main(args: Array<String>) {
        val decks = File(args.single())
        val failure = runCatching {
            runBlocking { withTimeout(SCENARIO_TIMEOUT) { SlideCommandsRun(decks).run() } }
        }.exceptionOrNull()
        if (failure == null) {
            println(PASSED)
            exitProcess(0)
        }
        failure.printStackTrace(System.out)
        exitProcess(1)
    }

    /** The line the scenario prints when every check passes. */
    const val PASSED: String = "slide-commands-scenario: passed"

    private val SCENARIO_TIMEOUT = 200.seconds
}

private class SlideCommandsRun(private val decks: File) {

    private val robot = Robot()
    private val automator = ComposeAutomator.inProcess(robotDriver = RobotDriver())

    suspend fun run() {
        thread(name = "ciacola-main", isDaemon = true) { dev.sebastiano.ciacola.main(emptyArray()) }
        checkNotNull(waitForTag("ciacola-app-bar-mode", timeoutMs = 60_000)) { "Studio did not open" }
        // Wide enough for the breadcrumb to show; parts may be off a small screen, which is fine for
        // reading the semantics. The stage's bottom-left corner stays on screen for the clicks.
        SwingUtilities.invokeAndWait { studioWindow().setBounds(0, 30, 1500, 1000) }
        delay(1500)
        // The presentation warm-up notice covers the stage; pause it like a user would.
        waitForTag("ciacola-warmup-pause", timeoutMs = 3_000)?.let { click(it.centerOnScreen.x, it.centerOnScreen.y) }
        val start = checkNotNull(waitForBreadcrumb { it.count == 75 }) { "No breadcrumb" }
        assertEquals(1, start.slide, "Studio opens on the first slide")

        // Insert Slide: shows the new, empty slide after the current one.
        goToSlide(2)
        val beforeInsert = captureStage("insert-before")
        press(StudioActions.InsertSlide)
        assertShows(slide = 3, count = 76, command = "Insert Slide")
        val afterInsert = captureStage("insert-after")
        assertTrue(stageDifference(beforeInsert, afterInsert) > 10.0, "The stage shows the new, empty slide")
        assertEquals(76, slideCount(), "Insert Slide saves the new slide")

        // Duplicate Slide: shows the copy, right after the original.
        goToSlide(2)
        press(StudioActions.DuplicateSlide)
        assertShows(slide = 3, count = 77, command = "Duplicate Slide")
        captureStage("duplicate-after")

        // Move Slide Down: keeps showing the moved slide.
        press(StudioActions.MoveSlideDown)
        assertShows(slide = 4, count = 77, command = "Move Slide Down")

        // Delete Slide: shows the slide that took its place.
        press(StudioActions.DeleteSlide)
        assertShows(slide = 4, count = 76, command = "Delete Slide")
        captureStage("delete-after")
    }

    private data class Location(val slide: Int, val count: Int, val build: Int)

    /** Waits until the breadcrumb, the timeline header and the stage agree on [slide], and stay so. */
    private suspend fun assertShows(slide: Int, count: Int, command: String) {
        val shown = waitForBreadcrumb(timeoutMs = 5_000) { it.slide == slide && it.count == count }
        assertEquals(Location(slide, count, 1), shown, "$command: the breadcrumb shows the slide it left behind")
        // A late stage-to-timeline sync used to move everything back to the previous slide.
        delay(1500)
        assertEquals(Location(slide, count, 1), breadcrumb(), "$command: the breadcrumb stays on that slide")
        assertEquals(slide, timelineSlide(), "$command: the timeline shows the same slide")
    }

    private fun studioWindow(): Window = Window.getWindows()
        .filter { it.isShowing && it is Frame && it.title.endsWith(" - Story") }
        .maxBy { it.width * it.height }

    /** The number of slides in the saved deck file (the count only, never slide content). */
    private fun slideCount(): Int {
        val file = File(decks, "${System.getProperty("ciacola.deck")}.deck.json")
        val root = kotlinx.serialization.json.Json.parseToJsonElement(file.readText())
        return (root as kotlinx.serialization.json.JsonObject)["slides"].let { it as kotlinx.serialization.json.JsonArray }.size
    }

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

    private fun texts(n: AutomatorNode?): List<String> = if (n == null) emptyList() else n.texts + n.children.flatMap(::texts)

    private fun breadcrumb(): Location? {
        automator.refreshWindows()
        val text = texts(node("ciacola-app-bar-breadcrumb")).joinToString(" ")
        val slide = BREADCRUMB.find(text) ?: return null
        val build = BUILD.find(text)?.groupValues?.get(1)?.toInt() ?: 1
        return Location(slide.groupValues[1].toInt(), slide.groupValues[2].toInt(), build)
    }

    /** The slide number in the timeline header, such as `0:03.700 · Slide 2 · 1/2`. */
    private fun timelineSlide(): Int? {
        automator.refreshWindows()
        return automator.findByText(TextQuery.substring(" · Slide ", false))
            .firstNotNullOfOrNull { TIMELINE.find(it.text.orEmpty())?.groupValues?.get(1)?.toInt() }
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

    /** Steps the stage with real arrow keys to the first build of [slide]. */
    private suspend fun goToSlide(slide: Int) {
        val stage = checkNotNull(waitForTag("ciacola-review-stage", timeoutMs = 5_000)).boundsOnScreen
        // An empty corner of the stage: takes the keyboard without selecting an element.
        click(stage.x + 6, stage.y + stage.height - 6)
        press(StudioActions.Cancel)
        repeat(20) {
            val at = checkNotNull(breadcrumb()) { "No breadcrumb" }
            when {
                at.slide < slide -> press(StudioActions.Advance)
                at.slide > slide || at.build > 1 -> press(StudioActions.GoBack)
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

    /**
     * Presses the app's own binding for [action], read from the keymap the app uses, so the test follows
     * any change to the binding and the host's primary modifier (⌘ on macOS, Ctrl elsewhere).
     */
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

    /** The on-screen part of the stage, saved to `CIACOLA_SPECTRE_CAPTURE_DIR` when it is set. */
    private fun captureStage(name: String): BufferedImage {
        val stage = checkNotNull(node("ciacola-review-stage")).boundsOnScreen
        val visible = stage.intersection(GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds)
        defaultSpectreCaptureDir()?.let { dir ->
            val window = studioWindow()
            val shown = Rectangle(window.locationOnScreen, window.size)
                .intersection(GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds)
            ImageIO.write(robot.createScreenCapture(shown), "png", File(dir, "slide-commands-$name.png"))
        }
        return robot.createScreenCapture(visible)
    }

    /** Mean absolute per-channel difference between two captures of the same region. */
    private fun stageDifference(a: BufferedImage, b: BufferedImage): Double {
        var sum = 0L
        var n = 0
        for (y in 0 until minOf(a.height, b.height) step 3) {
            for (x in 0 until minOf(a.width, b.width) step 3) {
                val p = a.getRGB(x, y)
                val q = b.getRGB(x, y)
                sum += Math.abs((p shr 16 and 255) - (q shr 16 and 255)) +
                    Math.abs((p shr 8 and 255) - (q shr 8 and 255)) +
                    Math.abs((p and 255) - (q and 255))
                n++
            }
        }
        return if (n == 0) 0.0 else sum.toDouble() / n
    }

    private companion object {
        val BREADCRUMB = Regex("Slide (\\d+) of (\\d+)")
        val BUILD = Regex("Build Step (\\d+) of \\d+")
        val TIMELINE = Regex("· Slide (\\d+) ·")
    }
}
