package dev.sebastiano.ciacola.qa

import androidx.compose.ui.awt.ComposeWindow
import dev.sebastiano.ciacola.core.logging.CiacolaLogging
import dev.sebastiano.ciacola.presenter.QUICK_SLIDE_JUMP_TITLE
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.core.ComposeAutomator
import dev.sebastiano.spectre.core.RobotDriver
import java.awt.Component
import java.awt.Container
import java.awt.Dialog
import java.awt.KeyboardFocusManager
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.io.File
import java.nio.file.Files
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * The scenario of [ClickerSessionSpectreTest]. It runs in its own JVM, starts the real application
 * (`main`), and from then on sends only key events. It never clicks and never calls the app's
 * controllers.
 *
 * The keys are the raw key codes a clicker sends, not the app's own bindings, so a changed binding
 * fails here. They go straight to one window's Compose canvas, so the run does not need the
 * keyboard focus of the desktop. "In the Presenter window" means that window's canvas gets the keys.
 *
 * After every key it checks the mode, the slide and build step, and the blank screen:
 * - the mode: Studio's app bar shows in Edit and is gone in Present;
 * - the slide and build step: the app's own log of each step while presenting (so a key that moves two
 *   steps fails, even when it ends in the right place), the breadcrumb in Edit;
 * - the blank screen: the curtain's description, and the colour of the slides window's pixels.
 *
 * Arguments: the folder for the video and the pictures. The JVM exits with 0 when every check passes.
 */
object ClickerSessionScenario {

    @JvmStatic
    fun main(args: Array<String>) {
        val failure = runCatching {
            runBlocking { withTimeout(260.seconds) { ClickerSessionRun(File(args[0])).run() } }
        }.exceptionOrNull()
        if (failure == null) {
            println(PASSED)
            exitProcess(0)
        }
        failure.printStackTrace(System.out)
        exitProcess(1)
    }

    const val PASSED: String = "clicker-session-scenario: passed"
}

private enum class Blank { None, Black, White }

/** A slide and build step, both counted from 1. */
private data class Position(val slide: Int, val build: Int) {
    override fun toString(): String = "slide $slide build $build"
}

private class ClickerSessionRun(evidence: File) {

    private val automator = ComposeAutomator.inProcess(robotDriver = RobotDriver.synthetic())
    private val recorder = ClickerSessionRecorder(evidence, slides = ::storyWindowOrNull, presenter = ::presenterWindowOrNull)
    private val failures = mutableListOf<String>()
    private var stepNumber = 0

    suspend fun run() {
        openStudio()
        try {
            recorder.start()
            slidesWindowSession()
            presenterWindowSession()
        } finally {
            // Also after a timeout: the recording shows where the session stopped.
            withContext(NonCancellable) { recorder.stop()?.let { log("recording: $it") } }
        }
        check(failures.isEmpty()) { "failed checks: $failures" }
    }

    private suspend fun openStudio() {
        thread(name = "ciacola-main", isDaemon = true) { dev.sebastiano.ciacola.main(emptyArray()) }
        checkNotNull(waitUntil(60_000) { node(APP_BAR) }) { "Studio did not open" }
        SwingUtilities.invokeAndWait {
            Window.getWindows().forEach { it.isAutoRequestFocus = false }
            storyWindow().setBounds(0, 30, 1500, 1000)
        }
        delay(1_500)
        val opened = waitUntil(10_000) { breadcrumb() }
        check(opened == Position(1, 1)) { "The deck opened on $opened" }
    }

