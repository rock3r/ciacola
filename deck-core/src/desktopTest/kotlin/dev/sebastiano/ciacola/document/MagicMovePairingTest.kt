package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Magic Move `match` pairing keys, `fadeUnmatched` timing and their lint. */
class MagicMovePairingTest {

    private fun box(id: String, x: Double, match: String? = null) = NodeSpec(
        id = id,
        match = match,
        frame = FrameSpec(x, 100.0, 120.0, 80.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
    )

    private fun deck(a: List<NodeSpec>, b: List<NodeSpec>, fadeUnmatched: Boolean = true, type: TransitionType = TransitionType.MagicMove) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "pairing",
        slides = listOf(
            SlideSpec(id = "a", beats = listOf(BeatSpec()), nodes = a, transition = TransitionSpec(type = type, fadeUnmatched = fadeUnmatched, durationMs = 600)),
            SlideSpec(id = "b", beats = listOf(BeatSpec()), nodes = b),
        ),
    )

    private fun pairs(d: DeckDocument) = CrossSlideGeometry.matchCrossSlidePairs(d.slides[0], d.slides[1], d.stage).pairs

    @Test
    fun `match keys pair nodes whatever their ids`() {
        val d = deck(listOf(box("title-a", 100.0, match = "hero")), listOf(box("title-b", 600.0, match = "hero")))
        val pair = pairs(d).single()
        assertEquals("title-b", pair.nodeId)
        assertEquals("title-a", pair.fromNodeId)
        assertEquals(500.0, pair.toAffine.tx - pair.fromAffine.tx, 1e-6)
    }

    @Test
    fun `keyed nodes never pair with unkeyed ones, even with the same id`() {
        assertTrue(pairs(deck(listOf(box("x", 100.0)), listOf(box("x", 600.0, match = "k")))).isEmpty())
        assertTrue(pairs(deck(listOf(box("x", 100.0, match = "k")), listOf(box("x", 600.0)))).isEmpty())
        assertTrue(pairs(deck(listOf(box("x", 100.0, match = "k1")), listOf(box("x", 600.0, match = "k2")))).isEmpty())
        // Plain ids still pair as before.
        assertEquals("x", pairs(deck(listOf(box("x", 100.0)), listOf(box("x", 600.0)))).single().fromNodeId)
    }

    @Test
    fun `duplicate keys pair first come first served, the same way every time`() {
        val d = deck(
            listOf(box("a1", 100.0, match = "k"), box("a2", 300.0, match = "k")),
            listOf(box("b1", 600.0, match = "k"), box("b2", 800.0, match = "k")),
        )
        val first = pairs(d)
        assertEquals(listOf("a1" to "b1"), first.map { it.fromNodeId to it.nodeId })
        repeat(5) { assertEquals(first, pairs(d)) }
        val plan = SegmentPlanner.planTransition(d, "a", "b")
        repeat(5) { assertEquals(plan, SegmentPlanner.planTransition(d, "a", "b")) }
        // The leftovers fade on their own slides.
        assertEquals(setOf("a2"), plan.tracks.filter { it.kind == TrackKind.TransitionExit }.map { it.nodeId }.toSet())
        assertEquals(setOf("b2"), plan.tracks.filter { it.kind == TrackKind.TransitionEnter }.map { it.nodeId }.toSet())
        assertEquals(setOf("b1"), plan.tracks.filter { it.kind == TrackKind.TransitionMove }.map { it.nodeId }.toSet())
    }

    @Test
    fun `cutting unmatched objects removes them at the start and adds them when the move ends`() {
        val a = listOf(box("mover", 100.0, match = "m"), box("gone", 400.0))
        val b = listOf(box("moved", 700.0, match = "m"), box("new", 1000.0))
        val faded = SegmentPlanner.planTransition(deck(a, b), "a", "b")
        val exitFade = faded.tracks.single { it.kind == TrackKind.TransitionExit }
        assertEquals(600, exitFade.durationMs)

        val cut = SegmentPlanner.planTransition(deck(a, b, fadeUnmatched = false), "a", "b")
        val exit = cut.tracks.single { it.kind == TrackKind.TransitionExit }
        val move = cut.tracks.single { it.kind == TrackKind.TransitionMove }
        val enter = cut.tracks.single { it.kind == TrackKind.TransitionEnter }
        assertEquals(0 to 0, exit.startMs to exit.durationMs)
        assertEquals(move.endMs to 0, enter.startMs to enter.durationMs)
        // Gone from the first frame, back only once the move has finished.
        assertEquals(1f, exit.progressAt(1f))
        assertEquals(0f, enter.progressAt(move.endMs - 1f))
        assertEquals(1f, enter.progressAt(move.endMs.toFloat()))
        assertEquals(move.endMs, cut.segmentMs)
    }

