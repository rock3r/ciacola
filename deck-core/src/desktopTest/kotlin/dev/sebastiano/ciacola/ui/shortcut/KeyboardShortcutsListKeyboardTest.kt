@file:OptIn(ExperimentalTestApi::class)

package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The list of the Keyboard Shortcuts dialog is one Tab stop after the search field. The arrow keys,
 * `Page Down` and `End` move a highlighted row through it and scroll that row into view, so the whole
 * list can be read with the keyboard alone.
 */
class KeyboardShortcutsListKeyboardTest {

    private fun SemanticsNodeInteraction.position(): String? =
        fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    @Test
    fun tabReachesTheListAndTheArrowsMoveThroughIt() = runComposeUiTest {
        val rows = StudioShortcutReference.rows(isMac = false)
        val total = rows.size
        setContent {
            CiacolaJewelTheme(isDark = true) {
                StudioPopupShortcutRoot {
                    Box(Modifier.size(560.dp, 360.dp)) { KeyboardShortcutsPanel(rows) }
                }
            }
        }
        waitForIdle()
        val search = onNodeWithTag("ciacola-shortcuts-search", useUnmergedTree = true)
        search.assertIsFocused()

        search.performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        val list = onNodeWithTag("ciacola-shortcuts-list")
        list.assertIsFocused()
        val first = checkNotNull(list.position())
        assertTrue(first.endsWith("1 of $total"), "the highlight starts on the first row: $first")

        list.performKeyInput { pressKey(Key.DirectionDown) }
        waitForIdle()
        assertTrue(list.position()!!.endsWith("2 of $total"), "Down moves to the next row: ${list.position()}")

        list.performKeyInput { pressKey(Key.PageDown) }
        waitForIdle()
        val paged = list.position()!!.substringAfterLast(", ").substringBefore(" of").toInt()
        assertTrue(paged > 3, "Page Down moves by a page of rows: $paged")

        list.performKeyInput { pressKey(Key.MoveEnd) }
        waitForIdle()
        assertTrue(list.position()!!.endsWith("$total of $total"), "End moves to the last row: ${list.position()}")
        onNodeWithText(rows.groupBy { it.context }.values.flatten().last().title, useUnmergedTree = true).assertIsDisplayed()

        list.performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        assertEquals(false, list.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused), "Tab leaves the list in one press")
    }

    @Test
    fun aNewSearchShowsItsFirstMatchAfterTheListWasScrolled() = runComposeUiTest {
        // The search leaves out only the first row, so its matches do not fit in the list.
        val rows = listOf(ShortcutReferenceRow("Editing", "Undo", listOf("A"))) +
            List(60) { ShortcutReferenceRow("Slides", "Slide command ${it + 1}", listOf("B")) }
        setContent {
            CiacolaJewelTheme(isDark = true) {
                StudioPopupShortcutRoot {
                    Box(Modifier.size(560.dp, 360.dp)) { KeyboardShortcutsPanel(rows) }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-shortcuts-list").performScrollToIndex(60)
        waitForIdle()
        onNodeWithText("Slide command 60", useUnmergedTree = true).assertIsDisplayed()

        onNodeWithTag("ciacola-shortcuts-search", useUnmergedTree = true).performTextInput("slide")
        waitForIdle()
        onNodeWithText("Slide command 1", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun clearingTheSearchWithAClickKeepsTheKeyboardInTheField() = runComposeUiTest {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                StudioPopupShortcutRoot {
                    Box(Modifier.size(560.dp, 360.dp)) { KeyboardShortcutsPanel(StudioShortcutReference.rows(isMac = false)) }
                }
            }
        }
        waitForIdle()
        val search = onNodeWithTag("ciacola-shortcuts-search", useUnmergedTree = true)
        search.performTextInput("undo")
        waitForIdle()

        onNodeWithTag("Jewel.Search.Clear", useUnmergedTree = true).performClick()
        waitForIdle()
        search.assertIsFocused()
    }
}
