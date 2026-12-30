package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/** How the Issues panel words the warnings for layout names. */
class LayoutNameSentenceTest {

    @Test
    fun `an align in a row and an unknown fit of code read as full sentences`() = runBlocking {
        val code = NodeSpec(id = "n1", align = "center", code = CodePayload(value = "a", fit = "contain"))
        val row = NodeSpec(
            id = "n2",
            name = "Cards",
            frame = FrameSpec(x = 200.0, y = 200.0, w = 800.0, h = 400.0),
            row = ContainerPayload(children = listOf(code)),
        )
        val deck = DeckDocument(id = "d", slides = listOf(SlideSpec(id = "s", nodes = listOf(row))))

        val issues = DocumentDeckLintEngine().use { it.lintSingleSlide(deck, 0, includeStructuralInsights = false) }.issues
        fun sentence(code: String) = issues.filter { it.code == code }.map { plainLintSentence(it, deck) }
        assertEquals(
            listOf("The align 'center' does nothing, because \u201CCards\u201D is a row. Use alignItems of the row, which places all its children."),
            sentence("ALIGN_IN_ROW_OR_COLUMN"),
        )
        assertEquals(
            listOf(
                "Unknown code fit 'contain', drawn as code without a fit, so the card is as wide as the code. " +
                    "Use one of fillWidth, compact, shrinkToWidth, in the same letter case.",
            ),
            sentence("UNKNOWN_LAYOUT_NAME"),
        )
    }
}
