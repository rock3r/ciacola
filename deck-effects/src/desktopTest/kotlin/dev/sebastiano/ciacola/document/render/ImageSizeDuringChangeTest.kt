package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** An image with a free width or height keeps the size it has at rest while a change plays on it. */
class ImageSizeDuringChangeTest {
    private val assetsDir: File = Files.createTempDirectory("image-size-change").toFile().also { dir ->
        val assets = File(dir, "$DECK.assets").apply { mkdirs() }
        for ((name, width, height) in listOf(Triple("small.png", 40, 30), Triple("large.png", 400, 300))) {
            val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
            val g = image.createGraphics()
            g.color = Color.GREEN
            g.fillRect(0, 0, width, height)
            g.dispose()
            ImageIO.write(image, "png", File(assets, name))
        }
    }

    @AfterTest
    fun cleanUp() {
        assetsDir.deleteRecursively()
    }

    private val fade = Build.Change(beat = 1, durationMs = 1000, curve = Curve.Linear, set = buildJsonObject { put("opacity", 0.6) })

    private fun image(src: String, fit: String?, frame: FrameSpec? = null, weight: Double? = null) =
        NodeSpec(id = "photo", frame = frame, weight = weight, image = ImagePayload(src, fit = fit), builds = listOf(fade))

    /** Left, top, right and bottom of the green area. */
    private fun RenderedFrame.greenBounds(): List<Int> {
        val points = (0 until height).flatMap { y -> (0 until width).filter { x -> pixelRgba(x, y)[1] > 60 }.map { x -> x to y } }
        assertTrue(points.isNotEmpty(), "the image shows")
        return listOf(points.minOf { it.first }, points.minOf { it.second }, points.maxOf { it.first } + 1, points.maxOf { it.second } + 1)
    }

    /** Checks that [node] has the same bounds at rest and halfway through the change, and has [size] if given. */
    private fun assertKeepsSize(node: NodeSpec, label: String, size: Pair<Int, Int>? = null) {
        val slide = SlideSpec(id = "s", background = Fill.Solid("#000000"), beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node))
        val deck = DeckDocument(id = DECK, stage = compactStage(400, 240), slides = listOf(slide))
        val config = DocumentRenderConfig(baseDensity = 1f, assetsRootDir = assetsDir.absolutePath, fontsDir = bundledFontsDirPath())
        DocumentStageHarness(deck, initialConfig = config).use { h ->
            val rest = h.renderCurrent().greenBounds()
            if (size != null) {
                val actual = rest[2] - rest[0] to rest[3] - rest[1]
                assertTrue(abs(actual.first - size.first) <= 1 && abs(actual.second - size.second) <= 1, "$label: $actual at rest, not $size")
            }
            val middle = h.seekSegment(h.valueStateIndex(0, 0), 0.5f).greenBounds()
            assertTrue(rest.zip(middle).all { (a, b) -> abs(a - b) <= 1 }, "$label: $rest at rest, $middle during the change")
        }
    }

    private val wide = FrameSpec(100.0, 40.0, w = 80.0)
    private val high = FrameSpec(100.0, 40.0, h = 60.0)

    @Test
    fun `a small image with only a width keeps its height with fitWidth`() =
        assertKeepsSize(image("small.png", "fitWidth", wide), "fitWidth", size = 80 to 60)

    @Test
    fun `a small image with only a width keeps its height with cover`() =
        assertKeepsSize(image("small.png", "cover", wide), "cover", size = 80 to 60)

    @Test
    fun `a small image with only a height keeps its width with fitHeight`() =
        assertKeepsSize(image("small.png", "fitHeight", high), "fitHeight", size = 80 to 60)

    @Test
    fun `a small image with only a height keeps its width with cover`() =
        assertKeepsSize(image("small.png", "cover", high), "cover", size = 80 to 60)

    @Test
    fun `an image that takes the width of a row keeps its height`() {
        val row = NodeSpec(
            id = "row",
            frame = FrameSpec(100.0, 20.0, 200.0, 200.0),
            row = ContainerPayload(children = listOf(image("small.png", "fitWidth", weight = 1.0))),
        )
        assertKeepsSize(row, "row", size = 200 to 150)
    }

    @Test
    fun `an image that takes the height of a column keeps its width`() {
        val column = NodeSpec(
            id = "column",
            frame = FrameSpec(50.0, 20.0, 300.0, 150.0),
            column = ContainerPayload(children = listOf(image("small.png", "fitHeight", weight = 1.0))),
        )
        assertKeepsSize(column, "column", size = 200 to 150)
    }

    // The tests below pass without the fix too: these sizes were right.

    @Test
    fun `the other fits keep their size`() {
        for (fit in listOf(null, "contain", "fill", "none")) {
            assertKeepsSize(image("small.png", fit, wide), "$fit with a width")
            assertKeepsSize(image("small.png", fit, high), "$fit with a height")
        }
    }

    @Test
    fun `an image larger than its frame keeps its size with every fit`() {
        for (fit in listOf(null, "contain", "cover", "fill", "fitWidth", "fitHeight", "none")) {
            assertKeepsSize(image("large.png", fit, wide), "$fit with a width")
        }
    }

    private companion object {
        const val DECK = "image-size-change"
    }
}
