@file:OptIn(ComposeToolingApi::class)

package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.tooling.ComposeToolingApi
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import dev.sebastiano.ciacola.presenter.StageCurtain
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.event.KeyEvent
import java.io.File
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * The last Studio chrome on stock Jewel focus and icons (#152, #201), in a real Studio window on the
 * foundation sample deck, in the dark and the light theme:
 * - The Review mode HUD keeps the keyboard. Real Tab presses reach its Inspect toggle and its Open
 *   panel button right after the switch to Review, and the toggle still has the keyboard after the
 *   stage's focus settling is over. A focus move that is not a click or a Tab (as an assistive tool
 *   makes) also stays on the toggle. Space and Enter toggle Inspect, and Enter opens the panel.
 * - The timeline transport buttons, the playhead readout and the Presenter step buttons are stock
 *   Jewel buttons: Space or Enter on a focused one runs it. The transport buttons and the readout
 *   are one Tab stop (#240): the group takes the keyboard, and the arrows highlight a button.
 * - Each focused control is cropped to the capture directory (`CIACOLA_SPECTRE_CAPTURE_DIR`, else
 *   the QA evidence directory). Each path is printed as `CHROME_LEFTOVERS_EVIDENCE`.
 */
class ChromeLeftoversSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun theChromeKeepsTheKeyboardInTheDarkTheme(): Unit = runSpectreTest(timeout = 240.seconds) {
        drive(DeckThemePreset.StageDark, "dark")
    }

    @Test
    fun theChromeKeepsTheKeyboardInTheLightTheme(): Unit = runSpectreTest(timeout = 240.seconds) {
        drive(DeckThemePreset.KeynoteLight, "light")
    }

    private suspend fun drive(preset: DeckThemePreset, theme: String) {
        val studio = qa.launchStudio(preset = preset, deckId = "foundation", worker = "chrome-leftovers-$theme")
        try {
            with(studio) {
                settle()
                openTimeline()
                restOnBeat(1, 0)

                // Timeline transport: the highlighted icon button and the readout. The transport group
                // has the keyboard, and the arrows move its highlight to Next (#240).
                highlightTransport("Next Build Step")
                saveCrop("$theme-transport-button-focused.png", checkNotNull(tagBounds("ciacola-doc-timeline-playhead-readout")).union(checkNotNull(tagBounds("ciacola-timeline-prev-beat"))))
                val beforeNext = onUi { controller.currentPresentedBeatIndex to controller.currentPresentedSceneIndex }
                press(KeyEvent.VK_ENTER)
                val afterNext = onUi { controller.currentPresentedBeatIndex to controller.currentPresentedSceneIndex }
                assertTrue(afterNext != beforeNext, "Enter on the focused Next button steps: $beforeNext -> $afterNext")
                // The readout is a button only where Go to Slide exists (the app, not this harness);
                // TimelineReadoutTest covers the button. Here it is plain text with no ring.
                val readout = "ciacola-doc-timeline-playhead-readout"
                saveCrop("$theme-playhead-readout.png", checkNotNull(tagBounds(readout)))
                if (onEdt { unmergedNode(readout)?.config?.getOrNull(SemanticsProperties.Role) } != null) {
                    highlightTransport("Go to Slide")
                    saveCrop("$theme-playhead-readout-focused.png", checkNotNull(tagBounds(readout)))
                    assertEquals("Button", onEdt { unmergedNode(readout)?.config?.getOrNull(SemanticsProperties.Role)?.toString() }, "the readout is a button")
                }

                // Each surface runs even when an earlier one fails, so every crop is saved.
                val failures = mutableListOf<String>()
                for ((name, section) in listOf<Pair<String, suspend () -> Unit>>(
                    "Loop header" to { loopHeaderHasNoGlyph(theme) },
                    "Presenter" to { presenterButtonsAreStock(theme) },
                    "Review HUD" to { reviewHudKeepsTheKeyboard(theme) },
                )) {
                    try {
                        section()
                    } catch (e: AssertionError) {
                        failures += "$name: ${e.message}"
                        println("CHROME_LEFTOVERS_FAILURE $name: ${e.message}")
                    }
                }
                if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
            }
        } finally {
            studio.close()
        }
    }

    /** An opened loop's header, when the sample deck has a loop: an icon, not a text glyph. */
    private suspend fun QaStudio.loopHeaderHasNoGlyph(theme: String) {
        val loop = onUi { controller.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>().firstOrNull() }
            ?: return
        onUi { controller.enterLoopSubComp(loop.loopId) }
        settle()
        try {
            tagBounds("ciacola-subcomp-track-label")?.let { saveCrop("$theme-loop-header.png", it, padding = 40) }
            assertTrue(allText().none { "⟳" in it }, "the loop row draws no '⟳' glyph")
        } finally {
            onUi { controller.exitLoopSubComp() }
            settle()
        }
    }

    /**
     * Real Tab presses reach the Review mode HUD as one Tab stop (#240), and it keeps the keyboard
     * while Studio puts the keyboard back on the stage after the mode change. Inside the HUD, the
     * arrows, Home and End move the highlight, and Enter or Space runs the highlighted control.
     */
    private suspend fun QaStudio.reviewHudKeepsTheKeyboard(theme: String) {
        val hud = "ciacola-review-mode-hud"
        val inspect = "ciacola-review-mode-inspect"
        fun highlighted(): String? = onEdt { unmergedNode(hud)?.config?.getOrNull(SemanticsProperties.StateDescription) }
        onUi { studioWorkspace.switchMode(StudioMode.Edit) }
        settle()
        // F3 enters Review, as the user does. The Tab presses start at once, inside the time
        // where Studio puts the keyboard back on the stage after a mode change.
        inputFor(window).tap(KeyEvent.VK_F3)
        automator.waitForNode(tag = inspect, timeout = 5.seconds)
        tabUntilFocused(hud)
        assertEquals(false, isFocused(inspect), "the Inspect toggle is not a Tab stop of its own")
        assertEquals("Inspect, 1 of 2", highlighted(), "the HUD takes the keyboard with Inspect highlighted")
        saveCrop("$theme-review-hud-inspect-focused.png", checkNotNull(tagBounds(hud)))
        delay(2_500)
        settle()
        assertEquals(true, isFocused(hud), "the HUD keeps the keyboard after the mode settles")
        assertEquals("Inspect, 1 of 2", highlighted(), "Inspect stays highlighted after the mode settles")

        assertEquals(ToggleableState.On, toggleState(inspect), "Review mode starts with Inspect on")
        val slideBefore = onUi { controller.currentPresentedSceneIndex to controller.currentPresentedBeatIndex }
        press(KeyEvent.VK_SPACE)
        assertEquals(ToggleableState.Off, toggleState(inspect), "Space turns Inspect off")
        assertEquals(slideBefore, onUi { controller.currentPresentedSceneIndex to controller.currentPresentedBeatIndex }, "Space on the HUD does not step the slide")
        assertEquals(true, isFocused(hud), "the HUD keeps the keyboard after Space")
        press(KeyEvent.VK_ENTER)
        assertEquals(ToggleableState.On, toggleState(inspect), "Enter turns Inspect on")

        // The arrows move the highlight, and never step the slide behind the HUD.
        press(KeyEvent.VK_RIGHT)
        assertEquals("Open panel, 2 of 2", highlighted(), "Right highlights Open panel")
        saveCrop("$theme-review-hud-open-panel-focused.png", checkNotNull(tagBounds(hud)))
        press(KeyEvent.VK_HOME)
        assertEquals("Inspect, 1 of 2", highlighted(), "Home highlights Inspect")
        press(KeyEvent.VK_END)
        assertEquals("Open panel, 2 of 2", highlighted(), "End highlights Open panel")
        assertEquals(slideBefore, onUi { controller.currentPresentedSceneIndex to controller.currentPresentedBeatIndex }, "the arrows on the HUD do not step the slide")

        onUi { reviewWindow.visible = false }
        settle()
        press(KeyEvent.VK_ENTER)
        automator.waitUntil(description = "Enter on Open panel shows the Review panel", timeout = 5.seconds) { reviewWindow.visible }
        onUi { reviewWindow.visible = false }
        settle()

        // A focus move that is neither a click nor a Tab, right after the switch, stays put too. The
        // HUD came back with the mode, so it starts again on Inspect.
        onUi { studioWorkspace.switchMode(StudioMode.Edit) }
        settle()
        onUi { studioWorkspace.switchMode(StudioMode.Review) }
        automator.waitForNode(tag = inspect, timeout = 5.seconds)
        settle()
        focus(hud)
        delay(2_500)
        settle()
        assertEquals(true, isFocused(hud), "a programmatic focus move to the HUD is not undone")
        assertEquals("Inspect, 1 of 2", highlighted(), "after a mode switch the HUD starts on Inspect")
        press(KeyEvent.VK_SPACE)
        assertEquals(ToggleableState.Off, toggleState(inspect), "Space turns Inspect off")
        onUi { studioWorkspace.switchMode(StudioMode.Edit) }
        settle()
    }

    /** The Presenter's step and font size buttons are stock Jewel buttons that Enter and Space run. */
    private suspend fun QaStudio.presenterButtonsAreStock(theme: String) {
        val presenterWindow = openPresenterWindow()
        val prev = "ciacola-presenter-prev-beat"
        val next = "ciacola-presenter-next-beat"
        focus(next, presenterWindow)
        val prevBounds = checkNotNull(tagBounds(prev, presenterWindow))
        val nextBounds = checkNotNull(tagBounds(next, presenterWindow))
        saveCrop("$theme-presenter-step-focused.png", prevBounds.union(nextBounds), presenterWindow)
        assertEquals(
            "Next Build Step",
            onEdt { unmergedNode(next, presenterWindow)?.let { contentDescriptionUnder(it) } },
            "the Next button carries its name",
        )
        val before = onUi { presenter.currentSceneIndex to presenter.currentBeatIndex }
        press(KeyEvent.VK_SPACE, presenterWindow)
        val after = onUi { presenter.currentSceneIndex to presenter.currentBeatIndex }
        assertTrue(after != before, "Space on the focused Next button steps: $before -> $after")

        // The curtain shows as a stock toolbar button, not a filled pill, and Enter resumes the stage.
        onUi { presenter.toggleCurtain(StageCurtain.Blackout) }
        settle()
        val curtain = "ciacola-presenter-curtain-pill"
        saveCrop("$theme-presenter-curtain.png", checkNotNull(tagBounds(curtain, presenterWindow)), presenterWindow, padding = 40)
        tagBounds("ciacola-presenter-pace-pill", presenterWindow)?.let { saveCrop("$theme-presenter-pace.png", it, presenterWindow, padding = 24) }
        tagBounds("ciacola-presenter-deck-title", presenterWindow)?.let { saveCrop("$theme-presenter-deck-title.png", it, presenterWindow, padding = 24) }
        assertEquals(
            "Button",
            onEdt { unmergedNode(curtain, presenterWindow)?.config?.getOrNull(SemanticsProperties.Role)?.toString() },
            "the curtain control is a button",
        )
        focus(curtain, presenterWindow)
        press(KeyEvent.VK_ENTER, presenterWindow)
        assertEquals(StageCurtain.None, onUi { presenter.curtain }, "Enter on the curtain button resumes the live stage")

        val inc = "ciacola-presenter-notes-font-inc"
        if (unmergedNode(inc, presenterWindow) != null) {
            val size = onUi { presenter.notesFontSizeSp }
            focus(inc, presenterWindow)
            saveCrop("$theme-presenter-notes-font-focused.png", checkNotNull(tagBounds(inc, presenterWindow)), presenterWindow, padding = 40)
            press(KeyEvent.VK_ENTER, presenterWindow)
            assertTrue(onUi { presenter.notesFontSizeSp } > size, "Enter on the focused + button makes the notes larger")
        }
        closePresenterWindow()
    }

    private suspend fun QaStudio.tabUntilFocused(tag: String, target: ComposeWindow = window) {
        repeat(MAX_TABS) {
            if (isFocused(tag, target)) return
            inputFor(target).tap(KeyEvent.VK_TAB)
            delay(30)
            settle()
        }
        if (!isFocused(tag, target)) fail("$MAX_TABS Tab presses never reached $tag")
    }

    /**
     * Gives the timeline's transport group the keyboard, then moves its highlight to the button named
     * [label] with real `Home` and `→` presses.
     */
    private suspend fun QaStudio.highlightTransport(label: String) {
        val group = "ciacola-timeline-transport-group"
        fun state(): String = unmergedNode(group)?.let { node -> onEdt { node.config.getOrNull(SemanticsProperties.StateDescription) } }.orEmpty()
        focus(group)
        press(KeyEvent.VK_HOME)
        repeat(6) {
            if (state().startsWith("$label, ")) return
            press(KeyEvent.VK_RIGHT)
        }
        assertTrue(state().startsWith("$label, "), "the arrows reach $label: ${state()}")
    }

    private suspend fun QaStudio.focus(tag: String, target: ComposeWindow = window) {
        val node = checkNotNull(unmergedNode(tag, target)) { "$tag is on screen" }
        assertEquals(true, onEdt { node.config[SemanticsActions.RequestFocus].action?.invoke() }, "$tag takes the keyboard")
        settle()
        assertEquals(true, isFocused(tag, target), "$tag keeps the keyboard")
    }

    private suspend fun QaStudio.press(key: Int, target: ComposeWindow = window) {
        if (target === window) inputFor(target).tap(key) else inputFor(target).tapInRootWindow(key)
        settle()
        delay(200)
        settle()
    }

    private fun QaStudio.isFocused(tag: String, target: ComposeWindow = window): Boolean =
        onEdt { unmergedNode(tag, target)?.config?.getOrNull(SemanticsProperties.Focused) } == true

    private fun QaStudio.toggleState(tag: String, target: ComposeWindow = window): ToggleableState? =
        onEdt { unmergedNode(tag, target)?.config?.getOrNull(SemanticsProperties.ToggleableState) }

    private fun contentDescriptionUnder(node: SemanticsNode): String? =
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
            ?: node.children.firstNotNullOfOrNull(::contentDescriptionUnder)

    @OptIn(ExperimentalComposeUiApi::class)
    private fun QaStudio.allText(target: ComposeWindow = window): List<String> = onEdt {
        val out = mutableListOf<String>()
        fun visit(node: SemanticsNode) {
            node.config.getOrNull(SemanticsProperties.Text)?.forEach { out += it.text }
            node.children.forEach(::visit)
        }
        target.semanticsOwners.forEach { visit(it.unmergedRootSemanticsNode) }
        out
    }

    /** The node tagged [tag] in the unmerged semantics tree, where tags inside merged controls stay visible. */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun QaStudio.unmergedNode(tag: String, target: ComposeWindow = window): SemanticsNode? = onEdt {
        fun find(node: SemanticsNode): SemanticsNode? =
            if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) node else node.children.firstNotNullOfOrNull(::find)
        target.semanticsOwners.firstNotNullOfOrNull { find(it.unmergedRootSemanticsNode) }
    }

    private fun QaStudio.tagBounds(tag: String, target: ComposeWindow = window): Rectangle? =
        unmergedNode(tag, target)?.let { node ->
            val r = onEdt { node.boundsInWindow }
            if (r.width <= 0f || r.height <= 0f) null
            else Rectangle(r.left.roundToInt(), r.top.roundToInt(), r.width.roundToInt(), r.height.roundToInt())
        }

    private suspend fun QaStudio.saveCrop(name: String, area: Rectangle, target: ComposeWindow = window, padding: Int = 16) {
        delay(300)
        settle()
        val image = screenshot(targetWindow = target)
        val left = (area.x - padding).coerceIn(0, image.width - 1)
        val top = (area.y - padding).coerceIn(0, image.height - 1)
        val right = (area.x + area.width + padding).coerceIn(left + 1, image.width)
        val bottom = (area.y + area.height + padding).coerceIn(top + 1, image.height)
        val file = File(captureDir ?: evidenceDir, name).also { it.parentFile.mkdirs() }
        ImageIO.write(image.getSubimage(left, top, right - left, bottom - top), "png", file)
        println("CHROME_LEFTOVERS_EVIDENCE ${file.absolutePath}")
    }

    private fun <T> onEdt(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return block()
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private companion object {
        const val MAX_TABS = 80
    }
}
