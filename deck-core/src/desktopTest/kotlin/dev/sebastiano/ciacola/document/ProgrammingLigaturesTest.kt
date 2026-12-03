package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** `by: character` delivers a programming ligature as one unit in a ligating font (#306). */
class ProgrammingLigaturesTest {

    private fun units(text: String, ligating: Boolean = true): List<String> {
        val tokens = TextTokenizer.tokenizeForDelivery(text, DeliveryBy.Character)
        val ranges = if (ligating) listOf(text.indices) else emptyList()
        val unitOf = ProgrammingLigatures.characterUnits(text, tokens, ranges)
        return tokens.indices.groupBy { unitOf[it] }.toSortedMap().values.map { members ->
            members.joinToString("") { tokens[it].text }
        }
    }

    @Test
    fun `every listed sequence is one unit`() {
        val sequences = listOf(
            "->", "<-", "=>", "--", "//", "/*", "*/", "==", "!=", "===", "!==", "<=", ">=",
            "::", "..", "...", "&&", "||", "++", "?:", "!!", "?.", "|>",
        )
        for (seq in sequences) {
            assertEquals(listOf("a", seq, "b"), units("a${seq}b"), "sequence '$seq'")
        }
    }

    @Test
    fun `longest sequence wins`() {
        assertEquals(listOf("===", "x"), units("===x"))
        assertEquals(listOf("!==", "x"), units("!==x"))
        assertEquals(listOf("...", "x"), units("...x"))
        // Four equals signs: the greedy match takes three, then the last one stands alone.
        assertEquals(listOf("===", "="), units("===="))
    }

    @Test
    fun `mixed code keeps other characters separate`() {
        assertEquals(
            listOf("v", "a", "l", "f", "=", "{", "x", "->", "x", "?.", "l", "e", "n", "}", "//", "o", "k"),
            units("val f = { x -> x?.len } // ok"),
        )
    }

    @Test
    fun `whitespace between characters breaks a sequence`() {
        assertEquals(listOf("a", "-", ">", "b"), units("a - > b"))
    }

    @Test
    fun `non-ligating font keeps per-character units`() {
        assertEquals(listOf("a", "-", ">", "b", "=", "=", "c"), units("a -> b == c", ligating = false))
    }

    @Test
    fun `sequence must sit inside one ligating range`() {
        val text = "a->b"
        val tokens = TextTokenizer.tokenizeForDelivery(text, DeliveryBy.Character)
        // Only "a-" ligates, so ">" is outside the range and "->" is not merged.
        val unitOf = ProgrammingLigatures.characterUnits(text, tokens, listOf(0..1))
        assertEquals(4, unitOf.distinct().size)
    }

    @Test
    fun `ligating families`() {
        assertTrue(ProgrammingLigatures.isLigatingFamily("JetBrains Mono"))
        assertTrue(ProgrammingLigatures.isLigatingFamily("jetbrains-mono"))
        assertTrue(ProgrammingLigatures.isLigatingFamily("Fira Code"))
        assertFalse(ProgrammingLigatures.isLigatingFamily("JetBrains Mono NL"))
        assertFalse(ProgrammingLigatures.isLigatingFamily("Inter"))
        assertFalse(ProgrammingLigatures.isLigatingFamily(null))
    }

    @Test
    fun `ligating ranges follow the resolved font`() {
        val noTheme = emptyMap<String, TextStyleOverride>()
        // A code role defaults to the theme's monospace family.
        assertEquals(listOf(0..3), ProgrammingLigatures.ligatingRanges(TextPayload(RichTextValue.Plain("a->b"), style = "code"), noTheme))
        // Prose in the body font does not ligate.
        assertEquals(emptyList(), ProgrammingLigatures.ligatingRanges(TextPayload(RichTextValue.Plain("a->b")), noTheme))
        // An explicit font wins over the role.
        assertEquals(
            emptyList(),
            ProgrammingLigatures.ligatingRanges(TextPayload(RichTextValue.Plain("a->b"), style = "code", font = "Inter"), noTheme),
        )
        // A theme override for the role wins over the role default.
        assertEquals(
            listOf(0..3),
            ProgrammingLigatures.ligatingRanges(
                TextPayload(RichTextValue.Plain("a->b"), style = "body"),
                mapOf("body" to TextStyleOverride(font = "JetBrains Mono")),
            ),
        )
        // Runs: only the run in JetBrains Mono ligates.
        val runs = TextPayload(
            RichTextValue.Runs(listOf(TextRun("go -> "), TextRun("a->b", font = "JetBrains Mono"))),
        )
        assertEquals(listOf(6..9), ProgrammingLigatures.ligatingRanges(runs, noTheme))
    }

    private fun arrowDocument(style: String?, font: String? = null, effect: String = "rise") = DeckDocument(
        id = "ligatures",
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "t",
                        frame = FrameSpec(0.0, 0.0, 800.0, 200.0),
                        text = TextPayload(value = RichTextValue.Plain("a -> b"), style = style, font = font),
                        builds = listOf(
                            Build.Enter(
                                beat = 1,
                                effect = effect,
                                by = DeliveryBy.Character,
                                stagger = Stagger(ms = 50),
                                durationMs = 200,
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun startsOf(doc: DeckDocument): List<Int> =
        SegmentPlanner.planSegment(doc, "s0", beat = 1).tracks.single { it.nodeId == "t" }.pieces!!.slots.map { it.startMs }

    @Test
    fun `arrow in JetBrains Mono builds in one step fewer`() {
        // Pieces stay one per character ("a", "-", ">", "b"); the arrow's two pieces share a start.
        val starts = startsOf(arrowDocument(style = "code"))
        assertEquals(listOf(0, 50, 50, 100), starts)
        assertEquals(3, starts.distinct().size)
    }

    @Test
    fun `arrow in a prose font builds per character`() {
        val starts = startsOf(arrowDocument(style = null))
        assertEquals(listOf(0, 50, 100, 150), starts)
        assertEquals(4, starts.distinct().size)
    }

    @Test
    fun `keyboard typing reveals the arrow at once`() {
        val starts = startsOf(arrowDocument(style = null, font = "JetBrains Mono", effect = "keyboard"))
        assertEquals(4, starts.size)
        assertEquals(starts[1], starts[2])
        assertEquals(3, starts.distinct().size)
    }
}
