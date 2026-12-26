package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
import dev.bnorm.storyboard.easel.export.StoryboardImageExporter
import dev.bnorm.storyboard.easel.export.StoryboardPdfExporter
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoopConfigSpec
import dev.sebastiano.ciacola.document.LoopStartAnchor
import dev.sebastiano.ciacola.document.LoopStartSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.ZoomBeat
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer

/** Image and PDF exports show a loop's first frame on the steps before the loop's own start, as the stage does. */
class StillLoopStartExportTest {

    /** Red on the loop's first frame, green once the loop runs. */
    private val specimens = deckSpecimens {
        specimen("test.spinner") {
            val spin = loop("spin", periodMs = 1_000L)
            content { Box(Modifier.fillMaxSize().background(if (spin() == 0L) Color.Red else Color.Green)) }
        }
    }

    private val spinnerSlide = SlideSpec(
        id = "spinner",
        beats = List(3) { BeatSpec() },
        nodes = listOf(
            NodeSpec(id = "loop", frame = FrameSpec(0.0, 0.0, 400.0, 240.0), specimen = SpecimenPayload(ref = "test.spinner")),
        ),
    )

    private fun lens(id: String, x: Double, beat: ZoomBeat) = NodeSpec(
        id = id,
        frame = FrameSpec(x, 60.0, 200.0, 120.0),
        zoom = ZoomPayload(target = "spinner", beat = beat),
    )

    /** Shows the first step of the spinner slide on the left and its last step on the right. */
    private val lensSlide = SlideSpec(
        id = "lenses",
        beats = listOf(BeatSpec()),
        nodes = listOf(lens("first", 0.0, ZoomBeat.First), lens("last", 200.0, ZoomBeat.Last)),
    )

    private fun storyboard(start: LoopStartSpec?): Storyboard {
        val document = DeckDocument(
            id = "still-loop-start-export",
            stage = compactStage(),
            loopConfigs = mapOf("test.spinner/spin" to LoopConfigSpec(start = start)),
            slides = listOf(lensSlide, spinnerSlide),
        )
        return buildDocumentStoryboard(
            session = RenderSession.forStill(documentSnapshot = document),
            config = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath(), specimens = specimens),
        )
    }

    private val atSecondStep = LoopStartSpec(after = LoopStartAnchor.Beat, beat = 1)

    /** What the picture shows at [xFraction] of its width, halfway down. */
    private fun BufferedImage.loopAt(xFraction: Double): String {
        val rgb = java.awt.Color(getRGB((width * xFraction).toInt(), height / 2))
        return when {
            rgb.red > 200 && rgb.green < 60 -> "first frame"
            rgb.green > 200 && rgb.red < 60 -> "running"
            else -> "neither: $rgb"
        }
    }

    private fun <T> withTempFile(extension: String, block: (Path) -> T): T {
        val file = Files.createTempFile("ciacola-still-loop-start-", extension)
        return try {
            block(file)
        } finally {
            Files.deleteIfExists(file)
        }
    }

    private fun exportImage(storyboard: Storyboard, index: Storyboard.Index): BufferedImage = withTempFile(".png") { png ->
        val exporter = StoryboardImageExporter()
        runBlocking { exporter.exportAsImage(storyboard, index, png) }
        assertNull(exporter.status, "the export succeeds")
        assertNotNull(ImageIO.read(png.toFile()))
    }

    private fun exportPdf(storyboard: Storyboard): List<BufferedImage> = withTempFile(".pdf") { pdf ->
        val exporter = StoryboardPdfExporter(chooseTarget = { pdf })
        runBlocking { OffscreenSceneThread.run { exporter.export(storyboard) } }
        assertNull(exporter.status, "the export succeeds")
        Loader.loadPDF(pdf.toFile()).use { doc ->
            val renderer = PDFRenderer(doc)
            List(doc.numberOfPages) { renderer.renderImage(it) }
        }
    }

    @Test
    fun `each PDF page shows the loop as its own step does`() {
        // The first page is the slide with the lenses.
        val pages = exportPdf(storyboard(atSecondStep)).drop(1)
        assertEquals(listOf("first frame", "running", "running"), pages.map { it.loopAt(0.5) })
    }

    @Test
    fun `an exported image shows the loop as its step does`() {
        val storyboard = storyboard(atSecondStep)
        assertEquals("first frame", exportImage(storyboard, Storyboard.Index(1, 0)).loopAt(0.5))
        assertEquals("running", exportImage(storyboard, Storyboard.Index(1, 1)).loopAt(0.5))
    }

    @Test
    fun `two lenses in one image each show the loop at their own step`() {
        val image = exportImage(storyboard(atSecondStep), Storyboard.Index(0, 0))
        assertEquals(listOf("first frame", "running"), listOf(image.loopAt(0.25), image.loopAt(0.75)))
    }

    @Test
    fun `a loop without a start of its own runs on every page`() {
        val pages = exportPdf(storyboard(start = null))
        assertEquals(listOf("running", "running"), listOf(pages[0].loopAt(0.25), pages[0].loopAt(0.75)))
        assertEquals(List(3) { "running" }, pages.drop(1).map { it.loopAt(0.5) })
    }
}
