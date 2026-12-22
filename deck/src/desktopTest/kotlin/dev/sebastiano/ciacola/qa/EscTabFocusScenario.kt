package dev.sebastiano.ciacola.qa

import androidx.compose.ui.input.key.nativeKeyCode
import dev.sebastiano.ciacola.studio.SpeakerNotesPanelTags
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
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.jewel.foundation.shortcut.JewelAction

/**
 * The scenario of [EscTabFocusSpectreTest] (#513). It runs in its own JVM, because it starts the
 * real application (`main`), which reads system properties and ends with `exitProcess`.
 *
 * It measures each rule of the Esc, Tab and focus order with real keyboard and mouse input, and
 * prints one `esc-tab-focus: CHECK <name> = PASS|FAIL` line per check. It goes on after a failed
 * check, so one run reports every rule. The JVM exits with 0 only when every check passes.
 */
object EscTabFocusScenario {

    @JvmStatic
    fun main(args: Array<String>) {
        val theme = args.single()
        val run = EscTabFocusRun(theme)
        val failure = runCatching {
            runBlocking { withTimeout(SCENARIO_TIMEOUT) { run.run() } }
        }.exceptionOrNull()
        run.results.forEach { (name, passed) -> println("esc-tab-focus: CHECK $name = ${if (passed) "PASS" else "FAIL"}") }
        if (failure == null && run.results.isNotEmpty() && run.results.all { it.second }) {
            println(PASSED)
            exitProcess(0)
        }
        failure?.printStackTrace(System.out)
        exitProcess(1)
    }

    /** The line the scenario prints when every check passes. */
    const val PASSED: String = "esc-tab-focus-scenario: passed"

    private val SCENARIO_TIMEOUT = 280.seconds
}

private class EscTabFocusRun(private val theme: String) {

    private val robot = Robot()
    private val automator = ComposeAutomator.inProcess(robotDriver = RobotDriver())
    val results = mutableListOf<Pair<String, Boolean>>()

    private fun check(name: String, passed: Boolean, detail: String = "") {
        println("esc-tab-focus: $name -> ${if (passed) "pass" else "FAIL"} $detail")
        results += name to passed
    }

    suspend fun run() {
        thread(name = "ciacola-main", isDaemon = true) { dev.sebastiano.ciacola.main(emptyArray()) }
        checkNotNull(waitForTag("ciacola-app-bar-mode", timeoutMs = 60_000)) { "Studio did not open" }
        SwingUtilities.invokeAndWait { studioWindow().setBounds(0, 30, 1500, 1000) }
        delay(1500)
        waitForTag("ciacola-warmup-pause", timeoutMs = 3_000)?.let { click(it.centerOnScreen.x, it.centerOnScreen.y) }
        delay(500)
        focusStage()
        goToSlide(2)

        spaceWithTracksCollapsed()
        selectAllThenOneEsc()
        issuesDock()
        deckThemeSheet()
        themeSheetAndIssuesDockEscOrder()
        firstTabAfterPanelToggle()
        speakerNotes()
        askAgentComposer()
        shortcutsDialogFilter()
        reviewEsc()
    }

    /** Space and K play and pause while the timeline tracks are collapsed (owner decision on #513). */
    private suspend fun spaceWithTracksCollapsed() {
        focusStage()
        val tracksOpen = node("ciacola-doc-timeline-panel") != null && node("ciacola-timeline-track-list") != null
        println("esc-tab-focus: tracks open at start: $tracksOpen")
        capture("collapsed-bar")
        press(StudioActions.PlayPause)
        val spacePlays = waitFor { playButton() == "Pause" }
        capture("collapsed-space-pressed")
        if (spacePlays) {
            press(StudioActions.PlayPause)
            waitFor { playButton() == "Play" }
        }
        check("space-plays-with-tracks-collapsed", spacePlays, "button=${playButton()}")
        delay(400)
        press(StudioActions.TimelinePlayPause)
        val kPlays = waitFor { playButton() == "Pause" }
        if (kPlays) {
            press(StudioActions.TimelinePlayPause)
            waitFor { playButton() == "Play" }
        }
        check("k-plays-with-tracks-collapsed", kPlays, "button=${playButton()}")
        delay(600)
    }

