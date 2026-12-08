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
}
