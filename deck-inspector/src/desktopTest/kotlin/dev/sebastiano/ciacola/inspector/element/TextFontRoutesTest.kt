package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DrawnFontWeights
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextFormatEdits
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.RichTextValueEdits
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextFormat
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.document.TextStyleOverride
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A new font for a whole text from the inspector, from the text toolbar on a selected text, and from the
 * toolbar while the text is edited: the text keeps the weight that it shows, in the same way each time.
 */
class TextFontRoutesTest {

    private enum class Route { Inspector, SelectedText, EditedText }

    /** The style "title" gets its weight from the axis, not from its `weight`. */
    private val typography = mapOf("title" to TextStyleOverride(font = "Roboto", weight = 400, axes = mapOf("wght" to 800.0)))

    private val ownAxes = TextPayload(RichTextValue.Plain("x"), font = "Roboto", axes = mapOf("wght" to 650.0, "wdth" to 80.0))
    private val styled = TextPayload(RichTextValue.Plain("x"), style = "title")

    private fun change(beat: Int, text: String) = Build.Change(beat = beat, set = Json.parseToJsonElement("""{"text":$text}""").jsonObject)

    private fun words(beat: Int, value: RichTextValue) = change(beat, """{"value":${RichTextValueEdits.encodeJson(value)}}""")

    private fun runs(vararg runs: TextRun) = RichTextValue.Runs(runs.toList())

    private fun deck(text: TextPayload, builds: List<Build> = emptyList(), typography: Map<String, TextStyleOverride> = this.typography) = DeckDocument(
        id = "d",
        defaultTheme = "dark",
        fonts = BundledFontCatalog.Inter + BundledFontCatalog.Roboto + BundledFontCatalog.Montserrat +
            DeckFontDeclaration("Not Known", src = "fonts/NotKnown.ttf", variable = true),
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", typography = typography)),
        slides = listOf(SlideSpec(id = "s1", beats = List(4) { BeatSpec() }, nodes = listOf(NodeSpec(id = "t", text = text, builds = builds)))),
    )

    private fun DeckDocument.text(beat: Int): TextPayload =
        checkNotNull(JsonMergePatch.resolveNodeAtBeat(slides.single().nodes.single(), beat).text)

    private fun DeckDocument.weights(): List<Int?> = List(4) { text(it).weight }

    /** [doc] after [route] sets the font of the whole text to [family] on [beat]. */
    private fun after(route: Route, doc: DeckDocument, family: String?, beat: Int = 0, allBuilds: Boolean = true): DeckDocument {
        if (route == Route.EditedText) {
            val text = doc.text(beat)
            val plain = text.value.plainText
            val role = documentTextRoles(doc, null, DrawnFontWeights.AsRequested)(text)
            val step = InlineFormatStep(0, plain, 0, plain.length, TextFormat.Font(family), role)
            return applyInlineSessionToDocument(doc, "s1", "t", beat, plain, plain, emptyList(), listOf(step), allBuilds && beat > 0).first
        }
        val controller = DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply {
            selectLocation("s1", beat)
            selectNode("t")
            editAllBuilds = allBuilds
        }
        if (route == Route.Inspector) controller.setTextFont(family) else StageTextFormatOps.applyToBlock(controller, TextFormat.Font(family))
        return controller.store.document
    }

    @Test
    fun `a static font gets the weight that the axis had`() {
        for (route in Route.entries) {
            val changed = after(route, deck(ownAxes), "Inter")
            assertEquals(ownAxes.copy(font = "Inter", weight = 650, axes = emptyMap()), changed.text(0), "$route")
        }
    }

