package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test

/** An image keeps the fit of the slide it leaves for the first half of a Magic Move. */
class ImageFitMagicMoveTest {

    private fun slide(id: String, fit: String?) = SlideSpec(
        id = id,
        background = Fill.Solid("#000000"),
        transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear),
        nodes = listOf(NodeSpec(id = "photo", frame = FrameSpec(100.0, 60.0, 100.0, 100.0), image = ImagePayload("wide.png", fit = fit))),
    )

    @Test
    fun `an image without a fit does not take the next slide's fit when a Magic Move starts`() {
        val root = Files.createTempDirectory("image-fit-move").toFile()
        try {
            // Twice as wide as it is high: contain leaves black bands above and below it, cover does not.
            val image = BufferedImage(200, 100, BufferedImage.TYPE_INT_ARGB)
            val g = image.createGraphics()
            g.color = Color.GREEN
            g.fillRect(0, 0, 200, 100)
            g.dispose()
            ImageIO.write(image, "png", File(root, "image-fit-move.assets").apply { mkdirs() }.resolve("wide.png"))

            val config = DocumentRenderConfig(baseDensity = 1f, assetsRootDir = root.absolutePath, fontsDir = bundledFontsDirPath())
            for (fit in listOf("contain", null)) {
                val deck = DeckDocument(
                    id = "image-fit-move",
                    stage = compactStage(400, 240),
                    slides = listOf(slide("a", fit), slide("b", "cover")),
                )
                DocumentStageHarness(deck, initialConfig = config).use { h ->
                    val cross = h.crossFromStateIndex(0)
                    val early = h.seekSegment(cross, 0.25f)
                    assertColorNear(early.pixelColor(150, 110), 0, 255, 0, tolerance = 12, label = "fit $fit: the image")
                    assertColorNear(early.pixelColor(150, 70), 0, 0, 0, tolerance = 12, label = "fit $fit: the band above it")
                    val late = h.seekSegment(cross, 0.75f)
                    assertColorNear(late.pixelColor(150, 70), 0, 255, 0, tolerance = 12, label = "fit $fit: covered in the second half")
                }
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