    private suspend fun slidesWindowSession() {
        val target = ::storyWindow
        step(
            "A held F5 starts presenting once", target, VK_F5, at = Position(1, 1), moves = listOf(Position(1, 1)),
            held = true, settleMs = FULL_SCREEN_MS,
        )
        log("slides window placement while presenting: ${placement()}")

        // One build step per press, forward and back across the boundary of slides 1 and 2.
        move("Page Down", target, VK_PAGE_DOWN, Position(1, 2))
        move("Page Down", target, VK_PAGE_DOWN, Position(1, 3))
        move("Page Down goes to the next slide", target, VK_PAGE_DOWN, Position(2, 1))
        move("Page Down", target, VK_PAGE_DOWN, Position(2, 2))
        move("Page Up", target, VK_PAGE_UP, Position(2, 1))
        move("Page Up goes back to the last build of slide 1", target, VK_PAGE_UP, Position(1, 3))
        move("Page Up", target, VK_PAGE_UP, Position(1, 2))

        // What other clickers send.
        move("Right", target, KeyEvent.VK_RIGHT, Position(1, 3))
        move("Left", target, KeyEvent.VK_LEFT, Position(1, 2))
        move("Down", target, KeyEvent.VK_DOWN, Position(1, 3))
        move("Up", target, KeyEvent.VK_UP, Position(1, 2))
        move("Space", target, KeyEvent.VK_SPACE, Position(1, 3))
        move("Backspace", target, KeyEvent.VK_BACK_SPACE, Position(1, 2))
        move("Enter", target, KeyEvent.VK_ENTER, Position(1, 3))

        val here = Position(1, 3)
        step("Period blanks to black", target, KeyEvent.VK_PERIOD, at = here, blank = Blank.Black)
        step("Period again resumes", target, KeyEvent.VK_PERIOD, at = here)
        step("B blanks to black", target, KeyEvent.VK_B, at = here, blank = Blank.Black)
        step("A key with no action resumes and does not step", target, KeyEvent.VK_X, at = here)
        step("W blanks to white", target, KeyEvent.VK_W, at = here, blank = Blank.White)
        move("Page Down resumes and steps", target, VK_PAGE_DOWN, Position(2, 1))
        step("B blanks to black", target, KeyEvent.VK_B, at = Position(2, 1), blank = Blank.Black)
        step("A held Esc resumes and keeps presenting", target, KeyEvent.VK_ESCAPE, at = Position(2, 1), held = true)
        step(
            "A held F5 stops presenting once", target, VK_F5, at = Position(2, 1),
            presenting = false, held = true, settleMs = FULL_SCREEN_MS,
        )
    }

    private suspend fun presenterWindowSession() {
        val here = Position(2, 1)
        step(
            "Shift+F5 starts presenting from the current slide", ::storyWindow, VK_F5, at = here, moves = listOf(here),
            modifiers = InputEvent.SHIFT_DOWN_MASK, settleMs = FULL_SCREEN_MS,
        )
        // With two screens the Presenter window opens by itself. With one screen F2 opens it.
        if (waitUntil(2_000) { presenterWindowOrNull() } == null) {
            step("A held F2 opens the Presenter window once", ::storyWindow, KeyEvent.VK_F2, at = here, held = true, settleMs = 2_000)
        }
        checkNotNull(waitUntil(5_000) { presenterWindowOrNull() }) { "The Presenter window did not open" }
        checkNotNull(waitUntil(5_000) { presenterPosition() }) { "The Presenter window shows no slide and build step" }

        val target = ::presenterWindow
        move("Page Up goes back to the last build of slide 1", target, VK_PAGE_UP, Position(1, 3))
        move("Page Down goes to the next slide", target, VK_PAGE_DOWN, here)
        step("Period blanks the slides", target, KeyEvent.VK_PERIOD, at = here, blank = Blank.Black)
        step("Period again resumes", target, KeyEvent.VK_PERIOD, at = here)
        quickJumpBehindABlackout(target, here)
        step("W blanks the slides to white", target, KeyEvent.VK_W, at = here, blank = Blank.White)
        step("A held Esc resumes and keeps presenting", target, KeyEvent.VK_ESCAPE, at = here, held = true)
        step(
            "A held Esc stops presenting once", target, KeyEvent.VK_ESCAPE, at = here,
            presenting = false, held = true, settleMs = FULL_SCREEN_MS,
        )
    }

