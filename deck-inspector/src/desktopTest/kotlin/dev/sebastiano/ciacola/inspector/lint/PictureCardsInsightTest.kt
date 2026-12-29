package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/** "Every text block is boxed" is about text in cards, not about cards that show a picture. */
class PictureCardsInsightTest {

    private fun text(id: String, frame: FrameSpec, value: String, size: Double) =
        NodeSpec(id = id, frame = frame, text = TextPayload(value = RichTextValue.Plain(value), size = size, color = "foreground"))

    /** A slide with a title and three rounded cards in a row, each with this content. */
    private fun boxedTextIssues(content: (Int) -> NodeSpec): List<String?> {
        val cards = (0..2).map { index ->
            NodeSpec(
                id = "card-$index",
                frame = FrameSpec(120.0 + index * 580.0, 340.0, 520.0, 480.0),
                stack = ContainerPayload(
                    surface = SurfaceSpec(fill = Fill.Solid("surface"), cornerRadius = 16.0),
                    children = listOf(content(index)),
                ),
            )
        }
        val title = text("title", FrameSpec(120.0, 90.0, 1600.0, 110.0), "Three shapes", 80.0)
        val doc = DeckDocument(
            id = "picture-cards",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s1", nodes = listOf(title) + cards)),
        )
        return runBlocking {
            DocumentDeckLintEngine().use { engine ->
                engine.lintFullDeck(doc).issues.filter { it.code == DocumentDeckStructuralInsights.RULE_CARDITIS }.map { it.nodeId }
            }
        }
    }

    @Test
    fun `three cards with a picture under a title box no text`() {
        val issues = boxedTextIssues { index ->
            NodeSpec(
                id = "picture-$index",
                frame = FrameSpec(60.0, 40.0, 400.0, 400.0),
                shape = ShapePayload(geometry = ShapeGeometry.Ellipse, fill = Fill.Solid("accent")),
            )
        }
        assertEquals(emptyList(), issues)
    }

    @Test
    fun `three cards with text under a title still box every text`() {
        val issues = boxedTextIssues { index -> text("point-$index", FrameSpec(40.0, 40.0, 440.0, 120.0), "Point $index", 40.0) }
        assertEquals(listOf<String?>("card-0"), issues)
    }
}
