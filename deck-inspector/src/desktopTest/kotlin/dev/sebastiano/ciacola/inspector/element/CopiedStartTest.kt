package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The start that the author gave an animation in the timeline, and the element's own loop, after Duplicate and Paste. */
class CopiedStartTest {

    private val doc = DeckDocument(
        id = "copied-start",
        title = "Copied start",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        loopPeriodsMs = mapOf("s1/box/time" to 4000L),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec(), BeatSpec(stagger = Stagger(manual = mapOf("box" to 800)))),
                nodes = listOf(
                    NodeSpec(
                        id = "box",
                        frame = FrameSpec(100.0, 100.0, 280.0, 180.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect),
                        builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 300)),
                    ),
                ),
            ),
            SlideSpec(id = "s2", beats = listOf(BeatSpec(), BeatSpec())),
        ),
    )

    private fun controller() =
        DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply {
            selectLocation("s1", 1)
            selectNode("box")
        }

    /** The planned start of every element on step 1 of [slideId], by id. */
    private fun DocumentElementInspectorController.starts(slideId: String): Map<String, Int> =
        SegmentPlanner.planSegment(store.document, slideId, 1).tracks.associate { it.nodeId to it.startMs }

    private fun DocumentElementInspectorController.paste() = assertTrue(DocumentElementArrangeOps.pasteNodes(this))

    @Test
    fun `a duplicate starts when its original does`() {
        val c = controller()
        val before = c.store.document
        assertTrue(DocumentElementArrangeOps.duplicateSelectedNodes(c))
        assertEquals(mapOf("box" to 800, "box-copy" to 800), c.starts("s1"))
        assertEquals(4000L, c.store.document.loopPeriodsMs["s1/box-copy/time"])
        c.store.undo()
        assertEquals(before, c.store.document, "one undo step")
    }

    @Test
    fun `every paste starts when the copied element did`() {
        val c = controller()
        assertTrue(DocumentElementArrangeOps.copySelectedNodes(c))
        c.paste()
        c.paste()
        assertEquals(mapOf("box" to 800, "box-copy" to 800, "box-copy-2" to 800), c.starts("s1"))
        c.selectLocation("s2", 1)
        c.paste()
        assertEquals(mapOf("box-copy" to 800), c.starts("s2"))
        assertEquals(
            setOf("s1/box/time", "s1/box-copy/time", "s1/box-copy-2/time", "s2/box-copy/time"),
            c.store.document.loopPeriodsMs.keys,
        )
    }

    @Test
    fun `an element cut and pasted on its slide starts when it did`() {
        val c = controller()
        assertTrue(DocumentElementArrangeOps.cutSelectedNodes(c))
        assertTrue(c.store.document.loopPeriodsMs.isEmpty(), "the cut takes the settings from the slide")
        c.paste()
        val id = c.store.document.slides[0].nodes.single().id
        assertEquals(mapOf(id to 800), c.starts("s1"))
        assertEquals(mapOf("s1/$id/time" to 4000L), c.store.document.loopPeriodsMs)
    }
}
