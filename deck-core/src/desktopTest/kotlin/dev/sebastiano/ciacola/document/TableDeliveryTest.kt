package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Table delivery units: the pieces, their schedule, `perBeat` steps and lint (#166). */
class TableDeliveryTest {

    private val table = TablePayload(
        rows = listOf(listOf("Tool", "Cold"), listOf("Gradle", "41 s"), listOf("Maven", "63 s")),
    )

    private fun deck(build: Build, beats: Int = 2, payload: TablePayload = table) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "tables",
        slides = listOf(
            SlideSpec(
                id = "s",
                beats = List(beats) { BeatSpec() },
                nodes = listOf(NodeSpec(id = "t", frame = FrameSpec(0.0, 0.0, 800.0, 450.0), table = payload, builds = listOf(build))),
            ),
        ),
    )

    private fun slots(d: DeckDocument, beat: Int = 1, reducedMotion: Boolean = false) =
        SegmentPlanner.planSegment(d, "s", beat, reducedMotion = reducedMotion).tracks.single { it.nodeId == "t" }.pieces?.slots
            ?.map { it.address to it.startMs }

    private fun codes(d: DeckDocument) = DeckDocumentCodec.validate(d).map { it.code }

    @Test
    fun `units split a table into rows, columns and cells row by row`() {
        assertEquals(listOf("r0", "r1", "r2"), TableDelivery.dataPieces(table, DeliveryBy.Row))
        assertEquals(listOf("c0", "c1"), TableDelivery.dataPieces(table, DeliveryBy.Column))
        assertEquals(listOf("r0c0", "r0c1", "r1c0", "r1c1", "r2c0", "r2c1"), TableDelivery.dataPieces(table, DeliveryBy.Cell))
        // A ragged row still has a cell in every column: the empty cell brings its fill and rules.
        val ragged = TablePayload(rows = listOf(listOf("a", "b"), listOf("c")))
        assertEquals(listOf("r0c0", "r0c1", "r1c0", "r1c1"), TableDelivery.dataPieces(ragged, DeliveryBy.Cell))
        assertEquals(emptyList(), TableDelivery.dataPieces(TablePayload(), DeliveryBy.Row))
        assertEquals(emptyList(), TableDelivery.dataPieces(table, DeliveryBy.Series))
        assertEquals("r1", TableDelivery.pieceOf(1, 0, DeliveryBy.Row))
        assertEquals("c0", TableDelivery.pieceOf(1, 0, DeliveryBy.Column))
        assertEquals("r1c0", TableDelivery.pieceOf(1, 0, DeliveryBy.Cell))
    }

    @Test
    fun `pieces follow one another unless a stagger spreads them`() {
        val enter = Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Row, durationMs = 500)
        assertEquals(listOf("r0" to 0, "r1" to 500, "r2" to 1000), slots(deck(enter)))
        assertEquals(listOf("r0" to 0, "r1" to 100, "r2" to 200), slots(deck(enter.copy(stagger = Stagger(ms = 100)))))
        assertEquals(listOf("r2" to 0, "r1" to 500, "r0" to 1000), slots(deck(enter.copy(stagger = Stagger(reverse = true)))))
        assertEquals(listOf("c0" to 0, "c1" to 500), slots(deck(enter.copy(by = DeliveryBy.Column))))
        // An exit takes the pieces last to first.
        val exit = Build.Exit(beat = 1, effect = "dissolve", by = DeliveryBy.Column, durationMs = 500)
        assertEquals(listOf("c1" to 0, "c0" to 500), slots(deck(exit)))
        // An effect that paints the whole node keeps the table whole.
        assertEquals(null, slots(deck(enter.copy(effect = "sparkle"))))
        // An empty table has no pieces and keeps the build's own timing.
        assertEquals(null, slots(deck(enter, payload = TablePayload())))
    }

    @Test
    fun `perBeat delivers one piece per beat and the rest on the last beat`() {
        val enter = Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Row, perBeat = true, durationMs = 400)
        val roomy = deck(enter, beats = 5)
        assertEquals(listOf("r0" to 0), slots(roomy, 1))
        assertEquals(listOf("r1" to 0), slots(roomy, 2))
        assertEquals(listOf("r2" to 0), slots(roomy, 3))
        assertTrue(SegmentPlanner.planSegment(roomy, "s", 4).tracks.none { it.nodeId == "t" })
        val tight = deck(enter, beats = 3)
        assertEquals(listOf("r1" to 0, "r2" to 400), slots(tight, 2))
        assertEquals(listOf("r1" to 0), slots(roomy, 2, reducedMotion = true))
        assertTrue("BUILD_PER_BEAT_BEATS" in codes(tight))
        assertTrue("BUILD_PER_BEAT_BEATS" !in codes(roomy))
        assertTrue("BUILD_PER_BEAT_UNSUPPORTED" !in codes(roomy))
    }

    @Test
    fun `lint names units that cannot split the node as asked`() {
        val enter = Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Cell)
        assertTrue(codes(deck(enter)).none { it.startsWith("BUILD_") || it.startsWith("TABLE_") })
        assertTrue("BUILD_BY_UNSUPPORTED" in codes(deck(Build.Emphasis(beat = 1, effect = "jiggle", by = DeliveryBy.Row))))
        assertTrue("BUILD_BY_UNSUPPORTED" in codes(deck(enter.copy(effect = "sparkle"))))
        val text = DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "t",
            slides = listOf(
                SlideSpec(
                    id = "s",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(NodeSpec(id = "x", text = TextPayload(value = RichTextValue.Plain("hi")), builds = listOf(enter.copy(by = DeliveryBy.Row)))),
                ),
            ),
        )
        assertTrue("BUILD_BY_UNSUPPORTED" in codes(text))
    }

    @Test
    fun `the wire names are row, column and cell`() {
        val printed = CanonicalJson.print(deck(Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Column)))
        assertTrue("\"by\": \"column\"" in printed, printed)
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(printed)).document
        assertEquals(DeliveryBy.Column, (decoded.slides.single().nodes.single().builds.single() as Build.Enter).by)
    }
}
