package dev.bnorm.storyboard.easel.export

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.SceneFormat
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.text.Text
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.io.path.createFile
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject

@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class StoryboardImageExporterTest {

    private val size = IntSize(480, 270)

    /** Two opaque slides, so the PDF page image and the exported image compare without alpha. */
    private val deck = Storyboard.build(title = "ImageDeck", format = SceneFormat(size, Density(1f))) {
        scene(frames = listOf(0, 1)) {
            Box(Modifier.fillMaxSize().background(Color(0xFF203040)).padding(24.dp)) {
                Text("Scene zero", fontSize = 32.sp, color = Color.White)
            }
        }
        scene(frames = listOf(0, 1, 2)) {
            Box(Modifier.fillMaxSize().background(Color(0xFFF4E8D0)).padding(24.dp)) {
                Text("Scene one", fontSize = 32.sp, color = Color(0xFF802020))
            }
        }
    }

    @Test
    fun pngHasTheStageSizeAndTheSamePixelsAsThePdfExportForTheSameState() = runTest {
        val dir = Files.createTempDirectory("image-export-png")
        try {
            val frame = Storyboard.Index(1, 2)
            val png = dir.resolve("slide.png")
            val exporter = StoryboardImageExporter()
            exporter.exportAsImage(deck, frame, png)
            assertNull(exporter.status, "A successful export leaves no status")
            assertFalse(exporter.isExporting)

            val image = assertNotNull(ImageIO.read(png.toFile()), "The PNG decodes")
            assertEquals(size.width, image.width)
            assertEquals(size.height, image.height)

            val pdf = dir.resolve("deck.pdf")
            StoryboardPdfExporter().exportAsPdf(deck, pdf)
            val pageImage = pdfPageImage(pdf, deck.indices.indexOf(frame))
            assertSamePixels(pageImage, image)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun jpegIsOpaqueAndFlattensTransparentPixelsOntoBlack() = runTest {
        val transparent = Storyboard.build(title = "Transparent", format = SceneFormat(size, Density(1f))) {
            scene(frames = listOf(0)) {
                Box(Modifier.padding(100.dp).size(40.dp).background(Color.White))
            }
        }
        val dir = Files.createTempDirectory("image-export-jpeg")
        try {
            val jpeg = dir.resolve("slide.JPEG")
            StoryboardImageExporter().exportAsImage(transparent, Storyboard.Index(0, 0), jpeg)
            val image = assertNotNull(ImageIO.read(jpeg.toFile()), "The JPEG decodes")
            assertEquals(size.width, image.width)
            assertEquals(size.height, image.height)
            assertFalse(image.colorModel.hasAlpha(), "JPEG has no alpha channel")
            assertNear(0x000000, image.getRGB(5, 5) and 0xFFFFFF, "Transparent corner flattens onto black")
            assertNear(0xFFFFFF, image.getRGB(120, 120) and 0xFFFFFF, "Drawn content stays")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun jpegFlattensOntoTheSlideBackgroundAndMatchesThePng() = runTest {
        val dir = Files.createTempDirectory("image-export-jpeg-match")
        try {
            val frame = Storyboard.Index(0, 1)
            val png = dir.resolve("slide.png")
            val jpeg = dir.resolve("slide.jpg")
            StoryboardImageExporter().exportAsImage(deck, frame, png)
            StoryboardImageExporter().exportAsImage(deck, frame, jpeg)
            val pngImage = ImageIO.read(png.toFile())
            val jpegImage = ImageIO.read(jpeg.toFile())
            assertFalse(jpegImage.colorModel.hasAlpha())
            assertNear(0x203040, jpegImage.getRGB(2, 2) and 0xFFFFFF, "Slide background survives JPEG")
            // JPEG is lossy: compare the mean channel difference, not each pixel.
            var total = 0L
            for (y in 0 until size.height) for (x in 0 until size.width) {
                total += channelDistance(pngImage.getRGB(x, y), jpegImage.getRGB(x, y))
            }
            val mean = total.toDouble() / (size.width * size.height)
            assertTrue(mean < 3.0, "JPEG differs from the PNG by $mean per pixel")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun saveDialogPicksTheFormatAndCancellingWritesNothing() = runTest {
        val dir = Files.createTempDirectory("image-export-dialog")
        try {
            val target = dir.resolve("chosen.jpg")
            var suggested: String? = null
            val exporter = StoryboardImageExporter(chooseTarget = { name -> suggested = name; target })
            exporter.export(deck, Storyboard.Index(0, 0), suggestedName = "ImageDeck - Slide 1")
            assertEquals("ImageDeck - Slide 1", suggested)
            assertTrue(target.exists())
            assertEquals("JPEG", ImageIO.createImageInputStream(target.toFile()).use { input ->
                ImageIO.getImageReaders(input).next().formatName.uppercase()
            })

            val cancelled = StoryboardImageExporter(chooseTarget = { null })
            cancelled.export(deck, Storyboard.Index(0, 0))
            assertNull(cancelled.status)
            assertFalse(cancelled.isExporting)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun writeFailureShowsAsAFailedExport() = runTest {
        val dir = Files.createTempDirectory("image-export-fail")
        try {
            val notADirectory = dir.resolve("blocker").createFile()
            val exporter = StoryboardImageExporter()
            exporter.exportAsImage(deck, Storyboard.Index(0, 0), notADirectory.resolve("out.png"))
            val status = exporter.status
            assertIs<ExportStatus.Failed>(status)
            assertTrue(status.message.startsWith("Image export failed"), status.message)
            assertFalse(exporter.isExporting)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aNameOfAnotherImageFormatIsAFailedExportAndWritesNothing() = runTest {
        val dir = Files.createTempDirectory("image-export-other-format")
        try {
            val exporter = StoryboardImageExporter()
            exporter.exportAsImage(deck, Storyboard.Index(0, 0), dir.resolve("slide.WebP"))
            assertFalse(dir.resolve("slide.WebP").exists(), "a .webp file with PNG bytes")
            val message = assertIs<ExportStatus.Failed>(exporter.status).message
            assertTrue(".webp" in message && ".png" in message, message)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun formatComesFromTheExtensionAndDefaultsToPng() {
        assertEquals(ImageExportFormat.Png, ImageExportFormat.forPath(Path.of("a.png")))
        assertEquals(ImageExportFormat.Jpeg, ImageExportFormat.forPath(Path.of("a.jpg")))
        assertEquals(ImageExportFormat.Jpeg, ImageExportFormat.forPath(Path.of("a.JPEG")))
        assertEquals(ImageExportFormat.Png, ImageExportFormat.forPath(Path.of("a")))
        assertEquals(ImageExportFormat.Png, ImageExportFormat.forPath(Path.of("Talk 2.0")))
        assertEquals("png", ImageExportFormat.Extensions.first())
    }

    private fun pdfPageImage(pdf: Path, pageIndex: Int): BufferedImage =
        Loader.loadPDF(pdf.toFile()).use { doc ->
            val resources = doc.getPage(pageIndex).resources
            val name = resources.xObjectNames.single()
            (resources.getXObject(name) as PDImageXObject).image
        }

    private fun assertSamePixels(expected: BufferedImage, actual: BufferedImage) {
        assertEquals(expected.width, actual.width)
        assertEquals(expected.height, actual.height)
        for (y in 0 until expected.height) for (x in 0 until expected.width) {
            val e = expected.getRGB(x, y)
            val a = actual.getRGB(x, y)
            if (e != a) {
                throw AssertionError("Pixel ($x, $y) is ${a.toUInt().toString(16)}, the PDF page has ${e.toUInt().toString(16)}")
            }
        }
    }

    private fun channelDistance(a: Int, b: Int): Int =
        (0..16 step 8).sumOf { shift -> kotlin.math.abs(((a shr shift) and 0xFF) - ((b shr shift) and 0xFF)) }

    private fun assertNear(expected: Int, actual: Int, message: String) {
        assertTrue(channelDistance(expected, actual) <= 12, "$message: expected ${expected.toString(16)}, got ${actual.toString(16)}")
    }
}
