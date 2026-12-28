package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.graphics.toPixelMap
import dev.sebastiano.ciacola.animation.loadImage
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo

/** A picture with a wide color profile, such as a macOS screenshot, shows the colors it was saved with. */
class ImageColorProfileTest {

    /** A PNG that holds sRGB red as Display P3 numbers, about (234, 51, 35), with the profile that says so. */
    private fun displayP3Red(): ByteArray {
        val pixel = listOf(234, 51, 35, 255).map { it.toByte() }
        val pixels = ByteArray(100 * 100 * 4) { pixel[it % 4] }
        val info = ImageInfo(100, 100, ColorType.RGBA_8888, ColorAlphaType.OPAQUE, ColorSpace.displayP3)
        return Image.makeRaster(info, pixels, 100 * 4).use { image ->
            assertNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { it.bytes }
        }
    }

    private fun slide(id: String, x: Double, builds: List<Build> = emptyList(), background: Fill = Fill.Solid("#000000")) = SlideSpec(
        id = id,
        background = background,
        transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear),
        beats = List(if (builds.isEmpty()) 1 else 2) { BeatSpec() },
        nodes = listOf(
            NodeSpec(id = "shot", frame = FrameSpec(x, 60.0, 100.0, 100.0), image = ImagePayload("shot.png"), builds = builds),
        ),
    )

    private fun withStage(vararg slides: SlideSpec, block: (DocumentStageHarness) -> Unit) {
        val root = Files.createTempDirectory("image-profile").toFile()
        try {
            File(root, "image-profile.assets").apply { mkdirs() }.resolve("shot.png").writeBytes(displayP3Red())
            val deck = DeckDocument(id = "image-profile", stage = compactStage(400, 240), slides = slides.toList())
            val config = DocumentRenderConfig(baseDensity = 1f, assetsRootDir = root.absolutePath, fontsDir = bundledFontsDirPath())
            DocumentStageHarness(deck, initialConfig = config).use(block)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun RenderedFrame.assertRed(x: Int, y: Int, label: String) =
        assertColorNear(pixelColor(x, y), 255, 0, 0, tolerance = 8, label = label)

    @Test
    fun `a Display P3 picture keeps its colors at rest and in a change`() {
        val fit = Build.Change(
            beat = 1,
            durationMs = 1000,
            curve = Curve.Linear,
            set = JsonMergePatch.nestedPatch(listOf("image", "fit"), JsonPrimitive("cover")),
        )
        withStage(slide("a", x = 100.0, builds = listOf(fit))) { h ->
            h.renderCurrent().assertRed(150, 110, "at rest")
            for (t in listOf(0.25f, 0.75f)) h.seekSegment(h.valueStateIndex(0, 0), t).assertRed(150, 110, "change at $t")
        }
    }

    @Test
    fun `a Display P3 picture keeps its colors in a magic move`() = withStage(slide("a", x = 100.0), slide("b", x = 140.0)) { h ->
        for (t in listOf(0.25f, 0.75f)) h.seekSegment(h.crossFromStateIndex(0), t).assertRed(170, 110, "magic move at $t")
    }

    @Test
    fun `a Display P3 picture keeps its colors as a slide background`() =
        withStage(slide("a", x = 100.0, background = Fill.Image(ImageFillSpec("shot.png", fit = "cover")))) { h ->
            h.renderCurrent().assertRed(300, 110, "background")
        }

    @Test
    fun `a decoded still is converted to sRGB`() {
        val pixels = runBlocking { loadImage(displayP3Red()) }.firstFrame.toPixelMap()
        assertColorNear(pixels[50, 50], 255, 0, 0, tolerance = 8, label = "still")
    }
}
