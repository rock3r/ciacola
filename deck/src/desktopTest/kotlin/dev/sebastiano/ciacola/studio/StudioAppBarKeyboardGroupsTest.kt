package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.document.InsertElementKind
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The App Bar follows the toolbar rule (#240): like IntelliJ's main toolbar it has a left part (deck
 * switcher, Overview, breadcrumb), the mode switch and a right part (the actions), and each part is
 * one Tab stop. Inside a part, the arrow keys, `Home` and `End` move a highlight, skipping disabled
 * controls, and `Enter` or `Space` runs the highlighted control. A popup and the mode switch keep
 * their own keys.
 */
@OptIn(ExperimentalTestApi::class)
class StudioAppBarKeyboardGroupsTest {

    private val left = "ciacola-app-bar-left"
    private val right = "ciacola-app-bar-right"
    private val mode = "ciacola-app-bar-mode"

    private class Calls {
        var undo by mutableIntStateOf(0)
        var redo by mutableIntStateOf(0)
        var theme by mutableIntStateOf(0)
        var issues by mutableIntStateOf(0)
        var timeline by mutableIntStateOf(0)
        var presenter by mutableIntStateOf(0)
        var inspector by mutableIntStateOf(0)
        var overview by mutableIntStateOf(0)
        var quickJump by mutableIntStateOf(0)
        var modes = mutableListOf<StudioMode>()
        var leakedArrows = 0
    }

