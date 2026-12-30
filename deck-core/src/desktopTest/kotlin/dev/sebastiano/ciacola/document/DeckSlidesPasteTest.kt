package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Slides that are pasted together point to each other, and bring what they share once. */
class DeckSlidesPasteTest {
    private val frame = FrameSpec(0.0, 0.0, 480.0, 270.0)

    private fun text(style: String? = null) =
        NodeSpec(id = "t", frame = frame, text = TextPayload(RichTextValue.Plain("A"), style = style))

    private fun zoom(target: String, id: String = "z", builds: List<Build> = emptyList()) =
        NodeSpec(id = id, frame = frame, zoom = ZoomPayload(target = target), builds = builds)

    private fun zoomTo(target: String) = buildJsonObject { putJsonObject("zoom") { put("target", target) } }

    private fun deck(vararg slides: SlideSpec, theme: DeckThemeSpec = DeckThemeSpec(preset = "stageDark")) =
        DeckDocument(id = "d", themes = mapOf("dark" to theme), defaultTheme = "dark", slides = slides.toList())

    private fun DeckDocument.ids() = slides.map { it.id }

    private fun DeckDocument.slide(id: String) = slides.single { it.id == id }

    private fun DeckDocument.copied(vararg ids: String) = slides.filter { it.id in ids }.map { CopiedSlide(it, this) }

    private fun SlideSpec.zoomTargets() = nodes.mapNotNull { it.zoom?.target }

    private fun loadErrors(document: DeckDocument) =
        DeckDocumentCodec.validate(document).filter { it.severity == IssueSeverity.LoadError }

    private fun pasteAcross(source: DeckDocument, target: DeckDocument, vararg ids: String): Pair<DeckDocument, List<String>> {
        val copied = source.copied(*ids)
        val adapted = copied.zip(DeckSlidePaste.detached(copied)) { one, slide -> DeckSlidePaste.adapt(one, slide, target, null) }
        return DeckSlidePaste.pasteInOtherDeck(target, copied, adapted, afterSlideId = target.slides.first().id)
            .also { assertEquals(emptyList(), loadErrors(it.first)) }
    }

    /** A hub with zooms on `b` and on `x`, its section `b`, its return slide, and `x`. */
    private val section = deck(
        SlideSpec(id = "hub", nodes = listOf(zoom("b"), zoom("x", id = "out"))),
        SlideSpec(id = "b", nodes = listOf(text())),
        SlideSpec(id = "back", reprise = "hub", overrides = mapOf("out" to zoomTo("b"))),
        SlideSpec(id = "x"),
    ).copy(loopPeriodsMs = mapOf("b/t/spin" to 900L, "x/t/spin" to 100L))

    @Test
    fun slidesPastedTogetherPointToEachOther() {
        val (after, ids) = DeckSlidePaste.pasteInSameDeck(section, section.copied("hub", "b", "back"), afterSlideId = "back")

        assertEquals(listOf("hub-copy", "b-copy", "back-copy"), ids)
        assertEquals(listOf("hub", "b", "back", "hub-copy", "b-copy", "back-copy", "x"), after.ids())
        assertEquals(listOf("b-copy", "x"), after.slide("hub-copy").zoomTargets(), "x was not copied")
        assertEquals("hub-copy", after.slide("back-copy").reprise)
        assertEquals(zoomTo("b-copy"), after.slide("back-copy").overrides["out"])
        assertEquals(section.loopPeriodsMs + ("b-copy/t/spin" to 900L), after.loopPeriodsMs)
        assertEquals(section.slides, after.slides.filter { it.id !in ids }, "the originals stay as they are")
        assertEquals(emptyList(), loadErrors(after))
    }

    @Test
    fun aZoomThatABuildSetsPointsToThePastedSlideToo() {
        val change = Build.Change(beat = 1, set = zoomTo("b"))
        val doc = deck(
            SlideSpec(id = "a", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(zoom("x", builds = listOf(change)))),
            SlideSpec(id = "b"),
            SlideSpec(id = "x"),
        )
        val after = DeckSlidePaste.pasteInSameDeck(doc, doc.copied("a", "b"), afterSlideId = null).first
        val node = after.slide("a-copy").nodes.single()
        assertEquals(zoomTo("b-copy"), (node.builds.single() as Build.Change).set)
        assertEquals("x", node.zoom?.target)
    }

