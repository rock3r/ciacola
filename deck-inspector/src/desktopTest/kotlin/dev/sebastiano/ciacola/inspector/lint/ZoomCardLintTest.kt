package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.ZoomPayload
import java.nio.file.Files
import kotlin.io.path.deleteExisting
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/** Text over a zoom thumbnail is compared with the slide that the thumbnail shows. */
class ZoomCardLintTest {

    private fun deck(textColor: String, targetBackground: String, target: String = "detail") = DeckDocument(
        id = "zoom-card-lint",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "hub",
                background = Fill.Solid("#111111"),
                nodes = listOf(
                    NodeSpec(id = "card", frame = FrameSpec(400.0, 200.0, 960.0, 540.0), zoom = ZoomPayload(target = target)),
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(500.0, 400.0, 700.0, 100.0),
                        text = TextPayload(value = RichTextValue.Plain("Label on the card"), color = textColor, size = 60.0),
                    ),
                ),
            ),
            SlideSpec(id = "between"),
            SlideSpec(id = "detail", background = Fill.Solid(targetBackground)),
            SlideSpec(id = "back-to-detail", reprise = "detail"),
        ),
    )

    private fun DocumentDeckLintEngine.unreadable(document: DeckDocument): List<String?> = runBlocking {
        lintFullDeck(document).issues.filter { it.code == "LOW_CONTRAST" }.map { it.nodeId }
    }

    @Test
    fun `text that cannot be read on the slide in the thumbnail is found`() = DocumentDeckLintEngine().use { engine ->
        assertEquals(listOf<String?>("title"), engine.unreadable(deck("#FFFFFF", "#FFFFFF")))
        assertEquals(listOf<String?>("title"), engine.unreadable(deck("#FFFFFF", "#FFFFFF", target = "back-to-detail")), "a return slide")
    }

    @Test
    fun `text that can be read on the slide in the thumbnail is not reported`() = DocumentDeckLintEngine().use { engine ->
        assertEquals(emptyList(), engine.unreadable(deck("#101010", "#FFFFFF")))
    }

    @Test
    fun `an edit of the slide in the thumbnail gives a new result`() = DocumentDeckLintEngine().use { engine ->
        assertEquals(listOf<String?>("title"), engine.unreadable(deck("#FFFFFF", "#FFFFFF")))
        assertEquals(emptyList(), engine.unreadable(deck("#FFFFFF", "#111111")))
    }

    @Test
    fun `the images of the slide in the thumbnail count as images of the slide`() {
        val document = deck("#FFFFFF", "#FFFFFF").let { d ->
            d.copy(
                slides = d.slides.map { slide ->
                    if (slide.id != "detail") slide else slide.copy(nodes = listOf(NodeSpec(id = "photo", image = ImagePayload(src = "photo.png"))))
                },
            )
        }
        val dir = Files.createTempDirectory("zoom-card-lint")
        try {
            val fingerprints = DocumentDeckLintEngine().use { it.computeAssetFingerprints(dir, document, slideIndex = 0) }
            assertEquals(setOf("photo.png"), fingerprints.keys)
        } finally {
            dir.deleteExisting()
        }
    }
}
