package dev.sebastiano.ciacola.qa

import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.input.key.nativeKeyCode
import dev.sebastiano.ciacola.DeckCatalog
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
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.jewel.foundation.shortcut.JewelAction

/**
 * The scenario of [NoUsableDeckSpectreTest]. It runs in its own JVM, starts the real application and
 * drives it with synthetic input only.
 *
 * Arguments: the mode (`switch` or `launch-broken`), the decks folder, the workspace root and the
 * folder for window screenshots. Every check is soft: a failed check is printed and the scenario goes
 * on, so one run captures every screen. The JVM exits with 0 only when every check passed.
 */
object NoUsableDeckScenario {

    @JvmStatic
    fun main(args: Array<String>) {
        val run = NoUsableDeckRun(File(args[1]), File(args[2]), File(args[3]))
        val crash = runCatching {
            runBlocking {
                withTimeout(200.seconds) { if (args[0] == "launch-broken") run.launchBroken() else run.switchDecks() }
            }
        }.exceptionOrNull()
        crash?.printStackTrace(System.out)
        run.failures.forEach { println("NO-DECK FAILED $it") }
        if (crash == null && run.failures.isEmpty()) {
            println(PASSED)
            exitProcess(0)
        }
        exitProcess(1)
    }

    const val PASSED: String = "no-usable-deck-scenario: passed"
    const val BROKEN_ID: String = "audit-broken"
    const val EMPTY_ID: String = "audit-empty"
}

/** The panel's test tags, spelled out so the scenario also runs on code without the panel. */
private object Tags {
    const val ERROR_PANEL = "ciacola-no-usable-deck-error"
    const val EMPTY_PANEL = "ciacola-no-usable-deck-empty"
    const val ADD_SLIDE = "ciacola-no-usable-deck-add-slide"
    const val REOPEN = "ciacola-no-usable-deck-reopen"
    const val TRACKS = "ciacola-app-bar-timeline"
    const val PRESENTER = "ciacola-app-bar-presenter"
    const val INSERT = "ciacola-app-bar-insert"
    const val SAVE_STATE = "ciacola-app-bar-save-state"
}

private class NoUsableDeckRun(private val decks: File, private val root: File, private val shots: File) {

    private val automator = ComposeAutomator.inProcess(robotDriver = RobotDriver.synthetic())
    val failures = mutableListOf<String>()

    private fun check(ok: Boolean, what: String) {
        log("${if (ok) "ok" else "FAILED"}: $what")
        if (!ok) failures += what
    }

    private suspend fun start() {
        thread(name = "ciacola-main", isDaemon = true) { dev.sebastiano.ciacola.main(emptyArray()) }
        // Wait for the Story window, not for a tag: a broken deck may show no Studio shell at all.
        val end = System.currentTimeMillis() + 60_000
        while (runCatching { storyWindow() }.isFailure && System.currentTimeMillis() < end) delay(200)
        delay(2_000)
        SwingUtilities.invokeAndWait {
            Window.getWindows().forEach { it.isAutoRequestFocus = false }
            storyWindow().setBounds(0, 30, 1400, 900)
        }
        delay(1_500)
        waitForTag("ciacola-warmup-pause", timeoutMs = 2_000)?.let { automator.click(it) }
    }

    /** Starts on the broken deck itself, as when it was the last deck open. */
    suspend fun launchBroken() {
        start()
        delay(1_000)
        shot("launch-on-broken-deck")
        checkBrokenDeckScreen("launch")
        switchTo(DeckCatalog.FOUNDATION_ID)
        check(waitForBreadcrumb { it.startsWith("Slide ") } != null, "launch: the deck switcher shortcut opens another deck")
    }

