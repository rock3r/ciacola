package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.HeadStyle
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.LineHeads
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Colours, fills, heads and strokes that shapes, connectors and charts draw with on a slide. */
class ElementDrawingRenderTest {

    /** A 400 × 240 black slide. The theme's accent is red; the slide's palette makes it green and the ink blue. */
    private fun doc(vararg nodes: NodeSpec, beats: Int = 1, palette: String? = null) = DeckDocument(
        id = "element-drawing",
        stage = compactStage(400, 240),
        themes = mapOf("t" to DeckThemeSpec(colors = mapOf("background" to "#000000", "foreground" to "#000000", "accent" to "#FF0000"))),
        defaultTheme = "t",
        palettes = mapOf("p" to SlidePaletteSpec(canvas = "#000000", ink = "#0000FF", accent = "#00FF00")),
        slides = listOf(
            SlideSpec(
                id = "a",
                palette = palette,
                background = Fill.Solid("#000000"),
                beats = List(beats) { BeatSpec() },
                nodes = nodes.toList(),
            ),
        ),
    )

    private fun RenderedFrame.nameAt(x: Int, y: Int): String {
        val (r, g, b) = pixelRgba(x, y)
        return when {
            r > 180 && g < 80 && b < 80 -> "red"
            g > 180 && r < 80 && b < 80 -> "green"
            b > 180 && r < 80 && g < 80 -> "blue"
            r < 20 && g < 20 && b < 20 -> "black"
            else -> "$r,$g,$b"
        }
    }

