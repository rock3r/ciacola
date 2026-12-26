package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.document.Vec2
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** The rules about a heading compare the sizes that the stage draws: with the scale, and with the sizes of single words. */
class DrawnTextSizeInsightTest {

    private val topLeft = Vec2(0.0, 0.0)

    private fun text(id: String, y: Double, value: RichTextValue, size: Double, scale: Double? = null, rotation: Double = 0.0) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 120.0, y = y, w = 700.0, h = 60.0),
        text = TextPayload(value = value, size = size, color = "foreground"),
        scale = scale?.let { ScaleValue.Uniform(it) },
        origin = topLeft,
        rotation = rotation,
    )

    private fun plain(text: String) = RichTextValue.Plain(text)

    private val prose = plain("This is the body of the slide and it has more than ten words in it.")

    private fun isReported(code: String, vararg nodes: NodeSpec): Boolean = runBlocking {
        val deck = DeckDocument(
            id = "drawn-sizes",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s", beats = listOf(BeatSpec()), nodes = nodes.toList())),
        )
        DocumentDeckLintEngine().use { it.lintFullDeck(deck).issues }.any { it.code == code }
    }

    private fun isWeak(vararg nodes: NodeSpec) = isReported(StructuralInsightRules.WEAK_TYPOGRAPHIC_HIERARCHY, *nodes)

    private fun hasLabelAbove(vararg nodes: NodeSpec) = isReported(StructuralInsightRules.DECORATIVE_EYEBROW, *nodes)

    @Test
    fun `a heading that its scale makes larger stands out`() {
        val body = text("body", 400.0, prose, size = 36.0)
        assertTrue(isWeak(text("heading", 100.0, plain("A claim"), size = 40.0), body))
        assertFalse(isWeak(text("heading", 100.0, plain("A claim"), size = 40.0, scale = 2.0), body))
    }

    @Test
    fun `a heading that its scale makes smaller does not stand out`() {
        val body = text("body", 400.0, prose, size = 36.0)
        assertFalse(isWeak(text("heading", 100.0, plain("A claim"), size = 80.0), body))
        assertTrue(isWeak(text("heading", 100.0, plain("A claim"), size = 80.0, scale = 0.5), body))
    }

    @Test
    fun `the scale of a container counts`() {
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(x = 120.0, y = 100.0, w = 700.0, h = 60.0),
            stack = ContainerPayload(children = listOf(text("heading", 0.0, plain("A claim"), size = 40.0))),
            scale = ScaleValue.Uniform(2.0),
            origin = topLeft,
        )
        assertFalse(isWeak(group, text("body", 400.0, prose, size = 36.0)))
    }

    @Test
    fun `the size of the words counts`() {
        val body = text("body", 400.0, prose, size = 36.0)
        val large = RichTextValue.Runs(listOf(TextRun("A claim", size = 90.0)))
        assertFalse(isWeak(text("heading", 100.0, large, size = 40.0), body), "all words of the heading are large")

        val small = RichTextValue.Runs(listOf(TextRun(prose.plainText, size = 30.0)))
        assertFalse(isWeak(text("heading", 100.0, plain("A claim"), size = 50.0), text("body", 400.0, small, size = 48.0)), "the body is small")
    }

    @Test
    fun `words in a transparent colour do not count`() {
        val body = text("body", 400.0, prose, size = 36.0)
        fun headingWith(extra: TextRun) = text("heading", 100.0, RichTextValue.Runs(listOf(TextRun("A claim "), extra)), size = 40.0)
        assertFalse(isWeak(headingWith(TextRun("large", size = 90.0)), body), "a large word that shows")
        assertTrue(isWeak(headingWith(TextRun("large", size = 90.0, color = "#00000000")), body), "a large word that does not show")

        val invisible = TextRun(prose.plainText + prose.plainText, size = 80.0, color = "#00000000")
        val mostlyInvisible = text("body", 400.0, RichTextValue.Runs(listOf(TextRun(prose.plainText), invisible)), size = 36.0)
        assertFalse(isWeak(text("heading", 100.0, plain("A claim"), size = 60.0), mostlyInvisible), "most letters of the body do not show")
    }

    @Test
    fun `the body has the size of most of its letters`() {
        val oneLargeWord = RichTextValue.Runs(listOf(TextRun("Note ", size = 80.0), TextRun(prose.plainText)))
        val body = text("body", 400.0, oneLargeWord, size = 36.0)
        assertTrue(isWeak(text("heading", 100.0, plain("A claim"), size = 40.0), body))
        assertFalse(isWeak(text("heading", 100.0, plain("A claim"), size = 60.0), body))
    }

    @Test
    fun `a label is above a heading when the heading is drawn large`() {
        val label = text("label", 100.0, plain("ARCHITECTURE"), size = 28.0)
        assertTrue(hasLabelAbove(label, text("heading", 180.0, plain("How it works"), size = 88.0)))
        assertTrue(hasLabelAbove(label, text("heading", 180.0, plain("How it works"), size = 44.0, scale = 2.0)))
        assertFalse(hasLabelAbove(label, text("heading", 180.0, plain("How it works"), size = 88.0, scale = 0.5)))
    }

    @Test
    fun `large text is not a label`() {
        val heading = text("heading", 200.0, plain("How it works"), size = 160.0)
        assertFalse(hasLabelAbove(text("label", 100.0, plain("ARCHITECTURE"), size = 28.0, scale = 2.0), heading))
        assertTrue(hasLabelAbove(text("label", 100.0, plain("ARCHITECTURE"), size = 80.0, scale = 0.4), heading))
    }

    @Test
    fun `a turned label at the largest size stays a label`() {
        val heading = text("heading", 180.0, plain("How it works"), size = 88.0)
        for (rotation in listOf(0.0, 1.0, 3.0, 7.0, 11.0)) {
            assertTrue(hasLabelAbove(text("label", 100.0, plain("ARCHITECTURE"), size = 44.0, rotation = rotation), heading), "turned by $rotation")
        }
    }
}
