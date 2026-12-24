package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Vec2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** Checks a slide, applies the fix of each finding, and checks it again: the findings are gone. */
class FixInContainerRoundTripTest {
    private fun group(id: String, child: FrameSpec, frame: FrameSpec, scale: Double = 1.0, rotation: Double = 0.0) = NodeSpec(
        id = "$id-group",
        frame = frame,
        scale = ScaleValue.Uniform(scale),
        rotation = rotation,
        origin = Vec2(0.0, 0.0),
        stack = ContainerPayload(
            children = listOf(NodeSpec(id = id, frame = child, text = TextPayload(value = RichTextValue.Plain("Label"), size = 24.0))),
        ),
    )

    @Test
    fun `fixing elements in scaled and turned containers brings them onto the slide`() = runBlocking {
        val stage = FrameSpec(x = 0.0, y = 0.0, w = 1920.0, h = 1080.0)
        val nodes = listOf(
            group("double", FrameSpec(800.0, 200.0, 400.0, 100.0), stage, scale = 2.0),
            group("turned", FrameSpec(100.0, 50.0, 600.0, 60.0), FrameSpec(200.0, 700.0, 900.0, 200.0), rotation = 180.0),
            group("quarter", FrameSpec(100.0, -500.0, 200.0, 60.0), FrameSpec(1500.0, 100.0, 300.0, 300.0), rotation = 90.0),
        )
        val doc = DeckDocument(
            id = "round-trip",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s", nodes = nodes)),
        )
        val controller = DocumentDeckLintController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        try {
            suspend fun outside(): List<DocumentLintIssue> {
                controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark"))
                return controller.allIssues.filter { it.code == "STAGE_OUT_OF_BOUNDS" }
            }
            val found = outside()
            assertEquals(setOf<String?>("double", "quarter", "turned"), found.map { it.nodeId }.toSet())
            found.forEach { assertTrue(controller.fixIssue(it), "${it.nodeId} has a fix") }
            assertEquals(emptyList(), outside().map { it.nodeId })
        } finally {
            controller.close()
        }
    }
}
