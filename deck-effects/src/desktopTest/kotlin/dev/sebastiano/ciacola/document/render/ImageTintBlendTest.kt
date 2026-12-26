package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlinx.serialization.json.JsonPrimitive

/** Two tints of one image blend along a Change animation and a Magic Move. */
class ImageTintBlendTest {

    private val red = "#FF0000"
    private val blue = "#0000FF"

    private fun photo(tint: String?) =
        NodeSpec(id = "photo", frame = FrameSpec(100.0, 60.0, 100.0, 100.0), image = ImagePayload("white.png", tint = tint))

    private fun slide(id: String, node: NodeSpec, beats: Int = 1) = SlideSpec(
        id = id,
        background = Fill.Solid("#000000"),
        transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear),
        beats = List(beats) { BeatSpec() },
        nodes = listOf(node),
    )

    private fun changeDeck(from: String?, to: String): DeckDocument {
        val set = JsonMergePatch.nestedPatch(listOf("image", "tint"), JsonPrimitive(to))
        val change = Build.Change(beat = 1, durationMs = 1000, curve = Curve.Linear, set = set)
        return deck(slide("a", photo(from).copy(builds = listOf(change)), beats = 2))
    }

    private fun deck(vararg slides: SlideSpec) = DeckDocument(id = "tint-blend", stage = compactStage(400, 240), slides = slides.toList())

    /** Shows [deck] with a white image as `white.png`. */
    private fun withStage(deck: DeckDocument, block: (DocumentStageHarness) -> Unit) {
        val root = Files.createTempDirectory("tint-blend").toFile()
        try {
            val white = BufferedImage(100, 100, BufferedImage.TYPE_INT_ARGB)
            val g = white.createGraphics()
            g.color = java.awt.Color.WHITE
            g.fillRect(0, 0, 100, 100)
            g.dispose()
            ImageIO.write(white, "png", File(root, "tint-blend.assets").apply { mkdirs() }.resolve("white.png"))
            val config = DocumentRenderConfig(baseDensity = 1f, assetsRootDir = root.absolutePath, fontsDir = bundledFontsDirPath())
            DocumentStageHarness(deck, initialConfig = config).use(block)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun DocumentStageHarness.assertCentre(segmentFrom: Int, t: Float, expected: Color) {
        val (r, g, b) = listOf(expected.red, expected.green, expected.blue).map { (it * 255f).roundToInt() }
        assertColorNear(seekSegment(segmentFrom, t).pixelColor(150, 110), r, g, b, tolerance = 8, label = "at $t")
    }

    @Test
    fun `two tints blend along a change`() = withStage(changeDeck(red, blue)) { h ->
        for (t in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) h.assertCentre(h.valueStateIndex(0, 0), t, lerp(Color.Red, Color.Blue, t))
    }

    @Test
    fun `two tints blend along a magic move`() = withStage(deck(slide("a", photo(red)), slide("b", photo(blue)))) { h ->
        for (t in listOf(0.25f, 0.5f, 0.75f)) h.assertCentre(h.crossFromStateIndex(0), t, lerp(Color.Red, Color.Blue, t))
    }

    @Test
    fun `a tint that only one side has switches in the middle`() = withStage(changeDeck(null, blue)) { h ->
        h.assertCentre(h.valueStateIndex(0, 0), 0.25f, Color.White)
        h.assertCentre(h.valueStateIndex(0, 0), 0.75f, Color.Blue)
    }
}