    /** `⌘A` selects two or more elements, and one Esc clears the whole selection. */
    private suspend fun selectAllThenOneEsc() {
        focusStage()
        press(StudioActions.SelectAllElements)
        delay(600)
        val selected = selectionHandles()
        capture("select-all")
        press(StudioActions.Cancel)
        delay(600)
        val afterOne = selectionHandles()
        capture("select-all-one-esc")
        check("one-esc-clears-select-all", selected >= 2 && afterOne == 0, "selected=$selected afterOneEsc=$afterOne")
        if (afterOne > 0) {
            press(StudioActions.Cancel)
            delay(400)
            println("esc-tab-focus: after a second Esc: ${selectionHandles()}")
        }

        // The same after a click on an element gave the stage the keyboard (the measured case in #513).
        focusStage()
        val element = elementNodes().firstOrNull()
        if (element == null) {
            check("element-click-select-all-one-esc", false, "no element on the stage")
            return
        }
        click(element.centerOnScreen.x, element.centerOnScreen.y)
        delay(500)
        press(StudioActions.SelectAllElements)
        delay(600)
        val clickedSelected = selectionHandles()
        press(StudioActions.Cancel)
        delay(600)
        val clickedAfterOne = selectionHandles()
        capture("element-click-select-all-one-esc")
        check(
            "element-click-select-all-one-esc",
            clickedSelected >= 2 && clickedAfterOne == 0,
            "selected=$clickedSelected afterOneEsc=$clickedAfterOne",
        )
        if (clickedAfterOne > 0) {
            press(StudioActions.Cancel)
            delay(400)
        }
    }

    private fun elementNodes(): List<AutomatorNode> {
        automator.refreshWindows()
        return automator.allNodes().filter { it.testTag?.startsWith("ciacola-doc-stage-node-") == true }
    }

    /** F8 opens Issues with focus in it; Esc closes it and gives the stage the keyboard; F8 closes too. */
    private suspend fun issuesDock() {
        focusStage()
        press(StudioActions.Issues)
        val dock = waitForTag("ciacola-issues-dock", timeoutMs = 4_000)
        delay(500)
        check("issues-opened-by-key-takes-focus", dock != null && focusInside(dock.boundsOnScreen), focusName())
        capture("issues-open")
        press(StudioActions.Cancel)
        val closed = waitFor { node("ciacola-issues-dock") == null }
        delay(400)
        check("esc-closes-focused-issues-dock", closed)
        check("esc-close-returns-focus-to-stage", closed && stageHasFocus(), focusName())
        if (!closed) {
            press(StudioActions.Issues)
            waitFor { node("ciacola-issues-dock") == null }
        }
        focusStage()
        press(StudioActions.Issues)
        waitForTag("ciacola-issues-dock", timeoutMs = 4_000)
        delay(400)
        press(StudioActions.Issues)
        waitFor { node("ciacola-issues-dock") == null }
        delay(400)
        check("toggle-close-returns-focus-to-stage", stageHasFocus(), focusName())
    }

    /**
     * The Deck Theme dialog takes focus however it opens (F7 or its App Bar button): a control in the
     * dialog has focus, and Tab moves on inside it. Esc closes it and gives the stage the keyboard.
     */
    private suspend fun deckThemeSheet() {
        focusStage()
        println("esc-tab-focus: focus before the Deck Theme key: ${focusName()}")
        press(StudioActions.DeckTheme)
        themeSheetTakesFocus("key")
        press(StudioActions.Cancel)
        val closed = waitFor { node(THEME_SHEET) == null }
        check("esc-closes-theme-sheet", closed)
        check("theme-sheet-esc-returns-focus-to-stage", closed && stageHasFocus(), focusName())
        if (!closed) press(StudioActions.DeckTheme)
        delay(400)

        focusStage()
        val button = node("ciacola-app-bar-theme")
        if (button == null) {
            check("theme-sheet-app-bar-button", false, "no Theme button on the App Bar")
            return
        }
        click(button.centerOnScreen.x, button.centerOnScreen.y)
        themeSheetTakesFocus("app-bar-button")
        press(StudioActions.Cancel)
        check("esc-closes-theme-sheet-opened-from-app-bar", waitFor { node(THEME_SHEET) == null })
        delay(400)
    }

    private suspend fun themeSheetTakesFocus(openedWith: String) {
        val sheet = waitForTag(THEME_SHEET, timeoutMs = 4_000)?.boundsOnScreen
        // The focus settles within a few frames; a failure shows as no focused node at all.
        val focused = sheet != null && waitFor(timeoutMs = 2_000) { focusInside(sheet) }
        check("theme-sheet-takes-focus-$openedWith", focused, focusName())
        capture("theme-sheet-open-$openedWith")
        val before = focusName()
        tab()
        delay(300)
        val moved = sheet != null && focusInside(sheet) && focusName() != before
        check("tab-moves-inside-theme-sheet-$openedWith", moved, "$before -> ${focusName()}")
    }