    /** The slides stay blank while the speaker picks a slide, and a press right after a jump goes on from it. */
    private suspend fun quickJumpBehindABlackout(target: () -> ComposeWindow, here: Position) {
        step("B blanks the slides", target, KeyEvent.VK_B, at = here, blank = Blank.Black)
        openQuickJump(target, here)
        step("Esc closes the quick slide jump, the slides stay blank", ::jumpDialog, KeyEvent.VK_ESCAPE, at = here, blank = Blank.Black)
        check(jumpDialogOrNull() == null) { "Esc did not close the quick slide jump" }
        openQuickJump(target, here)
        type(jumpDialog(), '1')
        step("Enter jumps to slide 1 and resumes", ::jumpDialog, KeyEvent.VK_ENTER, at = Position(1, 1), moves = listOf(Position(1, 1)))
        step("B blanks the slides", target, KeyEvent.VK_B, at = Position(1, 1), blank = Blank.Black)
        openQuickJump(target, Position(1, 1))
        type(jumpDialog(), '2')
        step(
            "Enter jumps to slide 2 and Page Down at once steps from it", ::jumpDialog, KeyEvent.VK_ENTER, at = Position(2, 2),
            moves = listOf(Position(2, 2)), thenAtOnce = target to VK_PAGE_DOWN,
        )
        move("Page Up", target, VK_PAGE_UP, here)
    }

    private suspend fun openQuickJump(target: () -> ComposeWindow, here: Position) {
        val primary = Toolkit.getDefaultToolkit().menuShortcutKeyMaskEx
        step("The quick slide jump opens, the slides stay blank", target, KeyEvent.VK_G, at = here, blank = Blank.Black, modifiers = primary)
        checkNotNull(waitUntil(5_000) { jumpDialogOrNull() }) { "The quick slide jump did not open" }
    }

    private suspend fun move(name: String, target: () -> ComposeWindow, code: Int, to: Position) =
        step(name, target, code, at = to, moves = listOf(to))

