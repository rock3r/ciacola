package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Which animation a pasted element starts after, when the copied one starts after another element's. */
class PasteAnimationLinksTest {

    private fun shape(id: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 80.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds.toList(),
    )

    private fun enter(after: String? = null) = Build.Enter(beat = 1, effect = "dissolve", after = after)

    /** Slide `a`, where the subtitle enters after the title, and slide `b` with a title of its own. */
    private fun controller(otherTitle: NodeSpec): DocumentElementInspectorController {
        val beats = listOf(BeatSpec(), BeatSpec())
        val doc = DeckDocument(
            id = "paste-links",
            title = "Paste links",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(id = "a", beats = beats, nodes = listOf(shape("title", enter()), shape("subtitle", enter(after = "title")))),
                SlideSpec(id = "b", beats = beats, nodes = listOf(otherTitle)),
            ),
        )
        return DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply { selectLocation("a", 1) }
    }

    /** Pastes what was copied or cut on [slideId], and returns what each pasted element starts after, by its id. */
    private fun DocumentElementInspectorController.pasteOn(slideId: String): Map<String, String?> {
        selectLocation(slideId, 1)
        assertTrue(DocumentElementArrangeOps.pasteNodes(this), "the paste is not refused")
        return store.document.slides.first { it.id == slideId }.nodes.filter { it.id in selectedNodeIds }
            .associate { it.id to it.builds.single().after }
    }

    @Test
    fun onAnotherSlideAPastedElementStartsOnlyAfterElementsCopiedWithIt() {
        for (otherTitle in listOf(shape("title"), shape("title", enter()))) {
            val alone = controller(otherTitle)
            assertTrue(DocumentElementArrangeOps.copySelectedNodes(alone, setOf("subtitle")))
            assertEquals(mapOf<String, String?>("subtitle-copy" to null), alone.pasteOn("b"), "$otherTitle")

            val together = controller(otherTitle)
            assertTrue(DocumentElementArrangeOps.copySelectedNodes(together, setOf("title", "subtitle")))
            assertEquals(mapOf("title-copy" to null, "subtitle-copy" to "title-copy"), together.pasteOn("b"), "$otherTitle")
        }
    }

    @Test
    fun onItsOwnSlideAPastedElementKeepsWhatItStartsAfter() {
        val copied = controller(shape("title"))
        assertTrue(DocumentElementArrangeOps.copySelectedNodes(copied, setOf("subtitle")))
        assertEquals(mapOf<String, String?>("subtitle-copy" to "title"), copied.pasteOn("a"))

        val cut = controller(shape("title"))
        assertTrue(DocumentElementArrangeOps.cutSelectedNodes(cut, setOf("subtitle")))
        assertEquals(mapOf<String, String?>("subtitle-copy" to "title"), cut.pasteOn("a"))
    }
}