    /**
     * The Deck Theme dialog is modal (#193): Esc in it closes only the dialog, and the Issues dock
     * below it gets the keyboard back. The next Esc closes the dock.
     */
    private suspend fun themeSheetAndIssuesDockEscOrder() {
        focusStage()
        press(StudioActions.Issues)
        waitForTag(ISSUES_DOCK, timeoutMs = 4_000)
        delay(400)
        press(StudioActions.DeckTheme)
        val sheetOpened = waitForTag(THEME_SHEET, timeoutMs = 4_000)
        delay(500)
        capture("issues-then-theme")
        press(StudioActions.Cancel)
        delay(500)
        val issues = node(ISSUES_DOCK)
        check(
            "issues-then-theme-esc-closes-dialog-first",
            sheetOpened != null && node(THEME_SHEET) == null && issues != null && focusInside(issues.boundsOnScreen),
            "dialog=${node(THEME_SHEET) != null} dock=${issues != null} focus=${focusName()}",
        )
        press(StudioActions.Cancel)
        delay(500)
        check("issues-then-theme-second-esc-closes-dock", node(ISSUES_DOCK) == null && stageHasFocus(), focusName())
        closeLeftovers()
    }

    private suspend fun closeLeftovers() {
        if (node(THEME_SHEET) != null) press(StudioActions.DeckTheme)
        if (node(ISSUES_DOCK) != null) press(StudioActions.Issues)
        delay(400)
    }

    /** The first Tab after a keyboard panel toggle does not land on the inspector divider. */
    private suspend fun firstTabAfterPanelToggle() {
        focusStage()
        press(StudioActions.Timeline)
        delay(800)
        press(StudioActions.Timeline)
        delay(800)
        tab()
        delay(300)
        val name = focusName()
        check("first-tab-after-toggle-not-divider", !name.contains("ciacola-studio-inspector-splitter"), name)
        focusStage()
    }

    /** Tab leaves Speaker Notes, Option-Tab types a tab, and Esc gives the stage the keyboard. */
    private suspend fun speakerNotes() {
        val field = checkNotNull(waitForTag(SpeakerNotesPanelTags.FIELD, timeoutMs = 4_000)) { "No speaker notes" }
        click(field.boundsOnScreen.x + 20, field.boundsOnScreen.y + 12)
        delay(300)
        typeText("notes")
        tab()
        delay(300)
        check("tab-leaves-speaker-notes", !notesFocused(), focusName())
        capture("notes-after-tab")

        click(field.boundsOnScreen.x + 20, field.boundsOnScreen.y + 12)
        delay(300)
        val before = notesText()
        keyWith(KeyEvent.VK_TAB, KeyEvent.VK_ALT)
        delay(300)
        val after = notesText()
        check("option-tab-types-tab-in-notes", after.count { it == '\t' } == before.count { it == '\t' } + 1, "'$before' -> '$after'")

        press(StudioActions.Cancel)
        delay(400)
        check("esc-leaves-speaker-notes-to-stage", !notesFocused() && stageHasFocus(), focusName())
    }

