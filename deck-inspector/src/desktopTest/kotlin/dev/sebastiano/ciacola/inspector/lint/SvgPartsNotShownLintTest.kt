package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Data
import org.jetbrains.skia.Surface
import org.jetbrains.skia.svg.SVGDOM

/** A slide shows an SVG file without its text and its images, so the check says so. */
class SvgPartsNotShownLintTest {
    private val assets: Path = Files.createTempDirectory("svg-parts")

    @AfterTest
    fun cleanUp() {
        assets.toFile().deleteRecursively()
    }

    private val text = """<text x="5" y="60" font-size="40" font-family="sans-serif">Hello</text>"""

    private val image: String
        get() {
            val png = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", it) }
            return """<image width="80" height="80" href="data:image/png;base64,${Base64.getEncoder().encodeToString(png.toByteArray())}"/>"""
        }

    private fun svg(content: String, before: String = "") =
        "$before<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"100\" height=\"100\">$content</svg>"

    private fun parts(svg: String) = svgPartsNotShown(svg.toByteArray())

    private fun isDrawn(content: String): Boolean = Surface.makeRasterN32Premul(100, 100).use { surface ->
        SVGDOM(Data.makeFromBytes(svg(content).toByteArray())).use { it.render(surface.canvas) }
        surface.makeImageSnapshot().use { shown ->
            val pixels = org.jetbrains.skia.Bitmap.makeFromImage(shown)
            (0 until 100).any { x -> (0 until 100).any { y -> pixels.getColor(x, y) != 0 } }
        }
    }

    /** When this fails, the library draws them now: remove the finding. */
    @Test
    fun `the library draws shapes but no text and no images`() {
        assertEquals(true, isDrawn("""<rect width="50" height="50"/>"""))
        assertEquals(false, isDrawn(text))
        assertEquals(false, isDrawn(image))
    }

    @Test
    fun `text and images are found wherever they are in the file`() {
        assertEquals(SvgPartsNotShown(text = true, images = false), parts(svg("<g><text><tspan>Hello</tspan></text></g>")))
        assertEquals(SvgPartsNotShown(text = false, images = true), parts(svg(image)))
        assertEquals(SvgPartsNotShown(text = true, images = true), parts(svg(text + image)))
        val html = """<foreignObject width="9" height="9"><div xmlns="http://www.w3.org/1999/xhtml">Label</div></foreignObject>"""
        assertEquals(SvgPartsNotShown(text = true, images = false), parts(svg(html)))
        val docType = """<?xml version="1.0"?><!DOCTYPE svg PUBLIC "-//W3C//DTD SVG 1.1//EN" "http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd">"""
        assertEquals(SvgPartsNotShown(text = true, images = false), parts(svg(text, before = docType)))
    }

    @Test
    fun `a file whose words are not for the slide is fine`() {
        assertNull(parts(svg("<title>Logo</title><desc>Our logo</desc><style>.a { fill: red }</style><rect width=\"9\" height=\"9\"/>")))
        assertNull(parts(svg("<text> \n </text>")))
        assertNull(parts("not an svg"))
    }

    @Test
    fun `the check names the file wherever the slide shows it`() {
        Files.writeString(assets.resolve("chart.svg"), svg(text))
        Files.writeString(assets.resolve("plain.svg"), svg("""<rect width="9" height="9"/>"""))
        fun node(id: String, src: String) = NodeSpec(id = id, frame = FrameSpec(0.0, 0.0, 100.0, 100.0), image = ImagePayload(src))
        val slide = SlideSpec(
            id = "s",
            nodes = listOf(node("chart", "chart.svg"), node("plain", "plain.svg")),
            background = Fill.Image(ImageFillSpec("chart.svg")),
        )
        val issues = DocumentDeckLintEngine().use { engine ->
            runBlocking { engine.lintFullDeck(document = DeckDocument(id = "d", slides = listOf(slide)), assetsDir = assets) }.issues
        }.filter { it.code == SVG_PARTS_NOT_SHOWN }

        assertEquals(setOf(null, "chart"), issues.map { it.nodeId }.toSet())
        assertEquals(setOf(LintSeverity.Warning), issues.map { it.severity }.toSet())
        assertEquals(
            "The file 'chart.svg' has text inside, and slides cannot show text in an SVG file. " +
                "Convert the text to paths in the app that made the file, or save the picture as PNG.",
            issues.first().detail,
        )
    }
}
