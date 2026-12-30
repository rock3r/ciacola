package dev.sebastiano.ciacola.qa

import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.input.key.nativeKeyCode
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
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
import java.util.concurrent.atomic.AtomicInteger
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
 * The scenario of [RealStudioRootSmokeSpectreTest]. It runs in its own JVM and starts the real
 * application (`main`), so the real Studio root in `Main.kt` composes. Unlike [SlideCommandsScenario],
 * it drives the app with Spectre's synthetic input only, so it never takes the screen or the keyboard.
 *
 * Arguments: the decks folder and the folder for window screenshots. The JVM exits with 0 when every
 * check passes. Otherwise it prints the failure and exits with 1.
 */
object RealStudioRootScenario {

    @JvmStatic
    fun main(args: Array<String>) {
        val failure = runCatching {
            runBlocking { withTimeout(200.seconds) { RealStudioRootRun(File(args[0]), File(args[1])).run() } }
        }.exceptionOrNull()
        if (failure == null) {
            println(PASSED)
            exitProcess(0)
        }
        failure.printStackTrace(System.out)
        exitProcess(1)
    }

    const val PASSED: String = "real-studio-root-scenario: passed"
}

private class RealStudioRootRun(private val decks: File, private val shots: File) {

    private val automator = ComposeAutomator.inProcess(robotDriver = RobotDriver.synthetic())
    private val rootCompositions = AtomicInteger()

    private data class Location(val slide: Int, val count: Int, val build: Int)

    suspend fun run() {
        StudioCompositionProbe.listener = { if (it == StudioCompositionProbe.StudioAppRoot) rootCompositions.incrementAndGet() }
        thread(name = "ciacola-main", isDaemon = true) { dev.sebastiano.ciacola.main(emptyArray()) }
        checkNotNull(waitForTag("ciacola-app-bar-mode", timeoutMs = 60_000)) { "Studio did not open" }
        SwingUtilities.invokeAndWait {
            Window.getWindows().forEach { it.isAutoRequestFocus = false }
            storyWindow().setBounds(0, 30, 1500, 1000)
        }
        delay(1500)
        waitForTag("ciacola-warmup-pause", timeoutMs = 3_000)?.let { automator.click(it) }
        val start = checkNotNull(waitForBreadcrumb { it.slide == 1 }) { "No breadcrumb" }
        log("opened on $start, ${rootCompositions.get()} root compositions so far, windows ${windowTitles()}")
        shot("01-opened")

        focusStage()
        val rootBefore = rootCompositions.get()
        val forward = mutableListOf<Location>()
        repeat(5) {
            press(StudioActions.Advance)
            delay(900)
            forward += checkNotNull(breadcrumb())
        }
        log("forward: $forward")
        shot("02-after-5-forward")
        assertNotEquals(start, forward.last(), "five steps forward move the breadcrumb")
        assertEquals(forward.size, forward.distinct().size, "every step forward shows a new location: $forward")
        val back = mutableListOf<Location>()
        repeat(5) {
            press(StudioActions.GoBack)
            delay(900)
            back += checkNotNull(breadcrumb())
        }
        log("back: $back")
        shot("03-after-5-back")
        assertEquals(start, back.last(), "five steps back return to the start")
        val navigationRoot = rootCompositions.get() - rootBefore
        log("root compositions during 10 steps: $navigationRoot")
        // Before #228 the root recomposed on every frame of every step (420 times in 10 steps).
        assertTrue(navigationRoot <= 2, "stepping does not recompose the Studio root ($navigationRoot times)")

        // Jump to slide 3 with the quick jump.
        press(StudioActions.JumpToSlide)
        delay(600)
        automator.typeText("3")
        delay(300)
        automator.pressKey(KeyEvent.VK_ENTER, 0)
        val jumped = waitForBreadcrumb(timeoutMs = 8_000) { it.slide == 3 }
        log("after quick jump to 3: $jumped")
        shot("04-after-jump")
        assertEquals(3, jumped?.slide, "the quick jump lands on slide 3")

        // Each window or panel opens and closes twice.
        val toggleFailures = mutableListOf<String>()
        for (action in listOf(StudioActions.PresenterView, StudioActions.ReviewPanel, StudioActions.Issues)) {
            repeat(2) { round ->
                val closed = windowTitles()
                pressOnStory(action)
                delay(1_200)
                val opened = windowTitles()
                log("${action.id} open #${round + 1}: windows $opened, issues dock ${issuesShown()}")
                if (round == 0) shot("05-${action.id.value.substringAfterLast('.')}-open")
                pressOnStory(action)
                delay(1_200)
                val closedAgain = windowTitles()
                log("${action.id} close #${round + 1}: windows $closedAgain, issues dock ${issuesShown()}")
                if (closed != closedAgain) toggleFailures += "${action.id} close #${round + 1}: $closedAgain"
            }
        }

        // In Present mode, Issues shows the lint window instead of the dock.
        pressOnStory(StudioActions.PresentMode)
        delay(1_500)
        log("present mode: windows ${windowTitles()}, story bounds ${storyWindow().bounds}")
        repeat(2) { round ->
            val closed = windowTitles()
            pressOnStory(StudioActions.Issues)
            delay(1_200)
            val opened = windowTitles()
            log("lint window open #${round + 1}: windows $opened")
            if (round == 0) shot("05-lint-window-open")
            if (opened == closed) toggleFailures += "lint window open #${round + 1}: $opened"
            pressOnStory(StudioActions.Issues)
            delay(1_200)
            val closedAgain = windowTitles()
            log("lint window close #${round + 1}: windows $closedAgain")
            if (closed != closedAgain) toggleFailures += "lint window close #${round + 1}: $closedAgain"
        }
        pressOnStory(StudioActions.EditMode)
        delay(1_500)
        log("edit mode again: windows ${windowTitles()}, ${breadcrumb()}")
        assertTrue(toggleFailures.isEmpty(), "every toggle closes what it opened: $toggleFailures")

        // A deck switch builds new lint and Review windows: an open Review panel stays open.
        pressOnStory(StudioActions.ReviewPanel)
        delay(1_200)
        val reviewOpen = windowTitles()
        log("before deck switch: windows $reviewOpen, $start")
        val otherDeck = (0 until 2).firstNotNullOf { index ->
            pressOnStory(StudioActions.SwitchToDeck[index])
            waitForBreadcrumb(timeoutMs = 15_000) { it.count != start.count }?.let { index }
        }
        delay(2_000)
        val afterSwitch = windowTitles()
        log("after switch to deck ${otherDeck + 1}: windows $afterSwitch, ${breadcrumb()}")
        shot("06-after-deck-switch")
        assertTrue(afterSwitch.any { it.contains("Review", ignoreCase = true) }, "the Review panel stays open after a deck switch: $afterSwitch")
        log("root compositions in total: ${rootCompositions.get()}")
    }

