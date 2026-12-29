package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** Code draws the image fill of its card, at rest and while it moves, as text and containers do. */
class CodeImageSurfaceTest {
    private val root: File = Files.createTempDirectory("code-image-surface").toFile()
    private val black = Fill.Solid("#000000")

    @AfterTest
    fun cleanUp() {
        root.deleteRecursively()
    }

    /** A card at x 100..300, y 60..180, with one line of code at its top. */
    private fun code(value: String, cornerRadius: Double = 0.0, builds: List<Build> = emptyList()) = NodeSpec(
        id = "code",
        frame = FrameSpec(100.0, 60.0, 200.0, 120.0),
        code = CodePayload(
            value = value,
            language = "kotlin",
            fit = "fillWidth",
            surface = SurfaceSpec(
                fill = Fill.Image(ImageFillSpec("green.png", fit = "fill")),
                cornerRadius = cornerRadius,
                padding = PaddingSpec(16.0),
            ),
        ),
        builds = builds,
    )

    private fun <T> open(slides: List<SlideSpec>, block: (DocumentStageHarness) -> T): T {
        val green = BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until 20) for (x in 0 until 20) green.setRGB(x, y, 0x00A000)
        ImageIO.write(green, "png", File(root, "code-card.assets/green.png").also { it.parentFile.mkdirs() })
        val deck = DeckDocument(id = "code-card", stage = compactStage(400, 240), slides = slides)
        val config = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath(), assetsRootDir = root.absolutePath)
        return DocumentStageHarness(deck, initialConfig = config).use(block)
    }

    /** What the card shows below its code. */
    private fun RenderedFrame.card(): String {
        val (r, g, b) = pixelRgba(200, 168)
        return if (g > 120 && r < 60 && b < 60) "image" else "rgb($r, $g, $b)"
    }

    @Test
    fun `a code card shows its image at rest and during a change`() {
        val set = Json.parseToJsonElement("""{ "code": { "value": "val answer = 43" } }""").jsonObject
        val change = Build.Change(beat = 1, durationMs = 1000, curve = Curve.Linear, set = set)
        val slide = SlideSpec(
            id = "a",
            background = black,
            beats = listOf(BeatSpec(), BeatSpec()),
            nodes = listOf(code("val answer = 42", builds = listOf(change))),
        )
        val shown = open(listOf(slide)) { h ->
            listOf(h.settle(6), h.seekSegment(h.valueStateIndex(0, 0), 0.5f), h.jumpAndSettle(Storyboard.Index(0, 1), 8)).map { it.card() }
        }
        assertEquals(listOf("image", "image", "image"), shown, "before, during and after the change")
    }

    @Test
    fun `a code card keeps its image during a Magic Move`() {
        val transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear)
        // With the same card on both slides, and with a card that changes on the way.
        val shown = listOf(0.0, 12.0).associateWith { cornerRadius ->
            val slides = listOf(
                SlideSpec(id = "a", background = black, transition = transition, nodes = listOf(code("val answer = 42"))),
                SlideSpec(id = "b", background = black, nodes = listOf(code("val answer = 43", cornerRadius))),
            )
            open(slides) { h -> h.settle(6); h.seekSegment(h.crossFromStateIndex(0), 0.5f).card() }
        }
        assertEquals(mapOf(0.0 to "image", 12.0 to "image"), shown, "by the corner radius of the second card")
    }
}
