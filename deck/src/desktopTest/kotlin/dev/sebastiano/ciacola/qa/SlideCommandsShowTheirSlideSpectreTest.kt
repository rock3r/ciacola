package dev.sebastiano.ciacola.qa

import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.core.ComposeAutomator
import dev.sebastiano.spectre.core.RobotDriver
import dev.sebastiano.spectre.core.TextQuery
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.Robot
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Assume.assumeTrue

/**
 * The slide commands show the slide they leave behind, on the stage, in the timeline and in the
 * breadcrumb. Insert Slide and Duplicate Slide used to change the slide count while the whole Studio
 * stayed on the previous slide: the edit rebuilt the stage's animatic, and the seek to the new slide
 * went to the animatic that was being replaced.
 *
 * This test starts the real application (`main`) on a copy of the `jewel-talk-2024` deck and drives
 * it with real keyboard and mouse input from [Robot], because the synthetic events of the QA harness
 * did not show the bug. Real input needs a real, focusable app window, so the test runs only with
 * `-Pciacola.sckRecording=true` (which turns off `apple.awt.UIElement`), and it takes over the
 * screen while it runs:
 *
 * ```bash
 * ./gradlew :deck:spectreTest --tests '*SlideCommandsShowTheirSlideSpectreTest*' -Pciacola.sckRecording=true
 * ```
 *
 * Set `CIACOLA_SPECTRE_CAPTURE_DIR` to save a screenshot after each command.
 */
class SlideCommandsShowTheirSlideSpectreTest {

    private val robot by lazy { Robot() }
    private lateinit var automator: ComposeAutomator

    @Test
    fun insertDuplicateMoveAndDeleteShowTheSlideTheyLeaveBehind(): Unit = runSpectreTest(timeout = 300.seconds) {
        assumeTrue(
            "Needs real input: run with -Pciacola.sckRecording=true",
            System.getProperty("apple.awt.UIElement") == "false" && !GraphicsEnvironment.isHeadless(),
        )
        val decks = prepareWorkspace()
        automator = ComposeAutomator.inProcess(robotDriver = RobotDriver())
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
        key(KeyEvent.VK_N, KeyEvent.VK_META, KeyEvent.VK_SHIFT)
        assertShows(slide = 3, count = 76, command = "Insert Slide")
        val afterInsert = captureStage("insert-after")
        assertTrue(stageDifference(beforeInsert, afterInsert) > 10.0, "The stage shows the new, empty slide")
        assertEquals(76, slideCount(decks), "Insert Slide saves the new slide")

        // Duplicate Slide: shows the copy, right after the original.
        goToSlide(2)
        key(KeyEvent.VK_D, KeyEvent.VK_META, KeyEvent.VK_SHIFT)
        assertShows(slide = 3, count = 77, command = "Duplicate Slide")
        captureStage("duplicate-after")

        // Move Slide Down: keeps showing the moved slide.
        key(KeyEvent.VK_DOWN, KeyEvent.VK_META, KeyEvent.VK_ALT)
        assertShows(slide = 4, count = 77, command = "Move Slide Down")

        // Delete Slide: shows the slide that took its place.
        key(KeyEvent.VK_BACK_SPACE, KeyEvent.VK_META, KeyEvent.VK_SHIFT)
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

    private fun prepareWorkspace(): File {
        val root = Files.createTempDirectory("slide-commands").toFile()
        File(root, "settings.gradle.kts").writeText("// Marks the workspace root.\n")
        val decks = File(root, "decks").apply { mkdirs() }
        val source = File("src/desktopMain/resources/decks").absoluteFile
        File(source, "$DECK.deck.json").copyTo(File(decks, "$DECK.deck.json"))
        File(source, "$DECK.assets").copyRecursively(File(decks, "$DECK.assets"))
        System.setProperty("user.dir", root.path)
        System.setProperty("ciacola.home.dir", File(root, "home").path)
        System.setProperty("ciacola.decks.dir", decks.path)
        System.setProperty("ciacola.deck", DECK)
        return decks
    }

    /** The number of slides in the saved deck file (the count only, never slide content). */
    private fun slideCount(decks: File): Int {
        val root = kotlinx.serialization.json.Json.parseToJsonElement(File(decks, "$DECK.deck.json").readText())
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
        key(KeyEvent.VK_ESCAPE)
        repeat(20) {
            val at = checkNotNull(breadcrumb()) { "No breadcrumb" }
            when {
                at.slide < slide -> key(KeyEvent.VK_RIGHT)
                at.slide > slide || at.build > 1 -> key(KeyEvent.VK_LEFT)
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

    private suspend fun key(code: Int, vararg modifiers: Int) {
        modifiers.forEach {
            robot.keyPress(it)
            delay(30)
        }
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
        const val DECK = "jewel-talk-2024"
        val BREADCRUMB = Regex("Slide (\\d+) of (\\d+)")
        val BUILD = Regex("Build (\\d+) of \\d+")
        val TIMELINE = Regex("· Slide (\\d+) ·")
    }
}
