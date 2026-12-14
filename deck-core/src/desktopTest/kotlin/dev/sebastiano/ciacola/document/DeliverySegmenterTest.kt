package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The delivery segmenter splits words at whitespace only, as Keynote does, while Magic Move keeps
 * its own finer word tokens. Manual delays of a delivery build follow the delivery words.
 */
class DeliverySegmenterTest {

    private fun words(text: String) = TextTokenizer.tokenizeForDelivery(text, DeliveryBy.Word).map { it.text }

    @Test
    fun punctuationStaysWithTheWordItTouches() {
        assertEquals(listOf("…we"), words("…we"))
        assertEquals(listOf("word,", "next."), words("word, next."))
        assertEquals(listOf("(a)", "b"), words("(a) b"))
        assertEquals(listOf("one", "—", "two"), words("one — two"))
        assertEquals(listOf("one—two"), words("one—two"))
        assertEquals(listOf("שלום", "abc"), words("שלום abc"))
        assertEquals(listOf("a", "b"), words("  a\n\tb  "))
    }

    @Test
    fun wordsKeepTheirRangesAndLines() {
        val tokens = TextTokenizer.tokenizeForDelivery("…we go\n…we", DeliveryBy.Word)
        assertEquals(listOf("…we#0", "go#0", "…we#1"), tokens.map { it.address })
        assertEquals(listOf(0 to 3, 4 to 6, 7 to 10), tokens.map { it.start to it.endExclusive })
        assertEquals(listOf(0, 0, 1), tokens.map { it.lineIndex })
    }

    @Test
    fun charactersAreGraphemesWithoutWhitespaceAndParagraphsSkipBlankLines() {
        assertEquals(listOf("…", "w", "e"), TextTokenizer.tokenizeForDelivery("… we", DeliveryBy.Character).map { it.text })
        assertEquals(listOf("a b", "c"), TextTokenizer.tokenizeForDelivery("a b\n  \nc", DeliveryBy.Paragraph).map { it.text })
    }

    @Test
    fun magicMoveWordsStayFine() {
        assertEquals(listOf("…", "we"), TextTokenizer.tokenizeWords("…we").map { it.text })
    }

    @Test
    fun deliveryManualDelaysRemapByDeliveryWords() {
        val result = FragmentProvenance.remapForWholeReplacement(
            oldText = "…we go",
            newText = "…we went",
            manual = mapOf("…we#0" to 300),
            by = DeliveryBy.Word,
        )
        assertEquals(mapOf("…we#0" to 300), result.updatedManual)
        assertEquals(emptyList(), result.notices)
    }

    @Test
    fun aLeadingHyphenIsPartOfADeliveryWordNotAnExitPrefix() {
        // Deleting the first "-a " leaves the second word as the only, first occurrence.
        val ranged = FragmentProvenance.remapForRangeEdit(
            oldText = "-a -a",
            edit = TextRangeEdit(start = 0, removedLength = 3, insertedText = ""),
            manual = mapOf("-a#1" to 250),
            by = DeliveryBy.Word,
        )
        assertEquals(mapOf("-a#0" to 250), ranged.updatedManual)

        // Replacing the word "-a" drops its delay instead of keeping it as if it were an exit key.
        val whole = FragmentProvenance.remapForWholeReplacement(
            oldText = "-a b",
            newText = "c b",
            manual = mapOf("-a#0" to 250, "b#0" to 100),
            by = DeliveryBy.Word,
        )
        assertEquals(mapOf("b#0" to 100), whole.updatedManual)

        // Magic Move keys keep their exit prefix.
        assertEquals(true, FragmentProvenance.parseAddress("-a#0")?.isExit)
        assertEquals("-a", FragmentProvenance.parseAddress("-a#0", allowExitPrefix = false)?.tokenText)
    }

    @Test
    fun aRemovedDelayNamesAHyphenLeadingDeliveryWordAsWrittenAndAMorphExitAsLeaving() {
        // Deleting the delivery word "-a" names it "-a", not a leaving "a".
        val delivery = FragmentProvenance.remapForRangeEdit(
            oldText = "-a b",
            edit = TextRangeEdit(start = 0, removedLength = 3, insertedText = ""),
            manual = mapOf("-a#0" to 250),
            by = DeliveryBy.Word,
        )
        assertEquals(listOf("“-a”"), delivery.notices.map { it.fragmentName })

        // A Magic Move exit key keeps its meaning: the leaving word "a".
        val morph = FragmentProvenance.remapForWholeReplacement(
            oldText = "a a",
            newText = "c",
            manual = mapOf("-a#1" to 250),
            by = MorphBy.Word,
            editingExitSource = true,
        )
        assertEquals(listOf("“a” (2nd, leaving)"), morph.notices.map { it.fragmentName })
    }
}
