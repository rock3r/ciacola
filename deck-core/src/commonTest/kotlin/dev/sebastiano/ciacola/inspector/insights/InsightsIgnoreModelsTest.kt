package dev.sebastiano.ciacola.inspector.insights

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InsightsIgnoreModelsTest {

    @Test
    fun `matches respects element, slide, and deck scopes and scope precedence`() {
        val deckRule = InsightsIgnoreEntry(
            rule = "EMOJI_AS_ICON",
            scope = InsightsIgnoreScope.Deck,
            note = "Deck-wide note",
        )
        val slideRule = InsightsIgnoreEntry(
            rule = "EMOJI_AS_ICON",
            scope = InsightsIgnoreScope.Slide,
            slideId = "s06",
            note = "Demonstrates grapheme and emoji ZWJ rendering",
        )
        val elementRule = InsightsIgnoreEntry(
            rule = "EMOJI_AS_ICON",
            scope = InsightsIgnoreScope.Element,
            slideId = "s06",
            nodeId = "s06:title",
            note = "Element-specific note",
        )
        val doc = InsightsIgnoreDocument(
            ignores = listOf(deckRule, slideRule, elementRule),
        )

        // Exact element match wins over slide and deck matches.
        val matchElement = doc.findMatchingIgnore("EMOJI_AS_ICON", slideId = "s06", nodeId = "s06:title")
        assertNotNull(matchElement)
        assertEquals(InsightsIgnoreScope.Element, matchElement.scope)
        assertEquals("Element-specific note", matchElement.note)

        // Different node on same slide falls back to slide-level ignore.
        val matchSlide = doc.findMatchingIgnore("EMOJI_AS_ICON", slideId = "s06", nodeId = "s06:body")
        assertNotNull(matchSlide)
        assertEquals(InsightsIgnoreScope.Slide, matchSlide.scope)
        assertEquals("Demonstrates grapheme and emoji ZWJ rendering", matchSlide.note)

        // Different slide falls back to deck-level ignore.
        val matchDeck = doc.findMatchingIgnore("EMOJI_AS_ICON", slideId = "s01", nodeId = "s01:heading")
        assertNotNull(matchDeck)
        assertEquals(InsightsIgnoreScope.Deck, matchDeck.scope)
        assertEquals("Deck-wide note", matchDeck.note)

        // Deck-level rule still matches findings with null slideId/nodeId.
        assertTrue(doc.isIgnored("EMOJI_AS_ICON", slideId = null, nodeId = null))

        // Different rule does not match.
        assertNull(doc.findMatchingIgnore("CARDITIS", slideId = "s06", nodeId = "s06:title"))
    }

    @Test
    fun `scope precedence holds regardless of entry list order`() {
        val doc = InsightsIgnoreDocument(
            ignores = listOf(
                InsightsIgnoreEntry(rule = "RULE_A", scope = InsightsIgnoreScope.Deck, note = "deck"),
                InsightsIgnoreEntry(rule = "RULE_A", scope = InsightsIgnoreScope.Slide, slideId = "s01", note = "slide"),
                InsightsIgnoreEntry(
                    rule = "RULE_A",
                    scope = InsightsIgnoreScope.Element,
                    slideId = "s01",
                    nodeId = "n1",
                    note = "element",
                ),
            ),
        )
        val reversed = InsightsIgnoreDocument(ignores = doc.ignores.reversed())

        assertEquals(
            InsightsIgnoreScope.Element,
            doc.findMatchingIgnore("RULE_A", "s01", "n1")?.scope,
        )
        assertEquals(
            InsightsIgnoreScope.Element,
            reversed.findMatchingIgnore("RULE_A", "s01", "n1")?.scope,
        )
        assertEquals(
            InsightsIgnoreScope.Slide,
            doc.findMatchingIgnore("RULE_A", "s01", "other")?.scope,
        )
        assertEquals(
            InsightsIgnoreScope.Deck,
            doc.findMatchingIgnore("RULE_A", "s02", "other")?.scope,
        )
    }

    @Test
    fun `invalid entries for element or slide scope do not match`() {
        val missingNodeForElement = InsightsIgnoreEntry(
            rule = "CARDITIS",
            scope = InsightsIgnoreScope.Element,
            slideId = "s01",
            nodeId = null,
        )
        val missingSlideForSlide = InsightsIgnoreEntry(
            rule = "CARDITIS",
            scope = InsightsIgnoreScope.Slide,
            slideId = "  ",
        )
        val blankRule = InsightsIgnoreEntry(
            rule = " ",
            scope = InsightsIgnoreScope.Deck,
        )

        assertFalse(missingNodeForElement.isApplicable())
        assertFalse(missingNodeForElement.matches("CARDITIS", "s01", null))
        assertFalse(missingNodeForElement.matches("CARDITIS", "s01", "n1"))

        assertFalse(missingSlideForSlide.isApplicable())
        assertFalse(missingSlideForSlide.matches("CARDITIS", "s01", "n1"))

        assertFalse(blankRule.isApplicable())
        assertFalse(blankRule.matches("", "s01", "n1"))
    }

    @Test
    fun `canonicalized normalizes whitespace, strips irrelevant ids, coalesces duplicates, and sorts deterministically`() {
        val raw = InsightsIgnoreDocument(
            ignores = listOf(
                InsightsIgnoreEntry(
                    rule = " THEME_TOKEN_BYPASS ",
                    scope = InsightsIgnoreScope.Deck,
                    slideId = "s99",
                    nodeId = "n99",
                    note = "  ",
                ),
                InsightsIgnoreEntry(
                    rule = "EMOJI_AS_ICON",
                    scope = InsightsIgnoreScope.Slide,
                    slideId = " s06 ",
                    nodeId = "unused",
                    note = "First note",
                ),
                InsightsIgnoreEntry(
                    rule = "EMOJI_AS_ICON",
                    scope = InsightsIgnoreScope.Slide,
                    slideId = "s06",
                    note = "Updated note",
                ),
                InsightsIgnoreEntry(
                    rule = "EMOJI_AS_ICON",
                    scope = InsightsIgnoreScope.Element,
                    slideId = "s02",
                    nodeId = "n1",
                    note = "Element note",
                ),
                InsightsIgnoreEntry(
                    rule = "INVALID_ELEMENT",
                    scope = InsightsIgnoreScope.Element,
                    slideId = "s01",
                    nodeId = null,
                ),
            ),
        )

        val canonical = raw.canonicalized()
        assertEquals(
            listOf(
                InsightsIgnoreEntry(
                    rule = "EMOJI_AS_ICON",
                    scope = InsightsIgnoreScope.Element,
                    slideId = "s02",
                    nodeId = "n1",
                    note = "Element note",
                ),
                InsightsIgnoreEntry(
                    rule = "EMOJI_AS_ICON",
                    scope = InsightsIgnoreScope.Slide,
                    slideId = "s06",
                    nodeId = null,
                    note = "Updated note",
                ),
                InsightsIgnoreEntry(
                    rule = "THEME_TOKEN_BYPASS",
                    scope = InsightsIgnoreScope.Deck,
                    slideId = null,
                    nodeId = null,
                    note = null,
                ),
            ),
            canonical.ignores,
        )
    }
}
