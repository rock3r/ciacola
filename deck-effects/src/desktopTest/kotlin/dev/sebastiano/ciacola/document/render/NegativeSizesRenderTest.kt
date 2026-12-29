package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A deck with a negative padding, corner radius or line height loads with a lint error, so it has to draw as well. */
class NegativeSizesRenderTest {

    private fun render(node: String, typography: String = "{}"): RenderedFrame {
        val json = """
            {
              "format": 1, "id": "negative-sizes",
              "stage": { "width": 480, "height": 270 },
              "themes": { "t": { "colors": { "background": "#000000", "foreground": "#FFFFFF" }, "typography": $typography } },
              "defaultTheme": "t",
              "slides": [ { "id": "s", "beats": [{}, {}], "nodes": [ $node ] } ]
            }
        """.trimIndent()
        val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json)).document
        return DocumentStageHarness(doc).use { h -> h.jumpAndSettle(Storyboard.Index(0, 0)) }
    }

    /** Both draw the same, and they do draw something on the black stage. */
    private fun assertSameDrawing(expected: RenderedFrame, actual: RenderedFrame) {
        assertTrue(expected.countNonMatchingPixels(0, 0, 0, tolerance = 40) > 100, "the element is drawn")
        assertFramesEqual(expected, actual)
    }

    private fun container(kind: String, padding: String, surfacePadding: String) = """
        { "id": "box", "frame": { "x": 40, "y": 40, "w": 300, "h": 160 }, "$kind": {
          "padding": $padding, "surface": { "fill": "#0000FF", "padding": $surfacePadding }, "children": [
            { "id": "dot", "frame": { "w": 60, "h": 60 }, "shape": { "geometry": "rect", "fill": "#FF0000" } } ] } }
    """.trimIndent()

    @Test
    fun `a negative padding of a container is drawn as none`() {
        for (kind in listOf("stack", "row", "column")) {
            val none = render(container(kind, "0", "0"))
            assertSameDrawing(none, render(container(kind, "-20", "0")))
            assertSameDrawing(none, render(container(kind, """{ "left": -20, "top": -5 }""", "-3")))
        }
    }

    private fun text(lineHeight: String, padding: Int = 0) = """
        { "id": "t", "frame": { "x": 40, "y": 40, "w": 400, "h": 200 },
          "text": { "value": "HHHH", "size": 40, "color": "#FFFFFF"$lineHeight, "surface": { "fill": "#0000FF", "padding": $padding } } }
    """.trimIndent()

    @Test
    fun `a negative padding of a text card is drawn as none`() {
        assertSameDrawing(render(text("")), render(text("", padding = -12)))
    }

    @Test
    fun `a negative corner radius of a card with a border is drawn as a square corner`() {
        fun card(radius: Int, builds: String = "") = """
            { "id": "box", "frame": { "x": 40, "y": 40, "w": 300, "h": 160 }$builds, "stack": { "children": [],
              "surface": { "fill": "#0000FF", "stroke": { "color": "#FFFFFF", "width": 6 }, "cornerRadius": $radius } } }
        """.trimIndent()
        // An element with a `change` build draws its card in another way.
        val change = """, "builds": [ { "kind": "change", "beat": 1, "set": { "opacity": 0.5 } } ]"""
        for (builds in listOf("", change)) assertSameDrawing(render(card(0, builds)), render(card(-20, builds)))
    }

    @Test
    fun `a negative line height of a text is ignored`() {
        val none = render(text(""))
        assertSameDrawing(none, render(text(""", "lineHeight": -1.2""")))
        assertSameDrawing(none, render(text(""", "lineHeight": -48""")))
    }

    @Test
    fun `a negative line height of the code role is ignored`() {
        val code = """
            { "id": "c", "frame": { "x": 20, "y": 20, "w": 440, "h": 200 }, "code": { "value": "val a = 1\nval b = 2", "language": "kotlin" } }
        """.trimIndent()
        assertSameDrawing(
            render(code, """{ "code": { "size": 30 } }"""),
            render(code, """{ "code": { "size": 30, "lineHeight": -40 } }"""),
        )
    }

    /** The line height is a share of the size, so a negative size gives a negative line height too. */
    @Test
    fun `a negative text size does not stop the slide from drawing`() {
        val dot = """{ "id": "dot", "frame": { "x": 20, "y": 220, "w": 40, "h": 40 }, "shape": { "geometry": "rect", "fill": "#FF0000" } }"""
        fun assertDotDrawn(frame: RenderedFrame) = assertTrue(frame.countNonMatchingPixels(0, 0, 0, tolerance = 40) >= 1600, "the dot is drawn")

        assertDotDrawn(render("""$dot, { "id": "t", "text": { "value": "HHHH", "size": -40, "lineHeight": 1.2 } }"""))
        val code = """{ "id": "c", "frame": { "x": 20, "y": 20, "w": 440, "h": 180 }, "code": { "value": "val a = 1", "language": "kotlin" } }"""
        assertDotDrawn(render("$dot, $code", """{ "code": { "size": -30 } }"""))
    }

    /** Half of a Magic Move from [from] to [to]. */
    private fun renderMove(from: String, to: String): RenderedFrame {
        val json = """
            {
              "format": 1, "id": "negative-sizes-move",
              "stage": { "width": 480, "height": 270 },
              "themes": { "t": { "colors": { "background": "#000000", "foreground": "#FFFFFF" } } },
              "defaultTheme": "t",
              "slides": [
                { "id": "a", "nodes": [ $from ], "transition": { "type": "magicMove", "durationMs": 1000, "curve": "linear" } },
                { "id": "b", "nodes": [ $to ] }
              ]
            }
        """.trimIndent()
        val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json)).document
        return DocumentStageHarness(doc).use { h -> h.seekSegment(0, 0.5f) }
    }

    @Test
    fun `a Magic Move of an element inside a negative padding takes the same way`() {
        val target = """{ "id": "dot", "frame": { "x": 380, "y": 180, "w": 60, "h": 60 }, "shape": { "geometry": "rect", "fill": "#FF0000" } }"""
        fun box(padding: Int) = """
            { "id": "box", "frame": { "x": 40, "y": 40, "w": 200, "h": 160 }, "stack": { "padding": $padding, "children": [
              { "id": "dot", "frame": { "x": 0, "y": 0, "w": 60, "h": 60 }, "shape": { "geometry": "rect", "fill": "#FF0000" } } ] } }
        """.trimIndent()
        assertSameDrawing(renderMove(box(0), target), renderMove(box(-20), target))
    }

    @Test
    fun `a text and a code card with a negative padding move as ones without a padding`() {
        fun words(x: Int, padding: Int) = """
            { "id": "t", "frame": { "x": $x, "y": 20, "w": 200, "h": 100 },
              "text": { "value": "one two three four", "size": 30, "color": "#FFFFFF", "surface": { "fill": "#0000FF", "padding": $padding } } },
            { "id": "c", "frame": { "x": $x, "y": 140, "w": 200, "h": 100 },
              "code": { "value": "val a = 1", "language": "kotlin", "surface": { "fill": "#0000FF", "padding": $padding } } }
        """.trimIndent()
        assertSameDrawing(renderMove(words(20, 0), words(240, 0)), renderMove(words(20, -30), words(240, -30)))
    }

    @Test
    fun `the measurers leave a negative padding out`() {
        MagicTextV2TestSupport.ensureComposeRegistered()
        val doc = DeckDocument(id = "measure", defaultTheme = "dark", themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")))
        val none = TextPayload(value = RichTextValue.Plain("one two three four five six"), size = 40.0)
        val negative = none.copy(surface = SurfaceSpec(padding = PaddingSpec(-30.0)))
        val heights = documentTextHeightMeasurer(doc, fontResolverHandle = null)
        assertEquals(heights.heightAt(none, 300.0), heights.heightAt(negative, 300.0))
        val baselines = documentTextBaselineMeasurer(doc, fontResolverHandle = null)
        assertEquals(baselines.baselinesAt(none, 300.0), baselines.baselinesAt(negative, 300.0))

        val word = NodeSpec(id = "word", frame = FrameSpec(x = 50.0, y = 10.0))
        val box = NodeSpec(id = "box", frame = FrameSpec(x = 300.0, y = 40.0), stack = ContainerPayload(children = listOf(word), padding = PaddingSpec(-20.0)))
        assertEquals(350.0 to 50.0, slideOrigin(listOf(box), "word"), "particles aim at the drawn word")
    }
}