    @Test
    fun `every route writes the same deck, on each build and with each scope`() {
        val builds = listOf(
            change(1, """{"axes":{"wght":300}}"""),
            change(2, """{"font":"Inter","weight":500}"""),
            change(3, """{"style":"title","font":"Roboto","weight":null,"axes":{"wght":900}}"""),
        )
        val decks = listOf(deck(ownAxes), deck(ownAxes, builds), deck(styled), deck(styled, builds.take(2)), deck(styled, listOf(change(2, """{"style":"body"}"""))))
        for ((index, doc) in decks.withIndex()) {
            for (family in listOf("Inter", "Montserrat", "Roboto", "Not Known", null)) {
                for (beat in 0..3) {
                    for (allBuilds in listOf(true, false)) {
                        val inspector = after(Route.Inspector, doc, family, beat, allBuilds)
                        for (route in listOf(Route.SelectedText, Route.EditedText)) {
                            assertEquals(inspector, after(route, doc, family, beat, allBuilds), "deck $index, $family, build $beat, all $allBuilds, $route")
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `All builds keeps the weight of each build and This build the ones after it`() {
        val doc = deck(ownAxes, listOf(change(2, """{"axes":{"wght":300}}"""), change(3, """{"font":"Roboto","axes":{"wght":900}}""")))
        for (route in Route.entries) {
            assertEquals(listOf<Int?>(650, 650, 300, 900), after(route, doc, "Inter", beat = 1).weights(), "$route")
            val one = after(route, doc, "Inter", beat = 1, allBuilds = false)
            assertEquals(listOf(null, 650, 300, null), one.weights(), "$route")
            assertEquals(doc.text(3), one.text(3), "$route: a build with its own font looks as before")
        }
    }

    @Test
    fun `text typed into an empty text in a new font keeps the weight`() {
        val doc = deck(ownAxes.copy(value = RichTextValue.Plain("")))
        val role = documentTextRoles(doc, null, DrawnFontWeights.AsRequested)(doc.text(0))
        val step = InlineFormatStep(1, "x", 0, 1, TextFormat.Font("Inter"), role)
        val typed = applyInlineSessionToDocument(doc, "s1", "t", 0, "", "x", listOf(TextRangeEdit(0, 0, "x")), listOf(step)).first
        assertEquals(ownAxes.copy(font = "Inter", weight = 650, axes = emptyMap()), typed.text(0))
    }

    @Test
    fun `while editing, a build with another text keeps its font and weight`() {
        val doc = deck(ownAxes, listOf(change(1, """{"value":"y"}"""), change(2, """{"value":"x"}""")))
        val changed = after(Route.EditedText, doc, "Inter", beat = 2)
        assertEquals(listOf(650, null, 650, 650), changed.weights())
        assertEquals(doc.text(1), changed.text(1))
    }

    // --- The weight of the style --------------------------------------------------------------------

    @Test
    fun `the weight that the axis of the style gives stays in a static font and goes with Theme default`() {
        for (route in Route.entries) {
            for (beat in 0..1) {
                val doc = deck(styled)
                val changed = after(route, doc, "Inter", beat)
                assertEquals(List(4) { styled.copy(font = "Inter", weight = 800) }, List(4) { changed.text(it) }, "$route")
                assertEquals(doc, after(route, changed, null, beat), "$route: nothing stays behind")
            }
        }
    }

    @Test
    fun `on one build the weight of the style comes and goes too`() {
        for (route in Route.entries) {
            val changed = after(route, deck(styled), "Inter", beat = 1, allBuilds = false)
            assertEquals(listOf(null, 800, 800, 800), changed.weights(), "$route")
            val back = after(route, changed, null, beat = 1, allBuilds = false)
            assertEquals(List(4) { styled }, List(4) { back.text(it) }, "$route")
        }
    }

    @Test
    fun `the text gets no weight that it does not need`() {
        val sameWeight = mapOf("title" to TextStyleOverride(font = "Roboto", weight = 800, axes = mapOf("wght" to 800.0)))
        val staticStyle = mapOf("title" to TextStyleOverride(font = "Inter", weight = 400, axes = mapOf("wght" to 800.0)))
        for (route in Route.entries) {
            assertEquals(null, after(route, deck(styled, typography = sameWeight), "Inter").text(0).weight, "$route: the style has the same weight")
            assertEquals(null, after(route, deck(styled, typography = staticStyle), "Inter").text(0).weight, "$route: the axis was not drawn")
            assertEquals(null, after(route, deck(styled), "Montserrat").text(0).weight, "$route: the new font draws the axis")
            assertEquals(null, after(route, deck(styled), "Not Known").text(0).weight, "$route: the axes of the font are not known")
        }
    }

    @Test
    fun `Theme default keeps a weight that is not the one of the style`() {
        for (route in Route.entries) {
            val doc = deck(styled.copy(font = "Inter", weight = 300))
            assertEquals(styled.copy(weight = 300), after(route, doc, null).text(0), "$route")
        }
    }

    @Test
    fun `a later build with another style keeps the weight of that style`() {
        val doc = deck(styled, listOf(change(2, """{"style":"body"}""")))
        for (route in Route.entries) {
            assertEquals(listOf(800, 800, null, null), after(route, doc, "Inter", beat = 1).weights(), "$route")
        }
    }

    // --- Words with their own weight, axes or font --------------------------------------------------

    @Test
    fun `words with an axis of their own keep their weight when the whole text changes font`() {
        val text = ownAxes.copy(value = runs(TextRun(text = "Hello", axes = mapOf("wght" to 300.0)), TextRun(text = " big", weight = 900), TextRun(text = " world")))
        val expected = runs(TextRun(text = "Hello", weight = 300), TextRun(text = " big", weight = 900), TextRun(text = " world"))
        for (route in Route.entries) {
            assertEquals(ownAxes.copy(value = expected, font = "Inter", weight = 650, axes = emptyMap()), after(route, deck(text), "Inter").text(0), "$route")
            assertEquals(text.value, after(route, deck(text), "Montserrat").text(0).value, "$route: the new font has the axis")
        }
    }

    @Test
    fun `a later build with its own words keeps their weight`() {
        val own = runs(TextRun(text = "x", axes = mapOf("wght" to 300.0)), TextRun(text = "y"))
        val doc = deck(ownAxes, listOf(words(2, own)))
        for (route in Route.entries) {
            for (allBuilds in listOf(true, false)) {
                // While editing, All builds goes only to the builds with the same text.
                if (route == Route.EditedText && allBuilds) continue
                val changed = after(route, doc, "Inter", beat = 1, allBuilds)
                assertEquals(runs(TextRun(text = "x", weight = 300), TextRun(text = "y")), changed.text(2).value, "$route, all $allBuilds")
            }
        }
    }

    @Test
    fun `the toolbar gives the new font to words with their own font and the inspector does not`() {
        val text = ownAxes.copy(value = runs(TextRun(text = "Hello", font = "Montserrat", axes = mapOf("wght" to 300.0)), TextRun(text = " world")))
        assertEquals(text.value, after(Route.Inspector, deck(text), "Inter").text(0).value)
        for (route in listOf(Route.SelectedText, Route.EditedText)) {
            assertEquals(runs(TextRun(text = "Hello", weight = 300), TextRun(text = " world")), after(route, deck(text), "Inter").text(0).value, "$route")
        }
    }

    @Test
    fun `the inspector keeps the font of some words while others get a new weight`() {
        val own = TextRun(text = "Hello", font = "Inter", weight = 650)
        val text = ownAxes.copy(value = runs(own, TextRun(text = " big", axes = mapOf("wght" to 300.0)), TextRun(text = " world")))
        val inter = after(Route.Inspector, deck(text), "Inter")
        assertEquals(runs(own, TextRun(text = " big", weight = 300), TextRun(text = " world")), inter.text(0).value, "the whole text has the same font now")
        assertEquals(own, (after(Route.Inspector, inter, "Montserrat").text(0).value as RichTextValue.Runs).runs.first(), "it is still its own")
    }

    @Test
    fun `on one build the toolbar leaves the fonts of the words that a later build sets`() {
        val own = runs(TextRun(text = "x", font = "Montserrat"), TextRun(text = "y"))
        val doc = deck(ownAxes, listOf(words(2, own)))
        val changed = after(Route.SelectedText, doc, "Inter", beat = 1, allBuilds = false)
        assertEquals(own, changed.text(2).value)
    }

    /** [doc] after the toolbar gives "Hello" the font [family]. */
    private fun hello(text: TextPayload, family: String): TextPayload {
        val doc = deck(text)
        val role = documentTextRoles(doc, null, DrawnFontWeights.AsRequested)(text)
        return RichTextFormatEdits.formatTextNode(doc, "s1", "t", beat = 0, start = 0, end = 5, format = TextFormat.Font(family), role = role).text(0)
    }

    @Test
    fun `selected words in a static font get the weight that their own axis had`() {
        val text = ownAxes.copy(value = runs(TextRun(text = "Hello", axes = mapOf("wght" to 300.0)), TextRun(text = " world")))
        assertEquals(text.copy(value = runs(TextRun(text = "Hello", font = "Inter", weight = 300), TextRun(text = " world"))), hello(text, "Inter"))
    }

    @Test
    fun `selected words without a weight of their own need none in another font`() {
        // They take the weight that the text is drawn at, also when an axis gives it.
        for (text in listOf(ownAxes, styled)) {
            val plain = text.copy(value = RichTextValue.Plain("Hello world"))
            assertEquals(plain.copy(value = runs(TextRun(text = "Hello", font = "Inter"), TextRun(text = " world"))), hello(plain, "Inter"))
        }
    }
}