    /**
     * Sends one key press to [target] and checks the state it leads to. [moves] are the positions the
     * app must log because of this key, in order: none when the key does not step. A wrong mode ends the
     * session. Any other failure is recorded, and the session goes on.
     *
     * [thenAtOnce] is a window and a key that it gets right after this one. The app may then skip the
     * log line of the first key's position, so only the last position counts.
     */
    private suspend fun step(
        name: String,
        target: () -> Window,
        code: Int,
        at: Position,
        moves: List<Position> = emptyList(),
        presenting: Boolean = true,
        blank: Blank = Blank.None,
        modifiers: Int = 0,
        held: Boolean = false,
        settleMs: Long = STEP_MS,
        thenAtOnce: Pair<() -> ComposeWindow, Int>? = null,
    ) {
        stepNumber++
        val window = target()
        val where = when (window) {
            presenterWindowOrNull() -> "Presenter window"
            jumpDialogOrNull() -> "quick slide jump"
            else -> "slides window"
        }
        recorder.caption = "$stepNumber. $name   [key sent to the $where]"
        val before = loggedPositions().size
        press(window, code, modifiers, repeats = if (held) HELD_REPEATS else 0)
        if (thenAtOnce != null) press(thenAtOnce.first(), thenAtOnce.second, modifiers = 0, repeats = 0)

        // Wait for the expected state, then wait again: a second, unwanted action must have time to show.
        waitUntil(8_000) {
            val logged = loggedPositions()
            val moved = logged.size >= before + moves.size && (thenAtOnce == null || logged.lastOrNull() == at)
            (moved && isPresenting() == presenting && curtain() == blank).takeIf { it }
        }
        delay(settleMs)

        val logged = loggedPositions()
        val moved = logged.drop(before).let { if (thenAtOnce == null) it else it.takeLast(1) }
        val actual = if (isPresenting()) logged.lastOrNull() else breadcrumb()
        val problems = buildList {
            if (isPresenting() != presenting) add("presenting is ${!presenting}, expected $presenting")
            if (moved != moves) add("steps were $moved, expected $moves")
            if (actual != at) add("position is $actual, expected $at")
            if (curtain() != blank) add("curtain is ${curtain()}, expected $blank")
            val pixels = blankPixels()
            if (pixels != blank) add("the slides window's pixels are $pixels, expected $blank")
            if (presenting && presenterWindowOrNull() != null) {
                val shown = presenterPosition()
                if (shown != null && shown != at) add("the Presenter window shows $shown, expected $at")
            }
        }
        val state = "presenting=${isPresenting()}, $actual, blank=${curtain()}"
        log("${if (problems.isEmpty()) "pass" else "FAIL"}: $stepNumber. $name ($where): $state")
        recorder.still("%02d-%s".format(stepNumber, name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')))
        if (problems.isNotEmpty()) {
            log("  $problems")
            failures += "$stepNumber. $name ($where): ${problems.joinToString("; ")}"
        }
        // The next keys would do something else in the wrong mode, so their results would mean nothing.
        check(isPresenting() == presenting) { "Stopped at step $stepNumber, in the wrong mode. Failed checks: $failures" }
    }

    private fun log(text: String) = println("CLICKER $text")

    /** A press and a release; a held key repeats its press before the release, as the system does. */
    private suspend fun press(window: Window, code: Int, modifiers: Int, repeats: Int) {
        val canvas = runOnEdt { checkNotNull(keyListener(window)) { "'${window.name}' has no key recipient" } }
        repeat(repeats + 1) { index ->
            send(canvas, KeyEvent.KEY_PRESSED, code, modifiers)
            if (repeats > 0) delay(if (index == 0) 400 else 60)
        }
        send(canvas, KeyEvent.KEY_RELEASED, code, modifiers)
        SwingUtilities.invokeAndWait {} // The app has handled every key above.
    }

    /** Queues a key event with the time it was sent, as a keyboard does, even while the UI thread is busy. */
    private fun send(canvas: Component, type: Int, code: Int, modifiers: Int) {
        val event = KeyEvent(canvas, type, System.currentTimeMillis(), modifiers, code, KeyEvent.CHAR_UNDEFINED)
        SwingUtilities.invokeLater {
            KeyboardFocusManager.getCurrentKeyboardFocusManager().redispatchEvent(canvas, event)
        }
    }

    /** Types [char] into the focused field of [window]. */
    private suspend fun type(window: Window, char: Char) {
        val canvas = runOnEdt { checkNotNull(keyListener(window)) { "No key recipient for typing" } }
        SwingUtilities.invokeAndWait {
            val event = KeyEvent(canvas, KeyEvent.KEY_TYPED, System.currentTimeMillis(), 0, KeyEvent.VK_UNDEFINED, char)
            KeyboardFocusManager.getCurrentKeyboardFocusManager().redispatchEvent(canvas, event)
        }
        delay(300)
    }

    private fun keyListener(component: Component): Component? {
        if (component.isShowing && component.isEnabled && component.keyListeners.isNotEmpty()) return component
        if (component !is Container) return null
        return component.components.firstNotNullOfOrNull(::keyListener)
    }

    private fun composeWindow(titleEnd: String): ComposeWindow? = Window.getWindows()
        .filterIsInstance<ComposeWindow>()
        .filter { it.isShowing && it.title.orEmpty().endsWith(titleEnd) }
        .maxByOrNull { it.width * it.height }

    private fun storyWindowOrNull(): ComposeWindow? = composeWindow(" - Story")
    private fun presenterWindowOrNull(): ComposeWindow? = composeWindow(" - Presenter")
    private fun storyWindow(): ComposeWindow = checkNotNull(storyWindowOrNull()) { "No slides window" }
    private fun presenterWindow(): ComposeWindow = checkNotNull(presenterWindowOrNull()) { "No Presenter window" }

    private fun jumpDialogOrNull(): Window? = Window.getWindows().filterIsInstance<Dialog>().firstOrNull { it.isShowing && it.title == QUICK_SLIDE_JUMP_TITLE }
    private fun jumpDialog(): Window = checkNotNull(jumpDialogOrNull()) { "No quick slide jump" }

    private suspend fun placement() = runOnEdt { storyWindow().placement }

    private fun node(tag: String): AutomatorNode? {
        automator.refreshWindows()
        return runCatching { automator.findOneByTestTag(tag) }.getOrNull()
    }

    private fun texts(node: AutomatorNode?): List<String> =
        if (node == null) emptyList() else node.texts + node.children.flatMap(::texts)

    private fun isPresenting(): Boolean = node(APP_BAR) == null

    private fun curtain(): Blank {
        val description = node("ciacola-stage-curtain")?.contentDescriptions.orEmpty().joinToString(" ")
        return when {
            "blackout" in description -> Blank.Black
            "whiteout" in description -> Blank.White
            else -> Blank.None
        }
    }

    private fun breadcrumb(): Position? = position(texts(node("ciacola-app-bar-breadcrumb")).joinToString(" "))

    private fun presenterPosition(): Position? = position(texts(node("ciacola-presenter-slide-beat")).joinToString(" "))

    private fun position(text: String): Position? {
        val slide = SLIDE.find(text) ?: return null
        val build = BUILD.find(text)?.groupValues?.get(1)?.toInt() ?: 1
        return Position(slide.groupValues[1].toInt(), build)
    }

    /** Every position the app logged while presenting, in order. It logs one line for each step. */
    private fun loggedPositions(): List<Position> {
        val file = CiacolaLogging.logFile()
        if (!Files.exists(file)) return emptyList()
        return Files.readAllLines(file).mapNotNull { line ->
            LOGGED.find(line)?.let { Position(it.groupValues[1].toInt(), it.groupValues[2].toInt() + 1) }
        }
    }

    /** Whether the slides window draws only black or only white at five points around its centre. */
    private suspend fun blankPixels(): Blank {
        val image = screenshot(storyWindow())
        val colors = listOf(0.5 to 0.5, 0.25 to 0.3, 0.75 to 0.3, 0.25 to 0.7, 0.75 to 0.7).map { (x, y) ->
            val rgb = image.getRGB((image.width * x).toInt(), (image.height * y).toInt())
            listOf(rgb shr 16 and 0xFF, rgb shr 8 and 0xFF, rgb and 0xFF)
        }
        return when {
            colors.all { color -> color.all { it <= 8 } } -> Blank.Black
            colors.all { color -> color.all { it >= 247 } } -> Blank.White
            else -> Blank.None
        }
    }

    private suspend fun <T : Any> waitUntil(timeoutMs: Long, probe: () -> T?): T? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            probe()?.let { return it }
            delay(100)
        }
        return null
    }

    private companion object {
        const val APP_BAR = "ciacola-app-bar-mode"
        const val VK_F5 = KeyEvent.VK_F5
        const val VK_PAGE_DOWN = KeyEvent.VK_PAGE_DOWN
        const val VK_PAGE_UP = KeyEvent.VK_PAGE_UP

        /** Holds a key for about 1.6 s, longer than the 1.2 s after which a press without repeats is let go. */
        const val HELD_REPEATS = 20
        const val STEP_MS = 900L

        /** Longer than the macOS full screen animation. */
        const val FULL_SCREEN_MS = 3_000L
        val SLIDE = Regex("""Slide (\d+) of \d+""")
        val BUILD = Regex("""Build Step (\d+) of \d+""")
        val LOGGED = Regex("""Present at slide \S+ \((\d+) of \d+\), beat (\d+)""")
    }
}
