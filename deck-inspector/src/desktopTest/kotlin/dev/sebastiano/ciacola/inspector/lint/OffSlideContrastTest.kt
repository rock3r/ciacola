package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.GradientSpec
import dev.sebastiano.ciacola.document.GradientStop
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/**
 * Nothing is behind an element that is completely off the slide, so the check does not say that it could
 * not measure its contrast. The warning about its place stays.
 */
class OffSlideContrastTest {

    /** Left of the slide, 100 units from its edge. */
    private val off = FrameSpec(-700.0, 300.0, 600.0, 300.0)
    private val on = off.copy(x = 200.0)

    /** Backgrounds that the check can only compare in a picture of the slide. */
    private val gradient = Fill.Gradient(GradientSpec(stops = listOf(GradientStop(0.0, "#101010"), GradientStop(1.0, "#181818"))))
    private val missingImage = Fill.Image(ImageFillSpec(src = "does-not-exist.png"))

    private fun table(frame: FrameSpec) =
        NodeSpec(id = "table", frame = frame, table = TablePayload(rows = listOf(listOf("Tool", "Time"), listOf("Gradle", "6 s"))))

    private fun text(frame: FrameSpec) =
        NodeSpec(id = "text", frame = frame, text = TextPayload(value = RichTextValue.Plain("Label"), size = 44.0, color = "#F5F5F5"))

    private fun codes(node: NodeSpec, background: Fill): List<String> {
        val document = DeckDocument(
            id = "off-slide-contrast",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s", background = background, nodes = listOf(node))),
        )
        return runBlocking { DocumentDeckLintEngine().use { it.lintFullDeck(document) } }.issues
            .filter { it.nodeId == node.id && it.code in setOf("CONTRAST_UNKNOWN", "STAGE_OUT_OF_BOUNDS", DocumentOffSlideLint.CODE) }
            .map { it.code }
    }

    @Test
    fun `a table off the slide only gets the warning about its place`() {
        assertEquals(listOf(DocumentOffSlideLint.CODE), codes(table(off), gradient))
        assertEquals(listOf(DocumentOffSlideLint.CODE), codes(table(off), missingImage))
    }

    @Test
    fun `text off the slide over a gradient only gets the warning about its place`() {
        assertEquals(listOf("STAGE_OUT_OF_BOUNDS"), codes(text(off), gradient))
    }

    @Test
    fun `text off the slide over a missing image only gets the warning about its place`() {
        assertEquals(listOf("STAGE_OUT_OF_BOUNDS"), codes(text(off), missingImage))
    }

    @Test
    fun `a contrast that cannot be measured on the slide is still reported`() {
        for (node in listOf(table(on), text(on), table(off.copy(x = -100.0)))) {
            assertEquals(1, codes(node, missingImage).count { it == "CONTRAST_UNKNOWN" }, "${node.id} at ${node.frame?.x}")
        }
        assertEquals(emptyList(), codes(table(on), gradient))
        assertEquals(emptyList(), codes(text(on), gradient))
    }
}
