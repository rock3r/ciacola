package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The manual delay of a leaving piece whose address is also the address of an arriving piece: the
 * leaving `>` is `->#00` and the arriving `->` is `->#0`.
 */
class LeavingPieceManualDelayTest {

    private fun morph(manual: Map<String, Int>) =
        TextMorphSpec(by = MorphBy.Word, pruneStopwords = false, stagger = Stagger(manual = manual))

    private fun text(value: String, morph: TextMorphSpec? = null, builds: List<Build> = emptyList()) = NodeSpec(
        id = "t",
        frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 80.0),
        text = TextPayload(RichTextValue.Plain(value), morph = morph),
        builds = builds,
    )

    private fun change(to: String, morph: TextMorphSpec?) = Build.Change(
        beat = 1,
        set = buildJsonObject { put("text", buildJsonObject { put("value", to) }) },
        durationMs = 500,
        morph = morph,
    )

    /** [onNode] puts the delays on the node's own morph, which the change build then uses. */
    private fun stepDoc(from: String, to: String, manual: Map<String, Int>, onNode: Boolean = false) = DeckDocument(
        id = "leaving",
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    text(from, morph(manual).takeIf { onNode }, listOf(change(to, morph(manual).takeUnless { onNode }))),
                ),
            ),
        ),
    )

    private fun moveDoc(from: String, to: String, manual: Map<String, Int>) = DeckDocument(
        id = "leaving-move",
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec()),
                nodes = listOf(text(from)),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 500, text = mapOf("t" to morph(manual))),
            ),
            SlideSpec(id = "s1", beats = listOf(BeatSpec()), nodes = listOf(text(to))),
        ),
    )

    /** The delays are on the text's own morph, on the slide the move leaves or on the one it goes to. */
    private fun ownMorphMoveDoc(
        from: String,
        to: String,
        leaving: Map<String, Int>? = null,
        arriving: Map<String, Int>? = null,
    ) = DeckDocument(
        id = "leaving-own-morph",
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec()),
                nodes = listOf(text(from, leaving?.let(::morph))),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 500),
            ),
            SlideSpec(id = "s1", beats = listOf(BeatSpec()), nodes = listOf(text(to, arriving?.let(::morph)))),
        ),
    )

    private fun DeckDocument.ownManual(slide: Int) = slides[slide].nodes.single().text?.morph?.stagger?.manual.orEmpty()

    private fun DeckDocument.stepManual(): Map<String, Int> {
        val node = slides[0].nodes.single()
        val morph = (node.builds.single() as Build.Change).morph ?: node.text?.morph
        return morph?.stagger?.manual.orEmpty()
    }

    private fun DeckDocument.moveManual() = slides[0].transition?.text?.get("t")?.stagger?.manual.orEmpty()

    private fun DeckDocument.edit(
        beat: Int,
        start: Int,
        removed: Int,
        inserted: String,
        slideId: String = "s0",
    ): DeckDocument =
        DeckStructureEdits.applyTextRangeEdit(this, slideId, "t", beat, TextRangeEdit(start, removed, inserted)).first

    private fun DeckDocument.slots(): List<Slot> =
        assertNotNull(SegmentPlanner.planSegment(this, "s0", beat = 1).tracks.single().pieces).slots

    private fun DeckDocument.leavingStarts(): Map<String, Int> =
        slots().filter { it.phase == SlotPhase.Exit }.associate { it.address to it.startMs }

    private fun DeckDocument.startOf(address: String): Int = slots().single { it.address == address }.startMs

    private fun DeckDocument.danglingKeys(): List<DocumentIssue> =
        DeckDocumentCodec.validate(this).filter { it.code == "MANUAL_DELAY_DANGLING_FRAGMENT" }

    // ── The key ──────────────────────────────────────────────────────────────────────────────────

    @Test
    fun aLeadingZeroIsReadAsALeavingPieceAndWrittenBack() {
        for ((key, occurrence) in listOf("->#00" to 0, "->#01" to 1, "->#010" to 10)) {
            val parsed = assertNotNull(FragmentProvenance.parseAddress(key))
            assertEquals(true, parsed.isExit)
            assertEquals(">", parsed.tokenText)
            assertEquals(occurrence, parsed.occurrence)
            assertEquals(key, parsed.formatWithOccurrence(occurrence))
        }
        assertEquals("->#0", FragmentProvenance.parseAddress("->#0")?.formatWithOccurrence(0))
        assertEquals("->#10", FragmentProvenance.parseAddress("->#10")?.formatWithOccurrence(10))
        assertNull(FragmentProvenance.parseAddress("word#00"), "Only a leaving piece has the zero")
        assertEquals("“>” (2nd, leaving)", ManualDelayRemapNotice("->#01", reason = "").fragmentName)
    }

    @Test
    fun aDeliveryKeyWithAZeroIsStillTheWordAsWritten() {
        val parsed = assertNotNull(FragmentProvenance.parseAddress("-a#00", allowExitPrefix = false))
        assertEquals(ParsedFragmentAddress(isExit = false, tokenText = "-a", occurrence = 0), parsed)
    }

    // ── Edits of the source text ─────────────────────────────────────────────────────────────────

    @Test
    fun anEditOfTheSourceTextKeepsBothDelaysOnTheirPieces() {
        for (onNode in listOf(false, true)) {
            val doc = stepDoc("x > y", "x -> y", mapOf("->#00" to 40, "->#0" to 350), onNode)
            // A word before the ">": its occurrence stays.
            val moved = doc.edit(beat = 0, start = 0, removed = 0, inserted = "z ")
            assertEquals(mapOf("->#00" to 40, "->#0" to 350), moved.stepManual(), "onNode=$onNode")
            assertEquals(40, moved.leavingStarts()["->#00"])
            assertEquals(350, moved.startOf("->#0"))

            // Another ">" before it: it becomes the second one.
            val second = doc.edit(beat = 0, start = 0, removed = 0, inserted = "> ")
            assertEquals(mapOf("->#01" to 40, "->#0" to 350), second.stepManual(), "onNode=$onNode")
            assertEquals(40, second.leavingStarts()["->#1"], "The plan names it without the zero, and its delay still plays")
            assertEquals(350, second.startOf("->#0"))
        }
    }

    @Test
    fun aWholeReplacementOfTheSourceTextKeepsBothDelays() {
        val doc = stepDoc("x > y", "x -> y", mapOf("->#00" to 40, "->#0" to 350))
        val (replaced, _) = DeckStructureEdits.applyWholeTextReplacement(doc, "s0", "t", beat = 0, newText = "w > z")
        assertEquals(mapOf("->#00" to 40, "->#0" to 350), replaced.stepManual())
    }

    @Test
    fun removingTheLeavingSignDropsOnlyItsOwnDelay() {
        val doc = stepDoc("x > y", "x -> y", mapOf("->#00" to 40, "->#0" to 350))
        val (edited, notices) = DeckStructureEdits.applyTextRangeEdit(doc, "s0", "t", beat = 0, edit = TextRangeEdit(2, 2, ""))
        assertEquals(mapOf("->#0" to 350), edited.stepManual())
        assertEquals(listOf("“>” (leaving)"), notices.map { it.fragmentName })
    }

    @Test
    fun aLeavingPieceThatStartsToClashGetsTheZero() {
        // The second ">" is "->#1" and does not clash. Without the first one it is the first.
        val doc = stepDoc("> x > y", "x -> y", mapOf("->#1" to 40, "->#0" to 350))
        val edited = doc.edit(beat = 0, start = 0, removed = 2, inserted = "")
        assertEquals(mapOf("->#00" to 40, "->#0" to 350), edited.stepManual())
    }

    @Test
    fun anEditOfTheSourceSlideKeepsBothDelaysOfAMagicMove() {
        val doc = moveDoc("x > y", "x -> y", mapOf("->#00" to 40, "->#0" to 350))
        assertEquals(mapOf("->#01" to 40, "->#0" to 350), doc.edit(beat = 0, start = 0, removed = 0, inserted = "> ").moveManual())
    }

    // ── Edits of the target text ─────────────────────────────────────────────────────────────────

    @Test
    fun anEditOfTheTargetTextMovesTheArrivingPiecesDelay() {
        val edited = stepDoc("x > y", "x -> y", mapOf("->#00" to 40, "->#0" to 350)).edit(beat = 1, start = 0, removed = 0, inserted = "-> ")
        assertEquals(mapOf("->#00" to 40, "->#1" to 350), edited.stepManual())

        val move = moveDoc("x > y", "x -> y", mapOf("->#00" to 40, "->#0" to 350))
            .edit(beat = 0, start = 0, removed = 0, inserted = "-> ", slideId = "s1")
        assertEquals(mapOf("->#00" to 40, "->#1" to 350), move.moveManual())
    }

    @Test
    fun aRemovedArrivingArrowIsNamedAsWritten() {
        val doc = stepDoc("x > y", "x -> y", mapOf("->#00" to 40, "->#0" to 350))
        val (edited, notices) = DeckStructureEdits.applyTextRangeEdit(doc, "s0", "t", beat = 1, edit = TextRangeEdit(2, 3, ""))
        assertEquals(mapOf("->#00" to 40), edited.stepManual())
        assertEquals(listOf("“->”"), notices.map { it.fragmentName })
        // The clash is over: the plan names the ">" without the zero, and its delay still plays.
        assertEquals(mapOf("->#0" to 40), edited.leavingStarts())
        assertEquals(emptyList(), edited.danglingKeys())
    }

    @Test
    fun aWholeReplacementOfTheTargetTextDropsOnlyTheArrivingPiecesDelay() {
        val doc = stepDoc("x > y", "x -> y", mapOf("->#00" to 40, "->#0" to 350))
        val (replaced, notices) = DeckStructureEdits.applyWholeTextReplacement(doc, "s0", "t", beat = 1, newText = "w z")
        assertEquals(mapOf("->#00" to 40), replaced.stepManual())
        assertEquals(listOf("“->”"), notices.map { it.fragmentName })
    }

    @Test
    fun aNewArrowInTheTargetTextDoesNotTakeTheLeavingSignsDelay() {
        val edited = stepDoc("x > y", "x y", mapOf("->#0" to 40)).edit(beat = 1, start = 2, removed = 0, inserted = "-> ")
        assertEquals(mapOf("->#00" to 40), edited.stepManual())
        assertEquals(mapOf("->#00" to 40), edited.leavingStarts())
        assertEquals(300, edited.startOf("->#0"), "The arrow starts with the enter phase")
    }

    @Test
    fun anEditOfTheFirstStepDoesNotTakeAnArrowInItForTheArrivingOne() {
        // The node's own morph: "->" stays out of the target, so "->#0" is the leaving ">".
        val doc = stepDoc("a > b -> c", "a b c", mapOf("->#0" to 40), onNode = true)
        assertEquals(mapOf("->#0" to 40), doc.edit(beat = 0, start = 6, removed = 3, inserted = "").stepManual())
    }

    @Test
    fun anEditOfTheSourceSlideDoesNotTakeAnArrowInItForTheArrivingOne() {
        // The move uses the morph of the slide it leaves, so "->#0" there is the leaving ">".
        val leaving = mapOf("->#0" to 40)
        val removed = ownMorphMoveDoc("a > b -> c", "a b c", leaving).edit(beat = 0, start = 6, removed = 3, inserted = "")
        assertEquals(leaving, removed.ownManual(slide = 0))
        val added = ownMorphMoveDoc("a > b", "a b", leaving).edit(beat = 0, start = 0, removed = 0, inserted = "-> ")
        assertEquals(leaving, added.ownManual(slide = 0))

        // The same slide after one that does not leave with Magic Move.
        val third = ownMorphMoveDoc("a > b -> c", "a b c", leaving).slides
        val push = SlideSpec(id = "p", nodes = listOf(text("a")), beats = listOf(BeatSpec()), transition = TransitionSpec(type = TransitionType.Push))
        val afterPush = DeckDocument(id = "leaving-push", slides = listOf(push) + third)
        assertEquals(leaving, afterPush.edit(beat = 0, start = 6, removed = 3, inserted = "").ownManual(slide = 1))
    }

    @Test
    fun anEditOfTheTargetSlideMovesTheArrivingDelayOfItsOwnMorph() {
        val doc = ownMorphMoveDoc("x > y", "x -> y", arriving = mapOf("->#00" to 40, "->#0" to 350))
        val edited = doc.edit(beat = 0, start = 0, removed = 0, inserted = "-> ", slideId = "s1")
        assertEquals(mapOf("->#00" to 40, "->#1" to 350), edited.ownManual(slide = 1))
    }

    /** [move]'s two slides with a return slide in place of one of them, which shows that slide's text. */
    private fun withReturnSlide(move: DeckDocument, returnsTo: Int): DeckDocument {
        val (from, to) = move.slides
        val hub = move.slides[returnsTo].copy(id = "hub", transition = TransitionSpec(type = TransitionType.Push))
        fun back(slide: SlideSpec) = slide.copy(nodes = emptyList(), reprise = "hub")
        return move.copy(slides = if (returnsTo == 0) listOf(hub, back(from), to) else listOf(hub, from, back(to)))
    }

    @Test
    fun anEditOfTheTargetSlideMovesTheArrivingDelayAfterAReturnSlide() {
        val doc = withReturnSlide(ownMorphMoveDoc("x > y", "x -> y", arriving = mapOf("->#00" to 40, "->#0" to 350)), returnsTo = 0)
        val edited = doc.edit(beat = 0, start = 0, removed = 0, inserted = "-> ", slideId = "s1")
        assertEquals(mapOf("->#00" to 40, "->#1" to 350), edited.ownManual(slide = 2))
    }

    @Test
    fun anEditOfTheSourceSlideKeepsBothDelaysOfAMagicMoveToAReturnSlide() {
        val doc = withReturnSlide(moveDoc("x > y", "x -> y", mapOf("->#00" to 40, "->#0" to 350)), returnsTo = 1)
        val edited = doc.edit(beat = 0, start = 0, removed = 0, inserted = "> ")
        assertEquals(mapOf("->#01" to 40, "->#0" to 350), edited.slides[1].transition?.text?.get("t")?.stagger?.manual)
    }

    // ── Lookup ───────────────────────────────────────────────────────────────────────────────────

    @Test
    fun theLookupTakesTheExactKeyThenThePaddedOne() {
        assertEquals(mapOf("->#0" to 40), stepDoc("x > y", "x y", mapOf("->#00" to 40)).leavingStarts())
        assertEquals(mapOf("->#0" to 70), stepDoc("x > y", "x y", mapOf("->#0" to 70, "->#00" to 40)).leavingStarts())
        assertEquals(mapOf("->#0" to 70), stepDoc("x > y", "x y", mapOf("->#00" to 40, "->#0" to 70)).leavingStarts())
    }

    @Test
    fun aLeavingPieceNeverTakesTheArrivingPiecesDelay() {
        val doc = stepDoc("x > y", "x -> y", mapOf("->#0" to 350))
        assertEquals(mapOf("->#00" to 0), doc.leavingStarts())
        assertEquals(350, doc.startOf("->#0"))
    }

    @Test
    fun keysWithoutAClashWorkAsBefore() {
        val manual = mapOf("-old#0" to 40, "new#0" to 350)
        val doc = stepDoc("old tail", "new tail", manual)
        assertEquals(mapOf("-old#0" to 40), doc.leavingStarts())
        assertEquals(350, doc.startOf("new#0"))
        assertEquals(mapOf("-old#1" to 40, "new#0" to 350), doc.edit(beat = 0, start = 0, removed = 0, inserted = "old ").stepManual())
        assertEquals(mapOf("-old#0" to 40, "new#1" to 350), doc.edit(beat = 1, start = 0, removed = 0, inserted = "new ").stepManual())
    }

    // ── Validation ───────────────────────────────────────────────────────────────────────────────

    @Test
    fun theValidatorAcceptsThePaddedKeyOfALeavingPieceOnly() {
        assertEquals(emptyList(), stepDoc("x > y", "x -> y", mapOf("->#00" to 40, "->#0" to 350)).danglingKeys())
        assertEquals(emptyList(), stepDoc("x > y", "x y", mapOf("->#00" to 40)).danglingKeys())
        assertEquals(1, stepDoc("x > y", "x > z", mapOf("->#00" to 40)).danglingKeys().size, "This \">\" stays")
        assertEquals(1, stepDoc("x y", "x z", mapOf("z#00" to 40)).danglingKeys().size, "An arriving piece has no zero")
    }

    @Test
    fun anExternalEditOfTheSourceTextDoesNotWarnAboutTheArrivingPiece() {
        val arriving = mapOf("->#0" to 350)
        fun warnings(before: DeckDocument, after: DeckDocument) =
            FragmentProvenance.lintExternalDocumentEdit(before, after).map { it.code }
        assertEquals(emptyList(), warnings(stepDoc("x > y", "x -> y", arriving), stepDoc("> x > y", "x -> y", arriving)))
        assertEquals(emptyList(), warnings(moveDoc("x > y", "x -> y", arriving), moveDoc("> x > y", "x -> y", arriving)))
        val expected = listOf("MANUAL_DELAY_EXTERNAL_EDIT_AMBIGUOUS")
        assertEquals(expected, warnings(stepDoc("x > y", "x -> y", arriving), stepDoc("x > y", "-> x -> y", arriving)))
        val leaving = mapOf("->#00" to 40)
        assertEquals(expected, warnings(stepDoc("x > y", "x -> y", leaving), stepDoc("> x > y", "x -> y", leaving)))
    }
}
