package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.jetbrains.skiko.hostOs
import org.junit.Rule

/**
 * Keys added to the keymap registry, pressed in a real Studio window: Bring to Front and Send to
 * Back reorder the selected element, `⌘G` and `⌘K` both open Jump to Slide, and the Keyboard
 * Shortcuts window lists page keys as words.
 */
class KeymapMenuGapsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private val primary = if (hostOs.isMacOS) InputEvent.META_DOWN_MASK else InputEvent.CTRL_DOWN_MASK

    @Test
    fun bringToFrontAndSendToBackReorderTheSelectedElement(): Unit = runSpectreTest(timeout = 120.seconds) {
        with(qa.launchStudio(worker = "keymap-gaps")) {
            onUi { studioWorkspace.activeTab = StudioInspectorTab.Design }
            settle()
            // A stage press gives the stage the keyboard; then pick a top-level element in the middle.
            automator.click(stageText("FOUNDATION / PROVISIONAL", exact = true))
            settle()
            fun order() = checkNotNull(elementController.activeSlide()).nodes.map { it.id }
            val start = order()
            assertTrue(start.size >= 3, "the slide has enough elements to reorder: $start")
            val target = start[1]
            onUi { elementController.selectNode(target) }
            settle()
            assertTrue(review.stageHasFocus, "the stage holds the keyboard")

            automator.pressKey(KeyEvent.VK_CLOSE_BRACKET, primary or InputEvent.SHIFT_DOWN_MASK)
            automator.waitUntil(description = "⇧⌘] brings the element to the front", timeout = 5.seconds) {
                order().last() == target
            }
            saveScreenshot("keymap-gaps-bring-to-front.png")
            automator.pressKey(KeyEvent.VK_OPEN_BRACKET, primary or InputEvent.SHIFT_DOWN_MASK)
            automator.waitUntil(description = "⇧⌘[ sends the element to the back", timeout = 5.seconds) {
                order().first() == target
            }
            assertEquals(start.filter { it != target }, order().drop(1), "the other elements keep their order")
            assertEquals("Send to back", store.undoLabel, "each press is one Undo step")
        }
    }

    @Test
    fun cmdGAndCmdKOpenTheSameJumpToSlideField(): Unit = runSpectreTest(timeout = 120.seconds) {
        with(qa.launchStudio(worker = "keymap-gaps")) {
            automator.click(stageText("FOUNDATION / PROVISIONAL", exact = true))
            settle()
            onUi { elementController.selectNode(null) }
            settle()
            for (key in listOf(KeyEvent.VK_G, KeyEvent.VK_K)) {
                automator.pressKey(key, primary)
                automator.waitUntil(description = "${KeyEvent.getKeyText(key)} opens Jump to Slide", timeout = 5.seconds) {
                    presenter.jumpDialogOpen
                }
                assertTrue(!studioWorkspace.overviewOpen, "${KeyEvent.getKeyText(key)} does not open the Overview")
                saveScreenshot("keymap-gaps-jump-${KeyEvent.getKeyText(key).lowercase()}.png")
                automator.pressKey(KeyEvent.VK_ESCAPE)
                automator.waitUntil(description = "Esc closes Jump to Slide", timeout = 5.seconds) { !presenter.jumpDialogOpen }
                settle()
            }
        }
    }

    @Test
    fun theShortcutsWindowWritesPageKeysAsWordsAndListsTheNewKeys(): Unit = runSpectreTest(timeout = 120.seconds) {
        with(qa.launchStudio(worker = "keymap-gaps")) {
            onUi { studioWorkspace.shortcutsDialogOpen = true }
            automator.waitUntil(description = "Keyboard Shortcuts window", timeout = 10.seconds) {
                Window.getWindows().any { it.isShowing && (it as? java.awt.Dialog)?.title == "Keyboard Shortcuts" }
            }
            automator.waitUntil(description = "shortcut rows", timeout = 10.seconds) {
                automator.findByTestTag("ciacola-shortcuts-row").isNotEmpty()
            }
            // The list is lazy: the search field brings each row into view.
            suspend fun search(query: String, expected: String) {
                automator.click(automator.waitForNode(tag = "ciacola-shortcuts-search", timeout = 5.seconds))
                automator.pressKey(KeyEvent.VK_A, primary)
                automator.typeText(query)
                automator.waitUntil(description = "the shortcuts list shows '$expected'", timeout = 5.seconds) {
                    automator.findByText(expected, exact = false).isNotEmpty()
                }
            }
            search("build step", "Page Down")
            assertTrue(automator.findByText("⇟", exact = false).isEmpty(), "no ⇟ glyph")
            search("to front", "Bring the selected elements to front")
            search("fine step", "Fine step (step ÷ 10)")
            // The Layers tree split the old "Expand / collapse a group" row into one row per key (#568).
            search("a group", "Expand a group, then go to its first layer")
            search("a group", "Collapse a group, then go to the parent group")
            onUi { studioWorkspace.shortcutsDialogOpen = false }
        }
    }
}