    @Test
    fun `a connector without a stroke draws with the accent of the slide palette`() {
        fun box(id: String, x: Double) = NodeSpec(
            id = id,
            frame = FrameSpec(x, 90.0, 80.0, 60.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
        )
        val nodes = arrayOf(box("from", 20.0), box("to", 300.0), NodeSpec(id = "link", connector = ConnectorPayload(from = "from", to = "to")))
        // The line runs from the right edge of one box to the left edge of the other, at y 120.
        assertEquals("green", DocumentStageHarness(doc(*nodes, palette = "p")).use { it.settle(4).nameAt(200, 120) })
        assertEquals("red", DocumentStageHarness(doc(*nodes)).use { it.settle(4).nameAt(200, 120) }, "without a palette")
    }

    @Test
    fun `a shape keeps the theme colour when the slide palette names no colour for it`() {
        val shape = NodeSpec(
            id = "shape",
            frame = FrameSpec(100.0, 60.0, 200.0, 120.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent")),
        )
        for (value in listOf("acent", "accent")) {
            val deck = doc(shape, palette = "p").copy(palettes = mapOf("p" to SlidePaletteSpec(accent = value)))
            assertEquals("red", DocumentStageHarness(deck).use { it.settle(4).nameAt(200, 120) }, "accent = $value")
        }
    }

    @Test
    fun `a palette that swaps canvas and ink gives the same colours to the slide and to its text`() {
        val theme = DeckThemeSpec(colors = mapOf("background" to "#000000", "foreground" to "#0000FF"))
        val slide = SlideSpec(id = "a", palette = "p")
        val deck = DeckDocument(
            id = "swap",
            themes = mapOf("t" to theme),
            defaultTheme = "t",
            palettes = mapOf("p" to SlidePaletteSpec(canvas = "ink", ink = "canvas")),
            slides = listOf(slide),
        )
        val resolver = DocumentColorResolver(theme, resolveDeckTheme(deck), deck.palettes["p"])
        val black = androidx.compose.ui.graphics.Color.Black
        val blue = androidx.compose.ui.graphics.Color.Blue
        assertEquals(blue, resolveEffectiveSolidBackground(slide, resolver))
        val palette = resolveSlidePalette(slide, deck, resolver)
        assertEquals(blue, palette?.canvas)
        assertEquals(black, palette?.ink, "text without a colour of its own stays readable on the slide")
    }

    @Test
    fun `chart labels and default series colours follow the slide palette`() {
        val chart = NodeSpec(
            id = "chart",
            frame = FrameSpec(0.0, 0.0, 400.0, 240.0),
            chart = ChartPayload(ChartType.Bar, listOf("WWW", "MMM"), listOf(ChartSeries("s", listOf(10.0, 20.0)))),
        )
        val frame = DocumentStageHarness(doc(chart, palette = "p")).use { it.settle(4) }
        var accent = 0
        var ink = 0
        for (y in 0 until frame.height) for (x in 0 until frame.width) {
            val (r, g, b) = frame.pixelRgba(x, y)
            if (g > 160 && r < 80 && b < 80) accent++
            if (b > 80 && r < 40 && g < 40) ink++
        }
        assertTrue(accent > 500, "the bars use the palette's accent: $accent pixels")
        assertTrue(ink > 20, "the labels use the palette's ink: $ink pixels")
    }

    /** A 100 × 100 square at (100, 60), filled with [image] from the deck's assets in [root]. */
    private fun renderImageFill(root: File, image: ImageFillSpec): RenderedFrame {
        val shape = NodeSpec(
            id = "shape",
            frame = FrameSpec(100.0, 60.0, 100.0, 100.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Image(image)),
        )
        val config = DocumentRenderConfig(baseDensity = 1f, assetsRootDir = root.absolutePath, fontsDir = bundledFontsDirPath())
        return DocumentStageHarness(doc(shape), initialConfig = config).use { it.settle(6) }
    }

    @Test
    fun `an SVG image fills a shape`() {
        val root = Files.createTempDirectory("shape-svg-fill").toFile()
        try {
            File(root, "element-drawing.assets").apply { mkdirs() }.resolve("green.svg").writeText(
                """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 48"><rect width="64" height="48" fill="#00FF00"/></svg>""",
            )
            val frame = renderImageFill(root, ImageFillSpec("green.svg"))
            assertEquals(listOf("green", "green", "black"), listOf(105, 194, 206).map { frame.nameAt(it, 110) })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `a tint colours an SVG image like a raster image`() {
        val root = Files.createTempDirectory("svg-tint").toFile()
        try {
            val assets = File(root, "element-drawing.assets").apply { mkdirs() }
            assets.resolve("green.svg").writeText(
                """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><rect width="64" height="64" fill="#00FF00"/></svg>""",
            )
            val green = BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB)
            for (y in 0 until 64) for (x in 0 until 64) green.setRGB(x, y, Color.GREEN.rgb)
            ImageIO.write(green, "png", assets.resolve("green.png"))
            for (src in listOf("green.png", "green.svg")) {
                val frame = renderImageFill(root, ImageFillSpec(src, tint = "#0000FF"))
                assertEquals("blue", frame.nameAt(150, 110), src)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `an SVG whose size is not its view box size fills its frame once`() {
        val root = Files.createTempDirectory("svg-size").toFile()
        try {
            val assets = File(root, "element-drawing.assets").apply { mkdirs() }
            for (size in listOf("12", "24", "48")) {
                // The left half is green and the right half is blue, in a view box of 24 units.
                assets.resolve("halves$size.svg").writeText(
                    """<svg xmlns="http://www.w3.org/2000/svg" width="$size" height="$size" viewBox="0 0 24 24">""" +
                        """<rect width="12" height="24" fill="#00FF00"/><rect x="12" width="12" height="24" fill="#0000FF"/></svg>""",
                )
                val frame = renderImageFill(root, ImageFillSpec("halves$size.svg"))
                assertEquals(
                    listOf("green", "green", "blue", "blue", "black"),
                    listOf(105, 144, 156, 194, 206).map { frame.nameAt(it, 150) },
                    "a width of $size",
                )
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `an SVG keeps the size and shape its file declares`() {
        val root = Files.createTempDirectory("svg-declared-size").toFile()
        try {
            val assets = File(root, "element-drawing.assets").apply { mkdirs() }
            fun svg(name: String, attributes: String) = assets.resolve(name).writeText(
                """<svg xmlns="http://www.w3.org/2000/svg" $attributes viewBox="0 0 24 24">""" +
                    """<rect width="24" height="24" fill="#00FF00"/></svg>""",
            )
            svg("icon.svg", """width="80" height="80px"""")
            svg("wide.svg", """width="80" height="40" preserveAspectRatio="none"""")

            // 80 units wide in the middle of the square, from 110 to 190.
            val original = renderImageFill(root, ImageFillSpec("icon.svg", fit = "none"))
            assertEquals(
                listOf("black", "green", "green", "black"),
                listOf(105, 115, 185, 195).map { original.nameAt(it, 110) },
                "original size",
            )
            // Twice as wide as it is high: the full width, from 85 to 135.
            val contain = renderImageFill(root, ImageFillSpec("wide.svg", fit = "contain"))
            assertEquals(listOf("black", "green", "black"), listOf(70, 110, 150).map { contain.nameAt(105, it) }, "contain")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `an image fill on a shape follows its fit`() {
        val root = Files.createTempDirectory("shape-image-fit").toFile()
        try {
            // 200 × 100: a red quarter, a green half and a blue quarter.
            val image = BufferedImage(200, 100, BufferedImage.TYPE_INT_ARGB)
            val g = image.createGraphics()
            g.color = Color.RED
            g.fillRect(0, 0, 50, 100)
            g.color = Color.GREEN
            g.fillRect(50, 0, 100, 100)
            g.color = Color.BLUE
            g.fillRect(150, 0, 50, 100)
            g.dispose()
            ImageIO.write(image, "png", File(root, "element-drawing.assets").apply { mkdirs() }.resolve("bands.png"))

            fun render(fit: String?) = renderImageFill(root, ImageFillSpec("bands.png", fit = fit))

            val cover = render("cover")
            assertEquals(listOf("green", "green"), listOf(cover.nameAt(105, 110), cover.nameAt(194, 110)), "cover crops the sides")
            val contain = render("contain")
            assertEquals(listOf("black", "green", "black"), listOf(70, 110, 150).map { contain.nameAt(150, it) }, "contain leaves bands")
            assertEquals("red", contain.nameAt(105, 110), "contain keeps the whole image")
            for (fit in listOf("fill", null)) {
                val stretched = render(fit)
                assertEquals(listOf("red", "green", "blue"), listOf(105, 150, 194).map { stretched.nameAt(it, 65) }, "fit $fit stretches")
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `a closed shape does not draw the line heads it keeps`() {
        for (geometry in listOf(ShapeGeometry.Rect, ShapeGeometry.Ellipse)) {
            fun render(heads: LineHeads?) = DocumentStageHarness(
                doc(
                    NodeSpec(
                        id = "shape",
                        frame = FrameSpec(100.0, 60.0, 200.0, 120.0),
                        shape = ShapePayload(geometry = geometry, stroke = StrokeSpec(color = "#FFFFFF", width = 4.0), heads = heads),
                    ),
                ),
            ).use { it.settle(4) }
            assertFramesEqual(render(null), render(LineHeads(HeadStyle.None, HeadStyle.Filled)), "$geometry with a kept end head")
        }
    }

    @Test
    fun `a stroke that a change build widens is not cut on a translucent shape`() {
        val shape = NodeSpec(
            id = "shape",
            frame = FrameSpec(100.0, 60.0, 200.0, 120.0),
            opacity = 0.5,
            shape = ShapePayload(geometry = ShapeGeometry.Rect, stroke = StrokeSpec(color = "#FFFFFF", width = 4.0)),
            builds = listOf(
                Build.Change(
                    beat = 1,
                    durationMs = 1000,
                    curve = Curve.Linear,
                    set = buildJsonObject { putJsonObject("shape") { putJsonObject("stroke") { put("width", 40) } } },
                ),
            ),
        )
        DocumentStageHarness(doc(shape, beats = 2)).use { h ->
            // At 90% the stroke is about 36 px wide, so it reaches about 18 px past the left edge at x 100.
            val frame = h.seekSegment(h.valueStateIndex(0, 0), 0.9f)
            assertTrue(frame.pixelRgba(97, 120)[0] > 60, "the stroke draws just outside the frame")
            assertTrue(frame.pixelRgba(88, 120)[0] > 60, "the stroke draws 12 px outside the frame while it widens")
        }
    }

    @Test
    fun `every spelling of a colour name draws the same colour`() {
        fun colorOf(spelling: String, palette: String?): String {
            val box = NodeSpec(
                id = "box",
                frame = FrameSpec(100.0, 60.0, 200.0, 120.0),
                shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(spelling)),
            )
            return DocumentStageHarness(doc(box, palette = palette)).use { it.settle(4).nameAt(200, 120) }
        }
        for (spelling in listOf("accent", "@accent", "@palette.accent", "palette.accent")) {
            assertEquals("green", colorOf(spelling, palette = "p"), "$spelling with a slide palette")
            assertEquals("red", colorOf(spelling, palette = null), "$spelling without one")
        }
    }
}
