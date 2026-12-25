package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
import dev.bnorm.storyboard.easel.export.StoryboardPdfExporter
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RepeatSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Vec2
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper

/**
 * A PDF page holds selectable text only for what the page shows. A node with `repeat` copies, or a
 * group that holds one, fades without a translucent layer, and its text must still stay out of the
 * pages where a build hides it.
 */
class PdfHiddenRepeatTextTest {

    private fun text(id: String, value: String, y: Double) = NodeSpec(
        id = id,
        frame = FrameSpec(20.0, y, 500.0, 60.0),
        text = TextPayload(value = RichTextValue.Plain(value), size = 32.0, color = "#FFFFFF"),
    )

    /** The text of each page of the PDF of a two-build slide with [node] and a title. */
    private fun pdfPages(node: NodeSpec): List<String> {
        val document = DeckDocument(
            id = "pdf-hidden-repeat",
            stage = compactStage(600, 300),
            slides = listOf(
                SlideSpec(
                    id = "a",
                    background = Fill.Solid("#000000"),
                    beats = List(2) { BeatSpec() },
                    nodes = listOf(text("title", "Always here", y = 10.0), node),
                ),
            ),
        )
        val storyboard = buildDocumentStoryboard(
            session = RenderSession.forStill(documentSnapshot = document),
            config = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath()),
        )
        val pdf = Files.createTempFile("ciacola-pdf-hidden-repeat-", ".pdf")
        try {
            val exporter = StoryboardPdfExporter(chooseTarget = { pdf })
            runBlocking { OffscreenSceneThread.run { exporter.export(storyboard) } }
            assertNull(exporter.status, "the export succeeds")
            return Loader.loadPDF(pdf.toFile()).use { doc ->
                (1..doc.numberOfPages).map { page ->
                    PDFTextStripper().apply {
                        startPage = page
                        endPage = page
                    }.getText(doc)
                }
            }
        } finally {
            Files.deleteIfExists(pdf)
        }
    }

    @Test
    fun `text with copies is not in the page before it enters`() {
        val pages = pdfPages(
            text("answer", "Secret answer", y = 100.0).copy(
                repeat = RepeatSpec(count = 2, step = Vec2(4.0, 4.0)),
                builds = listOf(Build.Enter(beat = 1, effect = "dissolve")),
            ),
        )

        assertEquals(2, pages.size)
        assertTrue(pages.all { "Always here" in it }, "the title is on both pages: $pages")
        assertFalse("Secret answer" in pages[0], "the text has not entered yet: ${pages[0]}")
        assertTrue("Secret answer" in pages[1], "the text has entered: ${pages[1]}")
    }

    @Test
    fun `text in a group that holds copies is not in the page after the group exits`() {
        val square = NodeSpec(
            id = "square",
            frame = FrameSpec(20.0, 80.0, 40.0, 40.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
            repeat = RepeatSpec(count = 2, step = Vec2(60.0, 0.0)),
        )
        val pages = pdfPages(
            NodeSpec(
                id = "group",
                frame = FrameSpec(0.0, 100.0, 560.0, 160.0),
                stack = ContainerPayload(children = listOf(text("label", "Old label", y = 0.0), square)),
                builds = listOf(Build.Exit(beat = 1, effect = "dissolve")),
            ),
        )

        assertEquals(2, pages.size)
        assertTrue("Old label" in pages[0], "the group is on the first page: ${pages[0]}")
        assertFalse("Old label" in pages[1], "the group has left: ${pages[1]}")
    }

    @Test
    fun `text with copies is not in the page while its opacity is zero`() {
        val pages = pdfPages(
            text("answer", "Secret answer", y = 100.0).copy(
                opacity = 0.0,
                repeat = RepeatSpec(count = 2, step = Vec2(4.0, 4.0)),
                builds = listOf(Build.Change(beat = 1, set = buildJsonObject { put("opacity", 1.0) })),
            ),
        )

        assertEquals(2, pages.size)
        assertFalse("Secret answer" in pages[0], "the text is transparent: ${pages[0]}")
        assertTrue("Secret answer" in pages[1], "the text shows: ${pages[1]}")
    }
}
