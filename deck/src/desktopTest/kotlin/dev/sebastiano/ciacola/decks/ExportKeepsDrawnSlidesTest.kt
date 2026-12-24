package dev.sebastiano.ciacola.decks

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.ZoomPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** A video export draws reprises and zoom thumbnails whose own slide does not play in the video. */
class ExportKeepsDrawnSlidesTest {
    private fun text(id: String) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 100.0, y = 100.0, w = 600.0, h = 120.0),
        text = TextPayload(value = RichTextValue.Plain("Text")),
    )

    private fun deck(hubSkipped: Boolean) = DeckDocument(
        id = "export-hub",
        title = "Export Hub",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(id = "hub", skipped = hubSkipped, beats = listOf(BeatSpec(autoAdvanceMs = 700)), nodes = listOf(text("hub-text"))),
            SlideSpec(
                id = "detail",
                beats = listOf(BeatSpec(autoAdvanceMs = 300)),
                nodes = listOf(
                    NodeSpec(
                        id = "thumbnail",
                        frame = FrameSpec(x = 100.0, y = 100.0, w = 320.0, h = 180.0),
                        zoom = ZoomPayload(target = "hub"),
                    ),
                ),
            ),
            SlideSpec(id = "return", beats = listOf(BeatSpec(autoAdvanceMs = 400)), reprise = "hub"),
        ),
    )

    private fun assertDrawsTheHub(prepared: DeckAgentCli.PreparedExport) {
        val session = RenderSession.forVideo(prepared.document)
        val played = session.nonSkippedSlides
        assertEquals(listOf("detail", "return"), played.map { it.id }, "the hub itself does not play")
        assertEquals(listOf("detail", "return"), prepared.slides.map { it.slide.id })
        assertEquals(listOf("hub-text"), played.last().nodes.map { it.id }, "the return slide shows the hub")

        val target = played.first().nodes.single().zoom?.target
        assertTrue(session.document.slides.any { it.id == target }, "the thumbnail finds its slide")

        val holds = played.indices.map { DeckAgentCli.exportHoldDuration(prepared.document, Storyboard.Index(it, 0)) }
        assertEquals(listOf(300.milliseconds, 400.milliseconds), holds, "each slide keeps its own hold")
    }

    @Test
    fun aFullExportDrawsASkippedHub() {
        assertDrawsTheHub(DeckAgentCli.prepareExportDocument(deck(hubSkipped = true), slideRanges1Based = null))
    }

    @Test
    fun aRangeDrawsAHubOutsideTheRange() {
        assertDrawsTheHub(DeckAgentCli.prepareExportDocument(deck(hubSkipped = false), slideRanges1Based = listOf(2..3)))
    }
}