    private fun ComposeUiTest.showAppBar(canUndo: Boolean = true): Calls {
        val calls = Calls()
        setKeymapContent {
            var currentMode by mutableStateOf(StudioMode.Edit)
            val model = StudioAppBarModel(
                breadcrumb = "Slide 1 of 5",
                mode = currentMode,
                canUndo = canUndo,
                canRedo = true,
                saveState = StudioSaveState.Saved,
                themeOpen = false,
                issuesOpen = false,
                timelineOpen = false,
                presenterOpen = false,
                errorCount = 0,
                warningCount = 0,
            )
            val actions = StudioAppBarActions(
                onSelectMode = {
                    calls.modes += it
                    currentMode = it
                },
                onUndo = { calls.undo++ },
                onRedo = { calls.redo++ },
                onToggleTheme = { calls.theme++ },
                onToggleIssues = { calls.issues++ },
                onToggleTimeline = { calls.timeline++ },
                onTogglePresenter = { calls.presenter++ },
                onToggleInspector = { calls.inspector++ },
                onToggleOverview = { calls.overview++ },
                onOpenQuickJump = { calls.quickJump++ },
                onInsertElement = { _: InsertElementKind -> },
                onInsertSlide = {},
            )
            CiacolaJewelTheme(isDark = true) {
                // Anything that would reach the window's playhead keys lands here.
                Column(
                    Modifier.size(1_500.dp, 300.dp).onKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && event.key in Arrows) calls.leakedArrows++
                        false
                    },
                ) {
                    Box(Modifier.size(10.dp).focusable().testTag("before"))
                    Box(Modifier.width(1_400.dp)) {
                        StudioAppBar(
                            model = model,
                            actions = actions,
                            deckSwitcher = {
                                DeckSwitcherDropdown(
                                    activeDeck = DeckCatalog.foundation,
                                    onSelectDeck = {},
                                    entries = listOf(DeckCatalog.foundation),
                                )
                            },
                        )
                    }
                    Box(Modifier.size(10.dp).focusable().testTag("after"))
                }
            }
        }
        waitForIdle()
        return calls
    }

    /** The tag of the focused node, or of its nearest tagged ancestor (the mode switch focuses a segment inside it). */
    private fun ComposeUiTest.focusedTag(): String? {
        var node = onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
        while (node != null) {
            node.config.getOrNull(SemanticsProperties.TestTag)?.let { return it }
            node = node.parent
        }
        return null
    }

    private fun ComposeUiTest.state(tag: String): String? =
        onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    private fun ComposeUiTest.press(tag: String, key: Key) {
        onNodeWithTag(tag, useUnmergedTree = true).performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.shiftTab(tag: String) {
        onNodeWithTag(tag, useUnmergedTree = true).performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
        waitForIdle()
    }

    private fun ComposeUiTest.focus(tag: String) {
        onNodeWithTag(tag, useUnmergedTree = true).requestFocus()
        waitForIdle()
    }

    private fun ComposeUiTest.exists(tag: String): Boolean =
        onAllNodes(androidx.compose.ui.test.hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `Tab stops once on each part of the bar and Shift+Tab walks back`() = runDesktopComposeUiTest(width = 1_600, height = 400) {
        showAppBar()
        focus("before")
        press("before", Key.Tab)
        assertEquals(left, focusedTag(), "one Tab reaches the left part")
        press(left, Key.Tab)
        assertEquals(mode, focusedTag(), "the next Tab reaches the mode switch, with no stop on the deck switcher, Overview or breadcrumb")
        press(focusedTag()!!, Key.Tab)
        assertEquals(right, focusedTag(), "the next Tab reaches the actions")
        press(right, Key.Tab)
        assertEquals("after", focusedTag(), "the next Tab leaves the bar, with no stop on its buttons")

        shiftTab("after")
        assertEquals(right, focusedTag(), "Shift+Tab comes back to the actions as one stop")
        shiftTab(right)
        assertEquals(mode, focusedTag())
        shiftTab(focusedTag()!!)
        assertEquals(left, focusedTag())
        shiftTab(left)
        assertEquals("before", focusedTag())
    }

    @Test
    fun `arrows Home and End move the highlight and never reach the playhead keys`() = runDesktopComposeUiTest(width = 1_600, height = 400) {
        val calls = showAppBar()
        focus(right)
        assertEquals("Undo, 1 of 10", state(right))
        press(right, Key.DirectionRight)
        assertEquals("Redo, 2 of 10", state(right))
        press(right, Key.MoveEnd)
        assertEquals("More actions, 10 of 10", state(right))
        press(right, Key.DirectionRight)
        assertEquals("More actions, 10 of 10", state(right), "Right stops at the end")
        press(right, Key.DirectionLeft)
        assertEquals("Inspector, 9 of 10", state(right))
        press(right, Key.MoveHome)
        assertEquals("Undo, 1 of 10", state(right))

        focus(left)
        assertEquals("Switch deck, 1 of 3", state(left))
        press(left, Key.DirectionRight)
        assertEquals("Show Overview, 2 of 3", state(left))
        press(left, Key.MoveEnd)
        assertEquals("Jump to slide, 3 of 3", state(left))
        press(left, Key.MoveHome)
        assertEquals("Switch deck, 1 of 3", state(left))

        assertEquals(0, calls.leakedArrows, "the arrows stay in the bar")
        assertEquals(listOf(0, 0, 0, 0), listOf(calls.undo, calls.redo, calls.overview, calls.quickJump), "moving runs nothing")
    }

    @Test
    fun `Enter and Space run the highlighted control and keep the keyboard in the bar`() = runDesktopComposeUiTest(width = 1_600, height = 400) {
        val calls = showAppBar()
        focus(right)
        press(right, Key.Enter)
        assertEquals(1, calls.undo)
        press(right, Key.DirectionRight)
        press(right, Key.Spacebar)
        assertEquals(1, calls.redo)
        press(right, Key.DirectionRight)
        press(right, Key.Enter)
        assertEquals(1, calls.theme)
        press(right, Key.DirectionRight)
        assertEquals("Insert, 4 of 10", state(right))
        press(right, Key.DirectionRight)
        press(right, Key.Spacebar)
        assertEquals(1, calls.issues, "Space on the Issues badge shows the issues")
        repeat(2) { press(right, Key.DirectionRight) }
        assertEquals("Timeline tracks, 7 of 10", state(right))
        press(right, Key.Spacebar)
        assertEquals(1, calls.timeline)
        press(right, Key.DirectionRight)
        press(right, Key.Enter)
        assertEquals(1, calls.presenter)
        press(right, Key.DirectionRight)
        press(right, Key.Spacebar)
        assertEquals(1, calls.inspector)
        assertEquals(right, focusedTag(), "the actions keep the keyboard after a run")

        focus(left)
        press(left, Key.DirectionRight)
        press(left, Key.Enter)
        assertEquals(1, calls.overview)
        press(left, Key.DirectionRight)
        press(left, Key.Spacebar)
        assertEquals(1, calls.quickJump)
        assertEquals(left, focusedTag())
    }

    @Test
    fun `a disabled Undo is skipped by the arrows Home and Enter`() = runDesktopComposeUiTest(width = 1_600, height = 400) {
        val calls = showAppBar(canUndo = false)
        focus(right)
        assertEquals("Redo, 2 of 10", state(right), "the highlight starts on the first control that can run")
        press(right, Key.DirectionLeft)
        assertEquals("Redo, 2 of 10", state(right), "Left skips the disabled Undo")
        press(right, Key.MoveEnd)
        press(right, Key.MoveHome)
        assertEquals("Redo, 2 of 10", state(right), "Home skips it too")
        press(right, Key.Enter)
        assertEquals(0, calls.undo)
        assertEquals(1, calls.redo)
        val undo = onNodeWithTag("ciacola-app-bar-undo", useUnmergedTree = true).fetchSemanticsNode()
        assertTrue(SemanticsProperties.Disabled in undo.config, "Undo stays a disabled Jewel button")
    }

    @Test
    fun `popups open from the keyboard and keep their own keys`() = runDesktopComposeUiTest(width = 1_600, height = 400) {
        showAppBar()
        // The deck switcher's menu opens on Enter and takes the arrows; the group's highlight stays.
        focus(left)
        press(left, Key.Enter)
        assertTrue(exists("ciacola-deck-switcher-popup"), "Enter opens the deck switcher")
        press("ciacola-deck-switcher-popup", Key.DirectionDown)
        press("ciacola-deck-switcher-popup", Key.Escape)
        assertTrue(!exists("ciacola-deck-switcher-popup"), "Esc closes the deck switcher")
        assertEquals("Switch deck, 1 of 3", state(left), "keys in the popup never moved the group's highlight")

        // Insert and ⋯ open their menus on Space and Enter.
        focus(right)
        repeat(3) { press(right, Key.DirectionRight) }
        press(right, Key.Spacebar)
        assertTrue(exists("ciacola-app-bar-insert-menu"), "Space opens the Insert menu")
        press("ciacola-app-bar-insert-menu", Key.Escape)
        assertTrue(!exists("ciacola-app-bar-insert-menu"), "Esc closes the Insert menu")

        focus(right)
        press(right, Key.MoveEnd)
        press(right, Key.Enter)
        assertTrue(exists("ciacola-app-bar-overflow-menu"), "Enter opens ⋯")
        press("ciacola-app-bar-overflow-menu", Key.Escape)
        assertTrue(!exists("ciacola-app-bar-overflow-menu"))
    }

    @Test
    fun `the mode switch keeps its arrows`() = runDesktopComposeUiTest(width = 1_600, height = 400) {
        val calls = showAppBar()
        focus(left)
        press(left, Key.Tab)
        assertEquals(mode, focusedTag())
        press(focusedTag()!!, Key.DirectionRight)
        assertEquals(listOf(StudioMode.Review), calls.modes, "Right on the mode switch picks the next mode")
        assertEquals(mode, focusedTag())
    }

    private companion object {
        val Arrows = setOf(Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown)
    }
}

/**
 * Gives the keyboard to the App Bar's [group] and moves its highlight to the control named [label]
 * (an [AppBarItem.label]), as a keyboard user does: `Home`, then `Right` until it is there.
 */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.highlightAppBarItem(label: String, group: String = "ciacola-app-bar-right") {
    val node = onNodeWithTag(group, useUnmergedTree = true)
    node.requestFocus()
    waitForIdle()
    node.performKeyInput { pressKey(Key.MoveHome) }
    waitForIdle()
    repeat(AppBarItem.entries.size) {
        val state = node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription).orEmpty()
        if (state.startsWith("$label, ")) return
        node.performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
    }
    error("$label is not in the App Bar's $group: ${node.fetchSemanticsNode().config}")
}