    /**
     * Tab and Shift+Tab in the Ask Agent popup work as in an IntelliJ popup: Tab leaves the note for
     * Queue and Send, and focus cycles inside the popup in both directions. It never goes to the
     * Story window under the popup, and a Tab never types into the note.
     */
    private suspend fun askAgentComposer() {
        focusStage()
        press(StudioActions.AskAgent)
        val input = waitForTag("ciacola-review-note-input", timeoutMs = 5_000)
        if (input == null) {
            check("ask-agent-composer-opens", false)
            return
        }
        delay(600)
        typeText("hello")
        delay(200)
        capture("ask-agent-typed")
        val popup = checkNotNull(node("ciacola-review-composer-popup")).boundsOnScreen
        val stageBehind = focusedNodes().any { it.testTag == REVIEW_STAGE }
        println("esc-tab-focus: focus before the first Tab in the Ask Agent popup: ${focusName()}")
        tab()
        delay(300)
        val leftField = !focusName().contains("ciacola-review-note-input")
        check("tab-leaves-ask-agent-note", leftField && focusOnlyInside(popup, stageBehind), focusName())
        val forward = mutableListOf(focusName())
        var reached = false
        var stayedInPopup = focusOnlyInside(popup, stageBehind)
        repeat(6) {
            val name = focusName()
            if (name.contains("ciacola-review-queue-button") || name.contains("ciacola-review-send-button")) reached = true
            tab()
            delay(250)
            forward += focusName()
            stayedInPopup = stayedInPopup && focusOnlyInside(popup, stageBehind)
        }
        println("esc-tab-focus: ask agent Tab order: ${forward.joinToString(" -> ")}")
        capture("ask-agent-tab")
        check("tab-reaches-queue-or-send", reached, forward.joinToString(" -> "))
        check("tab-cycles-inside-ask-agent-popup", stayedInPopup, forward.joinToString(" -> "))
        check("tab-never-types-into-ask-agent-note", noteText() == "hello", "'${noteText()}'")

        // Shift+Tab walks the same ring backwards and comes back to the note.
        val backward = mutableListOf(focusName())
        var backToNote = false
        var backwardInPopup = true
        repeat(8) {
            if (!backToNote) {
                keyWith(KeyEvent.VK_TAB, KeyEvent.VK_SHIFT)
                delay(250)
                backward += focusName()
                backwardInPopup = backwardInPopup && focusOnlyInside(popup, stageBehind)
                backToNote = focusName().contains("ciacola-review-note-input")
            }
        }
        println("esc-tab-focus: ask agent Shift+Tab order: ${backward.joinToString(" -> ")}")
        capture("ask-agent-shift-tab")
        check("shift-tab-cycles-inside-ask-agent-popup", backwardInPopup && backToNote, backward.joinToString(" -> "))
        press(StudioActions.Cancel)
        delay(300)
        if (node("ciacola-review-note-input") != null) press(StudioActions.Cancel)
        delay(500)
    }

    private fun noteText(): String = node("ciacola-review-note-input")?.let { note ->
        (listOfNotNull(note.editableText) + note.children.mapNotNull { it.editableText }).firstOrNull()
    }.orEmpty()

    /** In Keyboard Shortcuts, the first Esc clears the filter, the second closes the dialog. */
    private suspend fun shortcutsDialogFilter() {
        focusStage()
        press(StudioActions.KeyboardShortcuts)
        val search = waitForTag("ciacola-shortcuts-search", timeoutMs = 5_000)
        if (search == null) {
            check("shortcuts-dialog-opens", false)
            return
        }
        delay(600)
        typeText("zoom")
        delay(400)
        capture("shortcuts-filtered")
        key(KeyEvent.VK_ESCAPE)
        delay(500)
        val stillOpen = node("ciacola-shortcuts-search") != null
        val cleared = stillOpen && shortcutsQuery().isEmpty()
        check("first-esc-clears-shortcuts-filter", stillOpen && cleared, "open=$stillOpen query='${shortcutsQuery()}'")
        if (stillOpen) {
            key(KeyEvent.VK_ESCAPE)
            delay(500)
        }
        check("second-esc-closes-shortcuts", node("ciacola-shortcuts-search") == null)
        if (node("ciacola-shortcuts-search") != null) {
            key(KeyEvent.VK_ESCAPE)
            delay(400)
        }
    }

    /** Esc leaves Review for Edit, as it leaves Present. */
    private suspend fun reviewEsc() {
        focusStage()
        press(StudioActions.ReviewMode)
        val inReview = waitFor { node("ciacola-app-bar-mode-review")?.isSelected == true }
        delay(1_200)
        // The Review panel opens in a window of its own; the Story window gets the keyboard back.
        SwingUtilities.invokeAndWait { studioWindow().toFront() }
        click(studioWindow().x + studioWindow().width / 2, studioWindow().y + 12)
        delay(400)
        capture("review")
        press(StudioActions.Cancel)
        val backInEdit = waitFor { node("ciacola-app-bar-mode-edit")?.isSelected == true }
        check("esc-leaves-review", inReview && backInEdit, "review=$inReview edit=$backInEdit")
        capture("review-after-esc")
    }

    private fun studioWindow(): Window = Window.getWindows()
        .filter { it.isShowing && it is Frame && it.title.endsWith(" - Story") }
        .maxBy { it.width * it.height }

    private fun node(tag: String): AutomatorNode? {
        automator.refreshWindows()
        return runCatching { automator.findOneByTestTag(tag) }.getOrNull()
    }

    private fun focusedNodes(): List<AutomatorNode> {
        automator.refreshWindows()
        return automator.allNodes().filter { it.isFocused }
    }

    private fun focusName(): String = focusedNodes().joinToString { n ->
        listOfNotNull(n.testTag, n.contentDescription).joinToString("/").ifEmpty { "(untagged ${n.boundsOnScreen})" }
    }.ifEmpty { "(no focused node)" }

