@file:OptIn(ExperimentalJewelApi::class, ExperimentalTestApi::class)

package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.skiko.hostOs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StudioShortcutReferenceTest {
    @Test
    fun keyboardShortcutsIsBoundToF1AndPrimarySlash() {
        val linux = StudioKeymap(isMac = false)
        val mac = StudioKeymap(isMac = true)
        assertEquals(KeyShortcut(Key.F1), linux.keyShortcut(StudioActions.KeyboardShortcuts))
        assertEquals(
            listOf(
                JewelKeySequence(JewelKeyStroke(Key.F1)),
                JewelKeySequence(JewelKeyStroke(Key.Slash, ctrl = true)),
                JewelKeySequence(JewelKeyStroke(Key.NumPadDivide, ctrl = true)),
            ),
            linux.keymap.shortcutsFor(StudioActions.KeyboardShortcuts.id),
        )
        assertEquals(
            listOf(
                JewelKeySequence(JewelKeyStroke(Key.F1)),
                JewelKeySequence(JewelKeyStroke(Key.Slash, meta = true)),
                JewelKeySequence(JewelKeyStroke(Key.NumPadDivide, meta = true)),
            ),
            mac.keymap.shortcutsFor(StudioActions.KeyboardShortcuts.id),
        )
        assertEquals("Help", StudioActions.KeyboardShortcuts.category)
    }

    @Test
    fun notationMatchesTheVendoredDisplayTextOnThisHost() {
        val strokes = StudioKeymap().definitions().flatMap { it.defaultShortcuts.map { s -> s.first } } +
            StudioShortcutReference.localEntries.flatMap { entry ->
                entry.keys.filterIsInstance<ShortcutKeys.Stroke>().map { it.toJewelKeyStroke(hostOs.isMacOS) }
            }
        for (stroke in strokes) {
            assertEquals(stroke.displayText(), shortcutNotation(stroke, hostOs.isMacOS), "notation drifted for $stroke")
        }
    }

    @Test
    fun rowsRenderBothNotationsWithoutMacGlyphsOffMac() {
        val other = StudioShortcutReference.rows(isMac = false)
        val mac = StudioShortcutReference.rows(isMac = true)
        assertEquals(other.map { it.title }, mac.map { it.title })
        for (row in other) {
            for (key in row.keys) {
                for (glyph in listOf("⌘", "⌥", "⇧", "⌃", "↩")) assertTrue(glyph !in key, "${row.title}: $key")
            }
        }
        val help = other.single { it.title == "Keyboard Shortcuts" }
        assertEquals(listOf("F1", "Ctrl+/"), help.keys)
        assertEquals(listOf("F1", "⌘/"), mac.single { it.title == "Keyboard Shortcuts" }.keys)
    }

    @Test
    fun filterMatchesTitleContextAndKeys() {
        val rows = StudioShortcutReference.rows(isMac = false)
        assertTrue(StudioShortcutReference.filter(rows, "undo").any { it.title == "Undo" })
        assertTrue(StudioShortcutReference.filter(rows, "help").all { it.context == "Help" || "help" in it.title.lowercase() })
        assertTrue(StudioShortcutReference.filter(rows, "ctrl+shift+z").any { it.title == "Redo" })
        assertTrue(StudioShortcutReference.filter(rows, "no such shortcut").isEmpty())
        assertEquals(rows, StudioShortcutReference.filter(rows, "  "))
    }

    @Test
    fun filterFindsARowWithAllTheWordsInAnyOrder() {
        val rows = StudioShortcutReference.rows(isMac = false)
        fun found(query: String) = StudioShortcutReference.filter(rows, query).map { it.title }
        assertTrue("Next / previous build step" in found("step  next"), "words apart, in another order")
        assertTrue("Reset the timer" in found("timer presenter"), "one word in the title, one in the context")
        assertTrue("Redo" in found("ctrl+shift+z redo"), "one word in the title, one in the keys")
        assertEquals(emptyList(), found("timer zzz"), "every word must match")
    }

    @Test
    fun panelFocusesSearchFiltersAndShowsAnEmptyState() = runComposeUiTest {
        val rows = StudioShortcutReference.rows(isMac = false)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(560.dp, 2_000.dp)) { KeyboardShortcutsPanel(rows) }
            }
        }
        waitForIdle()
        val search = onNodeWithTag("ciacola-shortcuts-search", useUnmergedTree = true)
        search.assertIsFocused()
        val all = onAllNodesWithTag("ciacola-shortcuts-row", useUnmergedTree = true).fetchSemanticsNodes().size
        assertTrue(all > 5)

        search.performTextInput("redo")
        waitForIdle()
        onNodeWithText("Redo").assertExists()
        assertTrue(onAllNodesWithTag("ciacola-shortcuts-row", useUnmergedTree = true).fetchSemanticsNodes().size < all)

        search.performTextInput("zzz")
        waitForIdle()
        onNodeWithTag("ciacola-shortcuts-empty", useUnmergedTree = true).assertExists()
    }
}
