package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Pasting a slide keeps what it looks like, and never takes an id or a declaration that another slide needs. */
class DeckSlidePasteTest {
    private val frame = FrameSpec(0.0, 0.0, 100.0, 40.0)

    private fun text(color: String? = null, style: String? = null, builds: List<Build> = emptyList()) =
        NodeSpec(id = "t", frame = frame, text = TextPayload(RichTextValue.Plain("A"), style = style, color = color), builds = builds)

    private fun deck(
        vararg slides: SlideSpec,
        theme: DeckThemeSpec = DeckThemeSpec(preset = "stageDark"),
        palettes: Map<String, SlidePaletteSpec> = emptyMap(),
    ) = DeckDocument(
        id = "d",
        themes = mapOf("dark" to theme),
        defaultTheme = "dark",
        palettes = palettes,
        slides = slides.toList(),
    )

    private fun DeckDocument.ids() = slides.map { it.id }

    private fun loadErrors(document: DeckDocument) =
        DeckDocumentCodec.validate(document).filter { it.severity == IssueSeverity.LoadError }

    /** Pastes the only slide of [source] at the end of [target], as Studio does without any files. */
    private fun pasteAcross(source: DeckDocument, target: DeckDocument, slide: SlideSpec = source.slides.first()): Pair<DeckDocument, SlideSpec> {
        val copied = CopiedSlide(slide, source)
        val adapted = DeckSlidePaste.adapt(copied, DeckSlidePaste.detached(copied), target, null)
        val (after, id) = DeckSlidePaste.pasteInOtherDeck(target, copied, adapted, afterSlideId = null)
        assertEquals(emptyList(), loadErrors(after))
        return after to after.slides.single { it.id == id }
    }

    @Test
    fun aSlideRightAfterItsOriginalIsADuplicate() {
        val doc = deck(SlideSpec(id = "a", nodes = listOf(text())), SlideSpec(id = "b"))
        assertEquals(
            DeckSlideEdits.duplicateSlide(doc, "a"),
            DeckSlidePaste.pasteInSameDeck(doc, CopiedSlide(doc.slides[0], doc), afterSlideId = "a"),
        )
    }

    @Test
    fun aSlideIsPastedAsItWasCopiedWithItsLoopSettings() {
        val doc = deck(SlideSpec(id = "a", nodes = listOf(text())), SlideSpec(id = "b")).copy(loopPeriodsMs = mapOf("a/t/spin" to 900L))
        val copied = CopiedSlide(doc.slides[0], doc)
        val edited = doc.copy(slides = listOf(doc.slides[0].copy(title = "Later"), doc.slides[1]), loopPeriodsMs = mapOf("a/t/spin" to 100L))

        val (after, id) = DeckSlidePaste.pasteInSameDeck(edited, copied, afterSlideId = "b", reservedIds = setOf("a-copy"))

        assertEquals("a-copy-2", id, "a review comment still names a-copy")
        assertEquals(listOf("a", "b", "a-copy-2"), after.ids())
        assertNull(after.slides.last().title)
        assertEquals(mapOf("a/t/spin" to 100L, "a-copy-2/t/spin" to 900L), after.loopPeriodsMs)
    }

    @Test
    fun aSlideThatWasCutTakesItsIdBackOnce() {
        val doc = deck(SlideSpec(id = "a"), SlideSpec(id = "b"))
        val copied = CopiedSlide(doc.slides[0], doc)
        val cut = DeckSlideEdits.deleteSlide(doc, "a").first

        // Its own comments still name the id, and they belong to it.
        val (once, first) = DeckSlidePaste.pasteInSameDeck(cut, copied, "b", reservedIds = setOf("a"), keepId = true)
        val (twice, second) = DeckSlidePaste.pasteInSameDeck(once, copied, "b", reservedIds = setOf("a"), keepId = true)

        assertEquals("a" to "a-copy", first to second)
        assertEquals(listOf("b", "a-copy", "a"), twice.ids())
    }

    @Test
    fun aReturnSlideIsAnOrdinarySlideWithoutItsHub() {
        val doc = deck(SlideSpec(id = "hub", nodes = listOf(text())), SlideSpec(id = "b"), SlideSpec(id = "back", reprise = "hub"))
        val copied = CopiedSlide(doc.slides[2], doc)

        val withHub = DeckSlidePaste.pasteInSameDeck(doc, copied, "b").first
        assertEquals("hub", withHub.slides[2].reprise)

        val withoutHub = DeckSlidePaste.pasteInSameDeck(deck(doc.slides[1]), copied, "b").first.slides.last()
        val elsewhere = pasteAcross(doc, deck(SlideSpec(id = "x")), slide = doc.slides[2]).second
        for (slide in listOf(withoutHub, elsewhere)) {
            assertNull(slide.reprise)
            assertEquals(listOf("t"), slide.nodes.map { it.id })
        }
    }

