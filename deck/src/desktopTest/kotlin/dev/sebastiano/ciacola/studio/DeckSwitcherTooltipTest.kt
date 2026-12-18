package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The deck switcher's tooltip names the action in regular text and gives one short shortcut hint,
 * from the keymap, in muted info text: the range of the deck chords, not each chord in turn.
 */
@OptIn(ExperimentalTestApi::class)
class DeckSwitcherTooltipTest {

    private fun chord(index: Int): String = checkNotNull(StudioKeymap.Default.shortcutText(StudioActions.SwitchToDeck[index]))

    @Test
    fun theHintIsTheRangeOfTheBoundDeckChords() {
        assertNull(deckSwitchShortcutHint(0))
        assertEquals(chord(0), deckSwitchShortcutHint(1))
        assertEquals("${chord(0)} … ${chord(6)}", deckSwitchShortcutHint(7))
        assertEquals("${chord(0)} … ${chord(8)}", deckSwitchShortcutHint(12), "only nine decks have a chord")
    }

    @Test
    fun theTooltipShowsTheActionAndTheHintApart() = runComposeUiTest {
        val entries = DeckCatalog.entries
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(600.dp, 200.dp)) {
                    DeckSwitcherDropdown(activeDeck = entries.first(), onSelectDeck = {}, entries = entries)
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-deck-switcher").performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(2_000)
        waitForIdle()

        fun text(tag: String) = onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsProperties.Text].joinToString { it.text }
        assertEquals("Switch deck", text("ciacola-tooltip-description"))
        assertEquals(deckSwitchShortcutHint(entries.size), text("ciacola-tooltip-shortcut"))
    }
}
