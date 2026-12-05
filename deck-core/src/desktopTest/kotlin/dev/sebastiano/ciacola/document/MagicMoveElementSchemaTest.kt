package dev.sebastiano.ciacola.document

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The `transition.elements` schema: round trip, lint, and identical plans for decks without it. */
class MagicMoveElementSchemaTest {

    private val repoRoot: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile && File(it, "docs/decks").isDirectory }

    private fun shippedDecks(): List<File> =
        listOf("deck/src/desktopMain/resources/decks", "docs/decks")
            .flatMap { File(repoRoot, it).listFiles { f -> f.name.endsWith(".deck.json") }.orEmpty().toList() }
            .sortedBy { it.path }

    private fun transitionPlans(doc: DeckDocument): List<SegmentPlan> {
        val slides = doc.slides.filterNot { it.skipped }
        return slides.zipWithNext { a, b -> SegmentPlanner.planTransition(doc, a.id, b.id) }
    }

    /** Adds an empty override for every element that travels, which must not change any plan. */
    private fun withEmptyOverrides(doc: DeckDocument): DeckDocument {
        val slides = doc.slides.filterNot { it.skipped }
        val nextById = slides.zipWithNext().associate { (a, b) -> a.id to b }
        return doc.copy(
            slides = doc.slides.map { slide ->
                val t = slide.transition
                val next = nextById[slide.id]
                if (t?.type != TransitionType.MagicMove || next == null) return@map slide
                val ids = CrossSlideGeometry.matchCrossSlidePairs(slide, next, doc.stage).pairs.map { it.nodeId }
                slide.copy(transition = t.copy(elements = ids.associateWith { MagicMoveElementSpec() }))
            },
        )
    }

    @Test
    fun `shipped decks plan and print exactly as before`() {
        var magicMoves = 0
        for (file in shippedDecks()) {
            val doc = (DeckDocumentCodec.decode(file.readText()) as? DeckDecodeResult.Success)?.document ?: continue
            magicMoves += doc.slides.count { it.transition?.type == TransitionType.MagicMove }
            val printed = CanonicalJson.print(doc)
            assertFalse("\"elements\"" in printed, "${file.name} gained an elements key")
            val reparsed = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(printed), file.name).document
            assertEquals(printed, CanonicalJson.print(reparsed), "${file.name} round trip")
            assertEquals(transitionPlans(doc), transitionPlans(withEmptyOverrides(doc)), "${file.name} plans")
        }
        assertTrue(magicMoves > 0, "The shipped decks exercise at least one Magic Move")
    }

    private fun twoSlides(transition: TransitionSpec) = DeckDocument(
        id = "elements",
        slides = listOf(
            SlideSpec(
                id = "a",
                transition = transition,
                nodes = listOf(NodeSpec(id = "card", frame = FrameSpec(0.0, 0.0, 100.0, 50.0), text = TextPayload(RichTextValue.Plain("one two")))),
            ),
            SlideSpec(
                id = "b",
                nodes = listOf(NodeSpec(id = "card", frame = FrameSpec(300.0, 0.0, 100.0, 50.0), text = TextPayload(RichTextValue.Plain("one three")))),
            ),
        ),
    )

    @Test
    fun `element overrides print canonically and round trip`() {
        val doc = twoSlides(
            TransitionSpec(
                type = TransitionType.MagicMove,
                elements = mapOf(
                    "zeta" to MagicMoveElementSpec(durationMs = 900),
                    "card" to MagicMoveElementSpec(curve = Curve.Linear, path = "M 0 0 C 0 -80 300 -80 300 0"),
                ),
            ),
        )
        val printed = CanonicalJson.print(doc)
        assertTrue(printed.indexOf("\"card\": {") in 0 until printed.indexOf("\"zeta\""), printed)
        val reparsed = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(printed)).document
        assertEquals(doc.slides[0].transition, reparsed.slides[0].transition)
    }

    @Test
    fun `lint names ignored, unpaired and malformed overrides`() {
        fun codes(t: TransitionSpec) = mutableListOf<DocumentIssue>()
            .also { MagicMoveElementValidation.validate(twoSlides(t), it) }
            .map { it.code to it.address }
        val bad = mapOf(
            "ghost" to MagicMoveElementSpec(durationMs = 800),
            "card" to MagicMoveElementSpec(path = "M 0 0 Q"),
            "far" to MagicMoveElementSpec(path = "M 0 0 L 1e400 0"),
        )
        assertEquals(
            listOf("TRANSITION_ELEMENTS_IGNORED" to "a/transition/elements"),
            codes(TransitionSpec(type = TransitionType.Dissolve, elements = bad)),
        )
        assertEquals(
            setOf(
                "TRANSITION_ELEMENT_UNPAIRED" to "a/transition/elements/ghost",
                "TRANSITION_ELEMENT_UNPAIRED" to "a/transition/elements/far",
                "INVALID_MOTION_PATH" to "a/transition/elements/card/path",
                "INVALID_MOTION_PATH" to "a/transition/elements/far/path",
            ),
            codes(TransitionSpec(type = TransitionType.MagicMove, elements = bad)).toSet(),
        )
        assertEquals(emptyList(), codes(TransitionSpec(type = TransitionType.MagicMove, elements = mapOf("card" to MagicMoveElementSpec(durationMs = 800)))))
    }

    /** Decodes [doc] as printed JSON with [element] spliced in as `card`'s override. */
    private fun decodeWith(element: String): DeckDecodeResult {
        val printed = CanonicalJson.print(
            twoSlides(TransitionSpec(type = TransitionType.MagicMove, elements = mapOf("card" to MagicMoveElementSpec(durationMs = 1)))),
        )
        val marker = "\"card\": {"
        val start = printed.indexOf(marker)
        val end = printed.indexOf('}', start)
        assertTrue(start >= 0 && end > start, printed)
        return DeckDocumentCodec.decode(printed.substring(0, start) + "\"card\": $element" + printed.substring(end + 1))
    }

    @Test
    fun `an element's out-of-range spring is rejected at load with its address`() {
        val result = assertIs<DeckDecodeResult.Failure>(decodeWith("""{ "curve": { "spring": { "damping": 0.8, "stiffness": -1 } } }"""))
        val error = result.errors.single { it.code == "SPRING_STIFFNESS_OUT_OF_RANGE" }
        assertEquals("a/transition/elements/card", error.address)
        assertTrue("-1" in error.message, error.message)
    }

    @Test
    fun `an element's negative duration is rejected at load like the transition's`() {
        val result = assertIs<DeckDecodeResult.Failure>(decodeWith("""{ "durationMs": -5 }"""))
        assertEquals("a/transition/elements/card", result.errors.single { it.code == "NEGATIVE_DURATION_MS" }.address)
    }

    @Test
    fun `a valid element override with a spring still loads`() {
        val result = assertIs<DeckDecodeResult.Success>(decodeWith("""{ "curve": { "spring": { "damping": 0.8, "stiffness": 300 } }, "path": "M 0 0 L 300 0" }"""))
        val element = result.document.slides[0].transition!!.elements.getValue("card")
        assertEquals(Curve.Spring(damping = 0.8, stiffness = 300.0), element.curve)
        assertEquals("M 0 0 L 300 0", element.path)
    }

    @Test
    fun `a text element's duration is the base its morph phases share`() {
        val shared = TransitionSpec(type = TransitionType.MagicMove, durationMs = 500)
        val base = SegmentPlanner.planTransition(twoSlides(shared), "a", "b").tracks.single { it.kind == TrackKind.TransitionMove }
        val longer = SegmentPlanner.planTransition(
            twoSlides(shared.copy(elements = mapOf("card" to MagicMoveElementSpec(durationMs = 1000)))),
            "a",
            "b",
        ).tracks.single { it.kind == TrackKind.TransitionMove }
        assertEquals(500, base.endMs)
        assertEquals(1000, longer.endMs, "The morph keeps its sequence over the element's own duration")
    }
}