    @Test
    fun aReturnSlideCopiedWithoutItsHubWorksAsWhenItIsCopiedAlone() {
        val copied = section.copied("b", "back")
        val withHub = DeckSlidePaste.pasteInSameDeck(section, copied, "x").first
        assertEquals("hub", withHub.slide("back-copy").reprise)

        val withoutHub = DeckSlidePaste.pasteInSameDeck(deck(section.slide("x")), copied, "x", keepIds = true).first
        assertNull(withoutHub.slide("back").reprise)
        assertEquals(listOf("z", "out"), withoutHub.slide("back").nodes.map { it.id })
        assertEquals(listOf("b", "b"), withoutHub.slide("back").zoomTargets(), "the slide b has its id back")
    }

    @Test
    fun slidesThatWereCutTakeTheirIdsBackOnce() {
        val copied = section.copied("hub", "b", "back")
        val cut = DeckSlidesEdits.deleteSlides(section, listOf("hub", "b", "back")).first
        assertEquals(listOf("x"), cut.ids())

        val reserved = setOf("hub", "b", "back")
        val (once, first) = DeckSlidePaste.pasteInSameDeck(cut, copied, "x", reserved, keepIds = true)
        assertEquals(listOf("hub", "b", "back"), first)
        assertEquals(section.slides.take(3), once.slides.drop(1))
        assertEquals(section.loopPeriodsMs, once.loopPeriodsMs)

        val (twice, second) = DeckSlidePaste.pasteInSameDeck(once, copied, "x", reserved, keepIds = true)
        assertEquals(listOf("hub-copy", "b-copy", "back-copy"), second)
        assertEquals("hub-copy", twice.slide("back-copy").reprise)
    }

    @Test
    fun aNewIdIsNotOneThatAnotherPastedSlideKeeps() {
        val source = deck(SlideSpec(id = "a", nodes = listOf(zoom("a-copy"))), SlideSpec(id = "a-copy"))
        val (after, ids) = pasteAcross(source, deck(SlideSpec(id = "a")), "a", "a-copy")
        assertEquals(listOf("a-copy-2", "a-copy"), ids)
        assertEquals(listOf("a-copy"), after.slide("a-copy-2").zoomTargets())
    }

    @Test
    fun onlyASlideThatIsAloneIsADuplicate() {
        val doc = deck(SlideSpec(id = "a", nodes = listOf(text())), SlideSpec(id = "b"))
        assertEquals(
            DeckSlideEdits.duplicateSlide(doc, "a").let { (after, id) -> after to listOf(id) },
            DeckSlidePaste.pasteInSameDeck(doc, doc.copied("a"), afterSlideId = "a"),
        )
        assertEquals(
            listOf("a", "b", "a-copy", "b-copy"),
            DeckSlidePaste.pasteInSameDeck(doc, doc.copied("a", "b"), afterSlideId = "b").first.ids(),
        )
    }

    @Test
    fun anotherDeckGetsLinkedSlidesAndSharedStylesAndPalettesOnce() {
        val quote = TextStyleOverride(size = 44.0)
        val warm = SlidePaletteSpec(canvas = "#301000")
        val source = deck(
            SlideSpec(id = "hub", palette = "warm", nodes = listOf(zoom("b"), text(style = "quote"))),
            SlideSpec(id = "b", palette = "warm", nodes = listOf(text(style = "quote"))),
            SlideSpec(id = "back", reprise = "hub"),
            theme = DeckThemeSpec(typography = mapOf("quote" to quote)),
        ).copy(palettes = mapOf("warm" to warm))

        val (after, ids) = pasteAcross(source, deck(SlideSpec(id = "hub"), SlideSpec(id = "end")), "hub", "b", "back")

        assertEquals(listOf("hub-copy", "b", "back"), ids)
        assertEquals(listOf("hub", "hub-copy", "b", "back", "end"), after.ids())
        assertEquals("hub-copy", after.slide("back").reprise, "not the other deck's own slide of that name")
        assertEquals(listOf("b"), after.slide("hub-copy").zoomTargets())
        assertEquals(mapOf("quote" to quote), after.themes.getValue("dark").typography)
        assertEquals(mapOf("warm" to warm), after.palettes)
    }
}
