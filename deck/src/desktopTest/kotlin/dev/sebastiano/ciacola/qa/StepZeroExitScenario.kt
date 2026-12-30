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
import kotlin.math.abs
import kotlin.system.exitProcess
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.jewel.foundation.shortcut.JewelAction

/**
 * The scenario of [StepZeroExitSpectreTest], in its own JVM because it starts the real application.
 * The only argument is the decks folder. Exits with 0 when every check passes.
 */
object StepZeroExitScenario {

    @JvmStatic
    fun main(args: Array<String>) {
        val decks = File(args.single())
        val failure = runCatching { runBlocking { withTimeout(200.seconds) { StepZeroExitRun(decks).run() } } }.exceptionOrNull()
        if (failure == null) {
            println(PASSED)
            exitProcess(0)
        }
        failure.printStackTrace(System.out)
        exitProcess(1)
    }

    const val PASSED: String = "step-zero-exit-scenario: passed"
    const val NODE: String = "k"
}

private class StepZeroExitRun(private val decks: File) {

    private val robot = Robot()
    private val automator = ComposeAutomator.inProcess(robotDriver = RobotDriver())
    private val node = StepZeroExitScenario.NODE


    suspend fun run() {
        thread(name = "ciacola-main", isDaemon = true) { dev.sebastiano.ciacola.main(emptyArray()) }
        checkNotNull(waitForTag("ciacola-app-bar-mode", timeoutMs = 60_000)) { "Studio did not open" }
        SwingUtilities.invokeAndWait { studioWindow().setBounds(0, 30, 1500, 1000) }
        delay(1500)
        waitForTag("ciacola-warmup-pause", timeoutMs = 3_000)?.let { click(it.centerOnScreen.x, it.centerOnScreen.y) }
        goTo(slide = 2, build = 1)
        // Expand the timeline tracks with the app's own key.
        press(StudioActions.Timeline)
        delay(1200)
        captureWindow("slide-2")
        println("step-zero-exit: at ${breadcrumb()}, tracks " + automator.allNodes().mapNotNull { it.testTag }.filter { it.startsWith("ciacola-doc-track") })
        // Before: the first exit is its own click (step 1). The bars sit inside the row's merged
        // semantics, so the scenario finds them by their colour along the element's row.
        val rowTag = "ciacola-doc-track-row-doc:s2:b0:$node:0"
        val row = checkNotNull(waitForTag(rowTag, timeoutMs = 10_000)) { "No timeline row for the element" }.boundsOnScreen
        val before = barSegments(row)
        println("step-zero-exit: bars before $before")
        assertEquals(4, before.size, "Four bars on the element's row before the edit: $before")
        captureRow("timeline-before", row)
        click((before[1].first + before[1].last) / 2, row.y + row.height / 2)
        delay(800)
        captureWindow("exit-selected")
        val after = checkNotNull(waitForText("After previous", timeoutMs = 10_000)) { "No Start control in the Animate pane" }
        click(after.centerOnScreen.x, after.centerOnScreen.y)
        delay(1500)

        // After: still one row, still four bars; the exit now starts right where the enter ends.
        val rowAfter = checkNotNull(waitForTag(rowTag, timeoutMs = 10_000)) { "The element's row is gone" }.boundsOnScreen
        val segments = barSegments(rowAfter)
        println("step-zero-exit: bars after $segments")
        captureRow("timeline-after", rowAfter)
        assertEquals(4, segments.size, "The exit keeps its bar on the element's row: $segments")
        assertTrue(segments[1].first - segments[0].last in 0..6, "The exit starts where the enter ends: $segments")
        assertTrue(before[1].first - segments[1].first > 20, "The exit moved into the slide's arrival: $before -> $segments")
        assertEquals(listOf(0, 0, 1, 2), savedBeats(), "The edit is saved: enter and exit on step 0, then the second lifecycle")

        val region = stageRegion()
        // Playback: leave the slide, then arrive with a real key and sample the stage.
        goTo(slide = 1, build = 1)
        val background = luminance(robot.createScreenCapture(region))
        press(StudioActions.Advance)
        val samples = ArrayList<Pair<Long, BufferedImage>>()
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < 4_500) {
            samples += (System.currentTimeMillis() - t0) to robot.createScreenCapture(region)
            delay(30)
        }
        val curve = samples.map { (t, img) -> t to luminance(img) - background }
        println("step-zero-exit: luminance over the arrival " + curve.joinToString { (t, l) -> "$t:${"%.1f".format(l)}" })
        val peak = curve.indices.maxBy { curve[it].second }
        val peakLevel = curve[peak].second
        assertTrue(peakLevel > 4.0, "The text shows during the entrance (peak ${"%.1f".format(peakLevel)})")
        val end = curve.last().second
        assertTrue(end < peakLevel * 0.15, "The text is gone once the entrance ends ($end vs peak $peakLevel)")
        val midExit = (peak until curve.size).firstOrNull { curve[it].second in peakLevel * 0.25..peakLevel * 0.75 }
        assertNotNull(midExit, "Frames between shown and gone: the exit animates instead of popping")
        val midEnter = (0 until peak).lastOrNull { curve[it].second in peakLevel * 0.25..peakLevel * 0.75 }
        save("stage-mid-exit", samples[midExit].second)
        save("stage-peak", samples[peak].second)
        midEnter?.let { save("stage-mid-enter", samples[it].second) }
        save("stage-end", samples.last().second)
        assertEquals(Location(2, 1), breadcrumb(), "The arrival rests on the slide's first build")

