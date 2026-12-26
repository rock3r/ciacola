package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A new font for one text keeps the text's own weight, on this build and on all builds. */
class TextFontWeightTest {

    /** What a build shows: the font, the weight and the axes of the text itself. */
    private data class Shown(val font: String?, val weight: Int?, val axes: Map<String, Double> = emptyMap())

    private fun change(beat: Int, text: String) = Build.Change(beat = beat, set = Json.parseToJsonElement("""{"text":$text}""").jsonObject)

    private fun controller(
        beat: Int,
        allBuilds: Boolean,
        text: TextPayload = TextPayload(RichTextValue.Plain("x"), font = "Roboto", axes = mapOf("wght" to 650.0, "wdth" to 80.0)),
        builds: List<Build> = emptyList(),
    ): DocumentElementInspectorController {
        val deck = DeckDocument(
            id = "d",
            defaultTheme = "dark",
            fonts = BundledFontCatalog.Inter + BundledFontCatalog.Roboto + BundledFontCatalog.Montserrat +
                DeckFontDeclaration("Not Known", src = "fonts/NotKnown.ttf", variable = true),
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s1", beats = List(4) { BeatSpec() }, nodes = listOf(NodeSpec(id = "t", text = text, builds = builds)))),
        )
        return DocumentElementInspectorController(DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded)).apply {
            selectLocation("s1", beat)
            selectNode("t")
            editAllBuilds = allBuilds
        }
    }

    private fun DocumentElementInspectorController.shown(): List<Shown> = shown(store.document)

    private fun shown(document: DeckDocument): List<Shown> = List(4) { beat ->
        val text = checkNotNull(JsonMergePatch.resolveNodeAtBeat(document.slides.single().nodes.single(), beat).text)
        Shown(text.font, text.weight, text.axes)
    }

    private val start = Shown("Roboto", null, mapOf("wght" to 650.0, "wdth" to 80.0))

    @Test
    fun `a static font gets the weight that the axis had, in one undo step`() {
        for (beat in listOf(0, 1)) {
            val c = controller(beat, allBuilds = true)
            assertTrue(c.setTextFont("Inter"))
            assertEquals(List(4) { Shown("Inter", 650) }, c.shown(), "build $beat")
            c.store.undo()
            assertEquals(List(4) { start }, c.shown())
        }
    }

    @Test
    fun `This build leaves the builds before it as they are`() {
        val c = controller(beat = 2, allBuilds = false)
        assertTrue(c.setTextFont("Inter"))
        assertEquals(listOf(start, start, Shown("Inter", 650), Shown("Inter", 650)), c.shown())
    }

    @Test
    fun `All builds keeps the weight of each build`() {
        val builds = listOf(change(1, """{"axes":{"wght":300}}"""), change(3, """{"axes":{"wght":900,"wdth":100}}"""))
        val c = controller(beat = 1, allBuilds = true, builds = builds)
        assertTrue(c.setTextFont("Inter"))
        assertEquals(listOf(650, 300, 300, 900).map { Shown("Inter", it) }, c.shown())
    }

    @Test
    fun `This build keeps the weights of the later builds that use its font`() {
        val builds = listOf(
            change(2, """{"axes":{"wght":300}}"""),
            change(3, """{"font":"Roboto","weight":null,"axes":{"wght":900}}"""),
        )
        val c = controller(beat = 1, allBuilds = false, builds = builds)
        assertTrue(c.setTextFont("Inter"))
        val last = Shown("Roboto", null, mapOf("wght" to 900.0, "wdth" to 80.0))
        assertEquals(listOf(start, Shown("Inter", 650), Shown("Inter", 300), last), c.shown())
    }

    @Test
    fun `a later build with its own font looks as before`() {
        val builds = listOf(change(2, """{"font":"Roboto"}"""), change(3, """{"axes":{"wdth":100}}"""))
        val c = controller(beat = 1, allBuilds = false, builds = builds)
        assertTrue(c.setTextFont("Inter"))
        assertEquals(listOf(start, Shown("Inter", 650), start, Shown("Roboto", null, mapOf("wght" to 650.0, "wdth" to 100.0))), c.shown())
    }

    @Test
    fun `an axis that a static font did not draw does not win on a later build`() {
        val builds = listOf(change(2, """{"font":"Inter","weight":300}"""))
        val c = controller(beat = 1, allBuilds = true, builds = builds)
        assertTrue(c.setTextFont("Montserrat"))
        val first = Shown("Montserrat", null, mapOf("wght" to 650.0))
        assertEquals(listOf(first, first, Shown("Montserrat", 300), Shown("Montserrat", 300)), c.shown())
    }

    @Test
    fun `a variable font keeps the axes that it has too`() {
        val c = controller(beat = 0, allBuilds = true)
        assertTrue(c.setTextFont("Montserrat"))
        assertEquals(List(4) { Shown("Montserrat", null, mapOf("wght" to 650.0)) }, c.shown())
    }

    @Test
    fun `an own weight on a static font counts in the next variable font`() {
        val text = TextPayload(RichTextValue.Plain("x"), font = "Inter", weight = 300, axes = mapOf("wght" to 800.0))
        for (allBuilds in listOf(false, true)) {
            val c = controller(beat = 1, allBuilds = allBuilds, text = text)
            assertTrue(c.setTextFont("Roboto"))
            assertEquals(Shown("Roboto", 300), c.shown()[1])
        }
    }

    @Test
    fun `only the font changes when the axes of the new font are not known`() {
        val c = controller(beat = 0, allBuilds = true)
        assertTrue(c.setTextFont("Not Known"))
        assertEquals(List(4) { start.copy(font = "Not Known") }, c.shown())
    }

    @Test
    fun `a new built-in font and Browse Google Fonts set the font the same way`() {
        val c = controller(beat = 1, allBuilds = false)
        val added = checkNotNull(c.textFontSheetTarget(null).apply)(c.store.document, "Inter")
        assertEquals(listOf(start) + List(3) { Shown("Inter", 650) }, shown(added))

        val pen = BundledFontCatalog.AllBundled.filter { it.family == "Nanum Pen Script" }
        assertTrue(c.setTextFont("Nanum Pen Script", pen))
        assertEquals(listOf(start) + List(3) { Shown("Nanum Pen Script", 650) }, c.shown())
        assertTrue(c.store.document.fonts.containsAll(pen))
    }

    @Test
    fun `the font that the build shows already adds no change`() {
        val c = controller(beat = 1, allBuilds = false)
        c.setTextFont("Roboto")
        assertEquals(emptyList(), c.store.document.slides.single().nodes.single().builds)
    }
}