    private fun focusInside(bounds: Rectangle): Boolean = focusedNodes().any { bounds.contains(it.centerOnScreen) }

    /**
     * Tab moved focus only in the popup at [bounds]. The popup is a window with its own focus, and the
     * Story window keeps its own while it is in the background: a stage that had the keyboard before the
     * popup opened still reports focus. So the stage may be focused behind the popup, but nothing else in
     * the Story window may be, and the stage must stay as it was before the first Tab ([stageBehind]): a
     * Tab that moves focus in the Story window takes it from the stage.
     */
    private fun focusOnlyInside(bounds: Rectangle, stageBehind: Boolean): Boolean {
        val (stage, others) = focusedNodes().partition { it.testTag == REVIEW_STAGE }
        return stage.isNotEmpty() == stageBehind && others.isNotEmpty() && others.all { bounds.contains(it.centerOnScreen) }
    }

    private fun stageHasFocus(): Boolean {
        val stage = node(REVIEW_STAGE)?.boundsOnScreen ?: return false
        // The stage itself (or a node on it), not the window's focus root around the whole window.
        return focusedNodes().any { it.testTag == REVIEW_STAGE || stage.contains(it.boundsOnScreen) }
    }

    private fun notesFocused(): Boolean = focusedNodes().any { it.testTag == SpeakerNotesPanelTags.FIELD }

    private fun notesText(): String = node(SpeakerNotesPanelTags.FIELD)?.editableText.orEmpty()

    private fun shortcutsQuery(): String = node("ciacola-shortcuts-search")?.let { search ->
        (listOfNotNull(search.editableText) + search.children.mapNotNull { it.editableText }).firstOrNull { it.isNotEmpty() }
    }.orEmpty()

    private fun selectionHandles(): Int {
        automator.refreshWindows()
        return automator.allNodes().count { it.testTag?.startsWith("ciacola-doc-stage-handles-") == true }
    }

    private fun playButton(): String? = node("ciacola-timeline-play")?.contentDescription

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
            node(tag)?.let { return it }
            delay(100)
        }
        return null
    }

    private fun texts(n: AutomatorNode?): List<String> = if (n == null) emptyList() else n.texts + n.children.flatMap(::texts)

    private fun slide(): Int? = Regex("Slide (\\d+) of").find(texts(node("ciacola-app-bar-breadcrumb")).joinToString(" "))
        ?.groupValues?.get(1)?.toInt()

    /** An empty corner of the stage: takes the keyboard without selecting an element. */
    private suspend fun focusStage() {
        val stage = checkNotNull(waitForTag(REVIEW_STAGE, timeoutMs = 5_000)).boundsOnScreen
        click(stage.x + 6, stage.y + stage.height - 6)
        press(StudioActions.Cancel)
        delay(300)
    }

    private suspend fun goToSlide(target: Int) {
        repeat(30) {
            val at = slide() ?: return@repeat
            if (at == target) {
                delay(600)
                return
            }
            press(if (at < target) StudioActions.NextSlide else StudioActions.PreviousSlide)
            delay(700)
        }
    }

    private suspend fun click(x: Int, y: Int) {
        robot.mouseMove(x, y)
        delay(120)
        robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
        delay(60)
        robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
        delay(250)
    }

    private suspend fun key(code: Int) = keyWith(code)

    private suspend fun tab() = key(KeyEvent.VK_TAB)

    private suspend fun keyWith(code: Int, vararg modifiers: Int) {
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
        delay(60)
    }

    private suspend fun typeText(text: String) {
        for (c in text) {
            val code = KeyEvent.getExtendedKeyCodeForChar(c.code)
            keyWith(code)
        }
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
        keyWith(stroke.key.nativeKeyCode, *modifiers.toIntArray())
    }

    /** The on-screen part of the Studio window, saved to `CIACOLA_SPECTRE_CAPTURE_DIR` when it is set. */
    private fun capture(name: String) {
        val dir = defaultSpectreCaptureDir() ?: return
        val window = studioWindow()
        val shown = Rectangle(window.locationOnScreen, window.size)
            .intersection(GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds)
        ImageIO.write(robot.createScreenCapture(shown), "png", File(dir, "esc-tab-focus-$theme-$name.png"))
    }

    private companion object {
        const val THEME_SHEET = "ciacola-theme-dialog"
        const val REVIEW_STAGE = "ciacola-review-stage"
        const val ISSUES_DOCK = "ciacola-issues-dock"
    }
}