    @Test
    fun `pairing keys and fadeUnmatched round-trip and lint`() {
        val d = deck(
            listOf(box("a1", 100.0, match = "k"), box("a2", 300.0, match = "k"), box("lonely", 500.0, match = "solo"), box("blank", 700.0, match = " ")),
            listOf(box("b1", 600.0, match = "k")),
            fadeUnmatched = false,
        )
        val printed = CanonicalJson.print(d)
        assertTrue("\"match\": \"k\"" in printed && "\"fadeUnmatched\": false" in printed, printed)
        assertEquals(printed, CanonicalJson.print(assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(printed)).document))
        assertTrue("fadeUnmatched" !in CanonicalJson.print(deck(emptyList(), emptyList())))

        val issues = DeckDocumentCodec.validate(d)
        fun has(code: String, node: String) = issues.any { it.code == code && it.address.contains("/$node/") }
        assertTrue(has("MATCH_KEY_AMBIGUOUS", "a2"), "$issues")
        assertTrue(has("MATCH_KEY_UNPAIRED", "lonely"), "$issues")
        assertTrue(has("MATCH_KEY_BLANK", "blank"), "$issues")
        assertTrue(issues.none { it.code == "MATCH_KEY_UNPAIRED" && it.address.contains("/b1/") }, "$issues")
        assertEquals(issues.map { it.code }.sorted(), IncrementalDeckValidator().validate(d).map { it.code }.sorted())

        val dissolve = deck(listOf(box("x", 1.0, match = "k")), emptyList(), fadeUnmatched = false, type = TransitionType.Dissolve)
        val codes = DeckDocumentCodec.validate(dissolve).map { it.code }
        assertTrue("TRANSITION_FADE_UNMATCHED_IGNORED" in codes && "MATCH_KEY_UNPAIRED" in codes, "$codes")
    }

    /** `a` moves by Magic Move into `r`, which shows `hub` again. */
    private fun repriseDeck(hubNode: NodeSpec, elements: Map<String, MagicMoveElementSpec> = emptyMap()) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "pairing",
        slides = listOf(
            SlideSpec(id = "hub", nodes = listOf(hubNode)),
            SlideSpec(id = "a", nodes = listOf(box("card-a", 100.0, match = "k")), transition = TransitionSpec(type = TransitionType.MagicMove, elements = elements)),
            SlideSpec(id = "r", reprise = "hub"),
        ),
    )

    @Test
    fun `a match key shared with a reprise is not reported as unpaired`() {
        fun codes(d: DeckDocument) = DeckDocumentCodec.validate(d).map { "${it.code} ${it.address}" }.filter { it.startsWith("MATCH_KEY") }
        assertEquals(emptyList(), codes(repriseDeck(box("card", 600.0, match = "k"))))
        assertEquals(
            listOf("MATCH_KEY_UNPAIRED a/card-a/match", "MATCH_KEY_UNPAIRED hub/card/match"),
            codes(repriseDeck(box("card", 600.0, match = "other"))).sorted(),
        )
    }

    @Test
    fun `an element override for a reprise's node is not reported as unpaired`() {
        fun codes(key: String) = DeckDocumentCodec.validate(
            repriseDeck(box("card", 600.0, match = "k"), elements = mapOf(key to MagicMoveElementSpec(durationMs = 900))),
        ).map { it.code }
        assertTrue("TRANSITION_ELEMENT_UNPAIRED" !in codes("card"), "${codes("card")}")
        assertTrue("TRANSITION_ELEMENT_UNPAIRED" in codes("ghost"), "${codes("ghost")}")
    }

    @Test
    fun `a motion that plays only on a reprise is not reported as ignored`() {
        val hubNode = box("card", 600.0).copy(magicMove = MagicMoveNodeMotion(enter = UnmatchedMotion(durationMs = 300)))
        fun ignored(d: DeckDocument) = DeckDocumentCodec.validate(d).any { it.code == "NODE_MAGIC_MOVE_IGNORED" }
        val d = repriseDeck(hubNode)
        assertTrue(!ignored(d))
        assertTrue(ignored(d.copy(slides = d.slides.filter { it.id != "r" })), "without the reprise it never plays")
    }

    @Test
    fun `a node that leaves the hub before its last step does not play on the reprise`() {
        val leaving = box("card", 600.0, match = "k").copy(
            magicMove = MagicMoveNodeMotion(enter = UnmatchedMotion(durationMs = 300)),
            builds = listOf(Build.Exit(beat = 1, effect = "fade")),
        )
        fun issues(hubNode: NodeSpec): List<String> {
            val d = repriseDeck(hubNode)
            val hub = d.slides.first().copy(beats = listOf(BeatSpec(), BeatSpec()))
            return DeckDocumentCodec.validate(d.copy(slides = listOf(hub) + d.slides.drop(1)))
                .filter { it.code == "NODE_MAGIC_MOVE_IGNORED" || it.code == "MATCH_KEY_UNPAIRED" }
                .map { "${it.code} ${it.address}" }.sorted()
        }
        assertEquals(emptyList(), issues(leaving.copy(builds = emptyList())))
        assertEquals(
            listOf("MATCH_KEY_UNPAIRED a/card-a/match", "MATCH_KEY_UNPAIRED hub/card/match", "NODE_MAGIC_MOVE_IGNORED hub/card/magicMove/enter"),
            issues(leaving),
        )
    }
}