    suspend fun switchDecks() {
        start()
        check(waitForBreadcrumb { it.startsWith("Slide ") } != null, "the app opens on a deck with slides")

        // An empty deck: "No slides", an Add Slide button, and no Present.
        switchTo(NoUsableDeckScenario.EMPTY_ID)
        val empty = waitForBreadcrumb { it == "No slides" }
        delay(800)
        shot("empty-deck")
        check(empty == "No slides", "the breadcrumb of an empty deck says No slides (was: ${breadcrumb()})")
        check(node(Tags.EMPTY_PANEL) != null, "the empty deck shows the empty-deck panel")
        check(node("ciacola-deck-switcher") != null, "the deck switcher stays with an empty deck")
        checkDeckActionsDisabled("empty deck")
        check(node(Tags.INSERT)?.isDisabled == false, "the empty deck keeps Insert in the App Bar")
        pressOnStory(StudioActions.PresentMode)
        delay(1_000)
        check(node("ciacola-deck-switcher") != null, "Present does not start with no slides")
        repeat(2) {
            pressOnStory(StudioActions.PresenterView)
            delay(1_000)
        }
        val addSlide = node(Tags.ADD_SLIDE)
        check(addSlide != null, "the empty deck shows an Add Slide button")
        if (addSlide != null) automator.click(addSlide)
        val added = waitForBreadcrumb(timeoutMs = 8_000) { it.startsWith("Slide 1 of 1") }
        delay(800)
        shot("empty-deck-after-add-slide")
        check(added != null, "Add Slide adds the first slide (breadcrumb: ${breadcrumb()})")
        pressOnStory(StudioActions.Undo)
        check(waitForBreadcrumb(timeoutMs = 8_000) { it == "No slides" } != null, "one Undo removes the added slide")

        // A working deck is remembered once it loads.
        switchTo(DeckCatalog.FOUNDATION_ID)
        check(waitForBreadcrumb { it.startsWith("Slide ") } != null, "the foundation deck opens again")
        delay(1_000)
        check(rememberedDeckId() == DeckCatalog.FOUNDATION_ID, "a deck that loads becomes the remembered deck (${rememberedDeckId()})")

        // The surfaces that need a deck, open on a usable deck: the Issues dock, the Presenter window
        // and the Deck Theme dialog (last, because it is a dialog of its own).
        toggleDeckSurfaces()
        checkDeckSurfaces("a usable deck opens", open = true)
        shot("usable-deck-surfaces-open")

        // A broken deck keeps the App Bar and does not replace the remembered deck.
        switchTo(NoUsableDeckScenario.BROKEN_ID)
        waitForTag(Tags.ERROR_PANEL, timeoutMs = 10_000)
        delay(1_000)
        shot("switch-to-broken-deck")
        checkDeckSurfaces("switching to a broken deck closes", open = false)
        checkBrokenDeckScreen("switch")
        check(rememberedDeckId() == DeckCatalog.FOUNDATION_ID, "a deck that fails to load is not remembered (${rememberedDeckId()})")
        toggleDeckSurfaces()
        checkDeckSurfaces("the keys on a broken deck do not reopen", open = false)
        val reopen = node(Tags.REOPEN)
        check(reopen != null, "the error panel offers to reopen the previous deck")
        if (reopen != null) automator.click(reopen) else switchTo(DeckCatalog.FOUNDATION_ID)
        check(waitForBreadcrumb { it.startsWith("Slide ") } != null, "Reopen goes back to the previous deck")
        delay(800)
        shot("after-reopen")
        checkDeckSurfaces("a usable deck again does not reopen by itself", open = false)
        toggleDeckSurfaces()
        checkDeckSurfaces("the keys on a usable deck open again", open = true)
        shot("after-reopen-surfaces-open")
        toggleDeckSurfaces(reversed = true)
        checkDeckSurfaces("the same keys close", open = false)
    }

    /** Presses Issues, Presenter View and Deck Theme on the Story window, Deck Theme last unless [reversed]. */
    private suspend fun toggleDeckSurfaces(reversed: Boolean = false) {
        val keys = listOf(StudioActions.Issues, StudioActions.PresenterView, StudioActions.DeckTheme)
        for (action in if (reversed) keys.reversed() else keys) {
            pressOnStory(action)
            delay(1_200)
        }
        delay(800)
    }

    /** Checks that the Issues dock, the Presenter window and the Deck Theme dialog are all [open] (or all closed). */
    private fun checkDeckSurfaces(step: String, open: Boolean) {
        val state = if (open) "open" else "closed"
        check((node("ciacola-issues-dock") != null) == open, "$step: the Issues dock is $state")
        check(titledWindowShowing { it.endsWith(" - Presenter") } == open, "$step: the Presenter window is $state")
        check(titledWindowShowing { it == "Deck Theme" } == open, "$step: the Deck Theme dialog is $state")
    }

    private fun titledWindowShowing(accept: (String) -> Boolean): Boolean = Window.getWindows().any { window ->
        window.isShowing && ((window as? Frame)?.title ?: (window as? java.awt.Dialog)?.title)?.let(accept) == true
    }

