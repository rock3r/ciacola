package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** A dashed outline around an image keeps its width while a step changes the card. */
class DashedImageSurfaceTest {
    private val root: File = Files.createTempDirectory("dashed-image-surface").toFile()

    private val surface = SurfaceSpec(
        fill = Fill.Image(ImageFillSpec("green.png", fit = "fill")),
        stroke = StrokeSpec(color = "#FFFFFF", width = 20.0, dash = listOf(40.0, 20.0), cap = "butt"),
    )

    /** The card is at x 100..300, y 60..180. The 20 px dashes are centred on its edge. */
    private val frame = FrameSpec(100.0, 60.0, 200.0, 120.0)

    @AfterTest
    fun cleanUp() {
        root.deleteRecursively()
    }

    /** The slide at rest, in the middle of a step that turns the white dashes yellow, and at rest after it. */
    private fun render(card: NodeSpec, payload: String): List<RenderedFrame> {
        val green = BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until 20) for (x in 0 until 20) green.setRGB(x, y, 0x00A000)
        ImageIO.write(green, "png", File(root, "dashed.assets/green.png").also { it.parentFile.mkdirs() })

        val set = """{ "$payload": { "surface": { "stroke": { "color": "#FFFF00" } } } }"""
        val build = Build.Change(beat = 1, durationMs = 1000, curve = Curve.Linear, set = Json.parseToJsonElement(set).jsonObject)
        val slide = SlideSpec(
            id = "a",
            background = Fill.Solid("#000000"),
            beats = listOf(BeatSpec(), BeatSpec()),
            nodes = listOf(card.copy(builds = listOf(build))),
        )
        val config = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath(), assetsRootDir = root.absolutePath)
        return DocumentStageHarness(
            DeckDocument(id = "dashed", stage = compactStage(400, 240), slides = listOf(slide)),
            initialConfig = config,
        ).use { h ->
            listOf(h.settle(6), h.seekSegment(h.valueStateIndex(0, 0), 0.5f), h.jumpAndSettle(Storyboard.Index(0, 1), 8))
        }
    }

    /** Pixels of the white or yellow dashes in [columns] and [rows]. */
    private fun RenderedFrame.dashPixels(columns: IntRange, rows: IntRange): Int =
        rows.sumOf { y -> columns.count { x -> pixelRgba(x, y).let { it[0] > 180 && it[1] > 180 } } }

    private fun assertSameOutline(frames: List<RenderedFrame>) {
        val outside = frames.map { it.dashPixels(110 until 290, 52 until 58) }
        assertTrue(outside[0] > 300, "the dashes draw outside the card, but only $outside pixels are lit")
        assertEquals(listOf(outside[0], outside[0], outside[0]), outside, "the outer half of the dashes")
        val inside = frames.map { it.dashPixels(102 until 298, 62 until 178) }
        assertEquals(listOf(0, 0, 0), inside, "the image covers the inner half of the dashes")
        for (frame in frames) assertTrue(frame.pixelRgba(200, 150).let { it[1] > 120 && it[0] < 60 }, "the image draws")
    }

    @Test
    fun `the dashed outline of a stack with an image keeps its width during a change`() {
        assertSameOutline(render(NodeSpec(id = "card", frame = frame, stack = ContainerPayload(surface = surface)), "stack"))
    }

    @Test
    fun `the dashed outline of a text with an image keeps its width during a change`() {
        val text = TextPayload(value = RichTextValue.Plain("Hi"), size = 24.0, color = "#000000", surface = surface)
        assertSameOutline(render(NodeSpec(id = "card", frame = frame, text = text), "text"))
    }
}
