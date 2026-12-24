package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/**
 * A return slide shows the nodes of its hub, so a node that cannot travel to or from it is found too. The
 * issue is listed where the user can select the node, and once for all the slides that show it.
 */
class ReturnSlideCrossSlideLintTest {

    private val sharedText = TextPayload(value = RichTextValue.Plain("Shared"), size = 32.0)

    /** A slide with the text `shared`, which can travel. */
    private fun straight(id: String) = SlideSpec(
        id = id,
        nodes = listOf(NodeSpec(id = "shared", frame = FrameSpec(200.0, 200.0, 300.0, 80.0), text = sharedText)),
    )

    /** A slide with the text `shared`, which cannot travel, because its container distorts it. */
    private fun distorted(id: String, beats: Int = 1) = SlideSpec(
        id = id,
        beats = List(beats) { BeatSpec() },
        nodes = listOf(
            NodeSpec(
                id = "$id-group",
                frame = FrameSpec(200.0, 200.0, 300.0, 160.0),
                scale = ScaleValue.NonUniform(2.0, 1.0),
                stack = ContainerPayload(
                    children = listOf(
                        NodeSpec(id = "shared", frame = FrameSpec(40.0, 40.0, 120.0, 60.0), rotation = 30.0, text = sharedText),
                    ),
                ),
            ),
        ),
    )

    private fun empty(id: String) = SlideSpec(id = id)

    private fun returnTo(hub: String, id: String = "back") = SlideSpec(id = id, reprise = hub)

    private fun deck(vararg slides: SlideSpec) = DeckDocument(
        id = "return-slide-lint",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = slides.toList(),
    )

    private fun List<DocumentLintIssue>.crossSlide() = filter { it.source == DocumentLintSource.CrossSlide }

    /** Where each issue is listed: the slides it is about, and the slide, beat and node it points to. */
    private fun List<DocumentLintIssue>.places() =
        crossSlide().map { "${it.detail.substringBefore('/')} on ${it.slideId}@${it.beatIndex}/${it.nodeId}" }

    private fun check(document: DeckDocument) = runBlocking {
        DocumentDeckLintEngine().use { it.lintFullDeck(document).issues }
    }

    /** The issues after a check of the deck [before], and after [after] replaced it and one slide was checked. */
    private fun recheck(before: DeckDocument, after: DeckDocument, slideId: String) = runBlocking {
        val controller = DocumentDeckLintController(DeckDocumentStore(before, initialLoad = DeckLoadState.Loaded))
        try {
            controller.startFullDeckAudit(scope = this, themeNames = listOf("dark")).join()
            val first = controller.allIssues.places()
            controller.store.edit("Edit") { after }
            controller.lintSlideNow(slideIndex = after.slides.indexOfFirst { it.id == slideId }, themeNames = listOf("dark"))
            first to controller.allIssues.places()
        } finally {
            controller.close()
        }
    }

    @Test
    fun `a node of the hub that cannot travel from the return slide is listed on the hub`() {
        val issues = check(deck(distorted("hub", beats = 2), empty("detail"), returnTo("hub"), straight("next")))
        assertEquals(listOf("back->next on hub@1/shared"), issues.places())
        assertEquals(listOf("CROSS_SLIDE_SHEARED_TRANSFORM"), issues.crossSlide().map { it.code })
        assertEquals(0, issues.crossSlide().single().slideIndex)
    }

    @Test
    fun `a live specimen of the hub without a size is listed on the hub`() {
        fun live(id: String, frame: FrameSpec) =
            SlideSpec(id = id, nodes = listOf(NodeSpec(id = "live", frame = frame, specimen = SpecimenPayload(ref = "demo"))))
        val issues = check(
            deck(
                live("hub", FrameSpec(x = 200.0, y = 200.0)),
                empty("detail"),
                returnTo("hub"),
                live("next", FrameSpec(200.0, 200.0, 300.0, 200.0)),
            ),
        ).crossSlide()
        assertEquals(listOf("CROSS_SLIDE_SPECIMEN_MISSING_SIZE"), issues.map { it.code })
        assertEquals(listOf("back->next on hub@0/live"), issues.places())
    }

    @Test
    fun `a node of the slide next to the return slide is listed on that slide`() {
        val issues = check(deck(straight("hub"), empty("detail"), returnTo("hub"), distorted("next")))
        assertEquals(listOf("back->next on next@0/shared"), issues.places())
    }