    private suspend fun checkBrokenDeckScreen(step: String) {
        automator.refreshWindows()
        check(node("ciacola-app-bar-mode") != null, "$step: the App Bar stays with a broken deck")
        check(node("ciacola-deck-switcher") != null, "$step: the deck switcher stays with a broken deck")
        check(node(Tags.ERROR_PANEL) != null, "$step: the broken deck shows the in-place error panel")
        checkDeckActionsDisabled(step)
        check(node(Tags.INSERT)?.isDisabled == true, "$step: Insert is disabled with a broken deck")
        val saveState = node(Tags.SAVE_STATE)?.contentDescription
        check(saveState == "Save state: Not loaded", "$step: the save state is neutral with a broken deck (was: $saveState)")
        val text = texts(node(Tags.ERROR_PANEL)).joinToString(" | ")
        log("$step: error panel text: $text")
        check("${NoUsableDeckScenario.BROKEN_ID}.deck.json" in text, "$step: the error panel names the file")
        check(Regex("Line \\d+, column \\d+").containsMatchIn(text), "$step: the error panel gives the error position")
        check(SECRET !in text && "JSON input" !in text, "$step: the error panel does not quote the file")
        val title = storyWindow().let { (it as Frame).title }
        log("$step: window title '$title'")
        check(!title.startsWith(" ") && !title.startsWith("-"), "$step: the window title names the deck ('$title')")
    }

    /**
     * Tracks and Presenter need a slide: both are disabled, and a click on them changes nothing. The
     * Presenter window does not open.
     */
    private suspend fun checkDeckActionsDisabled(step: String) {
        for ((tag, name) in listOf(Tags.TRACKS to "Tracks", Tags.PRESENTER to "Presenter")) {
            val button = node(tag)
            check(button?.isDisabled == true, "$step: $name is disabled in the App Bar (found: ${button != null})")
            if (button != null) automator.click(button)
        }
        delay(1_000)
        val presenterOpen = Window.getWindows().any { it.isShowing && it is Frame && it.title.endsWith(" - Presenter") }
        check(!presenterOpen, "$step: a click on Presenter opens no Presenter window")
        check(node("ciacola-deck-switcher") != null, "$step: the App Bar is still there after the clicks")
    }

    /** The active deck id that `session.json` remembers for the next launch, or `null` when none is saved. */
    private fun rememberedDeckId(): String? = root.walkTopDown()
        .filter { it.name == "session.json" }
        .mapNotNull { Regex("\"activeDeckId\"\\s*:\\s*\"([^\"]+)\"").find(it.readText())?.groupValues?.get(1) }
        .firstOrNull()

    private suspend fun switchTo(deckId: String) {
        val index = DeckCatalog.discoverEntries(decks.path, forceRefresh = true).indexOfFirst { it.id == deckId }
        check(index in 0..8, "deck $deckId has a switch shortcut (index $index)")
        if (index !in 0..8) return
        pressOnStory(StudioActions.SwitchToDeck[index])
        delay(2_500)
    }

    private fun log(text: String) = println("NO-DECK $text")

    private fun storyWindow(): Window = Window.getWindows()
        .filter { it.isShowing && it is Frame && it.title.endsWith(" - Story") }
        .maxBy { it.width * it.height }

    private suspend fun shot(name: String) {
        val window = storyWindow() as? ComposeWindow ?: return
        shots.mkdirs()
        ImageIO.write(screenshot(window), "png", File(shots, "$name.png"))
    }

    private fun node(tag: String): AutomatorNode? {
        automator.refreshWindows()
        return runCatching { automator.findOneByTestTag(tag) }.getOrNull()
    }

    private suspend fun waitForTag(tag: String, timeoutMs: Long): AutomatorNode? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            node(tag)?.let { return it }
            delay(100)
        }
        return null
    }

    private fun texts(n: AutomatorNode?): List<String> = if (n == null) emptyList() else n.texts + n.children.flatMap(::texts)

    private fun breadcrumb(): String? = node("ciacola-app-bar-breadcrumb")?.let { texts(it).joinToString(" ").trim() }

    private suspend fun waitForBreadcrumb(timeoutMs: Long = 20_000, accept: (String) -> Boolean): String? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            breadcrumb()?.takeIf(accept)?.let { return it }
            delay(100)
        }
        return null
    }

    /** Sends the binding for [action] straight to the Story window's Compose canvas (see [RealStudioRootScenario]). */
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
        /** Slide text inside the broken file. It must never reach the screen. */
        const val SECRET = "secret-slide-text"
    }
}
