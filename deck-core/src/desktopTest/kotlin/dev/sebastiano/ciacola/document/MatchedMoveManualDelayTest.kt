package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Hand-set piece delays of a Magic Move between two texts that a `match` key pairs under different
 * ids: an edit of either text moves the delays with their words, as it does for texts with one id.
 */
class MatchedMoveManualDelayTest {

    private val manual = mapOf("-old#0" to 40, "new#0" to 350)

    private fun morph() = TextMorphSpec(by = MorphBy.Word, pruneStopwords = false, stagger = Stagger(manual = manual))

    private fun text(id: String, value: String, match: String?, morph: TextMorphSpec? = null) = NodeSpec(
        id = id,
        match = match,
        frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 80.0),
        text = TextPayload(RichTextValue.Plain(value), morph = morph),
    )

    /** "old tail" moves to "new tail". The delays are on the transition, or on one text's own morph. */
    private fun doc(
        leaving: List<NodeSpec> = listOf(text("a", "old tail", match = "k")),
        arriving: List<NodeSpec> = listOf(text("b", "new tail", match = "k")),
        transitionText: Map<String, TextMorphSpec> = emptyMap(),
    ) = DeckDocument(
        id = "matched-move",
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec()),
                nodes = leaving,
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 500, text = transitionText),
            ),
            SlideSpec(id = "s1", beats = listOf(BeatSpec()), nodes = arriving),
        ),
    )

    /** Types [word] and a space at the start of the text. */
    private fun DeckDocument.typeFirst(slideId: String, nodeId: String, word: String): DeckDocument =
        DeckStructureEdits.applyTextRangeEdit(this, slideId, nodeId, 0, TextRangeEdit(0, 0, "$word ")).first

    private fun DeckDocument.moveManual(id: String) = slides[0].transition?.text?.get(id)?.stagger?.manual.orEmpty()

    private fun DeckDocument.ownManual(slide: Int, id: String) =
        slides[slide].nodes.single { it.id == id }.text?.morph?.stagger?.manual.orEmpty()

    @Test
    fun anEditOfEitherTextMovesTheDelaysOfTheTransition() {
        val doc = doc(transitionText = mapOf("b" to morph()))
        assertEquals(mapOf("-old#1" to 40, "new#0" to 350), doc.typeFirst("s0", "a", "old").moveManual("b"))
        assertEquals(mapOf("-old#0" to 40, "new#1" to 350), doc.typeFirst("s1", "b", "new").moveManual("b"))
    }

    @Test
    fun anEditOfEitherTextMovesTheDelaysOfTheArrivingTextsOwnMorph() {
        val doc = doc(arriving = listOf(text("b", "new tail", match = "k", morph = morph())))
        assertEquals(mapOf("-old#1" to 40, "new#0" to 350), doc.typeFirst("s0", "a", "old").ownManual(1, "b"))
        assertEquals(mapOf("-old#0" to 40, "new#1" to 350), doc.typeFirst("s1", "b", "new").ownManual(1, "b"))
    }

    @Test
    fun anEditOfTheArrivingTextMovesTheDelaysOfTheLeavingTextsOwnMorph() {
        val doc = doc(leaving = listOf(text("a", "old tail", match = "k", morph = morph())))
        assertEquals(mapOf("-old#0" to 40, "new#1" to 350), doc.typeFirst("s1", "b", "new").ownManual(0, "a"))
    }

    @Test
    fun aTextWithTheSameIdThatDoesNotPairLeavesTheDelaysAlone() {
        // "b" is on both slides, but the key pairs the arriving one with "a".
        val doc = doc(
            leaving = listOf(text("a", "old tail", match = "k"), text("b", "old note", match = null)),
            transitionText = mapOf("b" to morph()),
        )
        assertEquals(manual, doc.typeFirst("s0", "b", "old").moveManual("b"))
        assertEquals(mapOf("-old#1" to 40, "new#0" to 350), doc.typeFirst("s0", "a", "old").moveManual("b"))
    }

    @Test
    fun anExternalEditOfTheLeavingTextWarnsAboutItsDelay() {
        fun deck(leaving: String) = doc(
            leaving = listOf(text("a", leaving, match = "k")),
            transitionText = mapOf("b" to morph()),
        )
        assertEquals(
            listOf("MANUAL_DELAY_EXTERNAL_EDIT_AMBIGUOUS"),
            FragmentProvenance.lintExternalDocumentEdit(deck("old tail"), deck("old old tail")).map { it.code },
        )
    }
}