    @Test
    fun `a node is not listed again for the return slide`() {
        // Listed for hub->detail already, whichever of the two slides holds the distorted text.
        assertEquals(
            listOf("hub->detail"),
            check(deck(distorted("hub"), straight("detail"), returnTo("hub"), straight("next"))).crossSlide()
                .map { it.detail.substringBefore('/') },
        )
        assertEquals(
            listOf("hub->detail"),
            check(deck(straight("hub"), distorted("detail"), returnTo("hub"))).crossSlide().map { it.detail.substringBefore('/') },
        )
        // Two return slides of one hub.
        assertEquals(
            listOf("back->next on hub@0/shared"),
            check(
                deck(distorted("hub"), empty("a"), returnTo("hub"), straight("next"), empty("b"), returnTo("hub", "back-2"), straight("end")),
            ).places(),
        )
    }

    @Test
    fun `an edit of the hub updates the issues next to its return slide`() {
        val good = deck(straight("hub"), empty("detail"), returnTo("hub"), straight("next"))
        val bad = deck(distorted("hub"), empty("detail"), returnTo("hub"), straight("next"))
        val listed = listOf("back->next on hub@0/shared")
        assertEquals(emptyList<String>() to listed, recheck(good, bad, slideId = "hub"))
        assertEquals(listed to emptyList<String>(), recheck(bad, good, slideId = "hub"))
    }

    @Test
    fun `an issue that was left out as a repeat is listed once the first one is gone`() {
        val before = deck(distorted("hub"), straight("detail"), returnTo("hub"), straight("next"))
        val after = deck(distorted("hub"), empty("detail"), returnTo("hub"), straight("next"))
        val (first, second) = recheck(before, after, slideId = "detail")
        assertEquals(listOf("hub->detail on hub@0/null"), first)
        assertEquals(listOf("back->next on hub@0/shared"), second)
    }

    @Test
    fun `an edit of one hub updates the issues of another hub whose return slide is next to its own`() {
        fun deckWith(hub: SlideSpec) = deck(
            hub, empty("a"), distorted("other"), empty("b"),
            returnTo("hub"), returnTo("other", "other-back"), empty("c"), returnTo("other", "other-back-2"), straight("next"),
        )
        val after = deckWith(empty("hub"))
        val (first, second) = recheck(deckWith(straight("hub")), after, slideId = "hub")
        assertEquals(listOf("back->other-back on other@0/shared"), first)
        assertEquals(listOf("other-back-2->next on other@0/shared"), second)
        assertEquals(check(after).places(), second)
    }

    @Test
    fun `a node that return slides of several hubs show is listed once`() {
        val nextToTheOtherHub = deck(
            distorted("x"), empty("a"), straight("y"), empty("b"),
            returnTo("x", "x-1"), straight("next"), empty("c"), returnTo("y", "y-1"), returnTo("x", "x-2"), empty("d"),
        )
        assertEquals(listOf("x-1->next on x@0/shared"), check(nextToTheOtherHub).places())

        // The slide between the return slides of two hubs has the node that cannot travel.
        val between = deck(
            straight("x"), empty("a"), straight("y"), empty("b"), returnTo("x", "x-1"), distorted("middle"), returnTo("y", "y-1"),
        )
        assertEquals(listOf("x-1->middle on middle@0/shared"), check(between).places())
    }

    private fun DeckDocument.skipping(id: String) =
        copy(slides = slides.map { if (it.id == id) it.copy(skipped = true) else it })

    @Test
    fun `an issue that was listed for a return slide moves to the next one when that slide is skipped`() {
        val before = deck(
            distorted("hub"), empty("a"), returnTo("hub", "back-1"), straight("next"), empty("b"), returnTo("hub", "back-2"), straight("end"),
        )
        val (first, second) = recheck(before, before.skipping("back-1"), slideId = "back-1")
        assertEquals(listOf("back-1->next on hub@0/shared"), first)
        assertEquals(listOf("back-2->end on hub@0/shared"), second)
        assertEquals(check(before.skipping("back-1")).places(), second)
    }

    @Test
    fun `skipping a slide checks the two slides that now follow each other`() {
        for (before in listOf(
            deck(distorted("hub"), empty("a"), returnTo("hub"), empty("between"), straight("end")),
            deck(distorted("hub"), empty("between"), straight("end")),
        )) {
            val after = before.skipping("between")
            val (first, second) = recheck(before, after, slideId = "between")
            assertEquals(emptyList(), first)
            assertEquals(1, second.size)
            assertEquals(check(after).places(), second)
        }
    }

    @Test
    fun `an issue moves to the next return slide of a hub when the first one gets another hub`() {
        fun deckWith(hubOfFirst: String) = deck(
            distorted("hub"), empty("a"), straight("other"), empty("b"), returnTo(hubOfFirst, "back-1"), straight("next"),
            empty("c"), returnTo("hub", "back-2"), straight("end"),
        )
        val (first, second) = recheck(deckWith("hub"), deckWith("other"), slideId = "back-1")
        assertEquals(listOf("back-1->next on hub@0/shared"), first)
        assertEquals(listOf("back-2->end on hub@0/shared"), second)
        assertEquals(check(deckWith("other")).places(), second)
    }
}
