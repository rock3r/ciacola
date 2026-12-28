package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.window.setContent
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import javax.swing.JMenuBar
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A deck file and its copy have the same deck id. With both in the list, the deck switcher and the Deck
 * menu mark only the one that is open.
 */
@OptIn(ExperimentalTestApi::class)
class OpenDeckMarkTest {
    private val other = DeckEntry(id = "other", title = "Other")
    private val original = DeckEntry(id = "talk", title = "Talk", externalFilePath = "/decks/talk.deck.json")
    private val copy = original.copy(externalFilePath = "/backup/talk.deck.json")
    private val entries = listOf(other, original, copy)

    @Test
    fun theSwitcherMarksOnlyTheOpenFile() = runComposeUiTest {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                DeckSwitcherDropdown(activeDeck = copy, onSelectDeck = {}, entries = entries)
            }
        }
        onNodeWithTag("ciacola-deck-switcher").performClick()
        waitForIdle()

        val rows = onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected) and
                hasAnyDescendant(hasTestTag("ciacola-deck-option-talk")),
            useUnmergedTree = true,
        ).fetchSemanticsNodes().sortedBy { it.positionInRoot.y }
        assertEquals(listOf(false, true), rows.map { it.config[SemanticsProperties.Selected] }, "the original, then the open copy")
    }

    @Test
    fun theSwitcherOffersTheRenamedFileOfTheOpenDeck() = runComposeUiTest {
        val renamed = original.copy(externalFilePath = "/decks/talk-final.deck.json")
        val chosen = mutableListOf<DeckEntry>()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                DeckSwitcherDropdown(activeDeck = original, onSelectDeck = { chosen += it }, entries = listOf(other, renamed))
            }
        }
        onNodeWithTag("ciacola-deck-switcher").performClick()
        waitForIdle()

        // The renamed file keeps its place in the list. The open deck comes after it.
        onAllNodesWithTag("ciacola-deck-option-talk", useUnmergedTree = true)[0].performClick()
        waitForIdle()
        assertEquals(listOf(renamed), chosen)
    }

    @Test
    fun theOpenDeckIsInTheListOnce() {
        val fromCatalog = original.copy(externalFilePath = null)
        val renamed = original.copy(externalFilePath = "/decks/talk-final.deck.json")
        assertEquals(entries, withOpenDeck(entries, copy))
        assertEquals(listOf(other, original), withOpenDeck(listOf(other, fromCatalog), original))
        assertEquals(listOf(other, fromCatalog), withOpenDeck(listOf(other, original), fromCatalog))
        assertEquals(listOf(other, renamed, original), withOpenDeck(listOf(other, renamed), original))
        assertEquals(listOf(other, original), withOpenDeck(listOf(other), original))
    }

    @Test
    fun theDeckMenuMarksOnlyTheOpenFile() = runComposeUiTest {
        val window = DeckMenuWindow(
            activeDeckProvider = { copy },
            onSelectDeck = {},
            animaticProvider = { error("The menu does not navigate") },
            isTextInputActiveProvider = { false },
            isStudioOpenProvider = { true },
            entries = entries,
        )
        val bar = JMenuBar()
        setContent {
            val parent = rememberCompositionContext()
            DisposableEffect(Unit) {
                val composition = bar.setContent(parent) { Menu("Deck") { with(window) { Menu() } } }
                onDispose { composition.dispose() }
            }
        }
        waitForIdle()

        val menu = bar.getMenu(0)
        assertEquals(listOf(false, false, true), (0 until menu.itemCount).map { menu.getItem(it).isSelected })
    }

    @Test
    fun aListThatNamesTheOpenDeckWithoutItsPathStillMarksIt() {
        val fromCatalog = original.copy(externalFilePath = null)
        assertEquals(1, openDeckIndex(listOf(other, fromCatalog), original))
        assertEquals(-1, openDeckIndex(listOf(other), original))
    }
}
