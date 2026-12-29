package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A built-in text style takes what the theme sets for it, however the deck writes its letters. */
class ThemeStyleLetterCaseTest {

    private fun render(style: String, typography: String): RenderedFrame {
        val json = """
            {
              "format": 1, "id": "style-case",
              "stage": { "width": 480, "height": 270 },
              "themes": { "t": { "colors": { "background": "#000000", "foreground": "#FFFFFF" }, "typography": $typography } },
              "defaultTheme": "t",
              "slides": [ { "id": "s", "nodes": [
                { "id": "t", "frame": { "x": 20, "y": 20, "w": 440 }, "text": { "value": "HHHH", "style": "$style" } } ] } ]
            }
        """.trimIndent()
        val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json)).document
        return DocumentStageHarness(doc).use { h -> h.jumpAndSettle(Storyboard.Index(0, 0)) }
    }

    @Test
    fun `a title with other letter case draws with the title of the theme`() {
        val theme = """{ "title": { "size": 40, "color": "#FF0000" } }"""
        val expected = render("title", theme)
        assertTrue(diffFrames(expected, render("title", "{}")).differingPixels > 40, "the theme changes the title")
        for (style in listOf("Title", "TITLE")) assertFramesEqual(expected, render(style, theme), style)
    }
}
