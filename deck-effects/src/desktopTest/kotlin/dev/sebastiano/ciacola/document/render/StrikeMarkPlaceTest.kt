package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import kotlin.test.Test
import kotlin.test.assertTrue

/** A strike goes through the letters it marks, also when other letters on the line are larger. */
class StrikeMarkPlaceTest {

    /** The rows of the green word and of the red strike on it. */
    private fun check(textSize: Double, wordSize: Double) {
        val text = NodeSpec(
            id = "text",
            frame = FrameSpec(x = 20.0, y = 20.0, w = 760.0, h = 300.0),
            text = TextPayload(
                RichTextValue.Runs(listOf(TextRun("on ", size = textSize), TextRun("ll", size = wordSize, color = "#00FF00"))),
                font = "Inter",
                size = 100.0,
                color = "#FFFFFF",
            ),
        )
        val strike = NodeSpec(id = "strike", mark = MarkPayload(anchor = "text", start = 3, end = 5, style = "strike", color = "#FF0000", thickness = 0.02))
        val document = DeckDocument(
            id = "strike",
            stage = compactStage(800, 340),
            fonts = listOf(DeckFontDeclaration(family = "Inter", src = "Inter-Regular.ttf", weight = 400)),
            slides = listOf(SlideSpec(id = "a", background = Fill.Solid("#000000"), nodes = listOf(text, strike))),
        )
        DocumentStageHarness(document).use { stage ->
            val frame = stage.jumpAndSettle(Storyboard.Index(0, 0))
            fun rows(inked: (IntArray) -> Boolean) =
                (0 until frame.height).filter { y -> (0 until frame.width).any { x -> inked(frame.pixelRgba(x, y)) } }
            val word = rows { it[1] > 128 && it[0] < 64 }
            val line = rows { it[0] > 128 && it[1] < 64 }
            assertTrue(word.isNotEmpty() && line.isNotEmpty(), "the frame must show the word and the strike")
            assertTrue(
                line.first() > word.first() && line.last() < word.last(),
                "text $textSize, word $wordSize: the strike is at ${line.first()}..${line.last()}, the word at ${word.first()}..${word.last()}",
            )
        }
    }

    @Test
    fun `a strike on a small word goes through the word`() = check(textSize = 100.0, wordSize = 30.0)

    @Test
    fun `a strike beside a large word goes through the marked word`() = check(textSize = 240.0, wordSize = 100.0)

    @Test
    fun `a strike on a word of the same size stays where it was`() = check(textSize = 100.0, wordSize = 100.0)
}