        // Forward and backward: the next click brings the text back, going back hides it again.
        press(StudioActions.Advance)
        delay(1500)
        assertEquals(Location(2, 2), breadcrumb())
        assertTrue(luminance(robot.createScreenCapture(region)) - background > peakLevel * 0.6, "The second enter shows the text")
        press(StudioActions.GoBack)
        delay(1500)
        assertEquals(Location(2, 1), breadcrumb())
        assertTrue(luminance(robot.createScreenCapture(region)) - background < peakLevel * 0.15, "Back on step 0 the text is gone")
        press(StudioActions.GoBack)
        delay(1500)
        assertEquals(1, breadcrumb()?.slide, "Going back leaves the slide")
    }

    private data class Location(val slide: Int, val build: Int)

    private fun studioWindow(): Window = Window.getWindows()
        .filter { it.isShowing && it is Frame && it.title.endsWith(" - Story") }
        .maxBy { it.width * it.height }

    /** The beats of the node's builds in the saved deck file. */
    private fun savedBeats(): List<Int> {
        val file = File(decks, "${System.getProperty("ciacola.deck")}.deck.json")
        repeat(30) {
            val root = Json.parseToJsonElement(file.readText()) as JsonObject
            val slide = (root["slides"] as JsonArray).map { it as JsonObject }.single { it["id"]!!.jsonPrimitive.content == "s2" }
            val n = (slide["nodes"] as JsonArray).map { it as JsonObject }.single { it["id"]!!.jsonPrimitive.content == node }
            val beats = (n["builds"] as JsonArray).map { (it as JsonObject)["beat"]?.jsonPrimitive?.content?.toInt() ?: 0 }
            if (beats == listOf(0, 0, 1, 2)) return beats
            Thread.sleep(200)
        }
        return emptyList()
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

    private suspend fun waitForText(text: String, timeoutMs: Long): AutomatorNode? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            automator.refreshWindows()
            automator.findByText(TextQuery.substring(text, false)).firstOrNull { it.text == text || it.texts.contains(text) }?.let { return it }
            delay(100)
        }
        return null
    }

    private fun texts(n: AutomatorNode?): List<String> = if (n == null) emptyList() else n.texts + n.children.flatMap(::texts)

    private fun breadcrumb(): Location? {
        automator.refreshWindows()
        val text = texts(node("ciacola-app-bar-breadcrumb")).joinToString(" ")
        val slide = Regex("Slide (\\d+) of (\\d+)").find(text) ?: return null
        val build = Regex("Build Step (\\d+) of \\d+").find(text)?.groupValues?.get(1)?.toInt() ?: 1
        return Location(slide.groupValues[1].toInt(), build)
    }

    /** Steps the stage with real arrow keys to [build] of [slide]. */
    private suspend fun goTo(slide: Int, build: Int) {
        val stage = checkNotNull(waitForTag("ciacola-review-stage", timeoutMs = 5_000)).boundsOnScreen
        click(stage.x + 6, stage.y + stage.height - 6)
        press(StudioActions.Cancel)
        repeat(20) {
            val at = checkNotNull(breadcrumb()) { "No breadcrumb" }
            when {
                at.slide < slide || (at.slide == slide && at.build < build) -> press(StudioActions.Advance)
                at.slide > slide || at.build > build -> press(StudioActions.GoBack)
                else -> {
                    delay(2500)
                    return
                }
            }
            delay(2500)
        }
        error("Could not reach slide $slide, build $build")
    }

    /** The text's own box on the stage. */
    private fun stageRegion(): Rectangle {
        val box = checkNotNull(node("doc-node-$node")) { "The text is not on the stage" }.boundsOnScreen
        return box.intersection(GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds)
    }

    private fun luminance(img: BufferedImage): Double {
        var sum = 0L
        var n = 0
        for (y in 0 until img.height step 2) {
            for (x in 0 until img.width step 2) {
                val p = img.getRGB(x, y)
                sum += (p shr 16 and 255) * 299 + (p shr 8 and 255) * 587 + (p and 255) * 114
                n++
            }
        }
        return if (n == 0) 0.0 else sum / 1000.0 / n
    }

    /** Screen x ranges of the bars drawn along the middle of [row], left to right. */
    private fun barSegments(row: Rectangle): List<IntRange> {
        val line = Rectangle(row.x, row.y + row.height / 2, row.width, 1)
        val img = robot.createScreenCapture(line)
        val out = ArrayList<IntRange>()
        var start = -1
        for (i in 0..img.width) {
            val bar = i < img.width && img.getRGB(i, 0).let { p ->
                val r = p shr 16 and 255
                val g = p shr 8 and 255
                val b = p and 255
                b > 110 && b - r > 25 && b - g > 10
            }
            if (bar && start < 0) start = i
            if (!bar && start >= 0) {
                if (i - start >= 3) out += (line.x + start * line.width / img.width)..(line.x + (i - 1) * line.width / img.width)
                start = -1
            }
        }
        return out
    }

    private fun captureRow(name: String, b: Rectangle) {
        val window = studioWindow()
        val row = Rectangle(window.x, b.y - 30, window.width, b.height + 60)
            .intersection(GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds)
        save(name, robot.createScreenCapture(row))
        val shown = Rectangle(window.locationOnScreen, window.size).intersection(GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds)
        save("$name-window", robot.createScreenCapture(shown))
    }

    private fun captureWindow(name: String) {
        val window = studioWindow()
        val shown = Rectangle(window.locationOnScreen, window.size).intersection(GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds)
        save(name, robot.createScreenCapture(shown))
    }

    private fun save(name: String, img: BufferedImage) {
        defaultSpectreCaptureDir()?.let { ImageIO.write(img, "png", File(it, "step-zero-exit-$name.png")) }
    }

    private suspend fun click(x: Int, y: Int) {
        robot.mouseMove(x, y)
        delay(120)
        robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
        delay(60)
        robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
        delay(400)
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
}