    @Test
    fun anotherDeckGivesAFreeIdAndKeepsTheLoopSettings() {
        val source = deck(SlideSpec(id = "a", nodes = listOf(text()))).copy(loopPeriodsMs = mapOf("a/t/spin" to 900L))

        assertEquals("a", pasteAcross(source, deck(SlideSpec(id = "x"))).second.id)
        val (after, pasted) = pasteAcross(source, deck(SlideSpec(id = "a")))
        assertEquals("a-copy", pasted.id)
        assertEquals(mapOf("a-copy/t/spin" to 900L), after.loopPeriodsMs)
    }

    @Test
    fun aColourThatOnlyTheSourceThemeHasBecomesThatColour() {
        val change = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("text") { put("color", "brand") } })
        val slide = SlideSpec(id = "a", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(text(color = "brand", builds = listOf(change))))
        val source = deck(slide, theme = DeckThemeSpec(colors = mapOf("brand" to "#123456")))

        val node = pasteAcross(source, deck(SlideSpec(id = "x"))).second.nodes.single()
        assertEquals("#123456", node.text?.color)
        val patch = (node.builds.single() as Build.Change).set
        assertEquals(buildJsonObject { putJsonObject("text") { put("color", "#123456") } }, patch)

        val branded = deck(SlideSpec(id = "x"), theme = DeckThemeSpec(colors = mapOf("brand" to "#654321")))
        assertEquals("brand", pasteAcross(source, branded).second.nodes.single().text?.color, "the target's own colour wins")
        val common = deck(slide.copy(nodes = listOf(text(color = "accent"))))
        assertEquals("accent", pasteAcross(common, branded).second.nodes.single().text?.color)
    }

    @Test
    fun aTextStyleAndAPaletteThatTheTargetLacksComeAlong() {
        val quote = TextStyleOverride(size = 44.0, color = "brand")
        val slide = SlideSpec(id = "a", palette = "warm", nodes = listOf(text(style = "quote")))
        val source = deck(
            slide,
            theme = DeckThemeSpec(colors = mapOf("brand" to "#123456"), typography = mapOf("quote" to quote)),
            palettes = mapOf("warm" to SlidePaletteSpec(canvas = "#301000")),
        )

        val after = pasteAcross(source, deck(SlideSpec(id = "x"))).first
        assertEquals(quote.copy(color = "#123456"), after.themes.getValue("dark").typography["quote"])
        assertEquals(SlidePaletteSpec(canvas = "#301000"), after.palettes["warm"])

        val own = TextStyleOverride(size = 20.0)
        val cold = SlidePaletteSpec(canvas = "#001030")
        val target = deck(SlideSpec(id = "x"), theme = DeckThemeSpec(typography = mapOf("quote" to own)), palettes = mapOf("warm" to cold))
        val kept = pasteAcross(source, target).first
        assertEquals(target.themes, kept.themes)
        assertEquals(target.palettes, kept.palettes)
    }

    @Test
    fun imagePathsChangeWhereverASlideNamesThem() {
        val change = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("image") { put("src", "b.png") } })
        val image = NodeSpec(id = "i", frame = frame, image = ImagePayload(src = "a.png"), builds = listOf(change))
        val slide = SlideSpec(
            id = "a",
            background = Fill.Image(ImageFillSpec(src = "a.png")),
            beats = listOf(BeatSpec(), BeatSpec()),
            nodes = listOf(NodeSpec(id = "box", frame = frame, stack = ContainerPayload(children = listOf(image)))),
        )
        assertEquals(setOf("a.png", "b.png"), slide.imageSources())

        val renamed = DeckSlidePaste.withImageSources(slide, mapOf("a.png" to "a-2.png", "b.png" to "b-2.png"))
        assertNotEquals(slide, renamed)
        assertEquals(setOf("a-2.png", "b-2.png"), renamed.imageSources())
        assertEquals(slide, DeckSlidePaste.withImageSources(renamed, mapOf("a-2.png" to "a.png", "b-2.png" to "b.png")))
    }

    @Test
    fun zoomsToSlidesThatTheDeckLacksAreCounted() {
        fun zoom(id: String, target: String) = NodeSpec(id = id, frame = frame, zoom = ZoomPayload(target = target))
        val slide = SlideSpec(id = "a", nodes = listOf(zoom("z1", "x"), zoom("z2", "gone")))
        assertEquals(1, DeckSlidePaste.zoomsWithoutSlide(deck(slide, SlideSpec(id = "x")), slide))
        assertEquals(2, DeckSlidePaste.zoomsWithoutSlide(deck(slide), slide))
    }
}