    private fun log(text: String) = println("SMOKE $text")

    private fun storyWindow(): Window = Window.getWindows()
        .filter { it.isShowing && it is Frame && it.title.endsWith(" - Story") }
        .maxBy { it.width * it.height }

    /** The titles of the showing app windows. Popups and tooltips have no title and are left out. */
    private fun windowTitles(): List<String> = Window.getWindows()
        .filter { it.isShowing }
        .mapNotNull { ((it as? Frame)?.title ?: (it as? java.awt.Dialog)?.title)?.takeIf(String::isNotBlank) }
        .sorted()

    private fun issuesShown(): Boolean {
        automator.refreshWindows()
        return runCatching { automator.findByTestTag("ciacola-issues-dock") }.getOrDefault(emptyList()).isNotEmpty()
    }

    private suspend fun shot(name: String) {
        val window = storyWindow() as? ComposeWindow ?: return
        shots.mkdirs()
        ImageIO.write(screenshot(window), "png", File(shots, "real-root-$name.png"))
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

    /** Gives the stage the keyboard without selecting an element. */
    private suspend fun focusStage() {
        val stage = checkNotNull(waitForTag("ciacola-review-stage", timeoutMs = 5_000))
        automator.focusWindow(stage)
        automator.click(stage)
        delay(200)
        automator.pressKey(KeyEvent.VK_ESCAPE, 0)
        delay(200)
    }

    /** Presses the app's own binding for [action], read from the keymap the app uses. */
    private suspend fun press(action: JewelAction) {
        val stroke = checkNotNull(StudioKeymap.Default.strokeFor(action)) { "${action.id} has no key binding" }
        var modifiers = 0
        if (stroke.ctrl) modifiers = modifiers or InputEvent.CTRL_DOWN_MASK
        if (stroke.meta) modifiers = modifiers or InputEvent.META_DOWN_MASK
        if (stroke.alt) modifiers = modifiers or InputEvent.ALT_DOWN_MASK
        if (stroke.shift) modifiers = modifiers or InputEvent.SHIFT_DOWN_MASK
        automator.pressKey(stroke.key.nativeKeyCode, modifiers)
    }

    /**
     * Sends the binding for [action] straight to the Story window's Compose canvas, as macOS sends keys
     * to the key window. The test app never becomes the active app, so a window that opens (the
     * Presenter, the Review panel) would otherwise keep the keyboard.
     */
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
        val BREADCRUMB = Regex("Slide (\\d+) of (\\d+)")
        val BUILD = Regex("Build Step (\\d+) of \\d+")
    }
}
