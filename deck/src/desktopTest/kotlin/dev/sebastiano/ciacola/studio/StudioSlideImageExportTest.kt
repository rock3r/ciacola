package dev.sebastiano.ciacola.studio

import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.export.StoryboardImageExporter
import dev.sebastiano.ciacola.decks.DeckAgentCli
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.io.path.deleteRecursively
import kotlin.io.path.listDirectoryEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * Export Current Slide as Image… on the `foundation` sample deck: the image has the stage's size,
 * the JPEG is opaque, and the PNG has the same pixels as the headless `render-slides` command draws
 * for the same slide and build step.
 */
@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class StudioSlideImageExportTest {

    @Test
    fun foundationSlideStateExportsAsPngAndJpegAtStageSizeLikeRenderSlides() = runBlocking {
        val resolved = DeckAgentCli.resolveAndDecodeDeck("foundation", null)
        val document = assertIs<DeckDecodeResult.Success>(resolved.decodeResult).document
        val theme = DocumentThemeResolver.resolveActiveThemeName(document)
        val storyboard = DeckAgentCli.buildHeadlessStoryboard(
            entry = resolved.entry,
            source = resolved.source,
            document = document,
            themeName = theme,
            forVideo = false,
            decksDir = resolved.decksDir,
        )
        val stage = storyboard.format.size
        // Slide 1 at its second build step.
        val frame = Storyboard.Index(0, 1)
        val dir = Files.createTempDirectory("slide-image-export")
        try {
            val exporter = StoryboardImageExporter()
            val png = dir.resolve("slide.png")
            val jpeg = dir.resolve("slide.jpg")
            exporter.exportAsImage(storyboard, frame, png)
            exporter.exportAsImage(storyboard, frame, jpeg)
            assertNull(exporter.status, "Both exports succeed")
            assertFalse(exporter.isExporting)

            val pngImage = assertNotNull(ImageIO.read(png.toFile()))
            val jpegImage = assertNotNull(ImageIO.read(jpeg.toFile()))
            for (image in listOf(pngImage, jpegImage)) {
                assertEquals(stage.width, image.width, "Image width is the stage width")
                assertEquals(stage.height, image.height, "Image height is the stage height")
            }
            assertFalse(jpegImage.colorModel.hasAlpha(), "The JPEG has no alpha channel")

            val rendered = renderSlidesPng(dir.resolve("render"), slide = 1, beat = 1, width = stage.width, height = stage.height)
            assertSamePixels(rendered, pngImage)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun suggestedFileNameNamesTheDeckSlideAndBuildStep() {
        assertEquals("Foundation - Slide 3 - Build 2", slideImageFileName("Foundation", 3, 2, 4))
        assertEquals("Foundation - Slide 1", slideImageFileName("Foundation", 1, 1, 1))
        assertEquals("A-B - C - Slide 2", slideImageFileName("A/B : C", 2, 1, 1))
        assertEquals("Slide - Slide 1", slideImageFileName("  ", 1, 1, 1))
    }

    @Test
    fun suggestedFileNameCountsTheStepsThatAReturnSlidePlays() {
        fun slide(id: String, reprise: String? = null) = SlideSpec(id = id, reprise = reprise, beats = List(3) { BeatSpec() })
        val document = DeckDocument(id = "d", title = "D", slides = listOf(slide("hub"), slide("back", reprise = "hub")))
        assertEquals("D - Slide 1 - Build 2", slideImageFileName(document, "D", Storyboard.Index(0, 1)))
        assertEquals("D - Slide 2", slideImageFileName(document, "D", Storyboard.Index(1, 0)))
    }

    private fun renderSlidesPng(out: Path, slide: Int, beat: Int, width: Int, height: Int): BufferedImage {
        val previousOut = System.out
        val exit = try {
            System.setOut(PrintStream(ByteArrayOutputStream()))
            DeckAgentCli.runCli(
                arrayOf(
                    "--render-slides",
                    "--deck=foundation",
                    "--slides=$slide",
                    "--beats=$beat",
                    "--size=${width}x$height",
                    "--out=${out.toAbsolutePath()}",
                ),
            )
        } finally {
            System.setOut(previousOut)
        }
        assertEquals(0, exit, "render-slides succeeds")
        val png = out.listDirectoryEntries("*.png").single()
        return assertNotNull(ImageIO.read(png.toFile()))
    }

    private fun assertSamePixels(expected: BufferedImage, actual: BufferedImage) {
        assertEquals(expected.width, actual.width)
        assertEquals(expected.height, actual.height)
        var differing = 0
        var first: String? = null
        for (y in 0 until expected.height) for (x in 0 until expected.width) {
            val e = expected.getRGB(x, y)
            val a = actual.getRGB(x, y)
            if (e != a) {
                differing++
                if (first == null) first = "($x, $y): ${a.toUInt().toString(16)} vs ${e.toUInt().toString(16)}"
            }
        }
        assertTrue(differing == 0, "$differing pixels differ from render-slides, first at $first")
    }
}
